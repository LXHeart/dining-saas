// IF-A12-14/15 domain rules. Case, financial facts, delivery and read state stay separate.
export const labels = {
  OPEN: '待认领', CLAIMED: '处理中', WAITING_VERIFICATION: '等待核证', RESOLVED: '已核证关闭',
  REFUND_REVIEW: '退款核查', PAYMENT_REVIEW: '支付核查', ASSET_ADJUSTMENT_REVIEW: '资产调整核查',
  KDS_DELIVERY: '后厨送达', PRINT_DELIVERY: '打印送达', INFO: '提示', WARNING: '警告', CRITICAL: '严重',
  NOT_CONFIGURED: '未配置', QUEUED: '待投递', SENDING: '投递中', ACCEPTED: '渠道已受理', DELIVERED: '已入箱 / 已送达', FAILED: '投递失败', UNKNOWN: '结果未知',
  claim: '认领', release: '释放', assign: '分配', notes: '补充说明', wait: '等待核证', recheck: '再次核证', close: '核证关闭',
  PREPARED: '已受理', HANDOVER_PENDING: '待确认交付', CONFIRMED: '已确认，处理中', COMPLETED: '资金处理完成', LEGACY: '历史计划',
  SHORTFALL: '已完成，获赠积分依法短收', PENDING_REVIEW: '获赠积分待人工核对', WAIVED_LEGACY: '历史规则已豁免', NOT_REQUIRED: '无需回收', RECOVERED: '已回收',
  DISTINCT_PRIMARY_BACKUP_REQUIRED: '需配置不同的主值班与备值班人员', PRIMARY_NOT_ELIGIBLE: '主值班当前无有效处理权限', BACKUP_NOT_ELIGIBLE: '备值班当前无有效处理权限',
  ESCALATION_NOT_CONFIGURED: '未配置未认领升级时限', SEVERITY_NOT_CONFIGURED: '未配置提醒阈值', DUTY_COVERAGE_GAP: '值班时段未覆盖全周', NO_CURRENT_DUTY: '当前时段无值班覆盖', IN_APP_NOT_CONFIGURED: '站内提醒未配置',
}
export const label = value => value == null || value === '' ? '未提供' : labels[value] || String(value)
export const showTime = value => value ? `${String(value).replace('T', ' ')}（上海）` : '未提供'
export const clone = value => JSON.parse(JSON.stringify(value))
export function fen(value) {
  if (!(typeof value === 'number' && Number.isSafeInteger(value) || typeof value === 'string' && /^-?\d+$/.test(value))) return '未提供'
  const n = BigInt(value), abs = n < 0n ? -n : n
  return `${n < 0n ? '-' : ''}¥${abs / 100n}.${String(abs % 100n).padStart(2, '0')}`
}
export function count(value) { return value == null ? '未提供' : typeof value === 'number' && Number.isSafeInteger(value) || typeof value === 'string' && /^\d+$/.test(value) ? `${value} 个` : '数据待核对' }
export const requestId = () => `exception-${crypto.randomUUID()}`
export const owned = (detail, type, id) => !!detail && detail.ownerActorType === type && detail.ownerActorId === String(id)
export function allowed(detail, action, context) {
  if (!detail || detail.status === 'RESOLVED' || !context.can('handle')) return false
  if (action === 'claim') return detail.status === 'OPEN' && detail.ownerActorId == null
  if (action === 'assign') return context.can('assign')
  return ['release', 'notes', 'wait', 'recheck', 'close'].includes(action) && owned(detail, context.actorType, context.actorId()) && (action !== 'close' || detail.canClose === true)
}
export function actionBody(detail, action, reason, targetType, targetId) {
  if (!['claim','release','assign','notes','wait','recheck','close'].includes(action)) throw Error('不支持的处置动作')
  const body = { requestId: requestId(), expectedVersion: detail.version }
  if (['release','assign','notes','wait','close'].includes(action)) {
    const text = String(reason || '').trim()
    if (!text || text.length > 500) throw Error('请填写 1–500 字的处置说明或结论')
    body[action === 'close' ? 'conclusion' : 'reason'] = text
  }
  if (action === 'assign') {
    if (!['ADMIN','PLATFORM'].includes(targetType) || !/^[1-9]\d*$/.test(targetId)) throw Error('请选择人员身份并填写有效人员 ID，服务端将核验其权限和范围')
    Object.assign(body, { targetActorType: targetType, targetActorId: targetId })
  }
  return body
}
export function checkedCase(value, no) {
  if (!value || typeof value.caseNo !== 'string' || value.caseNo !== no || !Number.isSafeInteger(value.version) || !Array.isArray(value.timeline) || !value.source || !Array.isArray(value.source.allowedActions)) throw Error('异常详情不完整，请重新读取原工单')
  return value
}
export function observed(detail, intent, context) {
  return detail.timeline.some(event => event.actorType === context.actorType && event.actorId === context.actorId() && event.action === intent.action.toUpperCase() && event.content?.command?.requestId === intent.body.requestId && Object.entries(intent.body).every(([key,value]) => event.content.command[key] === value))
}
export function checkedPage(value, page) {
  if (!value || !Array.isArray(value.records) || value.page !== page || !Number.isSafeInteger(value.total) || value.total < 0) throw Error('分页结果未核对，请重试当前查询')
  return value
}
export function closureGuidance(detail, context) {
  if (detail.status === 'RESOLVED') return '此工单已核证关闭，可查看原来源与处置记录，无需再次完成原业务。'
  if (!context.can('handle')) return '当前账号仅可查看，请由有权负责人核对原业务与关闭条件。'
  if (!detail.ownerActorId) return '工单尚未认领，请先确认处置责任，再核对原来源证据。'
  if (!owned(detail, context.actorType, context.actorId())) return '当前工单由其他人员负责，请联系当前负责人核对与关闭。'
  if (detail.canClose) return '当前服务端核证已满足本人的关闭条件，可核对后关闭。'
  return detail.source?.unknownFacts?.length ? '原来源仍有待核事实，请核对下方缺项；完成原业务后再次核证。' : '原来源的关闭证据尚未核实，请读取最新事实并再次核证。'
}
const sourceResolvedNotice = item => item?.lastErrorCode === 'SOURCE_RESOLVED'
const failedSourceResolvedNotice = item => item?.deliveryState === 'FAILED' && sourceResolvedNotice(item)
export function terminalNotice(item) { return failedSourceResolvedNotice(item) }
export function cancelledNotice(item) { return terminalNotice(item) && item.attemptCount === 0 }
export function noticeDeliveryText(item) {
  if (failedSourceResolvedNotice(item)) {
    if (item.attemptCount === 0) return '来源已解决，通知未发送，已取消'
    if (Number.isSafeInteger(item.attemptCount) && item.attemptCount > 0) return `来源已解决，已有 ${item.attemptCount} 次投递尝试；通知未完成，后续投递已停止并保留历史`
    return item.attemptCount == null ? '来源已解决，投递尝试次数缺失，通知状态待核' : '来源已解决，投递尝试次数无效，通知状态待核'
  }
  return item.channel === 'IN_APP' && item.deliveryState === 'DELIVERED' ? '已入站内箱' : label(item.deliveryState)
}
export function retryableNotice(item, caseStatus) { return caseStatus !== 'RESOLVED' && item?.channel === 'IN_APP' && item.deliveryState === 'FAILED' && Number.isSafeInteger(item.attemptCount) && item.attemptCount >= 0 && !sourceResolvedNotice(item) }
export function returnPath(value, fallback = '/exceptions') {
  return typeof value === 'string' && /^\/(?:exceptions|exception-inbox|report\/daily-check)(?:\/[^?#]*)?(?:\?[^#]*)?$/.test(value) && !value.includes('\\') ? value : fallback
}
export function persist(key, value) {
  if (value == null) { sessionStorage.removeItem(key); return }
  const text = JSON.stringify(value)
  sessionStorage.setItem(key, text)
  if (sessionStorage.getItem(key) !== text) throw Error('原操作保存失败，尚未提交')
}
export function pendingFor(key, no, context) {
  const text = sessionStorage.getItem(key)
  if (!text) return null
  const value = JSON.parse(text)
  if (value.no !== no || value.actorType !== context.actorType || value.actorId !== context.actorId() || !value.body?.requestId || !Number.isSafeInteger(value.body.expectedVersion) || !['claim','release','assign','notes','wait','recheck','close'].includes(value.action)) throw Error('保存的原操作与当前工单不一致，请核对')
  return value
}
export function originalAction(source) {
  const action = source?.allowedActions?.find(row => row.action === 'OPEN_ORIGINAL_REFUND')
  if (!action || action.method !== 'GET' || !action.businessNo || action.businessNo !== source.businessNo || action.path !== `/admin/refund/${action.businessNo}`) return null
  if (action.presentation === 'INLINE_ORIGINAL_PLAN' && action.tableId == null && action.uiPath == null) return action
  if (action.presentation === 'TABLE_REFUND_PAGE' && /^\d+$/.test(action.tableId) && action.uiPath === `/table/${action.tableId}/refund?refundNo=${action.businessNo}`) return action
  return null
}
export function systemRefundAction(source) {
  const action = source?.allowedActions?.find(row => row.action === 'OPEN_SYSTEM_REFUND')
  return action && action.method === 'GET' && typeof action.businessNo === 'string' && action.businessNo
    && action.businessNo === source.businessNo && action.path === `/admin/refund/system/${action.businessNo}`
    && action.presentation === 'INLINE_SYSTEM_PLAN' ? action : null
}
export function systemPlanActions(plan) {
  if (!plan || !Array.isArray(plan.allowedActions)) return []
  const base = `/admin/refund/system/${plan.refundNo}`
  return plan.allowedActions.filter(row => row.action === 'GET' ? row.method === 'GET' && row.path === base
    : plan.origin === 'SYSTEM_LATE_PAYMENT' && row.method === 'POST' && (row.action === 'REFRESH' && row.path === `${base}/refresh`
      || row.action === 'RECOVER' && row.path === `${base}/recover` && Number.isSafeInteger(row.planVersion) && row.planVersion > 0 && row.planVersion === plan.planVersion))
}
export function checkedSystemPlan(value, action) {
  if (!value || value.refundNo !== action.businessNo || typeof value.orderNo !== 'string' || !value.orderNo
    || !['SYSTEM_LATE_PAYMENT', 'LEGACY_UNVERIFIED'].includes(value.origin) || !Array.isArray(value.allowedActions)
    || !Array.isArray(value.blockedReasons) || !systemPlanActions(value).some(row => row.action === 'GET')) throw Error('系统原退款来源或标识未核对，请重新读取')
  if (value.origin === 'LEGACY_UNVERIFIED') return { refundNo: value.refundNo, orderNo: value.orderNo, origin: value.origin, originLabel: '历史来源待核实', allowedActions: systemPlanActions(value), blockedReasons: value.blockedReasons }
  checkedPlan(value, action)
  return value
}
export const refundStatusLabel = status => ({ 0: '处理中', 1: '退款完成', 2: '退款失败' })[status] || '状态待核对'
export const channelStatusLabel = status => ({ SUCCESS: '渠道确认成功', PROCESSING: '渠道处理中', CLOSED: '渠道已关闭', ABNORMAL: '渠道异常', NOT_FOUND: '渠道未查到原号', UNKNOWN: '渠道结果未知', NOT_SENT: '尚未发送' })[status] || status || '渠道状态未提供'
export function checkedPlan(value, action) {
  const amounts = ['refundAmount','wxpayAmount','storedPrincipalAmount','storedGiftAmount','pointAmount','cashAmount']
  if (!value || value.refundNo !== action.businessNo || !Number.isSafeInteger(value.planVersion) || value.planVersion < 1 || amounts.some(key => !Number.isSafeInteger(value[key]) || value[key] < 0)) throw Error('原退款计划标识、版本或金额未核对，禁止执行')
  return value
}
export function planOperations(plan) {
  const ops = ['GET']
  if (plan.executionPhase === 'PREPARED') ops.push('START')
  if (['HANDOVER_PENDING','CONFIRMED'].includes(plan.executionPhase)) ops.push('CONFIRM')
  if (plan.wxpayAmount > 0 && ['CONFIRMED','COMPLETED','FAILED','LEGACY'].includes(plan.executionPhase)) ops.push('REFRESH')
  return ops
}
export function policyForm(value = {}) {
  return { enabled: value.enabled === true, primaryActorId: value.primaryActorId || '', backupActorId: value.backupActorId || '', dutyWindows: clone(value.dutyWindows || []), unclaimedEscalationMinutes: value.unclaimedEscalationMinutes ?? '', severityThreshold: value.severityThreshold || '', channels: [...(value.channels || [])] }
}
export function policyBody(form, revision) {
  if (!Number.isSafeInteger(revision) || revision < 0) throw Error('政策版本未读取')
  const actor = value => { const text = String(value || '').trim(); if (text && !/^[1-9]\d*$/.test(text)) throw Error('人员 ID 必须为有效正整数'); return text || null }
  const primaryActorId = actor(form.primaryActorId), backupActorId = actor(form.backupActorId)
  if (primaryActorId && primaryActorId === backupActorId) throw Error('主值班与备值班必须为不同人员')
  const number = String(form.unclaimedEscalationMinutes ?? '').trim()
  if (number && (!/^\d+$/.test(number) || Number(number) < 1 || Number(number) > 10080)) throw Error('未认领升级时限必须为 1–10080 分钟')
  const severityThreshold = form.severityThreshold || null
  if (severityThreshold && !['INFO','WARNING','CRITICAL'].includes(severityThreshold)) throw Error('提醒阈值不合法')
  if (!Array.isArray(form.dutyWindows) || form.dutyWindows.length > 14) throw Error('最多配置 14 个上海时间值班窗口')
  const dutyWindows = form.dutyWindows.map(row => {
    const weekday = Number(row.weekday), start = String(row.start || ''), end = String(row.end || '')
    if (!Number.isInteger(weekday) || weekday < 1 || weekday > 7 || !/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(start) || !/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(end) && end !== '24:00' || start >= end) throw Error('值班窗口需为周一至周日、开始早于结束；跨午夜请拆为两天，结束可用 24:00')
    return { weekday, start, end }
  })
  if (!Array.isArray(form.channels) || form.channels.some(value => !['IN_APP','WECOM','SMS','PHONE'].includes(value))) throw Error('通知渠道不合法')
  return { expectedRevision: revision, enabled: form.enabled === true, primaryActorId, backupActorId, dutyWindows, unclaimedEscalationMinutes: number ? Number(number) : null, severityThreshold, channels: [...new Set(form.channels)].sort() }
}
export function samePolicy(value, body) {
  const actual = policyBody(policyForm(value), body.expectedRevision)
  return JSON.stringify(actual) === JSON.stringify(body)
}
