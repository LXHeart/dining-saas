/**
 * 金额工具 —— 全工程唯一约定：**内部一律用「分」的整数，只在展示时转成元**。
 *
 * <p>为什么不用浮点：0.1 + 0.2 = 0.30000000000000004。
 * 金额一旦用浮点参与累计，日结对账必然出现几分钱的差额。
 * 后端 DDL 里所有金额字段都是 BIGINT（分），这里必须对齐。
 */

/** 分 → 元（数字），仅用于展示计算，不参与累加 */
export function fenToYuan(fen) {
  return (Number(fen) || 0) / 100
}

/**
 * 分 → 元字符串（不带货币符号）
 * 例：12000 → "120.00"；12050 → "120.50"
 */
export function fmtFen(fen) {
  return fenToYuan(fen).toFixed(2)
}

/**
 * 带 ¥ 的展示串
 * 例：12000 → "¥120.00"
 */
export function money(fen) {
  return '¥' + fmtFen(fen)
}

/**
 * 整数金额省略小数，用于「¥88」这种场景
 * 例：8800 → "¥88"；8850 → "¥88.50"
 */
export function moneyShort(fen) {
  const y = fenToYuan(fen)
  const s = Number.isInteger(y) ? String(y) : y.toFixed(2)
  return '¥' + s
}

/** 元字符串 → 分（整数）。输入来自用户输入时才用，正常流程不该出现 */
export function yuanToFen(yuan) {
  return Math.round((Number(yuan) || 0) * 100)
}

/**
 * 整数除法（对齐 Java 的 long 除法语义）
 * JS 的 / 是浮点除法，必须自己截断，否则会和后端算出不一样的结果。
 */
export function idiv(a, b) {
  if (!b) return 0
  return Math.floor(a / b)
}
