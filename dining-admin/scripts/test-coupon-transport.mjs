import test from 'node:test'
import assert from 'node:assert/strict'
import { createCouponTransport } from '../src/api/coupon-transport.js'

class TestApiError extends Error {
  constructor(code, message) {
    super(message)
    this.code = code
  }
}

test('Mock permits only an empty paginated coupon-template list through shared request', async () => {
  const calls = []
  const transport = createCouponTransport({
    useMock: true,
    ApiError: TestApiError,
    request: async (path, options) => {
      calls.push({ path, options })
      return { code: 0, data: options.mockFn ? options.mockFn() : null }
    },
  })

  const response = await transport('/admin/coupon/template/list', {
    method: 'GET', params: { page: 3, pageSize: 25, status: 0 },
  })

  assert.deepEqual(response.data, { page: 3, pageSize: 25, total: 0, records: [] })
  assert.equal(calls.length, 1)
  assert.equal(calls[0].path, '/admin/coupon/template/list')
  assert.deepEqual(calls[0].options.params, { page: 3, pageSize: 25, status: 0 })
})

test('Mock rejects every coupon write and does not call shared request', () => {
  let called = false
  const transport = createCouponTransport({
    useMock: true, ApiError: TestApiError,
    request: async () => { called = true },
  })

  assert.throws(() => transport('/admin/coupon/template', { method: 'POST', body: { name: '草稿' } }),
    error => error.code === 3013)
  assert.throws(() => transport('/admin/coupon/template/1', { method: 'PUT', body: { status: 0 } }),
    error => error.code === 3013)
  assert.equal(called, false)
})

test('real mode delegates list and writes unchanged to the shared request layer', async () => {
  const calls = []
  const request = async (path, options) => { calls.push({ path, options }); return { code: 0 } }
  const transport = createCouponTransport({ useMock: false, request, ApiError: TestApiError })
  const options = { method: 'POST', body: { name: '券' }, idemKey: 'coupon-create-1' }

  await transport('/admin/coupon/template', options)

  assert.deepEqual(calls, [{ path: '/admin/coupon/template', options }])
})
