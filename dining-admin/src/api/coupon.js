/**
 * P01–P03 券模板商户 API。
 *
 * transport 必须是 dining-admin 公共 API 层注入的 request 函数：它负责 token、
 * Result 错误码、traceId、上下文与网络异常语义。本模块不再创建 fetch/auth 层。
 */

const TEMPLATE_FIELDS = Object.freeze([
  'name', 'type', 'faceValue', 'thresholdAmount', 'maxDiscount', 'scopeType',
  'scopeIdsJson', 'excludeCombo', 'validType', 'validDays', 'startAt', 'endAt',
  'receiveLimit', 'totalQuantity', 'stackable', 'status',
])

const BENEFIT_FIELDS = Object.freeze([
  'type', 'faceValue', 'thresholdAmount', 'maxDiscount', 'scopeType',
  'scopeIdsJson', 'excludeCombo', 'validType', 'validDays', 'startAt', 'endAt', 'receiveLimit', 'stackable',
])

const NUMERIC_FORM_FIELDS = Object.freeze([
  'type', 'faceValue', 'thresholdAmount', 'maxDiscount', 'scopeType', 'excludeCombo',
  'validType', 'validDays', 'receiveLimit', 'totalQuantity', 'stackable', 'status',
])

/**
 * Terminal 1xxx–3xxx API failures can release a brand-new intent whose first
 * request is known to have just failed. A failure while recovering a persisted
 * intent cannot prove that an earlier attempt did not commit (for example,
 * replay authorization may now reject a committed result), so keep it.
 * In-flight idempotency (4002), context changes, throttling and server errors
 * also keep the original request ID and body.
 */
export function classifyCouponCreateFailure(cause, { firstAttempt = false } = {}) {
  if (!firstAttempt) return 'UNKNOWN'
  const code = Number(cause?.code)
  return Number.isInteger(code) && code >= 1000 && code < 4000 && code !== 4002 && code !== 4090
    ? 'REJECTED'
    : 'UNKNOWN'
}

export function couponTemplateReadinessIssues(form = {}, issuedQuantity = 0) {
  const issues = []
  if (!String(form.name || '').trim()) issues.push('请填写券名称')
  const type = Number(form.type)
  if (![1, 2, 3].includes(type)) issues.push('请选择券类型')
  const face = Number(form.faceValue)
  if (form.faceValue === '' || form.faceValue == null || !Number.isInteger(face) || face < (type === 3 ? 0 : 1) || (type === 1 && face > 99)) {
    issues.push(type === 1 ? '折扣券须填写 1–99 的实付折扣百分比' : '请填写有效的优惠面额')
  }
  const threshold = Number(form.thresholdAmount)
  if (form.thresholdAmount === '' || form.thresholdAmount == null || !Number.isSafeInteger(threshold) || threshold < 0) issues.push('请填写非负门槛金额（分）')
  if (![1, 2, 3, 4].includes(Number(form.scopeType))) issues.push('请选择适用范围')
  if (Number(form.scopeType) !== 1) {
    try {
      const ids = JSON.parse(form.scopeIdsJson)
      if (!Array.isArray(ids) || ids.length === 0 || !ids.every(id => /^[1-9]\d*$/.test(String(id)))) throw new Error()
    } catch { issues.push('指定范围须填写有效 ID 数组') }
  }
  if (![1, 2].includes(Number(form.validType))) issues.push('请选择有效期规则')
  if (Number(form.validType) === 1) {
    try {
      if (!form.startAt || !form.endAt || normalizeLocalDateTime(form.endAt) <= normalizeLocalDateTime(form.startAt)) throw new Error()
    } catch { issues.push('固定有效期须填写有效且递增的本地时间') }
  }
  if (Number(form.validType) === 2 && (!Number.isInteger(Number(form.validDays)) || Number(form.validDays) < 1)) issues.push('领取后有效天数至少为 1')
  if (!Number.isInteger(Number(form.receiveLimit)) || Number(form.receiveLimit) < 1) issues.push('每人限领至少为 1')
  if (form.totalQuantity === '' || form.totalQuantity == null) issues.push('请填写发放总量')
  else if (!Number.isSafeInteger(Number(form.totalQuantity)) || Number(form.totalQuantity) < Number(issuedQuantity || 0)) issues.push(`发放总量不能小于已发放量 ${Number(issuedQuantity || 0)}`)
  if (![0, 1].includes(Number(form.excludeCombo))) issues.push('请选择套餐规则')
  if (![0, 1].includes(Number(form.stackable))) issues.push('请选择叠加规则')
  if (type === 1 && form.maxDiscount !== '' && form.maxDiscount != null && (!Number.isSafeInteger(Number(form.maxDiscount)) || Number(form.maxDiscount) < 0)) issues.push('折扣封顶不能为负数')
  return issues
}

/** Validate explicitly entered draft fields without requiring the full rule set. */
export function couponTemplateDraftIssues(form = {}) {
  const issues = []
  const type = form.type === '' || form.type == null ? null : Number(form.type)
  const faceEntered = form.faceValue !== '' && form.faceValue != null
  if (faceEntered && type == null) issues.push('请先选择券类型再填写优惠面额')
  if (type != null && ![1, 2, 3].includes(type)) issues.push('券类型选择无效')
  if (faceEntered && type != null) {
    const face = Number(form.faceValue)
    if (!Number.isSafeInteger(face) || (type === 1 && (face < 1 || face > 99)) || (type === 2 && face <= 0) || (type === 3 && face < 0)) {
      issues.push('已填写的优惠面额与券类型不匹配')
    }
  }
  if (form.thresholdAmount !== '' && form.thresholdAmount != null && (!Number.isSafeInteger(Number(form.thresholdAmount)) || Number(form.thresholdAmount) < 0)) issues.push('使用门槛不能为负或小数')
  if (form.scopeType !== '' && form.scopeType != null && ![1, 2, 3, 4].includes(Number(form.scopeType))) issues.push('适用范围选择无效')
  if (form.scopeIdsJson && (form.scopeType === '' || form.scopeType == null)) issues.push('请先选择适用范围再填写范围 ID')
  if (form.scopeIdsJson && form.scopeType !== '' && form.scopeType != null) {
    try {
      const ids = JSON.parse(form.scopeIdsJson)
      if (!Array.isArray(ids) || ids.length === 0 || !ids.every(id => /^[1-9]\d*$/.test(String(id)))) throw new Error()
    } catch { issues.push('适用范围 ID 须为非空数字数组') }
  }
  if (form.maxDiscount !== '' && form.maxDiscount != null && (!Number.isSafeInteger(Number(form.maxDiscount)) || Number(form.maxDiscount) < 0)) issues.push('折扣封顶金额不能为负或小数')
  for (const field of ['excludeCombo', 'stackable']) if (form[field] !== '' && form[field] != null && ![0, 1].includes(Number(form[field]))) issues.push(field === 'excludeCombo' ? '套餐规则选择无效' : '叠加规则选择无效')
  if (form.receiveLimit !== '' && form.receiveLimit != null && (!Number.isInteger(Number(form.receiveLimit)) || Number(form.receiveLimit) <= 0)) issues.push('每人限领至少为 1')
  if (form.totalQuantity !== '' && form.totalQuantity != null && (!Number.isSafeInteger(Number(form.totalQuantity)) || Number(form.totalQuantity) < 0)) issues.push('发放总量不能为负或小数')
  if (form.validType !== '' && form.validType != null && ![1, 2].includes(Number(form.validType))) issues.push('有效期方式选择无效')
  if (form.validType === '' || form.validType == null) {
    if (form.validDays !== '' && form.validDays != null) issues.push('请先选择有效期方式再填写有效天数')
    if (form.startAt || form.endAt) issues.push('请先选择有效期方式再填写时间')
  } else if (Number(form.validType) === 1) {
    try {
      if (form.startAt) normalizeLocalDateTime(form.startAt)
      if (form.endAt) normalizeLocalDateTime(form.endAt)
      if (form.startAt && form.endAt && normalizeLocalDateTime(form.endAt) <= normalizeLocalDateTime(form.startAt)) throw new Error()
    } catch { issues.push('固定有效期必须是有效且递增的本地时间') }
  } else if (form.validDays !== '' && form.validDays != null && (!Number.isInteger(Number(form.validDays)) || Number(form.validDays) <= 0)) issues.push('领取后有效天数必须大于 0')
  return [...new Set(issues)]
}

/** Translate persisted inactive sentinels back to truly unconfigured editor values. */
export function normalizeCouponTemplateForEditor(row = {}) {
  const normalized = { ...row }
  const missing = {
    type: [0], faceValue: [-1], thresholdAmount: [-1], scopeType: [0], excludeCombo: [-1],
    validType: [0], receiveLimit: [0], totalQuantity: [-1], stackable: [-1],
  }
  for (const [field, sentinels] of Object.entries(missing)) {
    if (row[field] == null || row[field] === '' || sentinels.includes(Number(row[field]))) normalized[field] = ''
  }
  return normalized
}

/** Convert the editor's string-backed controls to the exact optional write shape. */
export function buildCouponEditorPayload(form = {}) {
  const value = { ...form, name: String(form.name || '').trim() }
  for (const key of NUMERIC_FORM_FIELDS) {
    if (value[key] === '' || value[key] == null) {
      delete value[key]
      continue
    }
    const number = Number(value[key])
    if (Number.isSafeInteger(number)) value[key] = number
  }
  if (value.scopeIdsJson) {
    try { value.scopeIdsJson = JSON.stringify(JSON.parse(value.scopeIdsJson)) } catch { /* validation remains in the page */ }
  } else delete value.scopeIdsJson

  if (Number(value.validType) === 1 && value.status === 1) {
    value.validDays = null
    for (const key of ['startAt', 'endAt']) {
      if (value[key]) value[key] = `${value[key].length === 16 ? `${value[key]}:00` : value[key]}`
      else value[key] = null
    }
  } else if (Number(value.validType) === 2 && value.status === 1) {
    value.startAt = null
    value.endAt = null
  } else {
    for (const key of ['validDays', 'startAt', 'endAt']) {
      if (!value[key]) delete value[key]
      else if (key === 'startAt' || key === 'endAt') value[key] = `${value[key].length === 16 ? `${value[key]}:00` : value[key]}`
    }
  }
  if (value.status === 0) {
    if (value.excludeCombo === undefined) value.excludeCombo = 1
    if (value.receiveLimit === undefined) value.receiveLimit = 1
    if (value.stackable === undefined) value.stackable = 0
  }
  if (value.status === 1 && value.type !== undefined && Number(value.type) !== 1) value.maxDiscount = null
  return value
}

/** Persist a create intent before sending; the same identity cannot silently replace it. */
export function saveCouponIntent(storage, key, intent) {
  if (!storage || typeof storage.getItem !== 'function' || typeof storage.setItem !== 'function' || !key) {
    throw new TypeError('无法安全保存券模板原请求')
  }
  const serialized = JSON.stringify(intent)
  const previous = storage.getItem(key)
  if (previous && previous !== serialized) throw new Error('已有未核对的券模板请求，必须先继续原请求或明确放弃')
  storage.setItem(key, serialized)
}

export function readCouponIntent(storage, key) {
  if (!storage || typeof storage.getItem !== 'function' || !key) return null
  const raw = storage.getItem(key)
  if (!raw) return null
  const intent = JSON.parse(raw)
  if (!intent || typeof intent.requestId !== 'string' || !intent.requestId || !intent.payload
    || typeof intent.payload !== 'object' || typeof intent.payload.name !== 'string'
    || ![0, 1].includes(intent.payload.status)) throw new TypeError('原券模板创建记录结构不完整')
  return intent
}

export function clearCouponIntent(storage, key) {
  if (!storage || typeof storage.removeItem !== 'function' || !key) return false
  storage.removeItem(key)
  return true
}

/** Strict business-field whitelist: never forward ids, counters, merchant or audit fields. */
export function buildCouponTemplatePayload(form = {}) {
  const payload = Object.fromEntries(TEMPLATE_FIELDS
    .filter(key => Object.prototype.hasOwnProperty.call(form, key))
    .map(key => [key, form[key]]))
  for (const key of ['startAt', 'endAt']) {
    if (payload[key] == null || payload[key] === '') continue
    payload[key] = normalizeLocalDateTime(payload[key])
  }
  if (payload.startAt && payload.endAt && payload.endAt <= payload.startAt) {
    throw new TypeError('结束时间必须晚于开始时间')
  }
  return payload
}

export function normalizeLocalDateTime(value) {
  const text = String(value ?? '').trim()
  const match = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2})(?::(\d{2}))?$/.exec(text)
  if (!match) throw new TypeError('时间须使用本地 ISO 日期时间，不带时区')
  const normalized = `${match[1]}:${match[2] || '00'}`
  const [day, time] = normalized.split('T')
  const [year, month, dateOfMonth] = day.split('-').map(Number)
  const [hour, minute, second] = time.split(':').map(Number)
  const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0)
  const monthDays = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]
  if (month < 1 || month > 12 || dateOfMonth < 1 || dateOfMonth > monthDays[month - 1]
    || hour > 23 || minute > 59 || second > 59) {
    throw new TypeError('时间不是有效的本地日期时间')
  }
  return normalized
}

export function epochToShanghaiLocalDateTime(value) {
  const timestamp = Number(value)
  if (!Number.isFinite(timestamp)) return ''
  const date = new Date(timestamp)
  if (!Number.isFinite(date.getTime())) return ''
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  }).formatToParts(date)
  const values = Object.fromEntries(parts.filter(part => part.type !== 'literal').map(part => [part.type, part.value]))
  return `${values.year}-${values.month}-${values.day}T${values.hour}:${values.minute}:${values.second}`
}

function canonical(field, value) {
  if (value == null || value === '') return ''
  if (field === 'startAt' || field === 'endAt') {
    const text = String(value)
    if (/^\d+$/.test(text)) {
      return epochToShanghaiLocalDateTime(text)
    }
    try { return normalizeLocalDateTime(text) } catch { return text }
  }
  if (field === 'scopeIdsJson') {
    try { return JSON.stringify(JSON.parse(value).map(String)) } catch { return String(value) }
  }
  return String(value)
}

export function couponBenefitsChanged(before = {}, after = {}) {
  return BENEFIT_FIELDS.some(key => canonical(key, before[key]) !== canonical(key, after[key]))
}

export function canEditCouponBenefits(row = {}) {
  return Number(row.issuedQuantity || 0) === 0
}

function unwrap(result) {
  if (!result || typeof result !== 'object' || !Object.prototype.hasOwnProperty.call(result, 'data')) {
    throw new TypeError('券模板接口响应缺少 Result.data')
  }
  return result.data
}

export function createCouponApi(transport) {
  if (typeof transport !== 'function') throw new TypeError('createCouponApi requires the shared API transport')

  return Object.freeze({
    async list(params = {}) {
      const data = unwrap(await transport('/admin/coupon/template/list', {
        method: 'GET',
        params: {
          page: params.page ?? 1,
          pageSize: params.pageSize ?? 20,
          ...(params.name ? { name: params.name } : {}),
          ...(params.type != null && params.type !== '' ? { type: params.type } : {}),
          ...(params.status != null && params.status !== '' ? { status: params.status } : {}),
        },
      }))
      if (data == null) return { records: [], total: 0, page: params.page ?? 1, pageSize: params.pageSize ?? 20 }
      if (Array.isArray(data)) throw new TypeError('券模板列表未返回 PageResult 分页结构')
      if (!Array.isArray(data.records) || !Number.isFinite(Number(data.total))) {
        throw new TypeError('券模板列表分页响应格式异常')
      }
      return data
    },
    async create(form, requestId) {
      if (typeof requestId !== 'string' || !requestId.trim()) throw new TypeError('券模板创建必须复用原请求 Idempotency-Key')
      return unwrap(await transport('/admin/coupon/template', {
        method: 'POST',
        idemKey: requestId,
        body: buildCouponTemplatePayload(form),
      }))
    },
    async update(id, form) {
      if (id == null || String(id) === '') throw new TypeError('券模板 ID required')
      return unwrap(await transport(`/admin/coupon/template/${encodeURIComponent(String(id))}`, {
        method: 'PUT',
        body: buildCouponTemplatePayload(form),
      }))
    },
  })
}
