import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { createRequire } from 'node:module'
import { settle, maxPointUsable } from '../src/common/settlement.js'
const require = createRequire(import.meta.url)
const Vue = require('vue')
const { parse } = require('@vue/compiler-sfc')
const { compile } = require('@vue/compiler-dom')
const { renderToString } = require('@vue/server-renderer')
const items = [{ unitPrice: 1099, qty: 1 }]
const base = { member: true, pointBalance: 1000, usePoint: 1000, pointValue: 3, maxDeductPercent: 20, useStored: true, storedPrincipal: 100, storedGift: 50 }

for (const pointValue of [1, 3, 7]) test('integer point units conserve every cent at pointValue ' + pointValue, () => {
  const r = settle(items, { ...base, pointValue })
  assert.equal(r.pointUsed, Math.floor(219 / pointValue)); assert.equal(r.pointAmount, r.pointUsed * pointValue)
  assert.equal(maxPointUsable(1099, 20, pointValue), r.pointUsed)
  assert.equal(r.payAmount, 1099); assert.equal(r.payAmount, r.pointAmount + r.storedPrincipalAmount + r.storedGiftAmount + r.wxpayAmount)
})
for (const [principal, gift] of [[-300, 50], [100, -70], [-300, -70]]) test('negative stored balances are not charged to a new order: ' + principal + '/' + gift, () => {
  const r = settle(items, { ...base, storedPrincipal: principal, storedGift: gift })
  assert.equal(r.storedPrincipalAmount, Math.max(0, principal)); assert.equal(r.storedGiftAmount, Math.max(0, gift))
  assert.equal(r.payAmount, 1099); assert.equal(r.payAmount, r.pointAmount + r.storedPrincipalAmount + r.storedGiftAmount + r.wxpayAmount)
  for (const value of [r.pointAmount, r.storedPrincipalAmount, r.storedGiftAmount, r.wxpayAmount]) assert.ok(Number.isSafeInteger(value) && value >= 0)
})
test('zero cap and negative point balance both produce zero points without negative allocation', () => {
  for (const extra of [{ maxDeductPercent: 0 }, { pointBalance: -50 }]) {
    const r = settle(items, { ...base, ...extra })
    assert.equal(r.pointAmount, 0); assert.equal(r.pointUsed, 0); assert.equal(r.payAmount, 1099)
  }
})
test('actual point page template renders zero cap, while only absent cap defaults to 20', async () => {
  const source = fs.readFileSync(new URL('../src/pages/point/index.vue', import.meta.url), 'utf8')
  const { descriptor, errors } = parse(source); assert.deepEqual(errors, [])
  const script = descriptor.script.content.replace(/^import .*$/gm, '').replace('export default', 'return')
  const def = new Function('mapStores', 'useMemberStore', 'fmtFen', 'AssetResource', 'AssetFlowList', script)(() => ({}), () => {}, n => (n / 100).toFixed(2), {}, {})
  const compiled = compile(descriptor.template.content, { mode: 'function', prefixIdentifiers: true, isCustomElement: () => true })
  const render = new Function('Vue', compiled.code)(Vue)
  for (const [rule, expected] of [[{ pointValue: 3, maxDeductPercent: 0 }, '0%'], [{ pointValue: 3 }, '20%']]) {
    const html = await renderToString(Vue.createSSRApp({ ...def, render,
      data: () => ({ ...def.data(), memberStore: { pointRule: rule, pointBalance: 10, pointAccount: {}, resourceState: () => ({status:'SUCCESS'}) } }) }))
    assert.ok(html.includes('单笔最多抵应付金额的 ' + expected), html)
  }
})
