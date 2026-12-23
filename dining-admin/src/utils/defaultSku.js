const id = value => typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n
const invalid = () => new Error('菜品配置返回不完整，请刷新核对')

export function defaultSkuView(value, context, dishId) {
  const dish = value?.dish
  if (!id(dishId) || !dish || dish.id !== dishId || dish.shopId !== context.shopId || dish.merchantId !== context.tenantId
    || typeof dish.name !== 'string' || !Array.isArray(value.specs) || !Array.isArray(value.skus)) throw invalid()
  const children = [...value.specs, ...value.skus]
  if (children.some(row => !row || !id(row.id) || row.dishId !== dishId || row.merchantId !== context.tenantId)
    || new Set(value.specs.map(row => row.id)).size !== value.specs.length || new Set(value.skus.map(row => row.id)).size !== value.skus.length) throw invalid()
  if (dish.type !== 1) return { state: 'UNSUPPORTED', reason: '此入口只支持普通菜品，套餐请使用套餐配置。' }
  if (value.specs.some(row => row.status !== 0)) return { state: 'UNSUPPORTED', reason: '该菜品有启用规格或规格状态待核对，不能配置标准份。' }
  if (!value.skus.length) return { state: 'MISSING', reason: '' }
  const sku = value.skus[0]
  if (value.skus.length !== 1 || sku.specSignature !== '' || sku.priceDelta !== 0 || sku.status !== 1
    || !(sku.skuCode === null || typeof sku.skuCode === 'string' && [...sku.skuCode].length <= 64))
    return { state: 'UNSUPPORTED', reason: '当前规格、加价或启用状态不适用标准份配置，请先核对原配置。' }
  return { state: 'CONFIGURED', reason: '', sku }
}

export function validateDefaultSkuResult(value, context, dishId) {
  if (!value || Object.keys(value).sort().join(',') !== 'created,dishId,priceDelta,shopId,skuCode,skuId,specSignature,status'
    || value.dishId !== dishId || value.shopId !== context.shopId || !id(value.skuId)
    || value.specSignature !== '' || value.priceDelta !== 0 || value.status !== 1 || typeof value.created !== 'boolean'
    || !(value.skuCode === null || typeof value.skuCode === 'string' && [...value.skuCode].length <= 64)) throw invalid()
  return value
}

// A local UNKNOWN marker has no server request key and cannot establish original success.
const volatile = new Map()
let lastStartedAt = 0
function markerKey(scope, dishId) { return 'default-sku-unknown:v1:' + JSON.stringify([scope.environment, scope.tenantId, scope.actorId, scope.shopId, dishId]) }
function disk() { try { return globalThis.sessionStorage } catch { return null } }
export function readDefaultSkuUnknown(scope, dishId) {
  const key = markerKey(scope, dishId)
  if (volatile.has(key)) return volatile.get(key)
  try {
    const value = JSON.parse(disk()?.getItem(key) || 'null')
    if (value?.state === 'UNKNOWN' && Number.isSafeInteger(value.startedAt) && value.startedAt > 0) {
      volatile.set(key, value); return value
    }
  } catch { /* Optional persistence; an unreadable marker never proves success. */ }
  return null
}
export function markDefaultSkuUnknown(scope, dishId) {
  const value = { state: 'UNKNOWN', startedAt: lastStartedAt = Math.max(Date.now(), lastStartedAt + 1) }
  const key = markerKey(scope, dishId); volatile.set(key, value)
  try { disk()?.setItem(key, JSON.stringify(value)) } catch { /* Retain in this tab's memory. */ }
  return value
}
export function clearDefaultSkuUnknown(scope, dishId, marker) {
  const key = markerKey(scope, dishId)
  if (readDefaultSkuUnknown(scope, dishId)?.startedAt !== marker?.startedAt) return
  volatile.delete(key)
  try { disk()?.removeItem(key) } catch { /* A stale disk marker is conservative on reopening. */ }
}
