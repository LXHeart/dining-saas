/**
 * 权限点常量与 5 种角色的权限矩阵（02-ux-spec.md §1.2 / §8.1）
 *
 * ★ waiter（服务员）必须显式建模 —— 缺了会被兜底成 cashier，
 *   从而误拿到「结账 / 退款」，属越权（team-lead 定性为安全问题）。
 *
 * ★ 权限码与后端 admin_permission 字典逐字对齐（BUG-c7-05）：
 *   字典见 dining-saas DDL §13.4 + migrate-v4.0.30——
 *   overview:view / dish:view / dish:price:edit / home:config / table:operate /
 *   order:settle / order:refund / kitchen:view / member:view / stored:refund / report:view /
 *   account:manage / kitchen:cancel。
 *   真实登录时 can() 直接对后端下发的 permissions 做 includes 精确匹配，
 *   任何一处拼写分叉（如 dish.view ≠ dish:view）都会让非超管整页不可见。
 */

export const PERM = {
  DASHBOARD: 'overview:view',
  MEMBER: 'member:view',
  MEMBER_ASSET: 'member:asset:view',
  TENANT_AUDIT: 'audit:tenant:view',
  RECONCILE: 'report:view',
  DISH_VIEW: 'dish:view',
  /** 后端把「新增/编辑菜品」与「改价/售罄」合在同一个敏感权限点里（DishController 全部 dish:price:edit） */
  PRICE_EDIT: 'dish:price:edit',
  HOME_EDIT: 'home:config',
  TABLE_ORDER: 'table:operate',
  /** 结账与订单退款独立授权；交接班沿其关闭状态和准入。 */
  CHECKOUT: 'order:settle',
  REFUND: 'order:refund',
  KDS: 'kitchen:view',
  /** K09 取消厨房票：独立权限点，仅 KDS 看板待接单卡使用 */
  KDS_CANCEL: 'kitchen:cancel',
  /** 储值退款：独立敏感权限点（MB 系列） */
  STORED_REFUND: 'stored:refund',
  ACCOUNT: 'account:manage',
  /** 支付配置是独立租户动作，普通账号管理权不含此权限。 */
  PAY_CONFIG: 'pay:config',
  SERVICE_VIEW: 'service:view',
}

const SUPER = [
  PERM.DASHBOARD,
  PERM.MEMBER,
  PERM.RECONCILE,
  PERM.DISH_VIEW,
  PERM.PRICE_EDIT,
  PERM.HOME_EDIT,
  PERM.TABLE_ORDER,
  PERM.CHECKOUT,
  PERM.REFUND,
  PERM.KDS,
  PERM.KDS_CANCEL,
  PERM.STORED_REFUND,
  PERM.ACCOUNT,
  PERM.PAY_CONFIG,
  PERM.SERVICE_VIEW,
]

const MANAGER = [
  PERM.DASHBOARD,
  PERM.MEMBER,
  PERM.RECONCILE,
  PERM.DISH_VIEW,
  PERM.PRICE_EDIT,
  PERM.HOME_EDIT,
  PERM.TABLE_ORDER,
  PERM.CHECKOUT,
  PERM.REFUND,
  // KDS 去掉（矩阵「—」，§11 归档条目 A；后厨角色种子也只有 kitchen:view 一项）
]

const CASHIER = [PERM.DISH_VIEW, PERM.TABLE_ORDER, PERM.CHECKOUT]

/** 服务员：能开台点单、能看菜品（只读），★ 不能结账 / 退款 / 交接班 */
const WAITER = [PERM.DISH_VIEW, PERM.TABLE_ORDER]

const KITCHEN = [PERM.KDS]

export const ROLE_PERMISSIONS = {
  super: SUPER,
  manager: MANAGER,
  cashier: CASHIER,
  waiter: WAITER,
  kitchen: KITCHEN,
}

/** 超级管理员（is_super=1）的角色键 */
export const SUPER_ROLE = 'super'

/**
 * 硬校验（§1.2 落地校验 1）：服务员不得含任何退款 / 结账权限点。
 * 这类越权上线后不会报错，只会悄悄发生 —— 这里在模块加载时直接抛错。
 * 结账与退款必须分别禁止。
 */
const forbidden = ROLE_PERMISSIONS.waiter.filter((c) => c.includes('refund') || c === PERM.CHECKOUT)
if (forbidden.length) {
  throw new Error(`[permission] waiter 不得含结账/退款权限，当前含：${forbidden.join(',')}`)
}
