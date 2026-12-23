// Presentation only: an allocation created with an order is not a payment receipt.
const validAmount = value => Number.isSafeInteger(value) && value >= 0
const hasPaidAt = value => typeof value === 'string' && value.trim() !== '' && Number.isFinite(Date.parse(value))
const absentPaidAt = value => value === null || value === ''
const amountText = value => validAmount(value) ? '¥' + (value / 100).toFixed(2) : '—'

export function orderPaymentDisplay(order = {}) {
  const amountValid = validAmount(order.payAmount)
  let kind = 'unknown'
  if (amountValid && order.status === 0 && absentPaidAt(order.paidAt)) kind = 'pending'
  if (amountValid && [1, 2, 3, 5, 6].includes(order.status) && hasPaidAt(order.paidAt)) kind = 'paid'
  // Cancelled orders can still receive late collection followed by compensation.
  if (amountValid && order.status === 4) kind = 'cancelled'
  const label = kind === 'pending' ? '应付' : kind === 'paid' ? '原支付金额' : '订单金额'
  const rows = (Array.isArray(order.payments) ? order.payments : []).map((row, index) => {
    const p = row && typeof row === 'object' ? row : {}
    const refundValid = validAmount(p.refundedAmount) && p.refundedAmount <= p.amount
    const valid = [1, 2, 3, 4, 5].includes(p.payChannel) && validAmount(p.amount) && refundValid
    const pending = kind === 'pending' && valid && p.status === 0 && absentPaidAt(p.paidAt) && p.refundedAmount === 0
    const confirmed = kind === 'paid' && valid && hasPaidAt(p.paidAt) && (
      (p.status === 1 && p.refundedAmount === 0) ||
      // A failed refund rollback retains status 2 even when its refund sum returns to zero.
      (p.status === 2 && p.refundedAmount < p.amount) ||
      (p.status === 3 && p.refundedAmount === p.amount)
    )
    return {
      key: String(p.payChannel ?? 'unknown') + '-' + index,
      channelName: p.channelName || '未知渠道',
      amountText: amountText(p.amount),
      stateText: pending ? '待支付' : confirmed ? '已确认支付' : '付款状态待核对',
      refundText: confirmed && p.refundedAmount > 0 ? '退款记录 ' + amountText(p.refundedAmount) + '（到账结果请核对原渠道）' : ''
    }
  })
  return {
    kind, label, amountText: amountText(order.payAmount),
    notice: kind === 'unknown' ? '付款状态待核对' : '',
    channelsTitle: kind === 'pending' ? '预计付款构成' : kind === 'paid' ? '原付款构成' : '付款记录待核对',
    // A reset allocation on a cancelled order cannot describe its late collection.
    rows: kind === 'cancelled' ? [] : rows
  }
}
