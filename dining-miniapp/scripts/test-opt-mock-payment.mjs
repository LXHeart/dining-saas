import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { createRequire } from 'node:module'

const require = createRequire(import.meta.url)
const Vue = require('vue')
const { renderToString } = require('@vue/server-renderer')
const { parse } = require('@vue/compiler-sfc')
const { compile } = require('@vue/compiler-dom')
const root = new URL('../src/', import.meta.url)
const read = name => fs.readFileSync(new URL(name, root), 'utf8')

// Evaluate the actual local module graph; substitute only transport/config and
// timer waits. No order, payment, settlement or display function is replaced.
function harness(prepare = () => {}) {
  const cache = new Map()
  let tick = Date.parse('2026-12-03T12:00:00Z')
  class Clock extends Date {
    constructor(...args) { super(...(args.length ? args : [tick++])) }
    static now() { return tick++ }
  }
  function load(name) {
    const url = new URL(name, root)
    if (cache.has(url.href)) return cache.get(url.href)
    const bindings = { Date: Clock, setTimeout: fn => { queueMicrotask(fn); return 1 } }
    let source = fs.readFileSync(url, 'utf8')
    source = source.replace(/^import\s+([\s\S]*?)\s+from\s+['"]([^'"]+)['"]\s*;?\s*$/gm, (_, clause, dependency) => {
      const dependencyUrl = new URL(dependency, url)
      let imported
      if (dependencyUrl.pathname.endsWith('/api/config.js')) imported = { USE_MOCK: true }
      else if (dependencyUrl.pathname.endsWith('/api/http.js')) imported = new Proxy({}, { get: () => () => { throw Error('external transport forbidden') } })
      else imported = load(dependencyUrl)
      if (clause.trim().startsWith('*')) bindings[clause.trim().split(/\s+/).at(-1)] = imported
      else for (const item of clause.replace(/[{}]/g, '').split(',')) {
        const [original, local = original] = item.trim().split(/\s+as\s+/)
        bindings[local] = imported[original]
      }
      return ''
    })
    const exported = [...source.matchAll(/export\s+(?:async\s+)?(?:function|const|let|class)\s+(\w+)/g)].map(match => match[1])
    source = source.replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
    const result = new Function(...Object.keys(bindings), source + '\nreturn {' + exported.join(',') + '}')(...Object.values(bindings))
    cache.set(url.href, result)
    return result
  }
  const data = load('api/mock/data.js')
  prepare(data)
  const api = load('api/mini.js')
  return { api, load, data }
}

async function render(h, page, order, overrides = {}) {
  const { descriptor, errors } = parse(read('pages/' + page + '.vue'))
  assert.deepEqual(errors, [])
  const bindings = { api: h.api, serviceStatusPage: { methods: { refreshBusiness() {}, goOwnOrders() {} } }, ServiceNotice: {}, DishThumb: {},
    mapStores: () => ({}), useShopStore() {}, fmtFen: n => (n / 100).toFixed(2), ...h.load('common/pagination.mjs') }
  const source = descriptor.script.content.replace(/^import .*$/gm, '').replace('export default', 'return')
  const def = new Function(...Object.keys(bindings), source)(...Object.values(bindings))
  const compiled = compile(descriptor.template.content, { mode: 'function', prefixIdentifiers: true, isCustomElement: () => true })
  const component = { ...def, render: new Function('Vue', compiled.code)(Vue),
    data: () => ({ ...def.data(), order, list: [order], allLoaded: [order], loadState: 'ok', loading: false,
      shopStore: { tableNo: 'A03' }, serviceMessage: '', serviceView: null, businessLoading: false, salesAllowed: true, ...overrides }) }
  return (await renderToString(Vue.createSSRApp(component))).replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ')
}

const request = (overrides = {}) => ({ shopId: 1001, items: [{ dishId: 1001, qty: 1 }], useStored: false, usePoint: 0, ...overrides })
const plain = value => JSON.parse(JSON.stringify(value))
const assets = async h => plain({ stored: await h.api.getStoredAccount(), point: await h.api.getPointAccount(), profile: await h.api.getMemberProfile() })

async function displayed(h, orderNo, label, amount) {
  const detail = await h.api.getOrder(orderNo)
  const list = await h.api.orderList({ page: 1, pageSize: 100 })
  const summary = list.list.find(row => row.orderNo === orderNo)
  assert(summary, 'created order must be read through list adapter')
  for (const [page, order] of [['order/index', detail], ['order/list', summary]]) {
    const text = await render(h, page, order)
    assert(text.includes(label + ' ¥' + amount), page + ': ' + text)
    assert.doesNotMatch(text, /实付/)
  }
  return { detail, text: await render(h, 'order/index', detail) }
}

test('OPT05 actual Mock create -> prepay -> confirm -> adapter -> both Vue templates', async () => {
  const h = harness()
  const created = await h.api.orderCreate(request(), 'opt05-paid')
  assert.equal(created.payAmount, 5200)
  let shown = await displayed(h, created.orderNo, '应付', '52.00')
  assert.match(shown.text, /微信支付.*待支付/)
  assert.doesNotMatch(shown.text, /已确认支付|付款状态待核对/)
  assert.equal((await h.api.payStatus(created.orderNo)).paid, false)
  const prepay = await h.api.pay(created.orderNo)
  assert.equal(prepay.pkg, 'prepay_id=mock')
  assert.equal((await h.api.payStatus(created.orderNo)).paid, false, 'prepay is not payment confirmation')
  await h.api.mockPaySuccess(created.orderNo)
  shown = await displayed(h, created.orderNo, '原支付金额', '52.00')
  assert.match(shown.text, /微信支付.*已确认支付/)
  assert.equal(shown.detail.paymentDisplay.kind, 'paid')
  assert.equal(shown.detail.payments[0].amount, 5200)
  assert.equal(shown.detail.payments[0].paidAt, shown.detail.paidAt)
  const status = await h.api.payStatus(created.orderNo)
  assert.equal(status.status, 1, 'M22 uses backend status enum')
  assert.equal(status.paid, true)
  const before = await assets(h)
  const paidOrder = plain(shown.detail)
  assert.equal((await h.api.mockPaySuccess(created.orderNo)).repeated, true)
  assert.deepEqual(await assets(h), before, 'duplicate confirmation cannot award twice')
  assert.deepEqual(plain(await h.api.getOrder(created.orderNo)), paidOrder)
})

test('OPT05 pending failure or user exit preserves same unpaid order for a later retry', async () => {
  const h = harness()
  const created = await h.api.orderCreate(request(), 'opt05-retry')
  await h.api.pay(created.orderNo)
  // No trusted callback after either native failure or user exit.
  const before = plain(await h.api.getOrder(created.orderNo))
  await h.api.pay(created.orderNo)
  assert.deepEqual(plain(await h.api.getOrder(created.orderNo)), before)
  const shown = await displayed(h, created.orderNo, '应付', '52.00')
  assert.match(shown.text, /待支付/)
  assert.doesNotMatch(shown.text, /已确认支付/)
  assert.equal((await h.api.payStatus(created.orderNo)).paid, false)
  await h.api.mockPaySuccess(created.orderNo)
  await displayed(h, created.orderNo, '原支付金额', '52.00')
})

test('OPT05 mixed pending payment is allocation, then confirmation consumes frozen assets once', async () => {
  const h = harness()
  const before = await assets(h)
  const created = await h.api.orderCreate(request({ items: [{ dishId: 1001, qty: 8 }], useStored: true, usePoint: 1600 }), 'opt05-mixed')
  assert.equal(created.payAmount, 41600)
  assert.equal(created.wxpayAmount, 5000)
  let shown = await displayed(h, created.orderNo, '应付', '416.00')
  assert.equal(shown.detail.payments.length, 4)
  assert(shown.detail.paymentDisplay.rows.every(row => row.stateText === '待支付'))
  assert.equal((await h.api.getStoredAccount()).frozen, before.stored.frozen + 35000)
  await h.api.mockPaySuccess(created.orderNo)
  shown = await displayed(h, created.orderNo, '原支付金额', '416.00')
  assert(shown.detail.paymentDisplay.rows.every(row => row.stateText === '已确认支付'))
  assert.equal((await h.api.getStoredAccount()).frozen, before.stored.frozen)
  const after = await assets(h)
  await h.api.mockPaySuccess(created.orderNo)
  assert.deepEqual(await assets(h), after)
})

test('OPT05 stored-only creation confirms immediately and releases its frozen allocation', async () => {
  const h = harness()
  const before = await assets(h)
  const created = await h.api.orderCreate(request({ useStored: true }), 'opt05-stored')
  assert.equal(created.needWxpay, false)
  const shown = await displayed(h, created.orderNo, '原支付金额', '52.00')
  assert.match(shown.text, /储值本金.*已确认支付/)
  assert.equal((await h.api.getStoredAccount()).frozen, before.stored.frozen)
  assert.equal((await h.api.getStoredAccount()).principal, before.stored.principal - 5200)
  const after = await assets(h)
  await h.api.mockPaySuccess(created.orderNo)
  assert.deepEqual(await assets(h), after)
})

test('OPT05 legitimate zero from actual settlement has a paid date and no fabricated channel', async () => {
  const h = harness(data => data.coupons.push({ couponNo: 'OPT05-ZERO', type: 1, threshold: 0, discountAmount: 5200,
    status: 1, startAt: '2026-01-01', endAt: '2027-01-01', excludeCombo: 1 }))
  const created = await h.api.orderCreate(request({ couponNo: 'OPT05-ZERO' }), 'opt05-zero')
  assert.equal(created.payAmount, 0)
  const shown = await displayed(h, created.orderNo, '原支付金额', '0.00')
  assert.equal(shown.detail.payments.length, 0)
  assert.doesNotMatch(shown.text, /付款状态待核对|微信支付/)
  assert.equal((await h.api.payStatus(created.orderNo)).paid, true)
})

test('OPT05 cancellation restores pending allocation once and cannot resurrect as paid', async () => {
  const h = harness()
  const before = await assets(h)
  const created = await h.api.orderCreate(request({ items: [{ dishId: 1001, qty: 8 }], useStored: true, usePoint: 1600 }), 'opt05-cancel')
  await h.api.cancelOrder(created.orderNo)
  const shown = await displayed(h, created.orderNo, '订单金额', '416.00')
  assert.equal(shown.detail.paymentDisplay.kind, 'cancelled')
  assert.doesNotMatch(shown.text, /已确认支付|预计付款构成/)
  assert.deepEqual(await assets(h), before)
  const cancelled = plain(shown.detail)
  const status = await h.api.payStatus(created.orderNo)
  assert.equal(status.status, 4)
  assert.equal(status.paid, false)
  assert.equal((await h.api.cancelOrder(created.orderNo)).repeated, true)
  await assert.rejects(h.api.pay(created.orderNo), error => error.code === 3007)
  await assert.rejects(h.api.mockPaySuccess(created.orderNo), error => error.code === 3007)
  assert.deepEqual(plain(await h.api.getOrder(created.orderNo)), cancelled)
  assert.deepEqual(await assets(h), before)
})

test('OPT05 paid orders reject cancellation without changing receipt or assets', async () => {
  const h = harness()
  const created = await h.api.orderCreate(request({ useStored: true }), 'opt05-no-cancel-paid')
  const before = await assets(h), order = plain(await h.api.getOrder(created.orderNo))
  await assert.rejects(h.api.cancelOrder(created.orderNo), error => error.code === 3007)
  assert.deepEqual(await assets(h), before)
  assert.deepEqual(plain(await h.api.getOrder(created.orderNo)), order)
})

test('OPT05 actual completed and refunded seeds preserve original payment and explicit refund record', async () => {
  const h = harness()
  const list = await h.api.orderList({ page: 1 })
  const summary = await render(h, 'order/list', list.list[0], { list: list.list, allLoaded: list.list })
  assert.match(summary, /¥85.00 当前筛选已载入 · 已支付 1 单/)
  let shown = await displayed(h, 'O20261011907', '原支付金额', '85.00')
  assert(shown.detail.paymentDisplay.rows.every(row => row.stateText === '已确认支付'))
  assert.equal((await h.api.payStatus('O20261011907')).paid, true)
  shown = await displayed(h, 'O20261008121', '原支付金额', '120.00')
  assert.match(shown.text, /退款记录 ¥120.00/)
  assert.doesNotMatch(shown.text, /已到账|净实付/)
  assert.equal((await h.api.payStatus('O20261008121')).paid, false)
  const before = plain(shown.detail)
  await assert.rejects(h.api.pay('O20261008121'), error => error.code === 3007)
  await assert.rejects(h.api.mockPaySuccess('O20261008121'), error => error.code === 3007)
  assert.deepEqual(plain(await h.api.getOrder('O20261008121')), before)
})

test('OPT05 partial refund fixture preserves original amount and cannot become new paid confirmation', async () => {
  const h = harness(data => {
    const order = structuredClone(data.orders[1])
    Object.assign(order, { orderNo: 'OPT05-REFUNDING', status: 6, statusName: '退款中', paidAt: '2026-10-08T12:10:00' })
    order.payments = [{ payChannel: 1, channelName: '微信支付', amount: 12000, refundedAmount: 3000, status: 2, paidAt: order.paidAt }]
    data.orders.push(order)
  })
  const shown = await displayed(h, 'OPT05-REFUNDING', '原支付金额', '120.00')
  assert.match(shown.text, /退款记录 ¥30.00/)
  assert.equal((await h.api.payStatus('OPT05-REFUNDING')).paid, false)
  await assert.rejects(h.api.mockPaySuccess('OPT05-REFUNDING'), error => error.code === 3007)
})

test('OPT05 incomplete historical paid evidence stays unknown instead of synthetic paid or zero', async () => {
  const h = harness(data => data.orders.push({ orderNo: 'OPT05-UNKNOWN', status: 2, statusName: '已支付', payAmount: 5200, payments: [] }))
  const order = await h.api.getOrder('OPT05-UNKNOWN')
  const text = await render(h, 'order/index', order)
  assert.match(text, /付款状态待核对/)
  assert.doesNotMatch(text, /原支付金额|已确认支付/)
  assert.equal((await h.api.payStatus('OPT05-UNKNOWN')).paid, false)
  await assert.rejects(h.api.mockPaySuccess('OPT05-UNKNOWN'), error => error.code === 3007)
})
