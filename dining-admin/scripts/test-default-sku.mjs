import fs from 'node:fs'
import vm from 'node:vm'
import test from 'node:test'
import assert from 'node:assert/strict'
import * as Vue from 'vue'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as validation from '../src/utils/defaultSku.js'
import { money } from '../src/utils/format.js'

const tick = async () => { await Vue.nextTick(); await new Promise(resolve => setImmediate(resolve)); await Vue.nextTick() }
const scope = { tenantId: '9', actorId: '11', shopId: '1001', shopName: '本店', environment: 'http://local.test/' }
const detail = (context = scope, configured = false) => ({ dish: { id: '9007199254740993', merchantId: context.tenantId, shopId: context.shopId, name: '真实菜品', type: 1, price: 0 }, specs: [], skus: configured ? [{ id: '9007199254741001', merchantId: context.tenantId, dishId: '9007199254740993', specSignature: '', skuCode: null, priceDelta: 0, status: 1 }] : [] })
const result = (context = scope) => ({ dishId: '9007199254740993', shopId: context.shopId, skuId: '9007199254741001', specSignature: '', skuCode: null, priceDelta: 0, status: 1, created: true })
const source = fs.readFileSync(new URL('../src/pages/dish/DefaultSkuPanel.vue', import.meta.url), 'utf8')
const descriptor = parse(source.replace('defineExpose({ open })', 'defineExpose({ open, close, refresh, submit, visible, target, detail, view, loading, busy, unknown, checked, error, message, committed, canSubmit, price })')).descriptor
const compiled = compileScript(descriptor, { id: 'default-sku-test', inlineTemplate: true }).content
  .replace(/import\s*{([^}]+)}\s*from\s*['"]vue['"]/g, (_, names) => `const {${names.replace(/\bas\b/g, ':')}} = Vue`)
  .replace(/^import .*$/gm, '').replace('export default', 'globalThis.Component =')
let serial = 20
function harness(t) {
  const context = { ...scope, tenantId: String(++serial), epoch: 1 }, requests = [], listeners = new Set()
  const shops = Vue.reactive({ epoch: 1, identityVersion: 1 }), perm = Vue.reactive({ allowed: true, can() { return this.allowed } })
  const call = (method, id) => new Promise((resolve, reject) => requests.push({ method, id, resolve, reject }))
  const button = { props: ['disabled', 'loading'], emits: ['click'], setup: (props, { slots, emit }) => () => Vue.h('button', { disabled: props.disabled || props.loading, onClick: () => { if (!props.disabled && !props.loading) emit('click') } }, slots.default?.()) }
  const drawer = { props: ['modelValue'], setup: (props, { slots }) => () => props.modelValue ? Vue.h('section', { role: 'dialog' }, [slots.default?.(), slots.footer?.()]) : null }
  const ctx = { Vue, ...Vue, ...validation, URL, money, UiButton: button, UiDrawer: drawer, API_BASE: '/', PERM: { PRICE_EDIT: 'dish:price:edit' },
    api: { dish: { detail: id => call('GET', id), ensureDefaultSku: id => call('PUT', id) } },
    usePermissionStore: () => perm, useShopContextStore: () => shops, requireShopContext: () => ({ ...context }), isCurrentContext: v => v.epoch === context.epoch,
    onIdentityChange: f => { listeners.add(f); return () => listeners.delete(f) }, window: { location: { origin: 'http://local.test' } } }
  vm.createContext(ctx); vm.runInContext(compiled, ctx)
  const make = (type, text = '') => ({ type, text, props: {}, children: [], parent: null })
  const renderer = Vue.createRenderer({ createElement: make, createText: text => make('#text', text), createComment: text => make('#comment', text), setText: (n, s) => n.text = s, setElementText: (n, s) => { n.text = s; n.children = [] }, patchProp: (n, k, o, v) => n.props[k] = v, parentNode: n => n.parent, nextSibling: n => n.parent?.children[n.parent.children.indexOf(n) + 1] ?? null,
    insert: (n, p, a) => { if (n.parent) n.parent.children.splice(n.parent.children.indexOf(n), 1); const i = a ? p.children.indexOf(a) : -1; if (i < 0) p.children.push(n); else p.children.splice(i, 0, n); n.parent = p }, remove: n => { if (n.parent) n.parent.children.splice(n.parent.children.indexOf(n), 1); n.parent = null } })
  const root = make('root'); let page
  const app = renderer.createApp({ setup: () => () => Vue.h(ctx.Component, { ref: v => page = v }) }); app.mount(root); t.after(() => app.unmount())
  const nodes = (predicate, node = root) => [...(predicate(node) ? [node] : []), ...node.children.flatMap(child => nodes(predicate, child))]
  const text = n => n.text + n.children.map(text).join('')
  return { get page() { return page }, requests, context, shops, perm, nodes, text, last: method => requests.filter(r => r.method === method).at(-1),
    changeShop() { context.epoch++; context.shopId = '1002'; shops.epoch++ }, changeIdentity() { context.epoch++; listeners.forEach(f => f()) },
    async open(configured = false) { const task = page.open({ id: '9007199254740993', name: '真实菜品' }); this.last('GET').resolve(detail(context, configured)); await task; await tick() } }
}

test('detail validates real parents and never interprets malformed data as no SKU', () => {
  assert.equal(validation.defaultSkuView(detail(), scope, '9007199254740993').state, 'MISSING')
  assert.equal(validation.defaultSkuView(detail(scope, true), scope, '9007199254740993').state, 'CONFIGURED')
  for (const change of [v => v.dish.id = 9007199254740993, v => v.dish.shopId = '2', v => v.dish.merchantId = '10', v => v.skus = null, v => v.specs = null, v => v.skus[0].merchantId = '10']) {
    const value = detail(scope, true); change(value); assert.throws(() => validation.defaultSkuView(value, scope, '9007199254740993'))
  }
  for (const change of [v => v.dish.type = 2, v => v.skus[0].status = 0, v => v.skus[0].specSignature = ' ', v => v.skus[0].priceDelta = 1, v => v.specs.push({ id: '2', merchantId: '9', dishId: '9007199254740993', status: 1 })]) {
    const value = detail(scope, true); change(value); assert.equal(validation.defaultSkuView(value, scope, '9007199254740993').state, 'UNSUPPORTED')
  }
})
test('response requires exact target, string IDs and integer fixed values', () => {
  assert.equal(validation.validateDefaultSkuResult(result(), scope, '9007199254740993').created, true)
  for (const change of [v => v.dishId = '3', v => v.shopId = '2', v => v.skuId = 123, v => v.priceDelta = '0', v => v.status = 0, v => v.created = 'true', v => v.replayed = true, v => delete v.skuCode]) {
    const value = result(); change(value); assert.throws(() => validation.validateDefaultSkuResult(value, scope, '9007199254740993'))
  }
})
test('actual button binds submit once; confirmed response reloads real detail and keeps zero price', async t => {
  const h = harness(t); await h.open(); assert.equal(h.page.price, '¥0.00')
  const button = h.nodes(n => n.type === 'button' && h.text(n) === '配置标准份')[0]; assert.ok(button); button.props.onClick(); await tick()
  await h.page.submit(); assert.equal(h.requests.filter(r => r.method === 'PUT').length, 1); assert.equal(h.page.message, '')
  h.last('PUT').resolve(result(h.context)); await tick(); h.last('GET').resolve(detail(h.context, true)); await tick()
  assert.equal(h.page.view.state, 'CONFIGURED'); assert.equal(h.page.unknown, false); assert.match(h.page.message, /已提交/)
})
test('cancel and existing or unsupported configuration cannot send PUT', async t => {
  const h = harness(t); await h.open(); h.page.close(); await h.page.submit(); assert.equal(h.last('PUT'), undefined)
  await h.open(true); await h.page.submit(); assert.equal(h.last('PUT'), undefined)
  const read = h.page.refresh(); const value = detail(h.context, true); value.skus[0].specSignature = 'size=small'; h.last('GET').resolve(value); await read; await h.page.submit(); assert.equal(h.last('PUT'), undefined)
})
test('unknown outcome only GETs and never calls an observed row original request success', async t => {
  const h = harness(t); await h.open(); const sending = h.page.submit(); h.last('PUT').reject(new Error('network timeout')); await sending
  assert.equal(h.page.unknown, true); assert.equal(h.page.canSubmit, false); const checking = h.page.refresh(); h.last('GET').resolve(detail(h.context, true)); await checking
  assert.equal(h.page.unknown, true); assert.equal(h.page.committed, null); assert.equal(h.page.message, ''); assert.equal(h.requests.filter(r => r.method === 'PUT').length, 1)
  assert.match(h.text(h.nodes(n => n.props.role === 'dialog')[0]), /上次请求结果未确认/)
})
test('unknown with no current row requires new explicit click after read and keeps same target', async t => {
  const h = harness(t); await h.open(); const sending = h.page.submit(); h.last('PUT').reject(new Error('timeout')); await sending
  const check = h.page.refresh(); h.last('GET').resolve(detail(h.context)); await check; assert.equal(h.requests.filter(r => r.method === 'PUT').length, 1); assert.equal(h.page.canSubmit, true)
  const again = h.page.submit(); assert.equal(h.last('PUT').id, '9007199254740993'); h.last('PUT').resolve(result(h.context)); await tick(); h.last('GET').resolve(detail(h.context, true)); await again
  assert.equal(h.requests.filter(r => r.method === 'PUT').length, 2)
})
test('closing an in-flight write and reopening retains uncertainty without auto-submit', async t => {
  const h = harness(t); await h.open(); const sending = h.page.submit(), request = h.last('PUT'); h.page.close(); await h.open(); assert.equal(h.page.unknown, true)
  request.reject(new Error('timeout')); await sending; assert.equal(h.requests.filter(r => r.method === 'PUT').length, 1); assert.equal(h.page.unknown, true); assert.equal(h.page.message, '')
})
test('late read cannot cross close/reopen, selected shop, identity or permission', async t => {
  for (const kind of ['reopen', 'shop', 'identity', 'permission']) {
    const h = harness(t); const first = h.page.open({ id: '9007199254740993', name: '旧名字' }), req = h.last('GET'), old = { ...h.context }
    if (kind === 'reopen') await h.open(true); else if (kind === 'shop') h.changeShop(); else if (kind === 'identity') h.changeIdentity(); else h.perm.allowed = false
    req.resolve(detail(old)); await first; await tick(); assert.equal(h.page.visible, kind === 'reopen'); assert.equal(h.last('PUT'), undefined)
    if (kind === 'reopen') assert.equal(h.page.view.state, 'CONFIGURED')
  }
})
test('late write success cannot reopen or contaminate a new shop', async t => {
  const h = harness(t); await h.open(); const old = { ...h.context }, sending = h.page.submit(), req = h.last('PUT'); h.changeShop(); req.resolve(result(old)); await sending
  assert.equal(h.page.visible, false); assert.equal(h.page.detail, null); assert.equal(h.page.message, '')
})
test('success plus refresh failure keeps committed result; denied configuration reads again', async t => {
  const h = harness(t); await h.open(); const sending = h.page.submit(); h.last('PUT').resolve(result(h.context)); await tick(); h.last('GET').reject(new Error('read failed')); await sending
  assert.ok(h.page.committed); assert.equal(h.page.unknown, false); assert.match(h.page.error, /已提交.*刷新失败/)
  h.page.close(); await h.open(); const denied = h.page.submit(); h.last('PUT').reject(Object.assign(new Error('generic quota'), { code: 3013 })); await tick(); h.last('GET').resolve(detail(h.context, true)); await denied
  assert.equal(h.page.unknown, false); assert.match(h.page.error, /当前配置不适用/); assert.equal(h.page.view.state, 'CONFIGURED')
})
test('broken response remains unknown and failed GET cannot enable a write', async t => {
  const h = harness(t); await h.open(); const sending = h.page.submit(); h.last('PUT').resolve({ ...result(h.context), shopId: 'other' }); await sending
  assert.equal(h.page.unknown, true); const checking = h.page.refresh(); h.last('GET').resolve({ dish: detail(h.context).dish, specs: [], skus: null }); await checking
  assert.equal(h.page.view, null); assert.equal(h.page.canSubmit, false); assert.match(h.page.error, /读取失败/)
})
test('older completion cannot clear a later local UNKNOWN marker', () => {
  const context = { ...scope, actorId: '999' }, first = validation.markDefaultSkuUnknown(context, '42'), second = validation.markDefaultSkuUnknown(context, '42')
  validation.clearDefaultSkuUnknown(context, '42', first); assert.equal(validation.readDefaultSkuUnknown(context, '42'), second)
  assert.equal(validation.readDefaultSkuUnknown({ ...context, shopId: '1002' }, '42'), null)
  validation.clearDefaultSkuUnknown(context, '42', second); assert.equal(validation.readDefaultSkuUnknown(context, '42'), null)
})
