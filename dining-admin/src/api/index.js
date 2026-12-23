import * as mock from '@/mock'
import { readPage, collectPages } from '@/utils/pagination.js'
import { operationKey, moneyToFen } from '@/utils/fundsOperation.js'
import { createCouponApi } from '@/api/coupon.js'
import { createCouponTransport } from '@/api/coupon-transport.js'
import { configurationId } from '@/utils/configurationIntent.js'

/**
 * 接口层：Mock / 真实后端 一键切换。
 *   - 仅显式设置 VITE_USE_MOCK=true 时走 Mock（src/mock）
 *   - 未设置或设置为 false 时走真实接口（后端无 context-path，路径就是 /admin/...）
 * 页面/组件只 import { api }，不感知底层来源。
 *
 * R07 对齐真实契约的三件套（都在 request 里，页面无感）：
 *   1. JWT Bearer 头（登录后写入 localStorage，登出/失效清除）；
 *   2. 响应包络 { code, msg, data, traceId }：code != 0 一律抛 ApiError，
 *      不再"HTTP 200 就当成功"直接 unwrap；
 *   3. 会话级失效（HTTP 401 / 2001 失效 / 2002 凭证类型不匹配 / 2004 账号禁用）：
 *      清 token 并跳 /login（R12 服务端踢下线时改密、停用、降权都会让旧 token
 *      立即 401，前端必须接得住）。2003 只是「无该操作权限」，会话仍有效，
 *      不清 token，作为页面内错误抛出（BUG-c8-01）。
 *
 * ★ R1 修复（真实模式路径契约）：后端业务端点全部挂在 /admin/* 下，
 *   且部分模块名与前端历史用法不同（report/shift/operation-log 等）。
 *   本文件是唯一的适配层：真实模式下把后端响应适配成与 Mock 相同的形状，
 *   页面代码零感知。金额统一：后端按「分」，前端展示按「元」。
 */
export const USE_MOCK = import.meta.env.VITE_USE_MOCK === 'true'
export const API_BASE = import.meta.env.VITE_API_BASE || ''
export const DEFAULT_TIMEOUT_MS = 15000
function exceptionParams(params = {}) { return Object.fromEntries(Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')) }

/** Only persisted preparation text is usable here; missing history is never a current-menu lookup. */
export function kitchenSpecification(snapshot) {
  let rows
  try { rows = typeof snapshot === 'string' ? JSON.parse(snapshot) : null } catch { rows = null }
  if (!Array.isArray(rows) || rows.length === 0) return { spec: '', specMissing: true }
  let specMissing = false
  const parts = rows.flatMap(row => {
    if (!row || typeof row !== 'object' || Array.isArray(row) || typeof row.value !== 'string' || !row.value.trim()) {
      specMissing = true
      return []
    }
    const group = typeof row.group === 'string' ? row.group.trim() : ''
    return [group ? `${group}：${row.value.trim()}` : row.value.trim()]
  })
  return { spec: parts.join(' · '), specMissing }
}

export function kitchenCard(ticket, items = []) {
  const createdEpoch = Date.parse(String(ticket.createdAt || '').replace(/(?:Z|[+-]\d\d:\d\d)$/, '') + '+08:00')
  const finishedEpoch = ticket.finishedAt ? Date.parse(String(ticket.finishedAt) + '+08:00') : 0
  return { id: String(ticket.id), shopId: String(ticket.shopId), orderId: String(ticket.orderId), orderNo: String(ticket.orderId),
    kitchenNo: ticket.kitchenNo, tableNo: ticket.tableNoSnapshot || '', sessionId: ticket.sessionId == null ? null : String(ticket.sessionId),
    serverStatus: ticket.status, status: ['pending', 'cooking', 'done', 'canceled'][ticket.status] || 'unknown',
    pax: ticket.pax ?? null, createdEpoch, waitedMin: 0, doneAt: Number.isFinite(finishedEpoch) ? finishedEpoch : 0,
    updatedAt: ticket.updatedAt, channel: '堂食', remark: typeof ticket.customerRemark === 'string' ? ticket.customerRemark : '', createdAt: ticket.acceptedAt ? String(ticket.acceptedAt).slice(11,16) : '',
    items: items.map(item => ({ id: String(item.id), name: item.dishName, ...kitchenSpecification(item.specSnapshotJson), qty: (item.qty || 0) - (item.refundedQty || 0), done: item.status === 2, refunded: item.status === 3 })).filter(item => item.qty > 0),
    detailsError: '',
  }
}
async function kitchenRows(rows, context) {
  return Promise.all(rows.map(async ticket => {
    if (typeof ticket.shopId !== 'string' || ticket.shopId !== context.shopId || typeof ticket.id !== 'string') throw new ApiError(4090, '厨房接口门店范围未核对，请刷新后重试')
    try {
      const items = unwrap(await request(`/admin/kitchen/order/${ticket.id}/items`, { timeoutMs: 12000 })) || []
      return kitchenCard(ticket, items)
    } catch (error) {
      if (!isCurrentContext(context) || [2001, 2002, 2003, 2004].includes(error.code)) throw error
      return { ...kitchenCard(ticket), detailsError: error.message || '菜品明细未加载，请重试' }
    }
  }))
}

const TOKEN_KEY = 'dining_admin_token'
let sessionEpoch = 0
let identityEpoch = 0
let shopContext = null
const identityListeners = new Set()

/** Token remains in memory snapshots only; never persist these snapshots. */
export function captureIdentity() { return { token: getToken(), identityEpoch } }
export function isCurrentIdentity(value) { return !!value && value.identityEpoch === identityEpoch && value.token === getToken() }
export function captureContext() { return { ...shopContext, ...currentSession(), identityEpoch } }
export function isCurrentContext(value) { return !!value && isCurrentIdentity(value) && isCurrentSession(value) }
export function onIdentityChange(listener) { identityListeners.add(listener); return () => identityListeners.delete(listener) }
export function configureShopContext(value) {
  shopContext = value ? Object.freeze({ ...value }) : null
  invalidateOverview()
  return captureContext()
}
export function requireShopContext(aggregate = false) {
  const value = captureContext()
  if (value.optionsState !== 'READY') throw new ApiError(4090, value.optionsState === 'ERROR' ? '门店列表未加载，请重试' : '请先选择可访问门店')
  if (value.mode !== 'SHOP' && !(aggregate && value.mode === 'ALL_AUTHORIZED')) throw new ApiError(4090, '请先选择门店')
  return value
}
export function originalObjectContext(objectId) {
  const value = requireShopContext()
  return { version: 1, tenantId: value.tenantId, actorId: value.actorId, originalShopId: value.shopId, objectId: String(objectId) }
}
function assertOriginalContext(value, objectId) {
  if (USE_MOCK) return
  const current = requireShopContext()
  if (!value || value.tenantId !== current.tenantId || value.actorId !== current.actorId
    || value.originalShopId !== current.shopId || value.objectId !== String(objectId)) {
    throw new ApiError(4090, '请在原账号、原门店核对原记录后继续；原请求已保留')
  }
}
let overviewMemo = null
const billMemo = new Map()

function clearOverviewMemo(entry = overviewMemo) {
  if (!entry || overviewMemo !== entry) return
  if (entry.timer != null) clearTimeout(entry.timer)
  overviewMemo = null
}

function invalidateOverview() {
  sessionEpoch += 1
  clearOverviewMemo()
  for (const key of billMemo.keys()) clearBillMemo(key)
}

function currentSession() {
  return { token: getToken(), epoch: sessionEpoch }
}

function isCurrentSession(identity) {
  return identity.epoch === sessionEpoch && identity.token === getToken()
}

export function getToken() {
  try {
    return localStorage.getItem(TOKEN_KEY) || ''
  } catch (e) {
    return ''
  }
}

export function setToken(token) {
  // 即使新登录返回相同 token，也不能承接上一次登录的在途概览。
  invalidateOverview()
  identityEpoch += 1
  shopContext = null
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token)
    else localStorage.removeItem(TOKEN_KEY)
  } catch (e) { /* 存储被禁用时退化为每次重新登录 */ }
  for (const listener of identityListeners) listener(captureIdentity())
}

/** 业务错误：code 是后端 ResultCode（3xxx 业务拒绝要展示 msg），不再是裸 Error("HTTP 500") */
export class ApiError extends Error {
  constructor(code, msg, traceId) {
    const serviceMessages={3011:'当前服务限制新增业务；原订单查询与善后仍按当前权限办理',3013:'服务或额度尚未配置完成；原单请查询或联系当前有权负责人',3019:'服务权益来源冲突；当前不能新发起，原单请查询或联系当前有权负责人'}
    super(serviceMessages[code] || msg || `请求失败(${code})`)
    this.code = code
    this.traceId = traceId || ''
  }
}

function redirectToLogin() {
  setToken('')
  // 路由可能尚未就绪（应用启动首屏即 401）；守卫会二次兜底
  if (typeof window !== 'undefined' && window.location.pathname !== '/login') {
    window.location.href = '/login'
  }
}

async function request(path, { params, method = 'GET', body, mockFn, idemKey, timeoutMs = DEFAULT_TIMEOUT_MS, identityOnly = false, responseType } = {}) {
  if (USE_MOCK) {
    await mock.delay(180)
    const data = typeof mockFn === 'function' ? await mockFn() : null
    return { code: 0, msg: 'ok', data }
  }

  const qs = params ? `?${new URLSearchParams(params).toString()}` : ''
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const identity = captureContext()
  const current = () => identityOnly ? isCurrentIdentity(identity) : isCurrentContext(identity)
  const token = identity.token
  if (token) headers['Authorization'] = 'Bearer ' + token
  if (idemKey) headers['Idempotency-Key'] = idemKey

  if (!Number.isFinite(timeoutMs) || timeoutMs < 0) throw new ApiError(1000, '请求超时设置无效')
  const controller = timeoutMs > 0 ? new AbortController() : null
  let timedOut = false
  const timer = controller ? setTimeout(() => { timedOut = true; controller.abort() }, timeoutMs) : null
  let res
  let payload
  try {
    res = await fetch(`${API_BASE}${path}${qs}`, {
      method, headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
      signal: controller?.signal,
    })
    payload = responseType === 'blob' ? await readBinaryPayload(res) : await readJsonPayload(res)
  } catch (error) {
    if (!current()) throw new ApiError(4090, '当前页面上下文已变化')
    const reason = timedOut ? '请求超时' : error?.name === 'AbortError' ? '请求已中止' : '网络连接异常'
    const unknown = !['GET', 'HEAD'].includes(method.toUpperCase())
    const failure = new ApiError(-1, `${reason}。${unknown ? '操作结果尚未确认，请先查询原记录，勿重复提交' : '请检查网络后重新读取'}`)
    failure.transportReason = timedOut ? 'TIMEOUT' : error?.name === 'AbortError' ? 'ABORTED' : 'NETWORK'
    failure.resultUnknown = unknown
    throw failure
  } finally {
    if (timer) clearTimeout(timer)
  }

  if (res.status === 401) {
    if (isCurrentIdentity(identity)) redirectToLogin()
    throw new ApiError(2001, '登录已过期，请重新登录')
  }

  if (payload && [2001, 2002, 2004].includes(payload.code)) {
    if (isCurrentIdentity(identity)) redirectToLogin()
    throw new ApiError(payload.code, payload.msg, payload.traceId)
  }
  if (!current()) throw new ApiError(4090, '当前页面上下文已变化')

  if (!payload || typeof payload.code !== 'number') {
    throw new ApiError(-1, `响应格式异常 · HTTP ${res.status} · ${path}`)
  }

  // ★ HTTP 200 但 code != 0：业务拒绝（3xxx 的 msg 要给用户看）或系统错误（带 traceId）
  if (payload.code !== 0) {
    // ★ BUG-c8-01：只有「凭证本身已不可用」才销毁会话（2001 失效 / 2002 类型不匹配 /
    // 2004 账号禁用）。2003 权限拒绝时会话仍有效，只能作为页面内错误抛出——
    // 否则受限角色（如收银员）一个辅助接口的 2003 就把整个会话登出。
    if (payload.code === 2001 || payload.code === 2002 || payload.code === 2004) {
      if (isCurrentIdentity(identity)) redirectToLogin()
    }
    throw new ApiError(payload.code, payload.msg, payload.traceId)
  }
  return payload
}

const unwrap = (res) => res?.data

async function readJsonPayload(res) {
  try { return await res.json() }
  catch (error) { if (error?.name === 'SyntaxError') return null; throw error }
}

/**
 * 二进制端点读取（IF-SF-018-B 批量桌码打包 · 分册 05 T15）：
 * 成功=HTTP 200 + `Content-Type: application/zip` 二进制（**不走 Result 信封**）；
 * 各类拒绝仍是 HTTP 200 + `application/json` 信封业务码。
 * → 按 Content-Type 分流：zip 交出 Blob；json 原样交回信封，后续沿用统一的 code!=0 → ApiError 口径。
 *   绝不能把 zip 当 JSON 解析（res.json() 会抛并被吞成 null → 误报「响应格式异常」）。
 */
async function readBinaryPayload(res) {
  const contentType = (res.headers.get('Content-Type') || '').toLowerCase()
  if (contentType.includes('application/zip')) {
    return { code: 0, msg: 'ok', data: await res.blob(), contentType }
  }
  return readJsonPayload(res)
}

/**
 * 读批量 zip 内的 manifest.json（IF-SF-018-B：部分失败不整批作废的载体）。
 * 只读中央目录 + 单条目解压；任何不一致都返回 null —— 宁可不显示计数，也不显示错计数。
 */
async function readBatchManifest(blob) {
  try {
    const bytes = new Uint8Array(await blob.arrayBuffer())
    const view = new DataView(bytes.buffer)
    const eocd = findEndOfCentralDirectory(view, bytes.length)
    if (eocd < 0) return null
    const total = view.getUint16(eocd + 10, true)
    let offset = view.getUint32(eocd + 16, true)
    const decoder = new TextDecoder('utf-8')
    for (let i = 0; i < total; i++) {
      if (view.getUint32(offset, true) !== 0x02014b50) return null
      const method = view.getUint16(offset + 10, true)
      const compressedSize = view.getUint32(offset + 20, true)
      const nameLen = view.getUint16(offset + 28, true)
      const extraLen = view.getUint16(offset + 30, true)
      const commentLen = view.getUint16(offset + 32, true)
      const localOffset = view.getUint32(offset + 42, true)
      const name = decoder.decode(bytes.subarray(offset + 46, offset + 46 + nameLen))
      if (name === 'manifest.json') {
        if (view.getUint32(localOffset, true) !== 0x04034b50) return null
        const dataStart = localOffset + 30
          + view.getUint16(localOffset + 26, true)
          + view.getUint16(localOffset + 28, true)
        const raw = bytes.subarray(dataStart, dataStart + compressedSize)
        const text = method === 0 ? decoder.decode(raw) : await inflateRaw(raw)
        if (!text) return null
        const manifest = JSON.parse(text)
        return consistentManifest(manifest) ? manifest : null
      }
      offset += 46 + nameLen + extraLen + commentLen
    }
    return null
  } catch (e) {
    return null
  }
}

/** EOCD 在文件尾 22..65557 字节内（注释块最大 65535） */
function findEndOfCentralDirectory(view, length) {
  const limit = Math.max(0, length - 65558)
  for (let i = length - 22; i >= limit; i--) {
    if (view.getUint32(i, true) === 0x06054b50) return i
  }
  return -1
}

/** zip 条目 deflate 原始流解压（浏览器 DecompressionStream；不支持则放弃计数） */
async function inflateRaw(bytes) {
  if (typeof DecompressionStream === 'undefined') return null
  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('deflate-raw'))
  return await new Response(stream).text()
}

/** manifest 自洽性：okCount/failCount/skipCount 必须与 tables 明细逐类吻合，否则不采信 */
function consistentManifest(manifest) {
  if (!manifest || !Array.isArray(manifest.tables)) return false
  const counts = { OK: 0, FAILED: 0, SKIPPED: 0 }
  for (const row of manifest.tables) {
    if (!row || typeof row.tableNo !== 'string') return false
    if (row.status === 'OK') counts.OK++
    else if (row.status === 'FAILED') counts.FAILED++
    else if (typeof row.status === 'string' && row.status.startsWith('SKIPPED')) counts.SKIPPED++
    else return false
  }
  return Number(manifest.okCount) === counts.OK
    && Number(manifest.failCount) === counts.FAILED
    && Number(manifest.skipCount) === counts.SKIPPED
}

/* ---------------- R1 适配层公共工具（仅真实模式使用） ---------------- */

const yuan = (c) => (Number(c) || 0) / 100
const cents = (n) => Math.round(Number(n || 0) * 100)
const notImpl = (what) => new ApiError(-1, `后端暂未提供「${what}」接口（R1 残留缺口），该功能暂不可用`)

/** A shop is explicit and validated by the context store; never choose the first row. */
function shopIdOf() { return requireShopContext().shopId }

export function resetShopCache() { configureShopContext(null) }

/** R01 overview 一次返回四卡+趋势+TOP5，overview/trend/top 三个调用共用一次请求（5s 记忆） */
function overviewQuery(range = 'today') {
  if (!['today', 'yesterday', '7d'].includes(range)) throw new ApiError(1000, '不支持的统计范围')
  // Reporting dates follow the merchant's China business day, not the browser timezone.
  const today = new Date(Date.now() + 8 * 60 * 60 * 1000).toISOString().slice(0, 10)
  const date = range === 'yesterday'
    ? new Date(Date.parse(today + 'T00:00:00Z') - 86400000).toISOString().slice(0, 10) : today
  const rangeDays = range === '7d' ? 7 : 1
  return { date, rangeDays, trendDays: rangeDays }
}

function fetchOverview(range = 'today') {
  const context = requireShopContext(true)
  const params = { ...overviewQuery(range), ...(context.mode === 'SHOP' ? { shopId: context.shopId } : {}) }
  const key = JSON.stringify(params)
  const identity = currentSession()
  if (overviewMemo && (!isCurrentSession(overviewMemo.identity) || overviewMemo.key !== key)) clearOverviewMemo()
  if (!overviewMemo) {
    const entry = { identity, key, promise: null, timer: null }
    overviewMemo = entry
    entry.promise = request('/admin/report/overview', { params }).then((r) => {
      if (!isCurrentSession(identity)) throw new ApiError(2001, '登录身份已变更，请重新加载页面')
      return r.data
    }).catch((error) => {
      clearOverviewMemo(entry)
      throw error
    })
    // 已取消但进入任务队列的旧定时器，也只能清理它自己的条目。
    entry.timer = setTimeout(() => { clearOverviewMemo(entry) }, 5000)
  }
  return overviewMemo.promise.then(data => {
    if (!isCurrentSession(identity)) throw new ApiError(4090, '登录或门店范围已变化，请重新加载')
    return data
  })
}

let categoryRequest = null
function rawCategories() {
  const context = captureContext(), shopId = shopIdOf()
  if (categoryRequest && isCurrentContext(categoryRequest.context) && categoryRequest.shopId === shopId) return categoryRequest.promise
  const entry = { context, shopId, promise: null }
  entry.promise = request('/admin/dish/category/list', { params: { shopId } }).then(unwrap).finally(() => {
    if (categoryRequest === entry) categoryRequest = null
  })
  categoryRequest = entry
  return entry.promise
}
function dishView(d, catMap = {}) {
  return { id: d.id, name: d.name, type: d.type ?? 1, categoryId: d.categoryId == null ? null : String(d.categoryId), category: catMap[d.categoryId] || '未分类', price: yuan(d.price),
    monthSales: d.monthlySales || 0, status: d.soldOut === 1 ? 'sold_out' : d.status === 1 ? 'on_sale' : 'off_sale',
    seq: d.sort || 0, updatedAt: '' }
}
function demoCategories(rows) {
  return [...new Set(rows.map(row => row.category))].map((name, index) => ({ id: `demo-category-${index}`, name }))
}
function demoDishes(rows) {
  const categories = demoCategories(rows)
  return rows.map(row => ({ ...row, categoryId: categories.find(c => c.name === row.category).id }))
}
async function rawDishes(options) {
  const context = captureContext(), shopId = shopIdOf()
  const [cats, rows] = await Promise.all([
    rawCategories(),
    collectPages(async params => {
      if (!isCurrentContext(context)) throw new ApiError(4090, '门店或身份已变更，请重新加载')
      return unwrap(await request('/admin/dish/list', { params: { shopId, ...params } }))
    }, options),
  ])
  const catMap = Object.fromEntries(cats.map(c => [c.id, c.name]))
  options?.checkActive?.()
  return { cats, catMap, rows }
}

/** Table results always come from the explicit selected shop. */
async function rawTables() {
  const shopId = shopIdOf()
  const res = await request('/admin/table/list', { params: { shopId } })
  return (res.data || {}).areas || []
}
async function verifyTableContext(tableId) {
  const snapshot = captureContext()
  const context = originalObjectContext(tableId)
  if (!USE_MOCK) {
    const rows = await rawTables()
    if (!rows.some(area => (area.tables || []).some(table => String(table.tableId) === String(tableId)))) {
      throw new ApiError(2003, '该桌不属于当前所选门店，请返回桌台列表核对')
    }
    if (!isCurrentContext(snapshot)) throw new ApiError(4090, '原页面上下文已变化')
    assertOriginalContext(context, tableId)
  }
  return context
}

async function orderSessionOf(tableId) {
  if (USE_MOCK) return `mock-table-${tableId}`
  const areas = await rawTables()
  for (const area of areas) {
    const table = (area.tables || []).find((t) => String(t.tableId) === String(tableId))
    if (table?.session?.sessionNo) return table.session.sessionNo
  }
  throw new ApiError(3001, '该桌当前没有开台会话，请先开台再点单')
}

/**
 * 桌台会话账单（GET /admin/order/table/{id}/bill）：一次返回订单分段+已点明细+汇总，
 * order.lines / order.bill / table.checkout 三个调用共享一次请求（5s memo）。
 */
function clearBillMemo(key, entry = billMemo.get(key)) {
  if (!entry || billMemo.get(key) !== entry) return
  if (entry.timer != null) clearTimeout(entry.timer)
  billMemo.delete(key)
}
function fetchTableBill(tableId, fresh = false) {
  const key = String(tableId)
  const identity = currentSession()
  let entry = billMemo.get(key)
  if (fresh || (entry && !isCurrentSession(entry.identity))) {
    clearBillMemo(key, entry)
    entry = null
  }
  if (!entry) {
    entry = { identity, promise: null, timer: null }
    const created = entry
    billMemo.set(key, created)
    created.promise = request(`/admin/order/table/${key}/bill`).then(r => r.data).catch(error => {
      clearBillMemo(key, created)
      throw error
    })
    created.timer = setTimeout(() => clearBillMemo(key, created), 5000)
  }
  // Resolved cache hits still cross a microtask boundary; fence their consumers too.
  return entry.promise.then(data => {
    if (!isCurrentSession(identity)) throw new ApiError(4090, '登录或门店范围已变化，请重新加载')
    return data
  })
}

const CHANNELS = [
  { channel: 5, code: 'cash', key: 'cash', label: '现金', manual: true },
  { channel: 1, code: 'wechat', key: 'wxpay', label: '微信', manual: false },
  { channel: 2, code: 'member', key: 'storedPrincipal', label: '储值本金', manual: false },
  { channel: 3, code: 'gift', key: 'storedGift', label: '储值赠金', manual: false },
  { channel: 4, code: 'point', key: 'point', label: '积分抵扣', manual: false },
]
function channelSummary(income, refunds, net) {
  return CHANNELS.map((c) => ({ ...c, amount: yuan(income?.[c.key]),
    refund: refunds?.[c.key] == null ? null : yuan(refunds[c.key]),
    net: net?.[c.key] == null ? null : yuan(net[c.key]),
  }))
}
function validateCheckoutPlan(plan, requestBody) {
  const ids = new Set(requestBody.orderNos)
  const totals = new Map()
  if (!plan || String(plan.tableId) !== String(requestBody.tableId) || !Array.isArray(plan.orders) || plan.orders.length !== ids.size) {
    throw new ApiError(1000, '服务端收款计划不完整，请勿收取现金')
  }
  for (const order of plan.orders) {
    if (!ids.delete(String(order.orderNo)) || !Number.isSafeInteger(order.payAmount) || order.payAmount <= 0
      || !Number.isSafeInteger(order.pointCapAmount) || order.pointCapAmount < 0 || !Array.isArray(order.payments)
      || new Set(order.payments.map((p) => p.channel)).size !== order.payments.length
      || order.payments.some((p) => ![2, 3, 4, 5].includes(p.channel) || !Number.isSafeInteger(p.amount) || p.amount <= 0)
      || order.payments.reduce((sum, p) => sum + p.amount, 0) !== order.payAmount
      || (order.payments.find((p) => p.channel === 5)?.amount || 0) !== order.cashAmount
      || (requestBody.memberId && String(order.memberId) !== requestBody.memberId)) {
      throw new ApiError(1000, '服务端逐单金额或会员归属不一致，请勿收取现金')
    }
    for (const payment of order.payments) totals.set(payment.channel, (totals.get(payment.channel) || 0) + payment.amount)
  }
  if (requestBody.assetPayments.some((p) => totals.get(p.channel) !== p.amount)
    || [2, 3, 4].some((channel) => (totals.get(channel) || 0) !== (requestBody.assetPayments.find((p) => p.channel === channel)?.amount || 0))
    || plan.orders.reduce((sum, o) => sum + o.payAmount, 0) !== plan.totalAmount
    || plan.orders.reduce((sum, o) => sum + o.cashAmount, 0) !== plan.totalCashAmount) throw new ApiError(1000, '服务端收款计划不守恒，请勿收取现金')
  return plan
}
function validateRefundPlan(plan) {
  const fields = ['wxpayAmount', 'storedPrincipalAmount', 'storedGiftAmount', 'pointAmount', 'cashAmount']
  if (!plan?.refundNo || !plan.orderNo || plan.tableId == null || !Number.isInteger(plan.planVersion) || plan.planVersion <= 0
    || !Number.isSafeInteger(plan.refundAmount) || plan.refundAmount <= 0
    || fields.some((field) => !Number.isSafeInteger(plan[field]) || plan[field] < 0)
    || fields.reduce((sum, field) => sum + plan[field], 0) !== plan.refundAmount || !plan.executionPhase) {
    throw new ApiError(1000, '服务端退款计划不完整或金额不一致，请勿交付现金')
  }
  return plan
}

const minsSince = (t) => {
  if (!t) return 0
  const ms = Date.now() - new Date(t).getTime()
  return ms > 0 ? Math.floor(ms / 60000) : 0
}

export const api = {
  payOnboarding: {
    read: async () => unwrap(await request('/admin/pay/onboarding', { identityOnly: true, mockFn: () => ({configured: false, version: 0, state: 'DRAFT', form: {}, productReady: false, feedback: []}) })),
    save: async body => { if (USE_MOCK) throw new ApiError(3013, '请连接服务后保存开通资料'); return unwrap(await request('/admin/pay/onboarding', { method: 'PUT', body, identityOnly: true })) },
    submit: async expectedVersion => { if (USE_MOCK) throw new ApiError(3013, '请连接服务后提交审核'); return unwrap(await request('/admin/pay/onboarding/submit', { method: 'POST', body: {expectedVersion}, identityOnly: true, timeoutMs: 25000 })) },
    refresh: async () => { if (USE_MOCK) throw new ApiError(3013, '请连接服务后查询进度'); return unwrap(await request('/admin/pay/onboarding/refresh', { method: 'POST', identityOnly: true, timeoutMs: 25000 })) },
    upload: async body => { if (USE_MOCK) throw new ApiError(3013, '请连接服务后上传材料'); return unwrap(await request('/admin/pay/onboarding/media', {method: 'POST', body, identityOnly: true, timeoutMs: 40000})) },
  },
  coupon: createCouponApi(createCouponTransport({ useMock: USE_MOCK, request, ApiError })),
  service: {
    entitlements: async () => {
      if (USE_MOCK) throw new ApiError(3013, '演示模式未配置真实服务合同')
      return unwrap(await request('/admin/service/entitlements', { identityOnly: true }))
    },
  },
  context: {
    verifyTable: verifyTableContext,
    bindOperation: async (operation, tableId) => {
      if (!operation || String(operation.tableId) !== String(tableId)) throw new ApiError(4090, '原申请桌台不一致，记录已保留')
      if (operation.context) assertOriginalContext(operation.context, tableId)
      const context = await verifyTableContext(tableId)
      return { ...operation, context: operation.context || context }
    },
  },
  /**
   * 认证（R07）：真实端点是 POST /admin/login（merchantNo + username + password），
   * 返回 { token, userId, merchantId, superAdmin, permissions }。
   * token 存 localStorage；R12 的 token_version 会让服务端踢下线时这里收到 401 → 清 token 跳 /login。
   */
  auth: {
    login: async (merchantNo, username, password) => {
      const identity = captureIdentity()
      const res = await request('/admin/login', {
        method: 'POST',
        body: { merchantNo, username, password }, identityOnly: true,
        mockFn: () => ({
          ...structuredClone(mock.identity),
          token: 'mock-token',
        }),
      })
      if (!isCurrentIdentity(identity)) throw new ApiError(4090, '登录身份已变更，请重新登录')
      if (!USE_MOCK) setToken(res.data.token)
      return unwrap(res)
    },
    logout: async (onSessionCleared) => {
      // 先使在途概览失效；登出请求仍携带原 token，晚到回执不能清掉新登录。
      invalidateOverview()
      const identity = captureIdentity()
      try {
        await request('/admin/logout', { method: 'POST', identityOnly: true, mockFn: () => ({}) })
      } finally {
        if (isCurrentIdentity(identity)) {
          setToken('')
          // 页面store与路由须与同一身份一起清理，旧登出回执不能退出新登录。
          onSessionCleared?.()
        }
      }
    },
    me: async () => unwrap(await request('/admin/me', { identityOnly: true, mockFn: () => structuredClone(mock.identity) })),
    changePassword: async (oldPassword, newPassword) =>
      unwrap(await request('/admin/password/change', {
        method: 'POST',
        body: { oldPassword, newPassword },
        mockFn: () => ({}),
      })),
  },

  /** Minimal authorized choices; display never depends on account:manage. */
  shop: {
    list: async (params) => unwrap(await request('/admin/shop/list', { params, identityOnly: true })),
    detail: async (id) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}`, { identityOnly: true })),
    quota: async () => unwrap(await request('/admin/shop/quota', { identityOnly: true })),
    hours: async (id) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/business-hour`, { identityOnly: true })),
    archivePreview: async (id) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/archive-preview`, { identityOnly: true, timeoutMs: 12000 })),
    result: async (operation, requestId) => unwrap(await request(`/admin/shop/requests/${encodeURIComponent(operation)}/${encodeURIComponent(requestId)}`, { identityOnly: true, timeoutMs: 12000 })),
    legacyResult: async (key) => unwrap(await request('/admin/shop/legacy-create-result', { idemKey: key, identityOnly: true })),
    execute: async (intent) => {
      if (USE_MOCK) throw new ApiError(3013, '门店资源管理需要连接真实服务')
      const { operation, target, body } = intent
      if (!['CREATE', 'UPDATE', 'HOURS', 'ARCHIVE', 'RESTORE'].includes(operation) || !body?.requestId) throw new ApiError(1000, '门店申请不完整')
      const suffix = { HOURS: '/business-hour', ARCHIVE: '/archive', RESTORE: '/restore' }[operation] || ''
      const path = operation === 'CREATE' ? '/admin/shop' : `/admin/shop/${encodeURIComponent(target)}${suffix}`
      return unwrap(await request(path, { method: ['CREATE', 'ARCHIVE', 'RESTORE'].includes(operation) ? 'POST' : 'PUT', body, idemKey: body.requestId, identityOnly: true, timeoutMs: 12000 }))
    },
    options: async () => unwrap(await request('/admin/shop/options', { identityOnly: true, mockFn: () => [mock.shop] })),
    info: async () => {
      const context = requireShopContext()
      return { id: context.shopId, name: context.shopName, logoText: (context.shopName || '店')[0] }
    },
  },

  shopOpening: {
    get: async id => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/opening`, { identityOnly: true, timeoutMs: 12000 })),
    owners: async (id, {page=1,pageSize=20,keyword=''}={}) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/opening/owner-options?${new URLSearchParams({page,pageSize,keyword})}`, { identityOnly: true, timeoutMs: 12000 })),
    result: async (id, key) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/opening/requests/PROFILE_SAVE/${encodeURIComponent(key)}`, { identityOnly: true, timeoutMs: 12000 })),
    checkResult: async (id, operation, key) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/opening/requests/${encodeURIComponent(operation)}/${encodeURIComponent(key)}`, {identityOnly:true,timeoutMs:12000})),
    saveCheck: async entry => {
      if(USE_MOCK) throw new ApiError(3013,'检查记录需要连接真实服务')
      if(!['CHECK_RUN','MATERIAL_ADD'].includes(entry.operation)) throw new ApiError(1000,'检查操作不正确')
      const part=entry.operation==='CHECK_RUN'?'checks':'materials'
      return unwrap(await request(`/admin/shop/${encodeURIComponent(entry.target)}/opening/${part}`,{method:'POST',body:entry.body,idemKey:entry.body.requestId,identityOnly:true,timeoutMs:12000}))
    },
    checks: async (id,page=1) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/opening/checks?${new URLSearchParams({page,pageSize:10})}`,{identityOnly:true,timeoutMs:12000})),
    check: async (id,runId) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/opening/checks/${encodeURIComponent(runId)}`,{identityOnly:true,timeoutMs:12000})),
    materials: async (id,page=1,checkCode=null) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/opening/materials?${new URLSearchParams({page,pageSize:10,...(checkCode?{checkCode}:{})})}`,{identityOnly:true,timeoutMs:12000})),
    saveProfile: async entry => {
      if (USE_MOCK) throw new ApiError(3013, '开业资料需要连接真实服务')
      return unwrap(await request(`/admin/shop/${encodeURIComponent(entry.target)}/opening/profile`, {method:'PUT',body:entry.body,idemKey:entry.body.requestId,identityOnly:true,timeoutMs:12000}))
    },
  },

  shopCalendar: {
    get: async id => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/calendar`, { identityOnly: true })),
    trading: async id => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/trading-state`, { identityOnly: true })),
    preview: async (id, body) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/calendar/preview`, { method: 'POST', body, identityOnly: true, timeoutMs: 12000 })),
    result: async (id, key) => unwrap(await request(`/admin/shop/${encodeURIComponent(id)}/calendar/requests/${encodeURIComponent(key)}`, { identityOnly: true, timeoutMs: 12000 })),
    save: async entry => {
      if (USE_MOCK) throw new ApiError(3013, '营业日历需要连接真实服务')
      return unwrap(await request(`/admin/shop/${encodeURIComponent(entry.target)}/calendar`, { method: 'PUT', body: entry.body, idemKey: entry.body.requestId, identityOnly: true, timeoutMs: 12000 }))
    },
  },

  exceptions: {
    list: params => request('/admin/exceptions', { params: exceptionParams(params), identityOnly: true }).then(unwrap),
    detail: no => request(`/admin/exceptions/${encodeURIComponent(no)}`, { identityOnly: true }).then(unwrap),
    action: (no, action, body) => {
      if (!['claim','release','assign','notes','wait','recheck','close'].includes(action)) throw new Error('不支持的处置动作')
      return request(`/admin/exceptions/${encodeURIComponent(no)}/${action}`, { method: 'POST', body, identityOnly: true, timeoutMs: 12000 }).then(unwrap)
    },
    daily: params => request('/admin/report/daily-check', { params: exceptionParams(params), identityOnly: true }).then(unwrap),
    sources: (id, params) => request(`/admin/report/daily-check/${encodeURIComponent(id)}/sources`, { params: exceptionParams(params), identityOnly: true }).then(unwrap),
    source: (type, id) => request(`/admin/exception-sources/${encodeURIComponent(type)}/${encodeURIComponent(id)}`, { identityOnly: true }).then(unwrap),
    create: (type, id, body) => request(`/admin/exception-sources/${encodeURIComponent(type)}/${encodeURIComponent(id)}/case`, { method: 'POST', body, identityOnly: true, timeoutMs: 12000 }).then(unwrap),
    inbox: params => request('/admin/exception-inbox', { params: exceptionParams(params), identityOnly: true }).then(unwrap),
    read: no => request(`/admin/exception-inbox/${encodeURIComponent(no)}/read`, { method: 'POST', identityOnly: true }).then(unwrap),
    retry: no => request(`/admin/exception-inbox/${encodeURIComponent(no)}/retry`, { method: 'POST', identityOnly: true }).then(unwrap),
    policy: (type, shopId) => request(`/admin/exception-notification-policy/${encodeURIComponent(type)}`, { params: exceptionParams({ shopId }), identityOnly: true }).then(unwrap),
    savePolicy: (type, shopId, body) => request(`/admin/exception-notification-policy/${encodeURIComponent(type)}`, { method: 'PUT', params: exceptionParams({ shopId }), body, identityOnly: true }).then(unwrap),
    originalPlan: no => request(`/admin/refund/${encodeURIComponent(no)}`, { identityOnly: true }).then(unwrap),
    originalPlanAction: (no, action, body) => {
      if (!['start','confirm','refresh'].includes(action)) throw new Error('仅可恢复原退款计划')
      return request(`/admin/refund/${encodeURIComponent(no)}/${action}`, { method: 'POST', ...(action === 'refresh' ? {} : { body }), identityOnly: true, timeoutMs: 12000 }).then(unwrap)
    },
    systemPlan: no => request(`/admin/refund/system/${encodeURIComponent(no)}`, { identityOnly: true }).then(unwrap),
    systemPlanAction: (no, action, planVersion) => {
      if (!['refresh', 'recover'].includes(action)) throw new ApiError(1000, '仅可查询或恢复原系统退款')
      if (action === 'recover' && (!Number.isSafeInteger(planVersion) || planVersion < 1)) throw new ApiError(1000, '请先读取原系统退款版本')
      return request(`/admin/refund/system/${encodeURIComponent(no)}/${action}`, {
        method: 'POST', identityOnly: true, ...(action === 'recover' ? { body: { planVersion } } : {}),
      }).then(unwrap)
    },
  },

  dashboard: {
    // 真实范围与不可用状态保持服务端语义；未提供环比时不虚构持平。
    overview: async (range = 'today') => {
      if (!USE_MOCK) {
        const d = await fetchOverview(range)
        const c = d.cards || {}
        return {
          revenue: yuan(c.payAmount), revenueDelta: null,
          orders: c.orderCount || 0, ordersDelta: null,
          avgTicket: c.orderCount > 0 ? yuan(c.avgOrderAmount) : null, avgTicketDelta: null,
          newMembers: c.newMemberCount ?? null, newMembersDelta: null,
          restrictedMetrics: d.restrictedMetrics || [],
        }
      }
      return unwrap(await request('/admin/report/overview', { mockFn: () => mock.overview }))
    },
    // R01 自带 7/14/30 天趋势（按日粒度）；label 取 MM-DD
    trend: async (range = 'today') => {
      if (!USE_MOCK) {
        const d = await fetchOverview(range)
        return (d.trend || []).map((p) => ({ date: p.date, label: (p.date || '').slice(5), value: yuan(p.payAmount) }))
      }
      return unwrap(await request('/admin/report/overview', { mockFn: () => mock.trend }))
    },
    top: async (range = 'today') => {
      if (!USE_MOCK) {
        const d = await fetchOverview(range)
        return (d.top5Dishes || []).map((t, i) => ({
          id: i + 1, name: t.dishName, amount: yuan(t.payableAmount), count: t.qty,
        }))
      }
      return unwrap(await request('/admin/report/overview', { mockFn: () => mock.topDishes }))
    },
    // 待处理事项：来自 R05 日结对账差异记录；无异常时空数组
    issues: async () => {
      if (!USE_MOCK) {
        const res = await request('/admin/report/check')
        return (res.data || [])
          .filter((l) => (l.diffAmount || 0) !== 0)
          .map((l, i) => ({
            ...l, id: l.id,
            unit: l.checkType === 4 ? 'COUNT' : 'FEN',
            text: l.checkType === 4 ? `${l.checkDate} 通知处理失败 ${l.diffAmount} 条` : `${l.checkDate} 对账差异 ¥${yuan(l.diffAmount).toFixed(2)}`,
            tone: 'warning',
          }))
      }
      return unwrap(await request('/admin/report/check', { mockFn: () => mock.pendingIssues }))
    },
  },

  dish: {
    createCategory: async body => {
      const scope = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      return unwrap(await request('/admin/dish/category/commands', { method: 'POST', body: { requestId: body.requestId, shopId: scope.shopId, name: body.name, sort: body.sort }, idemKey: body.requestId, timeoutMs: 12000 }))
    },
    publish: async body => {
      const scope = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      const payload = Object.fromEntries(['requestId','dishId','expectedRevision','categoryId','name','description','imageUrl','price','vipPrice','originPrice','unit','sort','status'].map(key => [key, body[key]]))
      return unwrap(await request('/admin/dish/publish', { method: 'POST', body: { ...payload, shopId: scope.shopId }, idemKey: body.requestId, timeoutMs: 12000 }))
    },
    request: async (operation, requestId) => {
      requireShopContext()
      if (!['CATEGORY_CREATE', 'DISH_PUBLISH'].includes(operation)) throw new ApiError(1000, '不支持的菜品操作')
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      return unwrap(await request(`/admin/dish/requests/${operation}/${encodeURIComponent(requestId)}`, { timeoutMs: 12000 }))
    },
    detail: async id => {
      requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      return unwrap(await request(`/admin/dish/${encodeURIComponent(id)}`, { timeoutMs: 12000 }))
    },
    ensureDefaultSku: async id => {
      requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      return unwrap(await request(`/admin/dish/${encodeURIComponent(id)}/default-sku`, { method: 'PUT', body: {}, timeoutMs: 12000 }))
    },
    list: async options => {
      if (USE_MOCK) return demoDishes(mock.dishes)
      const { catMap, rows } = await rawDishes(options)
      return rows.map(d => dishView(d, catMap))
    },
    page: async ({ page = 1, pageSize = 20, keyword = '', categoryId = '', saleState = '' } = {}) => {
      if (USE_MOCK) {
        const rows = demoDishes(mock.dishes).filter(d => (!keyword || d.name.includes(keyword)) && (categoryId === '' || d.categoryId === String(categoryId)) && (!saleState || d.status === saleState))
        return { records: rows.slice((page - 1) * pageSize, page * pageSize), page, pageSize, total: rows.length }
      }
      const context = captureContext(), shopId = shopIdOf()
      const cats = await rawCategories()
      if (!isCurrentContext(context)) throw new ApiError(4090, '门店或身份已变更，请重新加载')
      if (categoryId !== '' && !cats.some(c => String(c.id) === String(categoryId))) throw new Error('分类已变化，请重新选择')
      const result = unwrap(await request('/admin/dish/list', { params: { shopId, page, pageSize, keyword, ...(categoryId !== '' ? { categoryId } : {}), ...(saleState ? { saleState } : {}) } }))
      return readPage(result, d => dishView(d, Object.fromEntries(cats.map(c => [c.id, c.name]))))
    },
    categories: async () => [{ id: '', name: '全部' }, ...(USE_MOCK ? demoCategories(mock.dishes) : (await rawCategories()).map(c => ({ id: String(c.id), name: c.name })))],
    // IF-AUDIT-013: absolute target, server-confirmed result; never replay automatically.
    update: async (id, body) => {
      if (USE_MOCK) return { id, ...body }
      if (body && (body.status === 'sold_out' || body.status === 'on_sale')) {
        const result = unwrap(await request(`/admin/dish/${id}/sold-out`, { method: 'POST', body: { soldOut: body.status === 'sold_out' ? 1 : 0 } }))
        if (String(result?.dishId) !== String(id) || ![0, 1].includes(result?.soldOut) || ![0, 1].includes(result?.status)) throw new ApiError(-1, '菜品状态未确认，请查询核对')
        return { id: result.dishId, status: dishView(result).status }
      }
      return unwrap(await request(`/admin/dish/${id}`, { method: 'PUT', body }))
    },
    state: async id => {
      const result = unwrap(await request(`/admin/dish/${encodeURIComponent(id)}`, { timeoutMs: 12000 }))
      if (String(result?.id) !== String(id) || ![0, 1].includes(result?.soldOut) || ![0, 1].includes(result?.status)) throw new ApiError(-1, '菜品状态未确认，请稍后查询')
      return { id: result.id, status: dishView(result).status }
    },
    // 后端无批量端点：逐条 PUT
    batchUpdate: async (payload) => {
      if (!USE_MOCK) {
        await Promise.all((payload.changes || []).map((c) =>
          request(`/admin/dish/${c.id}`, { method: 'PUT', body: c })))
        return { ok: true }
      }
      return unwrap(await request('/admin/dish/batch', { method: 'POST', body: payload, mockFn: () => ({ ok: true }) }))
    },
  },

  price: {
    list: async options => api.dish.list(options),
    // 后端改价是单菜品端点（PUT /price，单位分）：批量改价逐条提交
    submit: async (payload) => {
      if (!USE_MOCK) {
        await Promise.all((payload.changes || []).map((c) =>
          request(`/admin/dish/${c.id}/price`, { method: 'PUT', body: { price: cents(c.price) } })))
        return { ok: true }
      }
      return unwrap(await request('/admin/dish/price', { method: 'POST', body: payload, mockFn: () => ({ ok: true }) }))
    },
  },

  skuStock: {
    view: async (id, stockDate) => {
      requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '日限量需要连接真实服务')
      return unwrap(await request(`/admin/sku/${encodeURIComponent(id)}/stock`, { params: stockDate ? { stockDate } : undefined, timeoutMs: 12000 }))
    },
    set: async (id, stockDate, body) => {
      requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '日限量需要连接真实服务')
      return unwrap(await request(`/admin/sku/${encodeURIComponent(id)}/stock`, { method: 'PUT', params: { stockDate }, body: { totalQty: body.totalQty, version: body.version }, timeoutMs: 12000 }))
    },
  },
  tableConfig: {
    list: async () => {
      const context = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '桌台配置需要连接真实服务')
      return unwrap(await request('/admin/table/config/list', { params: { shopId: context.shopId }, timeoutMs: 12000 }))
    },
    areas: async () => {
      const context = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '桌台配置需要连接真实服务')
      return unwrap(await request('/admin/table-area/list', { params: { shopId: context.shopId }, timeoutMs: 12000 }))
    },
    createArea: async name => {
      const context = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '桌台配置需要连接真实服务')
      return configurationId(unwrap(await request('/admin/table-area', { method: 'POST', body: { shopId: context.shopId, name }, timeoutMs: 12000 })), true)
    },
    create: async body => {
      const context = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '桌台配置需要连接真实服务')
      const result = unwrap(await request('/admin/table', { method: 'POST', body: { shopId: context.shopId, tableNo: body.tableNo, seats: body.seats, areaId: body.areaId }, timeoutMs: 12000 }))
      // The configuration page has no QR-material duty; do not keep the creation credential.
      return { tableId: result?.tableId, tableNo: result?.tableNo }
    },
    update: async (id, body) => {
      const context = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '桌台配置需要连接真实服务')
      return unwrap(await request(`/admin/table/${encodeURIComponent(id)}`, { method: 'PUT', body: { shopId: context.shopId, tableNo: body.tableNo, seats: body.seats, areaId: body.areaId }, timeoutMs: 12000 }))
    },
  },
  table: {
    // 后端 T01 是区域分组结构，摊平成看板行；2待清=已结账待收台（R7 修复后由 settle 联动置位）
    list: async () => {
      if (!USE_MOCK) {
        const areas = await rawTables()
        return areas.flatMap((a) =>
          (a.tables || []).map((t) => ({
            id: String(t.tableId),
            no: t.tableNo,
            zone: a.name,
            // ★ AD-02：T01 把 area_id IS NULL 的桌合成为一组（areaId=null，名字「未分组」），DB 无此区域行。
            //   把它带下来（真实区域=区域 ID，合成组=''），前端按 ID 而非名字区分「真实区域 / 合成组」——
            //   后端 zones 只接受真实区域名（IF-SF-018-B：未知区域 1000），合成名当区域名传必被拒。
            areaId: a.areaId == null ? '' : String(a.areaId),
            // T01 status 3=停用：独立 'disabled' 态（开台/并转台/桌码物料均不可用），不能折叠回 idle 冒充空闲（复审 L2）
            status: ['idle', 'dining', 'clearing', 'disabled'][t.status] || 'idle',
            amount: yuan(t.session && t.session.totalAmount),
            openedMin: t.session ? minsSince(t.session.openedAt) : 0,
            // 待清卡「已结账 X 分钟」：取会话 closedAt（用餐中会话该值为空 → 0）
            paidMin: t.session ? minsSince(t.session.closedAt) : 0,
            // R8：用餐中但已无待支付单（顾客自付完）——看板给出清台入口
            allPaid: t.status === 2 || !!(t.session && t.session.allPaid),
            pax: (t.session && t.session.peopleCount) || 0,
            peopleVersion: Number(t.session?.peopleVersion || 0),
            waiter: '',
            capacity: t.seats || 0,
            turnover: 0,
            sessionNo: (t.session && t.session.sessionNo) || '',
            // F-05 桌码：qrToken 后端列表暂未暴露时为空（占位码降级）；
            // 「桌码已重置」标记后端没有，真实模式下由重置动作在页面本地置位
            qrToken: t.qrToken || '',
            qrReset: !!t.qrReset,
          })))
      }
      return unwrap(await request('/admin/table/list', { mockFn: () => mock.tables }))
    },
    zones: async () => {
      if (!USE_MOCK) {
        const areas = await rawTables()
        return ['全部', ...areas.map((a) => a.name)]
      }
      return unwrap(await request('/admin/table-area/list', { mockFn: () => mock.tableZones }))
    },
    // T02 开台：{tableId, peopleCount}。雪花 id 超出 JS 安全整数，全程按字符串传
    // ★ T-FIX-ADM-01（TABLE-01）：带 Idempotency-Key —— 每次开台操作一枚新键。
    //   服务端口径：同键同参回放首次结果（响应丢失时重试不会开出第二个会话）、同键异参 1000 拒绝。
    //   键由调用方（TablePage）按「同 Sheet 内 (tableId,pax) 不变才复用、变化换新、成功/关闭丢弃」维护。
    open: async (payload) => {
      if (!USE_MOCK) {
        return unwrap(await request('/admin/table/open', {
          method: 'POST',
          body: { tableId: payload.id, peopleCount: payload.pax ?? null },
          idemKey: payload.idemKey || undefined,
        }))
      }
      return unwrap(await request('/admin/table/open', { method: 'POST', body: payload, mockFn: () => ({ ok: true }) }))
    },
    // T03 并台：按会话号
    merge: async (payload) => {
      if (!USE_MOCK) {
        return unwrap(await request('/admin/table/merge', {
          method: 'POST',
          body: {
            sourceSessionNo: payload.sourceSessionNo || payload.from,
            targetSessionNo: payload.targetSessionNo || payload.to,
          },
        }))
      }
      return unwrap(await request('/admin/table/merge', { method: 'POST', body: payload, mockFn: () => ({ ok: true }) }))
    },
    // T04 转台：会话号 + 目标桌（雪花 id 按字符串传）
    transfer: async (payload) => {
      if (!USE_MOCK) {
        return unwrap(await request('/admin/table/transfer', {
          method: 'POST',
          body: { sessionNo: payload.sessionNo, targetTableId: payload.targetTableId || payload.to },
        }))
      }
      return unwrap(await request('/admin/table/transfer', { method: 'POST', body: payload, mockFn: () => ({ ok: true }) }))
    },
    // T05 清台
    clear: async (id) => {
      if (!USE_MOCK) {
        return unwrap(await request('/admin/table/close', { method: 'POST', body: { tableId: id } }))
      }
      return unwrap(await request(`/admin/table/${id}/clear`, { method: 'POST', mockFn: () => ({ ok: true }) }))
    },
    // T06 重置桌码（后端已有：POST /admin/table/{id}/qrcode，AdminTableController#resetQr）。
    // 重置后旧 qr_token 扫码立即失效 → 旧物料作废；调用方应把该桌标为「待重新生成」
    resetQr: async (id) => {
      if (!USE_MOCK) {
        return unwrap(await request(`/admin/table/${id}/qrcode`, { method: 'POST' }))
      }
      return unwrap(await request(`/admin/table/${id}/qrcode`, { method: 'POST', mockFn: () => mock.resetQr(id) }))
    },
    /**
     * F-01 规则 3 / D2：会话改人数（用餐中可改，1~99、可超座位数，人数仅作记录）。
     * ★ 契约端点待后端定稿（暂按 POST /admin/table/update-people {tableId, peopleCount}，
     *   与 C 端点餐页改人数写同一条 dining_session.people_count，后改覆盖先改）。
     *   未就绪时抛 ApiError(-1)，由页面 toast 可读提示，不出报错堆栈。
     */
    updatePax: async (payload) => {
      if (!USE_MOCK) {
        return unwrap(await request(`/admin/table/session/${encodeURIComponent(payload.sessionNo)}/people`, {
          method: 'PUT',
          body: { peopleCount: payload.pax, expectedVersion: payload.expectedVersion, requestId: payload.requestId },
        }))
      }
      return unwrap(await request('/admin/table/update-people', {
        method: 'POST',
        body: payload,
        mockFn: () => mock.updatePax(payload),
      }))
    },
    /**
     * F-05 单桌桌码物料（平台用商户已授权小程序代生成）。
     * ★ 契约已定稿：api-contract 1.30.0 / IF-SF-018-A（分册 05 T14）
     *   GET /admin/table/{id}/qrcode/material → { tableId, tableNo, qrToken, imageBase64, source }
     *   - 信封由 request() 统一拆：code != 0 一律抛 ApiError。本层**不吞错、不改写 code**：
     *     3020（商户小程序未授权）的 msg 即契约授权引导文案，原样透给 UI 做降级提示；
     *     其余业务拒绝（3000 停用/不存在、3018 出码通道失败、2003 无权限）同样由 UI 按 code 分流。
     *   - imageBase64 是完整 data URL（可直接给 <img src>）；source=WXA 真实小程序码 / STUB 占位码（非生产物料）。
     */
    qrcode: async (id) => {
      if (!USE_MOCK) {
        const d = unwrap(await request(`/admin/table/${id}/qrcode/material`)) || {}
        return {
          tableId: String(d.tableId ?? id),
          tableNo: String(d.tableNo || ''),
          qrToken: d.qrToken || '',
          imageBase64: d.imageBase64 || '',
          source: d.source || '',
        }
      }
      return unwrap(await request(`/admin/table/${id}/qrcode/material`, {
        mockFn: () => mock.qrcodeMaterial(id),
      }))
    },
    /**
     * F-05 批量桌码打包（zip：每张带桌号水印，桌号水印由**后端**合成）。
     * ★ 契约已定稿：api-contract 1.30.0 / IF-SF-018-B（分册 05 T15）
     *   GET /admin/table/qrcode/batch?shopId&zones
     *   - 成功=HTTP 200 + `application/zip` 二进制（**不走 Result 信封**）；各类拒绝仍是
     *     HTTP 200 + `application/json` 信封业务码 → request(responseType:'blob') 按 Content-Type 分流：
     *     zip → 交出 Blob 供浏览器下载；json → 照常抛 ApiError（1000 参数/上限、3020 未授权、3018 通道失败）。
     *   - shopId 显式传当前所选门店（缺省时授权范围解析到多店会被 1000 要求显式指定）。
     *   - zones=区域名逗号分隔（≤20，缺省=该店全部区域）；调用方传空数组即表示全店。
     *   - 返回 { blob, manifest }：manifest=zip 内 manifest.json 的计数（部分失败不整批作废的载体），
     *     解析失败一律为 null（不显示计数，绝不显示错计数）。
     */
    qrcodeBatch: async (zones = []) => {
      // 演示模式没有 zip 端点：返回 null 让 UI 明示不可用，不产出任何假物料
      if (USE_MOCK) return null
      const context = requireShopContext()
      const params = { shopId: String(context.shopId) }
      const names = (zones || []).map((z) => String(z).trim()).filter(Boolean)
      if (names.length) params.zones = names.join(',')
      const blob = unwrap(await request('/admin/table/qrcode/batch', { params, responseType: 'blob' }))
      if (!blob) return null
      return { blob, manifest: await readBatchManifest(blob) }
    },
    /**
     * F-05 生成前提：商户小程序授权状态（merchant_miniapp.auth_status，1=已授权）。
     * ★ T-FIX-ADM-02（WEB-01）：后端**没有** GET /admin/miniapp/auth-status 这条路由。
     *   原实现真实分支去 fetch 它 → 未匹配路由被全局兜底包成 HTTP 200 + 5000 + system error 日志，
     *   商户端每次进入桌台页都刷一条噪音日志。能力本就未接通（端点定稿缺口见缺陷单 OBS-4），
     *   故真实分支不再发请求，直接返回 { authStatus: null } = 状态未知 ——
     *   UI 不因此拦截，只有明确 0 才禁用按钮并引导授权（AC-03）。
     *   ★ 真实模式的授权态另有来源：IF-SF-018 明确「不新增 auth-status 端点」，3020（单桌物料端点
     *   兼授权探针）才是权威判定 → QrSheet 按 3020 置灰并展示引导文案。
     *   行为零变化（修复前也是拿不到 → null），只消除 404→5000 日志噪音；不新增后端端点。
     */
    miniappAuth: async () => {
      if (USE_MOCK) {
        // Mock 分支保留原形（request 在 mock 模式不触网，只回 mock 数据）
        return unwrap(await request('/admin/miniapp/auth-status', { mockFn: () => mock.miniappAuth }))
      }
      return { authStatus: null }
    },
    // IF-PRE-01 v1.3: the server plans; the operator collects and settles ONE order.
    prepareCheckout: async (payload) => {
      const originalSnapshot = captureContext()
      const context = await verifyTableContext(payload.tableId)
      if (!isCurrentContext(originalSnapshot)) throw new ApiError(4090, '原页面上下文已变化')
      if (!['cash', 'member'].includes(payload.method)) throw new ApiError(1000, '不支持该收款方式')
      const assets = payload.method === 'member' ? (payload.payments || []) : []
      if (assets.some((p) => ![2, 3, 4].includes(p.channel) || !Number.isSafeInteger(p.amount) || p.amount <= 0)
        || new Set(assets.map((p) => p.channel)).size !== assets.length) throw new ApiError(1000, '资产渠道或金额不合法')
      const memberId = String(payload.memberId || '').trim()
      if ((memberId && !/^\d+$/.test(memberId)) || (assets.length && !memberId)) throw new ApiError(1000, '请填写有效会员编号')
      const d = USE_MOCK ? { orders: [{ orderNo: `demo-${payload.tableId}`, status: 0, payAmount: moneyToFen(payload.amount) }] }
        : await fetchTableBill(payload.tableId, true)
      const orderNos = (d.orders || []).filter((o) => o.status === 0).map((o) => String(o.orderNo))
      if (!orderNos.length) throw new ApiError(3007, '该桌没有待收款订单，请刷新账单')
      if (!isCurrentContext(originalSnapshot)) throw new ApiError(4090, '原页面上下文已变化')
      const operation = { kind: 'checkout', version: 3, context, key: operationKey('settle'), tableId: String(payload.tableId),
        memberId: memberId || null, remainingOrderNos: orderNos, remainingAssets: assets.map((p) => ({ ...p })), completed: [], current: null }
      return api.table.planNextCheckout(operation)
    },
    planNextCheckout: async (operation) => {
      assertOriginalContext(operation?.context, operation?.tableId)
      if (operation?.version !== 3 || operation.kind !== 'checkout' || operation.current || !operation.remainingOrderNos?.length) {
        throw new ApiError(3007, '请先核对当前订单收款结果')
      }
      const body = { tableId: operation.tableId, orderNos: operation.remainingOrderNos,
        assetPayments: operation.remainingAssets, ...(operation.memberId ? { memberId: operation.memberId } : {}) }
      const plan = unwrap(await request('/admin/order/settle-plan', { method: 'POST', body,
        mockFn: () => mock.planCheckout(body),
      }))
      validateCheckoutPlan(plan, body)
      operation.plan = plan
      const first = plan.orders[0]
      operation.current = { idemKey: `${operation.key}-${first.orderNo}`, cashAmount: first.cashAmount,
        payAmount: first.payAmount, pointCapAmount: first.pointCapAmount, confirmed: false, attempted: false,
        body: { orderNo: String(first.orderNo), payments: first.payments.map((p) => ({ ...p })),
          ...(first.memberId != null ? { memberId: String(first.memberId) } : {}) } }
      return operation
    },
    checkout: async (operation, onProgress = () => {}) => {
      assertOriginalContext(operation?.context, operation?.tableId)
      const entry = operation?.version === 3 && operation.kind === 'checkout' && operation.current
      if (!entry || !entry.confirmed) throw new ApiError(1000, '请先确认当前一单实际收款')
      entry.attempted = true
      onProgress(operation)
      const result = unwrap(await request('/admin/order/settle', { method: 'POST', body: entry.body,
        idemKey: entry.idemKey, timeoutMs: 12000,
        mockFn: () => ({ orderNo: entry.body.orderNo, payAmount: entry.payAmount, payments: entry.body.payments, paidAt: new Date().toISOString() }),
      }))
      operation.completed.push({ ...result, memberId: entry.body.memberId || null, cashAmount: entry.cashAmount })
      operation.remainingOrderNos = operation.remainingOrderNos.filter((no) => String(no) !== entry.body.orderNo)
      operation.remainingAssets = operation.remainingAssets.map((p) => ({ ...p,
        amount: p.amount - (entry.body.payments.find((paid) => paid.channel === p.channel)?.amount || 0) })).filter((p) => p.amount > 0)
      operation.current = null
      operation.plan = null
      clearBillMemo(String(operation.tableId))
      onProgress(operation)
      return result
    },
    checkoutStatus: async (operation) => {
      const entry = operation?.version === 3 && operation.current
      if (!entry) throw new ApiError(3007, '没有待核对的当前订单')
      if (USE_MOCK) return { orderNo: entry.body.orderNo, status: 0 }
      const d = await fetchTableBill(operation.tableId, true)
      const row = (d.orders || []).find((o) => String(o.orderNo) === entry.body.orderNo)
      return { orderNo: entry.body.orderNo, status: row?.status ?? null }
    },
    // T13 日结报表
    settlement: async () => {
      if (!USE_MOCK) {
        const shopId = shopIdOf()
        const res = await request('/admin/daily-settle', { params: { shopId } })
        const d = res.data || {}
        return {
          asOf: d.date, shopId: d.shopId,
          channels: channelSummary(d.byChannel, d.refundByChannel, d.netByChannel),
          totals: { income: yuan(d.payAmount), refund: yuan(d.refundAmount), net: yuan(d.netAmount) },
          checkResult: d.checkResult,
          restrictedMetrics: d.restrictedMetrics || [],
          stats: { orderCount: d.orderCount || 0, refundCount: d.refundCount || 0,
            refundAmount: yuan(d.refundAmount), discount: yuan(d.discountAmount) },
          unpaidTables: [], pendingRefunds: [],
        }
      }
      return unwrap(await request('/admin/daily-settle', { mockFn: () => mock.settlement }))
    },
  },

  report: {
    member: async ({ dateStart, dateEnd, orderBy = 'totalPayAmount', page = 1, pageSize = 20 }) => {
      const context = requireShopContext(true)
      const params = { dateStart, dateEnd, orderBy, page, pageSize }
      if (context.mode === 'SHOP') params.shopId = context.shopId
      return unwrap(await request('/admin/report/member', { params,
        mockFn: () => mock.memberReport(params),
      }))
    },
  },

  kitchen: {
    snapshot: async id => {
      const context = requireShopContext()
      return unwrap(await request(`/admin/kitchen/order/${encodeURIComponent(id)}`, { params: { shopId: context.shopId }, timeoutMs: 12000 }))
    },
    execute: async command => {
      const context = requireShopContext()
      if (command.tenantId !== context.tenantId || command.actorId !== context.actorId || command.shopId !== context.shopId) throw new ApiError(4090, '请回到原账号、原门店恢复')
      const target = command.action === 'FINISH_ITEM' ? command.itemId : command.ticketId
      if (!/^\d+$/.test(target) || !['ACCEPT_TICKET', 'FINISH_ITEM', 'FINISH_TICKET'].includes(command.action)) throw new ApiError(1000, '原厨房操作待核对')
      const path = command.action === 'FINISH_ITEM' ? `/admin/kitchen/item/${target}/finish` : `/admin/kitchen/order/${target}/${command.action === 'ACCEPT_TICKET' ? 'accept' : 'finish'}`
      return unwrap(await request(path, { method: 'POST', timeoutMs: 12000 }))
    },
    compensate: async () => {
      const context = requireShopContext()
      const rows = unwrap(await request('/admin/kitchen/compensate', { params: { shopId: context.shopId }, timeoutMs: 12000 })) || []
      return kitchenRows(rows, context)
    },
    // K01 待制作/制作中；卡片明细逐单拉 K02 items
    orders: async () => {
      if (!USE_MOCK) {
        const context = requireShopContext()
        const res = await request('/admin/kitchen/orders', { params: { shopId: context.shopId }, timeoutMs: 12000 })
        return kitchenRows(res.data || [], context)
      }
      return unwrap(await request('/admin/kitchen/orders', { mockFn: () => mock.orders.map((o) => ({ ...o, items: o.items.map((it, i) => ({ ...it, id: `${o.id}-item-${i}` })) })) }))
    },
    // 售罄菜名列表：菜品列表过滤 soldOut（后端无独立售罄清单端点）
    soldOut: async () => {
      if (!USE_MOCK) {
        throw new ApiError(4090, '售罄清单请在所选门店的菜品页查看')
      }
      return unwrap(await request('/admin/kitchen/orders', { mockFn: () => mock.soldOutDishes }))
    },
    accept: async (id) => {
      if (!USE_MOCK) return unwrap(await request(`/admin/kitchen/order/${id}/accept`, { method: 'POST' }))
      return unwrap(await request(`/admin/kitchen/${id}/accept`, { method: 'POST', mockFn: () => ({ ok: true }) }))
    },
    finish: async (id) => {
      if (!USE_MOCK) return unwrap(await request(`/admin/kitchen/order/${id}/finish`, { method: 'POST' }))
      return unwrap(await request(`/admin/kitchen/${id}/finish`, { method: 'POST', mockFn: () => ({ ok: true }) }))
    },
    // 单行出品（KDS 划菜落库）：整单 finish 是防漏菜闸门，必须先逐行出品
    finishItem: async (itemId) => {
      if (!USE_MOCK) return unwrap(await request(`/admin/kitchen/item/${itemId}/finish`, { method: 'POST' }))
      return unwrap(await request(`/admin/kitchen/item/${itemId}/finish`, { method: 'POST', mockFn: () => ({ ok: true }) }))
    },
    // K05 only prepares a fixed plan; completion happens on the shared refund page.
    prepareRefund: async (operation) => validateRefundPlan(unwrap(await request(`/admin/kitchen/item/${encodeURIComponent(operation.itemId)}/refund`, {
      method: 'POST', body: operation.body, idemKey: operation.key, timeoutMs: 12000,
      mockFn: () => mock.prepareKitchenRefund(operation.key, operation.itemId, operation.body),
    }))),
    // K09 取消厨房票：reason 1重复推票 2测试·联调单 3其他（remark 必填 ≤200 字）；
    // 仅待接单(0) 票可取消，不可逆、不退款。断线期间不排队——回放一张状态可能已变的票风险更大
    cancel: async (id, reason, remark) => {
      if (!USE_MOCK) return unwrap(await request(`/admin/kitchen/order/${id}/cancel`, { method: 'POST', body: { reason, remark: remark || null } }))
      return unwrap(await request(`/admin/kitchen/order/${id}/cancel`, { method: 'POST', mockFn: () => ({ ok: true }) }))
    },
  },

  /** 点单用菜单（与 KDS 共用售罄实时状态，§5.1 S3）——复用菜品域端点 */
  menu: {
    dishes: async options => {
      if (!USE_MOCK) {
        const { catMap, rows } = await rawDishes(options)
        return rows.map((d) => ({
          id: d.id,
          name: d.name,
          categoryId: d.categoryId == null ? null : String(d.categoryId),
          category: catMap[d.categoryId] || '未分类',
          price: yuan(d.price),
          status: d.soldOut === 1 ? 'sold_out' : d.status === 1 ? 'on_sale' : 'off_sale',
          spec: null,
        }))
      }
      return unwrap(await request('/admin/dish/list', { mockFn: () => demoDishes(mock.menuDishes) }))
    },
    // Category IDs are selection values; names are presentation only.
    categories: async () => {
      if (!USE_MOCK) {
        return (await rawCategories()).map(c => ({ id: String(c.id), name: c.name }))
      }
      return unwrap(await request('/admin/dish/category/list', { mockFn: () => demoCategories(mock.menuDishes) }))
    },
  },

  /** 桌台已点明细 / 下单 / 结账 */
  order: {
    // 会话已点明细（结账页/退款页共用）：父行（套餐子行不展示），cooking 来自厨房单状态
    lines: async (tableId) => {
      if (!USE_MOCK) {
        const d = await fetchTableBill(tableId)
        return (d.lines || []).map((l) => ({
          id: String(l.itemId),
          orderId: String(l.orderId),
          orderNo: l.orderNo,
          orderStatus: l.orderStatus,
          name: l.dishName,
          price: yuan(l.unitPrice),
          // 单份实付价（退款页展示口径：退的是实付，不是菜单价；结账页仍用 price）
          paidPrice: l.qty > 0 ? yuan(Math.round(l.payableAmount / l.qty)) : yuan(l.unitPrice),
          qty: l.qty,
          refunded: l.refundQty || 0,
          cooking: !!l.cooking,
        }))
      }
      return unwrap(await request('/admin/order/lines', { mockFn: () => mock.tableOrderLines[tableId] || [] }))
    },
    /**
     * 账单（**服务端算**，与退款同一个铁律）：合计 / 已退 / 会员抵扣 / 实付（待收）。
     * 实付 = 待支付订单应付合计；收款以 table.checkout（逐单 settle）为准，页面不自己减。
     */
    bill: async (tableId, fresh = false) => {
      if (!USE_MOCK) {
        const d = await fetchTableBill(tableId, fresh)
        return {
          subtotal: yuan((Number(d.originAmount) || 0) - (Number(d.discountAmount) || 0)),
          refunded: yuan(d.refundAmount),
          deduct: yuan(d.memberDeductAmount),
          payable: yuan(d.payableAmount), paid: yuan(d.paidAmount),
          orders: (d.orders || []).map((o) => ({ ...o, cashAmount: o.cashAmount == null ? null : yuan(o.cashAmount) })),
        }
      }
      return unwrap(await request('/admin/order/bill', {
        mockFn: () => mock.orderBill(mock.tableOrderLines[tableId] || []),
      }))
    },
    // T07：先固定当前会话、请求和业务键，页面持久化后才可提交。
    session: orderSessionOf,
    prepareSubmit: async (payload) => {
      const originalSnapshot = captureContext()
      const context = await verifyTableContext(payload.tableId)
      if (!isCurrentContext(originalSnapshot)) throw new ApiError(4090, '原页面上下文已变化')
      const identity = currentSession()
      const sessionNo = await orderSessionOf(payload.tableId)
      if (!isCurrentContext(originalSnapshot)) throw new ApiError(4090, '原页面上下文已变化')
      return {
        version: 1, context, key: operationKey('order'), tableId: String(payload.tableId),
        body: {
          sessionNo,
          items: (payload.lines || []).map((l) => ({ dishId: l.dishId ?? l.id, skuId: l.skuId ?? null, qty: l.qty })),
          remark: payload.remark || '',
        },
      }
    },
    submit: async (operation) => {
      assertOriginalContext(operation?.context, operation?.tableId)
      if (operation?.version !== 1 || !operation.key || !operation.body?.sessionNo
        || !Array.isArray(operation.body.items) || !operation.body.items.length) {
        throw new ApiError(1000, '请先准备并保存本次点单申请')
      }
      // 未知结果重试直接用原 body/sessionNo/key，不能重新解析成另一开台会话。
      return unwrap(await request('/admin/order/create', {
        method: 'POST', body: operation.body, idemKey: operation.key, timeoutMs: 12000,
        mockFn: () => ({ ok: true }),
      }))
    },
  },

  /** 退款（§5.4）：金额与分摊一律服务端算，UI 只展示并锁定 */
  refund: {
    // 后端无该端点：渠道/原因是纯展示字典，沿用本地常量（R1 残留，不含业务数据）
    context: async () => {
      if (!USE_MOCK) return { channels: mock.refundChannels, reasons: mock.refundReasons }
      return unwrap(await request('/admin/refund/apply', { mockFn: () => ({ channels: mock.refundChannels, reasons: mock.refundReasons }) }))
    },
    /**
     * 预览分摊（R1-残2 已补端点 POST /admin/refund/preview，按桌只读）：
     * 入参是「退哪些菜」，出参是金额 / 各渠道分摊 / 可退上限 / 逐行退款额（全服务端算）。
     * ★ UI 不自己算钱（§5.4 规则 1）。后端分「分」，这里统一转「元」并补渠道展示字段。
     */
    preview: async (payload) => {
      if (!USE_MOCK) {
        const res = await request('/admin/refund/preview', {
          method: 'POST',
          body: {
            tableId: payload.tableId,
            lines: (payload.lines || []).map((l) => ({ orderItemId: l.id, qty: l.qty })),
            manualAmount: payload.manualAmount != null && payload.manualAmount > 0
              ? cents(payload.manualAmount)
              : null,
          },
        })
        const d = unwrap(res) || {}
        const CH = { 1: ['wechat', '微信支付'], 2: ['member', '储值本金'], 3: ['gift', '储值赠金'], 4: ['point', '积分抵扣'], 5: ['cash', '现金'] }
        const rows = (d.channels || []).map((c) => ({
          code: (CH[c.channel] || [])[0] || `ch${c.channel}`,
          label: (CH[c.channel] || [])[1] || `渠道${c.channel}`,
          paid: yuan(c.paid),
          refund: yuan(c.refund),
          tail: false,
          tailDiff: 0,
        }))
        const refundSum = (d.channels || []).reduce((sum, c) => sum + Number(c.refund || 0), 0)
        if (refundSum !== Number(d.amount || 0)) throw new ApiError(-1, '退款渠道金额不一致，请联系管理员核对；请勿交付现金')
        return {
          amount: yuan(d.amount),
          cap: yuan(d.cap),
          allocation: rows,
          lines: (d.lines || []).map((l) => ({ id: String(l.orderItemId), orderNo: l.orderNo, refund: yuan(l.amount) })),
          orders: (d.orders || []).map((o) => ({ orderNo: o.orderNo, amount: yuan(o.amount), cap: yuan(o.cap) })),
        }
      }
      return unwrap(await request('/admin/refund/preview', {
        mockFn: () => {
          const ls = mock.tableOrderLines[payload.tableId] || []
          const picked = payload.lines || []
          const amount = payload.manualAmount != null && payload.manualAmount > 0
            ? payload.manualAmount
            : picked.reduce((s, p) => {
              const l = ls.find((x) => x.id === Number(p.id))
              return s + (l ? l.price * p.qty : 0)
            }, 0)
          const lineRows = picked
            .map((p) => {
              const l = ls.find((x) => x.id === Number(p.id))
              return l ? { id: l.id, refund: l.price * p.qty } : null
            })
            .filter(Boolean)
          return {
            amount,
            cap: mock.refundCap(ls),
            allocation: mock.allocateRefund(amount),
            lines: lineRows,
          }
        },
      }))
    },
    // Build and persist the exact prepare request BEFORE its first network attempt.
    prepareOperation: async (payload) => {
      const originalSnapshot = captureContext()
      const context = await verifyTableContext(payload.tableId)
      if (!isCurrentContext(originalSnapshot)) throw new ApiError(4090, '原页面上下文已变化')
      const preview = await api.refund.preview({ ...payload, manualAmount: payload.manual ? payload.amount : null })
      if (preview.amount <= 0) throw new ApiError(3007, '没有可退款金额，请刷新')
      if (!isCurrentContext(originalSnapshot)) throw new ApiError(4090, '原页面上下文已变化')
      const key = operationKey('refund')
      const reason = [payload.reason, payload.note].filter(Boolean).join('；').trim()
      const groups = {}
      for (const line of payload.manual ? [] : payload.lines || []) {
        const row = preview.lines.find((l) => String(l.id) === String(line.id))
        const orderNo = row?.orderNo || (USE_MOCK ? `demo-${payload.tableId}` : null)
        if (!orderNo) throw new ApiError(1000, '所选菜品缺少订单归属，请刷新')
        ;(groups[orderNo] ||= []).push({ orderItemId: String(line.id), qty: line.qty })
      }
      const orders = USE_MOCK ? [{ orderNo: `demo-${payload.tableId}`, amount: preview.amount, cap: preview.cap }]
        : (preview.orders || []).filter((o) => payload.manual ? o.cap > 0 : o.amount > 0)
      if (payload.manual && orders.length !== 1) throw new ApiError(1000, '手动退款仅支持一张可退订单，请按菜品退款')
      const requests = orders.map((o) => ({ idemKey: `${key}-${o.orderNo}`, body: { orderNo: String(o.orderNo), reason,
        ...(payload.manual ? { refundAmount: moneyToFen(preview.amount) } : { items: groups[o.orderNo] }) } }))
      if (!requests.length || requests.some((r) => !payload.manual && !r.body.items?.length)) throw new ApiError(1000, '没有可受理的退款明细')
      return { kind: 'refund', version: 3, context, key, tableId: String(payload.tableId), preview, requests, index: 0, completed: [], plan: null }
    },
    preparePlan: async (operation) => {
      assertOriginalContext(operation?.context, operation?.tableId)
      const entry = operation?.version === 3 && operation.requests?.[operation.index]
      if (!entry) throw new ApiError(1000, '原退款准备请求不存在，请先核对记录')
      return validateRefundPlan(unwrap(await request('/admin/refund/prepare', { method: 'POST', body: entry.body,
        idemKey: entry.idemKey, timeoutMs: 12000, mockFn: () => mock.prepareRefund(entry.idemKey, entry.body, operation.tableId),
      })))
    },
    query: async (refundNo) => validateRefundPlan(unwrap(await request(`/admin/refund/${encodeURIComponent(refundNo)}`, {
      timeoutMs: 12000, mockFn: () => mock.queryRefund(refundNo),
    }))),
    refresh: async (plan, context) => {
      assertOriginalContext(context, plan.tableId)
      return validateRefundPlan(unwrap(await request(`/admin/refund/${encodeURIComponent(plan.refundNo)}/refresh`, {
        method: 'POST', timeoutMs: 12000, mockFn: () => mock.queryRefund(plan.refundNo),
      })))
    },
    plans: async (page = 1) => {
      const data = unwrap(await request('/admin/refund/plans', { params: { page, pageSize: 20 },
        mockFn: () => mock.refundPlans(page),
      }))
      return { ...data, records: (data?.records || []).map(validateRefundPlan) }
    },
    start: async (plan, context) => {
      assertOriginalContext(context, plan.tableId)
      return validateRefundPlan(unwrap(await request(`/admin/refund/${encodeURIComponent(plan.refundNo)}/start`, {
      method: 'POST', body: { planVersion: plan.planVersion }, timeoutMs: 12000,
      mockFn: () => mock.advanceRefund(plan.refundNo, 'start'),
    })))
    },
    confirm: async (plan, context) => {
      assertOriginalContext(context, plan.tableId)
      return validateRefundPlan(unwrap(await request(`/admin/refund/${encodeURIComponent(plan.refundNo)}/confirm`, {
      method: 'POST', body: { planVersion: plan.planVersion, confirmedCashAmount: plan.cashAmount, cashRefundConfirmed: plan.cashAmount > 0 },
      timeoutMs: 12000, mockFn: () => mock.advanceRefund(plan.refundNo, 'confirm'),
    })))
    },
    cancel: async (plan, cashNotDeliveredConfirmed = false, context) => {
      assertOriginalContext(context, plan.tableId)
      return validateRefundPlan(unwrap(await request(`/admin/refund/${encodeURIComponent(plan.refundNo)}/cancel`, {
      method: 'POST', body: { planVersion: plan.planVersion, ...(cashNotDeliveredConfirmed ? { cashNotDeliveredConfirmed: true } : {}) },
      timeoutMs: 12000, mockFn: () => mock.advanceRefund(plan.refundNo, 'cancel'),
    })))
    },
  },

  account: {
    roles: async () => unwrap(await request('/admin/role/list', { mockFn: () => mock.roles.map(role => ({ ...role })) })),
    scope: async (id) => unwrap(await request(`/admin/account/${id}/shop-scope`)),
    updateScope: async (id, body) => unwrap(await request(`/admin/account/${id}/shop-scope`, { method: 'PUT', body })),
    assignRoles: async (id, ids) => unwrap(await request(`/admin/account/${id}/roles`, { method: 'PUT', body: ids })),
    disable: async (id) => unwrap(await request(`/admin/account/${id}/disable`, { method: 'POST' })),
    resetPassword: async (id, newPassword) => unwrap(await request(`/admin/account/${id}/reset-pwd`, { method: 'POST', body: { newPassword } })),
    list: async ({ page = 1, pageSize = 20 } = {}) => {
      if (USE_MOCK) return { records: mock.accounts.slice((page - 1) * pageSize, page * pageSize), total: mock.accounts.length, page, pageSize }
      const res = await request('/admin/account/list', { params: { page, pageSize } })
      return readPage(unwrap(res), a => ({
          id: a.id,
          avatarName: a.realName || a.username,
          role: a.isSuper === 1 ? 'super' : '',
          username: a.username, isSuper: a.isSuper === 1, roleIds: a.roleIds || [],
          shopScope: a.shopScope || { mode: 'NONE', shopIds: [], authorizationVersion: 0 },
          status: a.status === 1 ? 'active' : 'disabled',
          phone: '',
          store: '',
          lastLogin: a.lastLoginAt ? String(a.lastLoginAt).slice(5, 16).replace('T', ' ') : '—',
          createdBy: '',
      }))
    },
    find: async (id, options) => {
      if (USE_MOCK) return mock.accounts.find(a => String(a.id) === String(id)) || null
      const identity = captureIdentity()
      const matches = row => String(row.id) === String(id)
      const records = await collectPages(async params => {
        if (!isCurrentIdentity(identity)) throw new ApiError(4090, '登录身份已变更，请重新加载')
        return api.account.list(params)
      }, { ...options, until: rows => rows.some(matches) })
      return records.find(matches) || null
    },
    // IF015: a missing/restricted asset is not zero; phone state is explicit.
    memberList: async (keyword = '', { page = 1, pageSize = 20 } = {}) => {
      const res = await request('/admin/member/list', { params: { page, pageSize, ...(keyword ? { keyword } : {}) }, mockFn: () => mock.memberList(keyword, { page, pageSize }) })
      return readPage(unwrap(res), (m) => {
        const restricted = m.assetAccess !== 'ALLOWED'
        const amount = value => restricted ? '权限受限' : value == null ? '不可用' : `¥${yuan(value).toFixed(2)}`
        return {
          id: m.id, idStr: String(m.id), nickname: m.nickname || `会员${String(m.id).slice(-4)}`,
          phone: m.phoneState === 'MASKED' ? m.phoneMasked : m.phoneState === 'UNBOUND' ? '未绑定' : '暂不可用',
          phoneState: m.phoneState, assetAccess: m.assetAccess, assetStates: m.assetStates || {},
          levelName: restricted ? '权限受限' : m.assetStates?.growth === 'UNAVAILABLE' ? '不可用' : m.levelName || (m.level == null ? '尚无等级' : `Lv.${m.level}`),
          point: restricted ? '权限受限' : m.pointBalance ?? '不可用',
          storedFen: restricted ? null : m.storedBalance, giftFen: restricted ? null : m.giftBalance,
          stored: amount(m.storedBalance), gift: amount(m.giftBalance),
          status: m.status === 1 ? 'active' : 'frozen',
          createdAt: m.createdAt == null ? '—' : new Date(Number(m.createdAt)).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }),
        }
      })
    },
    memberStoredRefund: async (memberId, refundFen, reason, requestId) => {
      if (!requestId) throw new ApiError(1000, '缺少原退款请求标识')
      return request(`/admin/member/${memberId}/stored-refund`, {
        method: 'POST', body: { refundAmount: refundFen, reason }, idemKey: requestId,
      })
    },
    memberStoredRefundResult: async (memberId, requestId) =>
      unwrap(await request(`/admin/member/${memberId}/stored-refund/result`, { params: { requestId } })),

    // IF-A12-12: tenant-shared assets. Cursors are server identifiers, never offsets.
    memberAssetFlows: async (memberId, query) => {
      const params = {}
      for (const key of ['kind', 'page', 'pageSize', 'dateStart', 'dateEnd', 'snapshotMaxId', 'cursorBeforeId']) {
        if (query[key] != null && query[key] !== '') params[key] = query[key]
      }
      return unwrap(await request(`/admin/member/${encodeURIComponent(memberId)}/asset-flows`, { params, identityOnly: true }))
    },
    memberAssetSource: async (memberId, kind, flowId) =>
      unwrap(await request(`/admin/member/${encodeURIComponent(memberId)}/asset-flows/${encodeURIComponent(kind)}/${encodeURIComponent(flowId)}/source`, { identityOnly: true })),

    // IF-A12-13: same tenant identity, strict action-specific payloads.
    assetPolicy: async () => unwrap(await request('/admin/member/asset-adjustment-policy', { identityOnly: true })),
    saveAssetPolicy: async body => unwrap(await request('/admin/member/asset-adjustment-policy', {
      method: 'PUT', identityOnly: true, body: { enabled: body.enabled, applicants: body.applicants, reviewers: body.reviewers, limits: body.limits, expectedRevision: body.expectedRevision },
    })),
    assetAdjustmentPreview: async (memberId, body) => unwrap(await request(`/admin/member/${encodeURIComponent(memberId)}/asset-adjustments/preview`, {
      method: 'POST', identityOnly: true, body: { kind: body.kind, delta: body.delta, reason: body.reason, relatedBizNo: body.relatedBizNo, evidenceRefs: body.evidenceRefs },
    })),
    createAssetAdjustment: async (memberId, body) => unwrap(await request(`/admin/member/${encodeURIComponent(memberId)}/asset-adjustments`, {
      method: 'POST', identityOnly: true, idemKey: body.requestId, body: { kind: body.kind, delta: body.delta, reason: body.reason, relatedBizNo: body.relatedBizNo, evidenceRefs: body.evidenceRefs, requestId: body.requestId, snapshotToken: body.snapshotToken, policyRevision: body.policyRevision, confirm: body.confirm },
    })),
    assetAdjustments: async query => {
      const params = {}
      for (const key of ['status', 'kind', 'memberId', 'page', 'pageSize']) if (query[key] != null && query[key] !== '') params[key] = query[key]
      return unwrap(await request('/admin/member/asset-adjustments', { params, identityOnly: true }))
    },
    assetAdjustment: async no => unwrap(await request(`/admin/member/asset-adjustments/${encodeURIComponent(no)}`, { identityOnly: true })),
    assetAdjustmentRequest: async requestId => unwrap(await request(`/admin/member/asset-adjustment-requests/${encodeURIComponent(requestId)}`, { identityOnly: true })),
    assetAdjustmentAction: async (no, action, body) => {
      if (!['review', 'cancel', 'revise', 'resume'].includes(action)) throw new ApiError(1000, '无效调整动作')
      const payload = action === 'review' ? { requestId: body.requestId, expectedVersion: body.expectedVersion, decision: body.decision, reason: body.reason }
        : action === 'revise' ? { kind: body.kind, delta: body.delta, reason: body.reason, relatedBizNo: body.relatedBizNo, evidenceRefs: body.evidenceRefs, expectedVersion: body.expectedVersion, snapshotToken: body.snapshotToken, policyRevision: body.policyRevision, confirm: body.confirm }
        : { expectedVersion: body.expectedVersion, reason: body.reason }
      return unwrap(await request(`/admin/member/asset-adjustments/${encodeURIComponent(no)}/${action}`, { method: 'POST', identityOnly: true, body: payload, ...(action === 'review' ? { idemKey: body.requestId } : {}) }))
    },

    logs: async () => {
      if (USE_MOCK) return mock.auditLogs
      const res = await request('/admin/operation-log', { params: { page: 1, pageSize: 100 } })
      const modules = { overview:'经营',dish:'菜品',home:'首页',table:'桌台',order:'订单',member:'会员',report:'报表',account:'账号',marketing:'营销',pay:'支付',kitchen:'厨房',refund:'退款',shift:'交班' }
      const actions = { adjust_stored:'调整储值',adjust_point:'调整积分',adjust_growth:'调整成长值',save_point_rule:'保存积分规则',save_level_config:'保存等级规则',coupon_issue:'发放优惠券',qrcode_reset:'重置桌码',cancel:'取消',shop_scope_update:'更新门店范围',logout:'退出登录',disable:'停用',update:'更新',reset_pwd:'重置密码',assign_roles:'分配角色',role_create:'创建角色',role_update:'更新角色',role_delete:'删除角色',role_grant:'角色授权',handover:'交班',rerun_daily_check:'重新对账',staff_update_items:'调整餐品',staff_settle:'员工结算',cash_refund_confirmed:'确认现金退款',prepare:'受理',start:'开始处理',confirm:'确认',refund_prepare:'受理退款',refund_confirm:'确认退款',refund_cancel:'取消退款',config_accepted:'受理配置',config_resumed:'恢复配置请求',config_succeeded:'配置成功',config_failed:'配置失败',config_unknown:'配置结果待确认',config_stale:'配置已更新',config_denied:'配置被拒绝' }
      const targets = {member:'会员',point_rule_config:'积分规则',member_level_config:'等级规则',coupon_template:'优惠券',dining_table:'桌台',kitchen_order:'厨房单',admin_user:'员工账号',admin_role:'角色',daily_check:'日对账',order:'订单',refund_order:'退款单',pay_config_request:'支付配置请求',dish:'菜品',shop:'门店'}
      return ((res.data || {}).records || []).map(l => ({
        id: l.id, operator: l.userId == null ? '未记录操作人' : `账号#${l.userId}`, action: `${modules[l.module] || '其他'} / ${actions[l.action] || '其他动作'}`,
        target: `${targets[l.targetType] || '其他对象'}${l.targetId ? ' #' + l.targetId : ''}`, result: 'record',
        time: l.createdAt == null ? '—' : new Date(Number(l.createdAt)).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }),
      }))
    },
    /** 权限树分组（手机编辑态用，§2.7）——后端权限平表按 module 分组 */
    groups: async () => {
      if (!USE_MOCK) {
        const res = await request('/admin/permission/list')
        const byModule = {}
        ;(res.data || []).forEach((p) => {
          (byModule[p.module] = byModule[p.module] || []).push({ id: p.id, code: p.permCode, label: p.name })
        })
        return Object.entries(byModule).map(([group, children]) => ({
          group,
          code: children[0] && children[0].code,
          children,
        }))
      }
      return unwrap(await request('/admin/permission/list', { mockFn: () => mock.permissionGroups }))
    },
    update: async (id, body) => {
      if (!USE_MOCK) return unwrap(await request(`/admin/account/${id}`, { method: 'PUT', body }))
      return unwrap(await request(`/admin/account/${id}`, { method: 'PUT', body, mockFn: () => ({ id, ...body }) }))
    },
  },

  /** 交接班日结（§5.6） */
  settlement: {
    // T13 日结报表（复用 table.settlement 同一端点）
    summary: async () => api.table.settlement(),
    // 后端无班次字典端点：真实模式不再返回 Mock 常量，直接提示暂未开放。
    shifts: async () => {
      if (!USE_MOCK) throw new ApiError(3013, '班次字典暂未开放：后端无班次端点，页面不应展示 Mock 数据')
      return unwrap(await request('/admin/shift/handover', { mockFn: () => mock.shifts }))
    },
    // The legacy operator-wide cutoff cannot represent a shop shift. Keep old receipts; no new writes.
    submit: async () => { throw new ApiError(4090, '当前仅提供门店日结查询；交班功能待班次范围完善后开放') },
  },

  shopDesign: {
    read: async () => { const scope=requireShopContext(); if(USE_MOCK)throw new ApiError(3013,'装修需要连接服务'); return unwrap(await request('/admin/shop-design', {params:{shopId:scope.shopId}})) },
    save: async body => {const scope=requireShopContext(); if(USE_MOCK)throw new ApiError(3013,'装修需要连接服务'); return unwrap(await request('/admin/shop-design',{method:'PUT',body:{...body,operation:undefined,shopId:scope.shopId}}))},
    publish: async body => {const scope=requireShopContext(); if(USE_MOCK)throw new ApiError(3013,'装修需要连接服务'); return unwrap(await request('/admin/shop-design/publish',{method:'POST',body:{...body,operation:undefined,shopId:scope.shopId}}))},
    preview: async design => {const scope=requireShopContext(); if(USE_MOCK)throw new ApiError(3013,'装修需要连接服务'); return unwrap(await request('/admin/shop-design/preview',{method:'POST',body:{design,shopId:scope.shopId}}))},
    request: async (id,operation) => unwrap(await request(`/admin/shop-design/requests/${encodeURIComponent(id)}`,{params:{operation}})),
    entry: async () => {const scope=requireShopContext(); if(USE_MOCK)throw new ApiError(3013,'需要连接平台生成入口'); return unwrap(await request(`/admin/shop/${scope.shopId}/entry`,{method:'POST'}))},
  },

  homeBlock: {
    content: async id => {
      requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      return unwrap(await request(`/admin/home/block/${encodeURIComponent(id)}/content`, { timeoutMs: 12000 }))
    },
    preview: async body => {
      const scope = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      const fields = ['blockId','title','sort','status','startAt','endAt','items']
      const payload = Object.fromEntries(fields.map(key => [key, body[key]]))
      payload.items = (body.items || []).map(item => ({ dishId: item.dishId }))
      return unwrap(await request('/admin/home/block/preview', { method: 'POST', body: { ...payload, shopId: scope.shopId }, timeoutMs: 12000 }))
    },
    publish: async body => {
      const scope = requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      const fields = ['requestId','expectedRevision','blockId','title','sort','status','startAt','endAt','items']
      const payload = Object.fromEntries(fields.map(key => [key, body[key]]))
      payload.items = (body.items || []).map(item => ({ dishId: item.dishId }))
      return unwrap(await request('/admin/home/block/publish', { method: 'POST', body: { ...payload, shopId: scope.shopId }, idemKey: body.requestId, timeoutMs: 12000 }))
    },
    request: async requestId => {
      requireShopContext()
      if (USE_MOCK) throw new ApiError(3013, '需要连接真实服务')
      return unwrap(await request(`/admin/home/requests/${encodeURIComponent(requestId)}`, { timeoutMs: 12000 }))
    },
    // H01 区块列表
    list: async () => {
      if (!USE_MOCK) {
        const shopId = shopIdOf()
        const res = await request('/admin/home/blocks', { params: { shopId } })
        const typeLabel = { 1: 'banner', 2: '套餐轮播', 3: '菜品推荐', 4: '领券', 5: '储值入口' }
        return (res.data || []).map((b) => ({
          id: b.id,
          name: b.title,
          type: typeLabel[b.type] || '区块',
          enabled: b.status === 1,
          items: b.itemCount || 0,
          seq: b.sort || 0,
        }))
      }
      return unwrap(await request('/admin/home/blocks', { mockFn: () => mock.homeBlocks }))
    },
    // H03 编辑（逐块提交；排序调整也是一次带 sort 的 PUT）
    save: async (payload) => {
      if (!USE_MOCK) {
        const typeCode = { banner: 1, 套餐轮播: 2, 菜品推荐: 3, 领券: 4, 储值入口: 5 }
        await Promise.all((payload.blocks || []).map((b) => request(`/admin/home/block/${b.id}`, {
          method: 'PUT',
          body: {
            title: b.name || b.title,
            type: typeof b.type === 'number' ? b.type : typeCode[b.type],
            sort: b.seq ?? b.sort,
            status: b.enabled === false ? 0 : 1,
          },
        })))
        return { ok: true }
      }
      return unwrap(await request('/admin/home/block', { method: 'POST', body: payload, mockFn: () => ({ ok: true }) }))
    },
  },

  pay: {
    config: async () => unwrap(await request('/admin/pay/config', { mockFn: () => ({ status: 0, version: 0, activeVersion: 0, validationSource: 'STUB' }) })),
    save: async (payload) => {
      if (USE_MOCK) throw notImpl('演示模式支付配置验证')
      return unwrap(await request('/admin/pay/config', { method: 'PUT', timeoutMs: 15000, body: {
        appid: payload.appid, mchId: payload.mchId, apiV3Key: payload.apiV3Key,
        privateKeyPem: payload.privateKeyPem, certSerialNo: payload.certSerial,
        confirmPassword: payload.confirmPassword, requestId: payload.requestId, expectedVersion: payload.expectedVersion,
      } }))
    },
    verify: async (payload) => {
      if (USE_MOCK) throw notImpl('演示模式支付配置验证')
      return unwrap(await request('/admin/pay/config/verify', { method: 'POST', timeoutMs: 15000, body: payload }))
    },
    request: async (requestId, operation) => unwrap(await request(`/admin/pay/config/requests/${encodeURIComponent(requestId)}`, { params: { operation } })),
    resume: async (requestId, payload) => {
      if (USE_MOCK) throw notImpl('演示模式支付配置恢复')
      return unwrap(await request(`/admin/pay/config/requests/${encodeURIComponent(requestId)}/resume`, { method: 'POST', timeoutMs: 15000, body: payload }))
    },
  },
}

export default api
