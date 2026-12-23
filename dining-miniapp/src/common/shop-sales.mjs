const messages = {
  SHOP_CALENDAR_CLOSED: '本店今日未安排营业，原订单仍可查询',
  SHOP_OUTSIDE_HOURS: '当前不在本店营业时段，原订单仍可查询',
  SHOP_CALENDAR_UNCONFIGURED: '本店营业安排待确认，暂不能新增点餐',
  SHOP_CALENDAR_INVALID: '本店营业安排待核对，请联系店员',
  SHOP_ARCHIVED: '本店已归档，暂停新增点餐；原订单仍可查询或联系店员办理售后',
  SHOP_SOURCE_UNVERIFIED: '本店开通来源待核对，暂不能新增点餐',
  SHOP_STATE_UNVERIFIED: '本店接单状态待核对，请重新读取',
  SHOP_UNAVAILABLE: '本店当前不可接单，请联系店员',
  SHOP_DISABLED: '本店已停用，暂不能新增点餐',
  SHOP_PAUSED: '本店暂停接单，原订单仍可查询',
  RESTRICTED_NEW: '本店当前服务已限制新增点餐',
  NOT_STARTED: '本店点餐服务尚未开始',
  ENDED: '本店点餐服务已结束，原订单仍可查询',
  UNCONFIGURED: '本店点餐服务尚未配置完成',
  MERCHANT_UNAVAILABLE: '本店当前不可访问',
  SOURCE_CONFLICT: '本店服务配置待核对',
  CAPABILITY_DISABLED: '本店当前未开放新增点餐'
}

const version = value => typeof value === 'string' && /^(0|[1-9]\d{0,18})$/.test(value)
  && (value.length < 19 || value <= '9223372036854775807')
const date = value => typeof value === 'string' && /^[1-9]\d{3}-\d{2}-\d{2}$/.test(value)
  && Number.isFinite(Date.parse(value + 'T00:00:00Z')) && new Date(value + 'T00:00:00Z').toISOString().slice(0, 10) === value
function calendarProjection(v) {
  if (!v || !version(v.shopId) || v.shopId === '0' || v.tradingContractVersion !== 1 || v.zone !== 'Asia/Shanghai' || !version(v.calendarVersion)
    || v.businessDate !== null || v.businessDayStatus !== 'UNCONFIGURED' || !Number.isSafeInteger(v.evaluatedAt)
    || Math.abs(v.evaluatedAt) > 8640000000000000 || typeof v.isOpenNow !== 'boolean'
    || (v.nextBoundaryAt !== null && (!Number.isSafeInteger(v.nextBoundaryAt) || v.nextBoundaryAt <= v.evaluatedAt || Math.abs(v.nextBoundaryAt) > 8640000000000000))) return false
  if (v.calendarStatus === 'UNCONFIGURED' || v.calendarStatus === 'INVALID') return v.scheduleState === v.calendarStatus
    && !v.isOpenNow && !v.canAcceptNewOrder && v.scheduleDate === null && v.nextBoundaryAt === null
    && (v.calendarStatus !== 'UNCONFIGURED' || v.calendarVersion === '0')
  if (v.calendarStatus !== 'ACTIVE' || v.calendarVersion === '0' || !['OPEN', 'CLOSED', 'OUTSIDE_HOURS'].includes(v.scheduleState)) return false
  return v.scheduleState === 'OPEN' ? v.isOpenNow && date(v.scheduleDate) && v.nextBoundaryAt !== null
    : !v.isOpenNow && !v.canAcceptNewOrder && v.scheduleDate === null
}

// Missing or contradictory projection fields never imply that a shop is open.
export function shopSales(v) {
  const lifecycle = ['OPENED', 'ARCHIVED', 'UNVERIFIED'].includes(v?.lifecycle) ? v.lifecycle : 'UNVERIFIED'
  const valid = calendarProjection(v) && lifecycle === v.lifecycle && typeof v.canAcceptNewOrder === 'boolean'
    && Object.prototype.hasOwnProperty.call(v, 'statusReason') && (v.statusReason === null || typeof v.statusReason === 'string' && v.statusReason.length > 0)
  const calendarReasons = { SHOP_CALENDAR_CLOSED: 'CLOSED', SHOP_OUTSIDE_HOURS: 'OUTSIDE_HOURS', SHOP_CALENDAR_UNCONFIGURED: 'UNCONFIGURED', SHOP_CALENDAR_INVALID: 'INVALID' }
  const consistent = !calendarReasons[v?.statusReason] || calendarReasons[v.statusReason] === v.scheduleState
  const allowed = valid && consistent && lifecycle === 'OPENED' && v.canAcceptNewOrder === true
    && v.statusReason === null && v.businessStatus === 1 && v.scheduleState === 'OPEN'
  const reason = allowed ? null : !valid || !consistent ? 'SHOP_STATE_UNVERIFIED'
    : lifecycle === 'ARCHIVED' ? 'SHOP_ARCHIVED' : lifecycle === 'UNVERIFIED' ? 'SHOP_SOURCE_UNVERIFIED'
      : v.canAcceptNewOrder === false && v.statusReason ? v.statusReason : 'SHOP_STATE_UNVERIFIED'
  return { lifecycle, statusReason: reason, canAcceptNewOrder: !!allowed }
}

export function shopSalesMessage(v) {
  const state = shopSales(v)
  return state.canAcceptNewOrder ? '' : messages[state.statusReason] || '本店接单状态待核对，请重新读取'
}

// Only invalidates and requests fresh server state; elapsed client time never grants sales.
export function shopSalesRefreshDelay(v) {
  const delta = Number.isSafeInteger(v?.evaluatedAt) && Number.isSafeInteger(v?.nextBoundaryAt) ? v.nextBoundaryAt - v.evaluatedAt : 60000
  return Math.max(1, Math.min(60000, delta > 0 ? delta : 1))
}
