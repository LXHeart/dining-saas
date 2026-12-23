/**
 * API 全局开关。
 *
 * <p><b>切真接口只改这里一处</b>：把 `VITE_USE_MOCK` 改成 false，
 * 并在 `dining-miniapp/.env.local` 里填好 `VITE_API_BASE_URL` 即可。
 * 业务代码一律只 import `./mini`，不感知底层是 mock 还是 HTTP。
 */

/** true = 走本地 Mock 数据；false = 走真实后端 HTTP */
export const USE_MOCK = import.meta.env.VITE_USE_MOCK === 'true'

/** No implicit store. An explicit verified entry selects the shop. */
export const DEFAULT_SHOP_ID = ''

/**
 * 真实后端地址（USE_MOCK=false 时生效）。
 *
 * <p>取值顺序：
 * 1. `VITE_API_BASE_URL` —— 唯一正式来源，模拟器 / 真机通用，真机必须显式设置；
 * 2. 仅 devtools（微信开发者工具）回退 `http://127.0.0.1:8080`（跑在 Mac 本机的后端）；
 * 3. mock 模式不发任何网络请求，BASE_URL 只参与作用域标识，用不可路由的占位值；
 * 4. 其余情况（真机 / 正式包且非 mock）**不再内置任何写死地址**：缺少
 *    `VITE_API_BASE_URL` 时加载配置即抛错，避免静默请求一个不可达地址。
 *
 * <p>为什么取消写死的局域网回退值：写死的 Mac DHCP 地址换网络、换机器就失效，
 * 真机在 4G/5G 下根本路由不到，表现为「网络异常，请重试」这种没有指向性的失败，
 * 排查成本极高。真机地址只能由构建方显式提供（`dining-miniapp/.env.local`
 * 或 CI 环境变量），本文件不再内置任何默认地址。
 */

/** 仅 devtools 使用的本机后端地址（真机上 127.0.0.1 指手机自己，不可用于真机） */
const DEVTOOLS_BASE_URL = 'http://127.0.0.1:8080'

/** mock 模式占位值：不可路由，只参与作用域标识（mock 分支不发任何网络请求） */
const MOCK_BASE_URL = 'mock://local'

let platform = 'devtools'
try {
  platform = (typeof uni.getDeviceInfo === 'function' && uni.getDeviceInfo().platform)
    || uni.getSystemInfoSync().platform
} catch (e) { /* 取不到运行环境时按模拟器处理 */ }

/**
 * 解析真实后端地址。
 *
 * @returns {string} 真实后端基地址
 * @throws {Error} 真机构建（USE_MOCK=false）未设置 `VITE_API_BASE_URL` 时立即抛出
 */
function resolveBaseUrl () {
  const configured = import.meta.env.VITE_API_BASE_URL
  if (configured) return configured
  if (platform === 'devtools') return DEVTOOLS_BASE_URL
  if (USE_MOCK) return MOCK_BASE_URL
  throw new Error(
    '未配置 VITE_API_BASE_URL：真机构建无法确定后端地址，请在 dining-miniapp/.env.local 中设置'
    + '（例：VITE_API_BASE_URL=http://<后端可达IP>:<端口>）。'
  )
}

export const BASE_URL = resolveBaseUrl()

/** Platform application identifier; never a merchant selector. */
export const APP_ID = import.meta.env.VITE_APP_ID || ''
/** 请求超时（毫秒） */
export const TIMEOUT = 15000
