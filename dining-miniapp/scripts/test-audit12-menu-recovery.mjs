import { entryFixture } from './support/unified-entry.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from '../src/common/shop-sales.mjs'

const read = name => fs.readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const strip = text => text.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const tick = () => new Promise(resolve => setImmediate(resolve))
const opened = id => ({ shopId: id, lifecycle: 'OPENED', businessStatus: 1, canAcceptNewOrder: true, statusReason: null, isOpenNow: true, tradingContractVersion: 1, calendarVersion: '1', calendarStatus: 'ACTIVE', scheduleState: 'OPEN', scheduleDate: '2026-12-01', businessDate: null, businessDayStatus: 'UNCONFIGURED', zone: 'Asia/Shanghai', evaluatedAt: 1796054400000, nextBoundaryAt: 1796061600000 })
const menuData = id => ({ categories: [{ categoryId: 'C-' + id, name: '热菜' }], dishes: [{ dishId: 'D-' + id, categoryId: 'C-' + id, name: '宫保鸡丁', price: 2800 }] })

// Actual store + App + menu page options. HTTP completion is controlled; this is
// a lifecycle/logic test, not evidence of native event dispatch or visual output.
function harness() {
  const requests = { shops: [], menus: [], blocks: [] }, listeners = []
  let who = { token: 'A', epoch: 0 }
  const defer = list => id => new Promise((resolve, reject) => list.push({ id, resolve, reject }))
  const ctx = vm.createContext({...entryFixture(), DEFAULT_SHOP_ID: '1001', shopSales, shopSalesMessage, shopSalesRefreshDelay, Date,
    setTimeout: () => 1, clearTimeout() {}, captureMiniIdentity: () => who,
    isCurrentMiniIdentity: value => value === who, onMiniIdentityChange: fn => { listeners.push(fn); return () => {} },
    uni: { getStorageSync() {}, removeStorageSync() {}, setStorageSync() {}, setNavigationBarTitle() {} },
    useCartStore: () => ({ detachSubject() {} }),
    api: { getShopDesign: async()=>({design:null,products:{},invalidRefs:[]}), getShop: defer(requests.shops), getMenu: defer(requests.menus), getHomeBlocks: defer(requests.blocks) },
    defineStore: (_, definition) => {
      const store = definition.state()
      for (const [key, value] of Object.entries(definition.actions)) store[key] = typeof value === 'function' ? value.bind(store) : value
      for (const [key, value] of Object.entries(definition.getters)) Object.defineProperty(store, key, { get: () => value(store) })
      return store
    }
  })
  vm.runInContext(strip(read('store/shop.js')) + '\nglobalThis.store = useShopStore;', ctx)
  const store = ctx.store
  function component(file, bindings) {
    const script = strip(read(file).match(/<script>([\s\S]*?)<\/script>/)[1]).replace('export default', 'return')
    return new Function(...Object.keys(bindings), script)(...Object.values(bindings))
  }
  const app = component('App.vue', { ...entryFixture(), useShopStore: () => store })
  const definition = component('pages/menu/index.vue', { takeRecommendation: () => null, serviceStatusPage: {}, ServiceNotice: {}, DishThumb: {}, QtyStepper: {}, CartBar: {}, mapStores: () => ({}), useShopStore: () => store, useCartStore: () => ({}), getAddTo: () => '', setAddTo() {}, clearAddTo() {} })
  const page = { ...definition.data(), shopStore: store }
  for (const [key, value] of Object.entries(definition.methods)) page[key] = value.bind(page)
  page.captureServiceAction = () => () => true
  page.measureOffsets = () => { page.measures = (page.measures || 0) + 1 }
  function settle(index, { empty = false, error = null } = {}) {
    const id = requests.menus[index].id
    requests.shops[index].resolve(opened(id))
    requests.blocks[index].resolve([{ id: 'B-' + id }])
    if (error) requests.menus[index].reject(error)
    else requests.menus[index].resolve(empty ? { categories: [], dishes: [] } : menuData(id))
  }
  return { store, app, definition, page, requests, settle,
    changeIdentity() { who = { token: who.token === 'A' ? 'B' : 'A', epoch: who.epoch + 1 }; listeners.forEach(fn => fn()) } }
}

test('M01 initial onLoad/onShow share one full request and commit a usable menu', async () => {
  const h = harness()
  h.definition.onLoad.call(h.page, {}); h.definition.onShow.call(h.page)
  await tick()
  assert.equal(h.requests.menus.length, 1)
  assert.equal(h.store.loading, true)
  h.settle(0); await tick()
  assert.equal(h.store.loaded, true); assert.equal(h.store.loading, false)
  assert.equal(h.store.dishes[0].dishId, 'D-1001'); assert.equal(h.store.open, true)
})

test('M01 same menu page restores full data after actual App hide/show hooks', async () => {
  const h = harness(), first = h.store.load(); await tick(); h.settle(0); await first
  h.app.onHide(); assert.equal(h.store.dishes.length, 0); assert.equal(h.store.loaded, false)
  h.app.onShow(); h.definition.onShow.call(h.page); await tick()
  assert.equal(h.requests.menus.length, 2)
  h.settle(1); await tick()
  assert.equal(h.store.dishes[0].dishId, 'D-1001'); assert.equal(h.store.loaded, true)
  assert.equal(h.store.open, true)
})

test('M01 failed first load keeps an error and same-page retry can recover', async () => {
  const h = harness()
  h.definition.onLoad.call(h.page, {}); await tick(); h.settle(0, { error: Error('offline') }); await tick()
  assert.equal(h.store.loaded, false); assert.equal(h.store.loading, false)
  assert.match(h.store.loadError, /重试/)
  const retry = h.page.retryMenu(); await tick(); assert.equal(h.store.loading, true)
  h.settle(1); await retry
  assert.equal(h.store.loadError, ''); assert.equal(h.store.loaded, true); assert.equal(h.store.dishes.length, 1)
})

test('M01 successful empty result is distinct from loading and failure', async () => {
  const h = harness(), pending = h.store.load(); await tick(); h.settle(0, { empty: true }); await pending
  assert.equal(h.store.loaded, true); assert.equal(h.store.loading, false); assert.equal(h.store.loadError, '')
  assert.equal(h.store.dishes.length, 0)
})

for (const kind of ['shop', 'identity']) for (const failure of [false, true]) {
  test(`M01 stale ${kind} ${failure ? 'failure' : 'success'} cannot overwrite or clear the current request`, async () => {
    const h = harness(), old = h.store.load(); const oldObserved = old.catch(() => {}); await tick()
    if (kind === 'shop') h.store.switchShop('1002'); else h.changeIdentity()
    const current = h.store.load(); await tick(); const waiting = h.store.pending
    h.settle(0, { error: failure ? Error('old failed') : null }); await oldObserved
    assert.equal(h.store.pending, waiting); assert.equal(h.store.loaded, false); assert.equal(h.store.loadError, '')
    h.settle(1); await current
    assert.equal(h.store.dishes[0].dishId, 'D-' + h.store.shopId); assert.equal(h.store.loaded, true)
  })
}

test('M01 actual template exposes distinct loading/error/empty state and retry event', () => {
  const source = read('pages/menu/index.vue')
  assert.match(source, /v-if="shopStore.loading"/)
  assert.match(source, /v-else-if="shopStore.loadError"/)
  assert.match(source, /v-else-if="shopStore.loaded && !dishes.length"/)
  assert.match(source, /@click="retryMenu"/)
  assert.match(source, /v-else-if="shopStore.loaded" class="main"/)
})
