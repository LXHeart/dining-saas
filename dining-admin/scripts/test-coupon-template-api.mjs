import test from 'node:test'
import assert from 'node:assert/strict'
import {
  buildCouponTemplatePayload,
  buildCouponEditorPayload,
  canEditCouponBenefits,
  classifyCouponCreateFailure,
  clearCouponIntent,
  couponBenefitsChanged,
  createCouponApi,
  couponTemplateReadinessIssues,
  couponTemplateDraftIssues,
  epochToShanghaiLocalDateTime,
  normalizeCouponTemplateForEditor,
  normalizeLocalDateTime,
  readCouponIntent,
  saveCouponIntent,
} from '../src/api/coupon.js'

test('P01 list uses the shared transport with pagination and only selected filters', async () => {
  const calls = []
  const api = createCouponApi(async (path, options) => {
    calls.push({ path, options })
    return { code: 0, msg: 'ok', data: { page: 2, pageSize: 20, total: 21, records: [{ id: '9007199254740993' }] } }
  })
  const result = await api.list({ page: 2, pageSize: 20, name: '周末', type: 2, status: 0 })
  assert.deepEqual(calls, [{
    path: '/admin/coupon/template/list',
    options: { method: 'GET', params: { page: 2, pageSize: 20, name: '周末', type: 2, status: 0 } },
  }])
  assert.equal(result.total, 21)
  assert.equal(result.records[0].id, '9007199254740993')
})

test('P01 omits unset filters but preserves status zero and empty Mock list', async () => {
  const calls = []
  const api = createCouponApi(async (path, options) => {
    calls.push({ path, options })
    return { code: 0, data: null }
  })
  assert.deepEqual(await api.list({ status: 0 }), { records: [], total: 0, page: 1, pageSize: 20 })
  assert.deepEqual(calls[0].options.params, { page: 1, pageSize: 20, status: 0 })
})

test('P02/P03 builders whitelist business fields and never copy response metadata', () => {
  const source = {
    name: '周末到店礼', type: 2, faceValue: 500, thresholdAmount: 3000,
    scopeType: 1, scopeIdsJson: null, excludeCombo: 1, validType: 1,
    startAt: '2026-12-05T08:00', endAt: '2026-12-06T22:00',
    receiveLimit: 1, totalQuantity: 100, stackable: 0, status: 0,
    id: '9007199254740993', merchantId: '77', issuedQuantity: 12,
    createdAt: 1, updatedAt: 2, arbitrary: true,
  }
  const payload = buildCouponTemplatePayload(source)
  assert.deepEqual(Object.keys(payload), [
    'name', 'type', 'faceValue', 'thresholdAmount', 'scopeType', 'scopeIdsJson',
    'excludeCombo', 'validType', 'startAt', 'endAt', 'receiveLimit',
    'totalQuantity', 'stackable', 'status',
  ])
  assert.equal(payload.startAt, '2026-12-05T08:00:00')
  assert.equal('id' in payload, false)
  assert.equal('issuedQuantity' in payload, false)
})

test('draft payload omits UI defaults but keeps only fields the operator actually entered', () => {
  assert.deepEqual(buildCouponEditorPayload({ name: '  春日礼  ', status: '0', type: '', scopeType: '', excludeCombo: '', stackable: '', validType: '', receiveLimit: '', totalQuantity: '' }), {
    name: '春日礼', status: 0, excludeCombo: 1, receiveLimit: 1, stackable: 0,
  })
  assert.deepEqual(buildCouponEditorPayload({
    name: '满减券', type: '2', faceValue: '500', scopeType: '3', scopeIdsJson: '["1001"]', status: '0',
  }), {
    name: '满减券', type: 2, faceValue: 500, scopeType: 3, scopeIdsJson: '["1001"]', status: 0,
    excludeCombo: 1, receiveLimit: 1, stackable: 0,
  })
  assert.deepEqual(buildCouponEditorPayload({
    name: '满减券', type: '2', faceValue: '500', thresholdAmount: '3000', scopeType: '1',
    excludeCombo: '1', validType: '2', validDays: '7', receiveLimit: '1', totalQuantity: '50', stackable: '0', status: '1',
  }), {
    name: '满减券', type: 2, faceValue: 500, thresholdAmount: 3000, scopeType: 1,
    excludeCombo: 1, validType: 2, validDays: 7, startAt: null, endAt: null,
    receiveLimit: 1, totalQuantity: 50, stackable: 0, status: 1, maxDiscount: null,
  })
  assert.deepEqual(buildCouponEditorPayload({ name: '仅先记名称', status: '0' }), {
    name: '仅先记名称', status: 0, excludeCombo: 1, receiveLimit: 1, stackable: 0,
  })
})

test('partial drafts are preserved while activation rejects missing required commercial choices', () => {
  const partial = buildCouponEditorPayload({ name: '待配置活动', type: '2', faceValue: '500', scopeType: '', validType: '', status: '0' })
  assert.deepEqual(partial, { name: '待配置活动', type: 2, faceValue: 500, status: 0, excludeCombo: 1, receiveLimit: 1, stackable: 0 })
  const issues = couponTemplateReadinessIssues({ name: '待配置活动', type: '2', faceValue: '500', status: 1 })
  assert.ok(issues.includes('请填写非负门槛金额（分）'))
  assert.ok(issues.includes('请选择适用范围'))
  assert.ok(issues.includes('请选择有效期规则'))
  assert.ok(issues.includes('请填写发放总量'))
  assert.deepEqual(couponTemplateReadinessIssues({
    name: '完整券', type: '2', faceValue: '500', thresholdAmount: '0', scopeType: '1',
    excludeCombo: '1', validType: '2', validDays: '7', receiveLimit: '1', totalQuantity: '50', stackable: '0', status: 1,
  }), [])
  assert.ok(couponTemplateDraftIssues({ name: '部分草稿', type: '2', faceValue: '', scopeType: '', validType: '', status: 0 }).length === 0)
  assert.ok(couponTemplateDraftIssues({ name: '部分草稿', type: '', faceValue: '500', status: 0 }).includes('请先选择券类型再填写优惠面额'))
  assert.ok(couponTemplateDraftIssues({ name: '部分草稿', type: '2', faceValue: '0', status: 0 }).includes('已填写的优惠面额与券类型不匹配'))
  assert.ok(couponTemplateDraftIssues({ name: '部分草稿', scopeType: '2', scopeIdsJson: '["bad"]', status: 0 }).includes('适用范围 ID 须为非空数字数组'))
  assert.ok(couponTemplateDraftIssues({ name: '部分草稿', scopeType: '4', scopeIdsJson: '[{"x":1}]', status: 0 }).includes('适用范围 ID 须为非空数字数组'))
  assert.ok(couponTemplateDraftIssues({ name: '部分草稿', scopeType: '4', scopeIdsJson: '[0]', status: 0 }).includes('适用范围 ID 须为非空数字数组'))
  assert.ok(couponTemplateDraftIssues({ name: '部分草稿', validType: '1', startAt: '2026-12-08T09:00', endAt: '2026-12-07T09:00', status: 0 }).includes('固定有效期必须是有效且递增的本地时间'))
  assert.deepEqual(couponTemplateDraftIssues({ name: '部分草稿', type: '2', faceValue: '500', thresholdAmount: '0', scopeType: '1', excludeCombo: '0', stackable: '0', totalQuantity: '0', status: 0 }), [])
})

test('backend inactive sentinels reopen as blanks without converting legitimate zero choices', () => {
  const row = normalizeCouponTemplateForEditor({
    name: '未配置券', type: 0, faceValue: -1, thresholdAmount: -1, scopeType: 0,
    excludeCombo: -1, validType: 0, receiveLimit: 0, totalQuantity: -1, stackable: -1,
  })
  assert.deepEqual(row, {
    name: '未配置券', type: '', faceValue: '', thresholdAmount: '', scopeType: '',
    excludeCombo: '', validType: '', receiveLimit: '', totalQuantity: '', stackable: '',
  })
  assert.deepEqual(normalizeCouponTemplateForEditor({
    type: 2, faceValue: 0, thresholdAmount: 0, scopeType: 1, excludeCombo: 0,
    validType: 2, validDays: 1, receiveLimit: 1, totalQuantity: 0, stackable: 0,
  }), {
    type: 2, faceValue: 0, thresholdAmount: 0, scopeType: 1, excludeCombo: 0,
    validType: 2, validDays: 1, receiveLimit: 1, totalQuantity: 0, stackable: 0,
  })
})

test('coupon create intent persists by identity key and cannot be silently replaced', () => {
  const values = new Map()
  const storage = {
    getItem: key => values.get(key) || null,
    setItem: (key, value) => values.set(key, value),
    removeItem: key => values.delete(key),
  }
  const key = 'dining_coupon_template_create:77:12'
  const intent = { requestId: 'coupon-template-fixed-key', payload: { name: '草稿', status: 0 } }
  saveCouponIntent(storage, key, intent)
  assert.deepEqual(readCouponIntent(storage, key), intent)
  assert.throws(() => saveCouponIntent(storage, key, { requestId: 'new-key', payload: { name: '另一个', status: 0 } }), /未核对/)
  assert.equal(clearCouponIntent(storage, key), true)
  assert.equal(readCouponIntent(storage, key), null)
})

test('only terminal client and business errors release an unknown coupon create intent', () => {
  for (const code of [1000, 1001, 2001, 2002, 2003, 3000, 3004]) {
    assert.equal(classifyCouponCreateFailure({ code }, { firstAttempt: true }), 'REJECTED', `code ${code}`)
  }
  for (const code of [4001, 4002, 4090, 5000, 5001, undefined]) {
    assert.equal(classifyCouponCreateFailure({ code }, { firstAttempt: true }), 'UNKNOWN', `code ${code}`)
  }
  for (const code of [1000, 2003, 3004]) {
    assert.equal(classifyCouponCreateFailure({ code }), 'UNKNOWN', `recovery code ${code}`)
  }
})

test('an in-flight 4002 keeps the original persisted intent and blocks a replacement', () => {
  const values = new Map()
  const storage = {
    getItem: key => values.get(key) || null,
    setItem: (key, value) => values.set(key, value),
    removeItem: key => values.delete(key),
  }
  const key = 'dining_coupon_template_create:77:12'
  const original = { requestId: 'original-key', payload: { name: '首个草稿', status: 0 } }
  saveCouponIntent(storage, key, original)

  const disposition = classifyCouponCreateFailure({ code: 4002 }, { firstAttempt: true })
  if (disposition === 'REJECTED') clearCouponIntent(storage, key)

  assert.equal(disposition, 'UNKNOWN')
  assert.deepEqual(readCouponIntent(storage, key), original)
  assert.throws(() => saveCouponIntent(storage, key, {
    requestId: 'replacement-key', payload: { name: '另一个草稿', status: 0 },
  }), /未核对/)
})

test('create and update use shared transport, exact methods, path ID encoding, and explicit stable create key', async () => {
  const calls = []
  const api = createCouponApi(async (path, options) => {
    calls.push({ path, options })
    return { code: 0, data: path.endsWith('/template') ? '9001' : null }
  })
  const payload = { name: '券', type: 3, faceValue: 0, thresholdAmount: 0, scopeType: 1, validType: 2, validDays: 3, receiveLimit: 1, totalQuantity: 0, stackable: 0, status: 0 }
  assert.equal(await api.create(payload, 'coupon-template-123'), '9001')
  assert.equal(await api.update('id/with space', payload), null)
  assert.deepEqual(calls.map(call => [call.path, call.options.method, call.options.idemKey]), [
    ['/admin/coupon/template', 'POST', 'coupon-template-123'],
    ['/admin/coupon/template/id%2Fwith%20space', 'PUT', undefined],
  ])
  assert.equal('merchantId' in calls[0].options.body, false)
  await assert.rejects(api.create(payload), /Idempotency-Key/)
})

test('shared Mock write rejection is propagated without a second transport layer', async () => {
  const api = createCouponApi(async () => { throw Object.assign(new Error('需要连接真实服务'), { code: 3013 }) })
  await assert.rejects(api.create({ name: '券', status: 0 }, 'coupon-template-key'), error => error.code === 3013)
  await assert.rejects(api.update('1', { name: '券', status: 0 }), error => error.code === 3013)
})

test('LocalDateTime normalization accepts Shanghai wall time and rejects zones/invalid dates', () => {
  assert.equal(normalizeLocalDateTime('2026-02-28T08:15'), '2026-02-28T08:15:00')
  assert.equal(normalizeLocalDateTime('2024-02-29T23:59:59'), '2024-02-29T23:59:59')
  assert.throws(() => normalizeLocalDateTime('2026-02-29T08:15'), /有效的本地日期时间/)
  assert.throws(() => normalizeLocalDateTime('2026-13-01T08:15'), /有效的本地日期时间/)
  assert.throws(() => normalizeLocalDateTime('2026-12-01T08:15Z'), /不带时区/)
})

test('epoch values normalize and render in Asia/Shanghai regardless of host timezone', () => {
  assert.equal(epochToShanghaiLocalDateTime('1796428800000'), '2026-12-05T08:00:00')
  const before = process.env.TZ
  try {
    process.env.TZ = 'America/Los_Angeles'
    assert.equal(epochToShanghaiLocalDateTime('1796428800000'), '2026-12-05T08:00:00')
  } finally {
    if (before === undefined) delete process.env.TZ
    else process.env.TZ = before
  }
})

test('issued coupon benefits are locked and unchanged date representations compare equal', () => {
  assert.equal(canEditCouponBenefits({ issuedQuantity: 0 }), true)
  assert.equal(canEditCouponBenefits({ issuedQuantity: 3 }), false)
  assert.equal(couponBenefitsChanged(
    { startAt: 1796428800000, scopeIdsJson: '[1001,1002]' },
    { startAt: '2026-12-05T08:00:00', scopeIdsJson: '["1001","1002"]' },
  ), false)
  assert.equal(couponBenefitsChanged({ faceValue: 500 }, { faceValue: 501 }), true)
})
