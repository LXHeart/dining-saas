import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import fs from 'node:fs'
import vm from 'node:vm'
import crypto from 'node:crypto'
import test from 'node:test'
import assert from 'node:assert/strict'
import { ref, computed, watch } from 'vue'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import { createCalendarJournal, canonicalCalendar, emptyCalendar, tradingText, calendarFailure } from '../src/utils/shopCalendarIntent.js'
import { createShopJournal } from '../src/utils/shopResourceIntent.js'
const scope = { environment: 'http://local/', tenantId: '123', actorId: '456' }
const storage = () => { const m = new Map(); return { m, get length() { return m.size }, key: i => [...m.keys()][i] ?? null, getItem: k => m.get(k) ?? null, setItem: (k, v) => m.set(k, String(v)), removeItem: k => m.delete(k) } }
const body = (requestId = 'original') => ({ contractVersion: 1, requestId, expectedResourceVersion: '9007199254740999', expectedCalendarVersion: '0', reason: '调整营业安排', calendar: emptyCalendar() })
const receipt = (e, patch = {}) => ({ contractVersion: 1, operation: 'CALENDAR_SAVE', requestId: e.body.requestId, shopId: e.target, resourceVersion: String(BigInt(e.body.expectedResourceVersion) + 1n), calendarVersion: String(BigInt(e.body.expectedCalendarVersion) + 1n), calendarHash: e.calendarHash, completedAt: 1794189600000, replayed: false, ...patch })
test('canonical seven-day calendar and explicit overnight offsets remain stable', () => {
  const c = emptyCalendar(); c.weekly[0] = { dayOfWeek: 1, mode: 'SLOTS', slots: [{ start: '22:00', end: '02:00', endDayOffset: 1 }, { start: '09:00', end: '12:00', endDayOffset: 0 }] }
  c.exceptions = [{ date: '2027-01-02', mode: 'CLOSED', slots: [] }, { date: '2027-01-01', mode: 'ALL_DAY', slots: [] }]
  const sorted = canonicalCalendar(c); c.weekly.reverse(); c.exceptions.reverse(); assert.deepEqual(canonicalCalendar(c), sorted)
  assert.equal(sorted.weekly[0].slots[0].start, '09:00'); assert.equal(sorted.weekly[0].slots[1].endDayOffset, 1)
  c.weekly[6].slots.find(s => s.start === '22:00').endDayOffset = 0; assert.throws(() => canonicalCalendar(c), /时长/)
})
test('invalid date, duplicated weekdays and extra fields cannot enter journal', () => {
  for (const change of [c => c.weekly[6].dayOfWeek = 1, c => c.exceptions.push({ date: '2026-02-30', mode: 'CLOSED', slots: [] }), c => c.weekly[0].extra = true, c => c.weekly[0].slots.push({ start: '10:00', end: '11:00', endDayOffset: 0 })]) { const c = emptyCalendar(); change(c); assert.throws(() => canonicalCalendar(c)) }
})
test('journal freezes exact content, verifies SHA and isolates environment, actor, tenant and target', async () => {
  const s = storage(), j = createCalendarJournal(s, scope), input = body(), e = await j.save('1001', input); input.calendar.weekly[0].mode = 'ALL_DAY'; await j.verify(e)
  assert.equal(e.body.calendar.weekly[0].mode, 'CLOSED'); assert.equal(e.calendarHash, crypto.createHash('sha256').update(JSON.stringify(emptyCalendar())).digest('hex'))
  for (const patch of [{ actorId: '789' }, { tenantId: '789' }, { environment: 'http://other/' }]) assert.deepEqual(createCalendarJournal(s, { ...scope, ...patch }).all(), [])
  await assert.rejects(j.save('1001', body('different')), /原|日历申请/); await j.save('1002', body('different')); assert.equal(j.all().length, 2)
})
for (const [name, patch] of Object.entries({ key: { requestId: 'other' }, shop: { shopId: '1002' }, oldContract: { contractVersion: 2 }, operation: { operation: 'HOURS' }, calendarVersion: { calendarVersion: '2' }, resourceVersion: { resourceVersion: '9007199254741001' }, numericVersion: { resourceVersion: 9007199254741000 }, hash: { calendarHash: 'a'.repeat(64) }, missingReplay: { replayed: undefined }, time: { completedAt: '1794189600000' }, extra: { extra: true } })) test('mismatched receipt retains intent: ' + name, async () => { const s = storage(), j = createCalendarJournal(s, scope), e = await j.save('1001', body()); assert.throws(() => j.complete(e, receipt(e, patch))); assert.equal(j.all().length, 1) })
test('no persistence, damaged data or changed other-tab entry never sends or clears', async () => {
  const broken = storage(); broken.setItem = () => {}; await assert.rejects(createCalendarJournal(broken, scope).save('1001', body()))
  const s = storage(), j = createCalendarJournal(s, scope), e = await j.save('1001', body()); const k = s.key(0), altered = JSON.parse(s.getItem(k)); altered.body.reason = 'other tab'; s.setItem(k, JSON.stringify(altered)); assert.throws(() => j.complete(e, receipt(e))); assert.equal(j.all()[0].body.reason, 'other tab')
  altered.calendarHash = 'a'.repeat(64); s.setItem(k, JSON.stringify(altered)); await assert.rejects(j.verify(j.all()[0])); s.setItem(k, '{broken'); assert.throws(() => j.all())
})
test('NOT_FOUND alone never permits discarding; success and known rejection use exact old intent', async () => {
  const s = storage(), j = createCalendarJournal(s, scope), e = await j.save('1001', body()), result = { requestId: 'original', state: 'NOT_FOUND', receipt: null }
  for (const code of [null, 2003, 5000]) assert.throws(() => j.discardRejected(e, code, result))
  assert.throws(() => j.discardRejected(e, 3014, { ...result, receipt: {} })); j.discardRejected(e, 3014, result); assert.equal(j.all().length, 0)
  const next = await j.save('1001', body('next')); await j.verify(next); j.complete(next, receipt(next, { replayed: true })); assert.equal(j.all().length, 0)
})
const root = new URL('../', import.meta.url)
const apiSource = fs.readFileSync(new URL('src/api/index.js', root), 'utf8').replace(/^import .*$/gm, '').replaceAll('import.meta.env', '({VITE_USE_MOCK:"false",VITE_API_BASE:""})').replace(/\bexport (?=(const|function|class)\b)/g, '').replace(/^export default api\s*$/gm, '') + '\nglobalThis.sut={api,setToken,captureIdentity,configureShopContext};'
const source = fs.readFileSync(new URL('src/pages/shop/ShopCalendarEditor.vue', root), 'utf8'), script = source.match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
const tick = () => new Promise(r => setImmediate(r))
async function until(condition) { for (let i = 0; i < 100; i++) { if (condition()) return; await new Promise(r => setTimeout(r, 2)) }; assert(condition(), 'expected asynchronous work to reach checkpoint') }
function harness(s = storage()) {
  const props = { target: null, blocked: false }, requests = [], mounted = [], destroy = [], events = [], listeners = new Map(), stops = []
  const perm = { user: { merchantId: '123', id: '456' }, can: () => true }
  const ctx = { URL, URLSearchParams, AbortController, TextEncoder, setTimeout, clearTimeout, Date, BigInt, crypto: crypto.webcrypto, localStorage: s, window: { location: { origin: 'http://local', pathname: '/shop' }, addEventListener: (k, fn) => listeners.set(k, fn), removeEventListener: k => listeners.delete(k) }, ref, computed, watch: (...args) => stops.push(watch(...args)), defineProps: () => props, defineEmits: () => (...args) => events.push(args), onMounted: fn => mounted.push(fn), onBeforeUnmount: fn => destroy.push(fn), usePermissionStore: () => perm,
    createCalendarJournal, emptyCalendar, canonicalCalendar, tradingText, calendarFailure, createShopJournal,
    fetch: (url, options) => new Promise((resolve, reject) => requests.push({ url, options, reject, answered: false, reply(data, code = 0) { this.answered = true; resolve({ status: 200, json: async () => ({ code, data, msg: code ? '拒绝' : 'ok' }) }) } })) }
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport })); vm.runInContext(apiSource, ctx); ctx.sut.setToken('A'); vm.runInContext(`{${script}\nglobalThis.page={load,readJournal,preview,submit,send,query,discard,base,draft,reason,at,proof,current,ready,blocked,pending,error,busy,saved,journalError,storageChanged};}`, ctx); ctx.page.readJournal()
  return { ...ctx.sut, page: ctx.page, props, requests, s, mounted, destroy: () => { destroy.forEach(fn => fn()); stops.forEach(fn => fn()) }, events, perm }
}
const config = id => ({ contractVersion: 1, shopId: id, resourceVersion: '7', calendarVersion: '1', configurationStatus: 'ACTIVE', calendar: emptyCalendar(), legacyHours: [], issues: [], evaluatedAt: 1794189600000 })
const trading = id => ({ tradingContractVersion: 1, shopId: id, lifecycle: 'OPENED', businessStatus: 1, calendarVersion: '1', calendarStatus: 'ACTIVE', scheduleState: 'CLOSED', isOpenNow: false, scheduleDate: null, windowStart: null, windowEnd: null, businessDate: null, businessDayStatus: 'UNCONFIGURED', zone: 'Asia/Shanghai', evaluatedAt: 1794189600000, nextBoundaryAt: null, canAcceptNewOrder: false, statusReason: 'SHOP_CALENDAR_CLOSED' })
function replyReads(h) { for (const r of h.requests.filter(r => !r.answered && r.options.method === 'GET' && !r.url.includes('/requests/'))) { const id = r.url.split('/')[3]; r.reply(r.url.endsWith('/trading-state') ? trading(id) : config(id)) } }
async function open(h, id = '1001') { h.props.target = { id, name: '测试店' + id }; const p = h.page.load(); replyReads(h); await p }
async function preview(h) { h.page.reason.value = '调整规则'; const p = h.page.preview(); const r = h.requests.at(-1); assert.match(r.url, /\/calendar\/preview$/); const input = JSON.parse(r.options.body); assert.equal(input.expectedCalendarVersion, '1'); assert.equal(input.expectedResourceVersion, '7'); assert.equal(input.requestId, undefined); r.reply({ preview: true, valid: true, issues: [], currentResourceVersion: '7', currentCalendarVersion: '1', trading: trading(h.props.target.id) }); await p; assert.equal(h.page.ready.value, true) }
test('actual API, editor preview and durable send recover unknown result without a new key', async () => {
  const h = harness(); await open(h); await preview(h); const p = h.page.submit(); await until(() => h.requests.some(r => r.options.method === 'PUT')); const r = h.requests.at(-1), e = h.page.pending.value[0].entry
  assert.match(r.url, /\/1001\/calendar$/); assert.equal(r.options.headers['Idempotency-Key'], e.body.requestId); assert.equal(createCalendarJournal(h.s, scope).all().length, 1); r.reject(new Error('lost')); await p
  const item = h.page.pending.value[0], q = h.page.query(item); await until(() => h.requests.at(-1).url.includes('/requests/')); h.requests.at(-1).reply({ requestId: e.body.requestId, state: 'NOT_FOUND', receipt: null }); await q; assert.equal(item.state, 'NOT_FOUND')
  const retry = h.page.send(item); await until(() => h.requests.at(-1).options.method === 'PUT'); assert.equal(h.requests.at(-1).options.body, r.options.body); h.requests.at(-1).reply(receipt(e)); await until(() => h.requests.at(-1).url.endsWith('/trading-state')); replyReads(h); await retry
  assert.equal(h.page.pending.value.length, 0); assert.equal(h.page.saved.value.shopId, '1001'); assert.equal(h.page.current.value.statusReason, 'SHOP_CALENDAR_CLOSED'); h.destroy()
})
test('editing a preview, unknown writes and shared resource requests prevent a new intent', async () => {
  const h = harness(); await open(h); await preview(h); h.page.draft.value.weekly[0].mode = 'ALL_DAY'; assert.equal(h.page.ready.value, false); const count = h.requests.length; await h.page.submit(); assert.equal(h.requests.length, count)
  await preview(h); createShopJournal(h.s, scope).save('UPDATE', '1001', { contractVersion: 2, requestId: 'resource', expectedVersion: '7', reason: 'other', patch: { city: 'x' } }); await h.page.submit(); assert.match(h.page.error.value, /原资料/); assert.equal(h.requests.filter(r => r.options.method === 'PUT').length, 0); h.destroy()
})
test('identity and editor changes suppress late success; original journal remains recoverable', async () => {
  for (const changeIdentity of [true, false]) {
    const h = harness(); await open(h); await preview(h); const p = h.page.submit(); await until(() => h.requests.some(r => r.options.method === 'PUT')); const send = h.requests.at(-1), e = h.page.pending.value[0].entry
    if (changeIdentity) h.setToken('B'); else await open(h, '1002')
    send.reply(receipt(e)); await p
    if (changeIdentity) { assert.equal(h.page.saved.value, null); assert.equal(createCalendarJournal(h.s, scope).all().length, 1) }
    else { assert.equal(h.page.base.value.shopId, '1002'); assert.equal(h.page.saved.value.shopId, '1001'); assert.equal(h.page.pending.value.length, 0) }
    h.destroy()
  }
})
test('cold recovery is GET only; malformed result does not remove original entry', async () => {
  const s = storage(), e = await createCalendarJournal(s, scope).save('1001', body()), h = harness(s), p = h.mounted[0](); await until(() => h.requests.length === 1); assert.equal(h.requests[0].options.method, 'GET'); assert.match(h.requests[0].url, /\/1001\/calendar\/requests\/original$/); h.requests[0].reply({ requestId: 'original', state: 'SUCCEEDED', receipt: receipt(e, { shopId: '1002' }) }); await p
  assert.equal(h.page.pending.value.length, 1); assert.equal(h.page.pending.value[0].state, 'UNKNOWN'); assert.equal(h.requests.length, 1); h.destroy()
})
test('failed persistence is zero PUT and preview version conflict leaves draft intact', async () => {
  const h = harness(); await open(h); h.page.reason.value = '原草稿'; const original = JSON.stringify(h.page.draft.value), p = h.page.preview(); h.requests.at(-1).reply(null, 3014); await p; assert.equal(JSON.stringify(h.page.draft.value), original); assert.equal(h.page.ready.value, false)
  await preview(h); h.s.setItem = () => { throw Error('storage full') }; await h.page.submit(); assert.equal(h.requests.filter(r => r.options.method === 'PUT').length, 0); assert.match(h.page.error.value, /storage/); h.destroy()
})
test('actual Vue template compiles and retains explicit weekly, exception, preview and recovery controls', () => { const { descriptor } = parse(source); const js = compileScript(descriptor, { id: 'calendar' }); const result = compileTemplate({ id: 'calendar', filename: 'ShopCalendarEditor.vue', source: descriptor.template.content, compilerOptions: { bindingMetadata: js.bindings } }); assert.deepEqual(result.errors, []); for (const text of ['每周营业安排', '指定日期例外', '预览营业安排', '保存营业日历', '按原内容继续申请']) assert.match(result.code, new RegExp(text)) })


test('timeout and transport failure keep the result unknown with a recovery instruction', () => {
  assert.match(calendarFailure(new DOMException('signal is aborted without reason', 'AbortError')), /超时.*尚未确认.*原申请.*查询/)
  assert.match(calendarFailure(new TypeError('Failed to fetch')), /网络.*尚未确认.*查询原申请/)
})
function tradingPanel() {
  const h = harness(), props = { target: { id: '1001', name: '本店' } }, timers = [], cleanup = [], mounted = [], stops = []
  const ctx = { ref, computed, watch: (...args) => stops.push(watch(...args)), defineProps: () => props, defineEmits: () => () => {},
    api: h.api, captureIdentity: h.captureIdentity, isCurrentIdentity: x => x.token === h.captureIdentity().token && x.identityEpoch === h.captureIdentity().identityEpoch,
    onIdentityChange: () => () => {}, onMounted: fn => mounted.push(fn), onBeforeUnmount: fn => cleanup.push(fn), tradingText,
    setTimeout: (fn, ms) => { const t = { fn, ms }; timers.push(t); return t }, clearTimeout: t => t.cancelled = true }
  const source = fs.readFileSync(new URL('src/pages/shop/ShopTradingState.vue', root), 'utf8')
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport })); vm.runInContext(source.match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '') + '\nglobalThis.panel={load,view,error,loading,message};', ctx)
  return { ...h, panel: ctx.panel, props, timers, cleanup: () => { cleanup.forEach(f => f()); stops.forEach(f => f()); h.destroy() } }
}
test('read-only trading panel uses only trading GET, invalidates before retry and rejects wrong target', async () => {
  const h = tradingPanel(), p = h.panel.load(); assert.equal(h.requests.length, 1); assert.equal(h.requests[0].options.method, 'GET'); assert.equal(h.requests[0].url, '/admin/shop/1001/trading-state')
  h.requests[0].reply(trading('1001')); await p; assert.equal(h.panel.message.value, '今日未安排营业')
  h.timers.at(-1).fn(); assert.equal(h.panel.view.value, null); assert.equal(h.requests.length, 2)
  h.requests[1].reply(trading('1002')); await tick(); assert.equal(h.panel.view.value, null); assert.match(h.panel.message.value, /暂未读取/)
  assert(h.requests.every(r => r.options.method === 'GET' && r.url.endsWith('/trading-state'))); h.cleanup()
})
test('read-only trading panel ignores old-target and old-identity responses', async () => {
  for (const identity of [false, true]) {
    const h = tradingPanel(), p = h.panel.load(); if (identity) h.setToken('B'); else h.props.target = { id: '1002', name: '新店' }
    h.requests[0].reply(trading('1001')); await p; assert.equal(h.panel.view.value, null); h.cleanup()
  }
})

test('CAL-GUI-01 actual IF016 admin trading response without mini-only isOpenNow remains readable', async () => {
  const h = tradingPanel(), p = h.panel.load(), actual = trading('1001'); delete actual.isOpenNow
  h.requests[0].reply(actual); await p; assert.equal(h.panel.message.value, '今日未安排营业'); h.cleanup()
})
