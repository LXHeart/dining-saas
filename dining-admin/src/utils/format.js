/** 金额 / 百分比 / 时长格式化 —— 展示层统一走这里，配合 .num 的 tabular-nums */

export function money(value, { symbol = '¥', digits = 2 } = {}) {
  const n = Number(value)
  if (!Number.isFinite(n)) return `${symbol}--`
  const body = n.toLocaleString('zh-CN', {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
  })
  return `${symbol}${body}`
}

/**
 * 读屏 / 打印友好：353280 → "3,280.00 元"（不带 ¥ 前缀）
 * 05 §A.5 第 2 层：各家读屏对「¥」的处理不一致（读作「符号」或直接跳过），
 * 所以图表逐点播报走本函数；屏幕上的金额仍然用 money()。
 */
export function moneySpeech(value, digits = 2) {
  const n = Number(value)
  if (!Number.isFinite(n)) return '未知金额'
  return `${money(n, { symbol: '', digits })} 元`
}

/** 大额简写：概览指标卡备用 */
export function moneyShort(value) {
  const n = Number(value)
  if (!Number.isFinite(n)) return '¥--'
  if (Math.abs(n) >= 10000) return `¥${(n / 10000).toFixed(1)}万`
  return money(n, { digits: 0 })
}

export function percent(value, digits = 1) {
  const n = Number(value)
  if (!Number.isFinite(n)) return '--'
  return `${n > 0 ? '+' : ''}${n.toFixed(digits)}%`
}

/** 分钟 → "12分30秒" / "1小时5分" */
export function duration(minutes) {
  const total = Math.max(0, Math.round(Number(minutes) * 60))
  const m = Math.floor(total / 60)
  const s = total % 60
  if (m >= 60) return `${Math.floor(m / 60)}小时${m % 60}分`
  return s ? `${m}分${s}秒` : `${m}分`
}

export function dateTime(input) {
  const d = input instanceof Date ? input : new Date(input)
  if (Number.isNaN(d.getTime())) return '--'
  const p = (v) => String(v).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
