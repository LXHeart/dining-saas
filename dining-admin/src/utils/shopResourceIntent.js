const id = value => typeof value === 'string' && /^[1-9]\d*$/.test(value)
const version = value => typeof value === 'string' && /^(0|[1-9]\d*)$/.test(value)
const operations = new Set(['CREATE', 'UPDATE', 'HOURS', 'ARCHIVE', 'RESTORE'])
const fail = () => { throw new Error('原门店申请无法核对，请保留记录并联系负责人；未发起新操作') }

// One durable entry per intent: another tab or a later draft cannot replace an unknown request.
export function createShopJournal(storage, { environment, tenantId, actorId }) {
  if (!environment || !id(tenantId) || !id(actorId)) throw new Error('当前门店管理身份未就绪')
  const scope = JSON.stringify([environment, tenantId, actorId])
  const prefix = `shop-resource:v2:${encodeURIComponent(scope)}:`
  function validate(entry) {
    if (!entry || entry.version !== 2 || entry.scope !== scope || !operations.has(entry.operation)
      || !/^[A-Za-z0-9_-]{1,64}$/.test(entry.body?.requestId || '') || entry.body.contractVersion !== 2
      || (entry.operation === 'CREATE' ? entry.target !== null : !id(entry.target) || !version(entry.body.expectedVersion))) fail()
    return entry
  }
  const key = entry => prefix + [entry.operation, entry.target || 'new', entry.body.requestId].join(':')
  function all() {
    const entries = []
    for (let i = 0; i < storage.length; i++) {
      const name = storage.key(i)
      if (!name?.startsWith(prefix)) continue
      let entry
      try { entry = validate(JSON.parse(storage.getItem(name))) } catch { fail() }
      if (key(entry) !== name) fail()
      entries.push(entry)
    }
    return entries
  }
  function exact(entry) {
    validate(entry)
    if (storage.getItem(key(entry)) !== JSON.stringify(entry)) fail()
  }
  function remove(entry) {
    exact(entry)
    storage.removeItem(key(entry))
    if (storage.getItem(key(entry)) !== null) fail()
  }
  return {
    all, exact,
    save(operation, target, body) {
      if (all().some(entry => entry.operation === operation && entry.target === target)) throw new Error('此门店还有原申请需要核对，请先恢复原申请')
      const entry = validate({ version: 2, scope, operation, target, body: JSON.parse(JSON.stringify(body)) })
      const raw = JSON.stringify(entry)
      storage.setItem(key(entry), raw)
      exact(entry)
      return entry
    },
    complete(entry, receipt) { validateShopReceipt(entry, receipt); remove(entry) },
    // Only a completed business rejection followed by NOT_FOUND permits discarding an intent.
    discardRejected(entry, code, result) {
      if (![1000, 1001, 3011, 3012, 3013, 3014].includes(code)
        || result?.state !== 'NOT_FOUND' || result.operation !== entry.operation || result.requestId !== entry.body.requestId) fail()
      remove(entry)
    },
  }
}

export function validateShopReceipt(entry, receipt) {
  if (!receipt || receipt.contractVersion !== 2 || receipt.operation !== entry.operation
    || receipt.requestId !== entry.body.requestId || !id(receipt.shopId) || !version(receipt.resourceVersion)
    || !version(receipt.entitlementVersion) || !['OPENED', 'ARCHIVED', 'UNVERIFIED'].includes(receipt.lifecycle)
    || ![0, 1].includes(receipt.status) || ![0, 1].includes(receipt.businessStatus)
    || typeof receipt.completedAt !== 'number' || !Number.isSafeInteger(receipt.completedAt)
    || receipt.quota?.resource !== 'SHOP' || typeof receipt.replayed !== 'boolean') fail()
  if (entry.operation === 'CREATE') {
    if (receipt.resourceVersion !== '1' || receipt.lifecycle !== 'OPENED' || receipt.status !== 1 || receipt.businessStatus !== 0) fail()
  } else if (receipt.shopId !== entry.target || BigInt(receipt.resourceVersion) !== BigInt(entry.body.expectedVersion) + 1n) fail()
  if (['ARCHIVE', 'RESTORE'].includes(entry.operation)) {
    if (!Number.isSafeInteger(receipt.openedAt) || receipt.openedAt > receipt.completedAt || receipt.businessStatus !== 0) fail()
    if (entry.operation === 'ARCHIVE' && (receipt.lifecycle !== 'ARCHIVED' || receipt.archivedAt !== receipt.completedAt || BigInt(receipt.resourceVersion) < 2n)) fail()
    if (entry.operation === 'RESTORE' && (receipt.lifecycle !== 'OPENED' || receipt.archivedAt !== null || BigInt(receipt.resourceVersion) < 3n)) fail()
  }
  return receipt
}

export const shopOperationName = operation => ({ CREATE: '新建门店', UPDATE: '修改门店', HOURS: '修改营业时段', ARCHIVE: '归档门店', RESTORE: '恢复门店' })[operation] || '门店操作'
export const shopLifecycleName = value => ({ OPENED: '已开通', ARCHIVED: '已归档', UNVERIFIED: '来源待核对' })[value] || '状态待核对'
const blockerNames = { ACTIVE_SESSION: '仍在使用的桌台会话', UNSETTLED_ORDER: '待结算订单', UNCONFIRMED_PAYMENT: '待确认支付', UNFINISHED_FULFILLMENT: '未完成出餐', PENDING_REFUND: '待处理退款', PENDING_COMPENSATION: '待核对支付或补偿', UNKNOWN_BUSINESS_STATE: '业务状态待核对' }
export const shopBlockerName = kind => blockerNames[kind] || '待核对事项'
export function validateArchivePreview(value, shop) {
  if (!value || value.shopId !== shop.id || value.resourceVersion !== shop.resourceVersion
    || typeof value.canArchive !== 'boolean' || !Number.isSafeInteger(value.evaluatedAt) || !Array.isArray(value.blockers)
    || value.canArchive !== (value.blockers.length === 0)) throw new Error('归档检查与当前门店版本不一致，请重新检查')
  const kinds = new Set()
  for (const item of value.blockers) {
    if (!item || !Object.hasOwn(blockerNames, item.kind) || kinds.has(item.kind)
      || !['BLOCKING', 'UNKNOWN'].includes(item.status) || (item.count !== null && (!Number.isSafeInteger(item.count) || item.count <= 0))) throw new Error('归档待办信息不完整，请重新检查')
    kinds.add(item.kind)
  }
  return value
}
export function shopFailure(error) {
  return ({ 1000: '填写内容不符合要求，请核对后重新填写', 1001: '请补齐必填内容', 2003: '当前账号无权执行此操作',
    3011: '当前服务限制新增或启用；资料维护与停止接单仍可按权限办理', 3012: '门店额度已用完，请先核对当前额度',
    3013: '门店来源、额度、归档待办或原申请需要核对，请先查询原结果', 3014: '门店版本或原申请内容已变化，请刷新详情并核对原结果' })[error?.code]
    || '暂时无法确认结果，请检查连接后查询原申请'
}
