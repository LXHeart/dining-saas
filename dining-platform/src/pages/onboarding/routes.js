/**
 * F-04 新商户开通 · 路由模块（本文件与整个 src/pages/onboarding/ 目录由 F-04 工程师所有）
 * 推进/驳回按钮按 onboard:operate 权限点 v-if；第 2/3 步必须商户自助（PO03 错误表）。
 */
export default [
  {
    path: '/onboarding',
    name: 'onboarding',
    component: () => import('./index.vue'),
    meta: { title: '开通流程', code: 'onboard:view' },
  },
]
