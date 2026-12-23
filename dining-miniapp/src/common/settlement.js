import { idiv } from './money.js'

/**
 * 结算引擎 —— 后端 `SettlementEngine`（Java）的 JS 移植版。
 *
 * <p><b>为什么前端要再实现一份</b>：购物车「权益试算」要在本地即时算给顾客看，
 * 不能每加一个菜就打一次接口。但这一份必须与后端<b>逻辑完全一致</b> ——
 * 分成两套实现的那一天，就是「前端显示 ¥88、实际扣 ¥92」的那一天。
 *
 * <p><b>改动这里的同时必须改后端</b>，两处都有注释互相指向。
 *
 * <p>结算顺序不可调换：
 * <pre>
 *   会员价 → 优惠券(限1张) → 付费卡权益(限1张) → 积分抵现(≤20%) → 储值 → 微信支付剩余
 * </pre>
 *
 * <p>四条铁律（与后端一致）：
 * <ol>
 *   <li><b>积分抵现必须在储值之前</b> —— 顺序反了，积分上限会按错误的基数算；</li>
 *   <li>积分抵现不超过 maxDeductPercent（默认 20%）；</li>
 *   <li><b>套餐不叠加会员价</b>；</li>
 *   <li>储值先扣本金、再扣赠送金 —— 退款时要能分别退回。</li>
 * </ol>
 */

/**
 * @typedef {Object} Item
 * @property {number|string} dishId
 * @property {string} dishName
 * @property {number} qty
 * @property {number} unitPrice   单价（分，已含规格加价）
 * @property {number|null} vipPrice 会员价（分）；套餐必须传 null
 * @property {boolean} combo      是否套餐行
 */

/**
 * @typedef {Object} Options
 * @property {boolean} member          是否会员（非会员不享会员价、不能用积分储值）
 * @property {number} couponDiscount   优惠券抵扣（分）；套餐不可叠加券，调用方保证
 * @property {number} cardDiscount     付费卡权益抵扣（分）
 * @property {number} pointBalance     积分余额（数量，不是金额）
 * @property {number} usePoint         本次想用多少积分（数量）
 * @property {number} pointValue       1 积分抵多少分钱（默认 1）
 * @property {number} maxDeductPercent 积分抵现上限百分比（默认 20）
 * @property {number} storedPrincipal  储值本金余额（分）
 * @property {number} storedGift       储值赠送金余额（分）
 * @property {boolean} useStored       是否使用储值
 */

/**
 * 结算主函数。
 * @param {Item[]} items
 * @param {Options} opt
 */
export function settle(items, opt) {
  const notes = []
  const lines = []

  /* ---------- 1. 原价 + 会员价 ---------- */
  let origin = 0
  let memberDiscount = 0
  for (const it of items) {
    const line = it.unitPrice * it.qty
    origin += line

    // 套餐不叠加会员价：套餐已是特价，再打折就是双重让利
    if (opt.member && !it.combo && it.vipPrice != null && it.vipPrice > 0
      && it.vipPrice < it.unitPrice) {
      memberDiscount += (it.unitPrice - it.vipPrice) * it.qty
    }
  }
  if (memberDiscount > 0) {
    lines.push({ sourceType: 1, source: '会员价', amount: memberDiscount })
  }

  /* ---------- 2. 优惠券（限 1 张） ---------- */
  let coupon = Math.max(0, opt.couponDiscount || 0)

  /* ---------- 3. 付费卡权益（限 1 张） ---------- */
  let card = Math.max(0, opt.cardDiscount || 0)

  let totalDiscount = memberDiscount + coupon + card
  // 抵扣不能把订单变成负数
  if (totalDiscount > origin) {
    notes.push('优惠金额超过原价，已按原价封顶')
    const overflow = totalDiscount - origin
    card = Math.max(0, card - overflow)
    totalDiscount = origin
  }
  if (coupon > 0) {
    lines.push({ sourceType: 2, source: '优惠券', amount: coupon })
  }
  if (card > 0) {
    lines.push({ sourceType: 3, source: '付费卡权益', amount: card })
  }

  let payable = origin - totalDiscount

  /* ---------- 4. 积分抵现（≤ maxDeductPercent），必须在储值之前 ---------- */
  let pointAmount = 0
  let pointUsed = 0
  const pointValue = opt.pointValue || 1
  if (opt.member && opt.usePoint > 0 && pointValue > 0) {
    const cap = idiv(payable * Math.max(0, opt.maxDeductPercent || 0), 100)
    const byBalance = (opt.pointBalance || 0) * pointValue
    const wanted = opt.usePoint * pointValue
    pointUsed = Math.max(0, Math.min(Math.floor(opt.usePoint), Math.floor(opt.pointBalance || 0), idiv(cap, pointValue)))
    pointAmount = pointUsed * pointValue

    if (wanted > byBalance) notes.push('积分不足，已按可用积分抵扣')
    if (wanted > cap) notes.push(`积分抵现不得超过应付金额的 ${opt.maxDeductPercent}%`)
    if (pointAmount > 0) {
      lines.push({ sourceType: 4, source: '积分抵现', amount: pointAmount })
    }
  }
  payable -= pointAmount

  /* ---------- 5. 储值：先本金后赠送金 ---------- */
  let storedPrincipal = 0
  let storedGift = 0
  if (opt.member && opt.useStored) {
    storedPrincipal = Math.min(Math.max(0, opt.storedPrincipal || 0), payable)
    payable -= storedPrincipal

    storedGift = Math.min(Math.max(0, opt.storedGift || 0), payable)
    payable -= storedGift

    if ((opt.storedPrincipal || 0) + (opt.storedGift || 0) > 0
      && storedPrincipal + storedGift === 0 && payable > 0) {
      notes.push('储值余额不足，剩余部分需用微信支付')
    }
  }

  /* ---------- 6. 剩余走微信 ---------- */
  const wxpay = Math.max(0, payable)

  const payAmount = pointAmount + storedPrincipal + storedGift + wxpay

  return {
    originAmount: origin,
    discountAmount: totalDiscount,
    memberDiscount,
    couponDiscount: coupon,
    cardDiscount: card,
    pointAmount,
    pointUsed,
    storedPrincipalAmount: storedPrincipal,
    storedGiftAmount: storedGift,
    wxpayAmount: wxpay,
    payAmount,
    notes,
    lines
  }
}

/**
 * 本单最多能用多少积分（数量）。
 * 与 settle 用同一个口径，避免前后端算出来不一样。
 * @param {number} payableAfterDiscount 会员价+券+付费卡之后的应付额（分）
 */
export function maxPointUsable(payableAfterDiscount, maxDeductPercent, pointValue = 1) {
  if (pointValue <= 0) return 0
  const cap = idiv(payableAfterDiscount * Math.max(0, maxDeductPercent || 0), 100)
  return idiv(cap, pointValue)
}

/**
 * 只算价、不试算权益（轻量版，对应后端 M15 `/mini/cart/summary`）。
 * 滑动菜单时用它，避免每帧都跑一遍权益规则。
 */
export function summary(items, opt) {
  const r = settle(items, { ...opt, usePoint: 0, useStored: false })
  return {
    originAmount: r.originAmount,
    discountAmount: r.memberDiscount,
    payableAmount: r.originAmount - r.memberDiscount
  }
}
