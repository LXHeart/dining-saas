/**
 * F-03 商户管理 · 路由模块（本文件与整个 src/pages/merchants/ 目录由 F-03 工程师所有）
 * 列表 + 详情两级；详情页内操作按钮按 merchant:edit / merchant:disable /
 * merchant:impersonate 等权限点 v-if（见 CONVENTIONS.md §权限按钮）。
 */
export default [
  {
    path: '/merchants/:id/pay-materials',
    name: 'merchant-pay-materials',
    component: () => import('./PayMaterialsPage.vue'),
    meta: { title: '收款审核截图', code: 'merchant:view' },
  },
  {
    path: '/merchants',
    name: 'merchants',
    component: () => import('./index.vue'),
    meta: { title: '商户管理', code: 'merchant:view' },
  },
  {
    path: '/merchants/:id',
    name: 'merchant-detail',
    component: () => import('./detail.vue'),
    meta: { title: '商户详情', code: 'merchant:view' },
  },
]
