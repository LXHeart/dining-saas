/**
 * Mock 数据（五类：菜品 / 订单 / 桌台 / 账号 / 操作日志 + 经营概览 + 配置）
 * 字段严格对齐 docs/02-ux-spec.md §3 的 P0 / P1 / P2 定义。
 * 切真接口：.env.local 里 VITE_USE_MOCK=false + VITE_API_BASE=...
 */

export const shop = {
  id: '1',
  merchantId: 'demo',
  lifecycle: 'OPENED',
  name: '巷子里 · 川小馆',
  logoText: '巷',
}

export const identity = {
  userId: 1,
  merchantId: shop.merchantId,
  name: '张老板',
  superAdmin: true,
  permissions: [],
  shopScope: { mode: 'ALL', shopIds: [], authorizationVersion: 0 },
}

/* ---------------------------------------------------------------- 经营概览 */
export const overview = {
  revenue: 12480,
  revenueDelta: 12.5,
  orders: 328,
  ordersDelta: -3.2,
  avgTicket: 38.05,
  avgTicketDelta: 5.1,
  newMembers: 17,
  newMembersDelta: 8.6,
}

export const trend = [
  { label: '11:00', value: 820 },
  { label: '13:00', value: 3260 },
  { label: '15:00', value: 1480 },
  { label: '17:00', value: 2140 },
  { label: '19:00', value: 3980 },
  { label: '21:00', value: 900 },
]

export const topDishes = [
  { id: 1, name: '宫保鸡丁', amount: 4864, count: 128 },
  { id: 3, name: '水煮牛肉', amount: 5032, count: 74 },
  { id: 6, name: '蒜蓉粉丝虾', amount: 1914, count: 33 },
  { id: 2, name: '麻婆豆腐', amount: 2112, count: 96 },
  { id: 5, name: '番茄牛腩汤', amount: 1890, count: 45 },
]

export const pendingIssues = [
  { id: 1, text: '3 道菜品已售罄，建议及时下架或补货', tone: 'danger' },
  { id: 2, text: '2 桌待清台超过 15 分钟', tone: 'warning' },
  { id: 3, text: '昨日对账单已生成，待确认', tone: 'info' },
]

/* -------------------------------------------------------------------- 菜品 */
export const dishes = [
  { id: 1, name: '宫保鸡丁', category: '川菜', price: 38, monthSales: 128, status: 'on_sale', seq: 1, updatedAt: '10-14 11:20' },
  { id: 2, name: '麻婆豆腐', category: '川菜', price: 22, monthSales: 96, status: 'on_sale', seq: 2, updatedAt: '10-13 18:02' },
  { id: 3, name: '水煮牛肉', category: '川菜', price: 68, monthSales: 74, status: 'sold_out', seq: 3, updatedAt: '10-14 09:41' },
  { id: 4, name: '干锅花菜', category: '素菜', price: 32, monthSales: 61, status: 'sold_out', seq: 4, updatedAt: '10-12 20:15' },
  { id: 5, name: '番茄牛腩汤', category: '汤羹', price: 42, monthSales: 45, status: 'on_sale', seq: 5, updatedAt: '10-11 12:00' },
  { id: 6, name: '蒜蓉粉丝虾', category: '海鲜', price: 58, monthSales: 33, status: 'on_sale', seq: 6, updatedAt: '10-10 17:30' },
  { id: 7, name: '清炒时蔬', category: '素菜', price: 18, monthSales: 52, status: 'on_sale', seq: 7, updatedAt: '10-09 19:12' },
  { id: 8, name: '辣子鸡', category: '川菜', price: 56, monthSales: 41, status: 'on_sale', seq: 8, updatedAt: '10-09 11:03' },
]

export const dishCategories = ['全部', '川菜', '素菜', '汤羹', '海鲜']

/* ------------------------------------------------------------ 订单（KDS） */
export const orders = [
  {
    id: 'K2041',
    tableNo: 'A01',
    status: 'pending',
    waitedMin: 4,
    items: [{ name: '宫保鸡丁', qty: 1, spec: '微辣' }, { name: '米饭', qty: 2 }],
    remark: '',
    orderNo: '#1234',
    channel: '堂食',
    pax: 2,
    createdAt: '18:12',
  },
  {
    id: 'K2038',
    tableNo: 'B02',
    status: 'cooking',
    waitedMin: 11,
    items: [{ name: '水煮牛肉', qty: 1 }, { name: '干锅花菜', qty: 1 }],
    remark: '一份打包',
    orderNo: '#1231',
    channel: '堂食',
    pax: 4,
    createdAt: '18:01',
  },
  {
    id: 'K2035',
    tableNo: 'A02',
    status: 'cooking',
    waitedMin: 19,
    items: [{ name: '麻婆豆腐', qty: 2 }],
    remark: '一份不要香菜（顾客过敏）',
    orderNo: '#1228',
    channel: '外卖',
    pax: 2,
    createdAt: '17:47',
  },
  {
    id: 'K2031',
    tableNo: 'B05',
    status: 'done',
    waitedMin: 2,
    items: [{ name: '番茄牛腩汤', qty: 1 }],
    remark: '',
    orderNo: '#1224',
    channel: '堂食',
    pax: 3,
    createdAt: '17:40',
  },
  {
    id: 'K2029',
    tableNo: 'C01',
    status: 'refunded',
    waitedMin: 0,
    items: [{ name: '蒜蓉粉丝虾', qty: 1, refunded: true }],
    remark: '顾客取消',
    orderNo: '#1220',
    channel: '外卖',
    pax: 1,
    createdAt: '17:22',
  },
  {
    id: 'K2027',
    tableNo: 'C02',
    status: 'canceled',
    waitedMin: 0,
    items: [],
    remark: '',
    orderNo: '#1218',
    channel: '堂食',
    pax: 0,
    createdAt: '17:10',
  },
]

export const soldOutDishes = ['水煮牛肉', '干锅花菜']

/* -------------------------------------------------------------------- 桌台 */
/**
 * qrToken = 桌码（dining_table.qr_token，二维码唯一参数，32 位；微信 scene 上限 32 字符）
 * qrReset = 该桌重置过桌码 → 列表标「旧物料作废」（F-05 规则 3 / AC-04；A02 用于演示）
 * areaId = 所属区域 ID（真实模式来自 T01 的 areaId；合成组「未分组」= ''）。
 *   前端按它区分「真实区域 / 未配区域合成组」，不用区域名判断（AD-02；真实区域也可能叫「未分组」）
 */
export const tables = [
  { id: 'A01', no: 'A01', zone: 'A 区', areaId: 'M-A', status: 'dining', amount: 268, openedMin: 45, pax: 4, waiter: '李服务', capacity: 4, turnover: 2, qrToken: 'a01f8c2e91d4b7f6a0c5e2b8d1f4a7c3', qrReset: false },
  { id: 'A02', no: 'A02', zone: 'A 区', areaId: 'M-A', status: 'clearing', amount: 132, openedMin: 68, pax: 2, waiter: '李服务', capacity: 4, turnover: 3, paidMin: 6, qrToken: 'a02d3e7f1b9c4a6e8f0d2c5b7a9e1f3d', qrReset: true },
  { id: 'A03', no: 'A03', zone: 'A 区', areaId: 'M-A', status: 'reserved', amount: 0, openedMin: 0, pax: 6, waiter: '', capacity: 6, turnover: 1, reserveAt: '18:30', qrToken: 'a03b5c8d2e4f7a9b1c3d6e8f0a2b4c6d', qrReset: false },
  { id: 'B01', no: 'B01', zone: 'B 区', areaId: 'M-B', status: 'idle', amount: 0, openedMin: 0, pax: 0, waiter: '', capacity: 4, turnover: 0, qrToken: 'b01c7d9e3f5a8b0c2d4e6f8a1b3c5d7e', qrReset: false },
  { id: 'B02', no: 'B02', zone: 'B 区', areaId: 'M-B', status: 'dining', amount: 512, openedMin: 96, pax: 5, waiter: '王服务', capacity: 8, turnover: 1, qrToken: 'b02e9f1a4b6c8d0e2f4a6b8c0d2e4f6a', qrReset: false },
  { id: 'B03', no: 'B03', zone: 'B 区', areaId: 'M-B', status: 'idle', amount: 0, openedMin: 0, pax: 0, waiter: '', capacity: 2, turnover: 0, qrToken: 'b03a2b4c6d8e0f2a4b6c8d0e2f4a6b8c', qrReset: false },
  { id: 'P01', no: 'P01', zone: '包间', areaId: 'M-P', status: 'dining', amount: 880, openedMin: 120, pax: 8, waiter: '王服务', capacity: 10, turnover: 1, qrToken: 'p01d4e6f8a0b2c4d6e8f0a2b4c6d8e0f', qrReset: false },
  { id: 'P02', no: 'P02', zone: '包间', areaId: 'M-P', status: 'reserved', amount: 0, openedMin: 0, pax: 10, waiter: '', capacity: 10, turnover: 0, reserveAt: '19:00', qrToken: 'p02f6a8b0c2d4e6f8a0b2c4d6e8f0a2b', qrReset: false },
  { id: 'W01', no: 'W01', zone: '外摆', areaId: 'M-W', status: 'idle', amount: 0, openedMin: 0, pax: 0, waiter: '', capacity: 4, turnover: 0, qrToken: 'w01b8c0d2e4f6a8b0c2d4e6f8a0b2c4d', qrReset: false },
  { id: 'W02', no: 'W02', zone: '外摆', areaId: 'M-W', status: 'clearing', amount: 96, openedMin: 54, pax: 2, waiter: '李服务', capacity: 4, turnover: 2, paidMin: 12, qrToken: 'w02c0d2e4f6a8b0c2d4e6f8a0b2c4d6e', qrReset: false },
  // 停用桌（T01 status=3）：覆盖看板灰卡/停用计数/批量排除（复审 L2 的演示数据）
  { id: 'W03', no: 'W03', zone: '外摆', areaId: 'M-W', status: 'disabled', amount: 0, openedMin: 0, pax: 0, waiter: '', capacity: 2, turnover: 0, qrToken: 'w03d2e4f6a8b0c2d4e6f8a0b2c4d6e8f', qrReset: false },
]

export const tableZones = ['全部', 'A 区', 'B 区', '包间', '外摆']

/* ------------------------------------------------------------ 桌码物料（F-05） */
/** 商户小程序授权状态（merchant_miniapp.auth_status）：1 已授权可生成；0 未授权 → 按钮置灰 + 引导（AC-03） */
export const miniappAuth = { authStatus: 1, appid: 'wx4f2a9c3d_mock' }

/**
 * 单桌桌码物料。Mock 没有微信环境，拿不到真实小程序码（imageBase64 恒空）——
 * 页面据此走「占位码 + 非生产物料」标注（PRD §异常边界：联调/无微信环境）。
 */
export function qrcodeMaterial(tableId) {
  const t = tables.find((x) => String(x.id) === String(tableId))
  return { qrToken: (t && t.qrToken) || '', imageBase64: '' }
}

/** 重置桌码：换新 qr_token（32 位）并标记旧物料作废（F-05 规则 3） */
export function resetQr(tableId) {
  const t = tables.find((x) => String(x.id) === String(tableId))
  if (!t) return { ok: false }
  const rnd = () => Math.random().toString(16).slice(2)
  t.qrToken = (rnd() + rnd() + rnd()).slice(0, 32)
  t.qrReset = true
  return { ok: true, qrToken: t.qrToken }
}

/** 会话改人数（F-01 规则 3）：只对用餐中会话生效，人数仅作记录 */
export function updatePax({ id, pax }) {
  const t = tables.find((x) => String(x.id) === String(id))
  if (!t || t.status !== 'dining') return { ok: false }
  t.pax = pax
  return { ok: true, peopleCount: pax }
}

/* -------------------------------------------------------------------- 账号 */
export const accounts = [
  { id: 1, avatarName: '张晓梅', role: 'super', status: 'active', phone: '138****8888', store: '总店', lastLogin: '今天 09:12', createdBy: '系统' },
  { id: 2, avatarName: '李国强', role: 'manager', status: 'active', phone: '139****6666', store: '总店', lastLogin: '今天 08:40', createdBy: '张晓梅' },
  { id: 3, avatarName: '王芳', role: 'cashier', status: 'active', phone: '137****2222', store: '总店', lastLogin: '昨天 21:30', createdBy: '李国强' },
  { id: 4, avatarName: '陈小雨', role: 'waiter', status: 'active', phone: '135****0000', store: '总店', lastLogin: '今天 10:02', createdBy: '李国强' },
  { id: 5, avatarName: '刘师傅', role: 'kitchen', status: 'active', phone: '136****1234', store: '总店', lastLogin: '今天 10:05', createdBy: '李国强' },
  { id: 6, avatarName: '赵敏', role: 'waiter', status: 'disabled', phone: '134****5678', store: '分店', lastLogin: '10-08 20:11', createdBy: '李国强' },
]

// OPT-06: normal list data uses the same raw fields and cents as the real adapters.
export const roles = [
  { id: '12', roleCode: 'manager', name: '店长', status: 1 },
  { id: '13', roleCode: 'cashier', name: '收银员', status: 1 },
  { id: '14', roleCode: 'waiter', name: '服务员', status: 1 },
  { id: '15', roleCode: 'kitchen', name: '后厨', status: 1 },
]
const memberSeed = [
  { id: '1001', nickname: '演示会员小林', phoneState: 'MASKED', phoneMasked: '138****1001', assetAccess: 'ALLOWED', assetStates: { growth: 'AVAILABLE' }, level: 2, levelName: '银卡会员', pointBalance: 120, storedBalance: 5000, giftBalance: 300, status: 1, createdAt: 1796227200000 },
  { id: '1002', nickname: '演示会员小周', phoneState: 'UNBOUND', assetAccess: 'ALLOWED', assetStates: { growth: 'AVAILABLE' }, level: 1, levelName: '普通会员', pointBalance: 0, storedBalance: 0, giftBalance: 0, status: 1, createdAt: 1796227200000 },
  { id: '1003', nickname: '演示受限会员', phoneState: 'UNAVAILABLE', assetAccess: 'RESTRICTED', assetStates: {}, status: 0, createdAt: null },
]
function mockPage(rows, page = 1, pageSize = 20) {
  return { page, pageSize, total: rows.length, records: rows.slice((page - 1) * pageSize, page * pageSize).map(row => ({ ...row, ...(row.assetStates ? { assetStates: { ...row.assetStates } } : {}) })) }
}
export function memberList(keyword = '', { page = 1, pageSize = 20 } = {}) {
  const term = String(keyword).trim().toLowerCase()
  return mockPage(memberSeed.filter(row => !term || [row.id, row.nickname, row.phoneMasked].some(value => String(value || '').toLowerCase().includes(term))), page, pageSize)
}
const reportDay = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
const memberReportSeed = [
  { memberId: '1001', nickname: '演示会员小林', phoneMasked: '138****1001', shopId: shop.id, totalPayAmount: 12800, orderCount: 2, totalWxpayAmount: 10000, totalCashAmount: 2800, lastConsumedAt: `${reportDay}T12:30:00` },
  { memberId: '1002', nickname: '演示会员小周', phoneMasked: null, shopId: shop.id, totalPayAmount: 6000, orderCount: 3, totalWxpayAmount: 0, totalCashAmount: 6000, lastConsumedAt: `${reportDay}T13:00:00` },
]
export function memberReport({ dateStart, dateEnd, orderBy = 'totalPayAmount', shopId, page = 1, pageSize = 20 } = {}) {
  const field = ['totalPayAmount', 'orderCount', 'lastConsumedAt'].includes(orderBy) ? orderBy : 'totalPayAmount'
  const rows = memberReportSeed.filter(row => (!shopId || row.shopId === String(shopId)) && (!dateStart || reportDay >= dateStart) && (!dateEnd || reportDay <= dateEnd))
  rows.sort((a, b) => field === 'lastConsumedAt' ? b[field].localeCompare(a[field]) : b[field] - a[field])
  return mockPage(rows, page, pageSize)
}

/* ---------------------------------------------------------------- 操作日志 */
export const auditLogs = [
  { id: 1, operator: '张晓梅', action: '修改了菜品价格', target: '宫保鸡丁', diff: '¥38.00 → ¥18.00', result: 'success', time: '今天 09:12', ip: '192.168.1.23', requestId: 'req-8f21' },
  { id: 2, operator: '李国强', action: '停用了账号', target: '赵敏', diff: '启用 → 停用', result: 'success', time: '昨天 20:41', ip: '192.168.1.31', requestId: 'req-2c9a' },
  { id: 3, operator: '王芳', action: '发起退款', target: '订单 #1220', diff: '¥58.00 → 已退', result: 'fail', time: '昨天 18:07', ip: '192.168.1.42', requestId: 'req-71bd' },
  { id: 4, operator: '陈小雨', action: '开台', target: 'A03', diff: '空闲 → 用餐中（4 人）', result: 'success', time: '今天 10:02', ip: '192.168.1.55', requestId: 'req-33af' },
]

/* ------------------------------------------------------------ 首页区块配置 */
export const homeBlocks = [
  { id: 1, name: '招牌推荐', type: '菜品组', enabled: true, items: 8, seq: 1 },
  { id: 2, name: '今日特价', type: '菜品组', enabled: true, items: 3, seq: 2 },
  { id: 3, name: '会员专享', type: '权益', enabled: false, items: 5, seq: 3 },
  { id: 4, name: '招牌套餐', type: '套餐', enabled: true, items: 2, seq: 4 },
  { id: 5, name: '门店公告', type: '图文', enabled: true, items: 1, seq: 5 },
]

/* ---------------------------------------------------------------- 支付配置 */
export const payConfig = {
  mchId: '1900000109',
  appid: 'wx8f2a1c3d4e5f6a7b',
  apiV3Key: 'a1b2c3d4e5f6a7b8c9d0e1f',
  certSerial: '515A8B9C0D1E2F3A',
  settleBank: '招商银行 **** 8821',
  enabled: true,
}

/** 模拟网络延迟 */
export function delay(ms = 240) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

/* ------------------------------------------------------------ 点单用菜单 */
/** 点单页左分类 + 右菜品流；与 KDS 共用「售罄」实时状态（§5.1 S3） */
export const menuCategories = ['热菜', '凉菜', '主食', '汤羹', '酒水']

export const menuDishes = [
  { id: 101, name: '宫保鸡丁', category: '热菜', price: 38, status: 'on_sale', spec: null },
  { id: 102, name: '水煮牛肉', category: '热菜', price: 68, status: 'sold_out', spec: null },
  { id: 103, name: '辣子鸡', category: '热菜', price: 56, status: 'on_sale', spec: '微辣|中辣|特辣' },
  { id: 104, name: '干锅花菜', category: '热菜', price: 32, status: 'sold_out', spec: null },
  { id: 105, name: '麻婆豆腐', category: '热菜', price: 22, status: 'on_sale', spec: null },
  { id: 201, name: '口水鸡', category: '凉菜', price: 28, status: 'on_sale', spec: null },
  { id: 202, name: '凉拌黄瓜', category: '凉菜', price: 12, status: 'on_sale', spec: null },
  { id: 203, name: '夫妻肺片', category: '凉菜', price: 34, status: 'on_sale', spec: null },
  { id: 301, name: '米饭', category: '主食', price: 3, status: 'on_sale', spec: null },
  { id: 302, name: '担担面', category: '主食', price: 16, status: 'on_sale', spec: '小份|大份' },
  { id: 303, name: '葱油饼', category: '主食', price: 10, status: 'on_sale', spec: null },
  { id: 401, name: '番茄牛腩汤', category: '汤羹', price: 42, status: 'on_sale', spec: null },
  { id: 402, name: '酸辣汤', category: '汤羹', price: 18, status: 'on_sale', spec: null },
  { id: 501, name: '酸梅汤', category: '酒水', price: 8, status: 'on_sale', spec: null },
  { id: 502, name: '青岛啤酒', category: '酒水', price: 12, status: 'on_sale', spec: null },
  { id: 503, name: '可乐', category: '酒水', price: 6, status: 'sold_out', spec: null },
]

/* -------------------------------------------------- 桌台已点明细（结账用） */
export const tableOrderLines = {
  A01: [
    { id: 1, dishId: 101, name: '宫保鸡丁', price: 38, qty: 1, refunded: 0, cooking: false },
    { id: 2, dishId: 105, name: '麻婆豆腐', price: 22, qty: 2, refunded: 0, cooking: true },
    { id: 3, dishId: 301, name: '米饭', price: 3, qty: 4, refunded: 0, cooking: false },
    { id: 4, dishId: 501, name: '酸梅汤', price: 8, qty: 2, refunded: 1, cooking: false },
  ],
  B02: [
    { id: 11, dishId: 103, name: '辣子鸡', price: 56, qty: 1, refunded: 0, cooking: false },
    { id: 12, dishId: 401, name: '番茄牛腩汤', price: 42, qty: 1, refunded: 0, cooking: false },
    { id: 13, dishId: 301, name: '米饭', price: 3, qty: 5, refunded: 0, cooking: false },
  ],
  P01: [
    { id: 21, dishId: 102, name: '水煮牛肉', price: 68, qty: 2, refunded: 0, cooking: true },
    { id: 22, dishId: 201, name: '口水鸡', price: 28, qty: 1, refunded: 0, cooking: false },
    { id: 23, dishId: 502, name: '青岛啤酒', price: 12, qty: 6, refunded: 0, cooking: false },
  ],
}

/** 演示收款入口与真实模式使用相同渠道边界。 */
export const payMethods = [
  { value: 'cash', label: '现金' },
  { value: 'member', label: '会员资产 + 现金' },
]

/* -------------------------------------------------------------- 交接班日结 */
export const settlement = {
  asOf: '22:00:14',
  channels: [
    { code: 'cash', label: '现金', amount: 1286, refund: 90, net: 1196, manual: true },
    { code: 'wechat', label: '微信', amount: 3420.5, refund: 6, net: 3414.5, manual: false },
    { code: 'member', label: '储值本金', amount: 360, refund: 0, net: 360, manual: false },
    { code: 'gift', label: '储值赠金', amount: 20, refund: 0, net: 20, manual: false },
    { code: 'point', label: '积分抵扣', amount: 10, refund: 0, net: 10, manual: false },
  ],
  totals: { income: 5096.5, refund: 96, net: 5000.5 },
  stats: {
    openCount: 96,
    orderCount: 96,
    refundDishCount: 3,
    refundDishAmount: 74,
    refundCount: 2,
    refundAmount: 96,
    discount: 212,
    memberRecharge: 1500,
  },
  unpaidTables: ['A03', 'A05', 'B02'],
  pendingRefunds: [
    { id: 1, text: '订单 #1220 · 蒜蓉粉丝虾 ¥58.00' },
    { id: 2, text: '订单 #1218 · 米饭 ×2 ¥6.00' },
  ],
}

export const shifts = [
  { value: 'morning', label: '早班' },
  { value: 'noon', label: '午班' },
  { value: 'night', label: '晚班' },
]

/* ------------------------------------------------------------ 权限树分组 */
/**
 * PermissionTree 用：{ group, code, children:[{ code, label }] }
 * ★ 权限码与后端 admin_permission 字典（DDL §13.4 + v4.0.5，共 12 项）逐字一致
 *   （BUG-c7-05，真实模式该树来自 /admin/permission/list 的真实字典）；label 取字典名称。
 */
export const permissionGroups = [
  {
    group: '经营',
    code: 'overview:view',
    children: [
      { code: 'overview:view', label: '经营概览' },
      { code: 'member:view', label: '会员数据' },
      { code: 'stored:refund', label: '储值退款' },
      { code: 'report:view', label: '对账报表' },
    ],
  },
  {
    group: '商品',
    code: 'dish:view',
    children: [
      { code: 'dish:view', label: '菜品查看' },
      { code: 'dish:price:edit', label: '改价 / 售罄' },
      { code: 'home:config', label: '首页配置' },
    ],
  },
  {
    group: '作业',
    code: 'table:operate',
    children: [
      { code: 'table:operate', label: '开台 / 点单' },
      { code: 'order:settle', label: '结账' },
      { code: 'order:refund', label: '订单退款' },
      { code: 'kitchen:view', label: '后厨 KDS' },
      { code: 'kitchen:cancel', label: '取消厨房票' },
    ],
  },
  {
    group: '设置',
    code: 'account:manage',
    children: [
      { code: 'account:manage', label: '账号与权限' },
    ],
  },
]

/* ------------------------------------------------------------------ 退款 */
/** 原支付渠道构成（§5.4 分摊的基数） */
export const refundChannels = [
  { code: 'member', label: '储值本金', paid: 20 },
  { code: 'cash', label: '现金', paid: 108 },
]

export const refundReasons = ['顾客取消', '菜品问题', '上错菜', '系统故障', '其他']

/** 金额一律先转「分」再运算：禁止拿元的浮点做累加与比较（后端 DDL 金额一律 BIGINT 分） */
export const toCents = (n) => Math.round(Number(n || 0) * 100)

/**
 * ★ 分摊算法（**服务端算，UI 只负责展示并锁定**，§5.4）
 * 入参/出参都是「分」，全程整数运算（后端 DDL 金额一律 BIGINT 分）：
 *   每渠道 = floor(退款分 × 该渠道实付分 ÷ 实付总分)
 *   余数即尾差（0 ~ 渠道数-1 分，恒 ≥ 0），**计入最后一个渠道并显式标出来** ——
 *   尾差怎么摊是投诉高发点，不能让用户自己猜。
 */
export function allocateRefundCents(amountCents, channels = refundChannels) {
  const paidCents = channels.map((c) => toCents(c.paid))
  const totalCents = paidCents.reduce((s, v) => s + v, 0)
  const cappedCents = Math.min(Math.max(0, Math.trunc(amountCents)), totalCents)
  if (!totalCents || !cappedCents)
    return channels.map((c) => ({ ...c, refund: 0, refundCents: 0, tail: false, tailDiff: 0 }))

  const rows = channels.map((c, i) => ({
    ...c,
    refundCents: Math.floor((cappedCents * paidCents[i]) / totalCents),
    tail: false,
    tailDiff: 0,
  }))
  const tailCents = cappedCents - rows.reduce((s, r) => s + r.refundCents, 0)
  const last = rows[rows.length - 1]
  last.refundCents += tailCents
  last.tail = tailCents !== 0
  last.tailDiff = tailCents / 100
  return rows.map((r) => ({ ...r, refund: r.refundCents / 100 }))
}

/** 元入参的分摊（内部转分后走同一条整数路径） */
export const allocateRefund = (amount, channels = refundChannels) =>
  allocateRefundCents(toCents(amount), channels)

/** 失败示例：具体原因，不要只有「退款失败」 */
export const refundFailures = [
  { code: 'balance', reason: '商户余额不足，请先充值后再退款' },
  { code: 'cert', reason: '支付证书已过期，请在「支付配置」中更新证书序列号' },
  { code: 'expired', reason: '超出退款期限（订单已超过 365 天）' },
]

/**
 * 可退金额上限（**服务端口径**）。
 * UI 不再自己 reduce 一遍 —— 是否含优惠分摊 / 服务费 / 已退部分，只有后端知道。
 */
export function refundCapCents(lines = [], channels = refundChannels) {
  const refundableCents = lines.reduce(
    (s, l) => s + toCents(l.price) * Math.max(0, (l.qty || 0) - (l.refunded || 0)),
    0,
  )
  const paidCents = channels.reduce((s, c) => s + toCents(c.paid), 0)
  return Math.min(refundableCents, paidCents)
}

/** 元单位的可退上限（内部走同一条整数路径） */
export const refundCap = (lines, channels = refundChannels) =>
  refundCapCents(lines, channels) / 100

/**
 * 账单（**服务端算**，§5.1）：合计 / 已退 / 会员抵扣 / 实付，全程按「分」整数运算。
 * 会员抵扣与优惠分摊的口径只有后端知道，UI 只展示，不自己拼减法。
 */
export function orderBill(lines = []) {
  const subtotalCents = lines.reduce((s, l) => s + toCents(l.price) * (l.qty || 0), 0)
  const refundedCents = lines.reduce((s, l) => s + toCents(l.price) * (l.refunded || 0), 0)
  const deductCents = 0 // 会员抵扣：真实后端按会员权益算，此处留 0
  const payableCents = Math.max(0, subtotalCents - refundedCents - deductCents)
  return {
    subtotal: subtotalCents / 100,
    refunded: refundedCents / 100,
    deduct: deductCents / 100,
    payable: payableCents / 100,
  }
}

/* v1.3 UI-only plan fixtures. This branch cannot prove real funds or concurrency. */
const DEMO_PLAN_KEY = 'dining-demo-refund-plans-v3'
function demoPlansRead() {
  try { return JSON.parse(sessionStorage.getItem(DEMO_PLAN_KEY) || '{}') }
  catch { return {} }
}
function demoPlanSave(plan) {
  const plans = demoPlansRead(); plans[plan.refundNo] = plan
  sessionStorage.setItem(DEMO_PLAN_KEY, JSON.stringify(plans)); return plan
}
export function planCheckout(body) {
  const bill = orderBill(tableOrderLines[body.tableId] || [])
  const total = toCents(bill.payable)
  const left = (body.assetPayments || []).map((p) => ({ ...p }))
  const orders = (body.orderNos || []).map((orderNo, index) => {
    const amount = Math.floor(total / body.orderNos.length) + (index < total % body.orderNos.length ? 1 : 0)
    let due = amount
    const payments = []
    const cap = Math.floor(amount * 20 / 100)
    for (const channel of [4, 2, 3]) {
      const asset = left.find((p) => p.channel === channel)
      if (!asset) continue
      const value = Math.min(asset.amount, channel === 4 ? cap : due, due)
      if (value > 0) payments.push({ channel, amount: value })
      asset.amount -= value; due -= value
    }
    if (due > 0) payments.push({ channel: 5, amount: due })
    return { orderNo, payAmount: amount, memberId: body.memberId || null, pointCapAmount: cap, payments, cashAmount: due }
  })
  if (left.some((p) => p.amount > 0)) throw new Error('演示计划超过可分配额度')
  return { tableId: body.tableId, totalAmount: total, totalCashAmount: orders.reduce((s, o) => s + o.cashAmount, 0), memberId: body.memberId || null, pointValue: 1, maxDeductPercent: 20, orders }
}
export function prepareRefund(key, body, tableId) {
  const no = `demo-${String(key)}`
  const existing = demoPlansRead()[no]
  if (existing) return existing
  const lines = tableOrderLines[tableId] || []
  const amount = body.refundAmount || (body.items || []).reduce((sum, item) => sum + toCents(lines.find((l) => String(l.id) === String(item.orderItemId))?.price || 38) * item.qty, 0)
  const allocation = allocateRefundCents(amount)
  return demoPlanSave({ refundNo: no, orderNo: body.orderNo, tableId: String(tableId), planVersion: 1, executionPhase: 'PREPARED', status: 0,
    refundAmount: amount, wxpayAmount: 0, storedPrincipalAmount: allocation.find((a) => a.code === 'member')?.refundCents || 0,
    storedGiftAmount: 0, pointAmount: 0, cashAmount: allocation.find((a) => a.code === 'cash')?.refundCents || 0,
    items: body.items || [], sourceKitchenItemId: null, touchedItemIds: (body.items || []).map((x) => x.orderItemId), confirmedCashAmount: null })
}
export function prepareKitchenRefund(key, itemId, body) {
  const order = orders.find((o) => o.items.some((it, i) => `${o.id}-item-${i}` === String(itemId)))
  const tableId = order?.tableNo || 'A01'
  const p = prepareRefund(key, { orderNo: order?.orderNo || `kds-${itemId}`, items: [{ orderItemId: String(itemId), qty: body.qty || 1 }], reason: body.reason }, tableId)
  p.sourceKitchenItemId = String(itemId); p.cashAmount = p.refundAmount; p.storedPrincipalAmount = 0
  return demoPlanSave(p)
}
export function queryRefund(no) {
  const plan = demoPlansRead()[String(no)]
  if (!plan) throw new Error('退款计划不存在')
  return plan
}
export function advanceRefund(no, action) {
  const p = queryRefund(no)
  if (action === 'start' && p.executionPhase === 'PREPARED') p.executionPhase = 'HANDOVER_PENDING'
  else if (action === 'confirm' && ['PREPARED', 'HANDOVER_PENDING', 'CONFIRMED'].includes(p.executionPhase)) {
    p.executionPhase = 'COMPLETED'; p.status = 1; p.confirmedCashAmount = p.cashAmount
    p.refundedAt = Date.now(); p.channelStatus = null; p.pointRecoveryState = 'NOT_REQUIRED'
    p.result = { refundNo: p.refundNo, refundAmount: p.refundAmount, cashAmount: p.cashAmount, status: 1, refundedAt: p.refundedAt, pointRecoveryState: p.pointRecoveryState }
  } else if (action === 'cancel' && ['PREPARED', 'HANDOVER_PENDING'].includes(p.executionPhase)) { p.executionPhase = 'CANCELLED'; p.status = 2 }
  return demoPlanSave(p)
}
export function refundPlans(page = 1) {
  const rows = Object.values(demoPlansRead()).filter((p) => !['COMPLETED', 'CANCELLED', 'FAILED'].includes(p.executionPhase))
  return { records: rows.slice((page - 1) * 20, page * 20), total: rows.length, page, pageSize: 20 }
}
