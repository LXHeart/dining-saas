import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { PERM, ROLE_PERMISSIONS } from '../src/constants/permission.js'
import { permissionGroups } from '../src/mock/index.js'

test('cashier settles without refund; manager retains separate settlement and refund grants', () => {
  assert.equal(PERM.CHECKOUT, 'order:settle')
  assert.equal(PERM.REFUND, 'order:refund')
  assert.ok(ROLE_PERMISSIONS.cashier.includes(PERM.CHECKOUT))
  assert.ok(!ROLE_PERMISSIONS.cashier.includes(PERM.REFUND))
  for (const role of ['manager', 'super']) {
    assert.ok(ROLE_PERMISSIONS[role].includes(PERM.CHECKOUT))
    assert.ok(ROLE_PERMISSIONS[role].includes(PERM.REFUND))
  }
  assert.ok(!ROLE_PERMISSIONS.waiter.some(p => [PERM.CHECKOUT, PERM.REFUND].includes(p)))
})
test('mock permission editor exposes both independent actions', () => {
  const codes = permissionGroups.flatMap(group => group.children.map(p => p.code))
  assert.equal(codes.filter(p => p === PERM.CHECKOUT).length, 1)
  assert.equal(codes.filter(p => p === PERM.REFUND).length, 1)
})
test('actual route and page consumers retain separate guards (static wiring)', () => {
  const router = readFileSync(new URL('../src/router/index.js', import.meta.url), 'utf8')
  assert.match(router, /title: '结账', code: 'order:settle'/)
  assert.match(router, /title: '退款', code: 'order:refund'/)
  for (const name of ['CheckoutPage', 'TablePage']) {
    const page = readFileSync(new URL(`../src/pages/table/${name}.vue`, import.meta.url), 'utf8')
    assert.match(page, /perm\.can\(PERM\.CHECKOUT\)/)
    assert.match(page, /perm\.can\(PERM\.REFUND\)/)
  }
})
