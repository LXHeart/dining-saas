<script setup>
/**
 * DataView · 卡片流 / 表格的统一入口（02 §8.2）
 *
 * 关键抽象：**同一个数据实体在手机与平板桌面上是两种形态，但共用一份 columns**。
 * 页面只写一次 `<DataView :columns="DISH_COLUMNS" :rows="rows" />`，
 * mode 不传时按断点自动选择（手机 card / 平板桌面 table）。
 */
import { computed, useSlots } from 'vue'
import UiTable from './UiTable.vue'
import UiDataList from './UiDataList.vue'
import { useUiStore } from '@/stores/ui.js'

const props = defineProps({
  columns: { type: Array, required: true },
  rows: { type: Array, default: () => [] },
  rowKey: { type: String, default: 'id' },
  /** card | table | auto */
  mode: { type: String, default: 'auto' },
  loading: Boolean,
  loadingMore: Boolean,
  selectable: Boolean,
  selection: { type: Array, default: () => [] },
  sortKey: { type: String, default: '' },
  sortOrder: { type: String, default: '' },
  emptyTitle: { type: String, default: '暂无数据' },
  emptyDesc: { type: String, default: '' },
  error: { type: String, default: '' },
  loadMoreError: { type: String, default: '' },
  isMuted: { type: Function, default: null },
  isDisabled: { type: Function, default: null },
})

const emit = defineEmits([
  'update:selection',
  'update:sortKey',
  'update:sortOrder',
  'sort',
  'row-click',
  'load-more',
  'retry',
])

const ui = useUiStore()

const resolvedMode = computed(() => {
  if (props.mode !== 'auto') return props.mode
  return ui.form === 'mobile' ? 'card' : 'table'
})

const slots = useSlots()

/**
 * 调用方提供了自定义单元格的列（key 形如 'cell-price' → 'price'）。
 * ★ 'actions' 单独处理：卡片流叫 #actions，表格叫 #cell-actions，
 *   两种形态共用同一份操作实现，名字差异在 DataView 内部抹平（D1）。
 */
const providedCellSlots = computed(() =>
  Object.keys(slots)
    .filter((k) => k.startsWith('cell-') && k !== 'cell-actions')
    .map((k) => k.slice(5)),
)
const forwardActions = computed(() => !!slots.actions && !slots['cell-actions'])
</script>

<template>
  <!-- 手机：卡片流 -->
  <UiDataList
    v-if="resolvedMode === 'card'"
    :columns="columns"
    :items="rows"
    :row-key="rowKey"
    :loading="loading"
    :loading-more="loadingMore"
    :empty-title="emptyTitle"
    :empty-desc="emptyDesc"
    :error="error"
    :load-more-error="loadMoreError"
    :is-muted="isMuted"
    :is-disabled="isDisabled"
    :selected="selection"
    :selectable="selectable"
    @update:selected="emit('update:selection', $event)"
    @row-click="emit('row-click', $event)"
    @load-more="emit('load-more')"
    @retry="emit('retry')"
  >
    <template v-for="key in providedCellSlots" :key="key" #[`cell-${key}`]="{ row, value }">
      <slot :name="`cell-${key}`" :row="row" :value="value" />
    </template>
    <template v-if="$slots.title" #title="{ row, col }">
      <slot name="title" :row="row" :col="col" />
    </template>
    <template v-if="$slots.media" #media="{ row }">
      <slot name="media" :row="row" />
    </template>
    <template v-if="$slots.actions" #actions="{ row }">
      <slot name="actions" :row="row" />
    </template>
    <template v-if="$slots.empty" #empty>
      <slot name="empty" />
    </template>
  </UiDataList>

  <!-- 平板 / 桌面：表格 -->
  <UiTable
    v-else
    :columns="columns"
    :rows="rows"
    :row-key="rowKey"
    :loading="loading"
    :selectable="selectable"
    :selection="selection"
    :sort-key="sortKey"
    :sort-order="sortOrder"
    :empty-title="emptyTitle"
    :empty-desc="emptyDesc"
    :error="error"
    :is-muted="isMuted"
    :is-disabled="isDisabled"
    @update:selection="emit('update:selection', $event)"
    @update:sort-key="emit('update:sortKey', $event)"
    @update:sort-order="emit('update:sortOrder', $event)"
    @sort="emit('sort', $event)"
    @row-click="emit('row-click', $event)"
  >
    <!-- 只转发调用方真正提供了的单元格插槽，否则保留 UiTable 内置的 Tag / labelMap 渲染 -->
    <template v-for="key in providedCellSlots" :key="key" #[`cell-${key}`]="{ row, value }">
      <slot :name="`cell-${key}`" :row="row" :value="value" />
    </template>
    <!-- 卡片流的 #actions 原样落到表格的操作列（否则平板/桌面操作列整列为空） -->
    <template v-if="forwardActions" #cell-actions="{ row }">
      <span class="dv__actions" @click.stop>
        <slot name="actions" :row="row" />
      </span>
    </template>
    <template v-if="$slots.empty" #empty>
      <slot name="empty" />
    </template>
    <template v-if="$slots.retry" #retry>
      <slot name="retry" />
    </template>
  </UiTable>
</template>

<style scoped>
/* 表格操作列：右对齐 + 阻断行点击（行点击是「进详情」，操作是「就地改」） */
.dv__actions {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
}
</style>
