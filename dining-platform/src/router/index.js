import { createRouter, createWebHistory } from 'vue-router'
import { getToken } from '@/api/client.js'
import { useAuthStore } from '@/stores/auth.js'

/**
 * 路由表 = 骨架路由 + 各功能域路由模块聚合（CONVENTIONS.md §路由模块）。
 * 功能域工程师只改自己的 pages/<domain>/routes.js，**不改本文件**。
 * 新增功能域时由脚手架负责人在这里加一行 import 并追加到 domainRoutes。
 */
import dashboardRoutes from '@/pages/dashboard/routes.js'
import merchantsRoutes from '@/pages/merchants/routes.js'
import onboardingRoutes from '@/pages/onboarding/routes.js'
import plansRoutes from '@/pages/plans/routes.js'
import billsRoutes from '@/pages/bills/routes.js'
import logsRoutes from '@/pages/logs/routes.js'
import exceptionRoutes from '@/pages/exceptions/routes.js'

const domainRoutes = [
  ...dashboardRoutes,
  ...merchantsRoutes,
  ...onboardingRoutes,
  ...plansRoutes,
  ...billsRoutes,
  ...logsRoutes,
  ...exceptionRoutes,
]

/** 落地页：第一个有权限的菜单项（F-01 规则 2）；store 未就绪时退回 /dashboard */
function homePath() {
  try {
    return useAuthStore().home
  } catch (e) {
    return '/dashboard'
  }
}

/**
 * meta 约定：
 *   title     顶栏标题
 *   code      进入所需权限点（守卫读它 → can() → false 转无权限空态）
 *   noLayout  不套 MainLayout（登录页）
 */
const routes = [
  { path: '/', redirect: () => homePath() },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/pages/login/index.vue'),
    meta: { title: '登录', noLayout: true },
  },
  {
    path: '/session-unavailable',
    name: 'session-unavailable',
    component: () => import('@/pages/common/NoPermission.vue'),
    meta: { title: '账号信息暂不可用' },
  },
  {
    path: '/no-permission',
    name: 'no-permission',
    component: () => import('@/pages/common/NoPermission.vue'),
    meta: { title: '无访问权限' },
  },
  ...domainRoutes,
  { path: '/:pathMatch(.*)*', redirect: () => homePath() },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 }),
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()

  // 1. 未登录一律先去 /login（带跳回地址，F-01 规则 4）；登录页自身放行
  if (to.path !== '/login' && !getToken()) {
    return { path: '/login', query: { redirect: to.fullPath }, replace: true }
  }
  // 2. 已登录访问 /login → 回落地页（浏览器后退不恢复已退出会话靠 client 清 token，F-01 验收）
  if (to.path === '/login') {
    if (getToken()) {
      const restored = await auth.ensureRestored()
      if (!getToken()) return true
      return { path: restored ? auth.home : auth.restoreState === 'forbidden' ? '/no-permission' : '/session-unavailable', replace: true }
    }
    return true
  }

  // 3. 整页刷新后权限是内存态，先等 /platform/me 恢复完成再判（否则首屏无限重定向）
  if (to.path === '/session-unavailable') return true
  const restored = await auth.ensureRestored()
  // me 恢复失败（2001/2002）时 client 已清 token 并硬跳 /login；此处兜底
  if (!getToken()) {
    return { path: '/login', query: { redirect: to.fullPath }, replace: true }
  }

  if (!restored && auth.restoreState !== 'forbidden') {
    return { name: 'session-unavailable', query: { from: to.fullPath }, replace: true }
  }

  // 4. 按 permissions 裁剪：无权限 URL 直达 → 无权限空态（不白屏，F-01 验收 / prd §3）
  if (to.meta.code && !auth.can(to.meta.code)) {
    return { name: 'no-permission', query: { from: to.fullPath }, replace: true }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 平台运营后台` : '点餐 SaaS · 平台运营后台'
})

export default router
