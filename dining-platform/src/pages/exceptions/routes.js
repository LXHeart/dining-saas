export default [
  { path: '/exception-notification-policy', name: 'exception-policy', component: () => import('./ExceptionPolicyPage.vue'), meta: { title: '交易异常提醒政策', code: 'platform:exception:config' } },
  { path: '/exceptions', name: 'exceptions', component: () => import('./ExceptionListPage.vue'), meta: { title: '异常处置', code: 'platform:exception:view', exceptionMode: 'cases' } },
  { path: '/exception-inbox', name: 'exception-inbox', component: () => import('./ExceptionListPage.vue'), meta: { title: '我的站内收件', code: 'platform:exception:view', exceptionMode: 'inbox' } },
  { path: '/exceptions/unbound-sources', name: 'exception-unbound', component: () => import('./ExceptionListPage.vue'), meta: { title: '未绑定来源', code: 'platform:exception:view', exceptionMode: 'unbound' } },
  { path: '/exceptions/:caseNo', name: 'exception-detail', component: () => import('./ExceptionCasePage.vue'), meta: { title: '异常详情', code: 'platform:exception:view' } },
]
