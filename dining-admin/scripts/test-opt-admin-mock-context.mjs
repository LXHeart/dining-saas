import test from 'node:test'
import assert from 'node:assert/strict'
import vm from 'node:vm'
import * as Vue from 'vue'
import { createPinia, setActivePinia, defineStore } from 'pinia'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as mock from '../src/mock/index.js'
import { money } from '../src/utils/format.js'
import { harness, read, strip } from './qa-admin-r1-harness.mjs'

globalThis.Document = class Document {}
globalThis.ShadowRoot = class ShadowRoot {}

// Actual Mock adapter -> Pinia shopContext -> App gate/selector -> report SFC.
// Only DOM hosting, layout shell and UI primitive are replaced. Browser evidence
// separately covers the real router, role switcher, buttons and layout.
const settle = async () => { for (let i = 0; i < 50; i++) { await Promise.resolve(); await Vue.nextTick() } }
function node(type, text = '') { return { type, text, children: [], props: {}, parent: null, tagName: type.toUpperCase(),
  get options() { return this.children.filter(child => child.type === 'option') }, getRootNode: () => ({ activeElement: null }), addEventListener() {}, removeEventListener() {} } }
const renderer = Vue.createRenderer({
  createElement: tag => node(tag), createText: text => node('#text', text), createComment: text => node('#comment', text),
  setText: (n, t) => { n.text = t }, setElementText: (n, t) => { n.text = t; n.children = [] },
  parentNode: n => n.parent, nextSibling: n => n.parent?.children[n.parent.children.indexOf(n) + 1] || null,
  patchProp: (n, k, old, value) => { n.props[k] = value; if (k === 'value') n.value = value },
  insert(n, p, anchor) { if (n.parent) n.parent.children.splice(n.parent.children.indexOf(n), 1); n.parent = p; const i = anchor ? p.children.indexOf(anchor) : -1; i < 0 ? p.children.push(n) : p.children.splice(i, 0, n) },
  remove(n) { if (n.parent) { n.parent.children.splice(n.parent.children.indexOf(n), 1); n.parent = null } },
})
const text = n => n.type === '#comment' ? '' : n.text + n.children.map(text).join('')
const nodes = n => [n, ...n.children.flatMap(nodes)]
function compiled(file, deps) {
  const code = compileScript(parse(read(file)).descriptor, { id: file, inlineTemplate: true }).content
    .replace(/import\s+\{([^}]+)\}\s+from\s+["']vue["'];?/g, (_, names) => `const {${names.replace(/\bas\b/g, ':')}}=Vue;`)
    .replace(/^import\s.*from\s+['"][^'"]+['"];?\s*$/gm, '').replace('export default', 'return')
  return new Function('Vue', ...Object.keys(deps), code)(Vue, ...Object.values(deps))
}
async function mount() {
  const pinia = createPinia(); setActivePinia(pinia)
  const calls = [], behavior = { failReport: false }
  const transportMock = { ...mock, delay: async () => {}, memberReport(params) {
    calls.push({ ...params }); if (behavior.failReport) throw Error('演示报表暂不可用，请重试')
    return mock.memberReport(params)
  } }
  const h = harness({ ...Vue, defineStore, mock: transportMock, Intl, structuredClone })
  vm.runInContext(strip(read('src/api/index.js')).replaceAll('VITE_USE_MOCK:"false"', 'VITE_USE_MOCK:"true"') + '\nglobalThis.adapter={api,setToken,requireShopContext};', h.ctx)
  vm.runInContext(strip(read('src/stores/shopContext.js')) + '\nglobalThis.useShops=useShopContextStore;', h.ctx)
  vm.runInContext(strip(read('src/composables/useContextLifetime.js')) + '\nglobalThis.lifetime=useContextLifetime;', h.ctx)
  const shops = h.ctx.useShops(pinia)
  const route = Vue.reactive({ name: 'report-member', params: {}, query: {}, meta: { shopContext: 'AGGREGATE' } })
  const router = { async push(next) { route.query = next.query; await settle() } }
  const empty = Vue.defineComponent({ render: () => null })
  const UiButton = Vue.defineComponent({ inheritAttrs: false, setup: (_, ctx) => () => Vue.h('button', ctx.attrs, ctx.slots.default?.()) })
  const deps = { useRoute: () => route, useRouter: () => router, useShopContextStore: () => shops, useContextLifetime: h.ctx.lifetime, api: h.ctx.adapter.api, money, UiButton, ConfirmSheet: empty }
  const Report = compiled('src/pages/report/MemberReportPage.vue', deps)
  const ShopContextBar = compiled('src/components/ShopContextBar.vue', deps)
  const App = compiled('src/App.vue', { ...deps, ShopContextBar, OpeningOrigin: empty, UiToastHost: empty,
    AppShell: Vue.defineComponent({ setup: (_, ctx) => () => ctx.slots.default?.() }),
    useUiStore: () => ({}), document: { documentElement: { classList: { toggle() {} } } },
  })
  const root = node('root'), app = renderer.createApp(App)
  app.use(pinia); app.component('RouterView', Report); app.mount(root); await settle()
  return { ...h.ctx.adapter, shops, calls, behavior, route, root, stop: () => app.unmount(), text: () => text(root),
    async select(value) { const select = nodes(root).find(n => n.type === 'select' && n.props['aria-label'] === '选择门店'); assert.ok(select); assert.equal(!!select.props.disabled, false); await select.props.onChange({ target: { value } }); await settle() },
    async click(label) { const button = nodes(root).find(n => n.type === 'button' && text(n) === label); assert.ok(button, label); assert.ok(!button.props.disabled); await button.props.onClick(); await settle() },
  }
}

test('OPT06 Mock normal options and explicit picker mount the actual report through App gate', async () => {
  const h = await mount()
  try {
    assert.equal(h.shops.optionsState, 'READY'); assert.equal(h.shops.selection.mode, 'UNSELECTED')
    assert.equal(h.calls.length, 0); assert.match(h.text(), /请先选择具体门店/)
    await h.select(mock.shop.id)
    assert.equal(h.shops.canReadAggregate, true); assert.equal(h.calls.length, 1); assert.equal(h.calls[0].shopId, mock.shop.id)
    assert.match(h.text(), /演示会员小林.*¥128.00/); assert.match(h.text(), /演示会员小周.*¥60.00/)
    assert.match(h.text(), /第 1 页 · 共 2 位会员/)
    const identity = await h.api.auth.login('demo', 'demo', 'demo'), me = await h.api.auth.me()
    assert.equal(String(identity.merchantId), h.shops.tenantId); assert.equal(String(me.merchantId), h.shops.tenantId)
    assert.equal(String(identity.userId), h.shops.actorId); assert.equal(identity.shopScope.mode, h.shops.scopeMode)
    assert.equal(mock.shop.merchantId, h.shops.tenantId); assert.equal(h.shops.options[0].lifecycle, 'OPENED')
    await h.select('ALL_AUTHORIZED')
    assert.equal(Object.hasOwn(h.calls.at(-1), 'shopId'), false); assert.match(h.text(), /全部授权门店/)
    assert.match(h.text(), /共 2 位会员/)
  } finally { h.stop() }
})

test('OPT06 actual report reacts to sort, date empty, page and failed read retry', async () => {
  const h = await mount()
  try {
    await h.select(mock.shop.id)
    h.route.query = { orderBy: 'orderCount', scope: mock.shop.id, page: '1' }; await settle()
    assert.ok(h.text().indexOf('演示会员小周') < h.text().indexOf('演示会员小林'))
    const paged = await h.api.report.member({ orderBy: 'orderCount', page: 2, pageSize: 1 })
    assert.equal(paged.total, 2); assert.equal(paged.records[0].memberId, '1001')
    h.route.query = { dateStart: '2000-01-01', dateEnd: '2000-01-02', scope: mock.shop.id, page: '1' }; await settle()
    assert.match(h.text(), /当前范围和日期没有符合条件的消费记录/); assert.doesNotMatch(h.text(), /演示会员小林/)
    h.route.query = { scope: mock.shop.id, page: '2' }; await settle()
    assert.match(h.text(), /第 2 页 · 共 2 位会员/); await h.click('上一页')
    assert.match(h.text(), /第 1 页 · 共 2 位会员/)
    h.behavior.failReport = true; h.route.query = { orderBy: 'lastConsumedAt' }; await settle()
    assert.match(h.text(), /演示报表暂不可用/); assert.doesNotMatch(h.text(), /演示会员小林/)
    h.behavior.failReport = false; await h.click('重试'); assert.match(h.text(), /演示会员小林/)
  } finally { h.stop() }
})

test('OPT06 Mock reads cannot manufacture a shop before selection or after identity/scope loss', async () => {
  const h = await mount()
  try {
    await assert.rejects(h.api.report.member({}), e => e.code === 4090)
    await h.select(mock.shop.id)
    const count = h.calls.length
    h.setToken('replacement'); await settle()
    await assert.rejects(h.api.report.member({}), e => e.code === 4090)
    assert.equal(h.calls.length, count); assert.doesNotMatch(h.text(), /演示会员小林/)
    await h.shops.initialize({ merchantId: 'demo', userId: 2, shopScope: { mode: 'NONE' } }); await settle()
    assert.equal(h.shops.canReadAggregate, false); assert.match(h.text(), /未分配可访问门店/)
    await assert.rejects(h.api.report.member({}), e => e.code === 4090)
    assert.equal(h.calls.length, count)
  } finally { h.stop() }
})
