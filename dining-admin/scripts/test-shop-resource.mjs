import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import { createCalendarJournal } from '../src/utils/shopCalendarIntent.js'
import fs from 'node:fs'
import vm from 'node:vm'
import crypto from 'node:crypto'
import test from 'node:test'
import assert from 'node:assert/strict'
import { createShopJournal, validateShopReceipt, shopOperationName, shopLifecycleName, shopFailure, shopBlockerName, validateArchivePreview } from '../src/utils/shopResourceIntent.js'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'

const root = new URL('../', import.meta.url)
function storage() {
  const values = new Map()
  return { values, get length() { return values.size }, key: i => [...values.keys()][i] ?? null,
    getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, String(value)), removeItem: key => values.delete(key) }
}
const scope = { environment: 'http://local/', tenantId: '123', actorId: '456' }
const body = (key = 'original') => ({ contractVersion: 2, requestId: key, name: '新门店', type: 1, contactPhone: '+86 123', address: '本地测试', province: null, city: null, reason: '测试', businessHours: [{ dayType: 8, openTime: '09:00', closeTime: '22:00' }] })
const receipt = (entry, more = {}) => ({ contractVersion: 2, operation: entry.operation, requestId: entry.body.requestId, shopId: entry.target || '987654321098765432', resourceVersion: entry.operation === 'CREATE' ? '1' : (BigInt(entry.body.expectedVersion) + 1n).toString(), entitlementVersion: '3', lifecycle: 'OPENED', status: 1, businessStatus: 0, completedAt: 1794096000000, quota: { resource: 'SHOP', mode: 'LIMITED', limit: 3, used: 1, overLimit: 0, countingPolicy: 'OPENED_NOT_ARCHIVED', countingStatus: 'AVAILABLE' }, replayed: false, ...more })
test('journal preserves exact original body and isolates API, tenant and actor', () => {
  const s = storage(), journal = createShopJournal(s, scope), input = body(), entry = journal.save('CREATE', null, input)
  input.name = 'later draft'
  assert.equal(journal.all()[0].body.name, '新门店')
  for (const other of [{ actorId: '457' }, { tenantId: '124' }, { environment: 'http://other/' }]) assert.deepEqual(createShopJournal(s, { ...scope, ...other }).all(), [])
  assert.throws(() => journal.save('CREATE', null, body('new-key')), /原申请/)
  assert.equal(validateShopReceipt(entry, receipt(entry)).shopId, '987654321098765432')
})
test('failed storage readback and damaged existing entries stop new intentions', () => {
  const s = storage(), journal = createShopJournal(s, scope)
  s.setItem = () => {}
  assert.throws(() => journal.save('CREATE', null, body()), /无法核对/)
  const normal = storage(), original = createShopJournal(normal, scope); original.save('CREATE', null, body())
  normal.values.set(normal.key(0), '{broken')
  assert.throws(() => original.all(), /无法核对/)
  assert.throws(() => original.save('HOURS', '111', { contractVersion: 2, requestId: 'hours', expectedVersion: '0' }), /无法核对/)
})
test('mismatched receipts and later storage values are never cleared', () => {
  for (const changed of [{ requestId: 'other' }, { operation: 'HOURS' }, { resourceVersion: '2' }, { businessStatus: 1 }, { contractVersion: 1 }]) {
    const s = storage(), journal = createShopJournal(s, scope), entry = journal.save('CREATE', null, body())
    assert.throws(() => journal.complete(entry, receipt(entry, changed)), /无法核对/); assert.equal(journal.all().length, 1)
  }
  const s = storage(), journal = createShopJournal(s, scope), entry = journal.save('CREATE', null, body())
  const later = JSON.parse(s.getItem(s.key(0))); later.body.name = 'later draft'; s.setItem(s.key(0), JSON.stringify(later))
  assert.throws(() => journal.complete(entry, receipt(entry)), /无法核对/); assert.equal(journal.all()[0].body.name, 'later draft')
})
test('NOT_FOUND alone never permits clearing unknown intent; confirmed rejection plus matching query does', () => {
  const s = storage(), journal = createShopJournal(s, scope), entry = journal.save('CREATE', null, body())
  const result = { operation: 'CREATE', requestId: 'original', state: 'NOT_FOUND' }
  assert.throws(() => journal.discardRejected(entry, null, result)); assert.throws(() => journal.discardRejected(entry, 3014, { ...result, requestId: 'other' }))
  assert.equal(journal.all().length, 1); journal.discardRejected(entry, 3014, result); assert.equal(journal.all().length, 0)
})
test('maintenance validates exact target and CAS without numeric precision loss', () => {
  const s = storage(), journal = createShopJournal(s, scope), entry = journal.save('UPDATE', '777', { contractVersion: 2, requestId: 'edit', expectedVersion: '9007199254740999', patch: { province: null }, reason: '清空' })
  assert.equal(validateShopReceipt(entry, receipt(entry)).resourceVersion, '9007199254741000')
  assert.throws(() => journal.complete(entry, receipt(entry, { shopId: '778' })))
  journal.complete(entry, receipt(entry)); assert.equal(journal.all().length, 0)
})

const apiSource = fs.readFileSync(new URL('src/api/index.js', root), 'utf8').replace(/^import .*$/gm, '').replaceAll('import.meta.env', '({VITE_USE_MOCK:"false",VITE_API_BASE:""})').replace(/\bexport (?=(const|function|class)\b)/g, '').replace(/^export default api\s*$/gm, '') + '\nglobalThis.sut={api,setToken,captureIdentity,configureShopContext};'
const pageSource = fs.readFileSync(new URL('src/pages/shop/ShopPage.vue', root), 'utf8')
const setup = pageSource.match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
function harness(s = storage(), manage = true) {
  const requests = [], mounted = [], destroy = []
  const perm = { user: { id: '456', merchantId: '123' }, shopScope: { mode: 'ALL' }, can: code => code === 'overview:view' || manage && code === 'account:manage' }
  const ctx = { URL, URLSearchParams, AbortController, setTimeout, clearTimeout, Date, BigInt, crypto: crypto.webcrypto, localStorage: s, window: { location: { origin: 'http://local', pathname: '/shop' } },
    TextEncoder, ref: value => ({ value }), computed: fn => ({ get value() { return fn() } }), nextTick: async () => {}, onMounted: fn => mounted.push(fn), onBeforeUnmount: fn => destroy.push(fn), useRoute: () => ({ query: {} }), useRouter: () => ({ push: async () => {} }), usePermissionStore: () => perm, useShopContextStore: () => ({ loadOptions: async () => {} }),
    createCalendarJournal, createShopJournal, shopOperationName, shopLifecycleName, shopFailure, shopBlockerName, validateArchivePreview,
    fetch: (url, options) => new Promise((resolve, reject) => requests.push({ url, options, reject, reply: (data, code = 0) => resolve({ status: 200, json: async () => ({ code, data, msg: code ? '拒绝' : 'ok' }) }) })) }
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport })); vm.runInContext(apiSource, ctx); ctx.sut.setToken('A')
  vm.runInContext(`{${setup}\nglobalThis.page={tradeText,load,readJournal,openEditor,submit,query,send,discard,closeEditor,pending,mode,form,hours,rows,total,error,quota,quotaError,journalError,busy,lastReceipt,formError,archiveCheck,confirmed,lifecycleBlock,currentDetail,detailError,detailLoading,refreshCurrentDetail};}`, ctx)
  ctx.page.readJournal()
  return { ...ctx.sut, page: ctx.page, requests, s, mounted, destroy, perm }
}
const tick = () => new Promise(resolve => setImmediate(resolve))
function fill(h) { Object.assign(h.page.form.value, { name: '新门店', type: 1, contactPhone: '+86 123', province: '', city: '', address: '本地测试', reason: '测试' }); h.page.hours.value = [{ dayType: 8, openTime: '09:00', closeTime: '22:00' }] }
function replyRefresh(h) { for (const r of h.requests.filter(r => r.options.method === 'GET' && !r.url.includes('/requests/'))) r.reply(r.url.includes('/quota') ? { quota: receipt({ operation: 'CREATE', target: null, body: body() }).quota, scopeRestricted: false } : /^\/admin\/shop\/\d+$/.test(r.url) ? { id: r.url.split('/').at(-1), name: '当前门店', lifecycle: 'OPENED', status: 1, businessStatus: 0, resourceVersion: '9' } : { records: [], total: 0 }) }
test('submit writes journal before POST; unknown response then GET and explicit retry reuse exact key/body', async () => {
  const h = harness(); await h.page.openEditor('CREATE'); fill(h); const send = h.page.submit()
  assert.equal(h.requests.length, 1); const first = h.requests[0], input = JSON.parse(first.options.body)
  assert.equal(first.options.headers['Idempotency-Key'], input.requestId)
  assert.equal(h.page.pending.value[0].entry.body.requestId, input.requestId)
  assert([...h.s.values.values()].some(v => v.includes(input.requestId)))
  first.reject(new TypeError('Lost response')); await send; assert.equal(h.page.pending.value.length, 1); assert.equal(h.page.lastReceipt.value, null)
  const item = h.page.pending.value[0], query = h.page.query(item); h.requests[1].reply({ operation: 'CREATE', requestId: input.requestId, state: 'NOT_FOUND', receipt: null }); await query
  assert.equal(h.requests.length, 2); assert.equal(item.state, 'NOT_FOUND')
  const retry = h.page.send(item); assert.equal(h.requests[2].options.body, first.options.body); assert.equal(h.requests[2].options.headers['Idempotency-Key'], first.options.headers['Idempotency-Key'])
  h.requests[2].reply(receipt(item.entry, { replayed: true })); await tick(); replyRefresh(h); await retry
  assert.equal(h.page.pending.value.length, 0); assert.equal(h.page.lastReceipt.value.shopId, '987654321098765432')
})
test('cold entry queries original only, NOT_FOUND never automatically posts', async () => {
  const s = storage(), journal = createShopJournal(s, scope); journal.save('CREATE', null, body())
  const h = harness(s), start = h.mounted[0](); replyRefresh(h); await tick()
  const request = h.requests.find(r => r.url.includes('/requests/')); assert(request); assert(h.requests.every(r => r.options.method === 'GET'))
  request.reply({ operation: 'CREATE', requestId: 'original', state: 'NOT_FOUND' }); await start
  assert.equal(h.page.pending.value.length, 1); assert(h.requests.every(r => r.options.method === 'GET'))
})
test('same token new login drops late success UI and retains original actor journal', async () => {
  const h = harness(); await h.page.openEditor('CREATE'); fill(h); const p = h.page.submit(), entry = h.page.pending.value[0].entry
  h.setToken('A'); h.requests[0].reply(receipt(entry)); await p
  assert.equal(h.page.lastReceipt.value, null); assert.equal(h.page.mode.value, ''); assert.equal(createShopJournal(h.s, scope).all().length, 1)
})
test('unmounted page cannot consume successful receipt or clear original journal', async () => {
  const h = harness(); await h.page.openEditor('CREATE'); fill(h); const p = h.page.submit(), entry = h.page.pending.value[0].entry
  h.destroy.forEach(fn => fn()); h.requests[0].reply(receipt(entry)); await p
  assert.equal(h.page.lastReceipt.value, null); assert.equal(createShopJournal(h.s, scope).all().length, 1)
})
test('selected shop changes do not cancel identity-only resource result', async () => {
  const h = harness(); await h.page.openEditor('CREATE'); fill(h); const p = h.page.submit(), item = h.page.pending.value[0]
  h.configureShopContext({ shopId: 'different', optionsState: 'READY' }); h.requests[0].reply(receipt(item.entry)); await tick(); replyRefresh(h); await p
  assert.equal(h.page.pending.value.length, 0); assert(h.page.lastReceipt.value)
})
test('storage failure prevents network send; overview-only reads list without quota', async () => {
  const h = harness(); await h.page.openEditor('CREATE'); fill(h); h.s.setItem = () => { throw new Error('QuotaExceeded') }; await h.page.submit(); assert.equal(h.requests.length, 0); assert(h.page.formError.value)
  const read = harness(storage(), false), p = read.page.load(); assert.equal(read.requests.length, 1); assert.match(read.requests[0].url, /\/list/); read.requests[0].reply({ records: [], total: 0 }); await p; assert.equal(read.page.error.value, '')
})
test('rejection cannot clear intent until matching GET confirms no committed result', async () => {
  const h = harness(); await h.page.openEditor('CREATE'); fill(h); const p = h.page.submit(), item = h.page.pending.value[0]
  h.requests[0].reply(null, 3014); await p; h.page.discard(item); assert.equal(h.page.pending.value.length, 1)
  const q = h.page.query(item); h.requests[1].reply({ operation: 'CREATE', requestId: item.entry.body.requestId, state: 'NOT_FOUND' }); await q; h.page.discard(item); assert.equal(h.page.pending.value.length, 0)
})
test('stale list cannot replace a newer refresh; failed quota remains unavailable', async () => {
  const h = harness(), a = h.page.load(), b = h.page.load()
  h.requests[2].reply({ records: [{ id: 'new' }], total: 1 }); h.requests[3].reject(new Error('offline')); await b
  h.requests[0].reply({ records: [{ id: 'old' }], total: 1 }); h.requests[1].reply({ quota: { used: 0 } }); await a
  assert.equal(h.page.rows.value[0].id, 'new'); assert.equal(h.page.quota.value, null); assert(h.page.quotaError.value)
})
test('Vue script and template compile with actual component bindings', () => {
  const { descriptor } = parse(pageSource); const script = compileScript(descriptor, { id: 'shop-resource' })
  const result = compileTemplate({ id: 'shop-resource', filename: 'ShopPage.vue', source: descriptor.template.content, compilerOptions: { bindingMetadata: script.bindings } })
  assert.deepEqual(result.errors, []); assert.match(result.code, /核对上次/); assert.match(result.code, /营业时段/)
})
test('edit sends only changed patch fields, explicit null and original CAS version', async () => {
  const h = harness(), opening = h.page.openEditor('UPDATE', { id: '888' })
  h.requests[0].reply({ id: '888', name: '原门店', type: 1, contactPhone: '123', province: '广东', city: '广州', address: '原地址', status: 1, businessStatus: 1, lifecycle: 'OPENED', resourceVersion: '7' }); await opening
  h.page.form.value.province = ''; h.page.form.value.reason = '清空省份'
  const p = h.page.submit(), request = h.requests[1], sent = JSON.parse(request.options.body)
  assert.equal(request.url, '/admin/shop/888'); assert.equal(request.options.method, 'PUT'); assert.equal(sent.expectedVersion, '7'); assert.deepEqual(sent.patch, { province: null })
  request.reply(receipt(h.page.pending.value[0].entry)); await tick(); replyRefresh(h); await p
})
test('late detail response cannot overwrite a different editor', async () => {
  const h = harness(), first = h.page.openEditor('UPDATE', { id: '111' }), second = h.page.openEditor('UPDATE', { id: '222' })
  h.requests[1].reply({ id: '222', name: '第二店', resourceVersion: '4' }); await second
  h.requests[0].reply({ id: '111', name: '第一店', resourceVersion: '9' }); await first
  assert.equal(h.page.form.value.name, '第二店')
})
test('query with mismatched successful receipt retains original pending intent', async () => {
  const s = storage(), j = createShopJournal(s, scope), entry = j.save('CREATE', null, body()), h = harness(s), item = h.page.pending.value[0], p = h.page.query(item)
  h.requests[0].reply({ operation: 'CREATE', requestId: 'original', state: 'SUCCEEDED', receipt: receipt(entry, { requestId: 'wrong' }) }); await p
  assert.equal(h.page.pending.value.length, 1); assert.equal(j.all().length, 1); assert.equal(h.page.lastReceipt.value, null)
})
test('parent page key keeps management receipt during options refresh but resets on identity and authorization changes', () => {
  const source = fs.readFileSync(new URL('src/App.vue', root), 'utf8').match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
  const route = { name: 'shop', params: {}, meta: { identityOnly: true, shopContext: 'MANAGEMENT' } }, shops = { epoch: 10, identityVersion: 3, authorizationVersion: 1 }
  const ctx = vm.createContext({ computed: fn => ({ get value() { return fn() } }), watchEffect() {}, useRoute: () => route, useUiStore: () => ({}), useShopContextStore: () => shops })
  vm.runInContext(source + '\nglobalThis.value=pageKey;', ctx)
  const original = ctx.value.value; shops.epoch++; assert.equal(ctx.value.value, original)
  shops.identityVersion++; assert.notEqual(ctx.value.value, original)
  const next = ctx.value.value; shops.authorizationVersion++; assert.notEqual(ctx.value.value, next)
  route.meta.identityOnly = false; const scoped = ctx.value.value; shops.epoch++; assert.notEqual(ctx.value.value, scoped)
})

test('a fresh editor clears the previous success receipt before a new intent', async () => {
  const h = harness(); h.page.lastReceipt.value = { shopId: 'previous' }
  await h.page.openEditor('CREATE'); assert.equal(h.page.lastReceipt.value, null)
  h.page.lastReceipt.value = { shopId: 'previous' }
  const edit = h.page.openEditor('UPDATE', { id: '888' })
  assert.equal(h.page.lastReceipt.value, null)
  h.requests[0].reply({ id: '888', name: '原门店', resourceVersion: '7' }); await edit
})

test('only explicit OPENED and valid enabled status may be labelled accepting orders', () => {
  const h = harness(), label = h.page.tradeText
  assert.equal(label({ lifecycle: 'OPENED', status: 1, businessStatus: 1 }), '人工接单已开启 · 请核对营业日历')
  assert.equal(label({ lifecycle: 'OPENED', status: 1, businessStatus: 0 }), '暂停接单')
  assert.equal(label({ lifecycle: 'OPENED', status: 0, businessStatus: 0 }), '已停用')
  assert.equal(label({ lifecycle: 'ARCHIVED', status: 1, businessStatus: 0 }), '已归档 · 不接新单')
  for (const lifecycle of ['UNVERIFIED', 'unexpected', undefined, null]) assert.match(label({ lifecycle, status: 1, businessStatus: 1 }), /待核对/)
  for (const invalid of [7, -1, undefined, null, '1', true]) for (const field of ['status', 'businessStatus']) assert.match(label({ lifecycle: 'OPENED', status: 1, businessStatus: 1, [field]: invalid }), /待核对/)
})

const lifecycleShop = { id: '888', name: '测试生命周期门店', resourceVersion: '2', lifecycle: 'OPENED', businessStatus: 1, status: 1 }
const previewFor = (row = lifecycleShop, blockers = []) => ({ shopId: row.id, resourceVersion: row.resourceVersion, canArchive: blockers.length === 0, blockers, evaluatedAt: 1794096000000 })
const lifecycleReceipt = entry => receipt(entry, { lifecycle: entry.operation === 'ARCHIVE' ? 'ARCHIVED' : 'OPENED', openedAt: 1794000000000, archivedAt: entry.operation === 'ARCHIVE' ? 1794096000000 : null })
async function openLifecycle(h, op, blockers = [], used = 0) {
  const row = { ...lifecycleShop, lifecycle: op === 'RESTORE' ? 'ARCHIVED' : 'OPENED' }
  const first = h.requests.length, opening = h.page.openEditor(op, row)
  h.requests[first].reply(row); await tick()
  h.requests[first + 1].reply(op === 'ARCHIVE' ? previewFor(row, blockers) : { scopeRestricted: false, quota: { mode: 'LIMITED', used, limit: 1, countingStatus: 'AVAILABLE' } })
  await opening; h.page.form.value.reason = '生命周期确认测试'
}
test('archive and restore journals survive cold reload; action-specific receipts cannot be confused', () => {
  for (const op of ['ARCHIVE', 'RESTORE']) {
    const s = storage(), j = createShopJournal(s, scope), entry = j.save(op, '888', { contractVersion: 2, requestId: op, expectedVersion: '2', reason: '变更' })
    assert.equal(createShopJournal(s, scope).all()[0].operation, op)
    for (const change of [{ lifecycle: 'UNVERIFIED' }, { businessStatus: 1 }, { openedAt: null }, { archivedAt: op === 'ARCHIVE' ? null : 123 }]) {
      assert.throws(() => j.complete(entry, { ...lifecycleReceipt(entry), ...change })); assert.equal(j.all().length, 1)
    }
    j.complete(entry, lifecycleReceipt(entry)); assert.equal(j.all().length, 0)
  }
})
test('archive requires matching preview and explicit confirmation; cancel never creates intent', async () => {
  const h = harness(); await openLifecycle(h, 'ARCHIVE'); await h.page.submit()
  assert.equal(h.requests.length, 2); assert.equal(h.page.pending.value.length, 0)
  h.page.closeEditor(); assert.equal(h.requests.length, 2); assert.equal(createShopJournal(h.s, scope).all().length, 0)
  await openLifecycle(h, 'ARCHIVE'); h.page.confirmed.value = true
  const send = h.page.submit(), item = h.page.pending.value[0], req = h.requests.at(-1), sent = JSON.parse(req.options.body)
  assert.equal(req.url, '/admin/shop/888/archive'); assert.equal(req.options.method, 'POST')
  assert.deepEqual(Object.keys(sent).sort(), ['contractVersion', 'expectedVersion', 'reason', 'requestId'].sort()); assert.equal(sent.expectedVersion, '2')
  assert.equal(req.options.headers['Idempotency-Key'], item.entry.body.requestId)
  req.reply(lifecycleReceipt(item.entry)); await tick(); replyRefresh(h); await send
  assert.equal(h.page.lastReceipt.value.lifecycle, 'ARCHIVED'); assert.equal(h.page.pending.value.length, 0)
})
test('blocking, unknown, malformed and stale preview never authorize archive', async () => {
  for (const blocker of [{ kind: 'PENDING_REFUND', count: 1, status: 'BLOCKING', routeKey: null }, { kind: 'UNKNOWN_BUSINESS_STATE', count: null, status: 'UNKNOWN', routeKey: null }]) {
    const h = harness(); await openLifecycle(h, 'ARCHIVE', [blocker]); h.page.confirmed.value = true; await h.page.submit()
    assert.equal(h.requests.length, 2); assert.equal(h.page.pending.value.length, 0); assert(h.page.lifecycleBlock.value)
  }
  for (const corrupt of [{ resourceVersion: '3' }, { shopId: '777' }, { blockers: null }, { canArchive: true, blockers: [{ kind: 'PENDING_REFUND', count: 1, status: 'BLOCKING' }] }, { canArchive: false, blockers: [] }]) assert.throws(() => validateArchivePreview({ ...previewFor(), ...corrupt }, lifecycleShop))
})
test('restore needs an available slot and confirmation; success never automatically enables sales', async () => {
  const full = harness(); await openLifecycle(full, 'RESTORE', [], 1); full.page.confirmed.value = true; await full.page.submit(); assert.equal(full.requests.length, 2); assert.match(full.page.lifecycleBlock.value, /用完/)
  const h = harness(); await openLifecycle(h, 'RESTORE'); h.page.confirmed.value = true
  const send = h.page.submit(), item = h.page.pending.value[0], req = h.requests.at(-1)
  assert.equal(req.url, '/admin/shop/888/restore'); assert.equal(req.options.method, 'POST')
  req.reply(lifecycleReceipt(item.entry)); await tick(); replyRefresh(h); await send
  assert.equal(h.page.lastReceipt.value.businessStatus, 0); assert.equal(h.requests.filter(r => r.options.method !== 'GET').length, 1)
})
test('late archive preview after identity change cannot expose old shop or submit', async () => {
  const h = harness(), opening = h.page.openEditor('ARCHIVE', lifecycleShop)
  h.requests[0].reply(lifecycleShop); await tick(); h.setToken('A'); h.requests[1].reply(previewFor()); await opening
  assert.equal(h.page.archiveCheck.value, null); assert.equal(h.page.mode.value, ''); assert.equal(h.requests.length, 2)
})
test('lifecycle cold recovery only queries; explicit continuation retains exact original operation/body', async () => {
  for (const op of ['ARCHIVE', 'RESTORE']) {
    const s = storage(), j = createShopJournal(s, scope), entry = j.save(op, '888', { contractVersion: 2, requestId: 'life-original', expectedVersion: '2', reason: '原原因' })
    const h = harness(s), start = h.mounted[0](); replyRefresh(h); await tick(); const query = h.requests.find(r => r.url.includes('/requests/'))
    query.reply({ operation: op, requestId: 'life-original', state: 'NOT_FOUND' }); await start
    assert(h.requests.every(r => r.options.method === 'GET')); const item = h.page.pending.value[0], send = h.page.send(item), req = h.requests.at(-1)
    assert.equal(req.options.body, JSON.stringify(entry.body)); assert.equal(req.url, `/admin/shop/888/${op.toLowerCase()}`)
    req.reply(lifecycleReceipt(entry)); await tick(); replyRefresh(h); await send; assert.equal(j.all().length, 0)
  }
})

test('historical success queries current target detail and keeps receipt separate from current state', async () => {
  const s = storage(), j = createShopJournal(s, scope), entry = j.save('ARCHIVE', '888', { contractVersion: 2, requestId: 'old-archive', expectedVersion: '2', reason: '原原因' })
  const h = harness(s), pending = h.page.query(h.page.pending.value[0])
  h.requests[0].reply({ operation: 'ARCHIVE', requestId: entry.body.requestId, state: 'SUCCEEDED', receipt: lifecycleReceipt(entry) }); await tick()
  const detail = h.requests.find(r => r.url === '/admin/shop/888')
  assert(detail, 'success must refresh the actual target detail')
  detail.reply({ ...lifecycleShop, resourceVersion: '9', lifecycle: 'OPENED', businessStatus: 0 })
  replyRefresh(h); await pending
  assert.equal(h.page.lastReceipt.value.lifecycle, 'ARCHIVED'); assert.equal(h.page.currentDetail.value.lifecycle, 'OPENED'); assert.equal(h.page.currentDetail.value.resourceVersion, '9')
  assert.equal(h.page.quota.value.quota.used, 1); assert.equal(j.all().length, 0)
})

test('current-detail failure or wrong target preserves confirmed receipt and never displays historical state as current', async () => {
  for (const fault of ['network', 'wrong-target']) {
    const h = harness(); await openLifecycle(h, 'RESTORE'); h.page.confirmed.value = true
    const send = h.page.submit(), entry = h.page.pending.value[0].entry
    h.requests.at(-1).reply(lifecycleReceipt(entry)); await tick()
    const detail = h.requests.filter(r => r.url === '/admin/shop/888').at(-1)
    if (fault === 'network') detail.reject(new Error('offline')); else detail.reply({ ...lifecycleShop, id: '999' })
    replyRefresh(h); await send
    assert.equal(h.page.currentDetail.value, null); assert.match(h.page.detailError.value, /已保存/); assert.equal(h.page.lastReceipt.value.operation, 'RESTORE')
    assert.equal(createShopJournal(h.s, scope).all().length, 0); assert.equal(h.requests.filter(r => r.options.method !== 'GET').length, 1)
  }
})
test('old current-detail responses cannot overwrite a newer read, editor, identity or unmounted page', async () => {
  for (const change of ['new-read', 'new-editor', 'identity', 'unmount']) {
    const h = harness(), saved = lifecycleReceipt({ operation: 'ARCHIVE', target: '888', body: { requestId: 'old', expectedVersion: '2' } })
    h.page.lastReceipt.value = saved
    const old = h.page.refreshCurrentDetail(saved), oldRequest = h.requests.at(-1)
    if (change === 'new-read') {
      const next = h.page.refreshCurrentDetail(saved); h.requests.at(-1).reply({ ...lifecycleShop, resourceVersion: '10' }); await next
    } else if (change === 'new-editor') await h.page.openEditor('CREATE')
    else if (change === 'identity') h.setToken('A')
    else h.destroy.forEach(fn => fn())
    oldRequest.reply({ ...lifecycleShop, resourceVersion: '1' }); await old
    assert.equal(h.page.currentDetail.value?.resourceVersion ?? null, change === 'new-read' ? '10' : null)
    assert.equal(h.page.detailError.value, ''); assert.equal(h.page.detailLoading.value, false)
  }
})
