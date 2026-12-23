/**
 * 券本地资格与预估。服务端 M14/M16 仍是完整适用范围与核销金额的权威。
 *
 * <p>★ 两条最容易做错的：
 * <ol>
 *   <li><b>套餐不可叠加券</b>（DDL `coupon_template.exclude_combo` 默认 1）——
 *       整单全是套餐时这张券本就不该被选中；</li>
 *   <li>券的门槛基数算的是<b>会员价之后</b>的金额，不是原价。
 *       按原价判断会出现「看着满了 200 元，选券时提示未满」。</li>
 * </ol>
 *
 * @param {Array} items 结算行：[{ unitPrice, vipPrice, combo, qty }]
 * @param {Object} coupon 券模板/实例
 * @param {Date} now 当前时间（便于测试）
 * @returns {{usable:boolean, discountAmount:number, reason:string}}
 */
export function evalCoupon(items, coupon, now = new Date()) {
  if (!coupon) return { usable: false, discountAmount: 0, reason: '未选券' }
  if (coupon.type !== 1 && coupon.type !== 2) return { usable: false, discountAmount: 0, reason: '该券不可用于订单抵扣' }

  const validity = couponValidity(coupon, now)
  if (!validity.valid) return { usable: false, discountAmount: 0, reason: validity.reason, requiresServerCheck: validity.requiresServerCheck }

  const comboOnly = items.length > 0 && items.every((i) => i.combo)
  if (coupon.excludeCombo === 1 && comboOnly) {
    return { usable: false, discountAmount: 0, reason: '套餐不可叠加优惠券' }
  }

  // 券落在哪些行上：套餐不可叠加券时，只按非套餐行算
  const baseItems = coupon.excludeCombo === 1 ? items.filter((i) => !i.combo) : items
  let base = 0
  for (const it of baseItems) {
    const unit = (!it.combo && it.vipPrice != null && it.vipPrice > 0 && it.vipPrice < it.unitPrice)
      ? it.vipPrice : it.unitPrice
    base += unit * it.qty
  }

  if (coupon.threshold && base < coupon.threshold) {
    return { usable: false, discountAmount: 0, reason: `未满 ${coupon.threshold / 100} 元` }
  }

  let amount = 0
  if (coupon.type === 1) {
    amount = coupon.discountAmount || 0
  } else if (coupon.type === 2 && coupon.discountPercent) {
    // 折扣券：discountPercent = 80 表示打 8 折
    amount = Math.floor(base * (100 - coupon.discountPercent) / 100)
    if (coupon.maxDiscount > 0) amount = Math.min(amount, coupon.maxDiscount)
  }
  amount = Math.min(amount, base)

  return { usable: amount > 0, discountAmount: amount, reason: '' }
}

/** Parse a machine timestamp without borrowing the device timezone or display date. */
export function couponInstant(value) {
  if (value == null) return null
  if (typeof value === 'number') return Number.isFinite(value) && Number.isFinite(new Date(value).getTime()) ? value : NaN
  if (typeof value !== 'string') return NaN
  const match = value.match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|[+-]\d{2}:?\d{2})?$/)
  if (!match) return NaN
  const [, year, month, day, hour, minute, second = '0', fraction = '', zone] = match
  const parts = [year, month, day, hour, minute, second].map(Number)
  const date = new Date(0)
  date.setUTCFullYear(parts[0], parts[1] - 1, parts[2])
  date.setUTCHours(parts[3], parts[4], parts[5], Number(fraction.slice(0, 3).padEnd(3, '0')))
  if (date.getUTCFullYear() !== parts[0] || date.getUTCMonth() !== parts[1] - 1 || date.getUTCDate() !== parts[2]
    || date.getUTCHours() !== parts[3] || date.getUTCMinutes() !== parts[4] || date.getUTCSeconds() !== parts[5]) return NaN
  let offset = 8 * 60 // legacy no-zone LocalDateTime is Shanghai business time
  if (zone === 'Z') offset = 0
  else if (zone) {
    const digits = zone.slice(1).replace(':', ''), hours = Number(digits.slice(0, 2)), minutes = Number(digits.slice(2))
    if (hours > 23 || minutes > 59) return NaN
    offset = (hours * 60 + minutes) * (zone[0] === '-' ? -1 : 1)
  }
  return date.getTime() - offset * 60000
}

/** null validity is unknown, never a claim that a malformed expiry is valid. */
export function couponValidity(coupon, now = new Date()) {
  if (coupon.status === 2 || coupon.used) return { valid: false, reason: '已使用' }
  if (coupon.status === 3) return { valid: false, reason: '已过期' }
  if (coupon.status === 4) return { valid: false, reason: '已作废' }
  if ((coupon.status != null && coupon.status !== 1) || coupon.usable === false) return { valid: false, reason: coupon.disabledReason || '该券不可用' }
  const expires = couponInstant(coupon.expireAt)
  if (Number.isNaN(expires)) return { valid: null, reason: '有效期待核对', requiresServerCheck: true }
  if (expires != null && Number(now) >= expires) return { valid: false, reason: '已过期' }
  return { valid: true, reason: '' }
}
