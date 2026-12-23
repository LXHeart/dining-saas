/**
 * 展示格式化（CONVENTIONS.md §金额与日期）
 * 后端金额一律 int64「分」；前端展示一律「元」两位小数 + tabular-nums（PRD PD5）。
 */

/** 分 → 元（数值），无效值按 0 */
export function fen2yuan(fen) {
  return (Number(fen) || 0) / 100
}

/**
 * 分 → 元字符串，固定两位小数。
 * @param {number|string|null} fen
 * @param {{thousands?: boolean, sign?: boolean}} opts thousands：GMV/ARR 大数千分位；sign：正数带 +
 * @example money(123456) → '1234.56'；money(123456789, { thousands: true }) → '1,234,567.89'
 * 用法：<span class="num">¥{{ money(row.amount) }}</span>  —— 容器必须挂 .num/.tnum
 */
export function money(fen, { thousands = false, sign = false } = {}) {
  const v = fen2yuan(fen)
  let s = Math.abs(v).toFixed(2)
  if (thousands) {
    const [int, dec] = s.split('.')
    s = `${int.replace(/\B(?=(\d{3})+(?!\d))/g, ',')}.${dec}`
  }
  if (v < 0) return `\u2212${s}` // 负号统一 U+2212（视觉规范数字纪律）
  return sign && v > 0 ? `+${s}` : s
}

/** 元 → 分（表单回传，四舍五入到分） */
export function yuan2fen(yuan) {
  return Math.round((Number(yuan) || 0) * 100)
}

/**
 * 日期时间：后端 LocalDateTime 序列化为 'YYYY-MM-DDTHH:mm:ss'。
 * 列表/详情统一 'YYYY-MM-DD HH:mm'；只需日期用 fmtDate。
 */
export function fmtDateTime(iso) {
  if (!iso) return '—'
  return String(iso).slice(0, 16).replace('T', ' ')
}

export function fmtDate(iso) {
  if (!iso) return '—'
  return String(iso).slice(0, 10)
}

/** 'YYYY-MM' 账期（账单计费 F-06 用） */
export function fmtMonth(iso) {
  if (!iso) return '—'
  return String(iso).slice(0, 7)
}

/** 整数千分位（商户数/订单数等计数） */
export function thousands(n) {
  return String(Math.trunc(Number(n) || 0)).replace(/\B(?=(\d{3})+(?!\d))/g, ',')
}
