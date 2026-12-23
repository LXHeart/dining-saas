<script setup>
/**
 * /dish 菜品管理（02 §2.2）
 * - 手机：横滚 chips 吸顶 + 搜索 + 卡片流 + 右下 FAB「+」
 * - 平板/桌面：工具条 Select + 表格（行高 56）
 * - ★ 在售**不打标记**；售罄才打红色 Tag + 整卡去饱和（01 §2.4）
 * - ★ 只读角色（收银员/服务员）：不渲染「+ 新增」、不渲染售罄开关与编辑操作
 *   —— 用「不渲染」而不是「禁用」（灰按钮会被反复点击）
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  UiButton,
  UiChip,
  UiEmpty,
  UiSwitch,
  UiTag,
  SearchInput,
  DataView,
} from '@/components/ui/index.js'
import { DISH_COLUMNS } from '@/constants/fields.js'
import { PERM } from '@/constants/permission.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useUiStore } from '@/stores/ui.js'
import { useToastStore } from '@/stores/toast.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { createDishSaleOperation } from '@/utils/dishSaleOperation.js'
import { api } from '@/api/index.js'
import { money } from '@/utils/format.js'
import { MoreHorizontal, Pencil } from '@/icons.js'
import PageNavigation from '@/components/ui/PageNavigation.vue'
import DefaultSkuPanel from './DefaultSkuPanel.vue'
import SkuStockPanel from './SkuStockPanel.vue'

const perm = usePermissionStore()
const ui = useUiStore()
const toast = useToastStore()
const active = useContextLifetime()
const route = useRoute(), router = useRouter()
const defaultSkuPanel = ref(null)
const stockPanel = ref(null)
const moreId = ref(null)

const loading = ref(true)
const error = ref('')
const dishes = ref([])
const categories = ref([{ id: '', name: '全部' }])
const activeCategory = ref(typeof route.query.categoryId === 'string' ? route.query.categoryId : '')
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '')
const onlySoldOut = ref(route.query.saleState === 'sold_out')

/** 写权限派生自 dish:price:edit（R3：仅超管 + 店长；后端菜品增删改也是这个权限点） */
const canEdit = computed(() => perm.can(PERM.PRICE_EDIT))
/**
 * ★ 只读角色连「操作」列都不渲染（§1.2：不要用摆设代替不渲染）。
 * 留一个空列头 + 空单元格，和留个灰按钮一样是摆设 —— 还没权限的人会一直点它。
 */
const columns = computed(() =>
  canEdit.value ? DISH_COLUMNS : DISH_COLUMNS.filter((c) => c.key !== 'actions'),
)

const rows = computed(() => dishes.value)
const retryPage = ref(1)
const initialPage = /^\d+$/.test(String(route.query.page || '')) ? Math.max(1, Number(route.query.page)) : 1
const page = ref(initialPage), pageSize = ref(20), total = ref(0)
const pendingState = ref(null)
let listGeneration = 0
async function load(targetPage = retryPage.value) {
  if (pendingState.value) return
  retryPage.value = targetPage
  const generation = ++listGeneration
  pendingState.value = null
  loading.value = true; error.value = ''; dishes.value = []
  try {
    const [result, cats] = await Promise.all([
      api.dish.page({ page: targetPage, pageSize: pageSize.value, keyword: keyword.value.trim(), categoryId: activeCategory.value, saleState: onlySoldOut.value ? 'sold_out' : '' }),
      api.dish.categories(),
    ])
    if (!active() || generation !== listGeneration) return
    const lastPage = Math.max(1, Math.ceil(result.total / result.pageSize))
    if (targetPage > lastPage) { await load(lastPage); return }
    dishes.value = result.records; categories.value = cats
    page.value = result.page; pageSize.value = result.pageSize; total.value = result.total
  } catch (e) {
    if (active() && generation === listGeneration) error.value = e.message || '菜品加载失败'
  } finally {
    if (active() && generation === listGeneration) loading.value = false
  }
}
watch([activeCategory, keyword, onlySoldOut], () => load(1))
onMounted(() => load(initialPage))
function clearFilters() { activeCategory.value = ''; keyword.value = ''; onlySoldOut.value = false }
function editDish(row) {
  if (!canEdit.value || pendingState.value) return
  router.push({ path: row ? `/dish/${encodeURIComponent(row.id)}/edit` : '/dish/new', query: {
    categoryId: activeCategory.value, keyword: keyword.value, saleState: onlySoldOut.value ? 'sold_out' : '', page: String(page.value),
  } })
}
const { toggleSoldOut, verifySoldOut } = createDishSaleOperation({
  pending: pendingState, rows: dishes, active, canEdit: () => canEdit.value && !loading.value,
  api, toast, generation: () => listGeneration,
})
</script>

<template>
  <div class="dish">
    <!-- A 分类导航：手机横滚 chips（吸顶）/ 平板桌面 Select -->
    <div class="dish__chips">
      <UiChip
        v-for="c in categories"
        :key="c.id"
        :selected="activeCategory === c.id"
        :disabled="!!pendingState"
        @click="activeCategory = c.id"
      >
        {{ c.name }}
      </UiChip>
    </div>

    <!-- B 搜索 + 筛选 + 统计 -->
    <div class="dish__tools">
      <SearchInput v-model="keyword" :disabled="!!pendingState" placeholder="搜索菜品" class="dish__search" />
      <UiChip :selected="onlySoldOut" :disabled="!!pendingState" @click="onlySoldOut = !onlySoldOut">仅看售罄</UiChip>
      <span class="dish__count num">当前筛选共 {{ total }} 道</span>
      <UiButton v-if="canEdit" class="dish__create" type="button" :disabled="!!pendingState" @click="editDish(null)">新增菜品</UiButton>
    </div>

    <p v-if="pendingState" role="status">
      {{ pendingState.row.name }}：{{ pendingState.state === 'saving' ? '正在保存…' : pendingState.state === 'checking' ? '正在核对当前状态…' : '状态待核对，请先查询后再操作' }}
      <UiButton v-if="pendingState.state === 'unknown'" variant="secondary" size="sm" @click="verifySoldOut">查询当前状态</UiButton>
    </p>
    <UiButton v-if="error" variant="secondary" @click="load()">重新加载</UiButton>
    <!-- C 列表：手机卡片流 / 平板桌面表格，共用 DISH_COLUMNS -->
    <DataView
      :columns="columns"
      :rows="rows"
      :loading="loading"
      :error="error"
      :is-muted="(row) => row.status === 'sold_out'"
      empty-title="还没有菜品"
      empty-desc="新增第一个菜品后，服务员就能在手机上下单了"
      @row-click="() => {}"
    >
      <template #media="{ row }">
        <span class="dish__thumb dish__thumb--lg">{{ row.name.slice(0, 1) }}</span>
      </template>

      <template #title="{ row }">
        <span class="dish__name">{{ row.name }}</span>
        <UiButton variant="ghost" size="sm" :disabled="!!pendingState" @click.stop="stockPanel.open(row)">日限量</UiButton>
      </template>
      <template #cell-name="{ row }">
        <span class="dish__name">{{ row.name }}</span>
        <UiButton variant="ghost" size="sm" :disabled="!!pendingState" @click.stop="stockPanel.open(row)">日限量</UiButton>
      </template>

      <template #cell-price="{ value }">
        <span class="num dish__price">{{ money(value) }}</span>
      </template>

      <!-- 缩略图：加载失败占位（这里用品牌色底的首字） -->
      <template #cell-thumb="{ row }">
        <span class="dish__thumb">{{ row.name.slice(0, 1) }}</span>
      </template>

      <!--
        操作区：只读角色整块不渲染（§1.2）。
        「⋯」展开当前菜品的编辑入口；删除尚未提供，不显示可点击承诺。
      -->
      <template v-if="canEdit" #actions="{ row }">
        <UiButton variant="secondary" size="sm" :aria-label="`${row.name} 标准份配置`" @click="defaultSkuPanel.open(row)">标准份配置</UiButton>
        <UiSwitch
          :model-value="row.status === 'sold_out'"
          :disabled="!!pendingState || loading"
          :busy="pendingState?.id === String(row.id) && pendingState.state !== 'unknown'"
          danger
          :label="`${row.name} 售罄`"
          @update:model-value="toggleSoldOut(row, $event)"
        />
        <UiButton variant="ghost" size="sm" icon-only :disabled="!!pendingState" :aria-expanded="moreId === row.id" :aria-label="`${row.name} 更多操作`" @click="moreId = moreId === row.id ? null : row.id">
          <MoreHorizontal :size="20" />
        </UiButton>
        <UiButton v-if="moreId === row.id" variant="secondary" size="sm" :disabled="!!pendingState" @click="editDish(row)"><Pencil :size="16" /> 编辑菜品</UiButton>
      </template>

      <template #empty>
        <UiButton variant="secondary" @click="clearFilters">清空筛选</UiButton>
      </template>
    </DataView>
    <PageNavigation :page="page" :page-size="pageSize" :total="total" :loading="loading || !!pendingState" @change="load" />

    <!-- D 新增：手机 FAB / 平板桌面工具条按钮（仅写权限渲染） -->
    <button
      v-if="canEdit"
      type="button"
      class="dish__fab"
      aria-label="新增菜品"
      :disabled="!!pendingState"
      @click="editDish(null)"
    >
      +
    </button>
    <DefaultSkuPanel ref="defaultSkuPanel" />
    <SkuStockPanel ref="stockPanel" />
  </div>
</template>

<style scoped>
.dish {
  display: flex;
  flex-direction: column;
  gap: 12px;
  /* 预留 FAB 空间，避免盖住最后一行 */
  padding-bottom: 88px;
}
@media (min-width: 769px) {
  .dish {
    padding-bottom: 0;
  }
}

/* Keep the menu name readable when the card has several explicit actions. */
@media (max-width: 768px) {
  .dish :deep(.ui-dl__row) { display: grid; grid-template-columns: 72px minmax(0, 1fr); gap: 12px; }
  .dish :deep(.ui-dl__actions) { grid-column: 1 / -1; justify-content: flex-end; padding-top: 8px; border-top: 1px solid var(--divider); }
  .dish :deep(.ui-dl__actions .ui-btn) { min-height: 44px; }
}

/* A：手机横滚 chips，吸顶在标题栏下方 */
.dish__chips {
  position: sticky;
  top: var(--topbar-h);
  z-index: var(--z-sticky-sub);
  display: flex;
  gap: 8px;
  margin: 0 calc(var(--pad-x) * -1);
  padding: 8px var(--pad-x);
  overflow-x: auto;
  background: var(--page-bg);
  scrollbar-width: none;
}
.dish__chips::-webkit-scrollbar {
  display: none;
}
@media (min-width: 769px) {
  .dish__chips {
    position: static;
    margin: 0;
    padding: 0;
    overflow: visible;
    flex-wrap: wrap;
  }
}

.dish__tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.dish__search {
  flex: 1;
  min-width: 160px;
  max-width: 320px;
}
.dish__count {
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.dish__create {
  margin-left: auto;
}
@media (max-width: 768px) {
  .dish__create { display: none; }
}

.dish__name {
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.dish__price {
  color: var(--brand-600);
  font-weight: 700;
}
.dish__thumb {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 48px;
  height: 48px;
  border-radius: var(--r-sm);
  background: var(--n-100);
  /* 底是 --n-100 #EFEAE5：--n-600 只有 3.97 ❌ → --n-700（6.28 ✅） */
  color: var(--n-700);
  font-weight: 600;
}
.dish__thumb--lg {
  width: 72px;
  height: 72px;
  font-size: 24px;
}

/* FAB 56×56 圆形，抬到 Tab 栏之上 */
.dish__fab {
  position: fixed;
  right: 16px;
  bottom: calc(var(--tab-h) + var(--safe-b) + 16px);
  z-index: var(--z-fab);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 56px;
  height: 56px;
  border: 0;
  border-radius: 50%;
  background: var(--btn-primary-bg);
  color: var(--btn-primary-fg);
  font-size: 28px;
  line-height: 1;
  box-shadow: var(--sh-brand);
  cursor: pointer;
}
@media (min-width: 769px) {
  .dish__fab {
    display: none;
  }
}
</style>
