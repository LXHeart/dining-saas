const decimal = (value, positive = false) => typeof value === 'string' && /^(0|[1-9]\d{0,18})$/.test(value)
  && (!positive || value !== '0') && BigInt(value) <= 9223372036854775807n
const requestKey = value => typeof value === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(value)
const fail = () => { throw new Error('原营业日历申请无法核对，请保留记录并联系负责人') }
const fields = (v, names) => v && typeof v === 'object' && !Array.isArray(v) && Object.keys(v).length === names.length && names.every(k => Object.hasOwn(v, k))
const day = value => typeof value === 'string' && /^[1-9]\d{3}-\d{2}-\d{2}$/.test(value) && Number.isFinite(Date.parse(value + 'T00:00:00Z')) && new Date(value + 'T00:00:00Z').toISOString().slice(0, 10) === value
const time = value => typeof value === 'string' && /^([01]\d|2[0-3]):[0-5]\d$/.test(value)
const minutes = value => Number(value.slice(0, 2)) * 60 + Number(value.slice(3))
export const emptyCalendar = () => ({ zone: 'Asia/Shanghai', weekly: Array.from({ length: 7 }, (_, i) => ({ dayOfWeek: i + 1, mode: 'CLOSED', slots: [] })), exceptions: [] })
export function canonicalCalendar(value) {
  if (!fields(value, ['zone', 'weekly', 'exceptions']) || value.zone !== 'Asia/Shanghai' || !Array.isArray(value.weekly) || value.weekly.length !== 7 || !Array.isArray(value.exceptions) || value.exceptions.length > 366) throw new Error('请明确配置七天规则，日期例外最多366条')
  const seen = new Set()
  const rule = (v, field) => {
    if (!fields(v, [field, 'mode', 'slots']) || !['CLOSED', 'ALL_DAY', 'SLOTS'].includes(v.mode) || !Array.isArray(v.slots)
      || (v.mode === 'SLOTS' ? v.slots.length < 1 || v.slots.length > 8 : v.slots.length !== 0)) throw new Error('每天请选择休业、全天或1–8段营业时间')
    if (field === 'dayOfWeek' ? !Number.isInteger(v[field]) || v[field] < 1 || v[field] > 7 : !day(v[field])) throw new Error('请填写有效的星期或日期')
    const key = field + ':' + v[field]; if (seen.has(key)) throw new Error('星期或例外日期不能重复'); seen.add(key)
    const slots = v.slots.map(s => {
      if (!fields(s, ['start', 'end', 'endDayOffset']) || !time(s.start) || !time(s.end) || ![0, 1].includes(s.endDayOffset)) throw new Error('请填写有效时间，并明确选择当日或次日结束')
      const duration = minutes(s.end) + s.endDayOffset * 1440 - minutes(s.start)
      if (duration <= 0 || duration > 1440) throw new Error('每段时长须大于0且不超过24小时')
      return { start: s.start, end: s.end, endDayOffset: s.endDayOffset }
    }).sort((a, b) => a.start.localeCompare(b.start))
    return { [field]: v[field], mode: v.mode, slots }
  }
  return { zone: 'Asia/Shanghai', weekly: value.weekly.map(v => rule(v, 'dayOfWeek')).sort((a, b) => a.dayOfWeek - b.dayOfWeek), exceptions: value.exceptions.map(v => rule(v, 'date')).sort((a, b) => a.date.localeCompare(b.date)) }
}
async function digest(calendar) {
  if (!globalThis.crypto?.subtle) throw new Error('当前浏览器无法可靠核对日历，请在安全连接中重试')
  const bytes = new TextEncoder().encode(JSON.stringify(canonicalCalendar(calendar)))
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), n => n.toString(16).padStart(2, '0')).join('')
}
export function createCalendarJournal(storage, { environment, tenantId, actorId }) {
  if (!environment || !decimal(tenantId, true) || !decimal(actorId, true)) throw new Error('当前日历管理身份未就绪')
  const scope = JSON.stringify([environment, tenantId, actorId]), prefix = `shop-calendar:v1:${encodeURIComponent(scope)}:`
  function validate(entry) {
    const body = entry?.body
    if (!entry || entry.version !== 1 || entry.scope !== scope || !decimal(entry.target, true) || !/^[a-f0-9]{64}$/.test(entry.calendarHash || '')
      || !fields(body, ['contractVersion', 'requestId', 'expectedResourceVersion', 'expectedCalendarVersion', 'reason', 'calendar'])
      || body.contractVersion !== 1 || !requestKey(body.requestId) || !decimal(body.expectedResourceVersion) || !decimal(body.expectedCalendarVersion)
      || typeof body.reason !== 'string' || !body.reason.trim() || body.reason !== body.reason.trim() || body.reason.length > 500
      || new TextEncoder().encode(JSON.stringify(body)).length > 128 * 1024) fail()
    if (JSON.stringify(canonicalCalendar(body.calendar)) !== JSON.stringify(body.calendar)) fail()
    return entry
  }
  const key = e => prefix + e.target + ':' + e.body.requestId
  function all() {
    const entries = []
    for (let i = 0; i < storage.length; i++) { const k = storage.key(i); if (!k?.startsWith(prefix)) continue; let e; try { e = validate(JSON.parse(storage.getItem(k))) } catch { fail() }; if (key(e) !== k) fail(); entries.push(e) }
    return entries
  }
  function exact(e) { validate(e); if (storage.getItem(key(e)) !== JSON.stringify(e)) fail() }
  function remove(e) { exact(e); storage.removeItem(key(e)); if (storage.getItem(key(e)) !== null) fail() }
  return {
    all, exact, belongs: name => name?.startsWith(prefix),
    async verify(e) { exact(e); if (await digest(e.body.calendar) !== e.calendarHash) fail(); exact(e) },
    async save(target, body) {
      const frozen = JSON.parse(JSON.stringify(body)); frozen.calendar = canonicalCalendar(frozen.calendar); frozen.reason = frozen.reason?.trim()
      const e = validate({ version: 1, scope, target, body: frozen, calendarHash: await digest(frozen.calendar) })
      if (all().some(v => v.target === target)) throw new Error('此店还有日历申请待核对，请先查询原结果')
      if (storage.getItem(key(e)) !== null) fail()
      storage.setItem(key(e), JSON.stringify(e)); exact(e); return e
    },
    complete(e, receipt) {
      exact(e)
      if (!fields(receipt, ['contractVersion', 'operation', 'requestId', 'shopId', 'resourceVersion', 'calendarVersion', 'calendarHash', 'completedAt', 'replayed'])
        || receipt.contractVersion !== 1 || receipt.operation !== 'CALENDAR_SAVE' || receipt.requestId !== e.body.requestId || receipt.shopId !== e.target
        || !decimal(receipt.resourceVersion) || BigInt(receipt.resourceVersion) !== BigInt(e.body.expectedResourceVersion) + 1n
        || !decimal(receipt.calendarVersion) || BigInt(receipt.calendarVersion) !== BigInt(e.body.expectedCalendarVersion) + 1n
        || receipt.calendarHash !== e.calendarHash || !Number.isSafeInteger(receipt.completedAt) || typeof receipt.replayed !== 'boolean') fail()
      remove(e)
    },
    discardRejected(e, code, result) {
      if (![1000, 1001, 3011, 3013, 3014].includes(code) || result?.requestId !== e.body.requestId || result.state !== 'NOT_FOUND' || result.receipt !== null) fail()
      remove(e)
    },
  }
}
export const tradingReason = value => ({ SHOP_ARCHIVED: '已归档 · 不接新单', SHOP_DISABLED: '已停用', SHOP_PAUSED: '人工暂停接单', SHOP_SOURCE_UNVERIFIED: '门店来源待核对', SHOP_STATE_UNVERIFIED: '门店状态待核对', SHOP_CALENDAR_CLOSED: '今日未安排营业', SHOP_OUTSIDE_HOURS: '当前不在营业时段', SHOP_CALENDAR_UNCONFIGURED: '营业日历待配置', SHOP_CALENDAR_INVALID: '营业日历待核对', RESTRICTED_NEW: '服务已限制新增', NOT_STARTED: '服务尚未开始', UNCONFIGURED: '服务配置待完善', MERCHANT_UNAVAILABLE: '商户不可用' })[value] || '接单状态待核对'
export function tradingText(v, target) {
  if (!v || !decimal(v.shopId, true) || v.tradingContractVersion !== 1 || v.shopId !== target || v.zone !== 'Asia/Shanghai' || !decimal(v.calendarVersion)
    || !Number.isSafeInteger(v.evaluatedAt) || !['OPENED', 'ARCHIVED', 'UNVERIFIED'].includes(v.lifecycle)
    || typeof v.canAcceptNewOrder !== 'boolean' || v.businessDate !== null || v.businessDayStatus !== 'UNCONFIGURED'
    || !['ACTIVE', 'UNCONFIGURED', 'INVALID'].includes(v.calendarStatus) || !['OPEN', 'CLOSED', 'OUTSIDE_HOURS', 'UNCONFIGURED', 'INVALID'].includes(v.scheduleState)) return '接单状态待核对'
  if (v.nextBoundaryAt !== null && (!Number.isSafeInteger(v.nextBoundaryAt) || v.nextBoundaryAt <= v.evaluatedAt)) return '接单状态待核对'
  if (!v.canAcceptNewOrder) return typeof v.statusReason === 'string' && v.statusReason ? tradingReason(v.statusReason) : '接单状态待核对'
  return v.nextBoundaryAt !== null && v.lifecycle === 'OPENED' && v.businessStatus === 1 && v.statusReason === null && v.calendarStatus === 'ACTIVE' && v.calendarVersion !== '0' && v.scheduleState === 'OPEN' && day(v.scheduleDate) ? '正在接单' : '接单状态待核对'
}
export const calendarFailure = e => ['AbortError', 'TimeoutError'].includes(e?.name) ? '等待响应超时，结果尚未确认；原申请已保留，请查询原结果' : e instanceof TypeError ? '网络连接中断，结果尚未确认；请查询原申请' : ({ 1000: '规则不符合要求，请核对日期、时段和跨夜设置', 1001: '请补齐必填内容', 2003: '当前账号无权操作此门店，原申请已保留', 3013: '日历或原申请待核对，请查询原结果并联系负责人', 3014: '门店或日历版本已变化，请先核对原申请' })[e?.code] || e?.message || '结果暂时无法确认，请查询原申请'
