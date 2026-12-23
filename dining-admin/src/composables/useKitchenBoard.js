import { computed, ref } from 'vue'
import { api, API_BASE, requireShopContext, isCurrentContext, kitchenCard } from '@/api/index.js'
import { createKitchenStorage } from '@/utils/kitchenStorage.js'
import { createKitchenQueue, kitchenCommand, kitchenScope } from '@/utils/kitchenQueue.js'
import { createKitchenConnection } from '@/utils/kitchenConnection.js'

export function useKitchenBoard({ active, onNotice, onRevoked }) {
  const context = requireShopContext(), storage = createKitchenStorage(), scope = kitchenScope(context)
  const rows = ref([]), queue = ref([]), error = ref(''), loading = ref(false), lastSync = ref(0)
  const offline = ref(true), reconnecting = ref(false), offlineSince = ref(Date.now())
  let stopped = false, fetching = null, queuedRefresh = false, periodic = null, invalidation = 0, onlinePublished = false
  const live = () => !stopped && active() && isCurrentContext(context)
  const engine = createKitchenQueue({ context, storage, api: api.kitchen, active: live,
    // The scoped HTTP snapshot authorizes replay independently of push health.
    onChange: list => { queue.value = list },
    onResolved: async (command, snapshot, outcome) => {
      if (!live()) return
      // A confirmation snapshot proves the command outcome, not the newest display.
      // Invalidate an older list round and use the sole publisher without draining ourselves.
      invalidation++
      try { await fetchBoard() }
      catch (failure) { if (live()) error.value = `原操作已确认，厨房状态待同步：${failure.message || '连接失败'}` }
      if (live()) onNotice(`${snapshot.ticket.tableNoSnapshot || '原厨房单'} · ${outcome}`)
    },
  })
  const orders = computed(() => {
    const projected = JSON.parse(JSON.stringify(rows.value))
    for (const command of queue.value) {
      const row = projected.find(row => row.id === command.ticketId)
      if (!row || ['done', 'canceled'].includes(row.status)) continue
      if (command.action === 'ACCEPT_TICKET') row.status = 'cooking'
      if (command.action === 'FINISH_ITEM') { const item = row.items.find(item => item.id === command.itemId); if (item) item.done = true }
      if (command.action === 'FINISH_TICKET') row.status = 'done'
    }
    return projected
  })
  async function fetchBoard() {
    if (!live()) return
    if (fetching) { queuedRefresh = true; return fetching }
    fetching = (async () => {
      do {
        queuedRefresh = false; loading.value = true
        const readRevision = invalidation
        try {
          // Both calls must succeed; a partial response never claims a synchronized board.
          const current = await api.kitchen.orders()
          if (!live()) return
          // Read compensation later so an older active list cannot revive a
          // newly cancelled ticket. Include legitimate refund-failure revival.
          const changed = await api.kitchen.compensate()
          if (!live()) return
          const merged = new Map(current.map(row => [row.id, row]))
          changed.forEach(row => merged.set(row.id, row))
          // A pending command remains recoverable even if its ticket fell out of K01/K06.
          for (const command of queue.value) {
            if (merged.has(command.ticketId)) continue
            const snapshot = await api.kitchen.snapshot(command.ticketId)
            if (!live()) return
            merged.set(command.ticketId, kitchenCard(snapshot.ticket, snapshot.items))
          }
          if (invalidation !== readRevision) { queuedRefresh = true; continue }
          onlinePublished = true
          rows.value = [...merged.values()]; lastSync.value = Date.now(); error.value = ''
          try { await storage.saveBoard(scope, rows.value, lastSync.value) }
          catch (failure) { if (live()) error.value = `当前数据已读取，离线副本未保存：${failure.message}` }
          if (invalidation !== readRevision) queuedRefresh = true
        } catch (failure) {
          if (live() && invalidation !== readRevision) { queuedRefresh = true; continue }
          if (live()) { error.value = `厨房数据未更新：${failure.message || '连接失败'}`; if ([2001, 2002, 2003, 2004].includes(failure.code)) rows.value = [] }
          throw failure
        } finally { if (live()) loading.value = false }
      } while (queuedRefresh && live())
    })().finally(() => { fetching = null })
    return fetching
  }
  const connection = createKitchenConnection({ context, active: live,
    url: () => {
      const base = new URL(API_BASE || '/', window.location.origin)
      const url = new URL('/ws/kitchen', base); url.protocol = base.protocol === 'https:' ? 'wss:' : 'ws:'
      url.search = new URLSearchParams({ shopId: context.shopId, token: context.token, traceId: crypto.randomUUID() }).toString()
      return url.toString()
    },
    synchronize: async () => { await fetchBoard(); if (live()) await engine.drain(); if (live()) await fetchBoard() },
    onState: (state, failure) => {
      if (!live()) return
      const disconnected = ['connecting', 'offline', 'blocked'].includes(state)
      if (disconnected && !offline.value) offlineSince.value = Date.now()
      offline.value = disconnected; reconnecting.value = state === 'connecting' || state === 'syncing'
      if (state === 'stale') error.value = failure?.message || '厨房数据尚未同步'
      if (state === 'blocked') error.value = '厨房连接权限已变化，请重新登录核对后恢复原操作'
    },
    onProtocolError: message => { if (live()) error.value = message },
    onRevoked: () => { if (!live()) return; rows.value = []; queue.value = []; engine.stop(); onRevoked() },
  })
  async function initialize() {
    try {
      await engine.load(); if (!live()) return
      const saved = await storage.board(scope); if (!live()) return
      if (saved && !onlinePublished) { rows.value = saved.orders; lastSync.value = saved.fetchedAt; error.value = '显示上次保存的数据，等待联网核对' }
    } catch (failure) { if (live()) error.value = `离线操作库不可用：${failure.message}` }
    if (!live()) return
    connection.start()
    periodic = setInterval(() => { if (live()) refresh().catch(() => {}) }, 30000)
    // A WS handshake failure does not suppress useful scoped HTTP reads.
    try { await refresh() } catch { /* visible error retained */ }
  }
  async function refresh() {
    if (!live()) return
    await fetchBoard()
    if (live()) await engine.drain()
  }
  async function enqueueActions(ticket, actions) {
    if (!live() || ticket.detailsError) throw new Error('请先核对原厨房单与菜品明细')
    const entries = actions.map(({ action, itemId }) => kitchenCommand(context, ticket, action, itemId))
    await engine.enqueue(entries)
    if (!live()) return
    engine.drain().catch(failure => { if (live()) error.value = failure.message })
  }
  async function retry(commandId) { await engine.retry(commandId); if (live()) await refresh() }
  function stop() { stopped = true; clearInterval(periodic); engine.stop(); connection.stop() }
  return { orders, queue, error, loading, lastSync, offline, reconnecting, offlineSince, initialize, refresh, enqueueActions, retry, stop }
}
