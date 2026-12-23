/** One unresolved configuration write per original account/shop/operation target. Never auto-replays. */
export function configurationJournal(scope, domain, target = '', storage = localStorage) {
  const identity = [scope.environment, scope.tenantId, scope.actorId, scope.shopId]
  if (identity.some(value => typeof value !== 'string' || !value)) throw new Error('配置所属账号与门店未核对')
  const key = ['dining-config-v1', ...identity, domain, target].map(encodeURIComponent).join(':')
  return {
    read() {
      const raw = storage.getItem(key)
      if (!raw) return null
      const value = JSON.parse(raw)
      if (value?.version !== 1 || typeof value.id !== 'string' || !value.body || typeof value.body !== 'object' || Array.isArray(value.body)) throw new Error('原配置请求记录待核对')
      return value
    },
    save(body) {
      if (this.read()) throw new Error('已有原配置请求待核对，请重新读取后处理')
      const value = { version: 1, id: crypto.randomUUID(), body: JSON.parse(JSON.stringify(body)) }
      storage.setItem(key, JSON.stringify(value))
      return value
    },
    clear(id) {
      const current = this.read()
      if (current?.id === id) storage.removeItem(key)
    },
  }
}

/** Configuration IDs are exact positive int64 values; never repair an unsafe JSON number. */
export function configurationId(value, allowLegacyNumber = false) {
  if (allowLegacyNumber && typeof value === 'number' && Number.isSafeInteger(value) && value > 0) value = String(value)
  const maximum = '9223372036854775807'
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value) || value.length > maximum.length
    || (value.length === maximum.length && value > maximum)) throw new Error('区域或桌台标识未核对')
  return value
}

export function configurationRejected(error) {
  return [1000, 1001, 2001, 2002, 2003, 2004, 3000, 3013, 3014].includes(Number(error?.code))
}

export function stockView(value, skuId, stockDate = '') {
  const integer = value => Number.isSafeInteger(value) && value >= 0
  if (!value || value.skuId !== skuId || !/^\d{4}-\d{2}-\d{2}$/.test(value.stockDate)
    || (stockDate && value.stockDate !== stockDate) || !integer(value.soldQty)
    || !(value.totalQty === null && value.version === null || integer(value.totalQty) && integer(value.version))) {
    throw new Error('日限量返回内容未核对，请重新读取')
  }
  return { skuId: value.skuId, stockDate: value.stockDate, totalQty: value.totalQty, soldQty: value.soldQty, version: value.version }
}

export function stockSkus(value, scope, dishId) {
  if (value?.dish?.id !== dishId || value.dish.merchantId !== scope.tenantId || value.dish.shopId !== scope.shopId || !Array.isArray(value.skus)) throw new Error('菜品归属未核对，请重新读取')
  return value.skus.map(sku => {
    if (typeof sku.id !== 'string' || !/^\d+$/.test(sku.id) || sku.dishId !== dishId || sku.merchantId !== scope.tenantId) throw new Error('规格归属未核对，请重新读取')
    return { id: sku.id, label: `${typeof sku.specSignature === 'string' && sku.specSignature.trim() ? sku.specSignature : '标准份'}${sku.status === 1 ? '' : '（已停用）'}` }
  })
}

export function tableConfigurationRows(values, scope) {
  if (!Array.isArray(values)) throw new Error('桌台配置列表未核对')
  return values.map(value => {
    if (configurationId(value.tableId) !== value.tableId || value.shopId !== scope.shopId
      || typeof value.tableNo !== 'string' || !Number.isInteger(value.seats) || value.seats < 1
      || ![0, 1, 2, 3].includes(value.status) || !(value.areaId === null || configurationId(value.areaId) === value.areaId)) throw new Error('桌台配置归属或内容未核对')
    return { tableId: value.tableId, shopId: value.shopId, tableNo: value.tableNo, seats: value.seats, areaId: value.areaId, status: value.status }
  })
}
