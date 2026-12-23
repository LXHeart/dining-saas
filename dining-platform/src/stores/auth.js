import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { authApi, getToken, getStoredUsername, setToken, setStoredUsername } from '@/api/client.js'
import { MENU } from '@/constants/menu.js'

/**
 * 平台登录态（F-01 / doc/09 §2 PL01–PL02）
 * - token 在 api/client.js 落 localStorage；这里持有内存态：userId / superAdmin / permissions。
 * - `can(code)` 是**唯一**权限判断入口：super 短路放行；菜单、路由守卫、按钮 v-if 都只读它。
 *   服务端 @RequirePermission 才是安全边界，这里只管 UI 显隐（后端 2003 兜底）。
 * - merchantId 恒为 null：store 不建模、界面不出现「当前商户」概念（F-01 规则 3）。
 * - 改权限需等 token 过期（≤24h）生效，账号区不做「实时权限」暗示（F-01 规则 6）。
 */
export const useAuthStore = defineStore('auth', () => {
  const loggedIn = ref(!!getToken())
  const userId = ref(null)
  const username = ref(getStoredUsername())
  const superAdmin = ref(false)
  const permissions = ref([])
  const sessionVersion = ref(0)
  const restoreState = ref('idle')
  const restoreError = ref('')
  let restorePromise = null
  let readyToken = null

  const isSuper = computed(() => superAdmin.value)
  const displayName = computed(() => username.value || (userId.value ? `账号 #${userId.value}` : '—'))
  /** 顶栏「角色标记」：super 显示超级管理员；否则按权限点数展示 */
  const roleLabel = computed(() => (isSuper.value ? '超级管理员' : `${permissions.value.length} 项权限`))

  /** ★ 唯一的权限判断入口 */
  function can(code) {
    if (!code) return true
    if (isSuper.value) return true
    return permissions.value.includes(code)
  }

  /** 可见菜单（按权限裁剪，顺序 = prd §3） */
  const menu = computed(() => MENU.filter((m) => can(m.code)))

  /** 落地页 = 第一个有权限的菜单项；一项都没有则进无权限空态 */
  const home = computed(() => (menu.value[0] ? menu.value[0].path : '/no-permission'))

  /** 登录成功 / me 恢复：写入身份与权限 */
  function applyLogin(data, name) {
    sessionVersion.value += 1
    loggedIn.value = true
    readyToken = getToken()
    restoreState.value = 'ready'
    restoreError.value = ''
    userId.value = data.userId ?? null
    superAdmin.value = !!data.superAdmin
    permissions.value = Array.isArray(data.permissions) ? data.permissions : []
    if (name) username.value = name
  }

  /** 清空登录态（登出 / 401 被踢）；token 由 client 清 */
  function reset() {
    loggedIn.value = false
    sessionVersion.value += 1
    restorePromise = null
    readyToken = null
    restoreState.value = 'idle'
    restoreError.value = ''
    userId.value = null
    username.value = ''
    superAdmin.value = false
    permissions.value = []
  }

  async function login(name, password) {
    authApi.logout()
    reset()
    const version = sessionVersion.value
    const data = await authApi.login(name, password)
    if (version !== sessionVersion.value) return null
    setToken(data.token)
    setStoredUsername(name)
    applyLogin(data, name)
    return data
  }

  function logout() {
    authApi.logout()
    reset()
  }

  async function restore() {
    const version = sessionVersion.value
    const token = getToken()
    const current = () => version === sessionVersion.value && token === getToken()
    loggedIn.value = true
    restoreState.value = 'loading'
    restoreError.value = ''
    try {
      const me = await authApi.me()
      if (!current()) return false
      if (!me) throw new Error('账号资料暂不可用，请重试')
      applyLogin(me)
      return true
    } catch (e) {
      if (version !== sessionVersion.value) return false
      if ([2001, 2002, 2004].includes(e.code) || !getToken()) {
        reset()
      } else if (current()) {
        restoreState.value = e.code === 2003 ? 'forbidden' : 'error'
        restoreError.value = e.code === 2003 ? '当前账号无权访问平台后台' : '账号信息加载失败，请检查网络后重试'
      }
      return false
    }
  }

  // Only share in-flight work; a failed attempt must be retryable.
  function ensureRestored() {
    if (!getToken()) { reset(); return Promise.resolve(false) }
    if (restoreState.value === 'ready' && readyToken === getToken()) return Promise.resolve(true)
    if (readyToken && readyToken !== getToken()) reset()
    if (restorePromise) return restorePromise
    const pending = restore().finally(() => {
      if (restorePromise === pending) restorePromise = null
    })
    restorePromise = pending
    return pending
  }

  return {
    loggedIn,
    sessionVersion,
    restoreState,
    restoreError,
    userId,
    username,
    superAdmin,
    permissions,
    isSuper,
    displayName,
    roleLabel,
    menu,
    home,
    can,
    applyLogin,
    login,
    logout,
    reset,
    ensureRestored,
  }
})
