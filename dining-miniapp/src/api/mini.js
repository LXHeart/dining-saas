import { USE_MOCK } from './config.js'
import { get, post, put } from './http.js'
import * as mock from './mock/index.js'
import { shopSales } from '../common/shop-sales.mjs'
import { orderPaymentDisplay } from '../common/order-payment-display.mjs'
import { mapAssetFlowPage, mapAssetFlowSource } from '../common/asset-flow.mjs'
import { mapPageResult, collectPages } from '../common/pagination.mjs'

/* ================================================================
 * 真实模式形状适配层（对齐 Mock 形状 = 前端页面的既定契约）。
 *
 * <p>后端 VO 与 Mock 数据形状分叉是本轮（cycle2）审计的主缺陷来源
 * （issues.md AUD-02/04/05/06）：Mock 模式永远测不出。
 * 这里集中做「后端 VO → 页面消费形状」的映射，页面零改动。
 * ================================================================ */

/** M09: sales permission uses the server calendar projection; legacy hours never describe today. */
function toShop(v) {
  if (!v || typeof v !== 'object') throw { code: 5000, msg: '门店状态读取异常，请重新核对' }
  const availability = shopSales(v)
  return {
    ...v,
    ...availability,
    businessStatus: [0, 1].includes(v.businessStatus) ? v.businessStatus : null,
    isOpenNow: v.isOpenNow === true,
    status: availability.canAcceptNewOrder ? 1 : 2,
    businessHours: ''
  }
}

/** M03 ProfileView（嵌套 level/growth/stored）→ 页面消费的扁平形状 */
function toProfile(p) {
  if (!p || typeof p !== 'object' || !p.memberId) throw { code: 5000, msg: '会员档案响应不完整，请重试' }
  const lv = p.level || {}
  const gr = p.growth || {}
  const next = gr.nextLevel || null
  return {
    memberId: p.memberId, nickname: p.nickname, avatarUrl: p.avatarUrl,
    phone: p.phoneMasked || '', birthday: p.birthday || '',
    levelId: lv.level || 0, levelName: lv.name || '', levelIcon: lv.iconUrl || '',
    growth: gr.value || 0,
    nextLevelGrowth: next ? next.growthThreshold || 0 : 0,
    nextLevelName: next ? next.name || '' : '',
    points: p.points || 0, couponCount: p.couponCount || 0, paidCardCount: p.paidCardCount || 0
  }
}

/** M06 LevelsView → 等级规则数组（growth 页规则表消费 levelId/icon/name/minGrowth） */
function toLevels(v) {
  if (!v || !Array.isArray(v.levels)) throw { code: 5000, msg: '等级规则响应不完整，请重试' }
  return v.levels.map((r) => ({
    levelId: r.level, name: r.name, icon: r.iconUrl,
    minGrowth: r.growthThreshold, discountPercent: r.discountPercent,
    pointRate: r.pointRate, description: r.description
  }))
}

/**
 * M32 CouponView → 券包形状。注意 type 语义两端相反：
 * 后端 DDL 1折扣(faceValue=85 即 8.5 折) 2代金(faceValue=分) 3兑换；
 * 前端（Mock/evalCoupon/券页模板）1代金(discountAmount) 2折扣(discountPercent，80=8折)。
 *
 * <p>★ 券状态两端枚举也不同（BUG-c7-02），这里显式映射：
 * 后端 CouponInstance 0未用 / 1已用 / 2过期 / 3作废（单向迁移）；
 * 前端（Mock 契约 + 券页 tabs）1可用 / 2已使用 / 3已过期，作废归 4。
 * 只有「未用」券可选（usable），已用/过期/作废一律不可选；
 * 未知状态按不可选保守处理（宁可不可选，不能把已用券当可用）。
 */
function couponDateText(value) {
  if (value == null) return ''
  if (typeof value === 'number') {
    const date = new Date(value + 8 * 60 * 60 * 1000)
    return Number.isFinite(date.getTime()) ? date.toISOString().slice(0, 10) : ''
  }
  return typeof value === 'string' ? value.slice(0, 10) : ''
}

function toCoupon(c) {
  const isCash = c.type === 2
  const FE_STATUS = { 0: 1, 1: 2, 2: 3, 3: 4 }
  const status = FE_STATUS[c.status] != null ? FE_STATUS[c.status] : 3
  return {
    couponNo: c.couponNo, name: c.name,
    type: isCash ? 1 : (c.type === 1 ? 2 : 3),
    threshold: c.thresholdAmount || 0,
    discountAmount: isCash ? c.faceValue : 0,
    discountPercent: c.type === 1 ? c.faceValue : 0,
    maxDiscount: c.maxDiscount || 0,
    obtainedAt: c.obtainedAt ?? null, expireAt: c.expireAt ?? null,
    startAt: couponDateText(c.obtainedAt), endDateText: couponDateText(c.expireAt),
    // Compatibility display field only. Eligibility never reads endAt.
    endAt: couponDateText(c.expireAt),
    // 套餐不可叠加券：读模板真实值 coupon_template.exclude_combo（DDL 默认 1）。
    // 缺失/null 一律按 1 —— 与后端「非 0 即排除」同口径（fail-closed，不能前端放宽）。
    excludeCombo: c.excludeCombo === 0 ? 0 : 1,
    usable: status === 1, used: status === 2, status,
    disabledReason: status === 2 ? '已使用' : status === 3 ? '已过期' : status === 4 ? '已作废' : ''
  }
}

/**
 * 后端订单状态(0待支付 1已支付 2制作中 3完成 4取消 5退款中 6已退款)
 * → 前端枚举(1待支付 2已支付 3制作中 4已完成 5已取消 6退款中 7已退款)。
 * 5/6 曾经缺失：退款中的单到顾客端变成 status=0 + 空状态名（CR23-009），
 * 列表/详情既看不到退款进度、也分不出结果。
 */
const ORDER_STATUS_TO_FE = { 0: 1, 1: 2, 2: 3, 3: 4, 4: 5, 5: 6, 6: 7 }
const ORDER_STATUS_NAME = {
  1: '待支付', 2: '进行中', 3: '制作中', 4: '已完成', 5: '已取消', 6: '退款中', 7: '已退款'
}

/** M20 OrderSummary → 列表卡片（页面读 statusName/items/payAmount/createdAt） */
function toOrderSummary(o) {
  const fe = Number.isInteger(o.status) ? ORDER_STATUS_TO_FE[o.status] ?? 0 : 0
  return {
    orderNo: o.orderNo,
    status: fe,
    rawStatus: o.status,
    paidAt: o.paidAt,
    statusName: ORDER_STATUS_NAME[fe] || '订单状态待核对',
    paymentDisplay: orderPaymentDisplay(o),
    payAmount: o.payAmount,
    createdAt: (o.createdAt || '').replace('T', ' ').slice(0, 16),
    // M-OBS-08：摘要只有「首菜名+总件数」，×N 会被读成同一菜 N 份，
    // 列表页改渲染「首菜名 等 N 件」（完整明细进详情页看）
    itemCount: o.itemCount || 1,
    items: o.firstDishName
      ? [{ itemId: `${o.orderNo}-0`, dishName: o.firstDishName, qty: o.itemCount || 1 }]
      : []
  }
}

/** M19 OrderDetail → 详情页（补 statusName；金额字段两端同名直传） */
function toOrderDetail(d) {
  const fe = Number.isInteger(d.status) ? ORDER_STATUS_TO_FE[d.status] ?? 0 : 0
  return {
    ...d,
    status: fe,
    rawStatus: d.status,
    statusName: ORDER_STATUS_NAME[fe] || '订单状态待核对',
    paymentDisplay: orderPaymentDisplay(d),
    // 后端明细行叫 dishNameSnapshot，mock 叫 dishName —— 页面统一读 dishName；
    // createdAt 原始 ISO（含 T/毫秒）统一成本地可读格式（列表页同款映射）
    items: (d.items || []).map((it) => ({ ...it, dishName: it.dishName ?? it.dishNameSnapshot })),
    createdAt: (d.createdAt || '').replace('T', ' ').slice(0, 16),
    // M19 新增 payDeadline（api-contract 1.29.0）：服务端权威支付截止，ISO-8601 无偏移串。
    // 原样透传，不做 createdAt 那种截断格式化 —— 秒级精度必须保留（倒计时锚点）。
    // 缺字段即 null，由页面降级静态文案（不造假时间）。
    payDeadline: d.payDeadline || null
  }
}

/** StoredAccount(balance/giftBalance/frozenPrincipal/frozenGift) → 页面的 principal/gift/frozen */
function toStoredAccount(a) {
  if (!a || !Number.isSafeInteger(a.balance) || !Number.isSafeInteger(a.giftBalance)) throw { code: 5000, msg: '本金或赠送金响应不完整，请重试' }
  return {
    principal: a.balance,
    gift: a.giftBalance,
    frozen: (a.frozenPrincipal || 0) + (a.frozenGift || 0)
  }
}

/** 成长值流水 → {flowId, remark, createdAt, amount} */
function toGrowthFlow(f) {
  return { flowId: f.id, remark: f.remark || '', createdAt: (f.createdAt || '').replace('T', ' ').slice(0, 16), amount: f.growth || 0 }
}

/** 积分流水 → {typeName, remark, createdAt, amount}（bizType: 1消费获得 2抵现使用 3退款冲正 4人工调整 5过期） */
function toPointFlow(f) {
  const TYPE_NAME = { 1: '消费获得', 2: '抵现使用', 3: '退款冲正', 4: '人工调整', 5: '过期' }
  return { typeName: TYPE_NAME[f.bizType] || '积分变动', remark: f.remark || '', createdAt: (f.createdAt || '').replace('T', ' ').slice(0, 16), amount: f.amount || 0 }
}

/**
 * PointRuleConfig → {pointValue, maxDeductPercent, pointPerYuan, yuanPerPoint, baseType, desc}。
 *
 * <p>★ 单位不能混（BUG-c7-08）：<code>pointPerYuan</code> 是「每 1 元得多少积分」
 * （后端 pointsOf：积分 = 元 × pointPerYuan），配置每元 2 分时绝不能直接当
 * 「每 X 元得 1 积分」展示。<code>yuanPerPoint</code> 才是倒数换算
 * （= 1 / pointPerYuan，每元 2 分时为 0.5），页面统一用 pointPerYuan 的原生单位展示。
 *
 * <p>baseType：1 按实付现金部分计积分（储值支付不计）；2 按订单实付总额计积分
 * （储值支付同样累积）。desc 按 baseType 生成，与实际计算一致。
 */
function toPointRule(r) {
  const pointPerYuan = r.pointPerYuan || 1
  const baseType = r.baseType || 1
  const storedNote = baseType === 2 ? '储值支付部分同样累积积分' : '储值支付部分不计积分'
  return {
    pointValue: r.pointValue || 1,
    maxDeductPercent: r.maxDeductPercent ?? 20,
    pointPerYuan,
    yuanPerPoint: 1 / pointPerYuan,
    baseType,
    desc: `每实付 ¥1 得 ${pointPerYuan} 积分；${storedNote}`
  }
}

/** StoredRechargePlan 实体 → {planId, amount, gift, label, hot}（后端暂无 hot 概念，恒 false） */
function toStoredPlan(p) {
  return { planId: p.id, amount: p.rechargeAmount || 0, gift: p.giftAmount || 0, label: p.name || '', hot: false }
}

/**
 * StoredFlow 实体 → {flowId, typeName, remark, createdAt, amount, balance}。
 * bizType 1充值 2消费 3退款 4冻结 5解冻 6人工调整 7过期；accountType 1本金 2赠送金
 * （本金/赠送金各记一行，typeName 带后缀区分）。
 */
function toStoredFlow(f) {
  const TYPE = { 1: '充值', 2: '消费', 3: '退款', 4: '冻结', 5: '解冻', 6: '调整', 7: '过期' }
  const base = TYPE[f.bizType] || '变动'
  return {
    flowId: f.id,
    typeName: f.accountType === 2 ? base + '·赠送金' : base,
    remark: f.remark || '',
    createdAt: (f.createdAt || '').replace('T', ' ').slice(0, 16),
    amount: f.amount || 0,
    balance: f.afterBalance || 0
  }
}

/**
 * C 端接口统一出口（对应《接口清单 v4》第 1 节 `/mini/**`）。
 *
 * <p>业务代码只 import 这里，不感知底层是 Mock 还是 HTTP。
 * USE_MOCK 改成 false 后，所有调用自动切到真接口，页面一行都不用动。
 *
 * <p>真接口的路径写死在这里，等于把接口清单搬进了代码 —— 后端改路径时改这一处。
 */

/* ---------- M01 登录 ---------- */
export function login(code, entryToken) {
  return USE_MOCK ? mock.login().then(v => ({ ...v, merchantId: '1', shopId: '1001', entryKind: entryToken?.startsWith('s_') ? 'SHOP' : 'TABLE' })) : post('/mini/auth/login', { code, entryToken }, '', { retryAuth: false })
}

/* ---------- M03 / M04 / M06 会员 ---------- */
/**
 * F-02 游客态：会员资产类接口对无档案游客可能被后端拒（2xxx/3xxx）。
 * 这些调用一律 silent —— 不弹全局 toast，由 member store 把失败归入游客态
 * （网络类失败除外，见 store/member.js 的 guest 判定），首页/「我的」不报错。
 */
export function getMemberProfile() {
  return USE_MOCK
    ? mock.getMemberProfile()
    : get('/mini/member/profile', {}, { silent: true, retryAuth: false }).then(toProfile)
}

export function updateMemberProfile(data) {
  return USE_MOCK ? Promise.resolve({}) : put('/mini/member/profile', data)
}

export function getLevels() {
  return USE_MOCK ? mock.getLevels() : get('/mini/member/levels', {}, { silent: true, retryAuth: false }).then(toLevels)
}

/**
 * M05 微信手机号快速验证绑定（F-02 D1：游客主动开通会员的唯一注册路径）。
 * 后端路由已在代码登记（接口路由.generated: MiniMemberController:65）但未联调 ——
 * 入口由 FEATURES.bindPhone 守卫（联调通过前置 true），关闭时页面不拉授权不调本接口。
 * 传 phoneCode（button open-type="getPhoneNumber" 的 code）。
 */
export function bindMemberPhone(phoneCode) {
  return USE_MOCK
    ? mock.bindMemberPhone(phoneCode)
    : post('/mini/member/bind-phone', { channel: 'wechat', phoneCode }, '', { silent: true })
}

/* ---------- M07 – M11 首页与菜单 ---------- */
export function getShop(shopId) {
  const id = shopId
  if (typeof id !== 'string' || !/^[1-9]\d{0,18}$/.test(id) || id.length === 19 && id > '9223372036854775807') return Promise.reject({ code: 5000, msg: '门店标识需要重新核对' })
  return (USE_MOCK ? mock.getShop(id) : get(`/mini/shop/${encodeURIComponent(id)}`, {}, { silent: true, retryAuth: false }))
    .then(v => {
      if (typeof v?.shopId !== 'string' || v.shopId !== id) throw { code: 5000, msg: '门店状态与当前门店不匹配，请重新核对' }
      return toShop(v)
    })
}

/* ---------- M07 / M08 首页区块 ---------- */

/** 区块类型：后端 int（DDL home_block.type）→ 首页模板分支字符串 */
const BLOCK_TYPE_NAME = { 1: 'BANNER', 2: 'COMBO', 3: 'DISH', 4: 'COUPON', 5: 'STORED' }

/** 内容项封面渐变（真实数据无图片位，与 mock 同一套观感；按下标轮换取变化） */
const ITEM_BG = [
  ['#FFE1D6', '#FFCDB8'],
  ['#DFF5E1', '#C6EBCB'],
  ['#E6E9FF', '#D2D8FF'],
  ['#FFE8CC', '#FFD9A8'],
  ['#F1E7FF', '#E4D6FF']
]

/** 菜名 → 封面 emoji（真实快照无 emoji 字段；规则匹配，兜底餐盘） */
const EMOJI_RULES = [
  ['辣|麻|火锅|毛血旺', '🌶️'],
  ['鱼', '🐟'], ['虾', '🦐'], ['牛', '🥩'], ['鸡|鸭', '🍗'],
  ['汤', '🍲'], ['面|粉', '🍜'], ['饭', '🍚'],
  ['蔬|菜|土豆|豆腐', '🥬'], ['茶|饮|汁|可乐', '🥤'],
  ['甜|点|糕|奶', '🍮'], ['套餐', '🍱']
]

function dishEmoji(name) {
  const hit = EMOJI_RULES.find(([re]) => new RegExp(re).test(name || ''))
  return hit ? hit[1] : '🍽️'
}

/** 券快照 → 引子文案（type：1折扣 2代金 3兑换；折扣 faceValue=85 即 8.5 折） */
function couponSub(c) {
  if (!c) return '领取优惠券'
  const threshold = c.thresholdAmount ? `满 ¥${(c.thresholdAmount / 100).toFixed(0)} 可用` : '无门槛'
  if (c.type === 1) return `${(c.faceValue / 10).toFixed(1)} 折 · ${threshold}`
  if (c.type === 2) return `减 ¥${(c.faceValue / 100).toFixed(0)} · ${threshold}`
  return threshold
}

/** M08 ItemVO → 首页三个分支（banner/横滑/菜品行）共用的条目形状 */
function toHomeItem(it, i) {
  const bg = ITEM_BG[i % ITEM_BG.length]
  if (it.refType === 3) {
    return { itemId: it.itemId, title: (it.coupon && it.coupon.name) || '优惠券',
      sub: couponSub(it.coupon), emoji: '🎟️', bg }
  }
  const d = it.dish || {}
  return {
    itemId: it.itemId,
    dishId: String(it.refId), imageUrl: typeof d.imageUrl === 'string' && /^https:\/\//.test(d.imageUrl) ? d.imageUrl : '', soldOut: d.soldOut === true,                       // 加购走菜单 store 按 dishId 找规格
    name: d.name, emoji: dishEmoji(d.name), bg,
    price: d.price, vipPrice: d.vipPrice || null, monthSales: d.monthlySales || 0,
    originPrice: d.price,                   // 快照无划线价：与 price 同值，模板守卫自然隐藏
    tag: '', desc: '',
    title: d.name, sub: d.soldOut ? '已售罄' : `月售 ${d.monthlySales || 0}`
  }
}

export async function getHomeBlockItems(blockId) {
  try {
    const items = await get(`/mini/home/block/${encodeURIComponent(blockId)}/items`, {}, { silent: true })
    if (!Array.isArray(items)) throw new Error('推荐内容响应不完整，请重试')
    return items.filter(it => it.refType === 3 ? !!it.coupon : !!it.dish && it.refId != null && it.available !== false)
      .map(toHomeItem)
  } catch (error) {
    // Keep a previous display only for unknown read failures. Business/auth refusals,
    // including M08's 3000 "内容已下架" at endAt, must discard it.
    const retainPrevious = [-1, 4001, 5000, 5001].includes(error?.code) || (error instanceof Error && error.code == null)
    throw { ...error, msg: error?.msg || error?.message || '推荐内容读取失败', retainPrevious }
  }
}

export async function getHomeBlocks(shopId) {
  if (USE_MOCK) return mock.getHomeBlocks()
  const blocks = await get('/mini/home/blocks', { shopId })
  if (!Array.isArray(blocks)) throw new Error('推荐区块响应不完整，请重试')
  return Promise.all(blocks.map(async (b) => {
    const type = BLOCK_TYPE_NAME[b.type] || 'DISH'
    const out = { blockId: b.blockId, type, title: b.title || '', config: b.config || null, items: [], itemsStatus: 'SUCCESS', itemsError: '' }
    if (type === 'STORED') return out
    try { out.items = await getHomeBlockItems(b.blockId) }
    catch (error) {
      out.itemsStatus = 'ERROR'; out.itemsError = error?.msg || error?.message || '推荐内容读取失败'
      out.itemsRetainable = error?.retainPrevious === true
    }
    return out
  }))
}

/** IF-CR02-01: retain every SKU; only the server's sole enabled SKU may be defaulted. */
function menuSkus(dish) {
  const ids = new Set()
  const rows = Array.isArray(dish.skus) ? dish.skus : []
  let incomplete = !Array.isArray(dish.skus) || !rows.length
  const skus = rows.map((row, index) => {
    const id = row?.skuId
    const validId = typeof id === 'string' && /^[1-9]\d{0,18}$/.test(id)
      && (id.length < 19 || id <= '9223372036854775807') && !ids.has(id)
    const valid = validId && typeof row?.name === 'string' && !!row.name.trim()
      && Number.isSafeInteger(row?.priceDelta) && [0, 1].includes(row?.status)
    ids.add(id)
    if (!valid) incomplete = true
    return { skuId: validId ? id : null, optionKey: validId ? id : 'sku-display-' + index,
      name: row?.name || '规格名称待更新', deltaPrice: valid ? row.priceDelta : null,
      status: valid ? row.status : 0 }
  })
  const expected = skus.length === 1 && skus[0].status === 1 ? skus[0].skuId : null
  if (dish.defaultSkuId !== expected) incomplete = true
  return { skus, defaultSkuId: incomplete ? null : expected, skuOptionsIncomplete: incomplete }
}

/** M10 returns flat spec rows. Only server-issued decimal IDs can go into an order. */
function menuDish(dish) {
  const result = { ...dish, ...menuSkus(dish), isCombo: dish.type === 2 ? 1 : 0 }
  if (dish.specs == null) return result
  if (!Array.isArray(dish.specs)) return { ...result, specOptionsIncomplete: true }
  if (!dish.specs.length) return result

  const groups = new Map()
  const ids = new Set()
  let incomplete = false
  for (const [index, row] of dish.specs.entries()) {
    const groupName = row?.specGroup || '规格'
    if (!groups.has(groupName)) groups.set(groupName, { groupId: groupName, groupName, items: [] })
    const id = row?.specId
    const readable = typeof row?.specValue === 'string' && row.specValue.trim().length > 0
    const priced = Number.isSafeInteger(row?.priceDelta)
    const valid = typeof id === 'string' && /^[1-9]\d*$/.test(id) && !ids.has(id)
    if (!valid || !readable || !priced) incomplete = true
    ids.add(id)
    groups.get(groupName).items.push({
      specId: valid ? id : null,
      // Only a rendering key for legacy entries that lack their order identity.
      optionKey: valid ? id : 'display-' + index,
      name: readable ? row.specValue : '规格名称待更新',
      deltaPrice: priced ? row.priceDelta : null
    })
  }
  return { ...result, specGroups: [...groups.values()], specOptionsIncomplete: incomplete }
}

function toMenu(v) {
  if (!v || typeof v !== 'object') return v
  const dishes = Array.isArray(v.dishes) ? v.dishes : []
  return { ...v, dishes: dishes.map(menuDish) }
}

export function getMenu(shopId) {
  return USE_MOCK ? mock.getMenu() : get(`/mini/shop/${shopId}/menu`).then(toMenu)
}

/* ---------- M12 / M13 桌台会话（F-01 扫码开台/人数） ---------- */

/**
 * M12 BindVO → 页面消费形状。
 * 契约字段（doc/02 M12）：sessionNo/shopId/tableNo/areaName/seats/peopleCount/
 * totalAmount/status/openedAt/isNew —— mock 与后端同名，这里只补默认值并归一数字。
 */
function toBindVO(vo) {
  return {
    sessionNo: vo.sessionNo || '',
    shopId: vo.shopId != null && vo.shopId !== '' ? String(vo.shopId) : '',
    tableNo: vo.tableNo || '',
    areaName: vo.areaName || '',
    seats: Number(vo.seats) || 0,
    // 开台未选人数时后端为 null：保持 null（「人数未设置」），不要折成 0
    peopleCount: vo.peopleCount == null ? null : Number(vo.peopleCount),
    peopleVersion: Number(vo.peopleVersion || 0),
    totalAmount: vo.totalAmount || 0,
    status: vo.status,
    isNew: !!vo.isNew
  }
}

/**
 * M12 扫码绑桌（建/取开台会话，业务幂等：同一桌码重复扫码返回同一会话）。
 *
 * <p>F-01 后 peopleCount 为开台参数（D2：开台选一次）：首扫空桌不传（进人数选择页
 * 后带人数再绑一次，同桌复用同一会话）；后扫者不传直接复用。
 *
 * <p>silent：3xxx 业务拒绝（无效/待清理/停用/打烊）由首页 scanEnter 分类后
 * 统一在 blocked 拦截页呈现，这里不再弹全局 toast，避免双重提示且口径不一（复审 L3）。
 */
export function bindTable(qrToken, peopleCount) {
  const body = peopleCount ? { qrToken, peopleCount: Number(peopleCount) } : { qrToken }
  return USE_MOCK
    ? mock.bindTable(qrToken, peopleCount).then(toBindVO)
    : post('/mini/table/bind', body, '', { silent: true, retryAuth:false }).then(toBindVO)
}

/** M13 SessionView → 页面消费形状（orders 只取汇总字段，状态沿用后端枚举） */
function toSession(v) {
  return {
    sessionNo: v.sessionNo || '',
    shopId: v.shopId != null && v.shopId !== '' ? String(v.shopId) : '',
    tableNo: v.tableNo || '',
    peopleCount: v.peopleCount == null ? null : Number(v.peopleCount),
    peopleVersion: Number(v.peopleVersion || 0),
    status: v.status,
    totalAmount: v.totalAmount || 0,
    openedAt: v.openedAt || 0,
    orders: (v.orders || []).map((o) => ({ orderNo: o.orderNo, status: o.status, payAmount: o.payAmount }))
  }
}

/** M13 当前开台会话（人数/累计消费；点餐页回显店员端改的人数用） */
export function getSession(sessionNo) {
  return USE_MOCK
    ? mock.getSession(sessionNo).then(toSession)
    : get(`/mini/session/${sessionNo}`, {}, {silent:true,retryAuth:false}).then(toSession)
}

/** IF-SF-003: retain request identity after a timeout; conflicts require explicit confirmation. */
export function updateSessionPeople(sessionNo, peopleCount, expectedVersion, requestId) {
  return USE_MOCK
    ? mock.updateSessionPeople(sessionNo, peopleCount, expectedVersion, requestId)
    : put(`/mini/session/${encodeURIComponent(sessionNo)}/people`, { peopleCount, expectedVersion, requestId }, { silent: true, retryAuth:false })
}

export function getPeopleRequest(sessionNo, requestId) {
  return USE_MOCK ? mock.getPeopleRequest(sessionNo, requestId)
    : get(`/mini/session/${encodeURIComponent(sessionNo)}/people-requests/${encodeURIComponent(requestId)}`, {}, { silent: true, retryAuth:false })
}

export function getCustomerIdentity(options = {}) {
  return USE_MOCK ? Promise.resolve({ identityType: 'MEMBER', memberId: 'mock-member', membershipAvailable: false })
    : get('/mini/auth/me', {}, { silent: true, ...options })
}

export function joinMember(phoneCode, consentVersion, consentHash, requestId) {
  return post('/mini/member/join', { phoneCode, consentVersion, consentHash, requestId }, requestId, { silent: true })
}

export function getJoinRequest(requestId) {
  return get(`/mini/member/join-requests/${encodeURIComponent(requestId)}`, {}, { silent: true })
}
export function resumeJoin(requestId) {
  return post(`/mini/member/join-requests/${encodeURIComponent(requestId)}/resume`, {}, requestId, { silent: true })
}

/* ---------- M14 / M15 结算 ---------- */
/**
 * M14 结算预览。后端实际路径是 /mini/order/preview（MiniCartController 注释里
 * 登记过的路径偏差，R07 对齐）—— 购物车轻算价才是 /mini/cart/summary。
 */
export function cartPreview(req, idemKey = '') {
  return USE_MOCK ? mock.cartPreview(req) : post('/mini/order/preview', req, idemKey, {silent:true,retryAuth:false})
}

export function cartSummary(req) {
  return USE_MOCK ? mock.cartSummary(req) : post('/mini/cart/summary', req)
}

/* ---------- M16 – M20 订单 ---------- */
export function orderCreate(req, idemKey) {
  return USE_MOCK ? mock.orderCreate(req, idemKey) : post('/mini/order/create', req, idemKey, {silent:true,retryAuth:false})
}

export function addDish(orderNo, items) {
  return USE_MOCK ? mock.addDish(orderNo, items) : post(`/mini/order/${orderNo}/add-dish`, { items }, '', {silent:true,retryAuth:false})
}

export function cancelOrder(orderNo) {
  return USE_MOCK ? mock.cancelOrder(orderNo) : post(`/mini/order/${orderNo}/cancel`, {}, '', {silent:true,retryAuth:false})
}

export function getOrder(orderNo) {
  return USE_MOCK ? mock.getOrder(orderNo).then(withMockPaymentDisplay) : get(`/mini/order/${orderNo}`, {}, {silent:true,retryAuth:false}).then(toOrderDetail)
}

function withMockPaymentDisplay(order) {
  const rawStatus = Number.isInteger(order.status) ? order.status - 1 : null
  return { ...order, rawStatus, paymentDisplay: orderPaymentDisplay({ ...order, status: rawStatus }) }
}

export function orderList(params) {
  return USE_MOCK ? mock.orderList(params).then(r => mapPageResult(r, withMockPaymentDisplay))
    : get('/mini/order/list', params, {silent:true,retryAuth:false}).then(r => mapPageResult(r, toOrderSummary))
}

/* ---------- M21 / M22 支付 ---------- */
/**
 * M21 拉起支付：后端路径是 /prepay（不是 /pay，R07 对齐）。
 * 返回平铺的 PrepayResult：{ paymentNo, appId, timeStamp, nonceStr, pkg, signType, paySign, expireAt }
 * —— 注意微信调起参数里叫 package，后端字段叫 pkg（package 是 JS 保留字），
 * 映射在 common/payment.js 的 payOrder 里做，页面不要自己拼。
 */
export function pay(orderNo) {
  return USE_MOCK ? mock.pay(orderNo) : post(`/mini/order/${orderNo}/prepay`, {}, '', {silent:true,retryAuth:false})
}

export function payStatus(orderNo) {
  return USE_MOCK ? mock.payStatus(orderNo) : get(`/mini/order/${orderNo}/pay-status`, {}, {silent:true,retryAuth:false})
}

/** 仅 Mock 可用：模拟支付成功回调 */
export function mockPaySuccess(orderNo) {
  return mock.mockPaySuccess(orderNo)
}

/* ---------- M23 – M28 储值 ---------- */
export function getStoredPlans(options = {}) {
  return USE_MOCK ? mock.getStoredPlans() : get('/mini/stored/plans', {}, options).then((r) => (r || []).map(toStoredPlan))
}

export function getStoredAccount(options = {}) {
  return USE_MOCK ? mock.getStoredAccount()
    : get('/mini/stored/account', {}, { silent: true, retryAuth: false, ...options }).then(toStoredAccount)
}

export function getStoredFlow(options = {}) {
  return USE_MOCK ? mock.getStoredFlow() : get('/mini/stored/flow', {}, options).then((r) => ((r && r.records) || []).map(toStoredFlow))
}


export function storedRecharge(request) {
  if (USE_MOCK) return Promise.reject({ code: 3013, msg: '演示模式不发起充值，请连接测试服务验证原单流程' })
  return post('/mini/stored/recharge', request, request.requestId, { silent: true, retryAuth: false })
}
export function getRechargeRequest(requestId) {
  return get(`/mini/stored/recharge/requests/${encodeURIComponent(requestId)}`, {}, { silent: true, retryAuth: false })
}
export function getRechargeOrder(rechargeNo) {
  return get(`/mini/stored/recharge/orders/${encodeURIComponent(rechargeNo)}`, {}, { silent: true, retryAuth: false })
}

/* ---------- M29 – M31 积分 ---------- */
export function getPointAccount() {
  // PointAccount 实体字段是 totalEarn/totalUsed，页面读 totalEarned
  return USE_MOCK ? mock.getPointAccount()
    : get('/mini/point/account', {}, { silent: true, retryAuth: false })
      .then((a) => {
        if (!a || !Number.isSafeInteger(a.balance)) throw { code: 5000, msg: '积分响应不完整，请重试' }
        return { balance: a.balance, totalEarned: a.totalEarn ?? null, totalUsed: a.totalUsed ?? null }
      })
}

export function getPointFlow() {
  return USE_MOCK ? mock.getPointFlow() : get('/mini/point/flow').then((r) => (r || []).map(toPointFlow))
}

export function getPointRule() {
  return USE_MOCK ? mock.getPointRule() : get('/mini/point/rule', {}, { silent: true, retryAuth: false }).then(toPointRule)
}

/* ---------- 成长值明细 ---------- */
export function getGrowthFlow() {
  return USE_MOCK ? mock.getGrowthFlow() : get('/mini/member/growth-flow').then((r) => (r || []).map(toGrowthFlow))
}

/* ---------- M32 券包 ---------- */
export function getCoupons({ status, page = 1, pageSize = 20 } = {}) {
  const params = { page, pageSize, ...(status == null ? {} : { status }) }
  return USE_MOCK ? mock.getCoupons(params).then(r => mapPageResult(r))
    : get('/mini/coupon/list', params, { silent: true, retryAuth: false }).then(r => mapPageResult(r, toCoupon))
}

export function getAllCoupons(status, options) {
  return collectPages(page => getCoupons({ ...page, status }), { ...options, key: 'couponNo' })
}

/** IF009-B: only the consumer-safe four fields, never a contract or recharge permit. */
export async function getServiceStatus() {
  const v = USE_MOCK ? {canCreateOrder:true,reason:null,canViewOwnOrders:true,aftercareAvailable:true}
    : await get('/mini/service/status', {}, {silent:true,retryAuth:false})
  if (!v || ['canCreateOrder','canViewOwnOrders','aftercareAvailable'].some(k=>typeof v[k]!=='boolean') || (v.reason!=null&&typeof v.reason!=='string')) throw {code:5000,msg:'服务状态回执不完整'}
  return {canCreateOrder:v.canCreateOrder,reason:v.reason,canViewOwnOrders:v.canViewOwnOrders,aftercareAvailable:v.aftercareAvailable}
}

/* IF-A12-12: explicit cursor/snapshot ledger; legacy flow APIs remain compatible. */
export async function getAssetFlows(query) {
  return mapAssetFlowPage(await get('/mini/member/asset-flows', query, { silent: true, retryAuth: false }), query.kind)
}
export async function getAssetFlowSource(kind, flowId) {
  return mapAssetFlowSource(await get(`/mini/member/asset-flows/${encodeURIComponent(kind)}/${encodeURIComponent(flowId)}/source`, {}, { silent: true, retryAuth: false }))
}

export async function getShopDesign(shopId) {
  if (USE_MOCK) return {design:null,products:{},invalidRefs:[]}
  const render = await get('/mini/home/design', {shopId})
  if (!render || (render.design && (!Array.isArray(render.design.blocks) || !render.products))) throw new Error('店铺装修读取失败')
  return render
}
