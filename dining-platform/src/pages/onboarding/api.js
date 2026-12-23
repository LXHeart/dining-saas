/**
 * F-04 新商户开通 · 域内 api 模块（接口分册 doc/09 §3 PM03 / §4 PO01–PO04）
 * 路径一律写相对 /platform 的部分，client 统一拼前缀 + Bearer token。
 *
 * ⚠️ 路径偏差（doc/09 附录 #2）：PM03 创建商户实际为 POST /platform/merchant/onboard
 *    （清单原文 POST /platform/merchant），本模块按真实路径调用。
 *
 * 雪花 id 一律 String() 后拼路径（JS 安全整数精度）。
 */
import { httpGet, httpPost } from '@/api/client.js'
import { advanceBody } from './intent.js'

/** IF-AUDIT-015: server-filtered PageResult, never treat a partial page as the full queue. */
export function listOnboarding({ page = 1, pageSize = 20, step = 0 } = {}, options) {
  return httpGet('/onboarding/list', { ...options, params: { page, pageSize, ...(step ? { step } : {}) } })
}

/**
 * PO02 开通详情：GET /platform/onboarding/{id}
 * 详情不限商户状态（运营可查历史商户）；商户不存在抛 ApiError(3000)（client 已 toast）。
 * @returns {Promise<{merchantId:number, merchantNo:string, name:string, merchantStatus:number,
 *   currentStep:number, completed:boolean, blockingReason:string|null,
 *   steps:Array<{step:number, name:string, done:boolean, note:string|null}>}>}
 */
export function getOnboardingDetail(id, options) {
  return httpGet(`/onboarding/${String(id)}`, options)
}

/**
 * IF-CR02-05 / PO03: fixed command, result outcome must be checked.
 */
export function advanceOnboarding(id, intent, options) {
  return httpPost(`/onboarding/${String(id)}/advance`, advanceBody(intent), options)
}

export function getAdvanceResult(id, requestId, options) {
  return httpGet(`/onboarding/${String(id)}/advance-result`, { ...options, params: { requestId } })
}

/**
 * PO04 驳回：POST /platform/onboarding/{id}/reject { reason }
 * 驳回≠删除：status→0、原因入 remark、数据全保留；成功 data:null。
 * 前端必填校验先行；后端兜底 1001「驳回必须填写原因」。
 * @param {string} reason 驳回原因（必填）
 */
export function rejectOnboarding(id, reason) {
  return httpPost(`/onboarding/${String(id)}/reject`, { reason })
}

/**
 * PM03 创建商户（开通流程起点）：POST /platform/merchant/onboard ★路径偏差见文件头
 * 单事务：建商户（status=2 待开通、随机 merchantNo 防枚举）+ 建超管账号（is_super=1）。
 * @param {{name:string, shortName?:string, contactName?:string, adminUsername:string,
 *   adminPassword:string, packageCode?:string, contractMode:"DRAFT_ONLY"}} payload
 * @returns {Promise<{id:number, merchantNo:string, name:string, planCode:string|null,
 *   expireAt:string|null, status:number, createdAt:string}>} 新建 Merchant（字段同 PM01）
 */
export function createMerchant(payload) {
  return httpPost('/merchant/onboard', payload)
}
