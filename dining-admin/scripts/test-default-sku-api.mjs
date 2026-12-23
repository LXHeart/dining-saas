import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import fs from 'node:fs'
import vm from 'node:vm'
import test from 'node:test'
import assert from 'node:assert/strict'

function harness(mock = false) {
  const calls = [], disk = new Map()
  const source = fs.readFileSync(new URL('../src/api/index.js', import.meta.url), 'utf8')
    .replace(/^import[^\n]*$/gm, '')
    .replaceAll('import.meta.env', `({VITE_USE_MOCK:'${mock}',VITE_API_BASE:''})`)
    .replace(/\bexport (?=(const|function|class)\b)/g, '').replace(/^export default api\s*$/gm, '')
    + '\nglobalThis.sut={api,setToken,configureShopContext};'
  const ctx = { URLSearchParams, AbortController, setTimeout, clearTimeout, mock: { refundChannels: [], refundReasons: [] },
    localStorage: { getItem: k => disk.get(k) || '', setItem: (k, v) => disk.set(k, v), removeItem: k => disk.delete(k) },
    window: { location: { pathname: '/dish' } },
    fetch: (url, options) => new Promise((resolve, reject) => calls.push({ url, options, reject, reply: data => resolve({ status: 200, json: async () => ({ code: 0, data }) }) })) }
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport })); vm.runInContext(source, ctx); ctx.sut.setToken('local-token')
  const select = (shopId = '1001') => ctx.sut.configureShopContext({ tenantId: '9', actorId: '11', shopId, mode: 'SHOP', optionsState: 'READY' })
  return { ...ctx.sut, calls, select }
}
test('real wrapper sends exact PUT empty object without key, and GET detail is separate', async () => {
  const h = harness(); h.select(); const saving = h.api.dish.ensureDefaultSku('9007199254740993'), req = h.calls[0]
  assert.equal(req.url, '/admin/dish/9007199254740993/default-sku'); assert.equal(req.options.method, 'PUT'); assert.equal(req.options.body, '{}')
  assert.equal(req.options.headers['Idempotency-Key'], undefined); assert.equal(req.options.headers['Content-Type'], 'application/json')
  req.reply({ created: true }); await saving
  const reading = h.api.dish.detail('9007199254740993'); assert.equal(h.calls[1].url, '/admin/dish/9007199254740993'); assert.equal(h.calls[1].options.method, 'GET'); assert.equal(h.calls[1].options.body, undefined)
  h.calls[1].reply({ dish: {} }); await reading; assert.equal(h.calls.length, 2)
})
test('transport error never triggers automatic PUT retry', async () => {
  const h = harness(); h.select(); const saving = h.api.dish.ensureDefaultSku('42'); h.calls[0].reject(new Error('offline')); await assert.rejects(saving); assert.equal(h.calls.length, 1)
})
test('late request result cannot cross selected shop', async () => {
  const h = harness(); h.select(); const saving = h.api.dish.ensureDefaultSku('42'); h.select('1002'); h.calls[0].reply({ created: true }); await assert.rejects(saving, error => error.code === 4090)
})
test('unselected context and mock mode cannot simulate a successful SKU write', async () => {
  const h = harness(); await assert.rejects(h.api.dish.ensureDefaultSku('42'), error => error.code === 4090); assert.equal(h.calls.length, 0)
  const m = harness(true)
  await assert.rejects(m.api.dish.ensureDefaultSku('42'), error => error.code === 4090)
  await assert.rejects(m.api.dish.detail('42'), error => error.code === 4090)
  assert.equal(m.calls.length, 0)
  m.select()
  await assert.rejects(m.api.dish.ensureDefaultSku('42'), error => error.code === 3013)
  await assert.rejects(m.api.dish.detail('42'), error => error.code === 3013)
  assert.equal(m.calls.length, 0)
})
