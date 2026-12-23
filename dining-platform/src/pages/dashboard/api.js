/**
 * F-02 运营看板 · 域内 api 模块（CONVENTIONS.md §1：域内 api 文件放自己目录）
 * 路径写相对 /platform 的部分，client 统一拼前缀 + Bearer token（§3）。
 *
 * PM09（GET /platform/merchant/{id}/stats）是**单商户**经营数据，归 F-03 商户详情页
 * 「经营数据」区块使用（F-03 分册 §2）；看板自身的全部聚合数由 PB04 一次返回
 * （F-02 分册「后端缺口：无」），本页不调 PM09。
 */
import { httpGet } from '@/api/client.js'

/**
 * PB04 平台看板：GET /platform/dashboard/stats（权限 merchant:view，查询不留痕）。
 * 无请求参数（统计窗口固定：GMV/订单/新增会员取近 30 天；ARR 取当前时点）。
 *
 * @returns {Promise<{
 *   gmv30d: number, orderCount30d: number, newMember30d: number,
 *   merchantActive: number, merchantPending: number, merchantDisabled: number,
 *   arrAmount: number,
 *   planDistribution: Array<{ planCode: string, name: string, merchantCount: number }>,
 * }>} 金额字段为 int64 分；merchantActive = status 1正常 + 3历史欠费标记（在营口径）。
 */
export function getDashboardStats() {
  return httpGet('/dashboard/stats')
}

/**
 * PL03 平台操作日志：GET /platform/merchant/logs（权限 platform:log:view）。
 * ⚠️ 路径偏差：清单 /platform/log → 实际 /platform/merchant/logs（doc/09 偏差 #1）。
 * D4 过渡形态：固定返回最近 50 条（id 倒序），无分页/过滤参数——
 * 看板「最近操作摘要」全量拉取后本地截断展示（PRD D4，数据量增长后需接口分页）。
 *
 * @returns {Promise<Array>} PlatformOperationLog 数组
 *   （id/userId/targetId/merchantId 为字符串——后端 Long ID 序列化为字符串，全程按字符串处理）。
 */
export function getRecentLogs() {
  return httpGet('/merchant/logs')
}
