import test from 'node:test'
import assert from 'node:assert/strict'
import vm from 'node:vm'
import * as Vue from 'vue'
import { parse, compileScript } from '@vue/compiler-sfc'
import { renderToString } from '@vue/server-renderer'
import { apiHarness, read, strip, tick, plain } from './qa-admin-r1-harness.mjs'

const ticket = () => ({ id: '41', shopId: 'qa-shop', orderId: '91', status: 0, tableNoSnapshot: 'A01',
  createdAt: '2026-12-04T12:00:00', customerRemark: '少盐\n不要香菜', cancelRemark: '重复推票' })
const items = () => [
  { id: '51', dishName: '牛肉面', qty: 2, refundedQty: 1, status: 0, specSnapshotJson: JSON.stringify([{ kind: 'SKU', id: '61', group: '规格', value: '大份' }, { id: '71', group: '辣度', value: '微辣' }]) },
  { id: '52', dishName: '牛肉面', qty: 1, status: 2, specSnapshotJson: JSON.stringify([{ kind: 'SKU', id: '62', group: '规格', value: '小份' }]) },
]
function card(h, t = ticket(), rows = items()) { return vm.runInContext('kitchenCard', h.ctx)(t, rows) }
const componentSource = compileScript(parse(read('src/pages/kitchen/KdsOrderCard.vue')).descriptor, { id: 'biz-kds', inlineTemplate: true }).content
  .replace(/import\s*{([^}]+)}\s*from\s*['"]vue['"]/g, (_, names) => `const {${names.replace(/\bas\b/g, ':')}} = Vue`)
  .replace(/^import .*$/gm, '').replace('export default', 'globalThis.Component =')
async function render(order) {
  const ctx = vm.createContext({ Vue, UiButton: { setup: (_, { slots }) => () => Vue.h('button', slots.default?.()) },
    UiTag: { setup: (_, { slots }) => () => Vue.h('span', slots.default?.()) }, UiBadge: { render: () => null }, Check: { render: () => null } })
  vm.runInContext(componentSource, ctx)
  return renderToString(Vue.createSSRApp(ctx.Component, { order }))
}

test('BIZ KDS actual adapter retains different SKU text, selected options, quantities and customer remark', () => {
  const h = apiHarness(), value = card(h)
  assert.equal(value.remark, '少盐\n不要香菜')
  assert.equal(value.items[0].spec, '规格：大份 · 辣度：微辣')
  assert.equal(value.items[1].spec, '规格：小份')
  assert.equal(value.items[0].qty, 1)
  assert.equal(value.items[1].done, true)
  assert(value.items.every(item => !item.specMissing))
  assert(!JSON.stringify(value).includes('重复推票'))
})

test('BIZ KDS missing or corrupt history stays visibly unknown without borrowing current or parent specs', async () => {
  const h = apiHarness()
  for (const input of [undefined, null, '', '[]', '{bad', '{"辣度":"中辣"}', '[{"value":{}}]', '[null]', '"大份"']) {
    const value = card(h, ticket(), [{ id: '51', dishName: '套餐子菜', qty: 1, fromCombo: 1, specSnapshotJson: input }])
    assert.equal(value.items[0].spec, '')
    assert.equal(value.items[0].specMissing, true)
    assert.match(await render(value), /规格未记录，请核对原单/)
  }
  const partial = card(h, ticket(), [{ id: '51', dishName: '旧菜品', qty: 1, specSnapshotJson: '[{"group":"辣度","value":"微辣"},{"value":2}]' }])
  assert.equal(partial.items[0].spec, '辣度：微辣')
  assert.equal(partial.items[0].specMissing, true)
  assert.equal(h.requests.length, 0)
})

test('BIZ KDS real Vue card renders both variants and escapes preparation text instead of executing HTML', async () => {
  const h = apiHarness(), t = ticket(), rows = items()
  t.customerRemark = '<img src=x onerror=alert(1)>不要香菜'
  rows[0].specSnapshotJson = '[{"value":"<script>alert(1)</script>"}]'
  const html = await render(card(h, t, rows))
  assert.match(html, /规格：小份/)
  assert.match(html, /&lt;img src=x onerror=alert\(1\)&gt;不要香菜/)
  assert.match(html, /&lt;script&gt;alert\(1\)&lt;\/script&gt;/)
  assert(!html.includes('<img ') && !html.includes('<script>') && !html.includes('[object Object]'))
  assert.equal((html.match(/牛肉面/g) || []).length, 2)
})

test('BIZ KDS K01 and compensation both consume actual HTTP adapter details', async () => {
  const h = apiHarness()
  for (const method of ['orders', 'compensate']) {
    const before = h.requests.length, task = h.api.kitchen[method]()
    h.requests[before].reply([ticket()]); await tick()
    assert.equal(h.requests[before + 1].url, '/admin/kitchen/order/41/items')
    h.requests[before + 1].reply(items())
    const rows = await task
    assert.deepEqual(plain(rows[0]), plain(card(h)))
    assert.match(await render(rows[0]), /辣度：微辣/)
  }
})

test('BIZ KDS actual board refresh, notification synchronization and original snapshot use the same values', async t => {
  let synchronize, replace
  const h = apiHarness({
    createKitchenStorage: () => ({ board: async () => null, saveBoard: async () => {} }), kitchenScope: () => 'scope',
    createKitchenQueue: options => { replace = options.onResolved; return { load: async () => {}, drain: async () => {}, stop() {} } },
    createKitchenConnection: options => { synchronize = options.synchronize; return { start() {}, stop() {} } },
    setInterval: () => 1, clearInterval() {},
    fetch: async url => ({ status: 200, ok: true, json: async () => ({ code: 0,
      data: url.includes('/items') ? items() : url.includes('/compensate') ? [] : [ticket()] }) }),
  })
  vm.runInContext(strip(read('src/composables/useKitchenBoard.js')) + '\nglobalThis.board=useKitchenBoard({active:()=>true,onNotice(){},onRevoked(){}})', h.ctx)
  t.after(() => h.ctx.board.stop())
  await h.ctx.board.initialize()
  const initial = plain(h.ctx.board.orders.value[0])
  await synchronize()
  assert.deepEqual(plain(h.ctx.board.orders.value[0]), initial)
  await replace({}, { ticket: ticket(), items: items() }, '已核对')
  assert.deepEqual(plain(h.ctx.board.orders.value[0]), initial)
  assert.match(await render(h.ctx.board.orders.value[0]), /少盐\n不要香菜/)
})

test('BIZ KDS absent customer remark never falls back to cancellation remark and refunded rows remain excluded', () => {
  const h = apiHarness(), t = ticket(), rows = items()
  delete t.customerRemark; rows[0].refundedQty = 2
  const value = card(h, t, rows)
  assert.equal(value.remark, '')
  assert.equal(value.items.length, 1)
  assert.equal(value.items[0].id, '52')
})
