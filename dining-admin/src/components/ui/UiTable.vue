<script setup>
/**
 * UiTable · 表格（平板 / 桌面形态，01 §6 + 03-component-states.md §3.11）
 *
 * 与 UiDataList 消费**同一份 columns 配置**，只是呈现形态不同：
 *   column = { key, label, width, align, sortable, numeric,
 *              tone | toneMap | tone(row), labelMap, p0 }
 * 自定义单元格：<template #cell-price="{ row, value }">…</template>
 * 操作列：columns 里放 { key:'actions', label:'操作' } + <template #cell-actions="{ row }">
 *
 * 状态要点：hover 仅指针设备；active 必须有；error 整表替换为错误态 + 重试（不要只留空表头）
 *
 * ★ 行高三档（G-1 裁定 / 04 §F-2 / 05 §F-2 口径，见 03 §12.3）
 *   触屏形态（mobile ≤768 / tablet 769–1024）→ 56；桌面（desktop ≥1025）→ 48；
 *   `dense` 显式传参 → 44（只读紧凑档）。
 *   判定依据是 **设备形态**（useBreakpoint().form），不是 @media (hover) / pointer ——
 *   iPad 外接鼠标后行高仍为 56（05 §0.4 A 类）。
 *   ★ 44 不再自动触发：不传 dense 就恒定是 56 / 48，避免同一张表在不同页面行数不同 → 行高不同。
 */
import { computed } from 'vue'
import UiTag from './UiTag.vue'
import UiSkeleton from './UiSkeleton.vue'
import UiEmpty from './UiEmpty.vue'
import { resolveTone } from './tones.js'
import { ChevronDown, ChevronUp } from '@/icons.js'
import { useBreakpoint } from '@/composables/useBreakpoint.js'

const props = defineProps({
  columns: { type: Array, required: true },
  rows: { type: Array, default: () => [] },
  rowKey: { type: String, default: 'id' },
  loading: { type: Boolean, default: false },
  selectable: Boolean,
  selection: { type: Array, default: () => [] },
  sortKey: { type: String, default: '' },
  sortOrder: { type: String, default: '' }, // asc | desc
  emptyTitle: { type: String, default: '暂无数据' },
  emptyDesc: { type: String, default: '' },
  /** 整表错误：不要只留空表头，必须给原因 + 重试 */
  error: { type: String, default: '' },
  /** 行禁用判断：(row) => boolean */
  isDisabled: { type: Function, default: null },
  /** 行降调判断（售罄 / 停用）：(row) => boolean，与卡片流同一口径 */
  isMuted: { type: Function, default: null },
  /**
   * 紧凑档：行高 44px。**必须显式传** —— 组件不会按行数 / 容器宽度自动压缩
   * （同一张表在不同页面行数不同 → 行高忽高忽低，会被读成系统不稳定）。
   * 适用：只读、无勾选框、无行操作的表（订单明细只读行、审计日志）。
   * 禁止用于有勾选框 / 行操作的表：44 是触控下限，不是目标值。
   */
  dense: Boolean,
})

const emit = defineEmits(['update:selection', 'update:sortKey', 'update:sortOrder', 'sort', 'row-click'])

// 形态判定复用 useBreakpoint 的 module 级 ref（全站单个 resize 监听，不新增监听器）。
// 用 form 而不是 AppShell 的祖先类 .app-shell--desktop：UiModal / UiDrawer 会 Teleport 到 body，
// 祖先选择器对表体内的表格会失效；且 KDS 态下 AppShell 的 class 是 --kds 而非 --desktop。
const { form } = useBreakpoint()
const formClass = computed(() => `ui-table--${form.value}`)

const allChecked = computed(
  () => props.rows.length > 0 && props.rows.every((r) => props.selection.includes(r[props.rowKey])),
)

function toggleAll(e) {
  emit('update:selection', e.target.checked ? props.rows.map((r) => r[props.rowKey]) : [])
}

function toggleRow(row, checked) {
  const key = row[props.rowKey]
  emit('update:selection', checked ? [...props.selection, key] : props.selection.filter((k) => k !== key))
}

function isChecked(row) {
  return props.selection.includes(row[props.rowKey])
}

function rowDisabled(row) {
  return props.isDisabled ? props.isDisabled(row) : false
}

function rowMuted(row) {
  return props.isMuted ? props.isMuted(row) : false
}

function onSort(col) {
  if (!col.sortable) return
  let order = 'asc'
  if (props.sortKey === col.key && props.sortOrder === 'asc') order = 'desc'
  else if (props.sortKey === col.key && props.sortOrder === 'desc') order = ''
  emit('update:sortKey', order ? col.key : '')
  emit('update:sortOrder', order)
  emit('sort', { key: col.key, order })
}

function onRowClick(row) {
  if (rowDisabled(row)) return
  emit('row-click', row)
}

function cellText(col, row) {
  const raw = row?.[col.key]
  if (col.labelMap) return col.labelMap[raw] ?? col.labelMap[String(raw)] ?? raw
  return raw ?? ''
}
</script>

<template>
  <!-- ui-table--mobile / --tablet / --desktop = 设备形态（02 §0.1）；is-dense = 显式紧凑档 -->
  <div class="ui-table" :class="[formClass, { 'is-dense': dense }]" :aria-busy="loading || undefined">
    <!-- 首屏 loading：表头保留 + 8 条骨架行，防高度跳动 -->
    <template v-if="loading">
      <div class="ui-table__scroll">
        <table class="ui-table__el">
          <thead>
            <tr>
              <th v-if="selectable" class="ui-table__cb" />
              <th v-for="col in columns" :key="col.key" :style="{ width: col.width, textAlign: col.align || 'left' }">
                {{ col.label }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="i in 6" :key="i">
              <td v-if="selectable" class="ui-table__cb" />
              <td v-for="col in columns" :key="col.key">
                <span class="ui-table__sk ui-shimmer" />
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>

    <!-- error：整表替换为错误态 + 重试 -->
    <UiEmpty
      v-else-if="error"
      kind="error"
      :title="error"
      description="数据加载失败，请检查网络后重试"
      illustration="none"
    >
      <template #action>
        <slot name="retry" />
      </template>
    </UiEmpty>

    <UiEmpty v-else-if="!rows.length" :title="emptyTitle" :description="emptyDesc" illustration="order">
      <template v-if="$slots.empty" #action>
        <slot name="empty" />
      </template>
    </UiEmpty>

    <div v-else class="ui-table__scroll">
      <table class="ui-table__el">
        <thead>
          <tr>
            <th v-if="selectable" class="ui-table__cb">
              <input type="checkbox" :checked="allChecked" aria-label="全选" @change="toggleAll" />
            </th>
            <th
              v-for="col in columns"
              :key="col.key"
              :style="{ width: col.width, textAlign: col.align || 'left' }"
              :class="{ 'is-sortable': col.sortable }"
              @click="onSort(col)"
            >
              <span class="ui-table__th-inner">
                {{ col.label }}
                <span v-if="col.sortable" class="ui-table__sort">
                  <ChevronUp :size="14" :class="{ 'is-active': sortKey === col.key && sortOrder === 'asc' }" />
                  <ChevronDown :size="14" :class="{ 'is-active': sortKey === col.key && sortOrder === 'desc' }" />
                </span>
              </span>
            </th>
          </tr>
        </thead>

        <tbody>
          <tr
            v-for="row in rows"
            :key="row[rowKey]"
            class="ui-table__row"
            :class="{
              'is-selected': isChecked(row),
              'is-disabled': rowDisabled(row),
              'is-muted': rowMuted(row),
              'ui-focusable': !rowDisabled(row),
            }"
            :tabindex="rowDisabled(row) ? undefined : 0"
            @click="onRowClick(row)"
            @keydown.enter="onRowClick(row)"
          >
            <td v-if="selectable" class="ui-table__cb">
              <input
                type="checkbox"
                :checked="isChecked(row)"
                :disabled="rowDisabled(row)"
                :aria-label="`选择 ${row[rowKey]}`"
                @click.stop
                @change="toggleRow(row, $event.target.checked)"
              />
            </td>

            <td v-for="col in columns" :key="col.key" :style="{ textAlign: col.align || 'left' }">
              <slot :name="`cell-${col.key}`" :row="row" :col="col" :value="row[col.key]">
                <UiTag v-if="resolveTone(col, row)" :tone="resolveTone(col, row)" size="sm">
                  {{ cellText(col, row) }}
                </UiTag>
                <span v-else :class="{ num: col.numeric }">{{ cellText(col, row) }}</span>
              </slot>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.ui-table {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-xs);
  overflow: hidden;
}
.ui-table__scroll {
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
}
.ui-table__el {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-body-sm);
}

thead th {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 10px 16px;
  background: var(--n-50);
  border-bottom: 1px solid var(--border);
  font-size: var(--fs-label);
  font-weight: 500;
  letter-spacing: 0.02em;
  /* 表头底是 --n-50（= 页面底 #F7F4F1）：--n-600 只有 4.33，非白底一律 --n-700（6.85） */
  color: var(--n-700);
  white-space: nowrap;
}
thead th.is-sortable {
  cursor: pointer;
  user-select: none;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) thead th.is-sortable:hover {
    color: var(--brand-700);
  }
}
.ui-table__th-inner {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}
.ui-table__sort {
  display: inline-flex;
  flex-direction: column;
  margin-left: 2px;
  color: var(--n-400);
}
.ui-table__sort .is-active {
  color: var(--brand-600);
}
.ui-table__sort svg {
  height: 10px;
}

/*
 * 行高三档（G-1 裁定）：不传 dense 时恒为「触屏 56 / 桌面 48」，44 只在显式 dense 下出现。
 *   触屏形态 mobile ≤768 / tablet 769–1024 → 56（02 §2.2）
 *   桌面形态 desktop ≥1025            → 48（44 是触控下限不是目标值，桌面无触控需求但 44 太局促）
 *   .is-dense（显式 dense prop）        → 44（只读、无勾选框、无行操作）
 * 取值预留 token 钩子：将来把 --row-h / --row-h-dense 提到 tokens.css（04 §F-2），这里自动跟随，无需改组件。
 * 44 不再默认、也不再有任何自动触发路径 —— grep 本文件不应再出现「按行数压缩」类逻辑。
 */
tbody td {
  height: var(--row-h, 56px);
  padding: 8px 16px;
  border-bottom: 1px solid var(--divider);
  color: var(--n-800);
  vertical-align: middle;
}
.ui-table--desktop tbody td {
  height: var(--row-h-desktop, 48px);
}
/* 2 个 class > 1 个 class，dense 天然压过形态档，不需要 !important */
.ui-table.is-dense tbody td {
  height: var(--row-h-dense, 44px);
}
tbody tr:last-child td {
  border-bottom: 0;
}
.ui-table__row {
  cursor: pointer;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-table__row:not(.is-disabled):hover td {
    background: var(--n-50);
  }
}
.ui-table__row:not(.is-disabled):active td {
  background: var(--ui-active-bg);
}
.ui-table__row.is-selected td {
  background: var(--brand-50);
}
.ui-table__row.is-disabled {
  cursor: not-allowed;
}
/*
 * 售罄 / 停用：行级降调，与卡片流同一口径 ——
 *   ★ 不给整行加 filter：会把红色「售罄」Tag 一起洗成灰，反而丢掉状态的颜色编码
 *     （那个红 Tag 恰恰是要被一眼看到的）。只降文字 + 去饱和图片，Tag 保持原色。
 */
/*
 * 底色 --n-50 → 文字 --n-700（6.85）。
 * 顺带解掉组合态：售罄行被批量选中时底变 --brand-50(#FFF5F0)，
 * 按「最差的那个底」取色，--n-700 在 #FFF5F0 上是 7.00 —— 不用写 .is-muted.is-selected 覆盖。
 */
.ui-table__row.is-muted td {
  background: var(--n-50);
  color: var(--n-700);
}
.ui-table__row.is-muted :deep(img) {
  opacity: 0.6;
  filter: saturate(0.4);
}
.ui-table__row.is-disabled td {
  background: var(--n-50);
  color: var(--ui-disabled-text);
}

.ui-table__sk {
  display: block;
  height: 12px;
  border-radius: var(--r-xs);
}

/* 行首 checkbox 热区跟随行高（04 §F-2 尾条）：56px 行里嵌 44px 宽的热区，等于这次涨的行高白涨。
   列宽与行高取同一个变量，两者才不会打架。 */
.ui-table__cb {
  width: var(--row-h, 56px);
  padding-left: 16px;
  padding-right: 0;
}
.ui-table--desktop .ui-table__cb {
  width: var(--row-h-desktop, 48px);
}
.ui-table.is-dense .ui-table__cb {
  width: var(--row-h-dense, 44px);
}
.ui-table__cb input {
  width: 18px;
  height: 18px;
  accent-color: var(--brand-600); /* 白勾在 #FF6B35 上只有 2.84:1，用 #D6430B（4.50:1） */
  cursor: pointer;
}
.ui-table__cb input:disabled {
  cursor: not-allowed;
}
</style>
