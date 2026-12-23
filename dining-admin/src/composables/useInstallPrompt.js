import { computed, ref } from 'vue'
import { PWA_STATE_KEY, readPwaState, writePwaState } from '@/composables/usePrint.js'

/**
 * useInstallPrompt ·「添加到主屏幕」引导状态机（05 §B）
 *
 * 三条递减原则（05 §B.1）：
 *  1. 先证明价值，再索取安装 → 至少 3 个不同自然日访问过 + 本次会话停留 ≥60s 或完成过关键任务
 *  2. 用 banner，不用 modal（Android）；iOS 用 Bottom Sheet
 *  3. 拒绝要真的算数 → 关一次冷却 7 天，关满 3 次或「不再提示」永久安静
 *
 * ★ visitDays 计数口径（05 §B.1.2）：数组按「自然日」去重，同一天刷新 20 次 length 仍为 1。
 *   禁止用计数器。
 *
 * ★ 文案铁律：不出现「PWA」「安装」「Web App」这类术语。商户只听得懂
 *   「把图标放到桌面，下次点一下就能开」。
 */

const DAY = 864e5

/* --------------------------- 平台判定 --------------------------- */
const ua = typeof navigator !== 'undefined' ? navigator.userAgent : ''

/** iOS Safari（无 beforeinstallprompt，必须手动引导） */
export const isIOS =
  /iPad|iPhone|iPod/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)

/** iPad / Android 平板：分享按钮在右上角，不在底部（05 §B.2.2） */
export const isTabletShareButton =
  /iPad/.test(ua) ||
  (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1) ||
  (navigator.maxTouchPoints > 1 && window.innerWidth >= 769)

/** 已安装判定三件套（05 §B.3） */
export function isStandalone() {
  if (typeof window === 'undefined') return false
  return (
    window.matchMedia?.('(display-mode: standalone)').matches === true ||
    navigator.standalone === true
  )
}

/* --------------------------- 模块级单例状态 --------------------------- */
const s = readPwaState()
const state = ref({
  visitDays: Array.isArray(s.visitDays) ? s.visitDays : [],
  installed: !!s.installed || isStandalone(),
  lastShownAt: Number(s.lastShownAt) || 0,
  dismissedCount: Number(s.dismissedCount) || 0,
  permanentDismissed: !!s.permanentDismissed,
})

let deferredPrompt = null // beforeinstallprompt 事件（只能 prompt() 一次）
const hasDeferred = ref(false)
const openedAt = Date.now() // 本次会话起点
const now = ref(Date.now()) // 资格判定的时钟（10s 一跳，够用且便宜）
setInterval(() => (now.value = Date.now()), 10000)

const keyTaskDone = ref(false) // 结账成功 / 日结完成 / KDS 接单 ≥3
const kitchenBusy = ref(false) // /kitchen：待接单 > 0 或 制作中 > 2 时为 true（高峰期永不打扰）

/** 每次应用启动调用：把今天写进 visitDays（自然日去重，最多留 30 条） */
export function markVisit() {
  const today = new Date().toISOString().slice(0, 10) // '2025-10-16'
  if (!state.value.visitDays.includes(today)) {
    state.value.visitDays = [...state.value.visitDays, today].slice(-30)
    persist()
  }
}

function persist() {
  writePwaState({ ...state.value })
}

/** 关键任务完成：结账成功 / 日结完成 / KDS 接单 ≥3（调用方在业务成功点调用一次） */
export function markKeyTask() {
  keyTaskDone.value = true
}

/** KDS 上报忙闲（05 §B.1.1：待接单 === 0 && 制作中 <= 2 才算闲） */
export function setKitchenBusy(busy) {
  kitchenBusy.value = !!busy
}

/** appinstalled / prompt() accepted */
export function markInstalled() {
  state.value.installed = true
  persist()
}

/* --------------------------- 资格判定（05 §B.1.1） --------------------------- */
const baseEligible = computed(() => {
  const st = state.value
  return (
    st.visitDays.length >= 3 && // ① 至少 3 个不同自然日访问过
    (now.value - openedAt >= 60000 || keyTaskDone.value) && // ② 停留 ≥60s 或完成过关键任务
    !st.installed && // ③ 未安装
    now.value - st.lastShownAt > 7 * DAY && // ④ 距上次展示 ≥ 7 天
    st.dismissedCount < 3 && // ⑤ 累计关闭 < 3 次
    !st.permanentDismissed // ⑥ 「不再提示」
  )
})

/** BannerSlot 最终用的资格（含 KDS 忙闲与横幅槽占用） */
export const installEligible = computed(
  () => baseEligible.value && !kitchenBusy.value, // 高峰期永不打扰（硬约束）
)

/** 被抢占（P0 离线横幅在场）：不计入 dismissedCount，只把 lastShownAt 后挪一天（明天重试） */
export function noteSuppressed() {
  state.value.lastShownAt = Date.now() - 6 * DAY
  persist()
}

/** banner 的 ✕：关闭即拒绝 → 计数 +1 + 7 天冷却 */
export function bumpDismissed() {
  state.value.dismissedCount += 1
  state.value.lastShownAt = Date.now()
  persist()
}

/** iOS Sheet 的「我知道了」：写 lastShownAt，不加 dismissedCount（学完了，不是拒绝） */
export function acknowledge() {
  state.value.lastShownAt = Date.now()
  persist()
}

/** iOS Sheet 的「不再提示」：永久（不设 7 天冷却） */
export function permanentDismiss() {
  state.value.permanentDismissed = true
  persist()
}

/* --------------------------- Android：beforeinstallprompt --------------------------- */
/** 拦截浏览器自己的安装条（在应用入口/main.js 最早处调用一次） */
export function interceptInstallPrompt() {
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault()
    deferredPrompt = e
    hasDeferred.value = true
  })
  window.addEventListener('appinstalled', () => {
    hasDeferred.value = false
    markInstalled()
  })
}

/** 是否持有可用的原生安装入口（Android） */
export const canNativeInstall = hasDeferred

/**
 * 调起原生安装对话框。返回 'accepted' | 'dismissed' | null（无事件可用）。
 * 注意：deferredPrompt 只能 prompt() 一次。
 */
export async function promptInstall() {
  if (!deferredPrompt) return null
  const ev = deferredPrompt
  deferredPrompt = null
  hasDeferred.value = false
  try {
    await ev.prompt()
    const { outcome } = await ev.userChoice
    if (outcome === 'accepted') markInstalled()
    else bumpDismissed() // 用户主动拒绝 → 计数 +1；dismissed 不发 Toast
    return outcome
  } catch {
    return null
  }
}

/* --------------------------- iOS：手动引导 Sheet --------------------------- */
const iosGuideOpen = ref(false)

export const iosGuide = {
  open: iosGuideOpen,
  /** 打开 Sheet。manual=true 表示用户从「更多/头像菜单」主动找来的 → 跳过 7 天冷却 */
  show(manual = false) {
    if (state.value.installed) return // 已安装：永久不再渲染（铁律 2：无意义入口不渲染）
    if (!manual && !baseEligible.value) return
    if (manual && state.value.permanentDismissed) return // 「不再提示」只有自动引导尊重
    iosGuideOpen.value = true
    state.value.lastShownAt = Date.now()
    persist()
  },
  hide() {
    iosGuideOpen.value = false
  },
}

export default {
  state,
  installEligible,
  isIOS,
  isTabletShareButton,
  isStandalone,
  canNativeInstall,
  markVisit,
  markKeyTask,
  setKitchenBusy,
  markInstalled,
  interceptInstallPrompt,
  promptInstall,
  bumpDismissed,
  acknowledge,
  permanentDismiss,
  noteSuppressed,
  iosGuide,
  PWA_STATE_KEY,
}
