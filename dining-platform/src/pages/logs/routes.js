/**
 * F-07 操作日志与审计 · 路由模块（本文件与整个 src/pages/logs/ 目录由 F-07 工程师所有）。
 * ⚠️ PL03 实际路径是 GET /platform/merchant/logs（doc/09 附录 #1 路径偏差），固定最近 50 条。
 */
export default [
  {
    path: '/logs',
    name: 'logs',
    component: () => import('./index.vue'),
    meta: { title: '操作日志', code: 'platform:log:view' },
  },
]
