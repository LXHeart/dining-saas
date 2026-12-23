/**
 * 平台端 HTTP client（唯一出口）
 * ============================================================================
 * - baseURL /platform：所有平台接口（PL/PM/PO/PP/PB 组）由 dining-saas 同一套服务承载。
 * - token_type=platform 的 JWT 存取：localStorage key = dining_platform_token
 *   （与商户端 dining_admin_token 物理隔离；PL01 登录响应含 permissions 数组）。
 * - 响应包络 { code, msg, data, traceId }：code === 0 即成功；data 可能为 null
 *   ★ PM02 特例：商户不存在时返回 code=0 + data:null（不是 3000，见 doc/09 附录缺口 #4），
 *     client 不抛错，由页面判空渲染「未找到」。
 * - 统一错误码处理（F-01 / doc/09 §2）：
 *     2001 登录场景   → 账号或密码错误（账号不存在与密码错误同一文案，不泄露账号存在性）
 *     2001 其他场景   → 登录已过期：清凭证回 /login（带 redirect 回跳）
 *     2002           → 凭证类型不符（拿商户/C端 token 调平台接口）：清凭证回 /login
 *     2003           → 无权限：toast 后端 msg（服务端 @RequirePermission 是安全边界）
 *     2004           → 账号已被禁用（登录场景表单内联展示；会话中出现则清凭证回 /login）
 *     3xxx           → 业务错误：toast 后端 msg（写明具体原因，不吞）
 *     其他非 0        → toast「请求失败(code)」
 *
 * 用法（功能域工程师）：
 *   import { httpGet, httpPost, httpPut, ApiError } from '@/api/client.js'
 *   const merchant = await httpGet('/merchant/1001')   // → data（可能为 null，需判空）
 *   try { await httpPost('/merchant/1001/disable', { reason }) } catch (e) { …已统一 toast，仅当需要按错误分支处理时才 catch… }
 * 路径写相对 /platform 的部分（如 '/merchant/logs'），client 统一拼前缀。
 * ============================================================================
 */

const BASE = '/platform'
const TOKEN_KEY = 'dining_platform_token'
let sessionRevision = 0
const USERNAME_KEY = 'dining_platform_username' // 顶栏账号名（PL02/me 不返回用户名，取登录时输入值）

/* ---------------- token 存取 ---------------- */

export function getToken() {
  try {
    return localStorage.getItem(TOKEN_KEY) || ''
  } catch (e) {
    return ''
  }
}

export function setToken(token) {
  sessionRevision += 1
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token)
    else localStorage.removeItem(TOKEN_KEY)
  } catch (e) {
    /* 存储被禁用时退化为每次重新登录 */
  }
}

export function getStoredUsername() {
  try {
    return localStorage.getItem(USERNAME_KEY) || ''
  } catch (e) {
    return ''
  }
}

export function setStoredUsername(name) {
  try {
    if (name) localStorage.setItem(USERNAME_KEY, name)
    else localStorage.removeItem(USERNAME_KEY)
  } catch (e) {
    /* 同上 */
  }
}

/* ---------------- 错误对象 ---------------- */

/** 业务错误：code 是后端 ResultCode；3xxx 的 msg 已由 client 统一 toast，catch 里通常无需再提示 */
export class ApiError extends Error {
  constructor(code, msg, traceId) {
    super(msg || `请求失败(${code})`)
    this.code = code
    this.traceId = traceId || ''
  }
}

/* ---------------- 统一跳登录（保留来源路径，F-01 规则 4） ---------------- */

function redirectToLogin() {
  setToken('')
  if (typeof window === 'undefined') return
  if (window.location.pathname !== '/login') {
    const redirect = encodeURIComponent(window.location.pathname + window.location.search)
    window.location.href = `/login?redirect=${redirect}`
  }
}

/* ---------------- toast 出口（延迟导入避免循环依赖：client ← stores/toast） ---------------- */

let toastFn = null
export function __bindToast(fn) {
  toastFn = fn
}
function toast(text, tone = 'error') {
  if (toastFn) toastFn(text, tone)
}

/* ---------------- 请求核心 ---------------- */

/**
 * @param {string} path 相对 /platform 的路径，如 '/merchant/logs'、'/login'
 * @param {{method?: string, params?: object, body?: object, idemKey?: string, onErrorToast?: (message: string) => void}} opts
 * onErrorToast 为同步提示回调；同步异常仅在提示调用处隔离，不影响原拒绝与认证清理，默认仍统一 toast。
 * @returns {Promise<any>} data 字段（可能为 null —— PM02 空返不是错误）
 */
async function request(path, { method = 'GET', params, body, idemKey, onErrorToast = toast } = {}) {
  const notifyError = message => {
    try { onErrorToast(message) }
    catch { /* 提示异常不能替换 ApiError 或中断后续认证清理。 */ }
  }
  const isLoginReq = path === '/login'
  const qs = params ? `?${new URLSearchParams(params).toString()}` : ''
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const token = getToken()
  const revision = sessionRevision
  const current = () => revision === sessionRevision && token === getToken()
  const assertCurrent = () => {
    if (!isLoginReq && !current()) throw new ApiError(4090, '登录身份已变更，请重新加载页面')
  }
  if (token) headers['Authorization'] = `Bearer ${token}`
  if (idemKey) headers['Idempotency-Key'] = idemKey

  let res
  try {
    res = await fetch(`${BASE}${path}${qs}`, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    })
  } catch (e) {
    assertCurrent()
    notifyError('网络异常，请稍后再试')
    throw new ApiError(-1, '网络异常，请稍后再试')
  }

  assertCurrent()
  // HTTP 401：token 过期/无效（24h 到期或被服务端拒绝）
  if (res.status === 401) {
    if (isLoginReq) throw new ApiError(2001, '账号或密码错误')
    notifyError('登录已过期，请重新登录')
    redirectToLogin()
    throw new ApiError(2001, '登录已过期，请重新登录')
  }

  const payload = await res.json().catch(() => null)
  assertCurrent()
  if (!payload || typeof payload.code !== 'number') {
    notifyError(`响应格式异常 · HTTP ${res.status}`)
    throw new ApiError(-1, `响应格式异常 · HTTP ${res.status} · ${path}`)
  }

  if (payload.code !== 0) {
    const code = payload.code
    const msg = payload.msg || ''
    // ---- 统一错误码处理 ----
    if (code === 2001 || code === 2002) {
      if (isLoginReq) {
        // 登录场景：表单内联展示，不 toast（登录页 catch 后自己渲染）
        throw new ApiError(code, code === 2001 ? '账号或密码错误' : '凭证类型不符，请从平台入口登录')
      }
      notifyError('登录已过期，请重新登录')
      redirectToLogin()
      throw new ApiError(code, '登录已过期，请重新登录', payload.traceId)
    }
    if (code === 2004) {
      if (isLoginReq) throw new ApiError(2004, '账号已被禁用') // 登录页内联
      notifyError('账号已被禁用')
      redirectToLogin()
      throw new ApiError(2004, '账号已被禁用', payload.traceId)
    }
    if (code === 2003) {
      notifyError(msg || '没有该操作权限')
      throw new ApiError(2003, msg || '没有该操作权限', payload.traceId)
    }
    if (code >= 3000 && code < 4000) {
      notifyError(msg || `操作未完成（${code}）`) // 业务错误：弹后端 msg（写明具体原因）
      throw new ApiError(code, msg, payload.traceId)
    }
    notifyError(msg || `请求失败（${code}）`)
    throw new ApiError(code, msg, payload.traceId)
  }

  // code === 0：data 可能为 null（PM02 商户不存在等），交给页面判空
  return payload.data
}

export const httpGet = (path, opts) => request(path, { ...opts, method: 'GET' })
export const httpPost = (path, body, opts = {}) => request(path, { ...opts, method: 'POST', body })
export const httpPut = (path, body, opts = {}) => request(path, { ...opts, method: 'PUT', body })

/* ---------------- 认证端点（PL01 / PL02） ---------------- */

export const authApi = {
  /**
   * PL01 登录：POST /platform/login { username, password }
   * 成功：返回 { token, tokenType, userId, superAdmin, permissions, merchantId }；store 核对会话代次后保存凭证
   * 失败：抛 ApiError（2001/2004 已映射文案，登录页直接展示 e.message）
   */
  async login(username, password) {
    const data = await request('/login', {
      method: 'POST',
      body: { username, password },
    })
    return data
  },

  /**
   * PL02 当前账号：GET /platform/me
   * 返回 { userId, tokenType, merchantId, superAdmin, permissions, impersonate }
   * （整页刷新后恢复登录态用；merchantId 恒为 null，界面不出现「当前商户」概念）
   */
  me: () => request('/me'),

  /** 登出：后端无 /platform/logout 端点（接口清单无此项）——本地清凭证即可 */
  logout() {
    setToken('')
    setStoredUsername('')
  },
}

export default { httpGet, httpPost, httpPut, authApi, ApiError, getToken, setToken }
