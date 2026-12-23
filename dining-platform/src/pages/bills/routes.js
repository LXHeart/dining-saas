/**
 * F-06 账单计费 · 路由模块（本文件与整个 src/pages/bills/ 目录由 F-06 工程师所有）。
 * 接口：PB01 GET /platform/bill/list（原生分页+筛选）、PB02 POST /platform/bill/generate（幂等 72h）、
 *       PB03 POST /platform/bill/{id}/paid（状态闸门，重复标记 3000 拒绝）。
 * 出账/标记收款按钮按 bill:operate 权限点 v-if；账单只标收款不改金额（PB 组铁律）。
 * 取消账单后端无置入接口（状态 2 存在但无入口），一期不做。
 */
export default [
  {
    path: '/bills',
    name: 'bills',
    component: () => import('./index.vue'),
    meta: { title: '账单计费', code: 'bill:view' },
  },
]
