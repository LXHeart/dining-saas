/** Real socket notifications invalidate HTTP snapshots; they never patch ticket state. */
export function createKitchenConnection({ url, context, active, synchronize, onState, onProtocolError, onRevoked,
  Socket = globalThis.WebSocket, timers = globalThis, events = globalThis.window,
  online = () => globalThis.navigator?.onLine !== false }) {
  let socket = null, retry = null, heartbeat = null, stopped = false, attempt = 0, missed = 0
  let syncing = null, listening = false
  const live = current => !stopped && active() && socket === current
  const clear = () => { timers.clearTimeout(retry); timers.clearInterval(heartbeat); retry = heartbeat = null }
  async function sync(current) {
    if (!current || !live(current) || current.readyState !== 1) return
    if (syncing?.current === current) { syncing.again = true; return syncing.promise }
    const job = { current, again: false, promise: null }
    syncing = job
    job.promise = (async () => {
      do {
        job.again = false
        try { await synchronize(); if (live(current)) onState('online') }
        catch (error) { if (live(current)) onState('stale', error) }
      } while (job.again && live(current))
    })().finally(() => { if (syncing === job) syncing = null })
    return job.promise
  }
  function schedule() {
    if (stopped || !active() || !online() || retry) return
    retry = timers.setTimeout(() => { retry = null; connect() }, Math.min(15000, 1000 * 2 ** Math.min(attempt++, 4)))
  }
  function connect() {
    if (stopped || !active() || socket?.readyState === 0 || socket?.readyState === 1) return
    if (!online()) { onState('offline'); return }
    onState('connecting')
    let current
    try { current = new Socket(url()); socket = current }
    catch (error) { onState('offline', error); schedule(); return }
    current.onopen = () => {
      if (!live(current)) { current.close(); return }
      attempt = 0; missed = 0; onState('syncing')
      const ping = () => {
        if (!live(current)) return
        if (missed >= 2) { current.close(); return }
        missed++; try { current.send(JSON.stringify({ type: 'ping' })) } catch { current.close() }
      }
      ping(); heartbeat = timers.setInterval(ping, 10000); sync(current)
    }
    current.onmessage = event => {
      if (!live(current)) return
      let data
      try { data = JSON.parse(event.data) } catch { onProtocolError('厨房消息格式未核对，正在重新读取'); sync(current); return }
      if (data.type === 'pong') { missed = 0; return }
      if (!['kds.push', 'kds.status', 'session.people.changed'].includes(data.type)) return
      if (data.merchantId !== context.tenantId || data.shopId !== context.shopId) {
        if (data.merchantId == null || data.shopId == null) { onProtocolError('厨房消息范围不完整，正在重新读取'); sync(current) }
        return
      }
      sync(current)
    }
    current.onerror = () => { if (live(current)) { onState('offline'); current.close() } }
    current.onclose = event => {
      if (!live(current)) return
      clear(); socket = null
      if (event.code === 1008) { stopped = true; onState('blocked'); onRevoked(); return }
      onState('offline'); schedule()
    }
  }
  function disconnect() {
    if (stopped || !active()) return
    clear(); const old = socket; socket = null; old?.close()
    onState('offline')
  }
  const reconnect = () => { if (!stopped && active()) connect() }
  return {
    start: () => {
      if (!listening && !stopped) {
        events?.addEventListener('offline', disconnect)
        events?.addEventListener('online', reconnect)
        listening = true
      }
      connect()
    },
    refresh: () => sync(socket),
    isOpen: () => online() && !!socket && socket.readyState === 1 && live(socket),
    stop: () => {
      stopped = true; clear(); const old = socket; socket = null; old?.close()
      events?.removeEventListener('offline', disconnect)
      events?.removeEventListener('online', reconnect)
      listening = false
    },
  }
}
