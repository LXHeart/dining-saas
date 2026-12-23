/** Display-only projection of the server quote. The proof remains opaque. */
const amountFields = ['originAmount', 'discountAmount', 'pointAmount', 'pointUsed', 'storedPrincipalAmount', 'storedGiftAmount', 'wxpayAmount', 'payAmount', 'maxPointUsable']
const integer = value => Number.isSafeInteger(value) && value >= 0
const id = value => typeof value === 'string' && /^[1-9][0-9]*$/.test(value)
const clone = value => JSON.parse(JSON.stringify(value))
const rowKey = row => JSON.stringify([String(row.dishId), row.skuId == null ? null : String(row.skuId), [...new Set((row.specIds || []).map(String))].sort()])
function selection(items) {
  const rows = new Map()
  for (const row of items) {
    if (!Number.isSafeInteger(row.qty) || row.qty <= 0) throw new Error('报价菜品数量不完整，请重新核对')
    const key = rowKey(row), qty = (rows.get(key) || 0) + row.qty
    if (!Number.isSafeInteger(qty)) throw new Error('报价菜品数量超限')
    rows.set(key, qty)
  }
  return JSON.stringify([...rows].sort(([a], [b]) => a < b ? -1 : a > b ? 1 : 0))
}
export function quoteSnapshot(data, request, requestId) {
  const q = data?.quote
  if (q?.version !== 1 || q.requestId !== requestId || typeof q.proof !== 'string'
    || !q.proof.length || q.proof.length > 4096 || !/^[\x21-\x7e]+$/.test(q.proof)
    || !Array.isArray(q.items) || !q.items.length || !Array.isArray(data.lines) || !Array.isArray(data.notes)
    || data.notes.some(note => typeof note !== 'string') || amountFields.some(field => !integer(data[field]))
    || data.lines.some(line => typeof line?.source !== 'string' || !integer(line.amount))) {
    throw new Error('服务端报价凭证或金额回执不完整，请重新核对')
  }
  for (const row of q.items) {
    if (!id(row.dishId) || !(row.skuId === null || id(row.skuId)) || !Array.isArray(row.specIds) || row.specIds.some(value => !id(value))
      || new Set(row.specIds).size !== row.specIds.length || typeof row.dishName !== 'string'
      || !(row.specText === null || typeof row.specText === 'string') || !integer(row.unitOriginAmount)
      || !(row.unitMemberAmount === null || integer(row.unitMemberAmount))) throw new Error('服务端报价菜品回执不完整，请重新核对')
  }
  const amountTotal = q.items.reduce((sum, row) => sum + row.qty * row.unitOriginAmount, 0)
  if (selection(q.items) !== selection(request.items) || new Set(q.items.map(rowKey)).size !== q.items.length
    || !integer(amountTotal) || amountTotal !== data.originAmount
    || data.originAmount - data.discountAmount !== data.payAmount
    || data.pointAmount + data.storedPrincipalAmount + data.storedGiftAmount + data.wxpayAmount !== data.payAmount) {
    throw new Error('服务端报价与本次选餐或金额构成不一致，请重新核对')
  }
  return clone({ items: q.items, ...Object.fromEntries(amountFields.map(field => [field, data[field]])), lines: data.lines, notes: data.notes })
}
export function quoteDifferences(before, after) {
  if (!after) return []
  if (!before) return ['原报价明细未保存，请逐项核对本次报价后再次确认']
  const result = [], price = value => value == null ? '不适用' : `¥${(value / 100).toFixed(2)}`
  const rows = new Map(before.items.map(row => [rowKey(row), [row, null]]))
  for (const row of after.items) { const key = rowKey(row); rows.set(key, [rows.get(key)?.[0], row]) }
  for (const [oldRow, newRow] of rows.values()) {
    const label = (newRow || oldRow).dishName + ((newRow || oldRow).specText ? `（${(newRow || oldRow).specText}）` : '')
    if (!oldRow || !newRow) result.push(`${label}：${oldRow ? '原选择' : '未选择'} → ${newRow ? `本次 ×${newRow.qty}` : '本次未选择'}`)
    else {
      if (oldRow.qty !== newRow.qty) result.push(`${label}数量：${oldRow.qty} → ${newRow.qty}`)
      if (oldRow.unitOriginAmount !== newRow.unitOriginAmount) result.push(`${label}单价：${price(oldRow.unitOriginAmount)} → ${price(newRow.unitOriginAmount)}`)
      if (oldRow.unitMemberAmount !== newRow.unitMemberAmount) result.push(`${label}会员单价：${price(oldRow.unitMemberAmount)} → ${price(newRow.unitMemberAmount)}`)
      if (oldRow.dishName !== newRow.dishName || oldRow.specText !== newRow.specText) result.push(`菜品说明：${oldRow.dishName} ${oldRow.specText || ''} → ${newRow.dishName} ${newRow.specText || ''}`)
    }
  }
  const labels = { originAmount: '商品合计', discountAmount: '优惠合计', pointAmount: '积分抵现', pointUsed: '使用积分', storedPrincipalAmount: '储值本金', storedGiftAmount: '储值赠送金', wxpayAmount: '微信支付', payAmount: '应付金额', maxPointUsable: '可用积分上限' }
  for (const field of amountFields) if (before[field] !== after[field]) {
    const display = value => ['pointUsed', 'maxPointUsable'].includes(field) ? `${value} 分` : price(value)
    result.push(`${labels[field]}：${display(before[field])} → ${display(after[field])}`)
  }
  if (JSON.stringify(before.lines) !== JSON.stringify(after.lines)) {
    const display = lines => lines.map(line => `${line.source} ${price(line.amount)}`).join('、') || '无'
    result.push(`优惠明细：${display(before.lines)} → ${display(after.lines)}`)
  }
  if (JSON.stringify(before.notes) !== JSON.stringify(after.notes)) result.push(`报价说明：${before.notes.join('；') || '无'} → ${after.notes.join('；') || '无'}`)
  return result
}
/** Compare selection semantics only; proof, display metadata and remark are not selected dishes. */
export function sameCheckoutSelection(a, b) {
  return a?.sessionNo === b?.sessionNo && selection(a.items) === selection(b.items)
    && (a.couponNo || '') === (b.couponNo || '') && (a.usePoint || 0) === (b.usePoint || 0) && !!a.useStored === !!b.useStored
}
