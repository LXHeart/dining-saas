import { useShopContextStore } from '@/stores/shopContext.js'
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { ROLE_PERMISSIONS } from '@/constants/permission.js'
import {
  HOME_BY_ROLE,
  HOME_PREFERENCE,
  NO_ACCESS_PATH,
  ROLE_LABEL,
  pickMore,
  pickTabs,
  visibleGroups,
  visibleNav,
} from '@/constants/menu.js'
import { shop as mockShop } from '@/mock/index.js'
import { USE_MOCK, getToken, setToken, api, resetShopCache, captureIdentity, isCurrentIdentity, onIdentityChange } from '@/api/index.js'

/**
 * 权限 / 角色 store（02 §1.2 / §8.1）
 * - `can(code)` 内部对超级管理员短路放行（不是在每个页面写 if (isSuper)）
 * - 菜单 / Tab / 「更多」抽屉 / 按钮显隐统一只读 can()
 * - 5 种角色全部显式建模（waiter 缺一不可，属安全约束）
 */
export const usePermissionStore = defineStore('permission', () => {
  const shops = useShopContextStore()
  let restoreEntry = null
  let appliedIdentity = null
  const role = ref('super')
  const user = ref(USE_MOCK ? { id: 1, name: '张老板', phone: '138****8888' } : { id: '', merchantId: '', name: '' })
  const shop = ref(USE_MOCK ? mockShop : { name: '', logoText: '' })

  /**
   * 真实登录态（R07）：USE_MOCK=false 时以登录返回为准 ——
   * permissions 来自后端（/admin/login 的 data.permissions），
   * can() 不再查本地角色表；服务端 @RequirePermission 才是安全边界，
   * 这里只管 UI 显隐。R12 踢下线时 api 层收 401 清 token，这里跟着复位。
   */
  const loggedIn = ref(!!getToken() && !USE_MOCK)
  const realPermissions = ref([])
  const realSuper = ref(false)
  /** BUG-c10-01：真实模式角色名（login/me 的 roleNames）—— 此前拿不到，侧栏恒显 mock 的「超级管理员」 */
  const realRoleNames = ref([])
  const shopScope = ref({ mode: 'NONE', shopIds: [], authorizationVersion: 0 })
  /**
   * CR25-002：待开通商户（登录响应 merchantStatus=2）受限登录 —— 落地页固定
   * 支付配置页。merchantStatus 仅字段在场才更新：旧后端 / mock 响应不带该字段时
   * 不能把受限标记清掉。R-c9f：me 响应现已带 merchantStatus，整页刷新后
   * restricted 标记不再丢失（此前仅登录响应携带，刷新即降级）。
   */
  const restricted = ref(false)
  /**
   * 门店名是否来自后端（复审 L8）：shop 初始值是 mock 店「巷子里 · 川小馆」，
   * 真实模式下若登录响应 / me 都没带回 merchantName，它就一直是 mock 值 ——
   * 这个名字不能印到桌码物料上（materialShopName 据此置空）。
   */
  const shopNameConfirmed = ref(false)

  const isSuper = computed(() => (USE_MOCK ? role.value === 'super' : realSuper.value))
  const codes = computed(() =>
    USE_MOCK ? (ROLE_PERMISSIONS[role.value] || []) : realPermissions.value,
  )
  /**
   * 侧栏身份标签（SideNav / AvatarMenu）。mock 沿角色表演示表；真实模式取后端
   * roleNames（BUG-c10-01）——超管无角色行时按建模显示「超级管理员」，
   * 非超管且无角色返回空串（SideNav v-if 隐藏，不误导）。
   */
  const roleLabel = computed(() => {
    if (USE_MOCK) return ROLE_LABEL[role.value] || role.value
    if (isSuper.value) return ROLE_LABEL.super
    return realRoleNames.value.join('、')
  })

  /** ★ 唯一的权限判断入口 */
  function can(code) {
    if (!code) return true
    if (isSuper.value) return true
    return codes.value.includes(code)
  }

  const navItems = computed(() => visibleNav(can))
  const menu = computed(() => visibleGroups(can))
  const tabs = computed(() => pickTabs(can))
  const more = computed(() => pickMore(can))

  /** 后厨角色：除 /kitchen 外无任何可见菜单 → 平板桌面同样全屏 KDS（§1.5） */
  const isKdsOnly = computed(
    () => navItems.value.length > 0 && navItems.value.every((i) => i.key === 'kitchen'),
  )

  /**
   * 落地页（BUG-c7-06）：
   * - mock 模式：沿角色表 HOME_BY_ROLE（演示角色切换）
   * - 真实模式：按实际可见权限选首页 —— 概览 > 桌台 > 后厨，都不可见时取侧栏第一项；
   *   一个权限都没有（如待开通受限登录、未分配角色）进专用空态页 /no-access。
   *   ★ 不能再固定 /dashboard：无概览权限的账号会被守卫打回来，形成循环重定向。
   *   守卫拒绝时跳的就是这里，因此 home 必然落在「有权限的页面」或无 code 的空态页。
   */
  const home = computed(() => {
    if (USE_MOCK) return HOME_BY_ROLE[role.value] || '/dashboard'
    // CR25-002：待开通商户直接进开通配置页，而不是渲染完整后台首页
    if (restricted.value) return can('pay:config') ? '/pay-config' : NO_ACCESS_PATH
    const visible = navItems.value
    if (!visible.length) return NO_ACCESS_PATH
    const preferred = visible.find((i) => HOME_PREFERENCE.includes(i.to))
    return (preferred || visible[0]).to
  })

  /**
   * F-05 桌码水印用门店名：mock 模式整页都是演示数据（占位码带「非生产物料」标注），
   * 用 mock 店名无妨；真实模式必须确认名字来自后端，否则宁可只印桌号不印店名。
   */
  const materialShopName = computed(() => USE_MOCK ? shop.value.name : (shops.selectedShop?.name || ''))

  function setRole(next) {
    role.value = next
  }

  /** 登录成功（真实模式）：token 由 api 层落库，这里记权限与身份 */
  async function applyLogin(loginData, identity = captureIdentity()) {
    if (!isCurrentIdentity(identity)) return
    appliedIdentity = identity
    loggedIn.value = true
    realSuper.value = !!loginData.superAdmin
    realPermissions.value = loginData.permissions || []
    shopScope.value = loginData.shopScope || { mode: 'NONE', shopIds: [], authorizationVersion: 0 }
    // CR25-002：只有响应带 merchantStatus 才更新（旧后端/ mock 不带，
    // 不能把受限标记清掉）；login 与 me 现在同源携带
    if (loginData.merchantStatus != null) restricted.value = loginData.merchantStatus === 2
    // BUG-c10-01：roleNames 同样「字段在场才更新」
    if (loginData.roleNames != null) realRoleNames.value = loginData.roleNames
    // R4：真实模式身份展示取后端（/admin/me 的 displayName/merchantName），
    // 没带过就先用原值，登录响应本身不含展示名 —— 下面补拉一次 me
    user.value = { ...user.value, id: loginData.userId, merchantId: loginData.merchantId,
      name: loginData.displayName || user.value.name }
    // W-OBS-04：logo 字随真实商户名重算，避免侧栏残留 mock 的「巷」（mock 模式重算结果仍是「巷」，不受影响）
    if (loginData.merchantName) {
      shop.value = { ...shop.value, name: loginData.merchantName, logoText: (loginData.merchantName || '店')[0] }
      shopNameConfirmed.value = true
    }
    await shops.initialize(loginData)
    if (!isCurrentIdentity(identity)) return
    if (!USE_MOCK && !loginData.__fromMe && loginData.displayName == null) {
      try { const me = await api.auth.me(); if (isCurrentIdentity(identity)) await applyLogin({ ...me, __fromMe: true }, identity) }
      catch { /* current credential errors are handled by the API */ }
    }
  }

  /** 登出 / 401 被踢：清空真实态（mock 模式下无操作） */
  function clearIdentityState() {
    restoreEntry = null; appliedIdentity = null
    loggedIn.value = false
    realPermissions.value = []
    realSuper.value = false
    realRoleNames.value = []
    shopNameConfirmed.value = false
    restricted.value = false
    shopScope.value = { mode: 'NONE', shopIds: [], authorizationVersion: 0 }
    // R-c8f-02：登出是 SPA 导航不整页 reload，门店缓存必须显式清，
    // 否则换商户登录后首个页面会带旧商户的门店 id 发跨商户请求
    user.value = { id: '', merchantId: '', name: '' }
    shop.value = { name: '', logoText: '' }
  }
  onIdentityChange(clearIdentityState)
  function resetLogin() { clearIdentityState(); setToken('') }

  /**
   * 真实模式整页刷新的会话恢复：token 落 localStorage，但权限/超管标记是内存态，
   * 刷新后 can() 全 false —— 守卫会把带 meta.code 的页面无限重定向到 home
   * （vue-router 中止导航，首屏空白）。这里用幂等 promise 让守卫 await 完成后再判权限。
   */
  function ensureRestored() {
    if (USE_MOCK || !getToken()) return Promise.resolve()
    const identity = captureIdentity()
    if (isCurrentIdentity(appliedIdentity)) return Promise.resolve()
    if (restoreEntry && isCurrentIdentity(restoreEntry.identity)) return restoreEntry.promise
    const entry = { identity, promise: null }
    restoreEntry = entry
    entry.promise = api.auth.me().then(me => {
      if (isCurrentIdentity(identity)) return applyLogin({ ...me, __fromMe: true }, identity)
    }).finally(() => { if (restoreEntry === entry) restoreEntry = null })
    return entry.promise
  }

  return {
    role,
    user,
    shop,
    loggedIn,
    isSuper,
    codes,
    roleLabel,
    shopScope,
    can,
    navItems,
    menu,
    tabs,
    more,
    isKdsOnly,
    home,
    materialShopName,
    setRole,
    applyLogin,
    resetLogin,
    ensureRestored,
  }
})
