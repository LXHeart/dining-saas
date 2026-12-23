/**
 * F-07 操作日志与审计 · 域内 api（CONVENTIONS.md §1：域内 api 文件放自己目录）
 * ============================================================================
 * - PL03 平台操作日志：⚠️ 路径偏差（doc/09 §2 PL03 / 附录 #1）——清单 `GET /platform/log`
 *   → 实际 `GET /platform/merchant/logs`，挂在商户管理控制器下。
 *   固定返回**最近 50 条**（id 倒序），无分页、无任何过滤参数（PRD D4：前端本地过滤过渡）。
 * - PM01 商户列表：仅用于「被操作商户」列的名称富化（PL03 只回 merchantId 不回名称）。
 *   只在当前账号持有 merchant:view 时调用；失败降级为 #id 展示。
 */
import { httpGet } from '@/api/client.js'

/**
 * PL03 平台操作日志。
 * @returns {Promise<Array>} PlatformOperationLog[]：
 *   { id, userId, module, action, targetType, targetId, merchantId,
 *     impersonate, beforeJson, afterJson, ip, ua, createdAt }（字段见 doc/09 §2 PL03）
 */
export function fetchLogs() {
  return httpGet('/merchant/logs')
}

/**
 * PM01 商户列表（全量，无分页）。仅取 id → name 映射；调用方需自持 merchant:view。
 * @returns {Promise<Array>} Merchant[]：{ id, merchantNo, name, status, ... }
 */
export function fetchMerchantNames() {
  return httpGet('/merchant/list')
}
