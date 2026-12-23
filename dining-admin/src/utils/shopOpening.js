import { validateB1bView } from './openingCheckIntent.js'
import { validateOpeningProfile } from './openingProfileIntent.js'
import { tradingText } from './shopCalendarIntent.js'
export const openingCodes = ['SERVICE','SHOP','MENU','STAFF','TABLE_CONFIG','PAYMENT_CONFIG','FULFILLMENT_SELECTION','OWNER','APP_SUBJECT','APP_CATEGORY_TRADE','APP_PRIVACY_LOGIN','APP_AUTH_RELEASE','PAYMENT_REAL','SCAN_REAL','FULFILLMENT_REAL']
export const openingId = value => typeof value === 'string' && /^[1-9]\d*$/.test(value) && BigInt(value) <= 9223372036854775807n
const time = v => Number.isSafeInteger(v) && v >= 0
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b)
const externalCodes = new Set(openingCodes.slice(8))
const factKeys = { SERVICE:['serviceState','allowed','reason'], SHOP:['lifecycle','profileComplete','calendarStatus'], MENU:['eligibleSkuCount','invalidConfigurationCount','availabilityScope'], STAFF:['activeScopedCount'], TABLE_CONFIG:['enabledCount','invalidCount','scanVerified'], PAYMENT_CONFIG:['configured','validationSource','activeVersion','localStatus'], FULFILLMENT_SELECTION:['mode','scope'], OWNER:['assigned','activeInScope'] }
const fail = () => { throw new Error('开业检查结果需要重新核对') }
export function validateOpening(v, shop, tenant) {
  if (same(v?.supportedOperations,['READ','PROFILE_SAVE','CHECK_RUN','MATERIAL_ADD'])) return validateB1bView(v,shop,tenant)
  const profileEnabled = same(v?.supportedOperations, ['READ','PROFILE_SAVE'])
  if (!openingId(shop) || v?.contractVersion !== 1 || v.shopId !== shop || !time(v.evaluatedAt) || v.zone !== 'Asia/Shanghai'
    || v.localReadiness !== 'UNKNOWN' || v.realReadiness !== 'NOT_VERIFIED' || v.canStartRehearsal !== false
    || v.latestRunId !== null || !profileEnabled && !same(v.supportedOperations, ['READ']) || !same(v.startBlockedReasons, ['CHECK_NOT_SAVED'])
    || !profileEnabled && (v.profile?.version !== '0' || v.profile.ownerState !== 'UNASSIGNED' || v.profile.openingOwnerId !== null || v.profile.fulfillmentMode !== null || v.profile.openingOwnerName !== null || v.profile.updatedAt !== null)
    || !Array.isArray(v.items) || v.items.length !== openingCodes.length || new Set(v.items.map(i => i.code)).size !== openingCodes.length
    || tradingText(v.trading, shop) === '接单状态待核对' || v.trading.evaluatedAt !== v.evaluatedAt) fail()
  validateOpeningProfile(v.profile)
  const sources = values => {
    if (!Array.isArray(values) || !values.length) fail()
    let previous = ''
    for (const s of values) {
      const key = `${s.scopeType}.${s.scopeId}.${s.domain}`
      if (!['TENANT','SHOP'].includes(s.scopeType) || !openingId(s.scopeId) || s.scopeType === 'SHOP' && s.scopeId !== shop
        || !['SERVICE','STAFF','PAYMENT','APP','SHOP','CALENDAR','MENU','TABLE','OWNER','FULFILLMENT','MATERIAL'].includes(s.domain)
        || (s.revision !== null && (!profileEnabled || !openingId(s.revision) || BigInt(s.revision) >= 9223372036854775807n)) || s.coverage !== 'INCOMPLETE' || key <= previous) fail()
      previous = key
    }
  }
  sources(v.sourceVersions)
  const sourceMap = new Map(v.sourceVersions.map(s => [`${s.scopeType}.${s.scopeId}.${s.domain}`,s]))
  for (const i of v.items) {
    const e = i.live, r = i.repair
    if (!openingCodes.includes(i.code) || typeof i.title !== 'string' || !i.title || typeof i.requiredForRehearsal !== 'boolean'
      || i.last !== null || i.effectiveResult !== 'UNKNOWN' || i.effectiveState !== 'UNCHECKED' || !same(i.invalidationReasons, ['CHECK_NOT_SAVED'])
      || !['PASS','FAIL','UNKNOWN'].includes(e?.result) || externalCodes.has(i.code) && e.result !== 'UNKNOWN'
      || !['AVAILABLE','MISSING_CONFIGURATION','INVALID_CONFIGURATION','UNVERIFIED_EXTERNAL','WRITER_UNCOVERED','MATERIAL_RECORDED'].includes(e?.sourceState) || !['LOCAL_FACT','EXTERNAL_VERIFIED','MATERIAL_ONLY','NONE'].includes(e?.evidenceLevel) || e.evaluatedAt !== v.evaluatedAt || e.material !== null
      || e.validUntil !== null && (!time(e.validUntil) || e.validUntil <= v.evaluatedAt)
      || !Array.isArray(e.reasonCodes) || !e.reasonCodes.every(s => typeof s === 'string') || !Array.isArray(e.facts)
      || !r || r.shopId !== shop || typeof r.enabled !== 'boolean' || !['SHOP','SERVICE','MENU','STAFF','TABLE','PAYMENT','APP','OPENING',null].includes(r.routeKey)
      || r.enabled && r.routeKey === 'OPENING' && (!profileEnabled || !['OWNER','FULFILLMENT_SELECTION'].includes(i.code))
      || r.enabled && r.disabledReason !== null || !r.enabled && !['TARGET_PERMISSION_REQUIRED','TARGET_NOT_IMPLEMENTED'].includes(r.disabledReason)) fail()
    const keys = factKeys[i.code] || ['evidenceAvailable']
    if (new Set(e.facts.map(f => f.key)).size !== e.facts.length || e.facts.some(f => !keys.includes(f.key) || !(f.value === null || typeof f.value === 'boolean' || typeof f.value === 'string' || Number.isSafeInteger(f.value) && f.value >= 0))) fail()
    sources(e.sourceVersions)
    if (e.sourceVersions.some(s => !same(s,sourceMap.get(`${s.scopeType}.${s.scopeId}.${s.domain}`)))) fail()
  }
  if (!same(v.requiredForRehearsal, v.items.filter(i => i.requiredForRehearsal).map(i => i.code))) fail()
  return v
}
export function openingDelay(v) {
  const boundaries = [v.trading.nextBoundaryAt, ...v.items.map(i => i.live.validUntil)].filter(time)
  return Math.max(1, Math.min(60000, ...boundaries.map(t => t - v.evaluatedAt)))
}
export const repairRoutes = { SHOP: '/shop', STAFF: '/account', SERVICE: '/service', PAYMENT: '/pay-config' }
export const repairLabels = { SHOP: '门店资料与日历', STAFF: '核对人员授权', SERVICE: '查看服务限制', PAYMENT: '查看支付配置' }
export const openingStatus = { PASS: '本次配置符合', FAIL: '需处理', UNKNOWN: '待核对' }
const reasons = {
  MATERIAL_PENDING:'材料已记录，仍需核验真实结果。', WRITER_UNCOVERED:'部分配置变更尚不能完整跟踪，此检查结果暂为未知。',
  SHOP_PROFILE_INCOMPLETE:'请补齐门店名称、联系电话和地址。', SHOP_CALENDAR_UNCONFIGURED:'尚未保存营业日历。', SHOP_CALENDAR_INVALID:'营业日历记录需要核对。', SHOP_ARCHIVED:'门店已归档，请先核对是否需要恢复。', SHOP_UNVERIFIED:'门店开通来源尚未核实。',
  MENU_EMPTY:'尚无上架且未售罄的候选菜品。', MENU_INVALID_CONFIGURATION:'候选菜单存在无效价格、分类、规格或套餐关联。', MENU_NO_ENABLED_SKU:'候选菜品缺少启用的销售规格。', SKU_SOURCE_UNVERIFIED:'菜品销售规格来源尚未核实。', SPEC_SKU_MAPPING_UNVERIFIED:'规格与销售组合的对应关系尚未核实。',
  STAFF_MISSING:'尚无启用且明确获授权的本店账号。', STAFF_ROLE_UNCONFIGURED:'本店账号尚未配置可用角色权限。', STAFF_AUTHORIZATION_UNVERIFIED:'人员角色与权限关联需要核对。', TABLE_MISSING:'尚无启用的本店桌台。', TABLE_INVALID_CONFIGURATION:'请核对桌号、所属区域和当前桌码入口。',
  PAYMENT_UNCONFIGURED:'尚未配置支付。', PAYMENT_NOT_ACTIVE:'支付配置尚未激活。', PAYMENT_METADATA_INVALID:'支付配置版本或状态异常。', PAYMENT_CONFIGURATION_ERROR:'支付配置处于异常状态。', PAYMENT_FIELDS_MISSING:'支付配置仍缺少必要字段。', PAYMENT_VERIFICATION_REQUIRED:'支付验证记录或证书期限需要重新核对。',
  FULFILLMENT_SIMULATOR_NOT_AVAILABLE:'已保存出餐路径，隔离演练尚未开放。', OWNER_INVALID:'原负责人已失效，请重新选择本店负责人。', FULFILLMENT_NOT_SELECTED:'尚未选择演练出餐路径。', OWNER_UNASSIGNED:'尚未指定开业负责人。', EXTERNAL_EVIDENCE_NOT_VERIFIED:'尚无当前可信的真实链路证据。', CONFIGURATION_READ_LIMIT:'配置数量较多，本次未能完整核对。',
  NOT_STARTED:'服务尚未开始。', RESTRICTED_NEW:'当前服务限制新增业务。', SUSPENDED:'服务已暂停。',
}
export function openingExplanation(item) {
  if (item.live.result === 'PASS') return ({ SERVICE:'当前服务权益允许本店新增订单。', SHOP:'门店资料与已保存的营业日历符合本地要求。', MENU:'菜单结构可用于虚拟快照；库存充足仍需另行核对。', STAFF:'存在启用且具备本店权限的账号。', TABLE_CONFIG:'本地桌台配置完整，真实扫码仍待验证。', PAYMENT_CONFIG:'本地配置结构完整，真实收退款仍待验证。' })[item.code] || '本次读取的配置符合要求。'
  return item.live.reasonCodes.map(code => reasons[code] || '当前配置或服务状态需要进一步核对。').join(' ') || '尚未确认当前配置。'
}
