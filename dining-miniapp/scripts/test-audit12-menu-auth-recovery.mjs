import { entryFixture } from './support/unified-entry.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { createRequire } from 'node:module'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from '../src/common/shop-sales.mjs'
const require = createRequire(import.meta.url), Vue = require('vue')
const { parse } = require('@vue/compiler-sfc'), { compile } = require('@vue/compiler-dom')
const read = path => fs.readFileSync(new URL('../src/' + path, import.meta.url), 'utf8')
const strip = source => source.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const flush = () => new Promise(resolve => setImmediate(resolve))
const shop = { shopId: '1001', lifecycle: 'OPENED', businessStatus: 1, canAcceptNewOrder: true, statusReason: null, isOpenNow: true, tradingContractVersion: 1, calendarVersion: '1', calendarStatus: 'ACTIVE', scheduleState: 'OPEN', scheduleDate: '2026-12-01', businessDate: null, businessDayStatus: 'UNCONFIGURED', zone: 'Asia/Shanghai', evaluatedAt: 1796054400000, nextBoundaryAt: 1796061600000 }

function harness({ expire = true, loginFails = false, replayFails = false, holdLogin = false } = {}) {
  const storage = new Map([['dining_token', 'original']]), calls = [], loginReplies = []
  let expired = false
  const context = vm.createContext({...entryFixture(), DEFAULT_SHOP_ID: '1001', Promise, Date, setTimeout: () => 1, clearTimeout() {}, shopSales, shopSalesMessage, shopSalesRefreshDelay,
    BASE_URL: 'https://fixture.invalid', APP_ID: 'A', TIMEOUT: 1000, USE_MOCK: false,
    uni: { getStorageSync: key => storage.get(key), setStorageSync: (key, value) => storage.set(key, value), removeStorageSync: key => storage.delete(key), showToast() {},
      login: ({ success }) => queueMicrotask(() => success({ code: 'controlled-platform-code' })),
      request: request => queueMicrotask(() => {
        const url = new URL(request.url).pathname; calls.push({ url, authorization: request.header.Authorization })
        const reply = data => request.success({ data })
        if (url === '/mini/auth/login') {
          const complete = () => reply(loginFails ? { code: 2001, msg: 'login failed' } : { code: 0, data: { token: 'renewed',shopId:'1001',merchantId:'1' } })
          if (holdLogin) loginReplies.push(complete); else complete()
        } else if (url.endsWith('/menu') && expire && (!expired || replayFails)) { expired = true; reply({ code: 2001, msg: 'expired' }) }
        else reply({ code: 0, data: url === '/mini/home/design' ? {design:null,products:{},invalidRefs:[]} : url.endsWith('/menu') ? { categories: [{ categoryId: 'C', name: '热菜' }], dishes: [{ dishId: 'D', categoryId: 'C', name: '鸡丁', price: 2800 }] } : url === '/mini/home/blocks' ? [] : shop })
      }) },
    defineStore: (_, definition) => definition, useCartStore: () => ({ detachSubject() {} }) })
  vm.runInContext(strip(read('api/http.js')), context)
  vm.runInContext(`{${strip(read('api/mini.js'))};globalThis.api={getShop,getShopDesign,getHomeBlocks,getMenu}}`, context)
  vm.runInContext(strip(read('store/shop.js')) + '\nglobalThis.definition=useShopStore', context)
  const store = context.definition.state()
  for (const [key, fn] of Object.entries(context.definition.actions)) store[key] = typeof fn === 'function' ? fn.bind(store) : fn
  for (const [key, fn] of Object.entries(context.definition.getters)) Object.defineProperty(store, key, { get: () => fn(store) })
  const values = { takeRecommendation: () => null, mapStores: () => ({}), serviceStatusPage: {}, ServiceNotice: {}, DishThumb: {}, QtyStepper: {}, CartBar: {}, useShopStore: () => store, useCartStore() {}, getAddTo: () => '', fmtFen: value => (value / 100).toFixed(2) }
  const source = read('pages/menu/index.vue'), descriptor = parse(source).descriptor
  const pageDefinition = new Function(...Object.keys(values), strip(descriptor.script.content).replace('export default', 'return'))(...Object.values(values))
  const page = { ...pageDefinition.data(), shopStore: store, cartStore: { items: [] } }
  for (const [key, fn] of Object.entries(pageDefinition.methods)) page[key] = fn.bind(page)
  for (const [key, fn] of Object.entries(pageDefinition.computed)) Object.defineProperty(page, key, { get: fn.bind(page) })
  page.captureServiceAction = () => () => true
  page.measureOffsets = () => {}
  const render = new Function('Vue', compile(descriptor.template.content, { mode: 'function', prefixIdentifiers: true, isCustomElement: () => true }).code)(Vue)
  const retryButton = () => {
    const nodes = []
    const walk = node => { if (!node || typeof node !== 'object') return; nodes.push(node); if (Array.isArray(node.children)) node.children.forEach(walk) }
    walk(render(page, [])); return nodes.find(node => node.type === 'button' && node.children === '重新读取菜单')
  }
  return { pageDefinition, page, store, calls, retryButton, loginReplies }
}

test('AD001 R2 actual request 2001/rawLogin/replay yields a rendered retry that restores the same page', async () => {
  const h = harness(); h.pageDefinition.onShow.call(h.page); await flush()
  assert.deepEqual(h.calls.filter(x => x.url.endsWith('/menu') || x.url.endsWith('/login')).map(x => x.url), ['/mini/shop/1001/menu', '/mini/auth/login', '/mini/shop/1001/menu'])
  assert.equal(h.store.loaded, false); assert.equal(h.store.loading, false); assert.equal(h.store.dishes.length, 0)
  const button = h.retryButton(); assert.ok(button?.props?.onClick, 'same template must expose an actionable retry after identity invalidation')
  const retry = button.props.onClick(); await flush(); await retry
  assert.equal(h.store.loaded, true); assert.equal(h.store.dishes[0].dishId, 'D'); assert.equal(h.retryButton(), undefined)
  assert.equal(h.calls.filter(x => x.url.endsWith('/login')).length, 1)
  assert.equal(h.calls.filter(x => x.url.endsWith('/menu')).at(-1).authorization, 'Bearer renewed')
})

for (const options of [{ loginFails: true }, { replayFails: true }]) test('AD001 auth failure stays actionable and does not auto-loop ' + JSON.stringify(options), async () => {
  const h = harness(options); h.pageDefinition.onShow.call(h.page); await flush()
  assert.ok(h.retryButton()); assert.equal(h.store.loaded, false)
  assert.equal(h.calls.filter(x => x.url.endsWith('/login')).length, 1)
  assert.ok(h.calls.filter(x => x.url.endsWith('/menu')).length <= 2)
})

test('AD001 hide while login is pending cannot commit replayed menu', async () => {
  const h = harness({ holdLogin: true }); h.pageDefinition.onShow.call(h.page); await flush()
  h.store.hideApp(); h.loginReplies[0](); await flush()
  assert.equal(h.store.loaded, false); assert.equal(h.store.menu, null); assert.equal(h.store.open, false)
})

test('AD001 normal onLoad/onShow shares one menu request and keeps success', async () => {
  const h = harness({ expire: false }); h.pageDefinition.onLoad.call(h.page, {}); h.pageDefinition.onShow.call(h.page); await flush()
  assert.equal(h.store.loaded, true); assert.equal(h.calls.filter(x => x.url.endsWith('/menu')).length, 1); assert.equal(h.retryButton(), undefined)
})
