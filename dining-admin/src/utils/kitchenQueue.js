const ACTIONS = new Set(['ACCEPT_TICKET', 'FINISH_ITEM', 'FINISH_TICKET'])
const id = value => typeof value === 'string' && /^\d+$/.test(value)
export const kitchenScope = context => `${context.tenantId}:${context.actorId}:${context.shopId}`
export function kitchenCommand(context, ticket, action, itemId, uuid = () => crypto.randomUUID()) {
  if (!ACTIONS.has(action) || !id(String(ticket.id)) || String(ticket.shopId) !== context.shopId || (action === 'FINISH_ITEM' && !id(String(itemId)))) throw new Error('厨房对象与当前门店不一致')
  const targetId = action === 'FINISH_ITEM' ? String(itemId) : String(ticket.id)
  const path = action === 'FINISH_ITEM' ? `/admin/kitchen/item/${targetId}/finish` : `/admin/kitchen/order/${targetId}/${action === 'ACCEPT_TICKET' ? 'accept' : 'finish'}`
  return { version: 1, commandId: uuid(), tenantId: context.tenantId, actorId: context.actorId, shopId: context.shopId,
    ticketId: String(ticket.id), itemId: action === 'FINISH_ITEM' ? targetId : null, action, targetKey: `${action}:${targetId}`,
    method: 'POST', path, body: null, baselineStatus: ticket.serverStatus, baselineUpdatedAt: ticket.updatedAt || null,
    createdAt: Date.now(), updatedAt: Date.now(), lastError: '' }
}
function verifyCommand(context, command) {
  const expected = kitchenCommand(context, { id: command.ticketId, shopId: command.shopId }, command.action, command.itemId, () => command.commandId)
  if (command.version !== 1 || command.tenantId !== context.tenantId || command.actorId !== context.actorId || command.path !== expected.path || command.method !== 'POST' || command.body !== null) throw new Error('原离线操作格式待核对，未自动执行')
}
/** A missing/forbidden snapshot is never a terminal success. */
export function kitchenOutcome(command, snapshot) {
  const ticket = snapshot?.ticket
  if (!ticket || String(ticket.id) !== command.ticketId || String(ticket.shopId) !== command.shopId || !Array.isArray(snapshot.items)) throw new Error('厨房单核对结果与原目标不一致')
  if (ticket.status === 3) return '服务端已取消原厨房单'
  if (ticket.status === 2) return '服务端已完成原厨房单'
  if (![0, 1].includes(ticket.status)) throw new Error('厨房单状态无法确认')
  if (command.action === 'ACCEPT_TICKET') return ticket.status === 1 ? '服务端已接单' : null
  if (command.action === 'FINISH_TICKET') return null
  const item = snapshot.items.find(row => String(row.id) === command.itemId)
  if (!item || String(item.kitchenOrderId) !== command.ticketId) throw new Error('原菜品明细待核对，操作已保留')
  return item.status === 2 ? '服务端已确认出品' : item.status === 3 ? '原菜品已退菜' : null
}

/** All network writes pass through one durable FIFO and are confirmed by a new read. */
export function createKitchenQueue({ context, storage, api, active, onChange = () => {}, onResolved = () => {}, owner = crypto.randomUUID() }) {
  const scope = kitchenScope(context)
  let draining = null, stopped = false
  const live = () => !stopped && active()
  const refresh = async () => { const list = await storage.list(scope); if (live()) onChange(list); return list }
  async function drainLoop() {
    if (!live() || !(await storage.claim(scope, owner))) return
    let leaseLost = false
    const renew = setInterval(() => { storage.claim(scope, owner).then(ok => { if (!ok) leaseLost = true }).catch(() => { leaseLost = true }) }, 10000)
    const eligible = () => live() && !leaseLost
    try {
      while (eligible()) {
        const commands = await refresh(), command = commands[0]
        if (!command || !eligible() || ['FAILED', 'BLOCKED_AUTH'].includes(command.state)) break
        let resolved = null
        try {
          verifyCommand(context, command)
          let snapshot = await api.snapshot(command.ticketId)
          if (!eligible()) break
          let outcome = kitchenOutcome(command, snapshot)
          if (!outcome) {
            // SENDING survives a killed tab as an unresolved original operation.
            await storage.update(scope, owner, command.commandId, { state: 'SENDING', attempts: command.attempts + 1 })
            if (!eligible() || !(await storage.claim(scope, owner)) || !eligible()) break
            await api.execute(command)
            if (!eligible()) break
            snapshot = await api.snapshot(command.ticketId)
            if (!eligible()) break
            outcome = kitchenOutcome(command, snapshot)
            if (!outcome) throw new Error('服务端状态尚未确认，原操作已保留')
          }
          await storage.update(scope, owner, command.commandId, { state: 'RESOLVED', lastError: '', outcome })
          resolved = { snapshot, outcome }
        } catch (error) {
          if (!eligible()) break
          const latest = (await storage.list(scope)).find(row => row.commandId === command.commandId)
          if (!latest || !eligible()) break
          const attempts = Math.max(latest.attempts, command.attempts + 1)
          const auth = [2001, 2002, 2003, 2004].includes(error.code)
          await storage.update(scope, owner, command.commandId, { state: auth ? 'BLOCKED_AUTH' : attempts >= 3 ? 'FAILED' : 'UNKNOWN', attempts, lastError: error.message || '结果未确认' })
          await refresh()
          if (auth || attempts >= 3) break
          // Subsequent attempt starts with GET, never an unconditional POST replay.
        }
        // Display refresh is awaited, but cannot reclassify an already persisted outcome.
        if (resolved && live()) await onResolved(command, resolved.snapshot, resolved.outcome)
      }
    } finally { clearInterval(renew); await storage.release(scope, owner); await refresh() }
  }
  return {
    scope, load: refresh,
    enqueue: async entries => { if (!live()) throw new Error('页面上下文已变化'); entries.forEach(entry => verifyCommand(context, entry)); await storage.enqueue(scope, entries); return refresh() },
    drain: () => draining ||= drainLoop().finally(() => { draining = null }),
    retry: async commandId => {
      if (draining) await draining
      if (!live() || !(await storage.claim(scope, owner))) return
      try { await storage.update(scope, owner, commandId, { state: 'UNKNOWN', attempts: 0, lastError: '' }) }
      finally { await storage.release(scope, owner) }
      await refresh()
    },
    stop: () => { stopped = true },
  }
}
