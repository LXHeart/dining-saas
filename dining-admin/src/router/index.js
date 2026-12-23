import { createRouter, createWebHistory } from 'vue-router'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { USE_MOCK, getToken } from '@/api/index.js'
import { canAccess } from '@/constants/menu.js'

/**
 * 路由骨架 + 权限守卫（02 §1.2 N3 / §8.1）
 * meta：
 *   title    顶部标题栏
 *   code     所需权限点（守卫读它 → can() → false 打回落地页）
 *            ★ 权限码与后端 admin_permission 字典逐字对齐（BUG-c7-05，见 constants/permission.js）
 *   kds      /kitchen 深色全屏作业态
 *   noTabs   手机端不显示底部 Tab 栏（二级页 / KDS）
 *   topBar   brand = 橙渐变（作业态标识）
 *   back     二级页，标题栏显示返回箭头
 *   actionBar 手机内容区预留吸底栏高度。
 *            ⚠ 只能用于**吸底栏常驻**的页面；「选中后才出现」的动态操作条
 *            （如 /table）必须改用页面根节点的 `.has-actionbar` 动态类，
 *            否则要么白留 88px、要么压住最后一行（05 §D5-M3）。
 */
const routes = [
  /**
   * '/' 与兜底路由不能静态 redirect 到 /dashboard（BUG-c7-06）：
   * 无概览权限的账号会被守卫打回 home，而 home 若再指回无权限页就成循环；
   * 且真实模式首页依赖 /admin/me 恢复后的权限集合 —— 全局守卫先 await
   * ensureRestored 再走 per-route beforeEnter，此刻读 perm.home 才是准确的。
   */
  {
    path: '/',
    name: 'root',
    component: () => import('@/pages/dashboard/DashboardPage.vue'), // 永不渲染，beforeEnter 必重定向
    beforeEnter: () => usePermissionStore().home,
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/pages/login/LoginPage.vue'),
    meta: { title: '登录', noLayout: true },
  },
  {
    path: '/dashboard',
    name: 'dashboard',
    component: () => import('@/pages/dashboard/DashboardPage.vue'),
    meta: { title: '经营概览', code: 'overview:view' },
  },
  {
    path: '/dish',
    name: 'dish',
    component: () => import('@/pages/dish/DishPage.vue'),
    meta: { title: '菜品管理', code: 'dish:view' },
  },
  {
    path: '/dish/new', name: 'dish-new', component: () => import('@/pages/dish/DishEditPage.vue'),
    meta: { title: '新建菜品', code: 'dish:price:edit', back: true, noTabs: true, actionBar: true },
  },
  {
    path: '/dish/:id/edit', name: 'dish-edit', component: () => import('@/pages/dish/DishEditPage.vue'),
    meta: { title: '编辑菜品', code: 'dish:price:edit', back: true, noTabs: true, actionBar: true },
  },
  {
    path: '/price',
    name: 'price',
    component: () => import('@/pages/price/PricePage.vue'),
    meta: { title: '改价 · 售罄', code: 'dish:price:edit', actionBar: true },
  },
  {
    path: '/home-block',
    name: 'home-block',
    component: () => import('@/pages/homeBlock/ShopDesignPage.vue'),
    meta: { title: '店铺装修', code: 'home:config' },
  },
  { path: '/home-block/legacy', name: 'home-block-legacy', component: () => import('@/pages/homeBlock/HomeBlockPage.vue'), meta: { title: '原推荐区块', code: 'home:config' } },
  {
    path: '/home-block/new', name: 'home-block-new', component: () => import('@/pages/homeBlock/HomeBlockEditPage.vue'),
    meta: { title: '新建商品推荐', code: 'home:config', back: true, noTabs: true, actionBar: true },
  },
  {
    path: '/home-block/:id/edit',
    name: 'home-block-edit',
    component: () => import('@/pages/homeBlock/HomeBlockEditPage.vue'),
    meta: { title: '编辑区块', code: 'home:config', back: true, noTabs: true, actionBar: true },
  },
  {
    path: '/table-config',
    name: 'table-config',
    component: () => import('@/pages/table/TableConfigPage.vue'),
    meta: { title: '桌台配置', code: 'account:manage' },
  },
  {
    path: '/table',
    name: 'table',
    component: () => import('@/pages/table/TablePage.vue'),
    /**
     * ★ R4（05 §D5-M3）：**刻意不写 `actionBar`**。
     * 桌台的操作条是「选中桌台后」才出现的动态元素，而 meta 是静态的：
     * 写 `true` → 未选中时底部白留 88px；写 `false` → 选中后最后一行被压住。
     * 改为 TablePage 根节点按 `selectedId` 挂 `.has-actionbar` 动态类，
     * 且这是**唯一来源**（meta 与组件类不同时存在，避免两套口径打架）。
     */
    meta: { title: '桌台', code: 'table:operate', topBar: 'brand' },
  },
  {
    path: '/table/settlement',
    name: 'table-settlement',
    component: () => import('@/pages/table/SettlementPage.vue'),
    // 日结为只读经营报表；旧交班写入已关闭，沿 report:view。
    meta: { title: '门店日结', code: 'report:view', back: true, noTabs: true },
  },
  {
    path: '/table/:id/order',
    name: 'table-order',
    component: () => import('@/pages/table/OrderPage.vue'),
    meta: { title: '点单', code: 'table:operate', back: true, noTabs: true, actionBar: true },
  },
  {
    path: '/table/:id/checkout',
    name: 'table-checkout',
    component: () => import('@/pages/table/CheckoutPage.vue'),
    // 后端 settle（AdminOrderController）要求独立结账权限
    meta: { title: '结账', code: 'order:settle', back: true, noTabs: true, actionBar: true },
  },
  {
    path: '/table/:id/refund',
    name: 'table-refund',
    component: () => import('@/pages/table/RefundPage.vue'),
    meta: { title: '退款', code: 'order:refund', back: true, noTabs: true, actionBar: true },
  },
  {
    path: '/kitchen',
    name: 'kitchen',
    component: () => import('@/pages/kitchen/KitchenPage.vue'),
    meta: { title: '后厨 KDS', code: 'kitchen:view', kds: true, noTabs: true },
  },
  {
    path: '/member',
    name: 'member',
    component: () => import('@/pages/member/MemberPage.vue'),
    meta: { title: '会员管理', code: 'member:view' },
  },
  {
    path: '/marketing/coupons',
    name: 'marketing-coupons',
    component: () => import('@/pages/marketing/CouponPage.vue'),
    meta: { title: '券与活动', code: 'report:view' },
  },
  {
    path: '/member/:id/assets', name: 'member-assets',
    component: () => import('@/pages/member/MemberAssetPage.vue'),
    meta: { title: '会员资产流水', code: 'member:asset:view', back: true, noTabs: true },
  },
  {
    path: '/member/asset-adjustments', name: 'member-adjustments',
    component: () => import('@/pages/member/AssetAdjustmentListPage.vue'),
    meta: { title: '资产调整申请', code: 'member:asset:view', back: true, noTabs: true },
  },
  {
    path: '/member/:id/asset-adjustments/new', name: 'member-adjustment-new',
    component: () => import('@/pages/member/AssetAdjustmentPage.vue'),
    meta: { title: '新资产调整', code: 'member:asset:adjust', back: true, noTabs: true },
  },
  {
    path: '/member/asset-adjustments/:no', name: 'member-adjustment-detail',
    component: () => import('@/pages/member/AssetAdjustmentPage.vue'),
    meta: { title: '资产调整详情', code: 'member:asset:view', back: true, noTabs: true },
  },
  {
    path: '/member/asset-adjustment-policy', name: 'member-adjustment-policy',
    component: () => import('@/pages/member/AssetAdjustmentPolicyPage.vue'),
    meta: { title: '资产调整政策', code: 'member:asset:view', back: true, noTabs: true },
  },
  {
    path: '/audit', name: 'audit', component: () => import('@/pages/account/AuditPage.vue'),
    meta: { title: '全商户操作记录', code: 'audit:tenant:view' },
  },
  {
    path: '/account',
    name: 'account',
    component: () => import('@/pages/account/AccountPage.vue'),
    /**
     * /account/matrix 是**深链别名**，不是第二个页面（§2.7 定稿）：
     * 它渲染同一个 AccountPage 并激活「角色权限」Segment —— 原地渲染是主路径，
     * 路由只作可分享的入口（账号详情的「查看权限矩阵」、外部链接直达）。
     * 静态路径排在 /account/:id 之前，不会被 :id 吃掉。
     */
    alias: '/account/matrix',
    meta: { title: '账号与权限', code: 'account:manage' },
  },
  {
    path: '/account/:id',
    name: 'account-detail',
    component: () => import('@/pages/account/AccountDetailPage.vue'),
    meta: { title: '账号详情', code: 'account:manage', back: true, noTabs: true },
  },
  { path: '/shop/:id/opening', name: 'shop-opening', component: () => import('@/pages/shop/ShopOpeningPage.vue'), meta: { title: '开业检查', code: 'account:manage', identityOnly: true, back: true, noTabs: true } },
  { path: '/service', name: 'service', component: () => import('@/pages/service/ServicePage.vue'), meta: { title: '服务与权益', code: 'service:view' } },
  { path: '/shop', name: 'shop', component: () => import('@/pages/shop/ShopPage.vue'), meta: { title: '门店与营业', anyOf: ['overview:view', 'account:manage'], identityOnly: true } },
  {
    path: '/pay-config',
    name: 'pay-config',
    component: () => import('@/pages/pay/PayOnboardingPage.vue'),
    // 支付配置使用独立租户动作，门店范围和账号管理权不隐式授予。
    meta: { title: '收款开通', code: 'pay:config', actionBar: true },
  },
  {
    // 专用空态页（BUG-c7-06）：真实登录后一个权限都没有的账号落在这里，不再循环重定向
    path: '/no-access',
    name: 'no-access',
    component: () => import('@/pages/noAccess/NoAccessPage.vue'),
    meta: { title: '无可用权限', noTabs: true },
  },

  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/pages/dashboard/DashboardPage.vue'), // 永不渲染，beforeEnter 必重定向
    beforeEnter: () => usePermissionStore().home,
  },
]

// 开发演示路由只注册在 Vite dev 模式；生产包不会暴露演示页入口。
if (import.meta.env.DEV) {
  routes.splice(routes.length - 1, 0, {
    path: '/dev/kitchen-sink',
    name: 'kitchen-sink',
    component: () => import('@/pages/dev/KitchenSink.vue'),
    meta: { title: '组件演示 Kitchen Sink' },
  })
}

routes.push(
  { path: '/exception-notification-policy', name: 'exception-policy', component: () => import('@/pages/exceptions/ExceptionPolicyPage.vue'), meta: { title: '营业提醒政策', allOf: ['account:manage','exception:assign'] } },
  { path: '/report/daily-check', name: 'daily-check', component: () => import('@/pages/exceptions/DailyCheckPage.vue'), meta: { title: '通知对账', code: 'report:view' } },
  { path: '/report/daily-check/:checkId', name: 'daily-check-sources', component: () => import('@/pages/exceptions/DailyCheckPage.vue'), meta: { title: '对账来源', code: 'report:view', back: true, noTabs: true } },
  { path: '/exception-sources/:sourceType/:sourceId', name: 'exception-source', component: () => import('@/pages/exceptions/ExceptionSourcePage.vue'), meta: { title: '异常来源', anyOf: ['report:view','exception:view'], back: true, noTabs: true } },
  { path: '/exceptions', name: 'exceptions', component: () => import('@/pages/exceptions/ExceptionListPage.vue'), meta: { title: '异常处置', code: 'exception:view', exceptionMode: 'cases' } },
  { path: '/exception-inbox', name: 'exception-inbox', component: () => import('@/pages/exceptions/ExceptionListPage.vue'), meta: { title: '我的站内收件', code: 'exception:view', exceptionMode: 'inbox' } },
  { path: '/exceptions/:caseNo', name: 'exception-detail', component: () => import('@/pages/exceptions/ExceptionCasePage.vue'), meta: { title: '异常详情', code: 'exception:view', back: true, noTabs: true } },
)

routes.push({ path: '/report/member', name: 'report-member', component: () => import('@/pages/report/MemberReportPage.vue'), meta: { title: '会员消费报表', code: 'report:view' } })

const contextPolicy = {
  'exception-policy': 'MANAGEMENT', exceptions: 'AGGREGATE', 'daily-check': 'AGGREGATE', 'daily-check-sources': 'AGGREGATE', 'exception-source': 'OBJECT', 'exception-detail': 'OBJECT', 'exception-inbox': 'AGGREGATE',
  dashboard: 'AGGREGATE', dish: 'SHOP', 'dish-new': 'SHOP_EDIT', 'dish-edit': 'SHOP_EDIT', price: 'SHOP', 'home-block': 'SHOP', 'home-block-legacy': 'SHOP', 'home-block-new': 'SHOP_EDIT', 'home-block-edit': 'SHOP_EDIT',
  table: 'SHOP', 'table-config': 'SHOP', 'table-settlement': 'SHOP', 'table-order': 'OBJECT', 'table-checkout': 'OBJECT', 'table-refund': 'OBJECT',
  kitchen: 'SHOP', 'report-member': 'AGGREGATE', member: 'TENANT_SHARED', 'member-assets': 'TENANT_SHARED', audit: 'TENANT_AUDIT',
  'member-adjustments': 'TENANT_SHARED', 'member-adjustment-new': 'TENANT_SHARED', 'member-adjustment-detail': 'TENANT_SHARED', 'member-adjustment-policy': 'TENANT_SHARED',
  account: 'MANAGEMENT', 'account-detail': 'MANAGEMENT', shop: 'MANAGEMENT', 'shop-opening': 'MANAGEMENT', 'pay-config': 'TENANT_CONFIG', service: 'TENANT_SERVICE',
}
for (const route of routes) route.meta = { ...route.meta, shopContext: contextPolicy[route.name] || 'NONE' }

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 }),
})

router.beforeEach(async (to) => {
  const perm = usePermissionStore()
  const toast = useToastStore()

  // R07：真实模式下未登录一律先去 /login（带跳回地址）；登录页自身放行
  if (!USE_MOCK && to.path !== '/login' && !getToken()) {
    return { path: '/login', query: { redirect: to.fullPath }, replace: true }
  }

  // 整页刷新后权限是内存态，先等 /admin/me 恢复完成再判（否则会被无限重定向卡死首屏）。
  // ★ 必须放在「已登录访问 /login → home」之前：home 依赖恢复后的权限集合（BUG-c7-06）
  try { await perm.ensureRestored() } catch {
    if (!getToken()) return { path: '/login', replace: true }
    // Keep a reachable login screen when me cannot be restored; do not apply stale permissions.
    return to.path === '/login' ? true : { path: '/login', query: { restore: 'failed' }, replace: true }
  }

  if (!USE_MOCK && to.path === '/login' && getToken() && !to.query.restore) {
    return { path: perm.home, replace: true }
  }

  // 无权限：不渲染入口之外，路由层再兜一道（N3）。
  // home 由可见权限推导（store），必落在有权限的页面或无 code 的 /no-access，不会再循环
  if ((to.meta.code || to.meta.anyOf || to.meta.allOf) && !canAccess(to.meta, perm.can)) {
    toast.error('没有访问权限')
    return { path: perm.home, replace: true }
  }
  return true
})

export default router
