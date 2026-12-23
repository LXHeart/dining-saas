/**
 * F-05 套餐与功能开关 · 路由模块（本文件与整个 src/pages/plans/ 目录由 F-05 工程师所有）。
 * 注意：菜单进入权限点是 plan:edit（prd §3）—— 查看与编辑同点，编辑保存走二次确认（PD2）。
 * 接口：PP01 GET /platform/plan/list、PP02 PUT /platform/plan/{code}（路径参数是套餐码，非 id）。
 * 商户级功能开关（PM08）在商户详情页内，属 F-03 目录，不在本路由域。
 */
export default [
  {
    path: '/plans',
    name: 'plans',
    component: () => import('./index.vue'),
    meta: { title: '套餐管理', code: 'plan:edit' },
  },
]
