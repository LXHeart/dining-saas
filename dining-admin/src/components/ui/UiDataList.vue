<script setup>
/**
 * UiDataList · 手机卡片流（01 §6 + 02 §3 + 03 §3.12）
 *
 * 与 UiTable 消费**同一份 columns 配置**（constants/fields.js）：
 *   - P0（显式 p0:true，≤4 个）进卡片；第一个 P0（或 title:true 的列）当标题
 *   - P1（p1:true）→ 第二行 meta（分类 · 月售 / 门店 · 最近登录 …）
 *   - 未标级的（P2，view:'table'）只在表格出现
 *   - 带 tone 的字段自动渲染成状态 Tag；`omitEmpty` 时值为空整格不渲染
 * 自定义卡片：<template #title="{ row }"> / <template #actions="{ row }">
 */
import { computed } from 'vue'
import UiCard from './UiCard.vue'
import UiTag from './UiTag.vue'
import UiSkeleton from './UiSkeleton.vue'
import UiEmpty from './UiEmpty.vue'
import { pickMeta, pickPrimary, pickTitle, resolveTone } from './tones.js'

const props = defineProps({
  columns: { type: Array, required: true },
  items: { type: Array, default: () => [] },
  rowKey: { type: String, default: 'id' },
  loading: { type: Boolean, default: false },
  loadingMore: { type: Boolean, default: false },
  emptyTitle: { type: String, default: '暂无数据' },
  emptyDesc: { type: String, default: '' },
  error: { type: String, default: '' },
  loadMoreError: { type: String, default: '' },
  isMuted: { type: Function, default: null },
  isDisabled: { type: Function, default: null },
  selected: { type: Array, default: () => [] },
  selectable: Boolean,
})

const emit = defineEmits(['row-click', 'update:selected', 'load-more', 'retry'])

const titleCol = computed(() => pickTitle(props.columns))
const p0Cols = computed(() =>
  pickPrimary(props.columns, 4).filter((c) => c.key !== titleCol.value?.key),
)
const metaCols = computed(() => pickMeta(props.columns))

function hasTone(col) {
  return !!(col.tone || col.toneMap || typeof col.tone === 'function')
}

function cellText(col, row) {
  const raw = row?.[col.key]
  if (col.labelMap) return col.labelMap[raw] ?? col.labelMap[String(raw)] ?? raw
  return raw ?? ''
}

/** omitEmpty：值为空时整格不渲染（用在「在售不打标记」） */
function visible(col, row) {
  const v = cellText(col, row)
  if (col.omitEmpty && (v === '' || v === null || v === undefined)) return false
  return v !== '' && v !== null && v !== undefined
}

function rowDisabled(row) {
  return props.isDisabled ? props.isDisabled(row) : false
}

function isSelected(row) {
  return props.selected.includes(row[props.rowKey])
}

function toggle(row) {
  const key = row[props.rowKey]
  emit('update:selected', isSelected(row) ? props.selected.filter((k) => k !== key) : [...props.selected, key])
}
</script>

<template>
  <div class="ui-datalist">
    <UiSkeleton v-if="loading" variant="card" :count="3" />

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

    <UiEmpty v-else-if="!items.length" :title="emptyTitle" :description="emptyDesc" illustration="plate">
      <template v-if="$slots.empty" #action>
        <slot name="empty" />
      </template>
    </UiEmpty>

    <template v-else>
      <UiCard
        v-for="row in items"
        :key="row[rowKey]"
        class="ui-dl__card"
        :muted="isMuted ? isMuted(row) : false"
        :selected="isSelected(row)"
        :disabled="rowDisabled(row)"
        clickable
        @click="rowDisabled(row) ? null : selectable ? toggle(row) : emit('row-click', row)"
      >
        <div class="ui-dl__row">
          <!-- 需要自定义卡片的数据（菜品 72×72 图跨两行）用 media 插槽 -->
          <div v-if="$slots.media" class="ui-dl__media">
            <slot name="media" :row="row" />
          </div>

          <div class="ui-dl__main">
            <div class="ui-dl__title">
              <slot name="title" :row="row" :col="titleCol">
                {{ titleCol ? cellText(titleCol, row) : '' }}
              </slot>
            </div>

            <!-- P0 剩余字段（核心数值 / 状态） -->
            <div v-if="p0Cols.length" class="ui-dl__p0">
              <template v-for="col in p0Cols" :key="col.key">
                <UiTag v-if="visible(col, row) && resolveTone(col, row)" :tone="resolveTone(col, row)" size="md">
                  {{ cellText(col, row) }}
                </UiTag>
                <span v-else-if="visible(col, row)" class="ui-dl__value" :class="{ num: col.numeric }">
                  <slot :name="`cell-${col.key}`" :row="row" :value="row[col.key]">
                    {{ cellText(col, row) }}
                  </slot>
                </span>
              </template>
            </div>

            <!-- P1 meta 行 -->
            <div v-if="metaCols.length" class="ui-dl__meta">
              <span
                v-for="col in metaCols"
                v-show="visible(col, row)"
                :key="col.key"
                class="ui-dl__meta-item"
              >
                <span class="ui-dl__meta-label">{{ col.label }}</span>
                <span class="ui-dl__meta-value" :class="{ num: col.numeric }">{{ cellText(col, row) }}</span>
              </span>
            </div>
          </div>

          <div class="ui-dl__actions" @click.stop>
            <slot name="actions" :row="row" />
          </div>
        </div>
      </UiCard>

      <button
        v-if="loadingMore"
        type="button"
        class="ui-dl__more"
        aria-busy="true"
        @click="emit('load-more')"
      >
        <span class="ui-dl__spinner" aria-hidden="true" />
        加载中
      </button>
      <button v-else-if="loadMoreError" type="button" class="ui-dl__more is-error" @click="emit('retry')">
        {{ loadMoreError }}
      </button>
      <button v-else-if="$slots.more" type="button" class="ui-dl__more" @click="emit('load-more')">
        <slot name="more" />
      </button>
    </template>
  </div>
</template>

<style scoped>
.ui-datalist {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}

.ui-dl__row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}
.ui-dl__media {
  flex: none;
}
.ui-dl__main {
  flex: 1;
  min-width: 0;
}
.ui-dl__title {
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
  line-height: 1.5;
  word-break: break-all;
}

.ui-dl__p0 {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 4px;
}
.ui-dl__value {
  font-size: var(--fs-body);
  font-weight: 700;
  color: var(--n-900);
}

.ui-dl__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin-top: 4px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.ui-dl__meta-item {
  white-space: nowrap;
}
.ui-dl__meta-label {
  margin-right: 4px;
}
.ui-dl__meta-value {
  color: var(--n-700);
}

/* 右下角操作：最多 1 个实心主操作 + 1 个图标，其余收进 ⋯（§6 规则 3） */
.ui-dl__actions {
  flex: none;
  display: flex;
  align-items: center;
  gap: 4px;
}

.ui-dl__more {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: var(--tap-min);
  width: 100%;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
  color: var(--n-600);
  font-size: var(--fs-caption);
  cursor: pointer;
}
.ui-dl__more:active {
  background: var(--ui-active-bg);
}
.ui-dl__more.is-error {
  border-color: var(--danger-border);
  background: var(--danger-bg);
  color: var(--danger-text);
}
.ui-dl__spinner {
  width: 16px;
  height: 16px;
  border-radius: 999px;
  border: 2px solid var(--brand-500);
  border-top-color: transparent;
  animation: ui-spin 0.7s linear infinite;
}
@media (prefers-reduced-motion: reduce) {
  .ui-dl__spinner {
    animation: none;
  }
}
</style>
