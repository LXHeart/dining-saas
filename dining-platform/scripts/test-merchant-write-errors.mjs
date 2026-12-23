import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import vm from 'node:vm'
import { fileURLToPath } from 'node:url'
import { ref, reactive, computed, watch, effectScope } from 'vue'

// The same test can run against the saved, unmodified candidate for a negative control.
const sourceRoot = process.env.MERCHANT_ERROR_SOURCE_ROOT || fileURLToPath(new URL('../', import.meta.url))
const read = file => fs.readFileSync(path.join(sourceRoot, file), 'utf8')
const strip = source => source.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '')
  .replace(/export (?=(?:class|const|function)\b)/g, '').replace(/^export default .*$/gm, '')
  .replaceAll('import.meta.env', '({})')
const tick = async () => { for (let i = 0; i < 30; i++) await Promise.resolve() }
const deferred = () => {
  let resolve, reject
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
const response = (data, code = 0, msg = '', status = 200) => ({ status, json: async () => ({ code, msg, data }) })
const A = '91001', B = '91002'
const makeMerchant = id => ({ id, name: `Merchant ${id}`, status: 1, remark: '' })

function harness(t) {
  const scope = effectScope(), removed = [], notices = [], requests = [], writes = [], browserWrites = []
  const db = new Map([[A, makeMerchant(A)], [B, makeMerchant(B)]])
  const tokens = new Map([['dining_platform_token', 'identity-A']])
  const route = reactive({ params: { id: A } })
  const auth = reactive({ sessionVersion: 1, loggedIn: true, can: () => true })
  const storage = { getItem: key => tokens.get(key), setItem: (key, value) => tokens.set(key, value), removeItem: key => tokens.delete(key) }
  const browser = { location: { pathname: `/merchants/${A}`, search: '', href: '' }, open: () => browserWrites.push('open') }
  const clientContext = {
    URLSearchParams, localStorage: storage, window: browser,
    fetch: (url, options) => {
      const request = { url, ...options }
      requests.push(request)
      if (options.method !== 'GET') {
        Object.assign(request, deferred())
        writes.push(request)
        return request.promise
      }
      const detail = url.match(/^\/platform\/merchant\/(\d+)$/)
      return Promise.resolve(response(detail ? { ...db.get(detail[1]) } : url.endsWith('/stats') ? { sales: 10 } : []))
    },
  }
  vm.createContext(clientContext)
  vm.runInContext(strip(read('src/api/client.js')) + '\nglobalThis.api={httpGet,httpPost,httpPut,ApiError,getToken,setToken,__bindToast};', clientContext)
  const client = clientContext.api
  client.__bindToast((text, tone) => notices.push([tone, text]))
  const apiContext = { ...client }
  vm.createContext(apiContext)
  vm.runInContext(strip(read('src/pages/merchants/api.js')) + '\nglobalThis.api={fetchMerchant,fetchMerchantStats,fetchPlans,fetchRecentLogs,editMerchant,disableMerchant,enableMerchant,impersonateMerchant,parseLogJson,planName,statusMeta};', apiContext)
  const context = {
    ...apiContext.api, ...client, ref, computed, watch,
    onMounted() {}, onBeforeUnmount: fn => removed.push(fn),
    useRoute: () => route, useRouter: () => ({ replace: value => browserWrites.push(value), push() {} }),
    useAuthStore: () => auth,
    useConfirmStore: () => ({ ask: async () => true, settle() {} }),
    useToastStore: () => Object.fromEntries(['error', 'info', 'success'].map(tone => [tone, text => notices.push([tone, text])])),
    localStorage: { ...storage, setItem: (...args) => { browserWrites.push(args); storage.setItem(...args) } }, window: browser,
  }
  vm.createContext(context)
  const component = read('src/pages/merchants/detail.vue').match(/<script setup>([\s\S]*?)<\/script>/)[1]
  scope.run(() => vm.runInContext(strip(component) + '\nglobalThis.page={load,merchant,loading,loadError,openEdit,editOpen,editForm,editBusy,submitEdit,askDisable,disOpen,disReason,disBusy,submitDisable,askEnable,askImpersonate,impOpen};', context))
  t.after(() => { removed.forEach(fn => fn()); scope.stop() })
  return { ...context.page, client, api: apiContext.api, context, route, auth, notices, requests, writes, browserWrites, db, tokens, browser, removed }
}

const operations = [
  { name: 'edit', method: 'submitEdit', api: 'editMerchant', busy: 'editBusy', open: 'editOpen', draft: h => h.editForm.value.name,
    prepare(h) { h.openEdit(); h.editForm.value.name = 'saved draft' }, apply(h) { h.db.get(A).name = 'saved draft' } },
  { name: 'disable', method: 'submitDisable', api: 'disableMerchant', busy: 'disBusy', open: 'disOpen', draft: h => h.disReason.value,
    prepare(h) { h.askDisable(); h.disReason.value = 'support reason' }, apply(h) { h.db.get(A).status = 0 } },
  { name: 'enable', method: 'askEnable', api: 'enableMerchant', prepare() {}, apply(h) { h.db.get(A).status = 1 } },
]
function begin(h, op) {
  op.prepare(h)
  // Capture only the returned handler rejection (the error Vue would receive).
  // Assertions stay outside this capture, so candidate catches cannot turn them green.
  return h[op.method]().then(() => ({ escaped: null }), escaped => ({ escaped }))
}
function deliver(write, outcome) {
  if (outcome === 'network') write.reject(new Error('connection lost'))
  else if (outcome === 'business') write.resolve(response(null, 3000, '真实业务拒绝'))
  else write.resolve(response({ token: 'temporary-credential', expireMinutes: 60 }))
}
function assertHandled(result) {
  assert.equal(result.escaped, null, `handler rejection escaped: ${result.escaped?.code} ${result.escaped?.message}`)
}

for (const op of operations) {
  for (const mode of ['identity', 'object', 'unmount']) {
    test(`R06 ${op.name}: ${mode} invalidates in-flight success/business/network without escaped rejection or feedback`, async t => {
      for (const outcome of ['success', 'business', 'network']) {
        const h = harness(t)
        await h.load()
        const result = begin(h, op)
        await tick()
        assert.equal(h.writes.length, 1)
        const write = h.writes[0]
        assert.ok(write.url.includes(`/merchant/${A}`))
        if (op.busy) assert.equal(h[op.busy].value, true)
        if (outcome === 'success') op.apply(h) // Server-side write precedes the delayed response.
        const applied = JSON.stringify(h.db.get(A))
        if (mode === 'identity') { h.client.setToken('identity-B'); h.auth.sessionVersion++ }
        if (mode === 'unmount') h.removed.forEach(fn => fn())
        else h.route.params.id = B
        await tick()
        if (mode !== 'unmount') assert.equal(h.merchant.value.id, B)
        const before = JSON.stringify(h.merchant.value), count = h.requests.length
        deliver(write, outcome)
        assertHandled(await result)
        assert.equal(JSON.stringify(h.merchant.value), before)
        assert.equal(JSON.stringify(h.db.get(A)), applied, 'old applied write must not be undone or replayed')
        assert.equal(h.requests.length, count, 'no stale refresh or extra write')
        assert.deepEqual(h.notices, [])
        assert.deepEqual(h.browserWrites, [])
        if (op.busy) assert.equal(h[op.busy].value, false)
      }
    })
  }
  test(`R06 ${op.name}: current business/network failure is visible once and keeps draft and retry state`, async t => {
    for (const outcome of ['business', 'network']) {
      const h = harness(t)
      await h.load()
      const result = begin(h, op)
      await tick()
      const draft = op.draft?.(h), requestCount = h.requests.length
      deliver(h.writes[0], outcome)
      assertHandled(await result)
      assert.deepEqual(h.notices, [['error', outcome === 'business' ? '真实业务拒绝' : '网络异常，请稍后再试']])
      assert.equal(h.requests.length, requestCount)
      assert.equal(h.merchant.value.id, A)
      if (op.busy) { assert.equal(h[op.busy].value, false); assert.equal(h[op.open].value, true); assert.equal(op.draft(h), draft) }
      const retry = begin(h, op)
      await tick()
      assert.equal(h.writes.length, 2)
      op.apply(h)
      deliver(h.writes[1], 'success')
      assertHandled(await retry)
      assert.equal(h.notices.filter(([tone]) => tone === 'success').length, 1)
      if (op.busy) assert.equal(h[op.busy].value, false)
    }
  })
  test(`R06 ${op.name}: current success still refreshes the correct merchant`, async t => {
    const h = harness(t)
    await h.load()
    const result = begin(h, op)
    await tick()
    const count = h.requests.length
    op.apply(h)
    deliver(h.writes[0], 'success')
    assertHandled(await result)
    assert.equal(h.notices.length, 1)
    assert.equal(h.notices[0][0], 'success')
    assert.equal(h.writes.length, 1)
    assert.ok(h.requests.length > count)
    if (op.busy) { assert.equal(h[op.busy].value, false); assert.equal(h[op.open].value, false) }
    assert.deepEqual(JSON.parse(JSON.stringify(h.merchant.value)), h.db.get(A))
  })
  test(`R06 ${op.name}: unexpected current programming errors remain observable`, async t => {
    const h = harness(t)
    await h.load()
    const fault = new Error('unexpected handler defect')
    h.context[op.api] = async () => { throw fault }
    const result = await begin(h, op)
    assert.equal(result.escaped, fault)
    assert.deepEqual(h.notices, [])
    if (op.busy) assert.equal(h[op.busy].value, false)
  })
}

test('R06 previous identity completion cannot release the new identity edit busy state', async t => {
  const h = harness(t), op = operations[0]
  await h.load()
  const old = begin(h, op)
  await tick()
  h.client.setToken('identity-B'); h.auth.sessionVersion++; h.route.params.id = B
  await tick()
  const current = begin(h, op)
  await tick()
  deliver(h.writes[0], 'business')
  assertHandled(await old)
  assert.equal(h.editBusy.value, true)
  assert.equal(h.editOpen.value, true)
  assert.equal(h.editForm.value.name, 'saved draft')
  assert.deepEqual(h.notices, [])
  deliver(h.writes[1], 'business')
  assertHandled(await current)
  assert.equal(h.editBusy.value, false)
  assert.equal(h.notices.length, 1)
})

test('R06 default merchant API consumers keep success, business and network behavior without options', async t => {
  for (const call of [h => h.api.editMerchant(A, { name: 'x' }), h => h.api.disableMerchant(A, 'reason'), h => h.api.enableMerchant(A)]) {
    for (const outcome of ['success', 'business', 'network']) {
      const h = harness(t), result = call(h)
      deliver(h.writes[0], outcome)
      if (outcome === 'success') { assert.equal((await result).expireMinutes, 60); assert.deepEqual(h.notices, []) }
      else {
        await assert.rejects(result, error => error instanceof h.client.ApiError && error.code === (outcome === 'business' ? 3000 : -1))
        assert.equal(h.notices.length, 1)
        assert.equal(h.notices[0][0], 'error')
      }
    }
  }
})

test('R06 real client still rejects stale identity with 4090 before feedback or redirect', async t => {
  for (const outcome of ['success', 'business', 'network', '401']) {
    const h = harness(t), result = h.api.enableMerchant(A)
    h.client.setToken('identity-B')
    if (outcome === '401') h.writes[0].resolve(response(null, 0, '', 401))
    else deliver(h.writes[0], outcome)
    await assert.rejects(result, error => error.code === 4090)
    assert.equal(h.tokens.get('dining_platform_token'), 'identity-B')
    assert.equal(h.browser.location.href, '')
    assert.deepEqual(h.notices, [])
  }
})

test('R06 default client current-session error branches preserve one toast and auth redirects', async t => {
  for (const failure of [
    { status: 401, code: 0, expected: 2001, logout: true },
    { code: 2001, logout: true }, { code: 2002, logout: true }, { code: 2004, logout: true },
    { code: 2003 }, { code: 3000 }, { code: 5000 }, { code: 'malformed', expected: -1 },
  ]) {
    const h = harness(t), result = h.client.httpPost('/merchant/91001/enable')
    h.writes[0].resolve(response(null, failure.code, '服务端失败', failure.status))
    await assert.rejects(result, error => error.code === (failure.expected ?? failure.code))
    assert.equal(h.notices.length, 1)
    assert.equal(!!h.browser.location.href, !!failure.logout)
    assert.equal(h.tokens.has('dining_platform_token'), !failure.logout)
  }
})

test('R06 opted-in feedback ownership does not bypass current authentication expiry', async t => {
  for (const status of [401, 200]) {
    const h = harness(t), ownedNotices = []
    const result = h.api.enableMerchant(A, { onErrorToast: message => ownedNotices.push(message) })
    h.writes[0].resolve(response(null, 2001, 'expired', status))
    await assert.rejects(result, error => error.code === 2001)
    assert.deepEqual(ownedNotices, ['登录已过期，请重新登录'])
    assert.deepEqual(h.notices, [])
    assert.equal(h.tokens.has('dining_platform_token'), false)
    assert.ok(h.browser.location.href.startsWith('/login?redirect='))
  }
})

const toastFailures = [
  { name: 'HTTP401', status: 401, code: 0, expectedCode: 2001, expectedMessage: '登录已过期，请重新登录', logout: true },
  { name: '2001', code: 2001, expectedMessage: '登录已过期，请重新登录', logout: true },
  { name: '2002', code: 2002, expectedMessage: '登录已过期，请重新登录', logout: true },
  { name: '2004', code: 2004, expectedMessage: '账号已被禁用', logout: true },
  { name: 'permission', code: 2003, expectedMessage: '服务端失败' },
  { name: 'business', code: 3000, expectedMessage: '服务端失败' },
  { name: 'other', code: 5000, expectedMessage: '服务端失败' },
  { name: 'malformed', code: 'malformed', expectedCode: -1, expectedMessage: '响应格式异常 · HTTP 200 · /merchant/91001/enable' },
  { name: 'network', expectedCode: -1, expectedMessage: '网络异常，请稍后再试' },
]
function deliverToastFailure(write, failure) {
  if (failure.name === 'network') write.reject(new Error('controlled network failure'))
  else write.resolve({ status: failure.status || 200, json: async () => ({ code: failure.code, msg: '服务端失败', data: null, traceId: 'test-trace' }) })
}

for (const mode of ['default', 'owned']) {
  for (const failure of toastFailures) {
    test(`SEC004 ${mode} throwing toast preserves ${failure.name} rejection and required cleanup`, async t => {
      const h = harness(t), calls = [], presentationFault = new Error('controlled presentation failure')
      const notify = message => {
        calls.push({ message, tokenBeforeCleanup: h.client.getToken(), hrefBeforeCleanup: h.browser.location.href })
        throw presentationFault
      }
      if (mode === 'default') h.client.__bindToast(notify)
      const pending = h.api.enableMerchant(A, mode === 'owned' ? { onErrorToast: notify } : undefined)
      // Only capture the request result; all checks execute outside the production catch.
      const result = pending.then(value => ({ value }), error => ({ error }))
      deliverToastFailure(h.writes[0], failure)
      const actual = await result
      const expectedTrace = typeof failure.code === 'number' && failure.code !== 0 ? 'test-trace' : ''
      assert.deepEqual({
        isApiError: actual.error instanceof h.client.ApiError,
        code: actual.error?.code,
        message: actual.error?.message,
        traceId: actual.error?.traceId,
        tokenRetained: h.tokens.has('dining_platform_token'),
        redirected: !!h.browser.location.href,
      }, {
        isApiError: true,
        code: failure.expectedCode ?? failure.code,
        message: failure.expectedMessage,
        traceId: expectedTrace,
        tokenRetained: !failure.logout,
        redirected: !!failure.logout,
      })
      assert.notEqual(actual.error, presentationFault)
      assert.equal(calls.length, 1)
      assert.equal(calls[0].tokenBeforeCleanup, 'identity-A')
      assert.equal(calls[0].hrefBeforeCleanup, '')
      assert.equal(h.writes.length, 1)
    })
  }
  test(`SEC004 ${mode} normal toast runs before credential cleanup`, async t => {
    for (const failure of toastFailures.filter(item => item.logout)) {
      const h = harness(t), events = []
      const notify = message => events.push({ message, token: h.client.getToken(), href: h.browser.location.href })
      if (mode === 'default') h.client.__bindToast(notify)
      const pending = h.api.enableMerchant(A, mode === 'owned' ? { onErrorToast: notify } : undefined)
      deliverToastFailure(h.writes[0], failure)
      await assert.rejects(pending, error => error instanceof h.client.ApiError && error.code === (failure.expectedCode ?? failure.code))
      assert.deepEqual(events, [{ message: failure.expectedMessage, token: 'identity-A', href: '' }])
      assert.equal(h.client.getToken(), '')
      assert.ok(h.browser.location.href.startsWith('/login?redirect='))
    }
  })
  test(`SEC004 ${mode} throwing toast never runs for an obsolete identity`, async t => {
    for (const failure of toastFailures) {
      const h = harness(t), calls = []
      const notify = message => { calls.push(message); throw new Error('must not run') }
      if (mode === 'default') h.client.__bindToast(notify)
      const pending = h.api.enableMerchant(A, mode === 'owned' ? { onErrorToast: notify } : undefined)
      h.client.setToken('identity-B')
      deliverToastFailure(h.writes[0], failure)
      await assert.rejects(pending, error => error instanceof h.client.ApiError && error.code === 4090)
      assert.deepEqual(calls, [])
      assert.equal(h.client.getToken(), 'identity-B')
      assert.equal(h.browser.location.href, '')
    }
  })
}

test('SEC004 presentation isolation does not swallow response processing programming errors', async t => {
  const h = harness(t), fault = new Error('controlled response processing defect'), calls = []
  const pending = h.api.enableMerchant(A, { onErrorToast: message => calls.push(message) })
  h.writes[0].resolve({ status: 200, json() { throw fault } })
  await assert.rejects(pending, error => error === fault)
  assert.deepEqual(calls, [])
  assert.equal(h.client.getToken(), 'identity-A')
  assert.equal(h.browser.location.href, '')
})
