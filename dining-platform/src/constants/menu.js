import { LayoutDashboard, Store, Rocket, Package, ReceiptText, ScrollText } from 'lucide-vue-next'

/**
 * 侧栏菜单（prd.md §3 信息架构，菜单项可见性 = 权限点）。
 * 顺序即落地页优先级：登录后落地页 = 第一个有权限的菜单项（F-01 规则 2）。
 *
 * ⚠️ 骨架所有。功能域工程师不改这里——路由在各自 pages/<domain>/routes.js；
 *    若需调整菜单文案/图标，向脚手架负责人提。
 */
export const MENU = [
  { key: 'dashboard', path: '/dashboard', title: '运营看板', code: 'merchant:view', icon: LayoutDashboard, spec: 'F-02' },
  { key: 'merchants', path: '/merchants', title: '商户管理', code: 'merchant:view', icon: Store, spec: 'F-03' },
  { key: 'onboarding', path: '/onboarding', title: '开通流程', code: 'onboard:view', icon: Rocket, spec: 'F-04' },
  { key: 'plans', path: '/plans', title: '套餐管理', code: 'plan:edit', icon: Package, spec: 'F-05' },
  { key: 'bills', path: '/bills', title: '账单计费', code: 'bill:view', icon: ReceiptText, spec: 'F-06' },
  { key: 'exceptions', path: '/exceptions', title: '异常处置', code: 'platform:exception:view', icon: ScrollText, spec: 'IF-A12-14' },
  { key: 'exception-policy', path: '/exception-notification-policy', title: '异常提醒政策', code: 'platform:exception:config', icon: Package, spec: 'IF-A12-15' },
  { key: 'exception-inbox', path: '/exception-inbox', title: '我的站内收件', code: 'platform:exception:view', icon: ReceiptText, spec: 'IF-A12-15' },
  { key: 'logs', path: '/logs', title: '操作日志', code: 'platform:log:view', icon: ScrollText, spec: 'F-07' },
]

/** 平台权限点（doc/09 §2 PL01 响应示例；super 短路放行全部） */
export const PERMISSIONS = [
  'merchant:view',
  'merchant:create',
  'merchant:edit',
  'merchant:disable',
  'merchant:impersonate',
  'plan:edit',
  'onboard:view',
  'onboard:operate',
  'bill:view',
  'bill:operate',
  'platform:log:view',
  'platform:exception:view',
  'platform:exception:handle',
  'platform:exception:config',
]

/** 权限点中文名（无权限空态 / 账号区展示用） */
export const PERMISSION_LABEL = {
  'merchant:view': '查看商户',
  'merchant:create': '创建商户',
  'merchant:edit': '编辑商户',
  'merchant:disable': '停用/启用商户',
  'merchant:impersonate': '代入商户后台',
  'plan:edit': '编辑套餐',
  'onboard:view': '查看开通流程',
  'onboard:operate': '推进/驳回开通',
  'bill:view': '查看账单',
  'bill:operate': '出账/标记收款',
  'platform:log:view': '查看操作日志',
  'platform:exception:view': '查看异常与收件',
  'platform:exception:handle': '处置异常',
  'platform:exception:config': '配置异常提醒及分配',
}
