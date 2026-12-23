/**
 * 状态色映射（docs/01-design-language.md §2.3 / §2.4）
 *
 * 业务代码里**禁止写色号**，一律传状态名（tone），由这里翻译成
 * tokens.css 里的「底 / 边 / 文字 / 圆点」四件套变量。
 * KDS 深色模式靠 .theme-kds 覆写同名变量，因此本文件与组件都零改动。
 */

/** 通用语义别名 → 具体状态（复用同一套四件套，避免重复定义） */
const ALIAS = {
  success: 'done',
  warning: 'cooking',
  danger: 'refunded',
  purple: 'reserved',
  info: 'canceled',
  neutral: 'canceled',
  // 停用桌：灰（复用已取消四件套）—— 与空闲/待清形成「该桌不可用」的第三种视觉
  disabled: 'canceled',
}

export const TONES = [
  'idle',
  'dining',
  'clearing',
  'reserved',
  'pending',
  'cooking',
  'done',
  'refunded',
  'canceled',
  'on_sale',
  'sold_out',
  'success',
  'warning',
  'danger',
  'purple',
  'info',
  'neutral',
  'disabled',
]

/** tone → CSS 变量值（用于 :style 绑定） */
export function toneVars(tone = 'idle') {
  const key = ALIAS[tone] || tone
  return {
    background: `var(--state-${key}-bg)`,
    borderColor: `var(--state-${key}-border)`,
    color: `var(--state-${key}-text)`,
    '--dot': `var(--state-${key}-dot)`,
  }
}

/** 只取圆点色（表格里的小圆点、卡片左侧竖条） */
export function toneDot(tone = 'idle') {
  const key = ALIAS[tone] || tone
  return `var(--state-${key}-dot)`
}

/** 只取文字色 */
export function toneText(tone = 'idle') {
  const key = ALIAS[tone] || tone
  return `var(--state-${key}-text)`
}

/** 状态中文名（文字 + 颜色双编码里的「文字」部分，§原则 4） */
export const TONE_LABEL = {
  idle: '空闲',
  dining: '用餐中',
  clearing: '待清台',
  reserved: '已预订',
  pending: '待接单',
  cooking: '制作中',
  done: '已完成',
  refunded: '已退单',
  canceled: '已取消',
  disabled: '已停用',
  on_sale: '在售',
  sold_out: '售罄',
  success: '成功',
  warning: '注意',
  danger: '异常',
  purple: '预约',
  info: '无状态',
  neutral: '无状态',
}

/**
 * 字段配置 → 某一行的 tone。
 * 支持三种写法（优先度从高到低）：
 *   col.tone?.(row)          // 函数，最灵活
 *   col.toneMap?.[value]     // 值 → tone 的映射表
 *   col.tone                 // 固定 tone
 */
export function resolveTone(col, row) {
  if (!col) return null
  if (typeof col.tone === 'function') return col.tone(row)
  if (col.toneMap) {
    const v = row?.[col.key]
    return col.toneMap[v] ?? col.toneMap[String(v)] ?? null
  }
  return col.tone || null
}

/**
 * 从共用字段配置里挑 P0 字段（§3.0：手机卡片 ≤4 个）
 * ⚠️ 只认显式 `p0: true` —— 不做「没标就取前 N 个」的兜底，
 *    否则某个页面漏标 p0 时，排在前面的 P2 字段会悄悄爬进卡片。
 */
export function pickPrimary(columns = [], limit = 4) {
  return columns.filter((c) => c.p0).slice(0, limit)
}

/** P1：卡片第二行 meta（分类 · 月售 / 门店 · 最近登录 …） */
export function pickMeta(columns = []) {
  return columns.filter((c) => c.p1)
}

/** 卡片标题列：优先显式 title，回退第一个 P0 */
export function pickTitle(columns = []) {
  return columns.find((c) => c.title) || pickPrimary(columns)[0] || null
}
