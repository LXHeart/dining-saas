/**
 * useInstallGate · 安装引导的**廉价前置闸门**（体积闸门，不是判定闸门）
 *
 * ★ 为什么需要它：BannerSlot 挂到 AppShell 后进入首屏关键路径，
 *   而它对 useInstallPrompt 的静态 import 会把那套状态机（7.2 kB 源码，
 *   连带 usePrint 的 localStorage 读写）整包拖进主 chunk —— 实测主 chunk
 *   160.46 kB → 165.73 kB，**超出 ≤165 kB 的体积预算**。
 *
 *   但安装引导是 P2（最低优先级）：要 3 个不同自然日 + 停留 60s 才可能触发。
 *   绝大多数会话（首屏、CRUD 操作、结账）**永远不可能**看到它。
 *   → 所以先用 localStorage 做一次 O(1) 预判：绝大多数会话在这里就被否决，
 *     整包状态机**按需动态 import**，永不进首屏。
 *
 * ★ 铁律：这是**体积闸门**，不是**判定闸门**。
 *   预判只做「读到 localStorage 就能确定否决」的那几条（不依赖计时器 / 运行时事件），
 *   凡是「可能成立」的一律放行去加载真模块，由 useInstallPrompt 独自裁决。
 *   宁可多加载一次（假阳性，代价是一次 7 kB 的懒加载），
 *   也绝不漏判（假阴性 = 安装引导对合格用户不出现，直接违反 05 §B.1.1）。
 *   所以这里**不复刻**「停留 60s / 完成关键任务 / KDS 忙闲」这些依赖运行时状态的规则。
 */

const DAY = 864e5
const KEY = 'pwa.state'

/** 与 useInstallPrompt 的 ① ③ ⑤ ⑥ 四条一致（② 依赖计时器，预闸门不管） */
function cheapReject() {
  let s
  try {
    const raw = localStorage.getItem(KEY)
    s = raw ? JSON.parse(raw) : {}
  } catch {
    return false // 隐私模式 / 损坏：读不到就放行，交给真模块处理
  }
  if (!s || typeof s !== 'object') return false

  const visitDays = Array.isArray(s.visitDays) ? s.visitDays : []
  if (visitDays.length < 3) return true // ① 至少 3 个不同自然日
  if (s.installed) return true // ③ 已安装：永久不再渲染
  if (Number(s.dismissedCount) >= 3) return true // ⑤ 累计关闭 ≥ 3 次
  if (s.permanentDismissed) return true // ⑥ 「不再提示」
  if (Date.now() - (Number(s.lastShownAt) || 0) <= 7 * DAY) return true // ④ 距上次展示 ≥ 7 天
  return false
}

/** 已安装 / standalone：这两种情况连 chunk 都不该拉 */
function alreadyInstalled() {
  if (typeof window === 'undefined') return true
  if (window.matchMedia?.('(display-mode: standalone)').matches === true) return true
  if (navigator.standalone === true) return true
  return false
}

/** 是否**可能**该显示安装引导（可能为真，不保证为真） */
export function maybeInstallEligible() {
  if (alreadyInstalled()) return false
  return !cheapReject()
}
