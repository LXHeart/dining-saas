import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { spawnSync } from 'node:child_process'
import { evalCoupon, couponInstant, couponValidity } from '../src/common/coupon.js'
import { settle } from '../src/common/settlement.js'
import { createRequire } from 'node:module'

const require = createRequire(import.meta.url), Vue = require('vue')
const { parse } = require('@vue/compiler-sfc'), { compile } = require('@vue/compiler-dom')
const read = path => fs.readFileSync(new URL('../src/' + path, import.meta.url), 'utf8')
const strip = text => text.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const ctx = vm.createContext({ Date })
vm.runInContext(strip(read('api/mini.js')) + '\nglobalThis.adapt = toCoupon;', ctx)
const adapt = value => ctx.adapt(value)
const now = new Date('2026-12-01T12:00:00+08:00')
const row = (unitPrice = 10000, extra = {}) => ({ dishId: 'D1', unitPrice, vipPrice: null, qty: 1, combo: false, ...extra })
const raw = extra => ({ couponNo: 'C1', name: '限额八折券', type: 1, faceValue: 80, maxDiscount: 500, status: 0, expireAt: '2026-12-01T23:59:59', obtainedAt: '2026-11-01T10:00:00', excludeCombo: 0, ...extra })
const cases = JSON.parse(fs.readFileSync(new URL('./fixtures/coupon-cases.json', import.meta.url), 'utf8'))

for (const fixture of cases.expiryCases) test('shared expiry ' + fixture.id, () => {
  const result = couponValidity(adapt(raw({ expireAt: fixture.expireAt })), new Date(fixture.now))
  assert.equal(result.valid, !fixture.expired)
})
for (const fixture of cases.typeCases) test('shared type ' + fixture.backendType, () => {
  const coupon = adapt(raw({ type: fixture.backendType }))
  assert.equal(coupon.type, fixture.frontendType)
  assert.equal(evalCoupon([row()], coupon, now).usable, fixture.orderEligible)
})
for (const fixture of cases.statusCases) test('shared status ' + fixture.backendStatus, () => {
  const coupon = adapt(raw({ status: fixture.backendStatus }))
  if (fixture.frontendStatus != null) assert.equal(coupon.status, fixture.frontendStatus)
  assert.equal(evalCoupon([row()], coupon, now).usable, fixture.selectable)
})
for (const fixture of cases.discountCases) test('shared discount ' + fixture.id, () => {
  const coupon = adapt(raw({ ...fixture, type: fixture.backendType }))
  const result = evalCoupon(fixture.lines, coupon, now)
  if (fixture.scopeType === 1) {
    assert.equal(result.discountAmount, fixture.discountAmount); assert.equal(result.usable, fixture.usable)
    assert.equal(settle(fixture.lines, { member: true, couponDiscount: result.discountAmount }).payAmount, fixture.payAmount)
  } else {
    // M32 intentionally lacks scope metadata; do not fake a local scope parser.
    assert.equal(Object.hasOwn(coupon, 'scopeType'), false)
    const confirm = page('confirm')
    assert.equal(confirm.computed.submitDisabled.call({ checkoutReady: true, confirmedQuote: null }), true)
    const amounts = { couponDiscount: fixture.discountAmount, payAmount: fixture.payAmount }
    assert.equal(confirm.computed.p.call({ checkoutMatchesCart: true, confirmedQuote: { amounts } }), amounts)
  }
})
for (const fixture of cases.frontendProjectionCases) test('shared projection ' + fixture.id, () => {
  if (fixture.expiryState === 'unknown') {
    const result = couponValidity(adapt(raw(fixture.projection)), now)
    assert.equal(result.valid, null); assert.equal(result.reason, fixture.displayText); assert.equal(result.requiresServerCheck, fixture.requiresServerQuote)
  } else assert.equal(fixture.finalAmountKnown, false)
  assert.equal(page('confirm').computed.submitDisabled.call({ checkoutReady: true, confirmedQuote: null }), fixture.requiresServerQuote)
})

test('M02 adapter keeps machine facts apart from display dates and never invents a start time', () => {
  const value = raw({ obtainedAt: '2026-12-01T18:00:00', type: 2, faceValue: 1000 })
  const coupon = adapt(value)
  assert.equal(coupon.expireAt, value.expireAt); assert.equal(coupon.obtainedAt, value.obtainedAt)
  assert.equal(coupon.endDateText, '2026-12-01'); assert.equal(coupon.endAt, '2026-12-01')
  assert.equal(evalCoupon([row()], coupon, now).usable, true, 'obtainedAt is not a new eligibility start')
  assert.equal(evalCoupon([row()], { ...coupon, endAt: '1900-01-01', endDateText: '1900-01-01' }, now).usable, true)
})

for (const expiry of ['2026-12-01T23:59:59', '2026-12-01 23:59:59', '2026-12-01T23:59:59+08:00', '2026-12-01T15:59:59Z', '2026-12-01T07:59:59-08:00', 1796140799000]) {
  test('M02 noon and before/equal/after exclusive expiry: ' + expiry, () => {
    const coupon = adapt(raw({ expireAt: expiry }))
    for (const [instant, expected] of [['2026-12-01T12:00:00+08:00', true], ['2026-12-01T23:59:58+08:00', true], ['2026-12-01T23:59:59+08:00', false], ['2026-12-02T00:00:00+08:00', false]]) {
      const result = evalCoupon([row()], coupon, new Date(instant))
      assert.equal(result.usable, expected, instant)
      if (!expected) assert.equal(result.reason, '已过期')
    }
  })
}

test('M02 null is unlimited; malformed nonempty time stays unknown; epoch zero is expired', () => {
  assert.equal(evalCoupon([row()], adapt(raw({ expireAt: null })), now).usable, true)
  for (const expireAt of ['', 'not-a-date', '2026-12-01', '2026-02-30T23:59:59', '2026-12-01T25:00:00', '2026-12-01T23:59:59+08:90']) {
    const result = evalCoupon([row()], adapt(raw({ expireAt })), now)
    assert.equal(result.usable, false); assert.equal(result.reason, '有效期待核对'); assert.equal(result.requiresServerCheck, true)
  }
  assert.equal(evalCoupon([row()], adapt(raw({ expireAt: 0 })), now).reason, '已过期')
})

test('M02 parsing and eligibility do not depend on the device timezone', () => {
  const path = new URL('../src/common/coupon.js', import.meta.url).href
  const source = `import {evalCoupon,couponInstant} from ${JSON.stringify(path)};
    const c={type:2,discountPercent:80,maxDiscount:500,expireAt:'2026-12-01T23:59:59'};
    console.log(JSON.stringify([couponInstant(c.expireAt),...['2026-12-01T12:00:00+08:00','2026-12-01T23:59:59+08:00'].map(t=>evalCoupon([{unitPrice:10000,qty:1}],c,new Date(t)))]));`
  for (const TZ of ['Asia/Shanghai', 'UTC', 'America/Los_Angeles']) {
    const output = spawnSync(process.execPath, ['--input-type=module', '-e', source], { env: { ...process.env, TZ }, encoding: 'utf8' })
    assert.equal(output.status, 0, output.stderr)
    const [instant, noon, exact] = JSON.parse(output.stdout)
    assert.equal(instant, 1796140799000); assert.equal(noon.discountAmount, 500); assert.equal(exact.usable, false)
  }
})

for (const [name, items, patch, discount, pay] of [
  ['below cap', [row(2000)], {}, 400, 1600],
  ['exact cap', [row(2500)], {}, 500, 2000],
  ['over cap', [row()], {}, 500, 9500],
  ['zero cap', [row()], { maxDiscount: 0 }, 2000, 8000],
  ['null cap', [row()], { maxDiscount: null }, 2000, 8000],
  ['member price basis', [row(10000, { vipPrice: 2000 })], {}, 400, 1600],
  ['exclude combo only', [row(10000, { combo: true })], { excludeCombo: 1 }, 0, 10000],
  ['mixed combo', [row(10000, { combo: true }), row(2000)], { excludeCombo: 1 }, 400, 11600],
  ['include combo without member price', [row(10000, { combo: true, vipPrice: 2000 })], {}, 500, 9500],
  ['cent truncation', [row(999)], { maxDiscount: 0 }, 199, 800],
  ['cash capped by base', [row(1000)], { type: 2, faceValue: 1500 }, 1000, 0],
  ['member threshold', [row(10000, { vipPrice: 2000 })], { thresholdAmount: 3000 }, 0, 2000]
]) test('M03 independent amount example: ' + name, () => {
  const evaluated = evalCoupon(items, adapt(raw(patch)), now)
  assert.equal(evaluated.discountAmount, discount)
  const result = settle(items, { member: true, couponDiscount: evaluated.usable ? evaluated.discountAmount : 0 })
  assert.equal(result.payAmount, pay)
})

test('M03 explicit type and status mapping preserves exchange and unusable states', () => {
  assert.equal(adapt(raw({ type: 1 })).type, 2); assert.equal(adapt(raw({ type: 2 })).type, 1)
  assert.equal(evalCoupon([row()], adapt(raw({ type: 3 })), now).usable, false)
  assert.equal(evalCoupon([row()], adapt(raw({ type: 3, expireAt: 'unknown' })), now).requiresServerCheck, undefined)
  for (const status of [1, 2, 3, 8, null]) assert.equal(evalCoupon([row()], adapt(raw({ status })), now).usable, false)
  assert.equal(adapt(raw({ status: 0 })).status, 1)
})

function page(name, bindings = {}) {
  const script = strip(read(`pages/${name}/index.vue`).match(/<script>([\s\S]*?)<\/script>/)[1]).replace('export default', 'return')
  const values = { serviceStatusPage: {}, ServiceNotice: {}, DishThumb: {}, QtyStepper: {}, mapStores: () => ({}), useShopStore() {}, useMemberStore() {}, useCartStore() {}, fmtFen: value => (value / 100).toFixed(2), evalCoupon, couponValidity, ...bindings }
  return new Function(...Object.keys(values), script)(...Object.values(values))
}

test('M02 actual cart candidate and pick handler allow same-day expiry then reject a stale candidate at exact expiry', () => {
  let clock = now, selected = '', notices = []
  const definition = page('cart', { evalCoupon: (items, coupon) => evalCoupon(items, coupon, clock), uni: { showToast: value => notices.push(value.title) } })
  const model = { items: [{ ...row(), isCombo: 0 }], memberStore: { usableCoupons: [adapt(raw())] }, cartStore: { setCoupon: value => { selected = value } } }
  const candidate = definition.computed.availableCoupons.call(model)[0]
  assert.equal(candidate.usable, true); assert.equal(candidate.discountAmount, 500)
  definition.methods.pickCoupon.call(model, candidate); assert.equal(selected, 'C1')
  selected = ''; clock = new Date('2026-12-01T23:59:59+08:00')
  definition.methods.pickCoupon.call(model, candidate); assert.equal(selected, ''); assert.deepEqual(notices, ['已过期'])
})

test('M02 unknown validity is visibly pending, remains zero locally, and can be submitted only for M14 checking', () => {
  let selected = ''
  const coupon = adapt(raw({ expireAt: 'unknown' }))
  const definition = page('cart'), model = { items: [{ ...row(), isCombo: 0 }], memberStore: { usableCoupons: [coupon] }, cartStore: { setCoupon: value => { selected = value } } }
  const candidate = definition.computed.availableCoupons.call(model)[0]
  assert.equal(candidate.usable, false); assert.equal(candidate.requiresServerCheck, true); assert.equal(candidate.discountAmount, 0)
  definition.methods.pickCoupon.call(model, candidate); assert.equal(selected, 'C1')
  const bag = page('coupon')
  assert.equal(bag.methods.isUsable(coupon), false); assert.equal(bag.methods.statusText(coupon), '有效期待核对')
})

test('M02 coupon bag uses the same noon/boundary status instead of display dates', () => {
  let clock = now
  const bag = page('coupon', { couponValidity: coupon => couponValidity(coupon, clock) }), coupon = adapt(raw())
  assert.equal(bag.methods.isUsable(coupon), true)
  clock = new Date('2026-12-01T23:59:59+08:00')
  assert.equal(bag.methods.isUsable(coupon), false); assert.equal(bag.methods.statusText(coupon), '已过期')
})

test('M03 actual localPreview getter consumes capped coupon while confirmation requires an authoritative quote', () => {
  const member = { usableCoupons: [adapt(raw({ expireAt: null }))], pointBalance: 0, pointRule: {} }
  const context = vm.createContext({ settle, evalCoupon, useMemberStore: () => member, defineStore: (_, value) => value })
  vm.runInContext(strip(read('store/cart.js')) + '\nglobalThis.definition = useCartStore;', context)
  const model = { ownerIdentityType: 'MEMBER', items: [{ ...row(), isCombo: 0 }], checkoutRequest: { items: [{}], couponNo: 'C1', usePoint: 0, useStored: false } }
  const local = context.definition.getters.localPreview.call(model)
  assert.equal(local.couponDiscount, 500); assert.equal(local.payAmount, 9500)
  const confirm = page('confirm')
  assert.equal(confirm.computed.submitDisabled.call({ checkoutReady: true, checkoutPending: null, confirmedQuote: null }), true)
  assert.equal(confirm.computed.p.call({ checkoutMatchesCart: true, confirmedQuote: null, cartStore: { localPreview: local } }).payAmount, 9500)
  // M32 lacks product scope; a restricted-item M14 quote can authoritatively
  // replace the local estimate. Independent fixed result, not a mock algorithm.
  const restricted = { couponDiscount: 200, payAmount: 9800 }
  assert.equal(confirm.computed.p.call({ checkoutMatchesCart: true, confirmedQuote: { amounts: restricted }, cartStore: { localPreview: local } }), restricted)
  assert.equal(confirm.computed.submitDisabled.call({ checkoutReady: true, checkoutPending: null, confirmedQuote: { amounts: restricted } }), false)
})

test('M03 actual cart template keeps coupon amount visibly estimated and binds selection to the page handler', () => {
  const { descriptor, errors } = parse(read('pages/cart/index.vue')); assert.deepEqual(errors, [])
  const compiled = compile(descriptor.template.content, { mode: 'function', prefixIdentifiers: true, isCustomElement: () => true })
  const render = new Function('Vue', compiled.code)(Vue), calls = []
  const candidate = { ...adapt(raw()), usable: true, discountAmount: 500 }
  const model = { items: [{ key: 'D1', ...row(), isCombo: 0, specNames: [] }], isMember: true, showCoupons: true,
    shop: {}, memberStore: { couponsCurrent: true }, availableCoupons: [candidate], couponNo: '', couponName: '', pointRule: {}, stored: {}, p: { notes: [], payAmount: 9500 }, fen: value => (Number(value || 0) / 100).toFixed(2), pickCoupon: value => calls.push(value), salesAllowed: true }
  const tree = render(model, []), nodes = []
  function visit(node) { if (!node || typeof node !== 'object') return; nodes.push(node); if (Array.isArray(node.children)) node.children.forEach(visit) }
  visit(tree)
  const selected = nodes.find(node => node.key === 'C1')
  assert.ok(selected?.props?.onClick); selected.props.onClick(); assert.equal(calls[0], candidate)
  assert.ok(nodes.some(node => typeof node.children === 'string' && node.children.includes('预估 -¥5.00')))
  assert.ok(nodes.some(node => typeof node.children === 'string' && node.children.includes('最终金额以确认页')))
})
