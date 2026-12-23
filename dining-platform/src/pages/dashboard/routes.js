/**
 * F-02 运营看板 · 路由模块（本文件与整个 src/pages/dashboard/ 目录由 F-02 工程师所有）
 * 写法约定见 CONVENTIONS.md §路由模块：default export 路由数组，meta.code = 进入权限点。
 */
export default [
  {
    path: '/dashboard',
    name: 'dashboard',
    component: () => import('./index.vue'),
    meta: { title: '运营看板', code: 'merchant:view' },
  },
]
