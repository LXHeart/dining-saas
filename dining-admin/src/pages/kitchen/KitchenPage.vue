<script setup>
/**
 * /kitchen 后厨 KDS（02 §2.6 / §5.3 / §1.6）
 *
 * 三条硬约束：
 *  1. **一律不出现金额** —— 后厨不得看经营数据（ORDER_COLUMNS 里也没有金额字段）
 *  2. 深色：.theme-kds 由 App.vue 挂到 <html>，本页零主题代码；Teleport 出去的弹层同样生效
 *  3. 手机单列全宽（三档 chips） / 平板桌面 3 条泳道；
 *     手机横屏是**唯一例外断点**（§0.1.3），允许 2 泳道 —— 只写在本页局部 CSS，不进全局 screens
 *
 * 断线补偿（§5.3 矩阵）：断线**不禁用任何按钮**，操作入队 FIFO，重连后自动回发。
 * Demo 用「模拟断线」驱动同一条链路；真实实现把 toggleOffline 换成 WebSocket 心跳即可。
 *
 * Wake Lock：navigator.wakeLock 不可用时静默降级（无 https / 系统拒绝），已写进 README。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { useRouter } from 'vue-router'
import { Check, Expand, Minus, WifiOff, X } from '@/icons.js'
import {
  UiBadge,
  UiButton,
  UiChip,
  UiDrawer,
  UiEmpty,
  UiModal,
  UiTag,
  ConfirmSheet,
  OfflineBanner,
  SearchInput,
} from '@/components/ui/index.js'
import KdsOrderCard from './KdsOrderCard.vue'
import AvatarMenu from '@/components/ui/AvatarMenu.vue'
import { usePermissionStore } from '@/stores/permission.js'
import { PERM } from '@/constants/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { useUiStore } from '@/stores/ui.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { useCandidateLoad } from '@/composables/useCandidateLoad.js'
import CandidateLoadStatus from '@/components/ui/CandidateLoadStatus.vue'
import { api, USE_MOCK, captureIdentity, isCurrentIdentity } from '@/api/index.js'
import { useKitchenBoard } from '@/composables/useKitchenBoard.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { operationKey, readOperation, saveOperation, clearOperation } from '@/utils/fundsOperation.js'
import { refundState } from '@/utils/refundState.js'

const router = useRouter()
const perm = usePermissionStore()
const pageActive = useContextLifetime()
const candidates = useCandidateLoad(pageActive)
const toast = useToastStore()
const ui = useUiStore()
const shops = useShopContextStore()
async function recheckAuthorization() {
  const identity = captureIdentity()
  try { const me = await api.auth.me(); if (isCurrentIdentity(identity)) await perm.applyLogin({ ...me, __fromMe: true }, identity) }
  catch (error) { if (pageActive()) toast.error(error.message || '请重新登录核对权限') }
}
const board = USE_MOCK ? null : useKitchenBoard({ active: pageActive, onNotice: message => pageActive() && toast.info(message), onRevoked: recheckAuthorization })

/* ---------------------------------------------------------------- 数据 */
const orders = board ? board.orders : ref([])
const soldOut = ref([])
const channel = ref('全部')
/** 手机三档：待处理 / 制作中 / 已完成，默认待处理 */
const mobileTab = ref('pending')
/** 已划掉的菜品行：`orderId → [index]` */
const struck = ref({})
/** 已归档（完成 5 分钟后移出泳道） */
const archived = ref([])
/** 断线期间入队的操作（FIFO） */
const queue = board ? board.queue : ref([])

const offline = board ? board.offline : ref(false)
const reconnecting = board ? board.reconnecting : ref(false)
const offlineSince = board ? board.offlineSince : ref(0)
const now = ref(Date.now())
const mountedAt = Date.now()
let ticker = null

const isMobile = computed(() => ui.form === 'mobile')
const isDesktop = computed(() => ui.form === 'desktop')

const CHANNELS = ['全部', '堂食', '外卖']
const MOBILE_TABS = [
  { key: 'pending', label: '待处理' },
  { key: 'cooking', label: '制作中' },
  { key: 'done', label: '已完成' },
]

/** 等待时长从下单时间起算（不是接单时间）——「客人等了多久」永远准确 */
function waitedMin(o) {
  return Number.isFinite(o.createdEpoch) ? Math.max(0, Math.floor((now.value - o.createdEpoch) / 60000)) : o.waitedMin + Math.floor((now.value - mountedAt) / 60000)
}
const isOvertime = (o) => waitedMin(o) > 15

const active = computed(() => orders.value.filter((o) => !archived.value.includes(o.id)))
const matchChannel = (o) => channel.value === '全部' || o.channel === channel.value
/** 手机单流排序：超时 > 等待久（§2.6） */
function byPriority(a, b) {
  const oa = isOvertime(a) ? 1 : 0
  const ob = isOvertime(b) ? 1 : 0
  if (oa !== ob) return ob - oa
  return waitedMin(b) - waitedMin(a)
}

const pending = computed(() => active.value.filter((o) => o.status === 'pending' && matchChannel(o)).sort(byPriority))
const cooking = computed(() => active.value.filter((o) => o.status === 'cooking' && matchChannel(o)).sort(byPriority))
const done = computed(() =>
  active.value
    .filter((o) => ['done', 'refunded', 'canceled'].includes(o.status) && matchChannel(o))
    .sort((a, b) => b.waitedMin - a.waitedMin),
)

const mobileRows = computed(
  () => ({ pending: pending.value, cooking: cooking.value, done: done.value })[mobileTab.value] || [],
)

const lanes = computed(() => [
  { key: 'pending', title: '待接单', rows: pending.value, bulk: bulkAccept, bulkLabel: '全部接单' },
  { key: 'cooking', title: '制作中', rows: cooking.value, bulk: null, bulkLabel: '' },
  { key: 'done', title: '已完成', rows: done.value, bulk: null, bulkLabel: '' },
])

/*
 * ★ R5（05 §D6-M3/M4）：手机横屏只放得下 2 条泳道，原实现用
 * `.kds__lanes > .kds__lane:nth-child(n+3) { display: none }` 藏掉第 3 条 ——
 * 若厨师此刻正停留在「已完成」上，旋转后内容凭空消失且**没有出口**，
 * 这是会误伤真实作业的功能缺陷。
 *
 * 修法：**永不隐藏当前激活的档位**。
 *   ① 横屏最多并排 2 条泳道；
 *   ② 若当前激活的档位不在可见的两条里，第 3 位不是空白，而是一个**可点的入口**；
 *      点它 = 把当前档位**并排展开**（显示第 1 条 + 当前档位）。这样当前档位永远
 *      在屏幕上，不需要用户先「跳去别的档位」才看得到 —— 展开后泳道本身就是出口。
 *   ③ 未激活的档位不丢订单：它们仍在 lanes 里，横屏并排显示的就是前两条档位。
 *
 * 不采用 §D6-M4 建议的「自动切到待处理 + Toast」：那会擅自改变用户的工作上下文，
 * 在出菜高峰期把厨师正在盯的档位换掉，代价比多一列更大。
 */
const isLandscapeNarrow = ref(false)
let mqLandscape = null
function syncLandscape() {
  if (typeof window === 'undefined' || !window.matchMedia) return
  mqLandscape = window.matchMedia('(orientation: landscape) and (min-width: 640px) and (max-width: 900px)')
  isLandscapeNarrow.value = mqLandscape.matches
  // 转回竖屏/宽屏后收起展开态，恢复 3 泳道
  if (!isLandscapeNarrow.value) expandedLane.value = ''
}

/** 横屏窄宽时被「并排展开」的档位（'' = 未展开，显示前两条） */
const expandedLane = ref('')

/** 横屏窄宽时并排显示的 2 条泳道 */
const visibleLanes = computed(() => {
  if (!isLandscapeNarrow.value) return lanes.value
  if (expandedLane.value) {
    const first = lanes.value[0]
    const second = lanes.value.find((l) => l.key === expandedLane.value)
    return [first, second].filter(Boolean)
  }
  return lanes.value.slice(0, 2)
})
/** 第 3 位入口：当前激活的档位若不在可见两条里，这里给出永久出口 */
const laneJump = computed(() => {
  if (!isLandscapeNarrow.value) return null
  if (expandedLane.value) return null
  if (lanes.value.slice(0, 2).some((l) => l.key === mobileTab.value)) return null
  return lanes.value.find((l) => l.key === mobileTab.value) || null
})
/** 点出口 = 切到该档位并把它并排展开（保证「看到的」就是「选中的」，且不再需要出口） */
function jumpToLane(key) {
  mobileTab.value = key
  expandedLane.value = key
}

const unfinished = computed(() => active.value.filter((o) => o.status === 'pending' || o.status === 'cooking'))

/* ---------------------------------------------------------------- 载入 */
onMounted(async () => {
  try {
    refundPending.value = readOperation(refundStorage, 'kitchen-refund')
    if (refundPending.value?.refundNo) {
      const plan = await api.refund.query(refundPending.value.refundNo)
      if (!pageActive()) return
      if (!refundState(plan).needsReview && (refundState(plan).confirmed || ['CANCELLED', 'FAILED'].includes(plan.executionPhase))) {
        clearOperation(refundStorage); refundPending.value = null
      } else refundPendingError.value = refundState(plan).needsReview ? '历史渠道待核实，已保留原厨房退款请求，请恢复原计划核对。' : '存在待核对的厨房退款计划，请恢复原计划。'
    } else if (refundPending.value) refundPendingError.value = '存在待核对的厨房退款准备请求，请恢复原计划。'
  } catch { if (!pageActive()) return; refundPendingError.value = '旧厨房退款记录无法读取，请联系管理员核对。' }
  // BUG-c9-01：订单与估清名单各自降级、互不拖累——估清（soldOut 走菜品列表）对
  // 无 dish:view 的后厨账号会被 2003 拒，只应表现为「已估清列暂无」；时钟 /
  // 常亮 / 归档清扫必须无条件初始化（后厨屏挂机依赖），不能被辅助数据拖死
  if (board) {
    await board.initialize()
    if (!pageActive()) return
  } else {
  const [list, so] = await Promise.all([
    api.kitchen.orders().catch(() => []),
    api.kitchen.soldOut().catch(() => []),
  ])
  if (!pageActive()) return
  orders.value = list
  // 后端已出品的行回填划线态（刷新/重进不丢出品进度）
  for (const o of list) {
    const doneIdx = (o.items || []).map((it, i) => (it.done ? i : -1)).filter((i) => i >= 0)
    if (doneIdx.length) struck.value[o.id] = doneIdx
  }
  soldOut.value = so
  }
  ticker = setInterval(() => {
    now.value = Date.now()
    sweepArchive()
  }, 1000)
  requestWakeLock()
  syncLandscape()
  if (typeof window !== 'undefined' && window.matchMedia) {
    mqLandscape = window.matchMedia('(orientation: landscape) and (min-width: 640px) and (max-width: 900px)')
    mqLandscape.addEventListener('change', syncLandscape)
  }
})
onBeforeUnmount(() => {
  clearInterval(ticker)
  board?.stop()
  removeShopGuard()
  releaseWakeLock()
  mqLandscape?.removeEventListener('change', syncLandscape)
  document.removeEventListener('visibilitychange', onVisibility)
})

/** 完成后保留 5 分钟自动归档（§5.3 步骤 5） */
function sweepArchive() {
  const t = Date.now()
  active.value.forEach((o) => {
    if (o.status === 'done' && !o.doneAt && USE_MOCK) o.doneAt = t
    if (o.doneAt && t - o.doneAt > 5 * 60 * 1000) archived.value.push(o.id)
  })
}

/* ------------------------------------------------- Wake Lock 屏幕常亮 */
const wakeLocked = ref(false)
const wakeSupported = ref(typeof navigator !== 'undefined' && 'wakeLock' in navigator)
let sentinel = null

async function requestWakeLock() {
  if (!pageActive() || !wakeSupported.value) return
  try {
    const acquired = await navigator.wakeLock.request('screen')
    if (!pageActive()) { await acquired.release(); return }
    sentinel = acquired
    wakeLocked.value = true
    sentinel.addEventListener('release', () => (wakeLocked.value = false))
  } catch {
    if (!pageActive()) return
    wakeSupported.value = false // 无 https / 电量过低 / 系统拒绝 → 静默降级
  }
}
function releaseWakeLock() {
  try {
    sentinel?.release?.()
  } catch {
    /* 忽略：组件卸载时 sentinel 可能已失效 */
  }
  sentinel = null
  wakeLocked.value = false
}
/** 切回前台要重新申请（浏览器会在页面隐藏时主动释放） */
function onVisibility() {
  if (document.visibilityState === 'visible') {
    if (!wakeLocked.value) requestWakeLock()
    if (pageActive()) board?.refresh().catch(() => {})
  }
}
document.addEventListener('visibilitychange', onVisibility)

/* ---------------------------------------------------------------- 操作 */
/** 断线时入队而不是丢弃：同一 (orderId, action) 禁止重复入队 */
function enqueue(order, action) {
  const key = `${order.id}:${action}`
  if (queue.value.some((q) => q.key === key)) return
  queue.value.push({ key, orderId: order.id, action })
}
const isQueued = (o) => queue.value.some((q) => (q.ticketId || q.orderId) === o.id)
const queueError = (o) => queue.value.find(q => q.ticketId === o.id && ['FAILED', 'BLOCKED_AUTH'].includes(q.state))
const removeShopGuard = shops.registerSwitchGuard(() => queue.value.length ? '原店待同步操作已保留，返回原账号、原门店后继续核对。' : unfinished.value.length ? '原店还有未完成厨房单，确认切换门店？' : true)
async function submitActions(o, actions) {
  try { await board.enqueueActions(o, actions) } catch (error) { if (pageActive()) toast.error(error.message || '操作未保存') }
}
async function retryCommand(commandId) {
  try { await board.retry(commandId) } catch (error) { if (pageActive()) toast.error(error.message) }
}
async function retryQueue(o) {
  const pending = queueError(o); if (pending) await retryCommand(pending.commandId)
}

function accept(o) {
  if (board) return submitActions(o, [{ action: 'ACCEPT_TICKET' }])
  o.status = 'cooking'
  if (offline.value) enqueue(o, 'accept')
  else api.kitchen.accept(o.id)
  toast.success(`${o.tableNo} 已接单`)
}
function bulkAccept() {
  pending.value.slice(0, 5).forEach(accept)
}

// 划菜 = 行级出品落库（POST /admin/kitchen/item/{id}/finish）。
// 整单 finish 是防漏菜闸门：还有未出品行时后端会拒绝，所以必须在这里逐行打进去。
async function strike(o, i) {
  if (board) return submitActions(o, [{ action: 'FINISH_ITEM', itemId: o.items[i]?.id }])
  const list = struck.value[o.id] || []
  if (list.includes(i)) return            // 已出品不可撤销：后端没有行级恢复
  struck.value = { ...struck.value, [o.id]: [...list, i] }   // 乐观划线，失败回滚
  const item = o.items[i]
  if (offline.value || !item || !item.id) {
    if (offline.value) enqueue(o, 'strike')
    return
  }
  try {
    await api.kitchen.finishItem(item.id)
  } catch (e) {
    struck.value = { ...struck.value, [o.id]: (struck.value[o.id] || []).filter((x) => x !== i) }
    toast.error((e && e.msg) || '出品失败，请重试')
  }
}
const struckOf = (o) => board ? o.items.map((item, i) => item.done ? i : -1).filter(i => i >= 0) : struck.value[o.id] || []
const unstruckOf = (o) => o.items.map((it, i) => ({ it, i })).filter(({ i }) => !struckOf(o).includes(i))

const finishTarget = ref(null)
const finishConfirm = ref(false)
const unstruck = computed(() => (finishTarget.value ? unstruckOf(finishTarget.value) : []))

function finish(o) {
  if (o.detailsError) { toast.error('请先重新读取菜品明细'); return }
  // 全部已划 → 直接完成，无确认
  if (!unstruckOf(o).length) {
    markDone(o)
    return
  }
  finishTarget.value = o
  finishConfirm.value = true
}
function markDone(o) {
  if (board) return submitActions(o, [{ action: 'FINISH_TICKET' }])
  o.status = 'done'
  o.doneAt = Date.now()
  if (offline.value) enqueue(o, 'finish')
  else api.kitchen.finish(o.id)
  toast.success(`${o.tableNo} 已出品`)
}
function doFinish() {
  const o = finishTarget.value
  if (board) submitActions(o, [...unstruckOf(o).map(({ it }) => ({ action: 'FINISH_ITEM', itemId: it.id })), { action: 'FINISH_TICKET' }])
  else markDone(o)
  finishConfirm.value = false
  finishTarget.value = null
}
function resume(o) {
  if (board) { toast.info('恢复制作尚未接通，请与前台核对'); return }
  o.status = 'cooking'
  o.doneAt = 0
  toast.info(`${o.tableNo} 已恢复制作`)
}

/* ------------------------------------------------------------ 退菜 */
const refundSheet = ref(false)
const refundConfirm = ref(false)
const refundOrder = ref(null)
const refundPicked = ref([])
const refundReason = ref('')
const canRefund = computed(() => perm.can(PERM.REFUND))
const refundPreparing = ref(false)
const refundPending = ref(null)
const refundPendingError = ref('')
const refundStorage = `kitchen-refund:${perm.user.merchantId || 'demo'}:${perm.user.id}`
const REFUND_REASONS = ['做错了', '顾客不要', '估清了', '重复下单', '其他']

function openRefund(o) {
  if (!canRefund.value || offline.value || refundPending.value || refundPendingError.value) { toast.info('请先恢复连接并处理待核退款计划'); return }
  refundOrder.value = o
  refundPicked.value = []
  refundReason.value = ''
  refundSheet.value = true
}
function toggleRefund(i) {
  refundPicked.value = refundPicked.value.includes(i) ? [] : [i]
}
const refundLabel = computed(() =>
  refundOrder.value
    ? refundOrder.value.items.filter((_, i) => refundPicked.value.includes(i)).map((it) => `${it.name}×${it.qty}`).join('、')
    : '',
)
function nextRefund() {
  if (!refundPicked.value.length) {
    toast.info('请先选择要退的菜品')
    return
  }
  if (!refundReason.value) {
    toast.info('请选择退菜原因')
    return
  }
  refundSheet.value = false
  refundConfirm.value = true
}
async function doRefund() {
  if (!pageActive() || !canRefund.value || refundPreparing.value || offline.value || (refundPendingError.value && !refundPending.value)) return
  refundPreparing.value = true
  try {
    if (!refundPending.value) {
      const item = refundOrder.value.items[refundPicked.value[0]]
      const itemId = item?.id
      if (!itemId) throw new Error('厨房行标识缺失，请刷新后重试')
      refundPending.value = { kind: 'kitchen-refund', version: 3, key: operationKey('kitchen-refund'), itemId: String(itemId), body: { qty: item.qty, reason: refundReason.value } }
      saveOperation(refundStorage, refundPending.value)
    }
    const plan = refundPending.value.refundNo ? await api.refund.query(refundPending.value.refundNo) : await api.kitchen.prepareRefund(refundPending.value)
    if (!pageActive()) return
    // Keep the returned number until the shared page queries the server under the same actor.
    refundPending.value.refundNo = plan.refundNo
    refundPending.value.tableId = String(plan.tableId)
    saveOperation(refundStorage, refundPending.value)
    refundConfirm.value = false
    exitConfirmed = true
    await router.push(`/table/${encodeURIComponent(plan.tableId)}/refund?refundNo=${encodeURIComponent(plan.refundNo)}`)
  } catch (error) {
    if (!pageActive()) return
    refundPendingError.value = `${error.message}。计划准备结果待核对，未执行退菜；请使用原请求恢复。`
    toast.error(refundPendingError.value)
  } finally { if (pageActive()) refundPreparing.value = false }
}

/* ------------------------------------------------------------ 取消票（K09） */
/**
 * 看板卫生工具（W-OBS-03）：仅待接单卡出现「取消」，走独立权限 kitchen:cancel。
 * 硬校验只有后端 status=0 一条；这里弹窗承担软护栏——票上下文 + 同订单未取消票数
 * +「该订单已支付」警示（推单只在支付成功后发生，板上票必已付；不硬禁，
 * 测试单可能就是付了小额的真订单）。
 */
const canCancel = computed(() => perm.can(PERM.KDS_CANCEL))
const cancelSheet = ref(false)
const cancelOrder = ref(null)
const cancelReason = ref(0)
const cancelRemark = ref('')
const CANCEL_REASONS = [
  { v: 1, label: '重复推票' },
  { v: 2, label: '测试·联调单' },
  { v: 3, label: '其他' },
]

/** 同 order_id 在板上除自身外的未取消票数（板上只有 0/1/2 态票，全都不是已取消） */
function siblingCount(o) {
  const key = (x) => x.orderId ?? x.orderNo
  return orders.value.filter((x) => x.id !== o.id && key(x) === key(o)).length
}

function openCancel(o) {
  if (offline.value) {
    toast.info('断线期间不能取消票，恢复连接后再试')
    return
  }
  cancelOrder.value = o
  cancelReason.value = 0
  cancelRemark.value = ''
  cancelSheet.value = true
}

const cancelRemarkInvalid = computed(
  () => cancelReason.value === 3 && !cancelRemark.value.trim(),
)
const cancelReady = computed(() => cancelReason.value > 0 && !cancelRemarkInvalid.value)

async function doCancel() {
  const o = cancelOrder.value
  if (!cancelReady.value) return
  try {
    await api.kitchen.cancel(o.id, cancelReason.value, cancelRemark.value.trim())
    if (!pageActive()) return
    if (board) await board.refresh()
    else orders.value = orders.value.filter((x) => x.id !== o.id)
    if (!pageActive()) return
    cancelSheet.value = false
    cancelOrder.value = null
    toast.success(`${o.tableNo || '票'} 已取消 · 已留操作日志`)
  } catch (e) {
    if (!pageActive()) return
    // 后端拒绝（制作中/已取消/无权限）时 msg 直接给用户看，弹窗保留供重选
    toast.error((e && e.msg) || '取消失败，请重试')
  }
}

/* ------------------------------------------------------------ 估清 */
const soldOutSheet = ref(false)
const estimateConfirm = ref(false)
const soldOutQuery = ref('')
const estimateSource = ref([])
const estimatePicked = ref([])

const estimateList = computed(() => {
  const q = soldOutQuery.value.trim()
  return estimateSource.value.filter((d) => !q || d.name.includes(q))
})

async function openEstimate() {
  soldOutSheet.value = true
  await candidates.run(async options => {
    estimateSource.value = []; estimatePicked.value = []; soldOutQuery.value = ''
    const dishes = await api.dish.list(options)
    options.checkActive()
    if (!pageActive()) return
    estimateSource.value = dishes.map((d) => ({ id: d.id, name: d.name, on: soldOut.value.includes(d.name) }))
  })
}
function toggleEstimate(d) {
  const at = estimatePicked.value.findIndex((x) => x.id === d.id)
  at >= 0 ? estimatePicked.value.splice(at, 1) : estimatePicked.value.push(d)
}
function doEstimate() {
  estimatePicked.value.forEach((d) => {
    if (!soldOut.value.includes(d.name)) soldOut.value.push(d.name)
  })
  soldOutSheet.value = false
  estimateConfirm.value = false
  toast.success(`已估清 ${soldOut.value.length} 道菜 · 可随时恢复`)
}
function restoreAll() {
  soldOut.value = []
  toast.success('已全部恢复在售')
}

/* -------------------------------------------------------- 断线 / 重连 */
function toggleOffline() {
  if (offline.value) {
    reconnecting.value = true
    setTimeout(() => {
      const n = queue.value.length
      queue.value = []
      offline.value = false
      reconnecting.value = false
      toast.success(n ? `连接已恢复 · ${n} 项操作已同步` : '连接已恢复')
    }, 900)
    return
  }
  offline.value = true
  offlineSince.value = Date.now()
}
const offlineText = computed(() => {
  if (!offline.value) return ''
  const s = Math.floor((now.value - offlineSince.value) / 1000)
  return s > 60 ? `已离线 ${Math.floor(s / 60)} 分钟，操作将在恢复后同步` : '连接已断开 · 正在重连…'
})

/* ------------------------------------- 退出 KDS：有未完成订单必须兜住 */
const exitOpen = ref(false)
const exitTo = ref('')
// 确认离开的一次性放行：confirmExit 的 router.push 会再次触发本守卫，
// 没有这个标记就是死循环 —— 弹窗关了又开，UI 内永远离不开本页
let exitConfirmed = false
onBeforeRouteLeave((to) => {
  if (exitConfirmed || !unfinished.value.length) return true
  exitTo.value = to.fullPath
  exitOpen.value = true
  return false // 不放任后厨带着未出品的单离开
})
function confirmExit() {
  exitConfirmed = true
  exitOpen.value = false
  router.push(exitTo.value)
}

/* ------------------------------------------------------------ 全屏 */
const fullscreen = ref(false)
function toggleFullscreen() {
  if (document.fullscreenElement) {
    document.exitFullscreen?.()
    fullscreen.value = false
  } else {
    document.documentElement.requestFullscreen?.().then(() => (fullscreen.value = true)).catch(() => {})
  }
}

const clock = computed(() => {
  const d = new Date(now.value)
  const p = (v) => String(v).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
})
</script>

<template>
  <div class="kds">
    <!-- A 顶部工具条 -->
    <header class="kds__bar">
      <div class="kds__bar-left">
        <span class="kds__shop">{{ shops.label }} · 后厨</span>
        <span class="kds__clock num">{{ clock }}</span>
        <span class="kds__pending"><UiBadge :value="pending.length" /> 待接单</span>
      </div>

      <!-- 平板 / 桌面：渠道 chips 放工具条中部 -->
      <div v-if="!isMobile" class="kds__bar-mid">
        <UiChip v-for="c in CHANNELS" :key="c" :selected="channel === c" @click="channel = c">{{ c }}</UiChip>
      </div>

      <div class="kds__bar-right">
        <button type="button" class="kds__tool ui-focusable" :aria-pressed="fullscreen" title="全屏" @click="toggleFullscreen">
          <Expand />
        </button>
        <button
          type="button"
          class="kds__tool ui-focusable"
          :aria-pressed="!ui.kdsLight"
          title="深色 / 浅色"
          @click="ui.toggleKdsTheme()"
        >
          <Minus />
        </button>
        <button v-if="USE_MOCK" type="button" class="kds__tool ui-focusable" :aria-pressed="offline" title="模拟断线" @click="toggleOffline">
          <WifiOff />
        </button>
        <AvatarMenu />
        <button type="button" class="kds__tool ui-focusable" title="退出 KDS" @click="router.push(perm.home)">
          <X />
        </button>
      </div>
    </header>

    <p v-if="board" class="kds__scope-note">当前门店：{{ shops.label }} · 当前会话人数随读取更新。最近读取 {{ board.lastSync.value ? new Date(board.lastSync.value).toLocaleTimeString('zh-CN') : '尚未取得' }} <UiButton variant="ghost" @click="board.refresh().catch(() => {})">刷新厨房单</UiButton></p>
    <p v-if="board?.error.value" class="kds__scope-note" role="alert">{{ board.error.value }}</p>
    <p v-if="board?.loading.value && !orders.length" class="kds__scope-note" role="status">正在读取厨房单…</p>
    <section v-if="board && queue.length" class="kds__scope-note" aria-label="待同步操作">
      {{ queue.length }} 项原操作待核对与同步
      <p v-for="command in queue.filter(q => ['FAILED', 'BLOCKED_AUTH'].includes(q.state))" :key="command.commandId" role="alert">
        厨房单 {{ command.ticketId }} · {{ command.lastError }}
        <UiButton variant="ghost" @click="retryCommand(command.commandId)">核对并重试</UiButton>
      </p>
    </section>

    <!-- B 断线横幅：断线期间**不禁用任何按钮**，操作照常入队 -->
    <section v-if="board && (offline || reconnecting)" class="kds__scope-note" role="status">
      实时推送中断（每 30 秒轮询更新），原操作会通过网络核对与同步。
    </section>
    <OfflineBanner v-if="!board" :show="offline || reconnecting" :variant="reconnecting ? 'reconnecting' : 'offline'">
      {{ reconnecting ? '正在重连…' : offlineText }}
    </OfflineBanner>

    <section v-if="refundPendingError" class="kds__refund-pending" role="alert">
      <p>{{ refundPendingError }}</p>
      <UiButton v-if="canRefund && refundPending" variant="secondary" :loading="refundPreparing" @click="doRefund">恢复原退款计划</UiButton>
    </section>
    <!-- C 手机：渠道 chips + 三档切换（手机不做三泳道，390 宽每列只剩 118px） -->
    <div v-if="isMobile" class="kds__filters">
      <UiChip v-for="c in CHANNELS" :key="c" :selected="channel === c" @click="channel = c">{{ c }}</UiChip>
    </div>
    <div v-if="isMobile" class="kds__tabs">
      <button
        v-for="t in MOBILE_TABS"
        :key="t.key"
        type="button"
        class="kds__tab"
        :class="{ 'is-active': mobileTab === t.key }"
        @click="mobileTab = t.key"
      >
        {{ t.label }}
        <span class="kds__tab-n num">{{ { pending: pending.length, cooking: cooking.length, done: done.length }[t.key] }}</span>
      </button>
    </div>

    <div class="kds__body">
      <!-- D 订单区 -->
      <div class="kds__lanes">
        <!-- 手机：单列全宽 -->
        <template v-if="isMobile">
          <div class="kds__lane kds__lane--single">
            <UiEmpty v-if="!mobileRows.length && !board?.loading.value && !board?.error.value" title="这一档没有订单" description="当前渠道暂无待处理订单" />
            <KdsOrderCard
              v-for="o in mobileRows"
              :key="o.id"
              :order="o"
              :mins="waitedMin(o)"
              :struck="struckOf(o)"
              :queued="isQueued(o)"
              :show-cancel="canCancel && !offline"
              :sync-error="queueError(o)?.lastError"
              :allow-resume="USE_MOCK"
              @retry="retryQueue(o)"
              :show-refund="canRefund && !offline"
              @accept="accept(o)"
              @finish="finish(o)"
              @resume="resume(o)"
              @refund="openRefund(o)"
              @cancel="openCancel(o)"
              @strike="strike(o, $event)"
            />
          </div>
        </template>

        <!-- 平板 / 桌面：3 条泳道（每列独立滚动）；手机横屏只显示 2 条 + 出口条 -->
        <template v-else>
          <section v-for="lane in visibleLanes" :key="lane.key" class="kds__lane">
            <header class="kds__lane-head">
              <span class="kds__lane-title">{{ lane.title }}</span>
              <UiBadge :value="lane.rows.length" :muted="!lane.rows.length" />
              <button v-if="lane.bulk && lane.rows.length" type="button" class="kds__bulk ui-focusable" @click="lane.bulk()">
                {{ lane.bulkLabel }}
              </button>
            </header>
            <div class="kds__lane-scroll">
              <p v-if="!lane.rows.length && !board?.loading.value && !board?.error.value" class="kds__lane-empty">暂无</p>
              <KdsOrderCard
                v-for="o in lane.rows"
                :key="o.id"
                :order="o"
                :mins="waitedMin(o)"
                :struck="struckOf(o)"
                :queued="isQueued(o)"
                :show-cancel="canCancel && !offline"
              :sync-error="queueError(o)?.lastError"
              :allow-resume="USE_MOCK"
              @retry="retryQueue(o)"
                :show-refund="canRefund && !offline"
                @accept="accept(o)"
                @finish="finish(o)"
                @resume="resume(o)"
                @refund="openRefund(o)"
                @cancel="openCancel(o)"
                @strike="strike(o, $event)"
              />
            </div>
          </section>

          <!--
            ★ R5：横屏窄宽时第 3 条泳道放不下，但**绝不能藏掉用户当前所在的档位**。
            这里把第 3 位变成一个可点入口：点它即把当前档位**并排展开**（显示第 1 条 +
            当前档位），当前档位因此始终在屏幕上，且不需要任何「先跳走」的动作。
          -->
          <button
            v-if="laneJump"
            type="button"
            class="kds__lane kds__lane--jump ui-focusable"
            @click="jumpToLane(laneJump.key)"
          >
            <span class="kds__lane-jump-label">{{ laneJump.title }}</span>
            <span class="kds__lane-jump-n num">{{ laneJump.rows.length }}</span>
            <span class="kds__lane-jump-cta">当前所在档位 · 点此并排展开 ›</span>
          </button>
        </template>
      </div>

      <!-- E 已估清：桌面常驻右列，其余断点折叠成 chip -->
      <aside v-if="isDesktop && USE_MOCK" class="kds__soldout">
        <header class="kds__soldout-head">
          <span>已估清 {{ soldOut.length }}</span>
          <UiButton variant="ghost" size="sm" @click="restoreAll">全部恢复</UiButton>
        </header>
        <ul class="kds__soldout-list">
          <li v-for="d in soldOut" :key="d">{{ d }}</li>
          <li v-if="!soldOut.length" class="kds__lane-empty">暂无</li>
        </ul>
        <UiButton variant="secondary" size="sm" block @click="openEstimate">一键估清</UiButton>
      </aside>
    </div>

    <div v-if="!isDesktop && USE_MOCK" class="kds__soldout-chip">
      <UiChip @click="openEstimate">已估清 {{ soldOut.length }}</UiChip>
    </div>

    <!-- 完成出品：有未划菜品才确认（**不是 danger**，完成不是破坏性操作） -->
    <ConfirmSheet
      v-model="finishConfirm"
      title="还有菜品未划完"
      confirm-text="确认完成"
      cancel-text="回去划菜"
      @confirm="doFinish"
      @cancel="finishConfirm = false"
    >
      <ul class="kds__plain">
        <li v-for="u in unstruck" :key="u.i">{{ u.it.name }} ×{{ u.it.qty }}</li>
      </ul>
    </ConfirmSheet>

    <!-- 退菜 Sheet：勾选菜品（行 48）+ 必选原因 chips -->
    <UiDrawer v-model="refundSheet" :title="`退菜 · ${refundOrder?.tableNo || ''}`" placement="bottom">
      <p class="kds__label">选择本次要退的一行菜品；其他行完成本计划后再处理</p>
      <ul class="kds__pick">
        <li v-for="(it, i) in refundOrder?.items || []" :key="i">
          <button
            type="button"
            class="kds__pick-row ui-focusable"
            :class="{ 'is-on': refundPicked.includes(i) }"
            @click="toggleRefund(i)"
          >
            <span class="kds__pick-box" aria-hidden="true"><Check v-if="refundPicked.includes(i)" /></span>
            <span class="kds__pick-name">{{ it.name }}</span>
            <span class="kds__pick-qty num">×{{ it.qty }}</span>
          </button>
        </li>
      </ul>

      <p class="kds__label">退菜原因（必选）</p>
      <div class="kds__chips">
        <UiChip v-for="r in REFUND_REASONS" :key="r" :selected="refundReason === r" @click="refundReason = r">
          {{ r }}
        </UiChip>
      </div>

      <template #footer>
        <UiButton block variant="danger" size="md" @click="nextRefund">下一步</UiButton>
      </template>
    </UiDrawer>

    <!-- 退菜二次确认（danger，复述菜名与数量） -->
    <ConfirmSheet
      v-model="refundConfirm"
      :title="`确认退菜 ${refundLabel}？`"
      confirm-text="准备退款计划"
      :loading="refundPreparing"
      consequence="先准备固定计划，再进入统一退款页核对。退款完成后才更新真实退菜状态。"
      @confirm="doRefund"
      @cancel="refundConfirm = false"
    >
      原因：{{ refundReason }}
    </ConfirmSheet>

    <!-- 取消票 Sheet（K09）：上下文软护栏 + 原因必选 + 「其他」备注必填；不可逆 → danger -->
    <UiDrawer v-model="cancelSheet" title="取消厨房票" placement="bottom">
      <p v-if="cancelOrder" class="kds__label">确认要取消的票</p>
      <ul v-if="cancelOrder" class="kds__cancel-ctx">
        <li><span>桌号</span><b>{{ cancelOrder.tableNo || '—' }}</b></li>
        <li><span>厨房单号</span><b class="num">{{ cancelOrder.kitchenNo || cancelOrder.id }}</b></li>
        <li><span>订单号</span><b class="num">{{ cancelOrder.orderNo || '—' }}</b></li>
        <li>
          <span>同订单未取消票数</span>
          <b>{{ siblingCount(cancelOrder) }}</b>
        </li>
      </ul>
      <p v-if="cancelOrder && siblingCount(cancelOrder) === 0" class="kds__cancel-warn">
        ⚠ 该订单已支付，且这是它最后一张未取消票——取消后厨房不再出品且不可恢复。
        请确认这是一张不该做的票（如测试单），正常出品请返回关闭本弹窗。
      </p>
      <p v-else-if="cancelOrder" class="kds__cancel-hint">
        本订单还有 {{ siblingCount(cancelOrder) }} 张未取消票，请确认取消的是多余的那张。
      </p>

      <p class="kds__label">取消原因（必选）</p>
      <div class="kds__chips">
        <UiChip
          v-for="r in CANCEL_REASONS"
          :key="r.v"
          :selected="cancelReason === r.v"
          @click="cancelReason = r.v"
        >
          {{ r.label }}
        </UiChip>
      </div>

      <template v-if="cancelReason === 3">
        <p class="kds__label">备注（必填，≤200 字）</p>
        <textarea
          v-model="cancelRemark"
          class="kds__cancel-remark"
          rows="2"
          maxlength="200"
          placeholder="说明这张票为什么不该做"
        />
      </template>

      <template #footer>
        <UiButton block variant="danger" size="md" :disabled="!cancelReady" @click="doCancel">
          确认取消此票（不可恢复）
        </UiButton>
      </template>
    </UiDrawer>

    <!-- 一键估清：同屏展示已估清列表 + 「全部恢复在售」（第二天忘了恢复 = 少卖一天） -->
    <UiDrawer v-model="soldOutSheet" title="一键估清" placement="bottom" @update:model-value="value => { if (!value) candidates.cancel() }">
      <CandidateLoadStatus :state="candidates.state.value" @continue="candidates.continueLoad" @cancel="candidates.cancel" />
      <SearchInput v-model="soldOutQuery" placeholder="搜索菜品" />

      <p class="kds__label">当前已估清（{{ soldOut.length }}）</p>
      <div class="kds__chips">
        <UiTag v-for="d in soldOut" :key="d" tone="sold_out" size="sm">{{ d }}</UiTag>
        <UiButton v-if="soldOut.length" variant="ghost" size="sm" @click="restoreAll">全部恢复在售</UiButton>
      </div>

      <p class="kds__label">加入估清</p>
      <ul class="kds__pick">
        <li v-for="d in estimateList" :key="d.id">
          <button
            type="button"
            class="kds__pick-row ui-focusable"
            :class="{ 'is-on': estimatePicked.some((x) => x.id === d.id) }"
            @click="toggleEstimate(d)"
          >
            <span class="kds__pick-box" aria-hidden="true">
              <Check v-if="estimatePicked.some((x) => x.id === d.id)" />
            </span>
            <span class="kds__pick-name">{{ d.name }}</span>
            <UiTag v-if="d.on" tone="sold_out" size="sm">已估清</UiTag>
          </button>
        </li>
      </ul>

      <template #footer>
        <UiButton
          block
          variant="danger"
          size="md"
          :disabled="!estimatePicked.length"
          @click="estimateConfirm = true"
        >
          确认估清 {{ estimatePicked.length }} 道菜
        </UiButton>
      </template>
    </UiDrawer>

    <ConfirmSheet
      v-model="estimateConfirm"
      :title="`确认估清 ${estimatePicked.length} 道菜？`"
      confirm-text="确认估清"
      consequence="C 端将不再展示这些菜品，可随时恢复。"
      @confirm="doEstimate"
      @cancel="estimateConfirm = false"
    >
      {{ estimatePicked.map((d) => d.name).join('、') }}
    </ConfirmSheet>

    <!-- 退出 KDS：列出未完成桌号 + 确认升级为 danger -->
    <UiModal v-model="exitOpen" title="还有订单未完成" destructive>
      <p class="kds__exit-text">以下桌台尚未出品，离开后订单仍会留在后厨队列：</p>
      <ul class="kds__exit-list">
        <li v-for="o in unfinished" :key="o.id">
          <b>{{ o.tableNo }}</b>
          {{ o.status === 'pending' ? '待接单' : '制作中' }} · 已等待 {{ waitedMin(o) }} 分钟
        </li>
      </ul>
      <template #footer>
        <UiButton variant="secondary" size="md" @click="exitOpen = false">继续留在后厨</UiButton>
        <UiButton variant="danger" size="md" @click="confirmExit">确认离开</UiButton>
      </template>
    </UiModal>
  </div>
</template>

<style scoped>
.kds__refund-pending { margin:16px; padding:16px; border:1px solid var(--warning-border); border-radius:var(--r-md); color:var(--warning-text); background:var(--warning-bg); }
/*
 * ★ R5（05 §D6-M2）：KDS **不走 AppShell**（AppShell 在 kds 时直接 <slot/>，
 * 不套 MobileLayout），所以安全区必须本页自己写。
 * 全面屏手机**横屏**时刘海会吃掉左右内容 —— 只写上下不写左右是最容易漏的一处。
 *
 * 左右安全区写在**各内容块**上而不是 .kds 上：这样顶部工具条的 sticky + 下边框
 * 仍然通栏（视觉完整），而订单卡 / 筛选条不会被刘海吃掉。
 * 后厨角色（perm.isKdsOnly）在平板 / 桌面同样全屏 KDS，同样吃这条。
 */
.kds {
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  /* 底部：不需要预留 56px Tab（KDS 不渲染 Tab，§D6-M5），但要留 safe-b */
  padding-bottom: calc(16px + var(--sab));
  background: var(--page-bg);
  color: var(--n-800);
}

/* ---------- A 顶部工具条 ---------- */
.kds__bar {
  position: sticky;
  top: 0;
  z-index: var(--z-sticky-top);
  display: flex;
  align-items: center;
  gap: 12px;
  min-height: 48px;
  /* 顶部刘海：standalone 下 --sat 可能非 0，工具条不能被状态栏压住。
     200% 字号时用 min-height 而不是 height（§D9-1） */
  padding-top: var(--sat);
  /* 左右安全区落在内容上（横屏刘海），底边框仍通栏 */
  padding-right: max(12px, var(--sar));
  padding-left: max(12px, var(--sal));
  background: var(--page-bg);
  border-bottom: 1px solid var(--border);
}
@media (min-width: 769px) {
  .kds__bar {
    min-height: 56px;
    padding-right: max(16px, var(--sar));
    padding-left: max(16px, var(--sal));
  }
  /* 平板 / 桌面内容块同样吃左右安全区（全面屏 iPad 横屏刘海 + home indicator） */
  .kds__filters {
    padding-right: max(16px, var(--sar));
    padding-left: max(16px, var(--sal));
  }
  .kds__body {
    padding-right: max(16px, var(--sar));
    padding-left: max(16px, var(--sal));
  }
  .kds__soldout-chip {
    padding-right: max(16px, var(--sar));
    padding-left: max(16px, var(--sal));
  }
}
.kds__bar-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.kds__shop {
  font-size: var(--fs-title-card);
  font-weight: 700;
  color: var(--n-900);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.kds__clock {
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.kds__pending {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.kds__bar-mid {
  display: flex;
  gap: 8px;
  margin: 0 auto;
}
.kds__bar-right {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
}
.kds__tool {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--n-700);
  cursor: pointer;
}
.kds__tool:active {
  background: var(--ui-active-bg);
}
.kds__tool[aria-pressed='true'] {
  color: var(--brand-500);
}
.kds__tool :deep(svg) {
  width: 20px;
  height: 20px;
}

/* ---------- C 筛选 ---------- */
.kds__filters {
  display: flex;
  gap: 8px;
  padding: 10px max(12px, var(--sal)) 10px max(12px, var(--sal));
  overflow-x: auto;
  scrollbar-width: none;
}
.kds__filters::-webkit-scrollbar {
  display: none;
}
.kds__tabs {
  display: flex;
  gap: 8px;
  padding: 0 max(12px, var(--sar)) 10px max(12px, var(--sal));
}
.kds__tab {
  flex: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  /* min-height 而非 height：200% 字号时档位名撑得开（§D6-M6） */
  min-height: 40px;
  border: 1px solid var(--border);
  border-radius: var(--r-pill);
  background: var(--card-bg);
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  font-weight: 600;
  cursor: pointer;
}
.kds__tab.is-active {
  background: var(--brand-500);
  border-color: var(--brand-500);
  color: var(--n-950);
}
.kds__tab-n {
  font-size: var(--fs-caption);
  font-weight: 700;
}

/* ---------- D 泳道 ---------- */
.kds__body {
  flex: 1;
  display: flex;
  gap: 12px;
  padding: 0 max(12px, var(--sar)) 12px max(12px, var(--sal));
  min-height: 0;
}
.kds__lanes {
  flex: 1;
  display: flex;
  gap: 12px;
  min-width: 0;
  min-height: 0;
}
.kds__lane {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}
.kds__lane--single {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
/*
 * ★ 唯一例外断点（§0.1.3）：手机横屏只放得下 2 条泳道。
 * ❌ 原实现是 `.kds__lanes > .kds__lane:nth-child(n+3){display:none}` ——
 *    它把**当前激活的档位**一起藏掉，内容凭空消失且没有出口（§D6-M3）。
 * ✅ 现在第 3 条由模板渲染成 `.kds__lane--jump`「切到 X」出口条（见 script 的 laneJump），
 *    CSS 侧只负责让它看起来像一条泳道。**这里不再有任何 display:none 藏泳道。**
 */
.kds__lane--jump {
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 96px;
  padding: 12px;
  border: 1px dashed var(--border-strong);
  border-radius: var(--r-md);
  background: transparent;
  color: var(--n-700);
  text-align: center;
  cursor: pointer;
}
.kds__lane--jump:active {
  background: var(--ui-active-bg);
}
.kds__lane-jump-label {
  font-size: var(--fs-title-card);
  font-weight: 700;
  color: var(--n-900);
}
.kds__lane-jump-n {
  font-size: var(--fs-display-sm);
  font-weight: 700;
  color: var(--brand-500);
}
.kds__lane-jump-cta {
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.kds__lane-head {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 44px;
  padding: 0 4px;
  position: sticky;
  top: 0;
  z-index: var(--z-sticky-sub);
  background: var(--page-bg);
}
.kds__lane-title {
  font-size: var(--fs-title-card);
  font-weight: 700;
  color: var(--n-900);
}
.kds__bulk {
  margin-left: auto;
  height: 32px;
  padding: 0 8px;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--brand-700);
  font-size: var(--fs-label);
  font-weight: 600;
  cursor: pointer;
}
.kds__bulk:active {
  background: var(--ui-active-bg);
}
.kds__lane-scroll {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow-y: auto;
  padding-bottom: 24px;
}
.kds__lane-empty {
  margin: 0;
  padding: 24px 8px;
  color: var(--n-600);
  font-size: var(--fs-caption);
  text-align: center;
}

/* ---------- E 已估清 ---------- */
.kds__soldout {
  width: 260px;
  flex: none;
  align-self: flex-start;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.kds__soldout-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: var(--fs-title-card);
  font-weight: 700;
  color: var(--n-900);
}
.kds__soldout-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.kds__soldout-chip {
  padding: 0 max(12px, var(--sar)) 12px max(12px, var(--sal));
}

/* ---------- Sheet 内部 ---------- */
.kds__label {
  margin: 12px 0 8px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.kds__pick {
  list-style: none;
  margin: 0;
  padding: 0;
}
.kds__pick-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 48px;
  padding: 0 4px;
  border: 0;
  border-bottom: 1px solid var(--divider);
  background: transparent;
  color: var(--n-800);
  font-size: var(--fs-body);
  text-align: left;
  cursor: pointer;
}
.kds__pick-row:active {
  background: var(--ui-active-bg);
}
.kds__pick-box {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  flex: none;
  border: 1.5px solid var(--border-strong);
  border-radius: var(--r-xs);
  color: var(--n-0);
}
.kds__pick-row.is-on .kds__pick-box {
  background: var(--brand-600);
  border-color: var(--brand-600);
}
.kds__pick-box :deep(svg) {
  width: 14px;
  height: 14px;
}
.kds__pick-name {
  flex: 1;
}
.kds__pick-qty {
  font-weight: 700;
}
.kds__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.kds__plain {
  margin: 0;
  padding-left: 18px;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}

/* ---------- 取消票（K09） ---------- */
.kds__cancel-ctx {
  list-style: none;
  margin: 0 0 4px;
  padding: 8px 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.kds__cancel-ctx li {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  min-height: 28px;
  align-items: center;
}
.kds__cancel-ctx b {
  color: var(--n-900);
  font-weight: 700;
}
.kds__cancel-warn,
.kds__cancel-hint {
  margin: 8px 0 0;
  padding: 8px 10px;
  border-left: 3px solid var(--warning);
  border-radius: var(--r-sm);
  background: var(--warning-bg);
  color: var(--warning-text);
  font-size: var(--kds-note, var(--fs-caption));
  font-weight: 600;
}
.kds__cancel-remark {
  width: 100%;
  min-height: 56px;
  padding: 8px 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  color: var(--n-900);
  font-size: var(--fs-body-sm);
  resize: vertical;
}

/* ---------- 退出确认 ---------- */
.kds__exit-text {
  margin: 0 0 8px;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}
.kds__exit-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
.kds__exit-list b {
  font-size: var(--fs-title-card);
}
</style>
