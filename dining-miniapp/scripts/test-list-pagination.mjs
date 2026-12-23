import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { beginPage, resetPagination, mapPageResult, collectPages } from '../src/common/pagination.mjs'
import { couponInstant, couponValidity } from '../src/common/coupon.js'
import { orderPaymentDisplay } from '../src/common/order-payment-display.mjs'

const read = path => fs.readFileSync(new URL('../src/' + path, import.meta.url), 'utf8')
const strip = text => text.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const copy = data => JSON.parse(JSON.stringify(data))
const tick = () => new Promise(resolve => setImmediate(resolve))
const pending = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve=a; reject=b }); return { promise, resolve, reject } }
const pageResult = (records, params, total = records.length) => ({ records, total, page: params.page, pageSize: params.pageSize })
const order = i => ({ orderNo: 'O' + i, status: i === 20 ? 0 : 3, payAmount: 100, createdAt: '2026-11-29T10:00:00', paidAt: i === 20 ? null : '2026-11-29T10:00:00' })
const coupon = (i, status = 0) => ({ couponNo: 'C' + i, name: '热汤代金券 ' + i, type: 2, faceValue: 100, status })

function harness(name = 'order/list', clock = {}) {
  let identity = 1
  const calls = [], toasts = [], listeners = [], shop = { shopId: 'A', shopEpoch: 0 }
  let transport = async () => { throw Error('supply response') }
  const ctx = vm.createContext({ beginPage, resetPagination, mapPageResult, collectPages, orderPaymentDisplay, couponInstant, couponValidity, setTimeout, clearTimeout, ...clock,
    USE_MOCK: false, serviceStatusPage: {}, ServiceNotice: {}, mapStores: () => ({}), useShopStore: () => shop,
    captureMiniIdentity: () => identity, isCurrentMiniIdentity: who => who === identity,
    onMiniIdentityChange: fn => { listeners.push(fn); return () => listeners.splice(listeners.indexOf(fn), 1) },
    fmtFen: x => x, guard: () => false, payOrder: async () => ({ ok: true }),
    uni: { showToast: x => toasts.push(x), stopPullDownRefresh() {} },
    get: async (path, params) => { calls.push({ path, params: copy(params) }); return transport(path, params) } })
  vm.runInContext('{' + strip(read('api/mini.js')) + '\nglobalThis.api={orderList,getCoupons,getAllCoupons};}', ctx)
  vm.runInContext(strip(read('pages/' + name + '.vue').match(/<script>([\s\S]*?)<\/script>/)[1]).replace('export default', 'globalThis.component='), ctx)
  const def = ctx.component, instance = { ...def.data(), shopStore: shop, serviceVisible: true,
    captureServiceAction() { const who=identity; return () => this.serviceVisible && who === identity }, showServiceError() {} }
  for (const [name, fn] of Object.entries(def.methods)) instance[name] = fn.bind(instance)
  for (const [name, fn] of Object.entries(def.computed || {})) Object.defineProperty(instance, name, { get: fn.bind(instance) })
  return { page: instance, def, calls, toasts, shop, api: ctx.api,
    serve: fn => { transport = fn }, identity: () => { identity++; listeners.slice().forEach(fn => fn()) } }
}

test('order groups are sent before pagination; pending item beyond old first 20 is returned', async () => {
  const h = harness(), records = Array.from({ length: 41 }, (_, i) => order(i))
  h.serve(async (_, params) => {
    const group = { pending: [0], ongoing: [1, 2], completed: [3], refund: [5, 6] }[params.statusGroup]
    const selected = group ? records.filter(row => group.includes(row.status)) : records
    return pageResult(selected.slice((params.page - 1) * 20, params.page * 20), params, selected.length)
  })
  await h.page.switchTab(1)
  assert.deepEqual(h.calls[0].params, { page: 1, pageSize: 20, statusGroup: 'pending' })
  assert.equal(h.page.list[0].orderNo, 'O20'); assert.equal(h.page.list[0].status, 1); assert.equal(h.page.total, 1)
  for (const [key, group] of [[2, 'ongoing'], [4, 'completed'], ['refund', 'refund'], [0, 'all']]) {
    await h.page.switchTab(key); assert.equal(h.calls.at(-1).params.statusGroup, group); assert.equal(h.calls.at(-1).params.page, 1)
  }
})

test('consecutive reach-bottom events cannot skip page 2; failure retries same page before page 3', async () => {
  const h = harness(), second = pending(), records = Array.from({ length: 41 }, (_, i) => order(i))
  h.serve(async (_, params) => params.page === 2 ? second.promise : pageResult(records.slice(0, 20), params, 41))
  await h.page.load(); const loading = h.def.onReachBottom.call(h.page)
  await h.def.onReachBottom.call(h.page); await h.def.onReachBottom.call(h.page)
  assert.equal(h.calls.length, 2); assert.equal(h.page.page, 1); assert.equal(h.page.list.length, 20)
  second.reject(Error('offline')); await loading
  assert.equal(h.page.page, 1); assert.equal(h.page.loadError, true); assert.equal(h.page.list.length, 20)
  h.serve(async (_, params) => pageResult(records.slice((params.page - 1) * 20, params.page * 20), params, 41))
  await h.page.retry(); assert.equal(h.page.page, 2); assert.equal(h.page.list.length, 40)
  await h.def.onReachBottom.call(h.page); assert.equal(h.page.list.length, 41)
  await h.def.onReachBottom.call(h.page)
  assert.deepEqual(h.calls.map(c => c.params.page), [1, 2, 2, 3])
  assert.equal(new Set(h.page.list.map(o => o.orderNo)).size, 41)
})

test('payment from page 2 explicitly refreshes page 1 then appends page 2 again', async () => {
  const h = harness(), records = Array.from({ length: 41 }, (_, i) => order(i))
  h.serve(async (_, params) => pageResult(records.slice((params.page - 1) * 20, params.page * 20), params, 41))
  await h.page.load(); await h.page.load(true); await h.page.pay(h.page.list[20])
  assert.equal(h.page.page, 1); assert.equal(h.page.list.length, 20); assert.equal(h.page.list[0].orderNo, 'O0')
  await h.page.load(true)
  assert.deepEqual(h.calls.map(c => c.params.page), [1, 2, 1, 2])
})

for (const changed of ['filter', 'identity', 'shop', 'hide']) test('stale order success and failure cannot overwrite ' + changed, async () => {
  for (const fail of [false, true]) {
    const h = harness(), old = pending()
    h.serve(() => old.promise); const request = h.page.load()
    h.serve(async (_, params) => pageResult([{ ...order(99), status: 0 }], params))
    if (changed === 'filter') await h.page.switchTab(1)
    else if (changed === 'identity') { h.identity(); await h.page.resetServiceSubject() }
    else if (changed === 'shop') { h.shop.shopId = 'B'; h.shop.shopEpoch++; h.def.watch['shopStore.shopEpoch'].call(h.page); await tick() }
    else { h.page.serviceVisible = false; h.def.onHide.call(h.page) }
    const expected = copy(h.page.list)
    fail ? old.reject(Error('old failure')) : old.resolve(pageResult([order(0)], { page: 1, pageSize: 20 }))
    await request
    assert.deepEqual(copy(h.page.list), expected); assert.equal(h.page.loadError, false)
  }
})

test('coupon adapter retains trusted metadata and state conversion', async () => {
  const h = harness()
  h.serve(async (_, params) => pageResult([coupon(22, 3)], params, 41))
  const r = await h.api.getCoupons({ status: 3, page: 3, pageSize: 20 })
  assert.equal(r.total, 41); assert.equal(r.page, 3); assert.equal(r.pageSize, 20); assert.equal(r.list[0].status, 4)
  assert.deepEqual(h.calls[0].params, { status: 3, page: 3, pageSize: 20 })
})

test('coupon page reads all 41 available coupons and finds expired and void rows across mixed pages', async () => {
  const h = harness('coupon/index'), records = Array.from({ length: 41 }, (_, i) => coupon(i))
  h.page.visible = true
  h.serve(async (_, params) => {
    const selected = params.status === 0 ? records : [...records, coupon(102, 2), coupon(103, 3)]
    return pageResult(selected.slice((params.page - 1) * 20, params.page * 20), params, selected.length)
  })
  await h.page.load(); assert.equal(h.page.list.length, 41); assert.equal(h.page.list[20].couponNo, 'C20')
  assert.deepEqual(h.calls.map(c => c.params.page), [1, 2, 3])
  await h.page.switchTab(3)
  assert.deepEqual(copy(h.page.list.map(c => c.status)), [3, 4]); assert.equal(h.page.statusText(h.page.list[1]), '已作废')
  assert.deepEqual(h.calls.slice(3).map(c => c.params), [1, 2, 3].map(page => ({ page, pageSize: 20 })))
})

test('coupon bag moves a live unused coupon at its Shanghai deadline without another request', async () => {
  const morning = Date.parse('2026-12-02T08:30:00+08:00')
  const evening = Date.parse('2026-12-02T23:30:00+08:00')
  let now = evening - 1, timer = null
  const h = harness('coupon/index', {
    Date: class extends Date { static now() { return now } },
    setTimeout(callback, delay) { timer = { callback, delay }; return 7 },
    clearTimeout() { timer = null }
  })
  const records = [
    { ...coupon(1), expireAt: morning },
    { ...coupon(2), expireAt: '2026-12-02T15:30:00Z' },
    { ...coupon(3), expireAt: 'malformed' },
    coupon(4, 1), coupon(5, 2), coupon(6, 3)
  ]
  h.page.visible = true
  h.serve(async (_, p) => pageResult(records.filter(r => p.status == null || r.status === p.status), p))
  await h.page.load()
  assert.deepEqual(copy(h.page.list.map(c => c.couponNo)), ['C2', 'C3'])
  assert.equal(h.page.expiryText(h.page.list[0]), '有效期至 2026-12-02 23:30:00')
  assert.equal(h.page.statusText(h.page.list[1]), '有效期待核对')
  assert.equal(timer.delay, 1)
  now = evening
  timer.callback()
  assert.deepEqual(copy(h.page.list.map(c => c.couponNo)), ['C3'])
  assert.equal(h.calls.length, 1)
  await h.page.switchTab(3)
  assert.deepEqual(copy(h.page.list.map(c => c.couponNo)), ['C1', 'C2', 'C5', 'C6'])
  await h.page.switchTab(2)
  assert.deepEqual(copy(h.page.list.map(c => c.couponNo)), ['C4'])
  assert.deepEqual(h.calls.map(c => c.params.status), [0, undefined, 1])
  now = evening - 1
  await h.page.switchTab(1)
  assert.equal(timer.delay, 1)
  h.def.onHide.call(h.page)
  assert.equal(timer, null)
})

test('coupon partial failure is not an empty success and retry obtains the full collection', async () => {
  const h = harness('coupon/index'), records = Array.from({ length: 21 }, (_, i) => coupon(i)); h.page.visible = true
  h.serve(async (_, p) => { if (p.page === 2) throw Error('network'); return pageResult(records.slice(0, 20), p, 21) })
  await h.page.load(); assert.equal(h.page.loadError, true); assert.equal(h.page.list.length, 0); assert.equal(h.page.loadedCount, 20)
  h.serve(async (_, p) => pageResult(records.slice((p.page - 1) * 20, p.page * 20), p, 21))
  await h.page.load(); assert.equal(h.page.loadError, false); assert.equal(h.page.list.length, 21)
})

for (const changed of ['filter', 'identity', 'shop', 'hide']) test('coupon in-flight result is invalidated by ' + changed, async () => {
  const h = harness('coupon/index'), old = pending(); h.page.visible = true
  h.serve(() => old.promise); const request = h.page.load()
  if (changed === 'filter') h.page.cur = 2
  if (changed === 'identity') h.identity()
  if (changed === 'shop') { h.shop.shopId = 'B'; h.shop.shopEpoch++ }
  if (changed === 'hide') h.def.onHide.call(h.page)
  old.resolve(pageResult(Array.from({ length: 20 }, (_, i) => coupon(i)), { page: 1, pageSize: 20 }, 41)); await request
  assert.equal(h.calls.length, 1); assert.equal(h.page.all.length, 0); assert.equal(h.page.loadError, false)
})

for (const fault of ['missing-total', 'empty-middle', 'duplicate', 'changing-total']) test('complete reads reject ' + fault + ' without silent truncation', async () => {
  const h = harness()
  h.serve(async (_, p) => {
    if (fault === 'missing-total') return { records: [] }
    if (p.page === 1) return pageResult(Array.from({ length: 20 }, (_, i) => coupon(i)), p, 21)
    return pageResult(fault === 'empty-middle' ? [] : [coupon(fault === 'duplicate' ? 0 : 20)], p, fault === 'changing-total' ? 22 : 21)
  })
  await assert.rejects(h.api.getAllCoupons(0)); assert.ok(h.calls.length <= 2)
})

test('empty complete result stops after exactly one page with trusted total zero', async () => {
  const h = harness(); h.serve(async (_, p) => pageResult([], p, 0))
  assert.deepEqual(await h.api.getAllCoupons(0), []); assert.equal(h.calls.length, 1)
})
