import { ADJUSTMENT_STATUS, fenText } from './memberAsset.js'

export const ADJUSTABLE = Object.freeze({ POINT: '积分', PRINCIPAL: '储值本金', GIFT: '赠送金' })
export const cloneAdjustment = value => JSON.parse(JSON.stringify(value))
export const emptyAdjustment = () => ({ kind: 'POINT', direction: 'increase', amount: '', reason: '', relatedBizNo: '', evidenceText: '' })
export function adjustmentNoWriteRejection(value) {
  if (value?.code !== 3000 || typeof value.message !== 'string') return false
  if (['SNAPSHOT_CHANGED：请重新预览','CAPABILITY_NOT_CONFIGURED：政策数据待核'].includes(value.message)) return true
  const codes = new Set(['CAPABILITY_NOT_CONFIGURED','APPLICANT_NOT_ELIGIBLE','NO_VALID_DISTINCT_REVIEWER','LIMIT_NOT_CONFIGURED','LIMIT_EXCEEDED','ACCOUNT_DISABLED','ACCOUNT_DATA_INVALID','ACCOUNT_FROZEN','BALANCE_OUT_OF_RANGE','ACCOUNT_VERSION_EXHAUSTED','LEDGER_MISMATCH'])
  return value.message.split(',').every(code => codes.has(code))
}
export function adjustmentExceptionReturn(value) {
  if (typeof value !== 'string' || value.length > 4000 || /[\\#\u0000-\u001f]/.test(value)) return null
  const match = value.match(/^\/exceptions\/(EC\d+)(?:\?([^#]*))?$/)
  if (!match) return null
  const params = new URLSearchParams(match[2] || '')
  if ([...params.keys()].some(key => key !== 'returnTo') || params.getAll('returnTo').length > 1) return null
  const back = params.get('returnTo')
  if (back != null) {
    if (/[\\#\u0000-\u001f]/.test(back) || !/^\/(?:exceptions|exception-inbox|report\/daily-check(?:\/[1-9]\d*)?)(?:\?[^#]*)?$/.test(back)) return null
    const filters = new URLSearchParams(back.split('?')[1] || '')
    const allowed = ['shopId','type','status','severity','orderNo','dateStart','dateEnd','mine','page','pageSize','readState','deliveryState','channel','returnTo']
    if ([...filters.keys()].some(key => !allowed.includes(key) || filters.getAll(key).length > 1)) return null
    // A daily source view can itself carry the originating daily-list filters.
    const dailyBack = filters.get('returnTo')
    if (dailyBack && (!/^\/report\/daily-check(?:\?[^#]*)?$/.test(dailyBack) || /[\\#\u0000-\u001f]/.test(dailyBack))) return null
    if (dailyBack) {
      const dailyFilters = new URLSearchParams(dailyBack.split('?')[1] || '')
      if ([...dailyFilters.keys()].some(key => !['dateStart','dateEnd','shopId','page','pageSize'].includes(key) || dailyFilters.getAll(key).length > 1)) return null
    }
  }
  return { path: value, caseNo: match[1] }
}
export function adjustmentAmount(text, kind, allowZero = false) {
  const value = String(text).trim(), money = kind !== 'POINT'
  if (!ADJUSTABLE[kind] || !(money ? /^\d+(\.\d{1,2})?$/ : /^\d+$/).test(value)) throw new Error(money ? '金额请输入元，最多两位小数' : '积分请输入整数')
  const [whole, fraction = ''] = value.split('.')
  const integer = BigInt(whole) * (money ? 100n : 1n) + (money ? BigInt(fraction.padEnd(2, '0')) : 0n)
  if (integer > BigInt(Number.MAX_SAFE_INTEGER) || (allowZero ? integer < 0n : integer <= 0n)) throw new Error('数量须为可安全表示的正数')
  return Number(integer)
}
export function adjustmentContent(form) {
  const amount = adjustmentAmount(form.amount, form.kind)
  if (!['increase', 'decrease'].includes(form.direction)) throw new Error('请选择增加或扣减')
  const reason = form.reason.trim(), relatedBizNo = form.relatedBizNo.trim()
  const evidenceRefs = form.evidenceText.split('\n').map(value => value.trim()).filter(Boolean)
  if (!reason || reason.length > 500 || !relatedBizNo || relatedBizNo.length > 64) throw new Error('请填写原因（1–500字）和关联业务号（1–64字）')
  if (evidenceRefs.length > 10 || evidenceRefs.some(value => value.length > 500 || value.includes('://'))) throw new Error('最多10条内部引用或说明，每条不超过500字，不填写外部链接')
  return { kind: form.kind, delta: form.direction === 'increase' ? amount : -amount, reason, relatedBizNo, evidenceRefs }
}
export function formFromAdjustment(detail) {
  return { kind: detail.kind, direction: detail.delta >= 0 ? 'increase' : 'decrease', amount: detail.kind === 'POINT' ? String(Math.abs(detail.delta)) : fenText(Math.abs(detail.delta)), reason: detail.reason || '', relatedBizNo: detail.relatedBizNo || '', evidenceText: (detail.evidenceRefs || []).join('\n') }
}
export function adjustmentDetail(value, memberId = null, no = null) {
  if (!value || !value.applicationNo || !ADJUSTABLE[value.kind] || !ADJUSTMENT_STATUS[value.status] || !Number.isSafeInteger(value.version) || value.version < 0
    || !Number.isSafeInteger(value.delta) || value.delta === 0 || !value.memberId || !value.applicantId || !Array.isArray(value.events)
    || memberId != null && String(value.memberId) !== String(memberId) || no != null && value.applicationNo !== no) throw new Error('申请详情或对象不一致，请查询原申请')
  return value
}
export function adjustmentStatus(value) {
  if (value?.status === 'SUCCEEDED' && !(value.flowId && value.executedAt && Number.isSafeInteger(value.before) && Number.isSafeInteger(value.after) && value.after - value.before === value.delta)) return '成功记录证据不完整，请核对原申请流水'
  return ADJUSTMENT_STATUS[value?.status] || '结果待确认，请查询原申请'
}
export function verifiedAdjustmentPreview(value, content) {
  return ['ABSENT', 'PRESENT'].includes(value.accountState) && value.status === 1
    && Number.isSafeInteger(value.before) && Number.isSafeInteger(value.after) && value.before >= 0 && value.after >= 0
    && value.after - value.before === content.delta && value.balances?.[content.kind] === value.before
    && Object.values(value.balances || {}).every(balance => Number.isSafeInteger(balance) && balance >= 0)
    && (content.kind === 'POINT' || value.frozen?.principal === 0 && value.frozen?.gift === 0)
}
export function adjustmentGap(code) {
  const labels = { POLICY_DISABLED: '调整政策尚未启用', CAPABILITY_NOT_CONFIGURED: '调整能力尚未配置', NO_VALID_DISTINCT_ACTORS: '缺少两位不同且有权的申请/复核人员', APPLICANT_NOT_ELIGIBLE: '当前账号不具备本政策申请资格', NO_VALID_DISTINCT_REVIEWER: '缺少另一位有权复核人', LIMIT_NOT_CONFIGURED: '当前资产和方向的限额未配置', LIMIT_EXCEEDED: '超过当前调整限额', ACCOUNT_DISABLED: '会员或资产账户已停用', ACCOUNT_FROZEN: '储值账户存在冻结余额', ACCOUNT_DATA_INVALID: '账户数据异常', BALANCE_OUT_OF_RANGE: '扣减后不足或超出整数范围', ACCOUNT_VERSION_EXHAUSTED: '账户版本待处理', LEDGER_MISMATCH: '账户与历史流水不一致，需先核对', SNAPSHOT_CHANGED: '账户快照已变化，请重新预览', AUTHORIZATION_CHANGED: '人员授权已变化，需重新复核', APPLICATION_VERSION_CONFLICT: '申请已更新，请读取原申请', POLICY_VERSION_CONFLICT: '政策已更新，请读取当前版本' }
  if (code?.startsWith('LIMIT_MISSING_')) { const match = code.match(/^LIMIT_MISSING_(POINT|PRINCIPAL|GIFT)_(INCREASE|DECREASE)$/); if (match) return `未配置${ADJUSTABLE[match[1]]}${match[2] === 'INCREASE' ? '增加' : '扣减'}限额` }
  return labels[code] || code || '原因待核对'
}
export function policyBody(form, revision) {
  const ids = text => { const values = text.split(/[\s,，]+/).filter(Boolean); if (values.length > 50 || values.some(value => !/^[1-9]\d*$/.test(value)) || new Set(values).size !== values.length) throw new Error('人员须填写不重复的真实账号编号，最多50位'); return values }
  const limits = {}
  for (const kind of Object.keys(ADJUSTABLE)) { limits[kind] = {}; for (const direction of ['increase', 'decrease']) { const value = form.limits[kind]?.[direction]; limits[kind][direction] = value == null || String(value).trim() === '' ? null : adjustmentAmount(value, kind, true) } }
  if (!Number.isSafeInteger(revision) || revision < 0) throw new Error('政策版本未加载')
  return { enabled: form.enabled === true, applicants: ids(form.applicants), reviewers: ids(form.reviewers), limits, expectedRevision: revision }
}
export function policyForm(value) {
  const limits = {}
  for (const kind of Object.keys(ADJUSTABLE)) { limits[kind] = {}; for (const direction of ['increase', 'decrease']) { const amount = value.limits?.[kind]?.[direction]; if (amount != null && (!Number.isSafeInteger(amount) || amount < 0)) throw new Error('现有政策限额超出可编辑范围，请先核对，不能覆盖为空限额'); limits[kind][direction] = amount != null ? kind === 'POINT' ? String(amount) : fenText(amount) : '' } }
  return { enabled: value.enabled === true, applicants: (value.applicants || []).join(', '), reviewers: (value.reviewers || []).join(', '), limits }
}
