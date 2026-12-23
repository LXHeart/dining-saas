/** IndexedDB is the durable boundary. A rejected transaction never means saved. */
export function createKitchenStorage(factory = globalThis.indexedDB) {
  let connection
  function open() {
    if (!factory) return Promise.reject(new Error('此浏览器无法保存离线操作，请使用支持本地存储的浏览器'))
    return connection ||= new Promise((resolve, reject) => {
      const request = factory.open('dining-admin-kds', 1)
      request.onupgradeneeded = () => {
        const db = request.result
        const commands = db.createObjectStore('commands', { keyPath: 'commandId' })
        commands.createIndex('scope', 'scope')
        db.createObjectStore('leases', { keyPath: 'scope' })
        db.createObjectStore('boards', { keyPath: 'scope' })
      }
      request.onsuccess = () => {
        const db = request.result
        db.onversionchange = () => { db.close(); connection = null }
        resolve(db)
      }
      request.onerror = () => { connection = null; reject(request.error) }
      request.onblocked = () => { connection = null; reject(new Error('本地操作库正在升级，请关闭旧版后厨页面后重试')) }
    })
  }
  async function transaction(names, work) {
    const db = await open()
    return new Promise((resolve, reject) => {
      const tx = db.transaction(names, 'readwrite')
      let value, failure
      const result = next => { value = next }
      const fail = error => { failure = error; tx.abort() }
      tx.oncomplete = () => resolve(value)
      tx.onerror = tx.onabort = () => reject(failure || tx.error || new Error('离线操作未保存'))
      try { work(tx, result, fail) } catch (error) { fail(error) }
    })
  }
  function rows(scope, mutate, leaseOwner) {
    return transaction(['commands', 'leases'], (tx, result, fail) => {
      const commands = tx.objectStore('commands')
      const read = () => {
        const request = commands.index('scope').getAll(scope)
        request.onsuccess = () => {
          try {
            const list = request.result.sort((a, b) => a.seq - b.seq)
            result(mutate(list, commands))
          } catch (error) { fail(error) }
        }
      }
      if (!leaseOwner) return read()
      const request = tx.objectStore('leases').get(scope)
      request.onsuccess = () => {
        if (request.result?.owner !== leaseOwner || request.result.until <= Date.now()) return fail(new Error('同步权已转交其他后厨页面'))
        read()
      }
    })
  }
  return {
    list: scope => rows(scope, list => list.filter(row => row.state !== 'RESOLVED')),
    enqueue: (scope, entries) => rows(scope, (list, store) => {
      let seq = list.reduce((n, row) => Math.max(n, row.seq), 0)
      const active = list.filter(row => row.state !== 'RESOLVED')
      for (const entry of entries) {
        if (active.some(row => row.targetKey === entry.targetKey)) continue
        const row = { ...entry, scope, seq: ++seq, state: 'QUEUED', attempts: 0 }
        store.add(row); active.push(row)
      }
      return active
    }),
    update: (scope, owner, id, patch) => rows(scope, (list, store) => {
      const row = list.find(row => row.commandId === id)
      if (!row) throw new Error('原操作记录不存在，请核对原厨房单')
      const updated = { ...row, ...patch, updatedAt: Date.now() }
      store.put(updated)
      return updated
    }, owner),
    claim: (scope, owner, ttl = 30000) => transaction(['leases'], (tx, result) => {
      const store = tx.objectStore('leases'), read = store.get(scope)
      read.onsuccess = () => {
        const current = read.result, now = Date.now()
        if (current && current.owner !== owner && current.until > now) return result(false)
        store.put({ scope, owner, until: now + ttl }); result(true)
      }
    }),
    release: (scope, owner) => transaction(['leases'], (tx, result) => {
      const store = tx.objectStore('leases'), read = store.get(scope)
      read.onsuccess = () => { if (read.result?.owner === owner) store.delete(scope); result(true) }
    }),
    board: scope => transaction(['boards'], (tx, result) => {
      const request = tx.objectStore('boards').get(scope); request.onsuccess = () => result(request.result || null)
    }),
    saveBoard: (scope, orders, fetchedAt) => transaction(['boards'], (tx, result) => {
      tx.objectStore('boards').put({ scope, orders: JSON.parse(JSON.stringify(orders)), fetchedAt }); result(true)
    }),
  }
}
