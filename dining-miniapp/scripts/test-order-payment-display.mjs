import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { createRequire } from 'node:module'
import { mapPageResult, beginPage, resetPagination } from '../src/common/pagination.mjs'
const require = createRequire(import.meta.url)
const Vue = require('vue')
const { renderToString } = require('@vue/server-renderer')
const { parse } = require('@vue/compiler-sfc')
const { compile } = require('@vue/compiler-dom')
const read = name => fs.readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const strip = s => s.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const displayPath = new URL('../src/common/order-payment-display.mjs', import.meta.url)
// The pre-fix run exercises the existing mapper/templates without inventing a projection.
const display = fs.existsSync(displayPath) ? await import(displayPath) : {}
const ctx = vm.createContext({ ...display })
vm.runInContext(strip(read('api/mini.js')) + '\nglobalThis.mapOrder={toOrderSummary,toOrderDetail};', ctx)
const { toOrderSummary, toOrderDetail } = ctx.mapOrder
const base = { orderNo: 'O112945402101104640', status: 0, payAmount: 4500, paidAt: null, originAmount: 4500, discountAmount: 0,
  firstDishName: '山菌炖鸡', itemCount: 1, items: [{ itemId: 'I', dishNameSnapshot: '山菌炖鸡', qty: 1, payableAmount: 4500 }],
  payments: [{ payChannel: 1, channelName: '微信支付', amount: 4500, refundedAmount: 0, status: 0, paidAt: null }] }
const paidAt = '2026-11-08T12:00:00'
async function render(page, order, overrides = {}) {
  const { descriptor, errors } = parse(read('pages/' + page + '.vue')); assert.deepEqual(errors, [])
  const bindings = { ...display, serviceStatusPage: { methods: { refreshBusiness() {}, goOwnOrders() {} } }, ServiceNotice: {}, DishThumb: {},
    mapStores: () => ({}), useShopStore() {}, useCartStore() {}, useMemberStore() {}, markRaw: Vue.markRaw, beginPage, resetPagination,
    fmtFen: n => (n / 100).toFixed(2) }
  const def = new Function(...Object.keys(bindings), strip(descriptor.script.content).replace('export default', 'return'))(...Object.values(bindings))
  const compiled = compile(descriptor.template.content, { mode: 'function', prefixIdentifiers: true, isCustomElement: () => true })
  const render = new Function('Vue', compiled.code)(Vue)
  const component = { ...def, render, data: () => ({ ...def.data(), order, list: [order], allLoaded: [], loadState: 'ok', loading: false,
    shopStore: { tableNo: 'A02' },
    serviceMessage: '', serviceView: null, businessLoading: false, salesAllowed: true, ...overrides }) }
  const html = await renderToString(Vue.createSSRApp(component))
  return html.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ')
}
async function both(dto, label, amount = '¥45.00') {
  for (const [page, mapped] of [['order/list', toOrderSummary(dto)], ['order/index', toOrderDetail(dto)]]) {
    const text = await render(page, mapped)
    assert(text.includes(label + ' ' + amount), page + ': ' + text)
    assert(!text.includes('实付'), page + ': must not claim current net payment')
  }
}
test('unpaid real order renders payable in both pages and pending allocation in detail', async () => {
  await both(base, '应付')
  const text = await render('order/index', toOrderDetail(base))
  assert.match(text, /预计付款构成/); assert.match(text, /微信支付.*待支付/)
})
test('pending mixed payment is allocation, including reserved stored value and points', async () => {
  const dto = { ...base, payments: [{ ...base.payments[0], amount: 3000 },
    { payChannel: 2, channelName: '储值本金', amount: 1000, status: 0, paidAt: null, refundedAmount: 0 },
    { payChannel: 4, channelName: '积分抵现', amount: 500, status: 0, paidAt: null, refundedAmount: 0 }] }
  const text = await render('order/index', toOrderDetail(dto))
  assert.match(text, /预计付款构成/); assert.match(text, /储值本金.*待支付/); assert.match(text, /积分抵现.*待支付/); assert.doesNotMatch(text, /已确认支付/)
})
for (const status of [1, 2, 3, 5, 6]) test('confirmed backend status ' + status + ' shows original amount, never refund arrival', async () => {
  const dto = { ...base, status, paidAt, payments: [{ ...base.payments[0], status: status === 6 ? 3 : 1, paidAt, refundedAmount: status === 6 ? 4500 : 0 }] }
  await both(dto, '原支付金额')
  const text = await render('order/index', toOrderDetail(dto))
  assert.match(text, /原付款构成/); assert.match(text, /已确认支付/); assert.doesNotMatch(text, /已到账|净实付/)
  if (status === 6) assert.match(text, /退款记录.*45.00/)
})
test('partial refund keeps original payment and separates refund record from settlement', async () => {
  const dto = { ...base, status: 3, paidAt, payments: [{ ...base.payments[0], status: 2, paidAt, refundedAmount: 900 }] }
  await both(dto, '原支付金额')
  const text = await render('order/index', toOrderDetail(dto)); assert.match(text, /退款记录.*9.00/); assert.doesNotMatch(text, /已到账|36.00/)
})
test('legitimate zero completed order needs no fabricated channel', async () => {
  const dto = { ...base, status: 3, paidAt, payAmount: 0, payments: [] }
  await both(dto, '原支付金额', '¥0.00')
  const text = await render('order/index', toOrderDetail(dto)); assert.doesNotMatch(text, /付款状态待核对|微信支付/)
})
test('cancelled order remains neutral about possible late collection and compensation', async () => {
  const dto = { ...base, status: 4 }
  await both(dto, '订单金额')
  const text = await render('order/index', toOrderDetail(dto)); assert.doesNotMatch(text, /仍应付|未付款|预计付款构成|已确认支付/)
})
for (const [name, patch] of Object.entries({ unknownStatus: { status: 88 }, stringStatus: { status: '1', paidAt }, missingDate: { status: 1, paidAt: undefined }, pendingWithPaidDate: { paidAt }, badDate: { status: 1, paidAt: 'invalid' }, absentAmount: { payAmount: undefined }, invalidAmount: { payAmount: -1 }, fractionalAmount: { payAmount: 1.5 } })) {
  test(name + ' is explicit uncertainty rather than paid or zero', async () => {
    const dto = { ...base, ...patch }
    for (const [page, mapped] of [['order/list', toOrderSummary(dto)], ['order/index', toOrderDetail(dto)]]) {
      const text = await render(page, mapped)
      assert.match(text, /付款状态待核对/); assert.doesNotMatch(text, /实付|已确认支付/)
      if (!Number.isSafeInteger(dto.payAmount) || dto.payAmount < 0) assert.match(text, /订单金额 —/)
    }
  })
}
test('confirmed order cannot turn an unconfirmed or inconsistent channel into paid fact', async () => {
  for (const row of [{ status: 0, paidAt: null }, { status: 1, paidAt: null }, { status: 99, paidAt }, { status: 1, paidAt, amount: null }, { status: 1, paidAt, refundedAmount: 5000 }, { status: 1, paidAt, payChannel: 88 }]) {
    const dto = { ...base, status: 1, paidAt, payments: [{ ...base.payments[0], ...row }] }
    const text = await render('order/index', toOrderDetail(dto))
    assert.match(text, /付款状态待核对/); assert.doesNotMatch(text, /已确认支付/)
  }
})
test('checkout preview says payable and anticipated composition before submission', async () => {
  const shopStore = { shopId: '1001', sessionNo: 'S-A', tableNo: 'A02' }
  const cartStore = { items: [{ key: 'I', dishName: '山菌炖鸡', qty: 1, unitPrice: 4500, specNames: [] }], ownerIdentityType: 'GUEST',
    ownsCheckoutContext: (scope, shop) => scope === 'customer-A' && shop.shopId === '1001' && shop.sessionNo === 'S-A',
    serverQuote: { amounts: { originAmount: 4500, payAmount: 4500, wxpayAmount: 4500 } } }
  const text = await render('confirm/index', {}, { checkoutReady: true, checkoutScope: 'customer-A', shopStore, cartStore })
  assert.match(text, /应付 ¥45.00/); assert.match(text, /预计付款构成/); assert.doesNotMatch(text, /实付/)
})
test('public order reads preserve raw status and paid timestamp without any payment mutation', async () => {
  const calls = []
  const raw = { ...base, status: 2, paidAt }
  const apiContext = vm.createContext({ ...display, mapPageResult, USE_MOCK: false, get: async (...args) => {
    calls.push(args); return args[0] === '/mini/order/list' ? { records: [raw], total: 1, page: 1, pageSize: 20 } : raw
  }, post: () => { throw Error('unexpected payment write') } })
  vm.runInContext(strip(read('api/mini.js')) + '\nglobalThis.api={getOrder,orderList};', apiContext)
  const detail = await apiContext.api.getOrder(base.orderNo)
  const list = await apiContext.api.orderList({ page: 1 })
  for (const order of [detail, list.list[0]]) {
    assert.equal(order.rawStatus, 2); assert.equal(order.status, 3); assert.equal(order.paidAt, paidAt)
    assert.equal(order.paymentDisplay.label, '原支付金额')
  }
  assert.equal(calls.length, 2); assert.equal(calls[0][2].retryAuth, false); assert.equal(calls[1][2].retryAuth, false)
})
test('loaded summary counts only confirmed valid payments within the existing active/completed scope', async () => {
  const rawOrders = [{ ...base, status: 1, paidAt }, { ...base, status: 1 }, { ...base, status: 2, paidAt, payAmount: -1 }, { ...base, status: 3, paidAt, payAmount: undefined }, { ...base, status: 6, paidAt }]
  const orders = rawOrders.map((o, i) => toOrderSummary({ ...o, orderNo: 'HEADER-' + i }))
  const text = await render('order/list', orders[0], { list: orders, allLoaded: orders })
  assert.match(text, /已支付 1 单/)
  assert.match(text, /¥45.00.*已支付 1 单/)
})
test('failed refund fully rolled back retains original confirmed channel with no refund amount', async () => {
  const dto = { ...base, status: 2, paidAt, payments: [{ ...base.payments[0], paidAt, status: 2, refundedAmount: 0 }] }
  const text = await render('order/index', toOrderDetail(dto))
  assert.match(text, /已确认支付/); assert.doesNotMatch(text, /付款状态待核对|退款记录/)
})
