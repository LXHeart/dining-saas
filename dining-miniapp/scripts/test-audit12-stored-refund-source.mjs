import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import * as Vue from 'vue'
import { parse } from '@vue/compiler-sfc'
import { compile } from '@vue/compiler-dom'

const sourceRoot = process.env.AD011_SOURCE_ROOT || fileURLToPath(new URL('../src/', import.meta.url))
const flows = await import(pathToFileURL(path.join(sourceRoot, 'common/asset-flow.mjs')))
const capture = JSON.parse(fs.readFileSync(new URL('./fixtures/audit12-stored-refund-source.json', import.meta.url), 'utf8'))
const read = name => fs.readFileSync(path.join(sourceRoot, name), 'utf8')
const strip = source => source.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const clone = value => JSON.parse(JSON.stringify(value))
const flush = async () => { await new Promise(resolve => setImmediate(resolve)); await Vue.nextTick() }
const descriptor = parse(read('components/asset-flow-list.vue')).descriptor
const render = new Function('Vue', compile(descriptor.template.content, { mode: 'function', prefixIdentifiers: true, isCustomElement: () => true }).code)(Vue)
// Vue lifecycle, reactive props/watchers and compiled real template; host has no browser/native rendering.
const renderer = Vue.createRenderer({
  createElement: type => ({ type, props: {}, children: [], parent: null }),
  createText: text => ({ type: '#text', text, children: [], parent: null }),
  createComment: text => ({ type: '#comment', text, children: [], parent: null }),
  setText: (node, text) => { node.text = text },
  setElementText: (node, text) => { node.children = [{ type: '#text', text, children: [], parent: node }] },
  patchProp: (node, key, previous, value) => { node.props[key] = value },
  insert(node, parent, anchor = null) {
    if (node.parent) { const index = node.parent.children.indexOf(node); if (index >= 0) node.parent.children.splice(index, 1) }
    const index = anchor ? parent.children.indexOf(anchor) : -1
    parent.children.splice(index < 0 ? parent.children.length : index, 0, node); node.parent = parent
  },
  remove(node) { const index = node.parent?.children.indexOf(node); if (index >= 0) node.parent.children.splice(index, 1); node.parent = null },
  parentNode: node => node.parent,
  nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1] || null
})
const nodes = node => [node, ...node.children.flatMap(nodes)]
const text = node => node.type === '#comment' ? '' : (node.text || '') + node.children.map(text).join('')
function harness(t, reply = capture.debitSource) {
  let who = { token: 'A', epoch: 1 }, verified = { version: 1 }, sourceReply = clone(reply), failure = null, held = null, resolveHeld
  const requests = [], navigation = [], identityListeners = [], memberListeners = []
  const shop = Vue.reactive({ shopId: '1001', shopEpoch: 0 }), props = Vue.reactive({ kind: 'PRINCIPAL', active: true })
  const sourceFlow = reply.detail?.flow || capture.debitSource.detail.flow
  const row = { ...clone(sourceFlow), kind: 'PRINCIPAL', bizType: 3, bizNo: reply.businessNo, unit: 'FEN', remark: '储值本金变动',
    source: { type: 'NONE', businessNo: null, orderNo: null, canOpen: false, reason: '读取来源', detail: null } }
  const ctx = vm.createContext({ ...flows, USE_MOCK: false, useShopStore() {}, mapStores: () => ({ shopStore() { return shop } }),
    captureMiniIdentity: () => who, currentCustomerIdentity: () => verified,
    onMiniIdentityChange: fn => { identityListeners.push(fn); return () => identityListeners.splice(identityListeners.indexOf(fn), 1) },
    onCustomerIdentityChange: fn => { memberListeners.push(fn); return () => memberListeners.splice(memberListeners.indexOf(fn), 1) },
    uni: { navigateTo: value => navigation.push(value.url) },
    get: async (url, params, options) => {
      requests.push({ url, params: clone(params), options: clone(options) })
      if (url.endsWith('/source')) {
        if (held) return held
        if (failure) throw failure
        return clone(sourceReply)
      }
      return { page: 1, pageSize: 20, total: 1, snapshotMaxId: row.flowId, nextCursor: row.flowId, hasMore: false,
        records: [{ ...clone(row), kind: params.kind, unit: ['PRINCIPAL', 'GIFT'].includes(params.kind) ? 'FEN' : params.kind }] }
    }
  })
  vm.runInContext(strip(read('api/mini.js')) + ';globalThis.api={getAssetFlows,getAssetFlowSource}', ctx)
  vm.runInContext(strip(descriptor.script.content).replace('export default', 'globalThis.definition='), ctx)
  const component = { ...ctx.definition, render }, root = { type: 'root', children: [] }
  let p
  const app = renderer.createApp({ render: () => Vue.h(component, { ...props, ref: value => { p = value } }) })
  app.mount(root); t.after(() => app.unmount())
  return { get p() { return p }, root, requests, navigation, props, shop, row,
    ready: flush, captions: () => text(root),
    button: label => nodes(root).find(node => node.type === 'button' && text(node) === label),
    reply(value) { sourceReply = clone(value); failure = null }, fail(value) { failure = value },
    hold() { held = new Promise(resolve => { resolveHeld = resolve }) },
    release(value) { resolveHeld(clone(value)); held = null },
    identity() { who = { token: 'B', epoch: who.epoch + 1 }; identityListeners.forEach(fn => fn()) },
    member() { verified = { version: verified.version + 1 }; memberListeners.forEach(fn => fn()) }
  }
}
async function open(h) { await h.ready(); await h.button('查看来源说明').props.onClick(); await flush() }
for (const [name, effect, amount] of [['debitSource', '受理退款，已扣除账户本金', '-¥3.00'], ['restoredSource', '该退款分段关闭，本金已恢复到账户', '+¥2.00']]) {
  test(`AD011 first real captured ${name} passes actual adapter and mounted source component`, async t => {
    const h = harness(t, capture[name]); await open(h)
    assert.equal(h.p.sourceError, '')
    const detail = h.p.sourceDetail.detail
    assert.equal(detail.refundNo, capture.refundNo); assert.equal(detail.segments.length, capture.freshSegments.length)
    assert.deepEqual(detail.segments.map(segment => [segment.seq, segment.amount, segment.status]), capture.freshSegments.map(segment => [segment.seq, segment.amount, segment.status]))
    assert.equal(detail.flow.amount, capture[name].detail.flow.amount)
    assert.equal(detail.refundedAt, null); assert.equal(detail.segments[1].channelConfirmedAt, null)
    const visible = h.captions()
    for (const expected of [effect, amount, '申请退还本金 ¥3.00', '部分或全部分段已关闭，请核对分段', '分段 1', '分段 2', '已确认退款', '已关闭', ...capture.freshSegments.map(segment => segment.recharge_no)]) assert.ok(visible.includes(expected), expected)
    if (name === 'restoredSource') assert.ok(visible.includes('对应关闭分段 2'))
    assert.ok(!visible.includes('全额退回') && !visible.includes('新充值成功'))
    assert.equal(h.navigation.length, 0); assert.equal(flows.assetSourceDestination(h.p.sourceDetail), '')
    assert.ok(nodes(h.root).filter(node => node.type === 'button').every(node => !/充值|发起退款|执行退款/.test(text(node))))
    assert.equal(h.requests.at(-1).url, `/mini/member/asset-flows/PRINCIPAL/${capture[name].detail.flow.flowId}/source`)
    assert.equal(h.requests.at(-1).options.retryAuth, false)
  })
}

test('AD011 all segments are sorted and rendered without a first-N cap', async t => {
  const source = clone(capture.debitSource), count = 27
  source.detail.segments = Array.from({ length: count }, (_, index) => ({ ...source.detail.segments[index % 2], seq: count - index, rechargeNo: `origin-recharge-${count - index}`, amount: 1 }))
  source.detail.refundAmount = count; source.detail.flow.amount = -count
  const h = harness(t, source); await open(h)
  assert.equal(h.p.sourceDetail.detail.segments.length, count)
  assert.deepEqual(h.p.sourceDetail.detail.segments.map(segment => segment.seq), Array.from({ length: count }, (_, index) => index + 1))
  const rendered = nodes(h.root).filter(node => node.props?.class === 'source-segment')
  assert.equal(rendered.length, count)
  assert.ok(text(rendered[0]).includes('origin-recharge-1')); assert.ok(text(rendered.at(-1)).includes('origin-recharge-27'))
})

test('AD011 UNVERIFIED keeps nullable values and shows pending verification, never zero substitutes', async t => {
  const source = clone(capture.debitSource)
  source.detail.integrity = 'UNVERIFIED'; source.detail.status = 1; source.detail.refundAmount = null
  Object.assign(source.detail.flow, { effect: 'UNVERIFIED', amount: null, beforeBalance: null, afterBalance: null })
  Object.assign(source.detail.segments[0], { amount: null, status: null, channelStatus: null })
  const h = harness(t); h.reply(source); await open(h)
  assert.equal(h.p.sourceDetail.detail.flow.amount, null); assert.equal(h.p.sourceDetail.detail.segments[0].amount, null)
  const visible = h.captions(); assert.ok(visible.includes('本条流水与退款分段关系待核')); assert.ok(visible.includes('退款状态待核，请核对分段'))
  assert.ok(visible.includes('申请退还本金 金额待核')); assert.ok(visible.includes('变动前 金额待核 · 变动后 金额待核'))
  assert.ok(visible.includes('分段 1 · 状态待核')); assert.ok(!visible.includes('来源已核对'))
})

test('AD011 known parent with unavailable safe segments remains an explained UNVERIFIED source', async t => {
  const source = clone(capture.debitSource); source.detail.integrity = 'UNVERIFIED'; source.detail.segments = []
  source.detail.flow.effect = 'UNVERIFIED'; source.reason = '退款分段关联或金额不完整，来源待核'
  const h = harness(t, source); await open(h)
  assert.equal(h.p.sourceError, ''); assert.ok(h.captions().includes('暂无可核对分段，来源待核')); assert.equal(h.navigation.length, 0)
})

for (const defect of ['missing detail', 'wrong unit', 'missing amount', 'fraction', 'unsafe amount', 'string amount', 'unknown channel', 'unknown effect', 'wrong refund', 'dish order target', 'duplicate complete seq', 'incomplete total', 'mismatched flow']) {
  test(`AD011 ${defect} is recoverable on the same real template source action`, async t => {
    const source = clone(capture.debitSource)
    if (defect === 'missing detail') source.detail = null
    if (defect === 'wrong unit') source.detail.unit = 'YUAN'
    if (defect === 'missing amount') delete source.detail.flow.beforeBalance
    if (defect === 'fraction') source.detail.segments[0].amount = 1.5
    if (defect === 'unsafe amount') source.detail.flow.amount = Number.MAX_SAFE_INTEGER + 1
    if (defect === 'string amount') source.detail.refundAmount = '300'
    if (defect === 'unknown channel') source.detail.segments[0].channelStatus = '{"wxRefundId":"private"}'
    if (defect === 'unknown effect') source.detail.flow.effect = 'NEW_RECHARGE'
    if (defect === 'wrong refund') source.detail.refundNo = 'unrelated'
    if (defect === 'dish order target') source.orderNo = 'dish-order'
    if (defect === 'duplicate complete seq') source.detail.segments[1].seq = 1
    if (defect === 'incomplete total') source.detail.segments.pop()
    if (defect === 'mismatched flow') source.detail.flow.flowId = '99999'
    const h = harness(t); h.reply(source); await open(h)
    assert.ok(h.p.sourceError); assert.equal(h.p.sourceDetail, null); assert.equal(h.navigation.length, 0)
    const failedUrl = h.requests.at(-1).url
    h.reply(capture.debitSource); await h.button('重试来源读取').props.onClick(); await flush()
    assert.equal(h.p.sourceError, ''); assert.equal(h.requests.at(-1).url, failedUrl); assert.ok(h.captions().includes('申请退还本金 ¥3.00'))
  })
}

test('AD011 transport failure retains recoverable source record and retries the same read', async t => {
  const h = harness(t); h.fail({ code: 5000, msg: '来源读取暂不可用' }); await open(h)
  assert.ok(h.captions().includes('来源读取暂不可用')); const request = clone(h.requests.at(-1))
  h.reply(capture.debitSource); await h.button('重试来源读取').props.onClick(); await flush()
  assert.deepEqual(h.requests.at(-1), request); assert.equal(h.p.sourceError, '')
})

test('AD011 permission refusal strips all detail and identifiers even if transport supplies extras', async t => {
  const source = { ...clone(capture.debitSource), canOpen: false, reason: '当前来源无访问权限' }
  const h = harness(t, source); await open(h)
  assert.equal(h.p.sourceDetail.detail, null); assert.equal(h.p.sourceDetail.businessNo, null); assert.equal(h.p.sourceDetail.orderNo, null)
  assert.ok(h.captions().includes('当前来源无访问权限')); assert.ok(!h.captions().includes(capture.refundNo)); assert.equal(h.navigation.length, 0)
})

test('AD011 whitelist excludes internal evidence at every nesting level and lists never expand detail', () => {
  const source = clone(capture.debitSource)
  Object.assign(source, { operatorId: 'secret' }); Object.assign(source.detail, { wxRefundId: 'secret', paymentNo: 'secret', phone: 'secret' })
  Object.assign(source.detail.flow, { idempotentKey: 'secret' }); Object.assign(source.detail.segments[0], { channelResultJson: 'secret' })
  const mapped = flows.mapAssetFlowSource(source)
  assert.ok(!JSON.stringify(mapped).includes('secret')); assert.equal(mapped.orderNo, null); assert.equal(mapped.detail.flow.segmentSeq, null)
  const flow = source.detail.flow
  const page = flows.mapAssetFlowPage({ page: 1, pageSize: 20, total: 1, snapshotMaxId: flow.flowId, nextCursor: flow.flowId, hasMore: false,
    records: [{ ...flow, kind: 'PRINCIPAL', bizType: 3, bizNo: capture.refundNo, unit: 'FEN', source }] }, 'PRINCIPAL')
  assert.equal(page.records[0].source.detail, null)
})

for (const change of ['identity', 'member', 'kind', 'shop', 'hide', 'refresh']) {
  test(`AD011 late stored source is discarded by real ${change} lifecycle`, async t => {
    const h = harness(t); await h.ready(); h.hold()
    const pending = h.button('查看来源说明').props.onClick(); await flush()
    if (change === 'identity') h.identity()
    if (change === 'member') h.member()
    if (change === 'kind') h.props.kind = 'GIFT'
    if (change === 'shop') h.shop.shopEpoch++
    if (change === 'hide') h.props.active = false
    if (change === 'refresh') await h.button('刷新明细').props.onClick()
    await flush(); h.release(capture.debitSource); await pending; await flush()
    assert.equal(h.p.sourceDetail, null); assert.equal(h.p.sourceRecord, null); assert.equal(h.navigation.length, 0)
    assert.ok(!h.captions().includes(capture.refundNo)); assert.ok(!h.captions().includes('退款分段（'))
  })
}

test('AD011 true zero survives projection and rendering separately from unknown', async t => {
  const h = harness(t, capture.restoredSource); await open(h)
  assert.equal(h.p.sourceDetail.detail.flow.beforeBalance, 0)
  assert.ok(h.captions().includes('变动前 ¥0.00 · 变动后 ¥2.00')); assert.ok(h.captions().includes('渠道确认时间 时间待核对'))
})

for (const [type, destination] of [['ORDER', '/pages/order/index?orderNo=authorized-order'], ['REFUND', '/pages/order/index?orderNo=authorized-order'], ['RECHARGE', '/pages/stored/index?rechargeNo=authorized-source'], ['ASSET_ADJUSTMENT', null], ['NONE', null]]) {
  test(`AD011 preserves existing ${type} source behavior`, async t => {
    const h = harness(t)
    h.reply({ type, businessNo: 'authorized-source', orderNo: ['ORDER', 'REFUND'].includes(type) ? 'authorized-order' : null,
      canOpen: type !== 'NONE', reason: type === 'NONE' ? '历史来源待核' : null, detail: { operatorId: 'never-visible' } })
    await open(h)
    assert.deepEqual(h.navigation, destination ? [destination] : []); assert.equal(h.p.sourceDetail.detail, null)
    assert.ok(!h.captions().includes('never-visible'))
    if (type === 'ASSET_ADJUSTMENT') assert.ok(h.captions().includes('变动前 ¥3.00 · 变动后 ¥0.00'))
    if (type === 'NONE') assert.ok(h.captions().includes('历史来源待核'))
  })
}
