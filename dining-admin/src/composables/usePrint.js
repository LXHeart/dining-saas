/**
 * usePrint · 打印流程状态机（04 §C.7 + 05 §C）
 *
 * 三条「反直觉但必须遵守」的物理事实：
 *  1. window.print() 同步阻塞主线程 → 打印期间任何 loading / spinner 都会以最后一帧
 *     冻结在屏幕上 = 「转不死的圈」。禁止在 printDoc() 前显示 loading。
 *  2. beforeprint 不代表用户点了打印（可以取消）→ 禁止在 beforeprint 改成「已打印」终态。
 *  3. afterprint 只代表对话框关闭，不代表出纸成功 → 结果 Sheet 标题「打印完成？」，
 *     全站禁止「打印成功 / 已打印」文案。
 *
 * 使用方：src/components/ui/PrintSheet.vue（介质 Sheet + 诚实结果 Sheet）。
 */

const PAGE_CSS_ID = 'print-page-css'

/** 两种介质（04 §C.1） */
export const MEDIA = {
  thermal80: { label: '小票纸', hint: '80mm', page: '@page{size:80mm auto;margin:3mm 3mm 6mm;}' },
  a4: { label: 'A4 纸', hint: '210mm', page: '@page{size:A4 portrait;margin:14mm 12mm 16mm;}' },
}

/* ---------------------------------------------------------------------------
 * pwa.state 的 medium 字段（05 §B.3：与安装引导同一个 localStorage key）
 * -------------------------------------------------------------------------*/
export const PWA_STATE_KEY = 'pwa.state'

export function readPwaState() {
  try {
    const raw = localStorage.getItem(PWA_STATE_KEY)
    const s = raw ? JSON.parse(raw) : {}
    return typeof s === 'object' && s ? s : {}
  } catch {
    return {} // 隐私模式 / 损坏：静默降级
  }
}

export function writePwaState(patch) {
  try {
    localStorage.setItem(PWA_STATE_KEY, JSON.stringify({ ...readPwaState(), ...patch }))
  } catch {
    /* 写不进去就算了，不影响打印本身 */
  }
}

/** 上次用的介质（介质 Sheet 的「上次用的是：X」，仅在有历史时显示） */
export function getLastMedium() {
  const m = readPwaState().medium
  return m && MEDIA[m] ? m : null
}

/**
 * 注入 @page 并调起系统打印对话框。
 * @param {'thermal80'|'a4'} medium
 */
export function printDoc(medium) {
  const conf = MEDIA[medium]
  if (!conf) return
  // 同一文档只能有一个生效的 @page size → 覆盖写入同一个 <style id>
  let s = document.getElementById(PAGE_CSS_ID)
  if (!s) {
    s = document.createElement('style')
    s.id = PAGE_CSS_ID
    document.head.appendChild(s)
  }
  s.textContent = conf.page
  document.documentElement.dataset.printMedium = medium
  // 等一帧让样式生效再开打印对话框（04 §C.7）
  requestAnimationFrame(() => window.print())
}

/** afterprint / 手动取消后的清理（幂等，可重复调用） */
export function cleanupPrint() {
  document.getElementById(PAGE_CSS_ID)?.remove()
  delete document.documentElement.dataset.printMedium
}

/**
 * 全局 afterprint 监听：打印对话框关闭（出纸 or 取消都算）后清理，
 * 并把结果交给回调方去展示「打印完成？」Sheet。
 * @param {(medium: string) => void} cb
 * @returns {() => void} 解除监听
 */
export function onAfterPrint(cb) {
  const handler = () => {
    const medium = document.documentElement.dataset.printMedium
    cleanupPrint()
    if (medium) cb(medium)
  }
  window.addEventListener('afterprint', handler)
  return () => window.removeEventListener('afterprint', handler)
}
