/** A pending money operation keeps its exact request and key until it is reconciled. */
export function operationKey(prefix) {
  return `${prefix}-${crypto.randomUUID()}`
}

export function moneyToFen(value) {
  const text = String(value ?? '').trim()
  if (!/^\d+(?:\.\d{1,2})?$/.test(text)) throw new Error('金额必须为非负数，最多两位小数')
  const [whole, fraction = ''] = text.split('.')
  const result = Number(whole) * 100 + Number(fraction.padEnd(2, '0'))
  if (!Number.isSafeInteger(result)) throw new Error('金额超出可处理范围')
  return result
}

export function readOperation(key, kind, tableId) {
  const raw = sessionStorage.getItem(key)
  if (!raw) return null
  const value = JSON.parse(raw)
  if (kind && (value?.version !== 3 || value.kind !== kind)) throw new Error('旧资金记录需要人工核对')
  if (kind && (!value.key || (['checkout', 'refund'].includes(kind) && !value.tableId) || (tableId != null && String(value.tableId) !== String(tableId)))) throw new Error('原资金记录对象不一致，记录已保留')
  if (kind === 'kitchen-refund' && (!value.itemId || !value.body || typeof value.body !== 'object')) throw new Error('原厨房退款请求不完整，记录已保留')
  if (kind === 'checkout' && (!Array.isArray(value.remainingOrderNos) || !Array.isArray(value.completed)
    || (value.current && (!value.current.idemKey || !value.current.body?.orderNo || !Array.isArray(value.current.body.payments))))) throw new Error('原收款请求不完整，记录已保留')
  if (kind === 'refund' && (!Array.isArray(value.requests) || !Array.isArray(value.completed) || !Number.isInteger(value.index)
    || value.requests.some(entry => !entry?.idemKey || !entry.body?.orderNo))) throw new Error('原退款请求不完整，记录已保留')
  return value
}

export function saveOperation(key, value) {
  // Persist before submitting: a reload must not turn a retry into another cash handover.
  const previous = sessionStorage.getItem(key)
  if (previous && previous !== JSON.stringify(value)) {
    let old
    try { old = JSON.parse(previous) } catch { throw new Error('旧资金记录无法识别，禁止覆盖') }
    if (old && (!old.context || old.key !== value?.key)) {
      const archive = `${key}:preserved:${old.key || 'legacy'}`
      if (!sessionStorage.getItem(archive)) sessionStorage.setItem(archive, previous)
    }
  }
  sessionStorage.setItem(key, JSON.stringify(value))
}

export function clearOperation(key) {
  sessionStorage.removeItem(key)
}
