import { computed, onBeforeUnmount, onMounted, readonly, ref } from 'vue'

/**
 * 断点：≤768 手机 / 769–1024 平板 / ≥1025 桌面（设计语言 §附录A）
 * 用模块级单例 ref + 单个 resize 监听，避免每个组件各挂一个。
 *
 * ★ R6：resize 必须防抖（05 §D10-1）
 *   原实现把 handler 直接赋 `width.value = window.innerWidth`，无防抖。
 *   桌面拖窗口经过 768 时 `form` 会反复 `mobile↔tablet` 跳变 → DataView 每次
 *   重建 DOM → **滚动位置丢失、图片重新请求**（D10-2）。
 *   → resize 用 **120ms trailing 防抖**；`orientationchange` **保持即时**
 *     （旋转是瞬时确定的，等 120ms 只会让旋转后第一帧错档位）。
 *
 * ★ 对外 API 不变：`useBreakpoint()` 返回 `{ width, isMobile, isTablet, isDesktop, form }`，
 *   `getForm()` 仍是同步版本，签名与语义都原样保留。
 */
const width = ref(typeof window !== 'undefined' ? window.innerWidth : 390)
let refCount = 0
let handler = null
let rafId = 0

/** 120ms trailing 防抖：只在「停下来」之后才落宽度 */
const RESIZE_DEBOUNCE = 120
let debounceTimer = null
function readWidth() {
  width.value = window.innerWidth
}
/** rAF 合帧：同一帧内多个 resize 只落一次，避免中间态触发 computed 重算 */
function onRaf() {
  rafId = 0
  readWidth()
}
function onResize() {
  if (debounceTimer) clearTimeout(debounceTimer)
  debounceTimer = setTimeout(() => {
    debounceTimer = null
    if (!rafId) rafId = requestAnimationFrame(onRaf)
  }, RESIZE_DEBOUNCE)
}
/** 旋转：即时，不等防抖 */
function onOrientation() {
  if (debounceTimer) {
    clearTimeout(debounceTimer)
    debounceTimer = null
  }
  if (rafId) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
  readWidth()
}

function attach() {
  refCount += 1
  if (!handler) {
    handler = onResize
    window.addEventListener('resize', handler, { passive: true })
    window.addEventListener('orientationchange', onOrientation)
  }
}

function detach() {
  refCount -= 1
  if (refCount <= 0 && handler) {
    window.removeEventListener('resize', handler)
    window.removeEventListener('orientationchange', onOrientation)
    handler = null
    refCount = 0
    if (debounceTimer) {
      clearTimeout(debounceTimer)
      debounceTimer = null
    }
    if (rafId) {
      cancelAnimationFrame(rafId)
      rafId = 0
    }
  }
}

export function useBreakpoint() {
  onMounted(attach)
  onBeforeUnmount(detach)

  const isMobile = computed(() => width.value <= 768)
  const isTablet = computed(() => width.value > 768 && width.value <= 1024)
  const isDesktop = computed(() => width.value >= 1025)
  const form = computed(() => (isMobile.value ? 'mobile' : isTablet.value ? 'tablet' : 'desktop'))

  return { width: readonly(width), isMobile, isTablet, isDesktop, form }
}

/** 给非组件场景（store / 路由守卫）用的同步版本 */
export function getForm() {
  if (typeof window === 'undefined') return 'mobile'
  const w = window.innerWidth
  return w <= 768 ? 'mobile' : w <= 1024 ? 'tablet' : 'desktop'
}
