import { currentEntry, entrySnapshot, isCurrentEntry } from '../common/shop-entry.mjs'
import { BASE_URL, APP_ID, TIMEOUT } from './config.js'

/**
 * 统一请求封装。
 *
 * <p>响应契约见《接口清单 v4》0.2：{ code, msg, data, traceId, ts }
 *
 * <p>错误码处理策略（照清单 0.2 的表）：
 * <ul>
 *   <li>0 —— 成功，返回 data；</li>
 *   <li>1xxx —— 参数错误，提示 msg；</li>
 *   <li>2xxx —— 鉴权失败，跳登录；</li>
 *   <li>3xxx —— <b>业务拒绝，必须把 msg 展示给用户</b>（售罄、余额不足、券不可用），
 *       用户要据此改操作，不能吞掉；</li>
 *   <li>5xxx —— 系统错误，提示 + 带 traceId。</li>
 * </ul>
 */

/** token 存本地；登录成功后写入 */
const TOKEN_KEY = 'dining_token'
let identityEpoch = 0
const identityListeners = new Set()
export function captureMiniIdentity() { return { token: getToken(), epoch: identityEpoch } }
export function isCurrentMiniIdentity(snapshot) { return !!snapshot && snapshot.epoch === identityEpoch && snapshot.token === getToken() }
export function onMiniIdentityChange(listener) { identityListeners.add(listener); return () => identityListeners.delete(listener) }

// /me can change membership without changing the token. Order observations by
// request start so a late response from an earlier read cannot revert the subject.
let customerIdentityRead = 0
let verifiedCustomerIdentity = null
const customerIdentityListeners = new Set()
export function beginCustomerIdentityRead() { return { ...captureMiniIdentity(), read: ++customerIdentityRead } }
export function currentCustomerIdentity() { return verifiedCustomerIdentity }
export function onCustomerIdentityChange(listener) {
  customerIdentityListeners.add(listener)
  return () => customerIdentityListeners.delete(listener)
}
export function acceptCustomerIdentity(who, identity) {
  if (!isCurrentMiniIdentity(who) || !['GUEST', 'MEMBER'].includes(identity?.identityType)
    || !(identity.customerId || identity.memberId)) return null
  const subject = JSON.stringify([identity.customerId || null, identity.memberId || null, identity.identityType])
  const previous = verifiedCustomerIdentity
  if (previous && who.read < previous.read) return subject === previous.subject ? previous : null
  verifiedCustomerIdentity = { identity, subject, read: who.read, version: subject === previous?.subject ? previous.version : who.read }
  for (const listener of customerIdentityListeners) listener(verifiedCustomerIdentity)
  return verifiedCustomerIdentity
}

export function getToken() {
  try {
    return uni.getStorageSync(TOKEN_KEY) || ''
  } catch (e) {
    return ''
  }
}

export function setToken(token) {
  identityEpoch += 1
  verifiedCustomerIdentity = null
  try {
    if (token) uni.setStorageSync(TOKEN_KEY, token)
    else uni.removeStorageSync(TOKEN_KEY)
  } catch (e) { /* 忽略存储异常 */ }
  for (const listener of identityListeners) listener()
}

/**
 * 静默重登（M01 原始链路，不走 request() 避免递归）：
 * wx.login 换 code → /mini/auth/login → 新 token 落本地。
 * 401 自愈用；失败向上抛，由调用方降级为「请重试」。
 */
function rawLogin() {
  const entry = entrySnapshot(), identity = captureMiniIdentity()
  if (!entry.token) return Promise.reject({ code: 2001, msg: '请先扫描店铺码进入' })
  return new Promise((resolve, reject) => {
    uni.login({
      success: ({ code }) => {
        if (!isCurrentEntry(entry) || !isCurrentMiniIdentity(identity)) { reject({ code: 4090, msg: '店铺入口已变化' }); return }
        uni.request({
          url: BASE_URL + '/mini/auth/login',
          method: 'POST',
          data: { code, entryToken: entry.token },
          header: { 'Content-Type': 'application/json', 'X-AppId': APP_ID },
          timeout: TIMEOUT,
          success: (res) => {
            if (!isCurrentEntry(entry) || !isCurrentMiniIdentity(identity)) { reject({ code: 4090, msg: '店铺入口已变化' }); return }
            const b = res.data || {}
            if (b.code === 0 && b.data && b.data.token) {
              setToken(b.data.token)
              resolve(b.data.token)
            } else {
              reject({ code: b.code, msg: b.msg || '登录失败' })
            }
          },
          fail: (err) => reject({ code: -1, msg: 'network error', raw: err })
        })
      },
      fail: (err) => reject({ code: -1, msg: 'wx.login failed', raw: err })
    })
  })
}

/** 并发 401 只触发一次重登（single-flight）：所有等待者共用同一个 Promise */
let loginInFlight = null
function ensureFreshLogin() {
  const token = currentEntry()
  if (!loginInFlight || loginInFlight.entry !== token) {
    const item = { entry: token, promise: null }
    item.promise = rawLogin().finally(() => { if (loginInFlight === item) loginInFlight = null })
    loginInFlight = item
  }
  return loginInFlight.promise
}

/**
 * @param {Object} p
 * @param {string} p.url 以 / 开头，如 /mini/shop/1001
 * @param {string} [p.method] GET / POST / PUT
 * @param {Object} [p.data]
 * @param {string} [p.idemKey] 幂等键（下单/支付/充值/退款必传）
 * @param {boolean} [p.silent] true = 不弹 toast，由调用方自己处理
 */
export function request({ url, method = 'GET', data = {}, idemKey = '', silent = false, retryAuth = true }) {
  /**
   * @param {boolean} retried 2xxx 自愈重放只允许一次：重放后仍 401 说明重登也没救
   * （会员被冻结等），按登录失效降级，绝不无限循环。
   */
  const dispatch = (retried) => new Promise((resolve, reject) => {
    const header = {
      'Content-Type': 'application/json',
      'X-AppId': APP_ID
    }
    const identity = captureMiniIdentity()
    const token = identity.token
    if (token) header['Authorization'] = 'Bearer ' + token
    if (idemKey) header['Idempotency-Key'] = idemKey

    uni.request({
      url: BASE_URL + url,
      method,
      data,
      header,
      timeout: TIMEOUT,
      success: (res) => {
        if (!isCurrentMiniIdentity(identity)) { reject({code:4090,msg:'身份已变化，请重新进入页面'}); return }
        const body = res.data || {}
        const code = body.code
        if (code === 0) {
          resolve(body.data)
          return
        }
        const msg = body.msg || '请求失败'
        const traceId = body.traceId || ''

        if (code >= 2000 && code < 3000) {
          // ★ 401 自愈：清旧 token → 静默重登 → 原请求重放一次（幂等键原样带回）。
          // 救得回来用户无感；救不回来才降级为「请重试」。
          //
          // F-02 游客态适配：重放后仍 2xxx，说明拒绝原因不是 token 过期
          // （游客态被会员接口拒等），此时 token 是刚换的新 token——不再清掉，
          // 否则游客每调一次会员资产接口就丢一次 token、触发一轮无谓重登。
          if (retryAuth && currentEntry() && !retried && url !== '/mini/auth/login') {
            setToken('')
            ensureFreshLogin()
              .then(() => resolve(dispatch(true)))
              .catch(() => {
                if (!silent) uni.showToast({ title: '登录已过期，请重试', icon: 'none' })
                reject({ code, msg, traceId, data: body.data, needLogin: true })
              })
            return
          }
          if (!silent) uni.showToast({ title: '登录已过期', icon: 'none' })
          reject({ code, msg, traceId, data: body.data, needLogin: true })
          return
        }
        if (code >= 3000 && code < 4000) {
          // ★ 业务拒绝：必须让用户看见，他要据此改操作
          if (!silent) uni.showToast({ title: msg, icon: 'none', duration: 2500 })
          reject({ code, msg, traceId, data: body.data, biz: true })
          return
        }
        if (code >= 5000) {
          if (!silent) uni.showToast({ title: msg + (traceId ? ' · ' + traceId.slice(0, 8) : ''), icon: 'none' })
          reject({ code, msg, traceId, data: body.data })
          return
        }
        if (!silent) uni.showToast({ title: msg, icon: 'none' })
        reject({ code, msg, traceId, data: body.data })
      },
      fail: (err) => {
        if (!isCurrentMiniIdentity(identity)) { reject({code:4090,msg:'身份已变化，请重新进入页面'}); return }
        if (!silent) uni.showToast({ title: '网络异常，请重试', icon: 'none' })
        reject({ code: -1, msg: '网络连接失败，请检查网络后重试', raw: err })
      }
    })
  })
  return dispatch(false)
}

/**
 * 便捷方法。opts 透传 request 的可选参（silent 等）：
 * 会员资产类接口在游客态会被后端拒，走 silent 不弹全局 toast（F-02）。
 */
export const get = (url, data = {}, opts = {}) => request({ url, method: 'GET', data, ...opts })
export const post = (url, data = {}, idemKey = '', opts = {}) =>
  request({ url, method: 'POST', data, idemKey, ...opts })
export const put = (url, data = {}, opts = {}) => request({ url, method: 'PUT', data, ...opts })
