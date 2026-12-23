const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const FINISHED = new Set(['PAID', 'REFUNDING', 'REFUNDED', 'CLOSED'])
const fields = ['requestId', 'rechargeNo', 'paymentNo', 'planId', 'rechargeAmount', 'giftAmount', 'state', 'paymentStatus', 'createdAt', 'expireAt', 'canResume', 'reasonCode']
export function safeRechargeView(view) {
  return Object.fromEntries(fields.map(key => [key, view?.[key] ?? null]))
}
export function rechargeFinished(view) { return FINISHED.has(view?.paymentStatus) }
export function rechargeScope(environment, appId, identity) {
  if (identity?.identityType !== 'MEMBER' || !identity.memberId) return null
  return JSON.stringify([environment, appId, identity.customerId || 'MEMBER', String(identity.memberId)])
}
export function newRechargeId() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
    const value = Math.floor(Math.random() * 16)
    return (c === 'x' ? value : (value & 3) | 8).toString(16)
  })
}

/** Durable intent only; signatures and tokens never enter storage. No automatic POST retry. */
export function createRechargeRecovery({ scope, storage, submit, query, isCurrent = () => true, uuid = newRechargeId }) {
  if (!scope) throw new Error('请先确认会员身份')
  const storageKey = `dining.recharge.v2.${scope}`
  let pending = storage.get(storageKey) || null
  let busy = false
  function valid(record) {
    return record?.schemaVersion === 2 && record.scope === scope && record.request?.contractVersion === 2
      && UUID.test(record.request.requestId) && /^[1-9][0-9]*$/.test(String(record.request.planId))
  }
  if (pending && !valid(pending)) throw new Error('原充值记录需核对，请保留记录并联系商户，暂不能新发起')
  function persist(record) {
    storage.set(storageKey, record)
    const read = storage.get(storageKey)
    if (JSON.stringify(read) !== JSON.stringify(record)) throw new Error('无法保存原充值请求，请检查设备存储后再试')
    pending = record
  }
  function accept(view) {
    if (!isCurrent()) return null
    if (!view || view.requestId !== pending.request.requestId) throw new Error('原充值回执不匹配，请重新查询')
    persist({ ...pending, view: safeRechargeView(view) })
    return view
  }
  async function guarded(operation) {
    if (busy || !isCurrent()) return null
    busy = true
    try { return await operation() } finally { busy = false }
  }
  async function read() {
    if (!pending || !isCurrent()) return null
    const result = await query(pending.request.requestId)
    return accept({ ...result, paymentParameters: null })
  }
  async function postOriginal() {
    if (!isCurrent()) return null
    // Reload before sending: never silently overwrite another page's unfinished intent.
    const stored = storage.get(storageKey)
    if (!valid(stored) || JSON.stringify(stored.request) !== JSON.stringify(pending.request)) throw new Error('原请求已变化，请重新进入查询')
    return accept(await submit({ ...pending.request }))
  }
  return {
    get pending() { return pending },
    get busy() { return busy },
    start(planId) { return guarded(async () => {
      const stored = storage.get(storageKey)
      if (stored && (!valid(stored) || !rechargeFinished(stored.view))) throw new Error('请先核对原充值结果')
      if (!/^[1-9][0-9]*$/.test(String(planId))) throw new Error('请选择有效充值档位')
      const requestId = uuid()
      if (!UUID.test(requestId)) throw new Error('无法创建充值请求编号')
      persist({ schemaVersion: 2, scope, request: { contractVersion: 2, requestId, planId: String(planId) }, createdAt: Date.now(), view: null })
      return postOriginal()
    }) },
    query() { return guarded(read) },
    resume() { return guarded(async () => {
      if (!pending) throw new Error('没有可恢复的原充值请求')
      let current
      try { current = await read() } catch (error) {
        if (error?.code !== 404) throw error
        // Explicit original-content retry after a safe 404 still uses the same durable key/body.
      }
      if (!isCurrent()) return null
      if (current && !current.canResume) return current
      return postOriginal()
    }) }
  }
}

export function rechargeStatus(view) {
  const financial = { PAID: '充值已入账', REFUNDING: '原充值退款处理中', REFUNDED: '原充值已退款', CLOSED: '原充值已关闭' }
  if (financial[view?.paymentStatus]) return financial[view.paymentStatus]
  const states = { PREPARING: '正在准备原充值', READY: '原充值待支付', BLOCKED: '当前不能继续支付', UNKNOWN: '正在核对原充值结果' }
  return states[view?.state] || '正在核对原充值结果'
}
