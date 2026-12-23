import { entryFixture } from './support/unified-entry.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { quoteSnapshot, quoteDifferences, sameCheckoutSelection } from '../src/common/order-quote.mjs'
import { createPinia, defineStore } from 'pinia'
import { checkoutScope, createCheckoutRecovery } from '../src/common/order-checkout-recovery.mjs'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from '../src/common/shop-sales.mjs'

const read = name => fs.readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const strip = text => text.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const tick = () => new Promise(resolve => setImmediate(resolve))
const identity = { identityType: 'GUEST', customerId: 'customer-A' }
const scope = checkoutScope('http://local', 'app', identity)
const sku = { skuId: '901', name: '标准份', status: 1, deltaPrice: 0 }
const dish = { dishId: 'dish-A', name: '原店菜', price: 100, skus: [sku], defaultSkuId: sku.skuId }
const binding = (shopId = '1001', sessionNo = 'S-A') => ({ shopId, sessionNo, tableNo: 'T-' + shopId, peopleCount: 2, peopleVersion: 1 })
function harness() {
  const storage = new Map(), binds = [], subjects = [], modals = [], navigation = [], pinia = createPinia()
  const ctx = vm.createContext({...entryFixture(), DEFAULT_SHOP_ID: '1001', checkoutScope, quoteSnapshot, quoteDifferences, sameCheckoutSelection, shopSales, shopSalesMessage, shopSalesRefreshDelay, setTimeout: () => null, clearTimeout() {}, USE_MOCK: false, BASE_URL: 'http://local', APP_ID: 'app', TIMEOUT: 100,
    defineStore: (id, def) => { const use = defineStore(id, def); return () => use(pinia) },
    uni: { getStorageSync: key => storage.get(key), setStorageSync: (key, value) => storage.set(key, value), removeStorageSync: key => storage.delete(key),
      showToast() {}, showModal: value => modals.push(value), navigateBack: () => navigation.push('back'), navigateTo: value => navigation.push(value.url), switchTab: value => navigation.push(value.url) },
    api: { bindTable: (...args) => new Promise((resolve, reject) => binds.push({ args, resolve, reject })), getCustomerIdentity: () => new Promise(resolve => subjects.push(resolve)) },
    mapStores: () => ({}), useMemberStore: () => ({ watchIdentity() {} }), fmtFen: x => x, ServiceNotice: {}, DishThumb: {}, QtyStepper: {}, CartBar: {},
    getAddTo: () => '', setAddTo() {}, clearAddTo() {}, evalCoupon() {} })
  vm.runInContext(strip(read('api/http.js')) + '\nglobalThis.http={setToken,captureMiniIdentity,isCurrentMiniIdentity};', ctx)
  ctx.http.setToken('A')
  vm.runInContext('{' + strip(read('store/cart.js')) + '\nglobalThis.useCartStore=useCartStore;}', ctx)
  vm.runInContext('{' + strip(read('store/shop.js')) + '\nglobalThis.useShopStore=useShopStore;}', ctx)
  vm.runInContext(strip(read('common/service-status-page.js')).replace('export default', 'globalThis.serviceStatusPage='), ctx)
  const cart = ctx.useCartStore(), shop = ctx.useShopStore()
  shop.menu = { dishes: [dish] }
  shop.sessionNo = 'S-A'; shop.tableNo = 'T-1001'; shop.persistBinding()
  const activate = () => cart.activateSubject(scope, ctx.http.captureMiniIdentity(), shop, identity.identityType)
  const seed = () => { activate(); cart.add(dish, sku) }
  function page(name) {
    const script = strip(read('pages/' + name + '.vue').match(/<script>([\s\S]*?)<\/script>/)[1]).replace('export default', 'globalThis.component=')
    vm.runInContext('{' + script + '}', ctx)
    const def = ctx.component, page = { ...ctx.serviceStatusPage.data(), ...def.data?.(), shopStore: shop, cartStore: cart,
      salesAllowed: true, requireNewOrderService: async () => true, load: async () => {}, refreshShopStatus: async () => true }
    for (const [key, fn] of Object.entries(ctx.serviceStatusPage.methods)) page[key] = fn.bind(page)
    for (const [key, fn] of Object.entries(def.methods)) page[key] = fn.bind(page)
    page.requireNewOrderService = async () => true; page.load = async () => {}; page.refreshShopStatus = async () => true
    return page
  }
  const snapshot = () => JSON.stringify({ shopId: shop.shopId, sessionNo: shop.sessionNo, tableNo: shop.tableNo, storage: [...storage],
    cart: { items: cart.items, scope: cart.ownerScope, context: cart.ownerContext, key: cart.checkoutIdemKey, archived: cart.archivedDrafts, coupon: cart.couponNo, point: cart.usePoint } })
  return { ctx, storage, cart, shop, binds, subjects, modals, navigation, activate, seed, page, snapshot, ...ctx.http }
}

for (const change of ['hide-return', 'switch-B', 'switch-A-B-A', 'identity-A-B-A', 'clear-binding']) {
  test('actual scan handler/store rejects late successful bind after ' + change, async () => {
    const h = harness(); h.seed(); const page = h.page('home/index'), pending = page.scanEnter('qr-old')
    assert.equal(h.binds.length, 1)
    if (change === 'hide-return') { h.ctx.serviceStatusPage.onHide.call(page); page.serviceVisible = true }
    else if (change === 'switch-B') h.shop.switchShop('B')
    else if (change === 'switch-A-B-A') { h.shop.switchShop('B'); h.shop.switchShop('1001') }
    else if (change === 'identity-A-B-A') { h.setToken('B'); h.setToken('A') }
    else h.shop.clearTableBinding()
    const before = h.snapshot(); h.binds[0].resolve(binding('OLD', 'S-OLD')); await pending
    assert.equal(h.snapshot(), before); assert.equal(h.navigation.length, 0); assert.equal(h.binds.length, 1)
  })
}
test('newest live bind wins and old success never overwrites its persisted binding or draft', async () => {
  const h = harness(), old = h.shop.bindTable('old'), oldRejected = assert.rejects(old, e => e.code === 4090), fresh = h.shop.bindTable('fresh')
  h.binds[1].resolve(binding('B', 'S-B')); await fresh; h.seed(); const before = h.snapshot()
  h.binds[0].resolve(binding('OLD', 'S-OLD')); await oldRejected
  assert.equal(h.snapshot(), before); assert.equal(h.shop.shopId, 'B'); assert.equal(h.shop.sessionNo, 'S-B')
})
test('switching shops detaches original draft and prevents pending subject from restoring it', async () => {
  const h = harness(); h.seed(); const key = h.cart.checkoutIdemKey; h.cart.detachSubject()
  const pending = h.cart.prepareSubject({ shopId: '1001', sessionNo: 'S-A' }), rejected = assert.rejects(pending)
  h.shop.switchShop('B'); const before = h.snapshot(); h.subjects[0](identity); await rejected
  assert.equal(h.snapshot(), before); assert.equal(h.cart.items.length, 0)
  h.shop.switchShop('1001'); h.shop.sessionNo = 'S-A'; h.activate()
  assert.equal(h.cart.items[0].dishId, 'dish-A'); assert.equal(h.cart.checkoutIdemKey, key)
})
test('actual home recommendation does not navigate after page hide during service eligibility lookup', async () => {
  const h = harness(), page = h.page('home/index'), item = { dishId: dish.dishId, soldOut: false }
  const block = { blockId: 'B', items: [item], itemsStatus: 'SUCCESS' }
  h.shop.blocks = [block]; page.blocks = [block]
  let release
  page.requireNewOrderService = () => new Promise(resolve => { release = resolve })
  const pending = page.selectDish(item, block)
  await tick(); h.ctx.serviceStatusPage.onHide.call(page); page.serviceVisible = true
  const before = h.snapshot(); release(true); await pending
  assert.equal(h.snapshot(), before); assert.equal(h.navigation.length, 0); assert.equal(h.cart.items.length, 0)
})
test('actual menu does not restore a draft after page hide during subject lookup', async () => {
  const h = harness(); h.seed(); h.cart.detachSubject(); const page = h.page('menu/index')
  const pending = page.addForSubject(dish, sku, [])
  await tick(); assert.equal(h.subjects.length, 1); h.ctx.serviceStatusPage.onHide.call(page); page.serviceVisible = true
  const before = h.snapshot(); h.subjects[0](identity); await pending
  assert.equal(h.snapshot(), before); assert.equal(h.cart.items.length, 0)
})
test('live subject lookup restores original draft and appends exactly one selected item', async () => {
  const h = harness(); h.seed(); const key = h.cart.checkoutIdemKey; h.cart.detachSubject(); const page = h.page('menu/index')
  const pending = page.addForSubject(dish, sku, []); await tick(); h.subjects[0](identity); assert.equal(await pending, true)
  assert.equal(h.cart.checkoutIdemKey, key); assert.equal(h.cart.items[0].qty, 2)
})
for (const change of ['hide-return', 'identity-A-B-A', 'switch-B', 'new-draft-key', 'same-key-quantity']) {
  test('actual clear confirmation cannot affect a changed draft: ' + change, () => {
    const h = harness(); h.seed(); const page = h.page('cart/index'); page.clearAll(); assert.equal(h.modals.length, 1)
    if (change === 'hide-return') { h.ctx.serviceStatusPage.onHide.call(page); page.serviceVisible = true }
    else if (change === 'identity-A-B-A') { h.setToken('B'); h.setToken('A'); h.seed() }
    else if (change === 'switch-B') { h.shop.switchShop('B'); h.shop.sessionNo = 'S-B'; h.seed() }
    else if (change === 'new-draft-key') { h.cart.clear(); h.seed() }
    else h.cart.add(dish, sku)
    const before = h.snapshot(); h.modals[0].success({ confirm: true })
    assert.equal(h.snapshot(), before); assert.equal(h.navigation.length, 0)
  })
}
test('unchanged original draft clears once only after confirmation; cancellation preserves it', () => {
  const h = harness(); h.seed(); const page = h.page('cart/index'), before = h.snapshot()
  page.clearAll(); h.modals[0].success({ confirm: false }); assert.equal(h.snapshot(), before)
  page.clearAll(); h.modals[1].success({ confirm: true }); h.modals[1].success({ confirm: true })
  assert.equal(h.cart.items.length, 0); assert.deepEqual(h.navigation, ['back'])
})

const draft = h => JSON.stringify({ items: h.cart.items, key: h.cart.checkoutIdemKey, scope: h.cart.ownerScope, context: h.cart.ownerContext })
async function checkout(h, status = 2) {
  const who = h.captureMiniIdentity(), request = { sessionNo: h.shop.sessionNo, items: JSON.parse(JSON.stringify(h.cart.requestItems)), couponNo: h.cart.couponNo, usePoint: h.cart.effectivePoint, useStored: h.cart.effectiveUseStored }
  assert.equal(request.useStored, false, 'GUEST recovery must retain the actual normalized outbound request')
  const recovery = createCheckoutRecovery({ scope, storage: { get: k => h.storage.get(k), set: (k,v) => h.storage.set(k,v) }, create: async () => ({ orderNo: 'ORIGINAL' }), query: async () => ({ orderNo: 'ORIGINAL', status }), isCurrent: () => h.isCurrentMiniIdentity(who) })
  await recovery.start(request, h.cart.checkoutIdemKey)
  return { recovery, request, key: h.cart.checkoutIdemKey }
}
async function finishOriginal(h, original) {
  const page = h.page('confirm/index')
  Object.assign(page, { checkoutWho: h.captureMiniIdentity(), checkoutReady: true, checkoutRecovery: original.recovery, checkoutPending: original.recovery.pending() })
  await page.submit()
  return page
}
test('known original completion in B clears only the completed archived A draft', async () => {
  const h = harness(); h.seed(); const original = await checkout(h)
  h.shop.switchShop('B'); h.shop.sessionNo = 'S-B'; h.seed(); const b = draft(h)
  await finishOriginal(h, original); assert.equal(original.recovery.pending(), null); assert.equal(draft(h), b)
  h.shop.switchShop('1001'); h.shop.sessionNo = 'S-A'; h.activate()
  assert.equal(h.cart.items.length, 0); assert.notEqual(h.cart.checkoutIdemKey, original.key)
})
test('unknown original payment preserves archived A draft and the original recovery request', async () => {
  const h = harness(); h.seed(); const original = await checkout(h, 6)
  h.shop.switchShop('B'); h.shop.sessionNo = 'S-B'; h.seed(); const b = draft(h)
  await finishOriginal(h, original); assert.equal(original.recovery.pending().requestId, original.key); assert.equal(draft(h), b)
  h.shop.switchShop('1001'); h.shop.sessionNo = 'S-A'; h.activate()
  assert.equal(h.cart.items[0].qty, 1); assert.equal(h.cart.checkoutIdemKey, original.key)
})
for (const current of [true, false]) {
  test('completed key retires without losing subsequent edits in ' + (current ? 'current' : 'archived') + ' draft', async () => {
    const h = harness(); h.seed(); const original = await checkout(h); h.cart.add(dish, sku)
    if (!current) { h.shop.switchShop('B'); h.shop.sessionNo = 'S-B'; h.seed() }
    const b = draft(h); await finishOriginal(h, original)
    assert.equal(original.recovery.pending(), null)
    if (!current) { assert.equal(draft(h), b); h.shop.switchShop('1001'); h.shop.sessionNo = 'S-A'; h.activate() }
    assert.equal(h.cart.items[0].qty, 2); assert.notEqual(h.cart.checkoutIdemKey, original.key)
  })
}
test('completion of original A leaves a later A draft key intact and restores it without duplicates', async () => {
  const h = harness(); h.seed(); const original = await checkout(h); h.cart.clear(); h.seed(); const newer = h.cart.checkoutIdemKey
  h.shop.switchShop('B'); h.shop.sessionNo = 'S-B'; h.seed(); await finishOriginal(h, original)
  h.shop.switchShop('1001'); h.shop.sessionNo = 'S-A'; h.activate()
  assert.equal(h.cart.items[0].qty, 1); assert.equal(h.cart.checkoutIdemKey, newer)
  const key = JSON.stringify([scope, JSON.stringify(['1001', 'S-A'])]); assert.equal(h.cart.archivedDrafts[key], undefined)
})

test('O06 legacy proof metadata does not prevent clearing only the matching original selection', () => {
  const h = harness(); h.seed(); const requestId = h.cart.checkoutIdemKey
  const request = { ...JSON.parse(JSON.stringify(h.cart.checkoutRequest)), quoteProof: 'synthetic-opaque-proof', quoteSnapshot: { synthetic: true }, remark: '少辣' }
  h.cart.clearOriginal(scope, requestId, request)
  assert.equal(h.cart.items.length, 0); assert.notEqual(h.cart.checkoutIdemKey, requestId)
})
test('O06 rejected-draft rebind protects another draft key and later edits', () => {
  const h = harness(); h.seed(); const requestId = h.cart.checkoutIdemKey, version = h.cart.draftVersion
  const record = { scope, requestId: 'K2', draftVersion: version, request: JSON.parse(JSON.stringify(h.cart.checkoutRequest)),
    draftBinding: { checkoutKey: requestId, context: h.cart.ownerContext, identityType: h.cart.ownerIdentityType, identityVersion: h.cart.ownerIdentityVersion } }
  h.cart.add(dish, sku)
  assert.throws(() => h.cart.rebindRejectedDraft(record), /草稿归属尚未核实/)
  assert.equal(h.cart.checkoutIdemKey, requestId); assert.equal(h.cart.items[0].qty, 2)
  h.cart.checkoutIdemKey = 'later-draft'
  assert.throws(() => h.cart.rebindRejectedDraft({ ...record, draftVersion: h.cart.draftVersion,
    request: JSON.parse(JSON.stringify(h.cart.checkoutRequest)) }), /草稿归属尚未核实/)
  assert.equal(h.cart.checkoutIdemKey, 'later-draft')
})

test('O06 verified rejected-draft record rebinds the matching selection exactly once', () => {
  const h = harness(); h.seed(); const checkoutKey = h.cart.checkoutIdemKey
  const record = { scope, requestId: 'K2', draftVersion: h.cart.draftVersion, request: JSON.parse(JSON.stringify(h.cart.checkoutRequest)),
    draftBinding: { checkoutKey, context: h.cart.ownerContext, identityType: h.cart.ownerIdentityType, identityVersion: h.cart.ownerIdentityVersion } }
  assert.equal(h.cart.rebindRejectedDraft(record), true)
  assert.equal(h.cart.rebindRejectedDraft(record), true)
  assert.equal(h.cart.checkoutIdemKey, 'K2'); assert.equal(h.cart.items[0].qty, 1)
})
