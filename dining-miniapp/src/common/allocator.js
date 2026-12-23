/**
 * 优惠分摊到行 —— 后端 `DiscountAllocator`（Java）的 JS 移植版。
 *
 * <p><b>为什么前端也要一份</b>：退一道菜退多少钱，看的是 `order_item.payable_amount`。
 * 前端做「加菜」「退菜预估」时要能算出每行实付，规则必须和后端一致。
 *
 * <p>两步走，顺序不能反：
 * <ol>
 *   <li><b>会员价优惠只归产生它的那一行</b> —— 会员价是「这道菜便宜了 10 块」，
 *       不是「这单便宜了 10 块」。摊到没有会员价的菜上，退那道菜时就会少退钱
 *       （顾客买了一份 30 元的凉拌黄瓜，退的时候只退 26.25）；</li>
 *   <li><b>剩下的（券 / 付费卡）才按行分摊</b>，基数是<b>会员价之后的应付额</b>，
 *       不是原价。</li>
 * </ol>
 *
 * <p>尾差补最后一行：整除丢掉的分币不补，多笔之后日结对账天天告警。
 */

/**
 * @typedef {Object} Line
 * @property {number} originAmount   行原价（分）
 * @property {number} memberDiscount 该行自己产生的会员价优惠（分）
 * @property {boolean} [combo]       是否套餐行（套餐不可叠加券）
 */

/**
 * @param {Line[]} lines 按行顺序传入（最后一行承担尾差）
 * @param {number} totalDiscount 整单优惠合计（分）= 会员价优惠 + 券 + 付费卡
 * @returns {number[]} 每行应摊的优惠额，与入参顺序一一对应
 */
export function allocate(lines, totalDiscount) {
  const n = lines.length
  const out = new Array(n).fill(0)
  if (n === 0 || totalDiscount <= 0) return out

  /* ---------- 1. 会员价：只归产生它的行 ---------- */
  let fixed = 0
  const base = new Array(n).fill(0)
  let baseTotal = 0
  for (let i = 0; i < n; i++) {
    const l = lines[i]
    const md = Math.min(Math.max(l.memberDiscount || 0, 0), l.originAmount)
    out[i] = md
    fixed += md
    base[i] = l.originAmount - md      // 会员价之后的应付额
    baseTotal += base[i]
  }

  /* ---------- 2. 剩余（券 / 付费卡）按会员价后的应付额占比摊 ---------- */
  const rest = totalDiscount - fixed
  if (rest <= 0) {
    // 整单优惠被封顶时会出现；rest < 0 说明会员价算出来比整单优惠还多
    if (rest < 0) shrink(out, totalDiscount)
    return out
  }
  if (baseTotal <= 0) {
    // 所有行都被会员价减到 0 了，剩下的优惠没有落点 —— 全补到最后一行
    out[n - 1] += rest
    return out
  }

  /* ---------- 2.1 券只落在非套餐行（套餐不可叠加券） ---------- */
  const eligible = new Array(n).fill(false)
  let couponBase = 0
  let lastEligible = -1
  for (let i = 0; i < n; i++) {
    eligible[i] = !lines[i].combo && base[i] > 0
    if (eligible[i]) {
      couponBase += base[i]
      lastEligible = i
    }
  }
  if (lastEligible < 0) {
    // 整单全是套餐 —— 这张券本不该被核销（结算引擎应先拒绝），
    // 这里回退到全部行兜底，宁可让优惠落下去也不能凭空消失
    // （那会让各行应付额之和对不上实付）
    for (let i = 0; i < n; i++) {
      eligible[i] = base[i] > 0
      if (eligible[i]) {
        couponBase += base[i]
        lastEligible = i
      }
    }
  }

  const couponPart = new Array(n).fill(0)
  let allocated = 0
  for (let i = 0; i < n; i++) {
    if (!eligible[i]) continue
    // 尾差补最后一个可摊的行
    let d = (i === lastEligible)
      ? rest - allocated
      : Math.floor(rest * base[i] / couponBase)
    d = Math.min(Math.max(d, 0), base[i])   // 不能超过这一行剩下的钱
    couponPart[i] = d
    allocated += d
  }

  // 兜底：可摊行的额度不够时（单品 5 元、券 10 元），剩下的必须继续找有空间的行落下去。
  // 凭空少掉一分，各行应付额之和就对不上整单实付，退款会跟着算错。
  // 顺序：先非套餐行，再套餐行。
  for (let pass = 0; pass < 2 && allocated < rest; pass++) {
    for (let i = 0; i < n && allocated < rest; i++) {
      if (!!lines[i].combo !== (pass === 1)) continue
      const room = base[i] - couponPart[i]
      if (room <= 0) continue
      const add = Math.min(rest - allocated, room)
      couponPart[i] += add
      allocated += add
    }
  }

  for (let i = 0; i < n; i++) out[i] += couponPart[i]
  return out
}

/** 按比例缩减到目标总额，尾差同样落在最后一行 */
function shrink(out, target) {
  let sum = 0
  for (const v of out) sum += v
  if (sum <= 0) return
  let allocated = 0
  for (let i = 0; i < out.length; i++) {
    const d = (i === out.length - 1)
      ? target - allocated
      : Math.floor(target * out[i] / sum)
    allocated += d
    out[i] = d
  }
}
