/**
 * F-03 商户管理 · 域内 api（CONVENTIONS.md §1：域内 api 文件放自己目录）
 * ============================================================================
 * 接口分册：doc/09 §3 商户管理（PM01–PM10）＋§2 PL03（详情页「最近一次代入」）
 * ＋IF009当前服务投影；PP01仅作历史套餐名称参考。
 * 路径一律写相对 /platform 的部分（如 '/merchant/list'），client 拼 /platform
 * 前缀 + Bearer token；统一错误处理见 src/api/client.js。
 *
 * ⚠️ 路径 / 方法偏差（doc/09 附录，以代码为准）：
 *   - PL03 操作日志：清单 GET /platform/log → 实际 GET /platform/merchant/logs；
 *   - PM02 商户不存在返回 code=0 + data:null（不是 3000）——client 不抛错，
 *     fetchMerchant resolve null，页面判空处理（F-03 规则 6）。
 *
 * ⚠️ 权限差异（调用方先 auth.can() 再调，避免无谓的 2003 toast）：
 *   - PP01 需 plan:edit；PL03 需 platform:log:view；
 *   - PM01/PM02/PM09 需 merchant:view；PM04 需 merchant:edit；PM05/PM06 需
 *     merchant:disable；PM10 需 merchant:impersonate；当前合同需 merchant:view。
 */
import { httpGet, httpPost, httpPut } from '@/api/client.js'

/* ---------------- PM 组：商户管理 ---------------- */

/** PM01 商户列表。全量返回（无分页/过滤参数，PRD D4 过渡：前端本地搜索/筛选/分页） */
export function fetchMerchants() {
  return httpGet('/merchant/list')
}

/** PM02 商户详情。不存在时 resolve null（页面判空，勿当 3000 处理） */
export function fetchMerchant(id) {
  return httpGet(`/merchant/${String(id)}`)
}

/**
 * PM04 编辑商户（部分更新语义：只认传入的非 null 字段）。
 * 可编辑字段仅 6 个：name / shortName / contactName / province / city / address；
 * merchantNo / status / planCode / expireAt 从这里改不动（旧商业变更入口已关闭）。
 * @param {object} fields 只传实际改动的字段；空对象 = 无操作、不留痕
 */
export function editMerchant(id, fields, opts) {
  return httpPut(`/merchant/${String(id)}`, fields, opts)
}

/** PM05 停用商户（★ 前端必填原因校验；原因写入 merchant.remark，只改状态不删数据） */
export function disableMerchant(id, reason, opts) {
  return httpPost(`/merchant/${String(id)}/disable`, { reason }, opts)
}

/** PM06 启用商户（原停用原因 remark 不会自动清除） */
export function enableMerchant(id, opts) {
  return httpPost(`/merchant/${String(id)}/enable`, undefined, opts)
}

/** PM09 单商户经营数据（GMV 净口径与商户端报表同源：剔除已退款、按 paid_at 统计） */
export function fetchMerchantStats(id) {
  return httpGet(`/merchant/${String(id)}/stats`)
}

/**
 * PM10 代入查看（★★ 平台层最高危）。前端必填原因校验（后端 1001 兜底）。
 * @returns {Promise<{token: string, tokenType: string, expireMinutes: string}>}
 *   60 分钟临时凭证（token_type=admin_impersonate，仅可访问商户后台 /admin/**）
 */
export function impersonateMerchant(id, reason, opts) {
  return httpPost(`/merchant/${String(id)}/impersonate`, { reason }, opts)
}

/* ---------------- 跨组引用（详情页卡片需要） ---------------- */

/** PP01 套餐列表（含已下架）。需 plan:edit——调用方先 auth.can('plan:edit') */
export function fetchPlans() {
  return httpGet('/plan/list')
}

/** PL03 平台操作日志（固定最近 50 条，id 倒序）。需 platform:log:view——调用方自查权限 */
export function fetchRecentLogs() {
  return httpGet('/merchant/logs')
}

/* ---------------- 展示字典与派生工具（域内共享） ---------------- */

/**
 * 商户状态 → Tag 映射（PD6：1正常=ok / 2待开通=pur / 0停用=中性 / 3历史欠费标记=bad）。
 * 中性态 tag='' 用 .tag 默认灰（平台层不拿蓝色做 info）。
 */
export const MERCHANT_STATUS = {
  0: { label: '停用', tag: '' },
  1: { label: '正常', tag: 'tag--ok' },
  2: { label: '待开通', tag: 'tag--pur' },
  3: { label: '历史欠费标记', tag: 'tag--bad' },
}

/** 状态元信息；未知状态兜底展示码位 */
export function statusMeta(status) {
  return MERCHANT_STATUS[status] || { label: `未知(${status})`, tag: '' }
}

/** 套餐码 → 档位名兜底字典（DDL 13.1 种子；PP01 需 plan:edit，拿不到时用它） */
export const PLAN_FALLBACK_NAMES = { basic: '基础版', pro: '专业版', flagship: '旗舰版' }

/** 套餐名：优先 PP01 实时字典，退 DDL 种子兜底，再退码位本身 */
export function planName(code, plans) {
  if (!code) return '—'
  const hit = Array.isArray(plans) ? plans.find((p) => p.packageCode === code) : null
  return (hit && hit.name) || PLAN_FALLBACK_NAMES[code] || code
}

/**
 * 功能码 → 名称（DDL 13.1 种子口径；未收录的显示码本身——字典以 PP01 featuresJson 为准）。
 * coupon_package=券包（专业版及以上，doc/07 §794）。
 */
export const FEATURE_NAMES = {
  stored_card: '储值卡',
  coupon_package: '券包营销',
  paid_card: '付费会员卡',
  multi_shop: '多门店',
  advanced_report: '高级报表',
}

export function featureName(code) {
  return FEATURE_NAMES[code] || code
}

/** PP01 无权限/加载失败时的功能字典兜底（DDL 13.1 种子并集，展示顺序即此序） */
export const FEATURE_FALLBACK_CODES = [
  'stored_card',
  'coupon_package',
  'paid_card',
  'multi_shop',
  'advanced_report',
]

/** DDL 13.1 种子套餐默认功能（PP01 拿不到时的「套餐内」标注兜底） */
export const PLAN_SEED_FEATURES = {
  basic: [],
  pro: ['stored_card', 'coupon_package'],
  flagship: ['stored_card', 'paid_card', 'multi_shop', 'advanced_report'],
}

/** featuresJson（字符串形式的 JSON 数组）安全解析 → string[]；解析失败给 [] */
export function parseFeaturesJson(raw) {
  if (!raw) return []
  try {
    const v = JSON.parse(raw)
    return Array.isArray(v) ? v.map(String) : []
  } catch (e) {
    return []
  }
}

/**
 * 套餐剩余天数（到期当日算 0 天，向上取整到天）。expireAt 'YYYY-MM-DDTHH:mm:ss'。
 * 负数 = 已到期。列表/详情据此做 ≤30 天临期 warning 高亮（F-03 分册）。
 */
export function daysToExpiry(expireAt) {
  if (!expireAt) return null
  const t = new Date(expireAt).getTime()
  if (Number.isNaN(t)) return null
  return Math.ceil((t - Date.now()) / 86400000)
}

/** PL03 beforeJson/afterJson（JSON 字符串）安全解析；失败返回 null（列预留 JSON 类型） */
export function parseLogJson(raw) {
  if (raw == null || raw === '') return null
  try {
    return JSON.parse(raw)
  } catch (e) {
    return null
  }
}

/** IF009: current immutable-contract projection; never derived from legacy fields. */
export function fetchEntitlements(id) {
  return httpGet(`/merchant/${encodeURIComponent(String(id))}/entitlements`)
}
