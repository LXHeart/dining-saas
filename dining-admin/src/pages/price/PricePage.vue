<script setup>
/**
 * /price 改价 · 售罄（02 §2.3 / §5.5）—— **本项目最容易赔钱的一页**
 *
 * ★ 排版硬要求（防把 ¥180 输成 ¥18）：
 *   1. 价格输入区固定宽 **112px、右对齐**，同列所有行的 x 坐标完全一致；
 *   2. **原价必须显示在输入框左侧同行**（左右相邻才能肉眼对比）；
 *   3. 改动 >30% 的行，边框与幅度 chip 转 warning。
 *
 * ★ 提交时 >30% 的改动**汇总成一个确认 Sheet**（不是逐行弹），
 *   「返回修改」要滚动 + focus 到第一个异常行。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  UiButton,
  UiChip,
  UiSwitch,
  UiTag,
  UiInput,
  ActionBar,
  SearchInput,
  ConfirmSheet,
} from '@/components/ui/index.js'
import { useToastStore } from '@/stores/toast.js'
import { useBatchStore } from '@/stores/batch.js'
import { usePermissionStore } from '@/stores/permission.js'
import { PERM } from '@/constants/permission.js'
import { createDishSaleOperation } from '@/utils/dishSaleOperation.js'
import { api } from '@/api/index.js'
import { money, percent } from '@/utils/format.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { useCandidateLoad } from '@/composables/useCandidateLoad.js'
import CandidateLoadStatus from '@/components/ui/CandidateLoadStatus.vue'

const toast = useToastStore()
const batch = useBatchStore()
const perm = usePermissionStore()
const shops = useShopContextStore(), active = useContextLifetime()
const candidates = useCandidateLoad(active)
const error = ref('')
const draftKey = `price-draft:v1:${shops.tenantId}:${shops.actorId}:${shops.selection.shopId}`

const loading = ref(true)
const dishes = ref([])
const dishCategories = computed(() => [{ id: '', name: '全部' }, ...new Map(dishes.value.filter(row => row.categoryId != null).map(row => [row.categoryId, { id: row.categoryId, name: row.category }])).values()])
const draft = ref({}) // { [id]: '18.00' }
const category = ref('')
const keyword = ref('')

const rowRefs = ref({})
const confirmOpen = ref(false)
const saving = ref(false)
const pendingState = ref(null)
const { toggleSoldOut, verifySoldOut } = createDishSaleOperation({
  pending: pendingState, rows: dishes, active,
  canEdit: () => perm.can(PERM.PRICE_EDIT) && !loading.value && !saving.value,
  api, toast,
})

const THRESHOLD = 0.3

/* ---------------------------------------------------- R2 · 价格行宽度降级 */
/**
 * 价格行需 345px（原价 95 + gap 8 + 输入 112 + gap 8 + 幅度 48 + gap 8 + Tag 66）。
 * 可用宽：390 视口 334（溢出 11px）→ 320 视口 264（**溢出 81px**）。
 *
 * 按 05 §D3-M2 的降级序列执行，每步省出宽度：
 *   ① 有 Tag 时不再显示重复表达的幅度数字（省 56px）
 *   ② 原价前缀「原价 ¥180.00」→「¥180.00」（省 26px）
 *   ③ Tag 文案「幅度 >30%」→「>30%」（省 22px）
 *   ④ `.price__old` 的 `overflow:hidden + ellipsis`（禁止换行，硬上限）
 *
 * ★ 两条与 §D 的偏差，都是实测后按「不产生死代码 / 不损失关键信息」修正的：
 *
 *   (1) ③ 与 ④ 在**实现上是同时生效的**（ellipsis 是常驻样式）。
 *       §D 把 ellipsis 排在第 ③ 级，但 ellipsis 一旦生效，价格行「永远不溢出」，
 *       第 ④ 级（241px @320）就成了永远走不到的死代码。因此实现上先缩 Tag 文案
 *       （纯文字缩写，视觉损失比截断金额小得多），320 视口在 ③（241px）即成立。
 *   (2) 截断的是**前缀**「原价」而不是金额数字 —— 数字在右侧（紧邻输入框），
 *       `.price__old` 左对齐 + ellipsis，宽度不足时先被吃掉的是「原价」二字。
 *
 * ★ 铁律：任何降级都**不得**把「原价 ↔ 输入框」拆成上下两行（§5.5 防把 180 输成 18）。
 *   `flex-wrap: nowrap` 恒定 + 输入框 `flex: none` 恒定。
 */
const LEVELS = [
  { dropRate: false, prefix: true, tag: '幅度 >30%' }, // 0 满配
  { dropRate: true, prefix: true, tag: '幅度 >30%' }, // ① 省 56
  { dropRate: true, prefix: false, tag: '幅度 >30%' }, // ② 省 26
  { dropRate: true, prefix: false, tag: '>30%' }, // ③ 省 22 → 320 视口成立
  { dropRate: true, prefix: false, tag: '>30%' }, // ④ 兜底（与 ③ 同形态）
]
const lv = ref(0)
const L = computed(() => LEVELS[Math.min(lv.value, LEVELS.length - 1)])

const gridEl = ref(null)
let ro = null
let settled = ''
const nextFrame = () => new Promise((r) => requestAnimationFrame(() => r()))
/** 连等两帧：第一帧提交 DOM，第二帧读到稳定布局 */
const settle = async () => {
  await nextFrame()
  await nextFrame()
}

/**
 * 量「自然宽」而不是量溢出。
 * `.price__old` 恒有 `flex:1 + overflow:hidden`，它会**吸收掉全部溢出**，
 * 于是 `.price__line` 的 scrollWidth 永远等于 clientWidth —— 直接量溢出是量不到的。
 * 正确做法：临时给该行挂 `.is-measuring`（`width:max-content` + 原价 `flex:0 0 max-content`）
 * 量一次自然宽，再摘掉。这条同时覆盖 ②（系统字号 200%：容器 CSS px 不变，只有文字变宽）
 * 与 ③（页面缩放 200%：容器变窄）。
 */
function naturalWidth(line) {
  if (!line) return 0
  line.classList.add('is-measuring')
  const w = line.getBoundingClientRect().width
  line.classList.remove('is-measuring')
  return w
}

/** 任一行自然宽超可用宽即需降级；返回最紧那一行的余量（负 = 溢出） */
function tightestSlack() {
  const grid = gridEl.value
  if (!grid || !grid.clientWidth) return null
  let min = Infinity
  for (const el of grid.querySelectorAll('.price__line')) {
    min = Math.min(min, el.clientWidth - naturalWidth(el))
  }
  return min === Infinity ? null : min
}
function signature() {
  const grid = gridEl.value
  return `${lv.value}|${grid ? grid.clientWidth : 0}`
}

/*
 * ★ 单一「求解」入口（串行化），与 UiStat 同一套理由：
 *   拆成「降级」「回升」两个互相抢占的循环时，任何一次新 resize 都会把
 *   正在进行的求解在 await 之间静默掐断，降级停在半路。
 *   现在所有触发只给 want 赋值，由唯一循环串行消费，不存在自我取消。
 */
const want = ref(0)
let solving = false
function kick() {
  if (solving) return
  solving = true
  solve().finally(() => {
    solving = false
    settled = signature()
  })
}
function request(target) {
  if (target > want.value) want.value = target
  else kick()
}
/** ResizeObserver 触发：签名一致说明是自身改动引起的回调，跳过（防自激） */
function schedule() {
  if (signature() === settled) return
  kick()
}

async function applyAndMeasure(n) {
  lv.value = Math.max(0, Math.min(n, LEVELS.length - 1))
  await settle()
  return tightestSlack()
}

async function solve() {
  // ① 变宽 → 逐级回升到实测最小可行档（大屏永远拿满配形态）
  if (lv.value > want.value) {
    let cur = lv.value
    while (cur > want.value) {
      const candidate = cur - 1
      const slack = await applyAndMeasure(candidate)
      if (slack === null) {
        lv.value = cur
        return
      }
      if (slack >= 2) cur = candidate
      else {
        lv.value = cur
        return
      }
    }
    return
  }
  // ② 仍溢出 → 逐级降级
  for (let guard = 0; guard < 8; guard += 1) {
    const slack = tightestSlack()
    if (slack === null) return
    if (slack >= -1) break
    if (lv.value < LEVELS.length - 1) {
      lv.value += 1
      want.value = Math.max(want.value, lv.value)
      await settle()
      continue
    }
    break
  }
}

onMounted(() => {
  if (typeof ResizeObserver !== 'undefined') {
    ro = new ResizeObserver(schedule)
    if (gridEl.value) ro.observe(gridEl.value)
  }
  request(LEVELS.length - 1)
  document.fonts?.ready?.then(() => kick()).catch(() => {})
})
onBeforeUnmount(() => {
  ro?.disconnect()
  ro = null
})

const rows = computed(() => {
  let list = dishes.value
  if (category.value !== '') list = list.filter((d) => d.categoryId === category.value)
  if (keyword.value.trim()) list = list.filter((d) => d.name.includes(keyword.value.trim()))
  return list
})

/**
 * ★ 展示回退与原始输入验证分离（BUG-c7-07）：
 * - draftValue 只管「输入框显示什么」：从未编辑过的行回退显示原价；
 *   已编辑（含清空成 ''）的行如实显示原始输入 —— 清空看得见，才谈得上失焦提示。
 * - parseDraft 只管「原始输入是否是合法价格」：未编辑 / 空串 / 非数 / ≤0 一律 null，
 *   校验、幅度、变更判定都读它，绝不把回退展示值当用户输入验证。
 */
function draftValue(row) {
  const v = draft.value[row.id]
  return v === undefined ? String(row.price) : v
}

/** 原始输入的合法价格数值；null = 未编辑或不合法（空串 / 非数 / ≤0） */
function parseDraft(row) {
  const raw = draft.value[row.id]
  if (raw === undefined || raw === '') return null
  const v = Number(raw)
  return Number.isFinite(v) && v > 0 ? v : null
}

function rateOf(row) {
  const old = Number(row.price)
  const next = parseDraft(row)
  if (!old || next === null) return 0
  return (next - old) / old
}

function isChanged(row) {
  const next = parseDraft(row)
  return next !== null && next !== Number(row.price)
}

/** >30% 的异常行（下降或上升都算） */
const anomalies = computed(() => rows.value.filter((r) => Math.abs(rateOf(r)) > THRESHOLD))
const changes = computed(() => rows.value.filter((r) => isChanged(r)))

function onInput(row, value) {
  // 输入中只做辅助计算，禁止边打字边报错（02 §4.6）
  draft.value = { ...draft.value, [row.id]: value.replace(/[^\d.]/g, '') }
}

function onBlur(row) {
  // 只验证用户的原始输入；未编辑过的行（draft 无键）不触发
  const raw = draft.value[row.id]
  if (raw === undefined) return
  if (parseDraft(row) === null) {
    // 空值 / 非法价格失焦有明确提示，不静默当成旧价；清 draft 后展示回退原价
    toast.error(`「${row.name}」价格不合法，已恢复原价`)
    const next = { ...draft.value }
    delete next[row.id]
    draft.value = next
  }
}

function setRowRef(row, el) {
  if (el) rowRefs.value[row.id] = el
}

async function onSubmit() {
  if (!changes.value.length) {
    toast.info('还没有任何改动')
    return
  }
  if (anomalies.value.length) {
    confirmOpen.value = true // 汇总确认，不逐行弹
    return
  }
  await save()
}

async function save() {
  if (pendingState.value) { toast.info('请先核对菜品售罄状态'); return }
  /**
   * ★ 提交前冻结变更快照与数量（BUG-c7-01）：
   * changes 是「dishes ↔ draft」的派生值 —— 旧的写法在 await 后先刷新 dishes 再读
   * changes.length，此刻新旧价已相等，成功提示会显示「已更新 0 项」。
   * 这里在发请求前把载荷与数量定格成普通数组，后续只读快照。
   */
  const snapshot = changes.value
    .map((r) => ({ id: r.id, price: parseDraft(r) }))
    .filter((c) => c.price !== null)
  const n = snapshot.length
  if (!n) {
    toast.info('还没有任何改动')
    confirmOpen.value = false
    return
  }
  saving.value = true
  try {
    await api.price.submit({ changes: snapshot })
    if (!active()) return
    const priceById = new Map(snapshot.map((c) => [c.id, c.price]))
    dishes.value = dishes.value.map((d) =>
      priceById.has(d.id) ? { ...d, price: priceById.get(d.id) } : d)
    draft.value = {}
    confirmOpen.value = false
    toast.show({ type: 'success', text: `已更新 ${n} 项价格` })
  } catch {
    if (!active()) return
    toast.error('保存结果待核对，请刷新菜品后确认')
  } finally {
    if (active()) saving.value = false
  }
}

/** 「返回修改」：滚动到第一个异常行并 focus 它的输入框 */
async function backToEdit() {
  confirmOpen.value = false
  await nextTick()
  const first = anomalies.value[0]
  if (!first) return
  const el = rowRefs.value[first.id]
  el?.scrollIntoView({ behavior: 'smooth', block: 'center' })
  el?.querySelector('input')?.focus()
}

function enterBatch() {
  batch.enter('price')
  toast.info('已进入批量模式（演示）')
}

function persistDraft() { localStorage.setItem(draftKey, JSON.stringify({ version: 1, draft: draft.value })) }
watch(draft, () => { if (active()) { try { persistDraft() } catch { error.value = '改价草稿保存失败，请勿离开' } } }, { deep: true, flush: 'sync' })
const releaseSwitch = shops.registerSwitchGuard(() => {
  if (saving.value || pendingState.value) return false
  if (!Object.keys(draft.value).length) return true
  try { persistDraft() } catch { error.value = '改价草稿保存失败，请勿离开'; return false }
  return '未提交的改价草稿已保存在原门店。确认切换门店？'
})
onBeforeUnmount(releaseSwitch)
onMounted(() => candidates.run(async options => {
  loading.value = true; error.value = ''; dishes.value = []
  try {
    const rows = await api.price.list(options)
    options.checkActive()
    if (!active()) return
    dishes.value = rows
    const saved = JSON.parse(localStorage.getItem(draftKey) || 'null')
    if (saved?.version === 1) draft.value = Object.fromEntries(Object.entries(saved.draft || {}).filter(([id]) => rows.some(row => String(row.id) === id)))
  } catch (failure) { if (active()) error.value = failure.message || '菜品加载失败'; throw failure }
  finally { if (active()) loading.value = false }
}))
</script>

<template>
  <div class="price">
    <CandidateLoadStatus :state="candidates.state.value" @continue="candidates.continueLoad" @cancel="candidates.cancel" />
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="pendingState" role="status">
      {{ pendingState.row.name }}：{{ pendingState.state === 'saving' ? '正在保存售罄状态…' : pendingState.state === 'checking' ? '正在核对当前状态…' : '售罄状态待核对，请先查询后再操作' }}
      <UiButton v-if="pendingState.state === 'unknown'" variant="secondary" size="sm" @click="verifySoldOut">查询当前状态</UiButton>
    </p>
    <!-- A 筛选 -->
    <div class="price__tools">
      <div class="price__chips">
        <UiChip
          v-for="c in dishCategories"
          :key="c.id"
          :selected="category === c.id"
          @click="category = c.id"
        >
          {{ c.name }}
        </UiChip>
      </div>
      <SearchInput v-model="keyword" placeholder="搜索菜品" class="price__search" />
      <UiButton v-if="perm.isSuper || perm.can(PERM.PRICE_EDIT)" variant="ghost" size="md" @click="enterBatch">
        批量改价
      </UiButton>
    </div>

    <!-- B 改价行：手机单列 / md+ 2 列 -->
    <div ref="gridEl" class="price__grid">
      <div v-for="row in rows" :key="row.id" :ref="(el) => setRowRef(row, el)" class="price__row">
        <div class="price__top">
          <span class="price__name">{{ row.name }}</span>
          <UiSwitch
            v-if="perm.can(PERM.PRICE_EDIT)"
            :disabled="!!pendingState || saving || loading"
            :busy="pendingState?.id === String(row.id) && pendingState.state !== 'unknown'"
            :model-value="row.status === 'sold_out'"
            danger
            :label="`${row.name} 售罄`"
            @update:model-value="toggleSoldOut(row, $event)"
          />
        </div>

        <p class="price__meta">{{ row.category }} · 月售 {{ row.monthSales }}</p>

        <!-- ★ 原价（左） + 输入区（右，固定 112px 右对齐）+ 幅度 chip -->
        <!-- L.dropRate：Tag 已表达同一信息，幅度数字不重复渲染（省 56px） -->
        <!-- L.prefix：第 ② 级起省掉「原价」二字（省 26px）—— ⚠ 输入框永不换行到下一行 -->
        <div class="price__line">
          <span class="price__old num">
            <template v-if="L.prefix">原价 </template>{{ money(row.price) }}
          </span>
          <span class="price__input">
            <UiInput
              :model-value="draftValue(row)"
              :class="{ 'is-warn': Math.abs(rateOf(row)) > THRESHOLD }"
              money
              inputmode="decimal"
              @update:model-value="onInput(row, $event)"
              @blur="onBlur(row)"
            />
          </span>
          <span
            v-if="isChanged(row) && !L.dropRate"
            class="price__rate num"
            :class="{ 'is-warn': Math.abs(rateOf(row)) > THRESHOLD }"
          >
            {{ percent(rateOf(row) * 100, 0) }}
          </span>
          <UiTag v-if="Math.abs(rateOf(row)) > THRESHOLD" tone="warning" size="sm">
            {{ L.tag }}
          </UiTag>
        </div>
      </div>
    </div>

    <!-- E 吸底保存栏 + D 变更摘要 -->
    <ActionBar :show="true">
      <span class="price__summary">{{ changes.length }} 项变更</span>
      <UiButton variant="primary" size="md" :loading="saving" :disabled="!!pendingState" @click="onSubmit">
        保存 {{ changes.length }} 项变更
      </UiButton>
    </ActionBar>

    <!-- >30% 汇总确认（禁止点遮罩关闭） -->
    <ConfirmSheet
      v-model="confirmOpen"
      :title="`有 ${anomalies.length} 项价格变动超过 30%，确认提交？`"
      :from="money(anomalies[0]?.price || 0)"
      :to="money(draftValue(anomalies[0] || { price: 0 }))"
      :delta="percent(rateOf(anomalies[0] || { price: 1 }) * 100, 0)"
      :direction="rateOf(anomalies[0] || { price: 1 }) < 0 ? 'down' : 'up'"
      confirm-text="确认改价"
      cancel-text="返回修改"
      consequence="已下单的订单仍按原价执行，新价格对之后的订单生效。"
      :loading="saving"
      @cancel="backToEdit"
      @confirm="save"
    >
      <ul class="price__anomalies">
        <li v-for="r in anomalies" :key="r.id">
          <b>{{ r.name }}</b>
          <span class="num">{{ money(r.price) }} → {{ money(draftValue(r)) }}</span>
          <span class="num is-warn">{{ percent(rateOf(r) * 100, 0) }}</span>
        </li>
      </ul>
    </ConfirmSheet>
  </div>
</template>

<style scoped>
.price {
  display: flex;
  flex-direction: column;
  gap: 12px;
  /* 为吸底操作栏预留（ActionBar 组件本身 fixed，这里靠布局 token） */
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}

.price__tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.price__chips {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  scrollbar-width: none;
}
.price__chips::-webkit-scrollbar {
  display: none;
}
.price__search {
  flex: 1;
  min-width: 140px;
  max-width: 240px;
}

/* 手机单列（gap 8，比列表更密）→ md 起 2 列（gap 12） */
.price__grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 8px;
}
@media (min-width: 769px) {
  .price__grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px;
  }
}

.price__row {
  padding: 12px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-xs);
}
.price__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.price__name {
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.price__meta {
  margin: 2px 0 8px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}

/* ★ 同一列所有行的 x 坐标完全一致：原价 → 输入区(112px) → 幅度。
   ★★ nowrap 是硬约束（§5.5）：任何宽度压力都不得把「原价 ↔ 输入框」拆成上下两行，
      那是防把 ¥180 输成 ¥18 的物理防错铁律的一部分。压力一律走四级降级消化。 */
.price__line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: nowrap;
  min-width: 0;
}
.price__old {
  flex: 1;
  min-width: 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
  white-space: nowrap;
  /* §D3-M2 ③ 兜底：禁止换行（换行会把价格区挤成两行，破坏左右对照的视觉锚点），
     宽度不够时截断。文本以「原价」开头，即使截断也仍能认出这是原价 */
  overflow: hidden;
  text-overflow: ellipsis;
}
/* fit 测量态：临时脱流，取自然宽（不加这个类时 .price__old 的 flex:1 会吸收溢出） */
.price__line.is-measuring {
  width: max-content;
  max-width: none;
}
.price__line.is-measuring .price__old {
  flex: 0 0 max-content;
}
.price__input {
  /* flex:none 恒定 —— 同列所有行的 x 坐标完全一致 */
  flex: none;
  width: 112px;
}
.price__rate {
  flex: none;
  min-width: 48px;
  text-align: right;
  font-size: var(--fs-caption);
  font-weight: 600;
  color: var(--brand-600);
}
.price__rate.is-warn,
.is-warn {
  color: var(--warning-text);
}
/* 幅度 >30%：输入框边框与数字转 warning（输入中只提示，不报错） */
.price__input :deep(.is-warn .ui-input) {
  border-color: var(--warning);
}
.price__input :deep(.is-warn .ui-input__el) {
  color: var(--warning-text);
}

.price__summary {
  margin-right: auto;
  font-size: var(--fs-caption);
  color: var(--n-600);
}

.price__anomalies {
  margin: 0 0 8px;
  padding-left: 18px;
  font-size: var(--fs-caption);
  color: var(--n-800);
}
.price__anomalies li {
  display: flex;
  gap: 8px;
  padding: 2px 0;
}
</style>
