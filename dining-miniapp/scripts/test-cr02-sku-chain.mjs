import { entryFixture } from './support/unified-entry.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import vm from 'node:vm'
import * as Vue from 'vue'
import { createPinia, defineStore } from 'pinia'
import { parse } from '@vue/compiler-sfc'
import { compile } from '@vue/compiler-dom'
import { settle } from '../src/common/settlement.js'
import { evalCoupon } from '../src/common/coupon.js'
import { fmtFen, idiv } from '../src/common/money.js'
import { checkoutScope, createCheckoutRecovery } from '../src/common/order-checkout-recovery.mjs'
import { quoteSnapshot, quoteDifferences, sameCheckoutSelection } from '../src/common/order-quote.mjs'

const fixture = JSON.parse(fs.readFileSync(new URL('./fixtures/cr02/menu-service.json', import.meta.url), 'utf8'))
const sourceRoot = process.env.CR02_SOURCE_ROOT
const read = name => fs.readFileSync(sourceRoot && fs.existsSync(path.join(sourceRoot, name)) ? path.join(sourceRoot, name) : new URL('../src/' + name, import.meta.url), 'utf8')
const strip = s => s.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const clone = v => JSON.parse(JSON.stringify(v))
const nodes = n => n && typeof n === 'object' ? [n, ...(Array.isArray(n.children) ? n.children.flatMap(nodes) : [])] : []
const textOf = n => typeof n?.children === 'string' ? n.children : (Array.isArray(n?.children) ? n.children.map(textOf).join('') : '')
const withDish = patch => { const r = clone(fixture); Object.assign(r.data.dishes[0], patch); return r }

// Real HTTP wrapper, API adapter, Pinia cart and compiled page templates. Only
// uni network/storage, service eligibility and payment are controlled boundaries.
// The M10 envelope below is byte-copied from ShopViewService's mapper-backed run.
function harness(envelope = clone(fixture)) {
  const storage = new Map([['dining_token', 'cr02-controlled']]), calls = [], notices = [], navigation = [], pinia = createPinia()
  const shop = { shopId: envelope.data.shopId, sessionNo: 'CR02-SESSION', shopEpoch: 0, loaded: true, loading: false,
    shop: { name: 'CR02 作者验证店' }, categories: [], dishes: [], inSession: true, tableNo: 'A01' }
  const member = { watchIdentity() {}, usableCoupons: [], pointBalance: 0, pointRule: {}, currentStored: { principal: 0, gift: 0 } }
  let currentEnvelope = envelope, cart, pendingRecommendation = null
  const ctx = vm.createContext({...entryFixture(), USE_MOCK: false, BASE_URL: 'https://cr02.invalid', APP_ID: 'cr02-author', TIMEOUT: 1000,
    defineStore, mapStores: () => ({}), useMemberStore: () => member, useShopStore: () => shop,
    getAddTo: () => '', setAddTo() {}, clearAddTo() {},
    settle, evalCoupon, fmtFen, idiv, checkoutScope, createCheckoutRecovery, quoteSnapshot, quoteDifferences, sameCheckoutSelection,
    serviceStatusPage: {}, ServiceNotice: {}, DishThumb: {}, QtyStepper: {}, CartBar: {},
    setTimeout, clearTimeout, payOrder: async () => ({ ok: false, cancelled: true }),
    uni: { getStorageSync: key => storage.get(key), setStorageSync: (key, value) => storage.set(key, clone(value)),
      removeStorageSync: key => storage.delete(key), showToast: value => notices.push(value.title),
      switchTab: value => navigation.push(value.url),
      request(options) {
        const url = new URL(options.url).pathname, body = clone(options.data)
        calls.push({ url, body, method: options.method, header: clone(options.header) })
        let data
        if (url.endsWith('/menu')) return options.success({ statusCode: 200, data: clone(currentEnvelope) })
        if (url === '/mini/auth/me') data = { identityType: 'GUEST', customerId: '91' }
        else if (url === '/mini/session/CR02-SESSION') data = { sessionNo: shop.sessionNo, shopId: shop.shopId, status: 1 }
        else if (url === '/mini/order/preview') {
          // A controlled quote response, not a claim of backend/SQL acceptance.
          const items = cart.items.map(i => ({ dishId: i.dishId, skuId: i.skuId, specIds: i.specIds, qty: i.qty,
            dishName: i.dishName, specText: i.skuName, unitOriginAmount: i.unitPrice, unitMemberAmount: null }))
          const total = items.reduce((n, i) => n + i.qty * i.unitOriginAmount, 0)
          data = { originAmount: total, discountAmount: 0, pointAmount: 0, pointUsed: 0, storedPrincipalAmount: 0,
            storedGiftAmount: 0, wxpayAmount: total, payAmount: total, maxPointUsable: 0, lines: [], notes: [],
            quote: { version: 1, requestId: options.header['Idempotency-Key'], proof: 'controlled-proof', items } }
        } else if (url === '/mini/order/create') data = { orderNo: 'CR02-ORDER', status: 0, wxpayAmount: 1000 }
        else throw Error('Unexpected controlled route ' + url)
        options.success({ statusCode: 200, data: { code: 0, msg: 'ok', data } })
      } }
  })
  vm.runInContext(strip(read('api/http.js')), ctx)
  vm.runInContext(strip(read('api/mini.js')) + ';globalThis.api={getMenu,getCustomerIdentity,cartPreview,orderCreate,getSession};', ctx)
  vm.runInContext(strip(read('common/recommendation-selection.mjs')), ctx)
  vm.runInContext(strip(read('store/cart.js')) + ';globalThis.storeFactory=useCartStore;', ctx)
  cart = ctx.storeFactory(pinia)
  function page(name) {
    const descriptor = parse(read(`pages/${name}/index.vue`)).descriptor
    vm.runInContext('{' + strip(descriptor.script.content).replace('export default', 'globalThis.pageDef=') + '}', ctx)
    const def = ctx.pageDef, p = { ...def.data(), shopStore: shop, cartStore: cart, memberStore: member, salesAllowed: true,
      captureServiceAction: () => () => true, requireNewOrderService: async () => true, showServiceError() {} }
    for (const [k, fn] of Object.entries(def.methods)) p[k] = fn.bind(p)
    for (const [k, fn] of Object.entries(def.computed)) Object.defineProperty(p, k, { configurable: true, get: () => fn.call(p, p) })
    p.measureOffsets = () => {}; p.refreshPayDeadline = () => {}
    const render = new Function('Vue', compile(descriptor.template.content, { mode: 'function', prefixIdentifiers: true, isCustomElement: () => true }).code)(Vue)
    return { p, def, render: () => nodes(render(p, [])) }
  }
  const menu = page('menu')
  const load = async () => Object.assign(shop, await ctx.api.getMenu(shop.shopId))
  shop.load = load
  shop.refreshSession = async () => {}
  return { ctx, shop, cart, calls, notices, navigation, menu, load, setEnvelope: value => { currentEnvelope = value }, page, storage }
}
const selectedOption = (h, id) => h.menu.render().find(n => n.key === id && n.props?.onClick)
const addButton = h => h.menu.render().find(n => n.props?.class === 'sheet-btn' && textOf(n) === '加入购物车')
async function open(h) {
  await h.load()
  const picker = h.menu.render().find(n => typeof n.props?.class === 'string' && n.props.class.split(' ').includes('pick'))
  assert.ok(picker, 'producer menu has a visible entry')
  await picker.props.onClick()
}

async function quoteAndSubmit(h) {
  const quote = await h.cart.refreshPreview(h.shop.sessionNo)
  assert.ok(quote, 'actual cart refreshPreview accepted the controlled quote')
  const { p, render } = h.page('confirm')
  Object.assign(p, { checkoutReady: true, checkoutWho: h.cart.ownerIdentity, checkoutScope: h.cart.ownerScope })
  p.checkoutRecovery = createCheckoutRecovery({ scope: p.checkoutScope,
    storage: { get: k => h.storage.get(k) || null, set: (k, v) => h.storage.set(k, clone(v)) },
    create: h.ctx.api.orderCreate, query: async () => { throw Error('unexpected query') }, isCurrent: () => true })
  const submit = render().find(n => typeof n.props?.class === 'string' && n.props.class.includes('foot-btn'))
  assert.equal(submit.props.disabled, false)
  await submit.props.onClick()
  const preview = h.calls.find(c => c.url === '/mini/order/preview'), created = h.calls.find(c => c.url === '/mini/order/create')
  assert.ok(created, p.checkoutError)
  assert.deepEqual(created.body.items, preview.body.items)
  assert.equal(created.body.quoteProof, 'controlled-proof')
  assert.equal(created.header['Idempotency-Key'], preview.header['Idempotency-Key'])
  return created
}

test('CR02 producer envelope -> actual menu adapter -> template add -> cart -> M14 -> confirmation template M16', async (t) => {
  const h = harness(); await h.load()
  const picker = h.menu.render().find(n => n.props?.class === 'pick')
  assert.ok(picker, 'producer category must make its dish visible in the actual menu list')
  await picker.props.onClick()
  assert.equal(h.cart.items.length, 1)
  assert.equal(h.cart.items[0].skuId, fixture.data.dishes[0].defaultSkuId)
  const created = await quoteAndSubmit(h)
  assert.equal(created.body.items[0].skuId, fixture.data.dishes[0].skus[0].skuId)
  t.diagnostic(JSON.stringify({ producerSkuId: fixture.data.dishes[0].skus[0].skuId, cartSkuId: h.cart.items[0].skuId, previewItems: h.calls.find(c => c.url === '/mini/order/preview').body.items, createItems: created.body.items }))
})

test('CR02 multiple SKUs including one disabled require explicit enabled choice; SKU and spec price add once', async () => {
  const h = harness(withDish({ skus: [{ skuId: '30', name: '小份', status: 0, priceDelta: 0 }, { skuId: '31', name: '大份', status: 1, priceDelta: 300 }], defaultSkuId: null,
    specs: [{ specId: '40', specGroup: '加料', specValue: '鸡蛋', priceDelta: 200 }] }))
  await open(h); assert.equal(h.menu.p.curSku, null)
  await addButton(h).props.onClick(); assert.equal(h.cart.items.length, 0); assert.equal(h.notices.at(-1), '请选择规格')
  selectedOption(h, '30').props.onClick(); assert.equal(h.menu.p.curSku, null)
  selectedOption(h, '31').props.onClick(); selectedOption(h, '40').props.onClick()
  assert.equal(h.menu.p.computedPrice, 1500)
  await addButton(h).props.onClick()
  assert.equal(h.cart.items[0].unitPrice, 1500); assert.equal(h.cart.items[0].vipPrice, 1300)
  assert.equal(fmtFen(h.cart.items[0].unitPrice), '15.00')
  const created = await quoteAndSubmit(h)
  assert.deepEqual(created.body.items, [{ dishId: '10', skuId: '31', qty: 1, specIds: ['40'] }])
})

async function selectComboFromHome(h, skus) {
  const dish = { ...fixture.data.dishes[0], type: 2, price: 2000, vipPrice: 0, skus, defaultSkuId: null }
  h.shop.blocks = [{ blockId: 'COMBO-1', type: 'COMBO', title: '套餐推荐', itemsStatus: 'SUCCESS', items: [
    { itemId: 'COMBO-ITEM-1', dishId: dish.dishId, name: '双人套餐', price: 2000, soldOut: false }
  ] }]
  h.setEnvelope({ ...clone(fixture), data: { ...clone(fixture.data), dishes: [dish] } })

  const home = h.page('home')
  const card = home.render().find(node => typeof node.props?.class === 'string' && node.props.class.split(' ').includes('combo-card'))
  assert.ok(card, 'the actual COMBO card is present in the compiled home template')
  await card.props.onClick()
  assert.deepEqual(h.navigation, ['/pages/menu/index'])
  assert.equal(h.cart.items.length, 0, 'a recommendation click never picks a SKU or adds a cart line')

  const menu = h.page('menu')
  menu.def.onShow.call(menu.p)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(menu.p.curDish.dishId, dish.dishId)
  assert.equal(menu.p.specVisible, true, 'the actual menu selection sheet opens from the recommendation intent')
  assert.equal(menu.p.curSku, null, 'multiple SKUs never silently select the first option')
  return menu
}

test('CR02 home combo card routes multiple enabled SKUs through explicit menu choice, M14 quote and M16 create', async () => {
  const h = harness()
  const menu = await selectComboFromHome(h, [
    { skuId: '30', name: '小份', status: 1, priceDelta: 0 },
    { skuId: '31', name: '大份', status: 1, priceDelta: 500 }
  ])
  const large = menu.render().find(node => node.key === '31' && node.props?.onClick)
  assert.ok(large, 'the enabled second SKU is selectable in the real menu template')
  large.props.onClick()
  assert.equal(menu.p.curSku.skuId, '31')
  await menu.render().find(node => node.props?.class === 'sheet-btn' && textOf(node) === '加入购物车').props.onClick()
  assert.equal(h.cart.items[0].skuId, '31')
  assert.equal(h.cart.items[0].unitPrice, 2500)
  const created = await quoteAndSubmit(h)
  assert.deepEqual(created.body.items, [{ dishId: '10', skuId: '31', qty: 1, specIds: [] }])
  assert.equal(h.calls.find(call => call.url === '/mini/order/preview').body.items[0].skuId, '31')
})

test('CR02 home combo card keeps disabled first SKU unavailable while selectable second SKU reaches M16', async () => {
  const h = harness()
  const menu = await selectComboFromHome(h, [
    { skuId: '30', name: '小份', status: 0, priceDelta: 0 },
    { skuId: '31', name: '大份', status: 1, priceDelta: 500 }
  ])
  const disabled = menu.render().find(node => node.key === '30' && node.props?.onClick)
  disabled.props.onClick()
  assert.equal(menu.p.curSku, null, 'disabled first SKU cannot become the selected choice')
  const enabled = menu.render().find(node => node.key === '31' && node.props?.onClick)
  enabled.props.onClick()
  assert.equal(menu.p.curSku.skuId, '31')
  await menu.render().find(node => node.props?.class === 'sheet-btn' && textOf(node) === '加入购物车').props.onClick()
  assert.equal(h.cart.items[0].skuId, '31')
  const created = await quoteAndSubmit(h)
  assert.deepEqual(created.body.items, [{ dishId: '10', skuId: '31', qty: 1, specIds: [] }])
})

test('CR02 same SKU distinct specs stay separate; reordered or repeated specs do not double charge', async () => {
  const h = harness(withDish({ specs: [{ specId: '40', specGroup: '口味', specValue: '微辣', priceDelta: 100 }, { specId: '41', specGroup: '加料', specValue: '鸡蛋', priceDelta: 200 }] }))
  await open(h); const d = h.shop.dishes[0], [a, b] = d.specGroups.flatMap(g => g.items)
  selectedOption(h, '40').props.onClick(); await addButton(h).props.onClick()
  await h.menu.p.openSpec(d); selectedOption(h, '41').props.onClick(); await addButton(h).props.onClick()
  assert.equal(h.cart.items.length, 2); assert.equal(h.cart.items[0].skuId, h.cart.items[1].skuId)
  h.cart.add(d, d.skus[0], [b, a, a]); h.cart.add(d, d.skus[0], [a, b])
  assert.equal(h.cart.items.length, 3); assert.equal(h.cart.items[2].qty, 2); assert.equal(h.cart.items[2].unitPrice, 1300)
  await quoteAndSubmit(h)
})

for (const [name, patch] of [
  ['missing SKU', { skus: undefined, defaultSkuId: undefined }], ['empty SKU', { skus: [], defaultSkuId: null }],
  ['disabled sole SKU', { skus: [{ skuId: '30', name: '标准份', status: 0, priceDelta: 0 }], defaultSkuId: null }],
  ['foreign default', { defaultSkuId: '999' }], ['missing default', { defaultSkuId: undefined }],
  ['numeric identity', { skus: [{ skuId: 30, name: '标准份', status: 1, priceDelta: 0 }], defaultSkuId: '30' }],
  ['unsafe identity', { skus: [{ skuId: '9223372036854775808', name: '标准份', status: 1, priceDelta: 0 }], defaultSkuId: '9223372036854775808' }],
  ['fractional price', { skus: [{ skuId: '30', name: '标准份', status: 1, priceDelta: 0.1 }] }],
  ['missing price', { skus: [{ skuId: '30', name: '标准份', status: 1 }] }],
  ['invalid status', { skus: [{ skuId: '30', name: '标准份', status: '1', priceDelta: 0 }] }],
  ['duplicate identity', { skus: [{ skuId: '30', name: '标准份', status: 1, priceDelta: 0 }, { skuId: '30', name: '另一份', status: 1, priceDelta: 100 }], defaultSkuId: null }]
]) test('CR02 rejects ' + name + ' with visible recovery and no cart or order write', async () => {
  const h = harness(withDish(patch)); await open(h)
  assert.equal(h.cart.items.length, 0); assert.equal(addButton(h), undefined)
  const retry = h.menu.render().find(n => n.props?.class === 'sheet-btn' && textOf(n) === '重新读取菜单')
  assert.ok(retry); assert.match(h.menu.p.skuMessage, /规格/)
  await h.menu.p.confirmAdd(); await h.menu.p.quickAdd(h.shop.dishes[0]); assert.equal(h.cart.items.length, 0)
  assert.equal(h.calls.some(c => c.method === 'POST'), false)
  h.setEnvelope(clone(fixture)); await retry.props.onClick(); await h.menu.p.openSpec(h.shop.dishes[0])
  assert.equal(h.cart.items.length, 1)
})

test('CR02 cart rejects empty, cross-dish and disabled SKU, and uses canonical SKU price', async () => {
  const h = harness(); await h.load(); await h.cart.prepareSubject(h.shop)
  const d = h.shop.dishes[0]
  for (const sku of [null, { skuId: '999', status: 1, deltaPrice: 0 }]) assert.throws(() => h.cart.add(d, sku), /请选择可用规格/)
  assert.throws(() => h.cart.add({ ...d, skus: [{ ...d.skus[0], status: 0 }] }, d.skus[0]), /请选择可用规格/)
  assert.equal(h.cart.items.length, 0)
  h.cart.add(d, { ...d.skus[0], deltaPrice: 99999 }); assert.equal(h.cart.items[0].unitPrice, 1000)
})

for (const [name, extra, expectedVip] of [
  ['member price', {}, 1100], ['zero member price', { vipPrice: 0 }, 300], ['combo excludes member price', { type: 2 }, null]
]) test('CR02 sole default SKU quick add keeps integer cents and ' + name, async () => {
  const h = harness(withDish({ ...extra, skus: [{ skuId: '30', name: '标准份', status: 1, priceDelta: 300 }] }))
  await open(h)
  assert.equal(h.cart.items[0].skuId, '30'); assert.equal(h.cart.items[0].unitPrice, 1300); assert.equal(h.cart.items[0].vipPrice, expectedVip)
  assert.equal(h.menu.p.specVisible, false)
})

test('CR02 two enabled SKUs remain unselected and same-priced IDs remain separate', async () => {
  const h = harness(withDish({ skus: [{ skuId: '30', name: '规格甲', status: 1, priceDelta: 0 }, { skuId: '31', name: '规格乙', status: 1, priceDelta: 0 }], defaultSkuId: null }))
  await open(h); assert.equal(h.menu.p.curSku, null)
  selectedOption(h, '31').props.onClick(); await addButton(h).props.onClick()
  await h.menu.p.openSpec(h.shop.dishes[0]); assert.equal(h.menu.p.curSku, null)
  selectedOption(h, '30').props.onClick(); await addButton(h).props.onClick()
  assert.equal(h.cart.items.length, 2); assert.deepEqual(Array.from(h.cart.items, i => i.skuId), ['31', '30'])
  await quoteAndSubmit(h)
})

test('CR02 sold-out dish has no cart write', async () => {
  const h = harness(withDish({ soldOut: true })); await open(h)
  assert.equal(h.cart.items.length, 0); assert.equal(h.menu.p.specVisible, false); assert.equal(h.notices.at(-1), '该菜品已售罄')
})
