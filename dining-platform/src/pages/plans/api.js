/**
 * F-05 套餐域 API（doc/09 §5）
 * - PP01 GET  /platform/plan/list       套餐列表（含已下架；字典表无分页，量小可接受）
 * - 旧套餐编辑已关闭；仅保留历史模板查询。
 *   注意路径参数是套餐码 packageCode（basic/pro/flagship），不是数字 id。
 */
import { httpGet } from '@/api/client.js'

/** PP01 → SaasPackage[]（按 sort 升序，含 status=0 已下架） */
export function listPlans() {
  return httpGet('/plan/list')
}

