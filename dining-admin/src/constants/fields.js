/**
 * ★ FIELD_ORDER —— 「手机卡片流 ↔ 平板桌面表格」的唯一事实源（02-ux-spec.md §3 / §8.1）
 *
 * 约定：
 *  - 数组顺序 === 表格列顺序 === 卡片从上到下的信息顺序（扫视路径一致）
 *  - `p0: true`  → 手机卡片必显（≤4 个）
 *  - `p1: true`  → 卡片第二行 meta（P0 之外的补充）
 *  - `view:'table'` 或未标级 → **仅表格**（P2），卡片不显示
 *  - `title: true` → 卡片标题列（未指定时回退第一个 p0）
 *  - `toneMap` / `tone(row)` → 自动渲染成状态 Tag；`omitEmpty` 时值为空整格不渲染
 *
 * ⚠️ 卡片与表格**共用这一份定义**，禁止各写一份。
 */

export const FIELD_ORDER = {
  dish: ['thumb', 'name', 'price', 'status', 'category', 'monthSales', 'id', 'seq', 'updatedAt', 'actions'],
  order: ['tableNo', 'status', 'items', 'waitedMin', 'remark', 'orderNo', 'channel', 'createdAt', 'actions'],
  table: ['no', 'status', 'amount', 'duration', 'pax', 'zone', 'waiter', 'capacity', 'turnover', 'actions'],
  account: ['avatarName', 'role', 'status', 'phone', 'store', 'lastLogin', 'id', 'createdBy', 'actions'],
  audit: ['operator', 'action', 'target', 'diff', 'result', 'time', 'ip', 'requestId', 'detail'],
}

/* ------------------------------------------------------------------ 菜品 */
export const DISH_COLUMNS = [
  { key: 'thumb', label: '图', width: '72px' },
  { key: 'name', label: '菜名', p0: true, title: true },
  { key: 'price', label: '单价', p0: true, numeric: true, align: 'right', sortable: true },
  {
    key: 'status',
    label: '状态',
    p0: true,
    // 01 §2.4：在售**不打标记**，只有售罄才渲染（列表里「有标记 = 要处理」）
    labelMap: { on_sale: '', sold_out: '售罄' },
    toneMap: { sold_out: 'sold_out' },
    omitEmpty: true,
  },
  { key: 'category', label: '分类', p1: true },
  { key: 'monthSales', label: '月售', p1: true, numeric: true, sortable: true },
  { key: 'id', label: '菜品ID', view: 'table' },
  { key: 'seq', label: '排序', view: 'table', numeric: true },
  { key: 'updatedAt', label: '更新时间', view: 'table' },
  { key: 'actions', label: '操作', align: 'right', width: '96px' },
]

/* -------------------------------------------------------- 订单（KDS / 订单） */
/** ⚠️ 金额相关字段一律不进 KDS columns（后厨不得看经营数据，§3.2） */
export const ORDER_COLUMNS = [
  { key: 'tableNo', label: '桌号', p0: true, title: true },
  {
    key: 'status',
    label: '状态',
    p0: true,
    labelMap: {
      pending: '待接单',
      cooking: '制作中',
      done: '已完成',
      refunded: '已退单',
      canceled: '已取消',
    },
    toneMap: {
      pending: 'pending',
      cooking: 'cooking',
      done: 'done',
      refunded: 'refunded',
      canceled: 'canceled',
    },
  },
  { key: 'items', label: '菜品', p0: true },
  { key: 'waitedMin', label: '等待', p0: true, numeric: true },
  { key: 'remark', label: '备注', p1: true },
  { key: 'orderNo', label: '单号', p1: true },
  { key: 'channel', label: '渠道', p1: true },
  { key: 'createdAt', label: '下单时间', view: 'table' },
  { key: 'actions', label: '操作', align: 'right', width: '140px' },
]

/* ------------------------------------------------------------------ 桌台 */
export const TABLE_COLUMNS = [
  { key: 'no', label: '桌号', p0: true, title: true },
  {
    key: 'status',
    label: '状态',
    p0: true,
    labelMap: { idle: '空闲', dining: '用餐中', clearing: '待清台', reserved: '已预订', disabled: '停用' },
    toneMap: { idle: 'idle', dining: 'dining', clearing: 'clearing', reserved: 'reserved', disabled: 'disabled' },
  },
  { key: 'amount', label: '消费金额', p0: true, numeric: true, align: 'right' },
  { key: 'duration', label: '开台时长', p0: true },
  { key: 'pax', label: '人数', p1: true },
  { key: 'zone', label: '区域', p1: true },
  { key: 'waiter', label: '服务员', p1: true },
  { key: 'capacity', label: '座位数', view: 'table' },
  { key: 'turnover', label: '翻台次数', view: 'table' },
  { key: 'actions', label: '操作', align: 'right', width: '96px' },
]

/* ------------------------------------------------------------------ 账号 */
export const ACCOUNT_COLUMNS = [
  { key: 'avatarName', label: '姓名', p0: true, title: true },
  { key: 'role', label: '角色', p0: true, labelMap: ROLE_MAP_FOR_FIELD() },
  {
    key: 'status',
    label: '状态',
    p0: true,
    labelMap: { active: '启用', disabled: '已停用' },
    toneMap: { active: 'success', disabled: 'danger' },
  },
  { key: 'phone', label: '手机号', p0: true },
  { key: 'store', label: '门店', p1: true },
  { key: 'lastLogin', label: '最近登录', p1: true },
  { key: 'id', label: '账号ID', view: 'table' },
  { key: 'createdBy', label: '创建人', view: 'table' },
  { key: 'actions', label: '操作', align: 'right', width: '96px' },
]

function ROLE_MAP_FOR_FIELD() {
  return { super: '超级管理员', manager: '店长', cashier: '收银员', waiter: '服务员', kitchen: '后厨' }
}

/* -------------------------------------------------------------- 操作日志 */
export const AUDIT_COLUMNS = [
  { key: 'operator', label: '操作人', p0: true, title: true },
  { key: 'action', label: '动作', p0: true },
  { key: 'target', label: '对象', p0: true },
  { key: 'diff', label: '变更摘要', p1: true },
  {
    key: 'result',
    label: '结果',
    p1: true,
    labelMap: { success: '成功', fail: '失败' },
    toneMap: { success: 'success', fail: 'danger' },
  },
  { key: 'time', label: '时间', p0: true },
  { key: 'ip', label: 'IP', p1: true },
  { key: 'requestId', label: '请求ID', view: 'table' },
  { key: 'detail', label: '详情', align: 'right', width: '80px' },
]

export const FIELDS = {
  dish: DISH_COLUMNS,
  order: ORDER_COLUMNS,
  table: TABLE_COLUMNS,
  account: ACCOUNT_COLUMNS,
  audit: AUDIT_COLUMNS,
}
