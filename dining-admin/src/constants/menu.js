import {
  ChefHat,
  CreditCard,
  Grid2x2,
  LayoutDashboard,
  LayoutGrid,
  Tag,
  Users,
  UtensilsCrossed,
} from '@/icons.js'

/**
 * 菜单 / 导航常量（02-ux-spec.md §1.5 / §8.1）
 * 侧栏（平板 rail / 桌面 full）与手机「更多」抽屉**共用这一份数组**，只换渲染宽度。
 *
 * - code：权限点，路由守卫与入口渲染都只读它（N3：有权限 ≠ 有入口，无权限不渲染）
 *   ★ 权限码与后端 admin_permission 字典逐字对齐（BUG-c7-05，见 constants/permission.js）
 * - group：四个分组，顺序即侧栏顺序（N2：Tab 顺序 ⊆ 侧栏顺序）
 */

export const GROUP_ORDER = ['经营', '会员', '商品', '作业', '设置']

export const MENU = [
  {
    group: '经营',
    items: [
      { key: 'dashboard', code: 'overview:view', label: '经营概览', short: '概览', to: '/dashboard', icon: LayoutDashboard },
      { key: 'daily-check', code: 'report:view', label: '通知对账', short: '对账', to: '/report/daily-check', icon: LayoutDashboard },
      { key: 'exceptions', code: 'exception:view', label: '异常处置', short: '异常', to: '/exceptions', icon: LayoutGrid },
      { key: 'exception-inbox', code: 'exception:view', label: '我的站内收件', short: '收件', to: '/exception-inbox', icon: Users },
      { key: 'report-member', code: 'report:view', label: '会员消费报表', short: '消费报表', to: '/report/member', icon: Users },
    ],
  },
  {
    group: '会员',
    items: [
      // MB01+MB09：C 端自助储值退款已下线，会员资产查询与退款受理统一在商户端
      { key: 'member', code: 'member:view', label: '会员管理', short: '会员', to: '/member', icon: Users },
      { key: 'marketing-coupons', code: 'report:view', label: '券与活动', short: '营销', to: '/marketing/coupons', icon: Tag },
    ],
  },
  {
    group: '商品',
    items: [
      { key: 'dish', code: 'dish:view', label: '菜品管理', short: '菜品', to: '/dish', icon: UtensilsCrossed },
      { key: 'price', code: 'dish:price:edit', label: '改价·售罄', short: '改价', to: '/price', icon: Tag },
      { key: 'home-block', code: 'home:config', label: '店铺装修', short: '装修', to: '/home-block', icon: LayoutGrid },
    ],
  },
  {
    group: '作业',
    items: [
      { key: 'table', code: 'table:operate', label: '桌台', short: '桌台', to: '/table', icon: Grid2x2 },
      // B4/裁定：店长无 KDS（矩阵为「—」），只有超管与后厨
      { key: 'kitchen', code: 'kitchen:view', label: '后厨 KDS', short: 'KDS', to: '/kitchen', icon: ChefHat, kds: true },
    ],
  },
  {
    group: '设置',
    items: [
      { key: 'shop', anyOf: ['overview:view', 'account:manage'], label: '门店与营业', short: '门店', to: '/shop', icon: LayoutGrid },
      { key: 'exception-policy', allOf: ['account:manage','exception:assign'], label: '营业提醒政策', short: '提醒', to: '/exception-notification-policy', icon: LayoutGrid },
      { key: 'account', code: 'account:manage', label: '账号与权限', short: '账号', to: '/account', icon: Users },
      { key: 'table-config', code: 'account:manage', label: '桌台配置', short: '配桌', to: '/table-config', icon: Grid2x2 },
      { key: 'audit', code: 'audit:tenant:view', label: '操作记录', short: '记录', to: '/audit', icon: Users },
      // 支付配置和审计是独立租户动作。
      { key: 'service', code: 'service:view', label: '服务与权益', short: '服务', to: '/service', icon: CreditCard },
      { key: 'pay-config', code: 'pay:config', label: '收款开通', short: '支付', to: '/pay-config', icon: CreditCard },
    ],
  },
]

/** 拍平版（侧栏 / 权限过滤用） */
export const NAV_ITEMS = MENU.flatMap((g) => g.items.map((i) => ({ ...i, group: g.group })))

/** 手机底部 Tab 的前 3 个槽位；第 4 槽恒为「更多」（§1.3 N1） */
export const TAB_SLOTS = ['dashboard', 'dish', 'table']

export const HOME_BY_ROLE = {
  super: '/dashboard',
  manager: '/dashboard',
  cashier: '/table',
  waiter: '/table',
  kitchen: '/kitchen',
}

/**
 * 真实模式首页优先级（BUG-c7-06）：概览 > 桌台 > 后厨。
 * 真实登录只有权限集合、没有角色，按「第一个命中且可见」的偏好项选首页 ——
 * 与 HOME_BY_ROLE 的角色口径一致（店长→概览、收银/服务员→桌台、后厨→KDS）。
 */
export const HOME_PREFERENCE = ['/dashboard', '/table', '/kitchen']

/** 真实模式下账号一个权限都没有时的专用空态页（BUG-c7-06，避免无权限首页死循环） */
export const NO_ACCESS_PATH = '/no-access'

export const ROLE_LABEL = {
  super: '超级管理员',
  manager: '店长',
  cashier: '收银员',
  waiter: '服务员',
  kitchen: '后厨',
}

export const ROLES = ['super', 'manager', 'cashier', 'waiter', 'kitchen']

/** 按 code 过滤出可见菜单（无权限不渲染，N3） */
export function visibleNav(can) {
  return NAV_ITEMS.filter((i) => canAccess(i, can))
}

export function canAccess(item, can) {
  if (Array.isArray(item.allOf)) return item.allOf.length > 0 && item.allOf.every(code => can(code))
  return Array.isArray(item.anyOf) ? item.anyOf.length > 0 && item.anyOf.some(code => can(code)) : !!item.code && can(item.code)
}

/** 可见菜单按分组返回；组内全无权限时连标题都不渲染（§1.5） */
export function visibleGroups(can) {
  return MENU.map((g) => ({ group: g.group, items: g.items.filter((i) => canAccess(i, can)) })).filter(
    (g) => g.items.length > 0,
  )
}

/**
 * 手机底部 Tab（§1.3）：
 * - 取该角色可见页里属于 TAB_SLOTS 的前 3 个
 * - 可见页 >3 时第 4 槽为「更多」；≤3 时不渲染「更多」（N1）
 */
export function pickTabs(can) {
  const visible = visibleNav(can)
  if (visible.length <= 3) return visible
  const preferred = visible.filter((i) => TAB_SLOTS.includes(i.key))
  const tabs = [...preferred, ...visible.filter((i) => !TAB_SLOTS.includes(i.key))].slice(0, 3)
  return [...tabs, { key: 'more', label: '更多', short: '更多', to: '' }]
}

/** 「更多」抽屉里的九宫格：Tab 之外的可见页（§1.4） */
export function pickMore(can) {
  const visible = visibleNav(can)
  const tabKeys = pickTabs(can).map((i) => i.key)
  return visibleGroups(can)
    .map((g) => ({ group: g.group, items: g.items.filter((i) => !tabKeys.includes(i.key)) }))
    .filter((g) => g.items.length > 0)
}
