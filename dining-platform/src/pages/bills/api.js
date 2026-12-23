/**
 * F-06 账单计费域 API（doc/09 §5）
 * - PB01 GET  /platform/bill/list        账单列表（原生分页 page/pageSize + month/merchantId/status 筛选）
 * - 旧账单生成已关闭；历史收款不授予服务权益。
 * - PB03 POST /platform/bill/{id}/paid   标记收款（只改状态不改金额；并发下条件 UPDATE，重复标记 3000 拒绝）
 * - PM01 GET  /platform/merchant/list    商户全量列表（D4 过渡：无分页，仅用于名称映射与筛选下拉）
 *   依赖 merchant:view 权限；只读财务（仅 bill:view）调用会得 2003，页面按降级处理。
 */
import { httpGet, httpPost } from '@/api/client.js'

/**
 * PB01 → PageResult<PlatformBill>：{ page, pageSize, total, records[] }
 * @param {{month?: string, merchantId?: string|number, status?: number, page?: number, pageSize?: number}} q
 */
export function listBills(q = {}) {
  const params = {}
  if (q.month) params.month = q.month
  if (q.merchantId !== '' && q.merchantId !== null && q.merchantId !== undefined) {
    params.merchantId = q.merchantId // int64：按字符串透传，避免精度损失
  }
  if (q.status !== '' && q.status !== null && q.status !== undefined) params.status = q.status
  if (q.page) params.page = q.page
  if (q.pageSize) params.pageSize = q.pageSize
  return httpGet('/bill/list', { params })
}

/** PB03 → 收款后的 PlatformBill（status=1，paidAt/paidBy/remark 已回填） */
export function markBillPaid(billId, remark) {
  const body = remark ? { remark } : {}
  return httpPost(`/bill/${billId}/paid`, body)
}

/** PM01 → Merchant[]（全量，D4：数据量增长后需接口分页） */
export function listMerchants() {
  return httpGet('/merchant/list')
}
