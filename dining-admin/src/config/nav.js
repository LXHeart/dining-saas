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
 * 菜单配置（§原则 5：同一套应用服务五种角色，靠权限裁剪菜单）
 * roles: owner 店主 / manager 店长 / cashier 收银 / chef 后厨
 */
export const NAV_ITEMS = [
  { key: 'dashboard', label: '概览', to: '/dashboard', icon: LayoutDashboard, roles: ['owner', 'manager'] },
  { key: 'dish', label: '菜品', to: '/dish', icon: UtensilsCrossed, roles: ['owner', 'manager'] },
  { key: 'price', label: '改价', to: '/price', icon: Tag, roles: ['owner', 'manager'] },
  { key: 'table', label: '桌台', to: '/table', icon: Grid2x2, roles: ['owner', 'manager', 'cashier'] },
  { key: 'home-block', label: '首页区块', to: '/home-block', icon: LayoutGrid, roles: ['owner', 'manager'] },
  { key: 'kitchen', label: '后厨 KDS', to: '/kitchen', icon: ChefHat, roles: ['owner', 'manager', 'chef'], kds: true },
  { key: 'account', label: '账号权限', to: '/account', icon: Users, roles: ['owner', 'manager'] },
  { key: 'pay-config', label: '支付配置', to: '/pay-config', icon: CreditCard, roles: ['owner'] },
]

/** 手机底部 Tab 最多 4 个（§5.8） */
export const TAB_KEYS = ['dashboard', 'dish', 'price', 'table']

/** 角色中文名 */
export const ROLE_LABEL = {
  owner: '店主',
  manager: '店长',
  cashier: '收银员',
  chef: '后厨',
}
