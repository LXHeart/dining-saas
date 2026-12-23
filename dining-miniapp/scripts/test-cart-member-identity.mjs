import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { createHash } from 'node:crypto'
import { quoteSnapshot, quoteDifferences, sameCheckoutSelection } from '../src/common/order-quote.mjs'
import { createPinia, defineStore } from 'pinia'
import { computed, markRaw, nextTick, reactive, watch } from 'vue'
import { maxPointUsable, settle } from '../src/common/settlement.js'
import { evalCoupon } from '../src/common/coupon.js'
import { fmtFen, idiv } from '../src/common/money.js'
import { checkoutScope, createCheckoutRecovery } from '../src/common/order-checkout-recovery.mjs'
import { orderPaymentDisplay } from '../src/common/order-payment-display.mjs'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from '../src/common/shop-sales.mjs'
import { mapPageResult, collectPages } from '../src/common/pagination.mjs'

const read = name => fs.readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const strip = text => text.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const script = name => read(`pages/${name}/index.vue`).match(/<script>([\s\S]*?)<\/script>/)[1]
const pointModel = read('pages/cart/index.vue').match(/<input\b[^>]*\bclass="point-input"[^>]*>/)?.[0].match(/\bv-model="(\w+)"/)?.[1]
function inputPoints(page, value) {
  assert.ok(pointModel && pointModel in page, 'points input is bound to a writable v-model')
  page[pointModel] = value
}
const copy = value => JSON.parse(JSON.stringify(value))
const memberIdentity = { identityType: 'MEMBER', customerId: 'customer-A', memberId: 'member-A' }
const guestIdentity = { identityType: 'GUEST', customerId: 'customer-A' }
const sku = { skuId: '901', name: '标准份', status: 1, deltaPrice: 0 }
const dish = { dishId: '101', name: '红烧牛腩', price: 2000, vipPrice: 1800, skus: [sku], defaultSkuId: sku.skuId }
const session = { shopId: '1001', sessionNo: 'session-A', status: 1, tableNo: 'A01' }
const me = '/mini/auth/me', preview = '/mini/order/preview', create = '/mini/order/create'
const profile = '/mini/member/profile', stored = '/mini/stored/account', point = '/mini/point/account', coupon = '/mini/coupon/list'
const shopRead = '/mini/shop/1001', sessionRead = '/mini/session/session-A', orderRead = '/mini/order/O-A'
const orderKey = `dining.checkout.v1.${checkoutScope('https://fixture.invalid', 'app', memberIdentity)}`
const selected = { couponNo: 'coupon-A', usePoint: 100, useStored: true }
const noBenefits = { couponNo: '', usePoint: 0, useStored: false }
const benefits = ({ couponNo, usePoint, useStored }) => ({ couponNo, usePoint, useStored })
const payment = value => ({ memberDiscount: value.memberDiscount, couponDiscount: value.couponDiscount,
  pointAmount: value.pointAmount, storedPrincipalAmount: value.storedPrincipalAmount,
  storedGiftAmount: value.storedGiftAmount, wxpayAmount: value.wxpayAmount, payAmount: value.payAmount })
const guestPayment = { memberDiscount: 0, couponDiscount: 0, pointAmount: 0, storedPrincipalAmount: 0,
  storedGiftAmount: 0, wxpayAmount: 2000, payAmount: 2000 }

test('R10 member store and actual cart candidate getter include the 21st and 41st unused coupon', async () => {
  const h = harness(), rows = Array.from({ length: 41 }, (_, i) => ({ couponNo: 'coupon-' + i, name: '热汤券 ' + i, type: 2, faceValue: 100, status: 0 }))
  h.routes[coupon] = ({ body }) => ({ records: rows.slice((body.page - 1) * body.pageSize, body.page * body.pageSize), total: rows.length, ...body })
  await h.seed(); await h.member.load()
  const page = h.page('cart')
  assert.equal(h.member.couponsCurrent, true); assert.equal(page.availableCoupons.length, 41)
  assert.equal(page.availableCoupons[20].couponNo, 'coupon-20'); assert.equal(page.availableCoupons[40].couponNo, 'coupon-40')
  assert.deepEqual(h.calls(coupon).map(c => [c.body.status, c.body.page]), [[0, 1], [0, 2], [0, 3]])
  await h.member.load(); await h.member.loadCoupons()
  assert.equal(h.calls(coupon).length, 3, 'fresh complete candidates are reused without duplicate calls')
})

test('R10 partial coupon failure exposes uncertainty and real retry restores all cart choices', async () => {
  const h = harness(), rows = Array.from({ length: 21 }, (_, i) => ({ couponNo: 'coupon-' + i, name: '米饭券 ' + i, type: 2, faceValue: 100, status: 0 }))
  let failed = true
  h.routes[coupon] = ({ body }) => { if (body.page === 2 && failed) throw Error('network'); return { records: rows.slice((body.page - 1) * 20, body.page * 20), total: 21, ...body } }
  await h.seed(); await h.member.load()
  assert.equal(h.member.couponsError, true); assert.equal(h.member.couponsCurrent, false); assert.equal(h.page('cart').availableCoupons.length, 0)
  failed = false; await h.member.loadCoupons(true)
  assert.equal(h.member.couponsCurrent, true); assert.equal(h.member.couponsError, false); assert.equal(h.page('cart').availableCoupons.length, 21)
})

for (const change of ['identity', 'shop', 'shop-A-B-A']) test('R10 member coupon request cannot cross ' + change, async () => {
  const h = harness(); await h.seed()
  const held = h.hold(coupon), reading = h.member.load()
  await held.received
  if (change === 'identity') h.setToken('token-B')
  else { h.shop.shopId = 'B'; h.shop.shopEpoch++; if (change === 'shop-A-B-A') { h.shop.shopId = '1001'; h.shop.shopEpoch++ } }
  held.release(assetFixtures[coupon]); await reading
  assert.equal(h.member.couponsCurrent, false); assert.equal(h.member.usableCoupons.length, 0)
  h.routes[coupon] = assetFixtures[coupon]; await h.member.load()
  assert.equal(h.member.couponsCurrent, true); assert.equal(h.member.usableCoupons.length, 1)
})

test('IF003 legitimate zero cap survives API, member store and actual cart local preview', async () => {
  const h = harness(); h.routes['/mini/point/rule'] = { pointValue: 3, maxDeductPercent: 0 }
  await h.seed(); await h.member.load(); h.select({ withCoupon: false })
  const page = h.page('cart')
  assert.equal(h.member.pointRule.maxDeductPercent, 0); assert.equal(page.pointCap, 0)
  assert.equal(page.p.pointUsed, 0); assert.equal(page.p.pointAmount, 0)
  page.useAllPoints(); assert.equal(h.cart.usePoint, 0)
})
const fullMemberPayment = { memberDiscount: 200, couponDiscount: 100, pointAmount: 100, storedPrincipalAmount: 500,
  storedGiftAmount: 0, wxpayAmount: 1100, payAmount: 1700 }

function serverQuote({ member = true, couponAmount = 0, points = 0, principal = 0, originAmount = 2000 } = {}) {
  const discountAmount = (member ? 200 : 0) + couponAmount
  return { notes: [], maxPointUsable: 100, originAmount, discountAmount, pointUsed: points, pointAmount: points, storedPrincipalAmount: principal,
    storedGiftAmount: 0, wxpayAmount: originAmount - discountAmount - points - principal, payAmount: originAmount - discountAmount,
    lines: [...(member ? [{ source: '会员价', amount: 200 }] : []), ...(couponAmount ? [{ source: '优惠券', amount: couponAmount }] : [])] }
}
// SYNTHETIC CONTRACT RESPONSES ONLY: not a backend signer or product/native observation.
function withSyntheticQuote(data, call) {
  if (Object.hasOwn(data, 'quote')) return data
  const qty = call.body.items.reduce((sum, row) => sum + row.qty, 0)
  const proof = 'q1.synthetic.' + createHash('sha256').update(JSON.stringify([data, call.body, call.headers['Idempotency-Key']])).digest('hex')
  return { ...data, quote: { version: 1, requestId: call.headers['Idempotency-Key'], proof,
    items: call.body.items.map(row => ({ ...row, skuId: row.skuId ?? null, specIds: row.specIds || [], dishName: dish.name, specText: null,
      unitOriginAmount: data.originAmount / qty, unitMemberAmount: data.lines?.some(line => line.source === '会员价') ? (data.originAmount - 200) / qty : null })) } }
}
const withoutProof = ({ quoteProof, ...request }) => request
const memberQuote = serverQuote({ couponAmount: 100, points: 100, principal: 500 })
const guestQuote = serverQuote({ member: false })
const assetFixtures = {
  [profile]: { memberId: 'member-A' }, [stored]: { balance: 500, giftBalance: 0 }, [point]: { balance: 100 },
  [coupon]: { records: [{ couponNo: 'coupon-A', name: '牛腩代金券', type: 2, faceValue: 100, status: 0 }], total: 1, page: 1, pageSize: 20 },
  '/mini/member/levels': { levels: [] }, '/mini/point/rule': { pointValue: 1, maxDeductPercent: 20 }
}

function harness() {
  const pinia = createPinia(), storage = new Map(), calls = [], navigation = [], payCalls = [], toasts = []
  const shop = reactive({ ...session, shopEpoch: 0, shop: { name: '山岚小馆' }, peopleCount: 2, categories: [], dishes: [] })
  const routes = {
    ...assetFixtures, [me]: memberIdentity, [preview]: memberQuote,
    [create]: { orderNo: 'O-A', status: 0, ...memberQuote }, [orderRead]: { orderNo: 'O-A', status: 1 },
    [sessionRead]: session, '/mini/service/status': { canCreateOrder: true, reason: null, canViewOwnOrders: true, aftercareAvailable: true },
    [shopRead]: { shopId: '1001', lifecycle: 'OPENED', statusReason: null, canAcceptNewOrder: true, businessStatus: 1,
      tradingContractVersion: 1, zone: 'Asia/Shanghai', calendarVersion: '1', businessDate: null, businessDayStatus: 'UNCONFIGURED',
      evaluatedAt: 1795219200000, isOpenNow: true, nextBoundaryAt: 1795222800000, calendarStatus: 'ACTIVE', scheduleState: 'OPEN', scheduleDate: '2026-11-21' }
  }
  function request(options) {
    const path = new URL(options.url).pathname
    const call = { path, method: options.method, body: copy(options.data), headers: copy(options.header) }
    calls.push(call)
    assert.ok(Object.hasOwn(routes, path), `unexpected HTTP route ${path}`)
    Promise.resolve().then(() => typeof routes[path] === 'function' ? routes[path](call) : routes[path]).then(
      data => options.success({ data: { code: 0, data: copy(path === preview ? withSyntheticQuote(data, call) : data) } }),
      error => error?.code > 0 ? options.success({ data: { code: error.code, msg: error.msg, data: error.data, traceId: error.traceId } }) : options.fail(error)
    )
  }
  const ctx = vm.createContext({ settle, maxPointUsable, evalCoupon, idiv, fmtFen, checkoutScope, createCheckoutRecovery, quoteSnapshot, quoteDifferences, sameCheckoutSelection, orderPaymentDisplay,
    shopSales, shopSalesMessage, shopSalesRefreshDelay, mapPageResult, collectPages, BASE_URL: 'https://fixture.invalid', APP_ID: 'app', TIMEOUT: 100, USE_MOCK: false,
    defineStore: (name, definition) => { const use = defineStore(name, definition); return () => use(pinia) },
    uni: { request, getStorageSync: key => storage.has(key) ? copy(storage.get(key)) : undefined,
      setStorageSync: (key, value) => storage.set(key, copy(value)), removeStorageSync: key => storage.delete(key),
      showModal: options => options.success({ confirm: true }), navigateBack: () => navigation.push('back'),
      showToast: value => toasts.push(value.title), navigateTo: value => navigation.push(value.url), redirectTo: value => navigation.push(value.url) },
    mapStores: () => ({}), useShopStore: () => shop, markRaw, ServiceNotice: {}, DishThumb: {}, QtyStepper: {}, CartBar: {},
    payOrder: async (orderNo) => { payCalls.push(orderNo); return { ok: false, cancelled: true } },
    setTimeout: () => null, clearTimeout() {}, setInterval, clearInterval })
  vm.runInContext(strip(read('api/http.js')) + '\nglobalThis.http={setToken};', ctx)
  ctx.http.setToken('token-A')
  vm.runInContext(`{${strip(read('api/mini.js'))}\nglobalThis.api={getCustomerIdentity,getMemberProfile,getLevels,getCoupons,getAllCoupons,getStoredAccount,getPointAccount,getPointRule,cartPreview,orderCreate,getOrder,getShop,getSession,getServiceStatus,payStatus};\n}`, ctx)
  Object.assign(ctx, { getShop: ctx.api.getShop, getServiceStatus: ctx.api.getServiceStatus })
  vm.runInContext(`{${strip(read('store/member.js'))}\nglobalThis.useMemberStore=useMemberStore;}`, ctx)
  vm.runInContext(`{${strip(read('store/cart.js'))}\nglobalThis.useCartStore=useCartStore;}`, ctx)
  vm.runInContext(`{${strip(read('common/service-status-page.js')).replace('export default', 'globalThis.serviceStatusPage=')}}`, ctx)
  const member = ctx.useMemberStore(), cart = ctx.useCartStore()
  function page(name = 'confirm') {
    vm.runInContext(`{${strip(script(name)).replace('export default', 'globalThis.pageDef=')}}`, ctx)
    const definition = ctx.pageDef, mixin = ctx.serviceStatusPage
    const page = reactive({ ...mixin.data(), ...definition.data?.(), memberStore: member, cartStore: cart, shopStore: shop, $nextTick: nextTick })
    for (const [key, fn] of Object.entries({ ...mixin.methods, ...definition.methods })) page[key] = fn.bind(page)
    for (const [key, entry] of Object.entries({ ...mixin.computed, ...definition.computed })) {
      const value = typeof entry === 'function' ? computed(entry.bind(page))
        : computed({ get: entry.get.bind(page), set: entry.set?.bind(page) })
      const property = { get: () => value.value }
      if (entry.set) property.set = next => { value.value = next }
      Object.defineProperty(page, key, property)
    }
    for (const [key, fn] of Object.entries(definition.watch || {})) watch(() => page[key], fn.bind(page))
    page.onShow = definition.onShow.bind(page)
    page.onHide = () => { mixin.onHide?.call(page); definition.onHide?.call(page) }
    return page
  }
  function hold(path) {
    let release, reject, arrived
    const response = new Promise((resolve, fail) => { release = resolve; reject = fail })
    const received = new Promise(resolve => { arrived = resolve })
    routes[path] = call => { arrived(call); return response }
    return { received, release, reject }
  }
  async function seed(identity = memberIdentity) {
    routes[me] = identity
    await cart.prepareSubject(shop)
    cart.add(dish, sku)
  }
  function select({ withCoupon = true, withPoint = true } = {}) {
    if (withCoupon) cart.setCoupon(selected.couponNo)
    if (withPoint) { cart.setPointEnabled(true); cart.setUsePoint(selected.usePoint) }
  }
  function fail(path, code = -1) { routes[path] = () => { throw { code, msg: '夹具该请求暂不可用' } } }
  function pending() { return storage.get(orderKey) || null }
  return { routes, storage, navigation, payCalls, toasts, shop, member, cart, page, hold, seed, select,
    fail, pending, calls: path => calls.filter(c => c.path === path), ...ctx.http }
}

function assertPayment(page, expected, member) {
  assert.equal(page.isMember, member)
  assert.deepEqual(payment(page.p), expected)
  const visible = page.p.wxpayAmount + (page.isMember ? page.p.pointAmount + page.p.storedPrincipalAmount + page.p.storedGiftAmount : 0)
  assert.equal(visible, page.p.payAmount, 'visible payment channels account for every cent')
}

test('A12 M32 capped discount selection reaches M14 and actual confirmation displays 9500', async () => {
  const h = harness(); await h.seed(); h.cart.clear()
  h.cart.add({ dishId: '101', name: '双人招牌餐', price: 10000, skus: [sku], defaultSkuId: sku.skuId }, sku); h.cart.setUseStored(false)
  h.routes[coupon] = { records: [{ couponNo: 'cap-A12', name: '八折最多减5元', type: 1, faceValue: 80,
    maxDiscount: 500, excludeCombo: 0, status: 0, expireAt: null }], total: 1, page: 1, pageSize: 20 }
  await h.member.load()
  const cartPage = h.page('cart'), candidate = cartPage.availableCoupons[0]
  assert.equal(candidate.discountAmount, 500); assert.equal(candidate.usable, true)
  cartPage.pickCoupon(candidate)
  assert.equal(h.cart.localPreview.payAmount, 9500)
  h.routes[preview] = serverQuote({ member: false, couponAmount: 500, originAmount: 10000 })
  const confirmPage = h.page(); await confirmPage.initializeCheckout()
  assert.equal(h.calls(preview).at(-1).body.couponNo, 'cap-A12')
  assert.equal(confirmPage.p.couponDiscount, 500); assert.equal(confirmPage.p.payAmount, 9500)
  assert.equal(confirmPage.submitDisabled, false)
  // An authoritative restricted-product result replaces the partial M32 estimate.
  h.routes[preview] = serverQuote({ member: false, couponAmount: 400, originAmount: 10000 })
  await confirmPage.calibrate()
  assert.equal(confirmPage.p.couponDiscount, 400); assert.equal(confirmPage.p.payAmount, 9600)
})

test('A12 invalid expiry stays pending through M32 selection and failed M14 cannot submit M16', async () => {
  const h = harness(); await h.seed(); h.cart.setUseStored(false)
  h.routes[coupon] = { records: [{ couponNo: 'unknown-A12', name: '有效期待核对券', type: 2, faceValue: 100,
    status: 0, expireAt: 'invalid-nonempty' }], total: 1, page: 1, pageSize: 20 }
  await h.member.load()
  const cartPage = h.page('cart'), candidate = cartPage.availableCoupons[0]
  assert.equal(candidate.usable, false); assert.equal(candidate.reason, '有效期待核对')
  cartPage.pickCoupon(candidate)
  h.fail(preview, 3005)
  const confirmPage = h.page(); await confirmPage.initializeCheckout()
  assert.equal(h.calls(preview).at(-1).body.couponNo, 'unknown-A12')
  assert.equal(confirmPage.p.couponDiscount, 0); assert.equal(confirmPage.submitDisabled, true)
  await confirmPage.submit(); assert.equal(h.calls(create).length, 0)
})

for (const oldPrefs of ['coupon', 'points', 'both']) {
  test(`AD-R1-C-01/02 MEMBER to GUEST normalizes ${oldPrefs} through failed M14, retry, and actual M16`, async () => {
    const h = harness(); await h.seed(); await h.member.load()
    h.select({ withCoupon: oldPrefs !== 'points', withPoint: oldPrefs !== 'coupon' })
    const page = h.page(); h.routes[me] = guestIdentity; h.fail(preview)
    await page.initializeCheckout()
    assertPayment(page, guestPayment, false)
    assert.equal(h.page('cart').isMember, false)
    assert.deepEqual(benefits(h.calls(preview)[0].body), noBenefits)
    assert.equal(page.submitDisabled, true)
    assert.match(page.checkoutStatus, /重新核对/)
    await page.submit()
    assert.equal(h.calls(create).length, 0)
    assert.equal(h.pending(), null)
    h.routes[preview] = guestQuote; h.routes[create] = { orderNo: 'O-A', status: 0, ...guestQuote }
    await page.calibrate()
    assertPayment(page, guestPayment, false)
    assert.equal(page.submitDisabled, false)
    await page.submit()
    const m16 = h.calls(create)[0]
    assert.equal(m16.method, 'POST'); assert.equal(m16.headers.Authorization, 'Bearer token-A')
    assert.deepEqual(withoutProof(m16.body), h.calls(preview)[1].body)
    assert.ok(m16.body.quoteProof)
    assert.deepEqual(benefits(m16.body), noBenefits)
    assert.deepEqual(h.pending().request, m16.body)
    assert.equal(h.pending().requestId, m16.headers['Idempotency-Key'])
    assert.deepEqual(h.payCalls, ['O-A'])
  })
}

test('AD-R1-C-01 GUEST to MEMBER with failed profile keeps member price and restores default stored use', async () => {
  const h = harness(); await h.seed(guestIdentity); await h.member.load()
  assert.equal(h.cart.effectiveUseStored, false)
  const page = h.page(); h.routes[me] = memberIdentity; h.fail(profile, 5000); h.fail(preview)
  const loading = h.member.load(true)
  await Promise.all([page.initializeCheckout(), loading])
  assert.equal(h.member.profile, null); assert.equal(h.member.isMember, false)
  assert.equal(h.member.profileNetworkError, true); assert.equal(h.member.hasMemberIdentity, true)
  assert.equal(h.page('cart').isMember, true)
  assertPayment(page, { ...fullMemberPayment, couponDiscount: 0, pointAmount: 0, wxpayAmount: 1300, payAmount: 1800 }, true)
  assert.deepEqual(benefits(h.calls(preview)[0].body), { ...noBenefits, useStored: true })
  assert.equal(page.submitDisabled, true)
  h.routes[preview] = serverQuote({ principal: 500 }); await page.calibrate()
  assert.equal(page.confirmedQuote.amounts.wxpayAmount, 1300); assert.equal(page.submitDisabled, false)
  h.routes[profile] = assetFixtures[profile]; await h.member.load(true)
  assert.equal(h.member.isMember, true); assert.equal(page.p.wxpayAmount, 1300)
})

test('AD-R1-C-01 member explicitly disabling stored payment is honored by fallback and outbound quote', async () => {
  const h = harness(); await h.seed(); await h.member.load(); h.cart.setUseStored(false)
  h.fail(preview)
  const page = h.page(); await page.initializeCheckout()
  assert.equal(page.isMember, true); assert.equal(page.p.wxpayAmount, 1800)
  assert.equal(page.p.storedPrincipalAmount, 0)
  assert.deepEqual(benefits(h.calls(preview)[0].body), noBenefits)
})

for (const older of ['success', 'failure']) {
  test(`AD-R1-C-01 a superseded M14 ${older} cannot replace the current GUEST quote`, async () => {
    const h = harness(); await h.seed(); h.select()
    const page = h.page(), old = h.hold(preview), first = page.initializeCheckout()
    const oldM14 = await old.received
    assert.deepEqual(benefits(oldM14.body), selected)
    h.routes[me] = guestIdentity; h.routes[preview] = guestQuote
    await page.initializeCheckout()
    if (older === 'success') old.release(memberQuote)
    else old.reject({ code: -1 })
    await first
    assertPayment(page, guestPayment, false)
    assert.deepEqual(benefits(h.calls(preview)[1].body), noBenefits)
    assert.equal(page.submitDisabled, false); assert.equal(page.checkoutError, ''); assert.equal(h.toasts.length, 0)
  })
}

test('AD-R1-C-01 unverified identity hides totals and a contradictory M14 cannot enable GUEST submission', async () => {
  const h = harness(); await h.seed(); await h.member.load()
  const page = h.page(), id = h.hold(me), opening = page.initializeCheckout()
  await id.received
  assert.equal(page.p, null); assert.equal(page.submitDisabled, true)
  id.release({ identityType: 'UNKNOWN', customerId: guestIdentity.customerId }); await opening
  assert.equal(page.p, null); assert.equal(page.isMember, false); assert.equal(h.calls(preview).length, 0)
  h.routes[me] = guestIdentity; h.routes[preview] = memberQuote
  await page.initializeCheckout()
  assert.equal(page.p, null); assert.match(page.checkoutStatus, /身份可能已变化/)
  assert.equal(page.confirmedQuote, null); assert.equal(page.submitDisabled, true)
  h.routes[preview] = { wxpayAmount: 0 }; await page.initializeCheckout()
  assert.equal(page.confirmedQuote, null); assert.equal(page.submitDisabled, true)
  assert.equal(h.calls(create).length, 0)
})

test('AD-R1-C-01 late old /me cannot restore old qualification after a verified newer role', async () => {
  const h = harness(); await h.seed(); h.select()
  const id = h.hold(me), reading = h.member.load(); await id.received
  const page = h.page(); h.routes[me] = guestIdentity; h.routes[preview] = guestQuote
  await page.initializeCheckout()
  id.release(memberIdentity); await reading
  assert.equal(h.calls(profile).length, 0); assert.equal(h.member.identity.identityType, 'GUEST')
  assertPayment(page, guestPayment, false)
  assert.equal(page.submitDisabled, false)
})

for (const [label, path] of [['profile', profile], ['point', point], ['stored', stored], ['coupon', coupon]]) {
  for (const order of ['asset failure first', 'M14 first', 'late asset success']) {
    test(`AD-R1-C-03 ${label}: ${order} keeps successful M14 authoritative`, async () => {
      const h = harness(); await h.seed(); h.select()
      const asset = h.hold(path), assetLoad = h.member.load()
      await asset.received
      const page = h.page()
      if (order === 'asset failure first') { asset.reject({ code: -1 }); await assetLoad }
      await page.initializeCheckout()
      const confirmed = page.confirmedQuote
      assertPayment(page, fullMemberPayment, true)
      if (order === 'M14 first') asset.reject({ code: -1 })
      if (order === 'late asset success') asset.release(assetFixtures[path])
      await assetLoad
      assert.equal(page.confirmedQuote, confirmed); assert.equal(page.submitDisabled, false)
      assertPayment(page, fullMemberPayment, true)
      h.routes[path] = assetFixtures[path]; await h.member.load(true)
      assert.equal(page.confirmedQuote, confirmed); assert.equal(h.calls(preview).length, 1)
      assert.deepEqual(payment(h.cart.localPreview), fullMemberPayment)
      await page.submit()
      assert.deepEqual(benefits(h.calls(create)[0].body), selected)
      assert.deepEqual(withoutProof(h.calls(create)[0].body), h.calls(preview)[0].body)
      assert.ok(h.calls(create)[0].body.quoteProof)
      assert.deepEqual(h.payCalls, ['O-A'])
    })
  }
}

for (const [label, path, change] of [
  ['identity during shop check', shopRead, async h => { h.routes[me] = guestIdentity; await h.member.load(true) }],
  ['benefit during table check', sessionRead, async h => h.cart.setUseStored(false)],
  ['table during table check', sessionRead, async h => { h.shop.sessionNo = 'session-B'; h.shop.shopEpoch++ }]
]) {
  test(`AD-R1-C-03 stale quote cannot create an order after ${label}`, async () => {
    const h = harness(); await h.seed(); h.select()
    const page = h.page(); await page.initializeCheckout()
    const response = h.hold(path), submission = page.submit(); await response.received
    await change(h)
    response.release(path === sessionRead ? session : {
      shopId: '1001', lifecycle: 'OPENED', statusReason: null, canAcceptNewOrder: true, businessStatus: 1,
      tradingContractVersion: 1, zone: 'Asia/Shanghai', calendarVersion: '1', businessDate: null, businessDayStatus: 'UNCONFIGURED',
      evaluatedAt: 1795219200000, isOpenNow: true, nextBoundaryAt: 1795222800000, calendarStatus: 'ACTIVE', scheduleState: 'OPEN', scheduleDate: '2026-11-21'
    })
    await submission
    assert.equal(page.submitDisabled, true); assert.equal(h.calls(create).length, 0); assert.equal(h.pending(), null)
    if (path === shopRead) assert.equal(h.calls(sessionRead).length, 0)
    else assert.match(page.checkoutStatus, /重新核对金额/)
    if (label === 'benefit during table check') {
      h.routes[sessionRead] = session; h.routes[preview] = serverQuote({ couponAmount: 100, points: 100 })
      await page.calibrate(); assert.equal(page.submitDisabled, false); assert.equal(page.p.wxpayAmount, 1600)
      await page.submit(); assert.equal(h.calls(create)[0].body.useStored, false)
    }
  })
}

test('AD-R1-C-03 late member assets are discarded across role and token changes', async () => {
  const h = harness(); await h.seed(); h.select()
  const oldProfile = h.hold(profile), loading = h.member.load(); await oldProfile.received
  const page = h.page(); h.routes[me] = guestIdentity; h.routes[preview] = guestQuote
  await page.initializeCheckout()
  oldProfile.release(assetFixtures[profile]); await loading
  assert.equal(h.member.profile, null); assert.equal(h.member.storedAccount, null); assert.deepEqual(copy(h.member.coupons), [])
  assertPayment(page, guestPayment, false)
  h.setToken('token-B')
  assert.equal(h.member.identity, null); assert.equal(h.cart.serverQuote, null); assert.equal(page.p, null)
})

test('AD-R1-C-02 unknown M16 result preserves original body and key through same-customer role and token changes', async () => {
  const h = harness(); await h.seed(); await h.member.load(); h.select()
  h.fail(create)
  const page = h.page(); await page.initializeCheckout(); await page.submit()
  const original = copy(h.pending()), m16 = h.calls(create)[0]
  assert.equal(original.orderNo, null); assert.deepEqual(benefits(original.request), selected)
  assert.equal(original.requestId, m16.headers['Idempotency-Key'])
  h.setToken('token-A-renewed'); h.routes[me] = guestIdentity
  // Before re-opening the confirm page, another normal menu access restores this customer's draft.
  await h.cart.prepareSubject(h.shop)
  assert.equal(h.cart.checkoutIdemKey, original.requestId); assert.deepEqual(benefits(h.cart.checkoutRequest), noBenefits)
  await page.initializeCheckout(); assert.deepEqual(copy(page.checkoutPending), original)
  assert.equal(page.p, null); assert.equal(page.submitDisabled, false)
  h.routes[create] = { orderNo: 'O-A', status: 0, ...memberQuote }
  h.routes[orderRead] = { orderNo: 'O-A', status: 1 }
  await page.submit()
  assert.equal(h.calls(preview).length, 1); assert.equal(h.calls(create).length, 2)
  const replay = h.calls(create)[1]
  assert.deepEqual(replay.body, original.request); assert.equal(replay.headers['Idempotency-Key'], original.requestId)
  assert.equal(replay.headers.Authorization, 'Bearer token-A-renewed')
  assert.equal(h.calls(orderRead).length, 1); assert.equal(h.pending(), null)
  assert.equal(h.cart.items.length, 0); assert.notEqual(h.cart.checkoutIdemKey, original.requestId)
  assert.deepEqual(h.navigation, ['/pages/order/index?orderNo=O-A'])
})

test('AD-R1-C-02 known legacy pending queries original order without creating or modifying the request', async () => {
  const h = harness(); await h.seed(); h.select()
  const original = { schemaVersion: 1, scope: checkoutScope('https://fixture.invalid', 'app', memberIdentity),
    requestId: h.cart.checkoutIdemKey, request: copy(h.cart.checkoutRequest), orderNo: 'O-A' }
  h.storage.set(orderKey, original)
  h.routes[me] = guestIdentity; h.routes[orderRead] = { orderNo: 'O-A', status: 0 }
  const page = h.page(); await page.initializeCheckout(); await page.queryOriginalOrder()
  assert.equal(h.calls(create).length, 0); assert.equal(h.calls(preview).length, 0); assert.equal(h.calls(orderRead).length, 2)
  assert.deepEqual(h.pending(), original)
  assert.deepEqual(h.navigation, ['/pages/order/index?orderNo=O-A'])
  assert.equal(page.p, null); assert.equal(page.submitDisabled, false)
})

test('AD-R1-C-02 pending stays with its customer when a newer /me resolves a different customer', async () => {
  const h = harness(); await h.seed(); h.select()
  const original = { schemaVersion: 1, scope: checkoutScope('https://fixture.invalid', 'app', memberIdentity),
    requestId: h.cart.checkoutIdemKey, request: copy(h.cart.checkoutRequest), orderNo: 'O-A' }
  h.storage.set(orderKey, original)
  const page = h.page(); await page.initializeCheckout()
  assert.equal(page.checkoutPending.orderNo, 'O-A'); assert.equal(h.calls(orderRead).length, 1)
  h.routes[me] = { ...guestIdentity, customerId: 'customer-B' }; await h.member.load(true)
  await page.queryOriginalOrder(); await page.submit()
  assert.equal(page.checkoutPending, null); assert.equal(page.submitDisabled, true)
  assert.equal(h.calls(orderRead).length, 1); assert.equal(h.calls(create).length, 0)
  assert.deepEqual(h.pending(), original)
})

test('correct-06 same-key 3016 leaves the earlier unknown request intact through reentry and original order query', async () => {
  const h = harness(); await h.seed(); h.select({ withCoupon: false }); h.cart.setUseStored(false)
  const original = { schemaVersion: 1, scope: checkoutScope('https://fixture.invalid', 'app', memberIdentity),
    requestId: h.cart.checkoutIdemKey, request: copy(h.cart.checkoutRequest), orderNo: null }
  h.storage.set(orderKey, original)
  const page = h.page(); h.routes[me] = guestIdentity
  await page.initializeCheckout()
  assert.deepEqual(h.pending(), original); assert.equal(h.calls(create).length, 0)
  h.fail(create); await page.submit(); assert.deepEqual(h.pending(), original)
  h.fail(create, 3016); await page.submit()
  assert.deepEqual(h.pending(), original); assert.deepEqual(copy(page.checkoutPending), original)
  assert.equal(h.cart.checkoutIdemKey, original.requestId); assert.equal(h.cart.items.length, 1)
  assert.match(page.checkoutStatus, /本次提交被拒绝.*原申请结果仍待核对.*店员/)
  assert.equal(page.p, null); assert.equal(page.submitDisabled, false)

  const reopened = h.page(); await reopened.initializeCheckout()
  assert.deepEqual(copy(reopened.checkoutPending), original); assert.equal(h.calls(preview).length, 0)
  assert.equal(h.calls(create).length, 2)
  h.routes[me] = memberIdentity; await reopened.initializeCheckout()
  h.routes[create] = { orderNo: 'O-A', status: 0, ...memberQuote }
  h.routes[orderRead] = { orderNo: 'O-A', status: 0 }
  await reopened.submit(); await reopened.queryOriginalOrder()

  assert.deepEqual(h.calls(create).map(c => [c.headers['Idempotency-Key'], c.body]),
    Array.from({ length: 3 }, () => [original.requestId, original.request]))
  assert.equal(h.calls(preview).length, 0); assert.equal(h.calls(orderRead).length, 2)
  assert.deepEqual(h.pending(), { ...original, orderNo: 'O-A' })
  assert.deepEqual(h.navigation, ['/pages/order/index?orderNo=O-A', '/pages/order/index?orderNo=O-A'])
})

test('correct-07 normalized same-value writes by all four benefit setters preserve the draft and the confirmed quote', async () => {
  const h = harness(); await h.seed(); await h.member.load(); h.select()
  const page = h.page(); await page.initializeCheckout()
  const version = h.cart.draftVersion, quote = page.confirmedQuote
  assert.ok(quote)
  h.cart.setCoupon(selected.couponNo)
  h.cart.setUsePoint(String(selected.usePoint))
  h.cart.setPointEnabled(1)
  h.cart.setUseStored(1)
  assert.equal(h.cart.draftVersion, version)
  assert.equal(page.confirmedQuote, quote)
})

for (const [assets, input] of [['healthy'], ['failed'], ['empty'], ['healthy', '80'], ['empty', '80'], ['failed', '80']]) {
  test(`correct-07/08 ${assets} points account: original completion ${input ? 'preserves a real input edit' : 'clears the unchanged draft'}`, async () => {
    const h = harness(); await h.seed(); await h.member.load(); h.select(); h.shop.loaded = true
    h.fail(create)
    const page = h.page(); await page.initializeCheckout(); await page.submit()
    const original = copy(h.pending())
    if (assets === 'failed') h.fail(point, 5000)
    if (assets === 'empty') h.routes[point] = { balance: 0 }
    if (assets !== 'healthy') await h.member.load(true)
    const cartPage = h.page('cart'), balance = assets === 'healthy' ? 100 : assets === 'failed' ? null : 0
    assert.equal(cartPage.pointText, '0')
    cartPage.onShow(); await nextTick(); await nextTick()
    assert.equal(cartPage.pointBalance, balance)
    assert.equal(cartPage.p.pointUsed, balance ?? 0)
    assert.equal(h.cart.usePoint, 100, 'page display sync cannot change the saved quantity')
    assert.equal(cartPage.pointText, '100')
    assert.equal(h.cart.draftVersion, original.draftVersion)
    assert.equal(h.cart.checkoutIdemKey, original.requestId)
    assert.deepEqual(copy(h.cart.checkoutRequest), withoutProof(original.request))
    const nextAmount = balance == null ? 80 : Math.min(80, balance)
    if (input) {
      inputPoints(cartPage, input); await nextTick(); await nextTick()
      assert.equal(h.cart.usePoint, nextAmount)
      assert.equal(cartPage.pointText, String(nextAmount))
      assert.equal(h.cart.draftVersion, original.draftVersion + 1)
    }
    assert.deepEqual(h.pending(), original)

    await cartPage.goConfirm()
    const reopened = h.page(); await reopened.initializeCheckout()
    assert.deepEqual(copy(reopened.checkoutPending), original)
    h.routes[create] = { orderNo: 'O-A', status: 0, ...memberQuote }
    if (assets === 'empty') h.routes[orderRead] = { orderNo: 'O-A', status: 4 }
    await reopened.submit()
    assert.deepEqual(h.calls(create).map(c => [c.headers['Idempotency-Key'], c.body]),
      Array.from({ length: 2 }, () => [original.requestId, original.request]))
    assert.equal(h.calls(preview).length, 1, 'resuming a pending order cannot re-quote')
    assert.equal(h.calls(orderRead).length, 1); assert.equal(h.pending(), null)
    assert.deepEqual(h.navigation, ['/pages/confirm/index', '/pages/order/index?orderNo=O-A'])
    assert.notEqual(h.cart.checkoutIdemKey, original.requestId)
    assert.equal(h.cart.items.length, input ? 1 : 0); assert.equal(h.cart.usePoint, input ? nextAmount : 0)
  })
}

test('correct-08 blank input and blur keep the points switch on; all and toggle update the draft once per action', async () => {
  const h = harness(); await h.seed(); await h.member.load(); h.select(); h.shop.loaded = true
  const cartPage = h.page('cart'); cartPage.onShow(); await nextTick()
  const writes = []
  h.cart.$onAction(({ name, args }) => { if (name === 'setUsePoint') writes.push(args[0]) })

  inputPoints(cartPage, ''); await nextTick()
  assert.equal(h.cart.usePoint, 0); assert.equal(cartPage.pointText, ''); assert.equal(cartPage.pointEnabled, true)
  cartPage.onPointBlur(); await nextTick()
  assert.equal(cartPage.pointText, '0'); assert.deepEqual(writes, [0])

  cartPage.useAllPoints(); await nextTick()
  assert.equal(h.cart.usePoint, 100); assert.equal(cartPage.pointText, '100')
  assert.match(h.toasts.at(-1), /已填入 100 分/); assert.deepEqual(writes, [0, 100])
  cartPage.onPointSwitch({ detail: { value: false } }); await nextTick()
  assert.equal(h.cart.usePoint, 0); assert.equal(cartPage.pointEnabled, false); assert.equal(cartPage.pointText, '0')
  cartPage.onPointSwitch({ detail: { value: true } }); await nextTick()
  assert.equal(h.cart.usePoint, 100); assert.equal(cartPage.pointEnabled, true); assert.equal(cartPage.pointText, '100')
  assert.deepEqual(writes, [0, 100, 100])
})

test('correct-08 model clamps a new out-of-range input at the current cap without overwriting newer actions', async () => {
  const h = harness(); await h.seed(); h.routes[point] = { balance: 500 }; await h.member.load(); h.select(); h.shop.loaded = true
  const cartPage = h.page('cart'); cartPage.onShow(); cartPage.useAllPoints(); await nextTick()
  const version = h.cart.draftVersion
  assert.equal(h.cart.usePoint, 340); assert.equal(cartPage.pointText, '340')
  inputPoints(cartPage, '999')
  assert.equal(cartPage[pointModel], '999', 'the native model must see a value change before the cap is restored')
  await nextTick(); await nextTick()
  assert.equal(cartPage[pointModel], '340'); assert.equal(h.cart.usePoint, 340); assert.equal(h.cart.draftVersion, version)

  inputPoints(cartPage, '999'); inputPoints(cartPage, '80'); await nextTick(); await nextTick()
  assert.equal(cartPage[pointModel], '80'); assert.equal(h.cart.usePoint, 80)
  inputPoints(cartPage, '999'); cartPage.onPointSwitch({ detail: { value: false } }); await nextTick(); await nextTick()
  assert.equal(cartPage[pointModel], '0'); assert.equal(h.cart.usePoint, 0)
})

test('AD-R1-C-02 finishing a new pending keeps edits made after the original request', async () => {
  const h = harness(); await h.seed(guestIdentity); h.routes[preview] = guestQuote; h.fail(create)
  const page = h.page(); await page.initializeCheckout(); await page.submit()
  const original = copy(h.pending())
  h.routes[me] = memberIdentity; await h.member.load(true); h.cart.setCoupon('coupon-A')
  h.routes[create] = { orderNo: 'O-A', status: 0, ...guestQuote }
  await page.submit()
  assert.deepEqual(h.calls(create)[1].body, original.request)
  assert.equal(h.calls(create)[1].headers['Idempotency-Key'], original.requestId)
  assert.equal(h.pending(), null); assert.equal(h.cart.items.length, 1)
  assert.notEqual(h.cart.checkoutIdemKey, original.requestId); assert.equal(h.cart.couponNo, 'coupon-A')
})

// O06 author checks below use only synthetic contract envelopes, never a server or native session.
function terminal(call, reason = 'QUOTE_CHANGED') {
  return { code: 3014, msg: '合成报价终局拒绝', traceId: 'synthetic-trace', data: { kind: 'ORDER_QUOTE_REJECTED', version: 1,
    terminal: true, outcome: 'NOT_ACCEPTED', requestId: call.headers['Idempotency-Key'], quoteProof: call.body.quoteProof ?? null,
    reason, affected: [] } }
}
test('O06 explicit second click is required after terminal rejection; quote rows, amount, key and proof stay aligned', async () => {
  const h = harness(); await h.seed(guestIdentity); h.routes[preview] = guestQuote
  const page = h.page(); await page.initializeCheckout()
  const oldQuote = copy(page.confirmedQuote), oldKey = h.cart.checkoutIdemKey
  assert.equal(h.calls(preview)[0].headers['Idempotency-Key'], oldKey)
  const sessionGate = h.hold(sessionRead), firstClick = page.submit(); await sessionGate.received
  h.routes[preview] = serverQuote({ member: false, originAmount: 2500 })
  h.routes[create] = call => { throw terminal(call) }
  sessionGate.release(session); await firstClick
  const rejected = copy(h.pending()), newQuote = copy(page.confirmedQuote)
  assert.equal(h.calls(create).length, 1); assert.equal(rejected.requestId, oldKey)
  assert.deepEqual(rejected.request, oldQuote.request); assert.deepEqual(rejected.quoteSnapshot, oldQuote.snapshot)
  assert.equal(rejected.rejection.kind, 'ORDER_QUOTE_REJECTED'); assert.equal(rejected.orderNo, null)
  assert.notEqual(newQuote.requestId, oldKey); assert.equal(page.p.payAmount, 2500)
  assert.equal(page.displayedItems[0].unitPrice, 2500); assert.equal(h.cart.items[0].unitPrice, 2000)
  assert.ok(page.quoteChanges.some(text => /单价.*20.00.*25.00/.test(text)))
  page.editRejectedSelection(); assert.deepEqual(h.pending(), rejected); assert.equal(h.cart.items.length, 1)
  h.routes[sessionRead] = session; h.fail(create)
  await page.submit()
  assert.equal(h.calls(create).length, 2)
  const replacement = copy(h.pending()), secondCall = h.calls(create)[1]
  assert.equal(replacement.requestId, newQuote.requestId); assert.equal(secondCall.headers['Idempotency-Key'], newQuote.requestId)
  assert.deepEqual(secondCall.body, newQuote.request); assert.deepEqual(replacement.quoteSnapshot, newQuote.snapshot)
  assert.equal(replacement.rejection, undefined); assert.equal(h.cart.checkoutIdemKey, replacement.requestId)
  const reopen = h.page(); await reopen.initializeCheckout(); await reopen.submit()
  assert.deepEqual(h.calls(create)[2], secondCall); assert.deepEqual(h.pending(), replacement)
  assert.equal(h.calls(preview).length, 2, 'unknown replacement never re-quotes or creates K3')
})
test('O06 same payable with changed channel split or points still renders a confirmation difference', async () => {
  const h = harness(); await h.seed(); h.select(); h.routes[preview] = memberQuote
  const page = h.page(); await page.initializeCheckout()
  h.routes[preview] = { ...memberQuote, storedPrincipalAmount: 400, storedGiftAmount: 100, pointUsed: 50 }
  h.routes[create] = call => { throw terminal(call) }
  await page.submit()
  assert.equal(page.p.payAmount, memberQuote.payAmount); assert.equal(h.calls(create).length, 1)
  assert.ok(page.quoteChanges.some(text => /储值本金.*5.00.*4.00/.test(text)))
  assert.ok(page.quoteChanges.some(text => /储值赠送金.*0.00.*1.00/.test(text)))
  assert.ok(page.quoteChanges.some(text => /使用积分.*100 分.*50 分/.test(text)))
})
for (const mutate of [
  data => ({ ...data, quote: null }),
  data => ({ ...data, quote: { ...data.quote, version: 2 } }),
  data => ({ ...data, quote: { ...data.quote, requestId: 'wrong-key' } }),
  data => ({ ...data, quote: { ...data.quote, proof: '' } }),
  data => ({ ...data, notes: null }),
  data => ({ ...data, pointUsed: 0.5 }),
  data => ({ ...data, quote: { ...data.quote, items: [{ ...data.quote.items[0], dishId: '999' }] } }),
  data => ({ ...data, lines: [{ source: '优惠券', amount: -1 }] })
]) test('O06 malformed or misbound M14 response never enables create: ' + mutate.toString(), async () => {
  const h = harness(); await h.seed(guestIdentity)
  h.routes[preview] = call => mutate(withSyntheticQuote(guestQuote, call))
  const page = h.page(); await page.initializeCheckout(); await page.submit()
  assert.equal(page.confirmedQuote, null); assert.equal(page.submitDisabled, true); assert.equal(h.calls(create).length, 0)
})
for (const prepared of [false, true]) test('O06 explicit restore of rejected legacy selection on isolated restart (subject prepared=' + prepared + '), preserves remark, and never resumes old key', async () => {
  const h = harness(), oldKey = 'legacy-K'
  const request = { sessionNo: session.sessionNo, items: [{ dishId: '101', skuId: null, specIds: [], qty: 1 }], ...noBenefits, remark: '少辣' }
  const old = { schemaVersion: 1, scope: checkoutScope('https://fixture.invalid', 'app', guestIdentity), requestId: oldKey, request, orderNo: null }
  old.rejection = terminal({ body: request, headers: { 'Idempotency-Key': oldKey } }, 'QUOTE_REQUIRED').data
  h.storage.set(orderKey, copy(old)); h.routes[me] = guestIdentity; h.routes[preview] = guestQuote
  if (prepared) await h.cart.prepareSubject(h.shop)
  const page = h.page(); await page.initializeCheckout()
  assert.equal(h.cart.items.length, 0); assert.equal(h.calls(preview).length, 0); assert.deepEqual(h.pending(), old)
  await page.restoreRejectedSelection()
  assert.deepEqual(h.pending(), old); assert.equal(h.calls(create).length, 0); assert.equal(h.cart.items[0].dishId, '101')
  assert.equal(h.cart.checkoutIdemKey, oldKey); assert.match(page.quoteChanges[0], /原报价明细未保存/)
  h.fail(create); await page.submit()
  assert.notEqual(h.pending().requestId, oldKey); assert.equal(h.pending().request.remark, '少辣')
})
test('O06 unavailable rejection keeps edited selections and preferences; no silent coupon removal', async () => {
  const h = harness(); await h.seed(); h.select(); const page = h.page(); await page.initializeCheckout()
  h.routes[create] = call => { const e = terminal(call, 'QUOTE_UNAVAILABLE'); e.data.affected = [{ type: 'COUPON', id: 'coupon-A' }]; throw e }
  h.fail(preview, 3001); await page.submit()
  const original = copy(h.pending())
  assert.equal(h.cart.couponNo, 'coupon-A'); assert.equal(h.cart.items.length, 1); assert.equal(page.submitDisabled, true)
  h.cart.setQty(h.cart.items[0].key, 2); h.cart.setCoupon('coupon-B')
  h.routes[preview] = serverQuote({ couponAmount: 100, points: 100, principal: 500, originAmount: 4000 })
  await page.initializeCheckout()
  assert.deepEqual(h.pending(), original); assert.equal(h.cart.items[0].qty, 2); assert.equal(h.cart.couponNo, 'coupon-B')
  assert.equal(page.confirmedQuote.request.items[0].qty, 2); assert.equal(page.confirmedQuote.request.couponNo, 'coupon-B')
})
test('O06 same-key draft edits while rejection is in flight survive replacement recovery', async () => {
  const h = harness(); await h.seed(guestIdentity); h.routes[preview] = guestQuote
  const page = h.page(); await page.initializeCheckout()
  const gate = h.hold(create), submitting = page.submit(), call = await gate.received
  h.cart.setQty(h.cart.items[0].key, 2); gate.reject(terminal(call)); await submitting
  assert.equal(h.pending().request.items[0].qty, 1); assert.equal(h.cart.items[0].qty, 2)
  assert.equal(page.confirmedQuote.request.items[0].qty, 2); assert.equal(h.calls(create).length, 1)
})
for (const change of ['identity', 'page', 'durable']) test('O06 late terminal response cannot release pending after ' + change, async () => {
  const h = harness(); await h.seed(guestIdentity); h.routes[preview] = guestQuote
  const page = h.page(); await page.initializeCheckout()
  const gate = h.hold(create), submitting = page.submit(), call = await gate.received
  if (change === 'identity') h.setToken('different-subject')
  if (change === 'page') page.checkoutSequence++
  if (change === 'durable') h.storage.set(orderKey, { ...copy(h.pending()), requestId: 'newer-key' })
  const retained = copy(h.pending()); gate.reject(terminal(call)); await submitting
  assert.deepEqual(h.pending(), retained); assert.equal(h.calls(preview).length, 1); assert.equal(h.calls(create).length, 1)
})


test('O06 intentionally emptied rejected draft is not resurrected on page return', async () => {
  const h = harness(); await h.seed(guestIdentity); h.routes[preview] = guestQuote
  const page = h.page(); await page.initializeCheckout(); h.routes[create] = call => { throw terminal(call) }
  await page.submit(); const rejected = copy(h.pending()); h.cart.clear()
  await page.initializeCheckout()
  assert.equal(h.cart.items.length, 0); assert.equal(page.confirmedQuote, null); assert.equal(page.submitDisabled, true)
  assert.deepEqual(h.pending(), rejected)
})


test('O06 accepted replacement rebinds draft before in-flight navigation and never resends old key', async () => {
  const h = harness(); await h.seed(guestIdentity); h.routes[preview] = guestQuote
  const page = h.page(); await page.initializeCheckout(); h.routes[create] = call => { throw terminal(call) }; await page.submit()
  const expectedKey = page.confirmedQuote.requestId, gate = h.hold(create), sending = page.submit(); await gate.received
  assert.equal(h.pending().requestId, expectedKey); assert.equal(h.cart.checkoutIdemKey, expectedKey)
  page.checkoutSequence++; gate.reject({ code: -1 }); await sending
  const reopened = h.page(); await reopened.initializeCheckout(); h.fail(create); await reopened.submit()
  assert.equal(h.calls(create).at(-1).headers['Idempotency-Key'], expectedKey)
})

async function rejectedSelection(h, source = 'cleared') {
  await h.seed(guestIdentity); h.routes[preview] = guestQuote
  const first = h.page(); await first.initializeCheckout()
  h.routes[create] = call => { throw terminal(call) }; await first.submit()
  const rejected = copy(h.pending())
  if (source === 'cleared') {
    first.editRejectedSelection()
    h.page('cart').clearAll()
    assert.equal(h.cart.items.length, 0, 'actual clearAll confirmation emptied the draft')
    assert.notEqual(h.cart.checkoutIdemKey, rejected.requestId)
    assert.equal(await h.page('menu').addForSubject({ ...dish, dishId: '102', name: '新选菜 B', skus: [{ ...sku, skuId: '902' }], defaultSkuId: '902' }, { ...sku, skuId: '902' }, []), true)
  }
  const page = h.page(); await page.initializeCheckout()
  assert.deepEqual(h.pending(), rejected)
  assert.equal(h.calls(create).length, 1, 'reselect and quote do not replace without a new explicit submit')
  return { page, rejected, quote: copy(page.confirmedQuote) }
}

for (const source of ['cleared', 'original-key']) for (const editAfter of [false, true]) {
  test(`R002 ${source} draft: explicit replacement -> leave/unknown -> same K2 -> terminal; later edit=${editAfter}`, async () => {
    const h = harness(), { page, rejected, quote } = await rejectedSelection(h, source)
    const rebind = h.cart.rebindRejectedDraft.bind(h.cart), bindingObservations = []
    h.cart.rebindRejectedDraft = record => {
      bindingObservations.push({ record: copy(record), durable: copy(h.pending()), draftKey: h.cart.checkoutIdemKey })
      return rebind(record)
    }
    const gate = h.hold(create), sending = page.submit(), sent = await gate.received
    assert.equal(bindingObservations.length, 1)
    assert.deepEqual(bindingObservations[0].durable, bindingObservations[0].record, 'durable K2 is read back before binding')
    assert.equal(bindingObservations[0].record.draftBinding.bound, false)
    assert.equal(bindingObservations[0].draftKey, quote.checkoutKey)
    if (source === 'cleared') assert.notEqual(quote.checkoutKey, rejected.requestId)
    else assert.equal(quote.checkoutKey, rejected.requestId)
    assert.equal(h.cart.checkoutIdemKey, quote.requestId)
    assert.equal(h.pending().draftBinding.bound, true, 'binding acknowledgment is durable before network')
    assert.deepEqual(sent.body, quote.request)
    assert.equal(sent.headers['Idempotency-Key'], quote.requestId)
    if (editAfter) h.cart.inc(h.cart.items[0].key)
    page.onHide(); gate.reject({ code: -1 }); await sending
    const unknown = copy(h.pending()), reopened = h.page(); await reopened.initializeCheckout()
    h.fail(create); await reopened.submit()
    assert.deepEqual(h.pending(), unknown); assert.deepEqual(h.calls(create).at(-1), sent)
    h.routes[create] = { orderNo: 'O-A', status: 0, ...guestQuote }
    h.routes[orderRead] = { orderNo: 'O-A', status: 4 }
    await reopened.submit()
    assert.deepEqual(h.calls(create).at(-1), sent); assert.equal(h.pending(), null)
    assert.equal(h.cart.items.length, editAfter ? 1 : 0)
    if (editAfter) assert.equal(h.cart.items[0].qty, 2)
    assert.notEqual(h.cart.checkoutIdemKey, quote.requestId)
  })
}

for (const change of ['identity', 'table']) test('R002 late K2 response preserves another ' + change + ' draft', async () => {
  const h = harness(), { page, quote } = await rejectedSelection(h)
  const gate = h.hold(create), sending = page.submit(); await gate.received
  const originalPending = copy(h.pending())
  if (change === 'identity') {
    h.setToken('synthetic-token-B'); h.routes[me] = { identityType: 'GUEST', customerId: 'customer-B' }
  } else { h.shop.sessionNo = 'session-B'; h.shop.shopEpoch++ }
  await h.cart.prepareSubject(h.shop); h.cart.add({ ...dish, dishId: '103', skus: [{ ...sku, skuId: '903' }], defaultSkuId: '903' }, { ...sku, skuId: '903' })
  const other = copy({ items: h.cart.items, key: h.cart.checkoutIdemKey, scope: h.cart.ownerScope, version: h.cart.draftVersion })
  gate.release({ orderNo: 'O-A', status: 0, ...guestQuote }); await sending
  assert.deepEqual(h.pending(), originalPending, 'stale response cannot accept or consume K2')
  assert.deepEqual(copy({ items: h.cart.items, key: h.cart.checkoutIdemKey, scope: h.cart.ownerScope, version: h.cart.draftVersion }), other)
  assert.notEqual(other.key, quote.requestId)
  // The terminal consumer may later remove the archived submitted draft only.
  h.cart.clearOriginal(originalPending.scope, originalPending.requestId, originalPending.request, { draftVersion: originalPending.draftVersion })
  assert.equal(h.cart.items[0].dishId, '103'); assert.equal(h.cart.checkoutIdemKey, other.key)
  assert.equal(Object.keys(h.cart.archivedDrafts).length, 0)
})

for (const fault of ['readback', 'binding', 'binding-receipt']) test('R002 ' + fault + ' failure keeps unsent K2 and reentry binds before dispatch', async () => {
  const h = harness(), { page, quote } = await rejectedSelection(h)
  const actualBind = h.cart.rebindRejectedDraft.bind(h.cart), actualSet = h.storage.set.bind(h.storage), actualGet = h.storage.get.bind(h.storage)
  let firstFault = true, failReadback = false
  h.storage.get = key => {
    if (key === orderKey && failReadback) { failReadback = false; throw Error('synthetic durable readback failure') }
    return actualGet(key)
  }
  h.cart.rebindRejectedDraft = record => {
    if (fault === 'binding' && firstFault) { firstFault = false; return false }
    return actualBind(record)
  }
  h.storage.set = (key, value) => {
    if (firstFault && key === orderKey && value?.requestId === quote.requestId) {
      if (fault === 'readback') { firstFault = false; actualSet(key, value); failReadback = true; return }
      if (fault === 'binding-receipt' && value.draftBinding?.bound) { firstFault = false; throw Error('synthetic bound receipt failure') }
    }
    return actualSet(key, value)
  }
  await page.submit()
  assert.equal(h.calls(create).length, 1, 'binding and storage failures cannot send replacement')
  assert.equal(h.pending().requestId, quote.requestId); assert.deepEqual(h.pending().request, quote.request)
  assert.equal(h.pending().draftBinding.bound, false)
  const reopened = h.page(); await reopened.initializeCheckout(); h.fail(create); await reopened.submit()
  assert.equal(h.calls(create).length, 2); assert.equal(h.calls(create).at(-1).headers['Idempotency-Key'], quote.requestId)
  assert.equal(h.cart.checkoutIdemKey, quote.requestId); assert.equal(h.pending().draftBinding.bound, true)
})

for (const mismatch of ['key', 'scope', 'context', 'identity-version', 'draft-version', 'selection']) {
  test('R002 unbound durable K2 cannot consume or send mismatched ' + mismatch, async () => {
    const h = harness(), { page, quote } = await rejectedSelection(h)
    const actualBind = h.cart.rebindRejectedDraft.bind(h.cart)
    h.cart.rebindRejectedDraft = () => false; await page.submit(); h.cart.rebindRejectedDraft = actualBind
    const reopened = h.page(); await reopened.initializeCheckout()
    if (mismatch === 'key') h.cart.checkoutIdemKey = 'unrelated-key'
    if (mismatch === 'scope') h.cart.ownerScope = 'other-scope'
    if (mismatch === 'context') h.cart.ownerContext = JSON.stringify(['1002', session.sessionNo])
    if (mismatch === 'identity-version') h.cart.ownerIdentityVersion++
    if (mismatch === 'draft-version') h.cart.inc(h.cart.items[0].key)
    if (mismatch === 'selection') h.cart.items[0].qty++
    const before = copy({ items: h.cart.items, key: h.cart.checkoutIdemKey, scope: h.cart.ownerScope, context: h.cart.ownerContext, version: h.cart.draftVersion })
    await reopened.submit()
    assert.equal(h.calls(create).length, 1); assert.equal(h.pending().requestId, quote.requestId)
    assert.equal(h.pending().draftBinding.bound, false)
    assert.deepEqual(copy({ items: h.cart.items, key: h.cart.checkoutIdemKey, scope: h.cart.ownerScope, context: h.cart.ownerContext, version: h.cart.draftVersion }), before)
  })
}

// P04: actual HTTP adapter/store and cart input, controlled transport; not native acceptance.
test('P04 partial asset failure preserves verified membership and each healthy resource; target retry is isolated', async () => {
  const h = harness(); await h.seed(); h.fail(profile, 5000); h.fail(point, 5000)
  h.routes[stored] = { balance: 10000, giftBalance: 500 }
  await h.member.load()
  assert.equal(h.member.hasMemberIdentity, true); assert.equal(h.member.isGuest, false)
  assert.equal(h.member.resourceState('profile').status, 'ERROR')
  assert.equal(h.member.resourceState('pointAccount').status, 'ERROR'); assert.equal(h.member.pointBalance, null)
  assert.equal(h.member.currentStored.principal, 10000); assert.equal(h.member.currentStored.gift, 500)
  const storedCalls = h.calls(stored).length, profileCalls = h.calls(profile).length
  const failedAt = h.member.resourceState('pointAccount').receivedAt
  await h.member.retryResource('pointAccount')
  assert.equal(h.member.resourceState('pointAccount').receivedAt, failedAt)
  h.routes[point] = { balance: 0 }; await h.member.retryResource('pointAccount')
  assert.equal(h.member.pointBalance, 0); assert.equal(h.member.resourceState('pointAccount').status, 'SUCCESS')
  assert.equal(h.calls(stored).length, storedCalls); assert.equal(h.calls(profile).length, profileCalls)
})
for (const [path, name, invalid] of [
  [point, 'pointAccount', null], [point, 'pointAccount', {}], [point, 'pointAccount', { balance: '0' }],
  [point, 'pointAccount', { balance: 0.5 }], [stored, 'storedAccount', null], [stored, 'storedAccount', { balance: 0 }],
  [stored, 'storedAccount', { balance: null, giftBalance: 500 }], [stored, 'storedAccount', { balance: 0, giftBalance: '0' }]
]) test(`P04 rejects malformed ${name} ${JSON.stringify(invalid)} without fabricating zero`, async () => {
  const h = harness(); await h.seed(); h.routes[path] = invalid; await h.member.load()
  const state = h.member.resourceState(name)
  assert.equal(state.status, 'ERROR'); assert.equal(state.value, null); assert.equal(state.receivedAt, 0)
  assert.equal(name === 'pointAccount' ? h.member.pointBalance : h.member.currentStored, null)
})
test('P04 failed refresh keeps labelled previous value but excludes it from current local allocation and retains checkout intent', async () => {
  const h = harness(); await h.seed(); await h.member.load(); h.select()
  const pointTime = h.member.resourceState('pointAccount').receivedAt
  h.fail(point, 5000); h.fail(stored, 5000); await h.member.refreshAssets()
  assert.equal(h.member.resourceState('pointAccount').value.balance, 100)
  assert.equal(h.member.resourceState('pointAccount').receivedAt, pointTime)
  assert.equal(h.member.pointBalance, null); assert.equal(h.member.currentStored, null)
  h.shop.loaded = true
  const cart = h.page('cart'); cart.onShow(); cart.useAllPoints()
  assert.equal(h.cart.usePoint, 100); assert.equal(h.cart.useStored, true)
  inputPoints(cart, '80'); await nextTick(); assert.equal(h.cart.usePoint, 80)
  assert.equal(cart.p.pointAmount, 0); assert.equal(cart.p.storedPrincipalAmount, 0)
  assert.ok(cart.p.notes.some(n => n.includes('原选择保留')))
  const confirmation = h.page(); await confirmation.initializeCheckout()
  assert.equal(h.calls(preview).at(-1).body.usePoint, 80); assert.equal(h.calls(preview).at(-1).body.useStored, true)
})
for (const scope of ['identity', 'shop', 'shop-A-B-A']) test('P04 duplicate retry is single-flight and late asset cannot cross ' + scope, async () => {
  const h = harness(); await h.seed(); await h.member.load()
  const held = h.hold(point), before = h.calls(point).length
  const first = h.member.retryResource('pointAccount'), second = h.member.retryResource('pointAccount')
  await held.received; assert.equal(h.calls(point).length, before + 1)
  if (scope === 'identity') h.setToken('token-B')
  else { h.shop.shopId = '1002'; h.shop.shopEpoch++; if(scope === 'shop-A-B-A'){h.shop.shopId = '1001';h.shop.shopEpoch++} }
  held.release({balance: 999}); await Promise.all([first, second])
  assert.equal(h.member.pointBalance, null); assert.equal(h.member.resourceState('pointAccount').value, null)
  h.routes[point] = {balance: 7}; await h.member.load(); assert.equal(h.member.pointBalance, 7)
})
