import {
  shop, homeBlocks, menu, memberProfile, levelRules, coupons,
  storedPlans, storedFlow,
  pointAccount, pointRule, pointFlow, growthFlow, orders
} from './data.js'
import { settle, maxPointUsable } from '../../common/settlement.js'
import { allocate } from '../../common/allocator.js'
import { evalCoupon } from '../../common/coupon.js'

/**
 * Mock 服务端 —— 把「后端该干什么」在本地模拟一遍。
 *
 * <p>关键一点：<b>结算用的是和后端同一份规则</b>（common/settlement.js），
 * 所以 mock 算出来的数和真接口算出来的数应该一致。
 * 一旦不一致，说明前后端规则漂移了，那是要修的 bug，不是误差。
 */

const delay = (ms = 260) => new Promise((r) => setTimeout(r, ms))

/** 运行时可变的订单库（下单/支付/取消都会改它） */
let orderDb = JSON.parse(JSON.stringify(orders))
/** 运行时可变的会员资产 */
let asset = {
  stored: { ...memberProfile.stored },
  point: pointAccount.balance,
  growth: memberProfile.growth
}

/* ==================== 工具 ==================== */

function findDish(dishId) {
  return menu.dishes.find((d) => d.dishId === dishId)
}

/**
 * 购物车项 → 结算引擎的 Item
 * 单价 = 菜品价 + sku 加价 + 规格加价
 */
function toSettleItems(items, opt = {}) {
  return items.map((it) => {
    const dish = findDish(it.dishId) || {}
    const sku = (dish.skus || []).find((s) => String(s.skuId) === String(it.skuId))
    // 规格改成「组」结构后，先把所有组的选项摊平再算加价
    let allSpecs = []
    for (const g of (dish.specGroups || [])) allSpecs = allSpecs.concat(g.items || [])
    const specDelta = allSpecs
      .filter((s) => (it.specIds || []).includes(s.specId))
      .reduce((a, s) => a + (s.deltaPrice || 0), 0)
    const delta = (sku ? sku.deltaPrice || 0 : 0) + specDelta
    const combo = dish.isCombo === 1
    return {
      dishId: it.dishId,
      dishName: dish.name || '',
      qty: it.qty,
      unitPrice: (dish.price || 0) + delta,
      vipPrice: combo ? null : (dish.vipPrice ? dish.vipPrice + delta : null),
      combo,
      emoji: dish.emoji,
      bg: dish.bg,
      skuName: sku ? sku.name : '',
      specNames: allSpecs.filter((s) => (it.specIds || []).includes(s.specId)).map((s) => s.name)
    }
  })
}

/* ==================== M01 登录 ==================== */

export async function login() {
  await delay(180)
  return { token: 'mock-token-' + Date.now(), memberId: memberProfile.memberId }
}

/** M05 绑定手机号（F-02 游客开通会员）：mock 直接返回掩码号 */
export async function bindMemberPhone(phoneCode) {
  await delay(300)
  if (!phoneCode) throw { code: 1001, msg: '请先授权手机号' }
  return { phoneMasked: '138****6688' }
}

/* ==================== M03 / M06 会员 ==================== */

export async function getMemberProfile() {
  await delay()
  return {
    ...memberProfile,
    stored: { ...asset.stored },
    point: asset.point,
    growth: asset.growth
  }
}

export async function getLevels() {
  await delay(120)
  return levelRules
}

/* ==================== M07–M11 首页与菜单 ==================== */

export async function getShop(shopId) {
  await delay(150)
  return { ...shop, shopId }
}

export async function getHomeBlocks() {
  await delay()
  return homeBlocks
}

export async function getMenu() {
  await delay(320)
  return { ...menu, dishes: menu.dishes.map(dish => {
    const skus = dish.skus.map(sku => ({ ...sku, skuId: String(sku.skuId), status: 1 }))
    return { ...dish, skus, defaultSkuId: skus.length === 1 ? skus[0].skuId : null, skuOptionsIncomplete: false }
  }) }
}

/* ==================== M12 / M13 桌台会话 ==================== */

/**
 * 桌台/会话内存态（F-01）：对齐 doc/02 M12 契约形状。
 * special qrToken（H5 模拟扫码用）：
 *   qt_invalid  → 桌码无效；qt_dirty → 待清理；qt_off → 停用；qt_closed → 门店打烊。
 */
const mockTables = [
  { qrToken: 'qt_a01', tableNo: 'A01', areaName: '大厅', seats: 4, status: 0 },
  { qrToken: 'qt_a02', tableNo: 'A02', areaName: '大厅', seats: 4, status: 2 },
  { qrToken: 'qt_b01', tableNo: 'B01', areaName: '包间', seats: 8, status: 3 }
]
let mockSession = null
const peopleRequests = new Map()

export async function bindTable(qrToken, peopleCount) {
  await delay(200)
  if (qrToken === 'qt_invalid') throw { code: 3000, msg: '桌码无效，请联系店员' }
  const t = mockTables.find((x) => x.qrToken === qrToken) || mockTables[0]
  if (t.status === 2) throw { code: 3000, msg: '该桌台正在清理中，请稍候' }
  if (t.status === 3) throw { code: 3000, msg: '该桌台已停用，请换桌或联系店员' }
  if (qrToken === 'qt_closed') throw { code: 3000, msg: '门店已打烊' }

  // M12 业务幂等：同一桌码重复扫码返回同一会话（后扫者不重开台、不重选人数）
  let created = false
  if (!mockSession) {
    created = true
    mockSession = {
      sessionNo: 'S' + Date.now(),
      shopId: shop.shopId,
      tableNo: t.tableNo,
      areaName: t.areaName,
      seats: t.seats,
      peopleCount: peopleCount ? Number(peopleCount) : null,
      peopleVersion: 0,
      totalAmount: 0,
      status: 1,
      openedAt: Date.now()
    }
  }
  return { ...mockSession, isNew: created }
}

export async function getSession(sessionNo) {
  await delay(150)
  if (!mockSession) throw { code: 3002, msg: '会话不存在' }
  return {
    sessionNo: sessionNo || mockSession.sessionNo,
    shopId: mockSession.shopId,
    tableNo: mockSession.tableNo,
    peopleCount: mockSession.peopleCount,
    peopleVersion: mockSession.peopleVersion,
    status: mockSession.status,
    totalAmount: mockSession.totalAmount,
    openedAt: mockSession.openedAt,
    orders: []
  }
}

export async function updateSessionPeople(sessionNo, peopleCount, expectedVersion, requestId) {
  await delay(160)
  if (!mockSession || mockSession.sessionNo !== sessionNo) throw { code: 3015, msg: '会话不存在' }
  const old = peopleRequests.get(requestId)
  if (old) {
    if (old.sessionNo !== sessionNo || old.peopleCount !== peopleCount || old.expectedVersion !== expectedVersion)
      throw { code: 1000, msg: '请求号已用于不同的修改' }
    return { ...old }
  }
  if (mockSession.status !== 1) throw { code: 3015, msg: '会话已结束' }
  if (mockSession.peopleVersion !== expectedVersion) throw { code: 3014, msg: '人数已变化，请重新确认' }
  mockSession.peopleCount = Number(peopleCount)
  mockSession.peopleVersion += 1
  const result = { sessionNo, peopleCount, expectedVersion, peopleVersion: mockSession.peopleVersion, sessionActive: true }
  peopleRequests.set(requestId, result)
  return { ...result }
}
export async function getPeopleRequest(sessionNo, requestId) {
  const result = peopleRequests.get(requestId)
  if (!result || result.sessionNo !== sessionNo) throw { code: 3000, msg: '此请求尚无已保存结果' }
  return { ...result }
}

/* ==================== M14 结算预览 ★ ==================== */

export async function cartPreview(req) {
  await delay(200)
  const items = toSettleItems(req.items || [])

  // 券是否可用
  const coupon = req.couponNo ? coupons.find((c) => c.couponNo === req.couponNo) : null
  const ce = evalCoupon(items, coupon)

  const opt = {
    member: true,
    couponDiscount: ce.usable ? ce.discountAmount : 0,
    cardDiscount: 0,
    pointBalance: asset.point,
    usePoint: req.usePoint || 0,
    pointValue: pointRule.pointValue,
    maxDeductPercent: pointRule.maxDeductPercent,
    storedPrincipal: asset.stored.principal,
    storedGift: asset.stored.gift,
    useStored: req.useStored !== false
  }
  const r = settle(items, opt)

  // 可用券列表：每张都算一遍可用性与抵扣额
  const availableCoupons = coupons
    .filter((c) => c.status === 1)
    .map((c) => {
      const e = evalCoupon(items, c)
      return {
        couponNo: c.couponNo,
        name: c.name,
        threshold: c.threshold,
        endAt: c.endAt,
        discountAmount: e.discountAmount,
        usable: e.usable,
        reason: e.reason
      }
    })

  return {
    originAmount: r.originAmount,
    discountAmount: r.discountAmount,
    discountDetail: r.lines,
    // BUG-c7-10：确认页/购物车直接读 preview 的这些字段（真实 PreviewResult 同名），
    // mock 同步提供 —— pointUsed 是积分个数、pointAmount 是抵现金额（分），不能混
    memberDiscount: r.memberDiscount,
    couponDiscount: r.couponDiscount,
    pointUsed: r.pointUsed,
    pointAmount: r.pointAmount,
    storedPrincipalAmount: r.storedPrincipalAmount,
    storedGiftAmount: r.storedGiftAmount,
    pointDeduct: r.pointUsed,
    pointDeductAmount: r.pointAmount,
    storedDeduct: { principal: r.storedPrincipalAmount, gift: r.storedGiftAmount },
    wxpayAmount: r.wxpayAmount,
    payAmount: r.payAmount,
    availableCoupons,
    maxPointUsable: maxPointUsable(
      r.originAmount - r.memberDiscount - r.couponDiscount - r.cardDiscount,
      pointRule.maxDeductPercent,
      pointRule.pointValue
    ),
    notes: r.notes,
    items
  }
}

/* ==================== M15 轻量算价 ==================== */

export async function cartSummary(req) {
  await delay(80)
  const items = toSettleItems(req.items || [])
  let origin = 0
  let memberDiscount = 0
  for (const it of items) {
    origin += it.unitPrice * it.qty
    if (!it.combo && it.vipPrice != null && it.vipPrice > 0 && it.vipPrice < it.unitPrice) {
      memberDiscount += (it.unitPrice - it.vipPrice) * it.qty
    }
  }
  return { originAmount: origin, discountAmount: memberDiscount, payableAmount: origin - memberDiscount }
}

/* ==================== M16 下单 ★ ==================== */

export async function orderCreate(req, idemKey) {
  await delay(420)
  const preview = await cartPreview(req)

  const orderNo = 'O' + Date.now()
  // ★ 优惠分摊到行：会员价归各行，券按会员价后的应付额占比摊，且不落套餐行
  const lines = preview.items.map((it) => ({
    originAmount: it.unitPrice * it.qty,
    memberDiscount: (!it.combo && it.vipPrice != null && it.vipPrice > 0 && it.vipPrice < it.unitPrice)
      ? (it.unitPrice - it.vipPrice) * it.qty : 0,
    combo: it.combo
  }))
  const perLine = allocate(lines, preview.discountAmount)

  const orderItems = preview.items.map((it, i) => ({
    itemId: orderNo + '-' + (i + 1),
    dishId: it.dishId,
    dishName: it.dishName,
    emoji: it.emoji,
    bg: it.bg,
    qty: it.qty,
    unitPrice: it.unitPrice,
    vipPrice: it.vipPrice,
    isCombo: it.combo ? 1 : 0,
    skuName: it.skuName,
    specNames: it.specNames,
    originAmount: it.unitPrice * it.qty,
    discountAmount: perLine[i],
    payableAmount: it.unitPrice * it.qty - perLine[i]
  }))

  const payments = []
  if (preview.storedDeduct.principal > 0) {
    payments.push({ channel: 2, channelName: '储值本金', amount: preview.storedDeduct.principal })
  }
  if (preview.storedDeduct.gift > 0) {
    payments.push({ channel: 3, channelName: '储值赠送金', amount: preview.storedDeduct.gift })
  }
  if (preview.pointDeductAmount > 0) {
    payments.push({ channel: 4, channelName: '积分抵现', amount: preview.pointDeductAmount })
  }
  if (preview.wxpayAmount > 0) {
    payments.push({ channel: 1, channelName: '微信支付', amount: preview.wxpayAmount })
  }

  const needWxpay = preview.wxpayAmount > 0
  // Keep the legacy channel alias for Mock's asset bookkeeping, and expose the
  // M19 payment receipt fields consumed by the shared presentation adapter.
  for (const payment of payments) {
    Object.assign(payment, { payChannel: payment.channel, status: 0, refundedAmount: 0, paidAt: null })
  }

  /* ---- 组合支付的成败在这里：先冻结储值，不是直接扣 ---- */
  if (preview.storedDeduct.principal > 0 || preview.storedDeduct.gift > 0) {
    asset.stored.principal -= preview.storedDeduct.principal
    asset.stored.gift -= preview.storedDeduct.gift
    asset.stored.frozen += preview.storedDeduct.principal + preview.storedDeduct.gift
  }
  // 积分抵现是「下单即扣」（point_account 没有冻结字段）
  if (preview.pointDeduct > 0) {
    asset.point -= preview.pointDeduct
  }

  const order = {
    orderNo,
    shopId: shop.shopId,
    status: 1,
    statusName: '待支付',
    createdAt: formatNow(),
    paidAt: null,
    // D-FIX-03（api-contract 1.29.0）：待支付单的权威支付截止 = 建单时刻+15min，
    // 与服务端 create 的 payDeadline 同一口径、同一格式（ISO-8601 无偏移）。
    // 非待支付单（0 元单出生即已支付）无窗口 → null。
    payDeadline: needWxpay ? formatDeadline(new Date(Date.now() + 15 * 60 * 1000)) : null,
    originAmount: preview.originAmount,
    discountAmount: preview.discountAmount,
    payAmount: preview.payAmount,
    items: orderItems,
    payments,
    needWxpay,
    expireAt: Date.now() + 15 * 60 * 1000,
    idemKey
  }
  // Stored-only and legitimate zero-pay orders still need an actual local
  // confirmation: consume the frozen allocation and record the same receipt.
  if (!needWxpay) confirmMockPayment(order)
  orderDb.unshift(order)

  return {
    orderNo,
    payAmount: preview.payAmount,
    wxpayAmount: preview.wxpayAmount,
    needWxpay,
    expireAt: order.expireAt,
    payDeadline: order.payDeadline
  }
}

/* ==================== M17 加菜 ==================== */

export async function addDish(orderNo, items) {
  await delay(300)
  const order = orderDb.find((o) => o.orderNo === orderNo)
  if (!order) throw { code: 3002, msg: '订单不存在' }

  const addItems = toSettleItems(items)
  const r = settle(addItems, {
    member: true, couponDiscount: 0, cardDiscount: 0,
    pointBalance: asset.point, usePoint: 0,
    pointValue: pointRule.pointValue, maxDeductPercent: pointRule.maxDeductPercent,
    storedPrincipal: asset.stored.principal, storedGift: asset.stored.gift, useStored: false
  })

  const newItems = addItems.map((it, i) => ({
    itemId: orderNo + '-add-' + (i + 1),
    dishId: it.dishId,
    dishName: it.dishName,
    emoji: it.emoji,
    bg: it.bg,
    qty: it.qty,
    unitPrice: it.unitPrice,
    vipPrice: it.vipPrice,
    isCombo: it.combo ? 1 : 0,
    skuName: it.skuName,
    specNames: it.specNames,
    originAmount: it.unitPrice * it.qty,
    discountAmount: r.memberDiscount,
    payableAmount: it.unitPrice * it.qty - r.memberDiscount
  }))

  order.items = order.items.concat(newItems)
  order.originAmount += r.originAmount
  order.discountAmount += r.discountAmount
  order.payAmount += r.originAmount - r.memberDiscount
  order.needWxpay = true
  order.status = 1
  order.statusName = '待支付'
  order.payments.push({ channel: 1, channelName: '微信支付', amount: r.originAmount - r.memberDiscount })

  return { orderNo, addAmount: r.originAmount - r.memberDiscount, needWxpay: true }
}

/* ==================== M18 取消（★ 必须解冻储值 + 退积分） ==================== */

export async function cancelOrder(orderNo) {
  await delay(280)
  const order = orderDb.find((o) => o.orderNo === orderNo)
  if (!order) throw { code: 3002, msg: '订单不存在' }
  if (order.status === 5) return { orderNo, cancelled: true, repeated: true }
  if (order.status !== 1) throw { code: 3007, msg: '仅待支付订单可以取消' }

  // 储值解冻
  const frozenPrincipal = (order.payments.find((p) => p.channel === 2) || {}).amount || 0
  const frozenGift = (order.payments.find((p) => p.channel === 3) || {}).amount || 0
  if (frozenPrincipal || frozenGift) {
    asset.stored.frozen -= frozenPrincipal + frozenGift
    asset.stored.principal += frozenPrincipal
    asset.stored.gift += frozenGift
  }
  // 积分冲正
  const pointPaid = (order.payments.find((p) => p.channel === 4) || {}).amount || 0
  if (pointPaid > 0) {
    asset.point += Math.floor(pointPaid / pointRule.pointValue)
  }

  order.status = 5
  order.statusName = '已取消'
  order.payDeadline = null
  return { orderNo, cancelled: true, refundStored: frozenPrincipal + frozenGift, refundPoint: pointPaid }
}

/* ==================== M19 / M20 订单 ==================== */

export async function getOrder(orderNo) {
  await delay(180)
  const o = orderDb.find((x) => x.orderNo === orderNo)
  if (!o) throw { code: 3002, msg: '订单不存在' }
  return JSON.parse(JSON.stringify(o))
}

export async function orderList({ page = 1, pageSize = 20, statusGroup = 'all' } = {}) {
  await delay()
  const statuses = { pending: [1], ongoing: [2, 3], completed: [4], refund: [6, 7] }[statusGroup]
  const rows = statuses ? orderDb.filter(order => statuses.includes(order.status)) : orderDb
  return { total: rows.length, page, pageSize, records: rows.slice((page - 1) * pageSize, page * pageSize) }
}

/* ==================== M21 / M22 支付 ==================== */

export async function pay(orderNo) {
  await delay(200)
  const order = orderDb.find((o) => o.orderNo === orderNo)
  if (!order) throw { code: 3002, msg: '订单不存在' }
  if (isConfirmedMockOrder(order)) {
    return { needWxpay: false, paid: true }
  }
  if (order.status !== 1) throw { code: 3007, msg: '订单状态不允许支付，请查询原订单' }
  // 与后端 PrepayResult 同构（平铺，R07）：pkg 对应微信调起参数 package，
  // 映射统一在 common/payment.js 的 prepayParams 里做。
  return {
    paymentNo: 'P' + Date.now(),
    appId: 'wx-mock-appid',
    timeStamp: String(Date.now()),
    nonceStr: 'mocknonce',
    pkg: 'prepay_id=mock',
    signType: 'RSA',
    paySign: 'mock',
    expireAt: Date.now() + 10 * 60 * 1000
  }
}

/** Mock 专用：模拟微信支付成功回调（真环境由后端回调驱动） */
export async function mockPaySuccess(orderNo) {
  await delay(600)
  const order = orderDb.find((o) => o.orderNo === orderNo)
  if (!order) throw { code: 3002, msg: '订单不存在' }
  if (isConfirmedMockOrder(order)) return { paid: true, repeated: true }
  if (order.status !== 1) throw { code: 3007, msg: '订单状态不允许支付，请查询原订单' }
  return confirmMockPayment(order)
}

function isConfirmedMockOrder(order) {
  return [2, 3, 4].includes(order.status) &&
    Number.isSafeInteger(order.payAmount) && order.payAmount >= 0 &&
    typeof order.paidAt === 'string' && order.paidAt.trim() !== '' && Number.isFinite(Date.parse(order.paidAt))
}

function confirmMockPayment(order) {

  // 冻结 → 正式扣减
  const p = (order.payments.find((x) => x.channel === 2) || {}).amount || 0
  const g = (order.payments.find((x) => x.channel === 3) || {}).amount || 0
  asset.stored.frozen -= p + g

  // ★ 策略 A：积分基数 = 微信支付金额（储值/积分部分不计积分）
  // 换算用 pointPerYuan（每元积分数，与后端 pointsOf：元 × pointPerYuan 一致）
  const wx = (order.payments.find((x) => x.channel === 1) || {}).amount || 0
  const earned = Math.floor(wx / 100) * (pointRule.pointPerYuan || 1)
  if (earned > 0) asset.point += earned
  // 成长值与积分同基数
  const growth = Math.floor(wx / 100)
  if (growth > 0) asset.growth += growth

  order.status = 2
  order.statusName = '已支付'
  order.paidAt = formatDeadline(new Date())
  order.payDeadline = null
  order.earnedPoint = earned
  for (const payment of order.payments) {
    payment.status = 1
    payment.paidAt = order.paidAt
  }

  return { paid: true, earnedPoint: earned, earnedGrowth: growth }
}

export async function payStatus(orderNo) {
  await delay(120)
  const order = orderDb.find((o) => o.orderNo === orderNo)
  if (!order) throw { code: 3002, msg: '订单不存在' }
  // Unlike the page-facing Mock order status (+1), M22 always uses the backend
  // enum. Cancellation/refund states are not a successful payment poll result.
  return { orderNo, status: order.status - 1, statusName: order.statusName, paid: isConfirmedMockOrder(order) }
}

/* ==================== M23–M28 储值 ==================== */

export async function getStoredPlans() {
  await delay(150)
  return storedPlans
}

export async function getStoredAccount() {
  await delay(120)
  return { ...asset.stored }
}

export async function getStoredFlow() {
  await delay()
  return storedFlow
}

export async function storedRecharge(planId) {
  await delay(500)
  const plan = storedPlans.find((p) => p.planId === planId)
  if (!plan) throw { code: 3001, msg: '充值档位不存在' }
  asset.stored.principal += plan.amount
  asset.stored.gift += plan.gift
  return { rechargeNo: 'R' + Date.now(), amount: plan.amount, gift: plan.gift, balance: asset.stored }
}

/* ==================== M29–M31 积分 ==================== */

export async function getPointAccount() {
  await delay(120)
  return { balance: asset.point, totalEarned: pointAccount.totalEarned, totalUsed: pointAccount.totalUsed }
}

export async function getPointFlow() {
  await delay()
  return pointFlow
}

export async function getPointRule() {
  await delay(100)
  return pointRule
}

/* ==================== 成长值 ==================== */

export async function getGrowthFlow() {
  await delay()
  return growthFlow
}

/* ==================== M32 券包 ==================== */

export async function getCoupons({ status, page = 1, pageSize = 20 } = {}) {
  await delay()
  const rows = status == null ? coupons : coupons.filter(c => c.status === status + 1)
  return { records: rows.slice((page - 1) * pageSize, page * pageSize), total: rows.length, page, pageSize }
}

function formatNow() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/**
 * D-FIX-03：payDeadline 的 mock 序列化 —— 与服务端 LocalDateTime 同格式
 * （ISO-8601 无时区偏移、'T' 分隔、毫秒精度），让前端解析 shim 在 mock 态也走同一条路径。
 */
function formatDeadline(d) {
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}.${String(d.getMilliseconds()).padStart(3, '0')}`
}
