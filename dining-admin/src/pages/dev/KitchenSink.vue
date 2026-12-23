<script setup>
/**
 * KitchenSink · 基础组件演示页（/dev/kitchen-sink）
 * 目的：一眼验收「设计令牌是否落地」。所有组件只读 CSS 变量，
 * 页面底部有 .theme-kds 深色预览区 —— 同一批组件零改动换主题。
 */
import { computed, ref } from 'vue'
import {
  UiBadge,
  UiButton,
  UiCard,
  UiChip,
  UiDataList,
  UiDrawer,
  UiEmpty,
  UiInput,
  UiModal,
  UiSelect,
  UiSkeleton,
  UiStat,
  UiSwitch,
  UiTable,
  UiTag,
} from '@/components/ui/index.js'
import { useToastStore } from '@/stores/toast.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useUiStore } from '@/stores/ui.js'
import { TONE_LABEL } from '@/components/ui/tones.js'
import { dishes as mockDishes } from '@/mock/index.js'
import { money } from '@/utils/format.js'
import { MoreHorizontal, Pencil, Search, Trash2 } from '@/icons.js'

const toast = useToastStore()
const auth = usePermissionStore()
const ui = useUiStore()

/* ---------------- 共用字段配置（UiTable / UiDataList 同一份） ---------------- */
const dishColumns = [
  { key: 'name', label: '菜名', p0: true, sortable: true },
  { key: 'category', label: '分类', p0: true },
  { key: 'price', label: '单价', p0: true, numeric: true, align: 'right', sortable: true },
  {
    key: 'status',
    label: '状态',
    p0: true,
    labelMap: { on_sale: '在售', sold_out: '售罄' },
    toneMap: { on_sale: 'on_sale', sold_out: 'sold_out' },
  },
  { key: 'monthlySales', label: '月售', numeric: true, align: 'right', sortable: true },
  { key: 'updatedAt', label: '更新时间' },
  { key: 'actions', label: '操作', align: 'right' },
]

const dishes = ref(mockDishes.map((d) => ({ ...d })))
const selection = ref([])
const sortKey = ref('')
const sortOrder = ref('')

/** 同一份数据，手机走卡片流、平板桌面走表格（§6） */
const showTable = computed(() => ui.form !== 'mobile')

function isSoldOut(row) {
  return row.status === 'sold_out'
}

/* ---------------- 表单演示 ---------------- */
const priceValue = ref('38.00')
const secretValue = ref('1900000109')
const category = ref('chuan')
const categoryOptions = [
  { value: 'all', label: '全部分类' },
  { value: 'chuan', label: '川菜' },
  { value: 'su', label: '素菜' },
  { value: 'tang', label: '汤羹' },
]
const chips = ref(['全部', '川菜', '素菜', '海鲜'])
const chipActive = ref('全部')
const switchOn = ref(true)
const switchDanger = ref(false)

/* ---------------- 模态 / 抽屉 ---------------- */
const modalOpen = ref(false)
const confirmOpen = ref(false)
const drawerBottom = ref(false)
const drawerRight = ref(false)

const roles = [
  { value: 'owner', label: '店主（全部菜单）' },
  { value: 'manager', label: '店长' },
  { value: 'cashier', label: '收银员（看不到对账）' },
  { value: 'chef', label: '后厨（只有 KDS）' },
]
</script>

<template>
  <div class="ks">
    <!-- ================= 头部说明 ================= -->
    <UiCard>
      <h2 class="ks__h2">基础组件演示 · Kitchen Sink</h2>
      <p class="ks__p">
        当前形态 <b>{{ ui.form }}</b>；断点 ≤768 手机 / 769–1024 平板 / ≥1025 桌面。
        所有组件<b>只消费 CSS 变量</b>，改主题只需覆写变量。
      </p>
      <div class="ks__row">
        <UiSelect v-model="auth.role" :options="roles" label="角色（演示菜单裁剪）" />
      </div>
      <p class="ks__p ks__p--dim">
        当前角色可见菜单：{{ auth.menu.map((m) => m.label).join(' / ') || '（无）' }}
      </p>
    </UiCard>

    <!-- ================= Button ================= -->
    <UiCard>
      <template #header> UiButton · 5 种变体（半径统一 999px） </template>
      <div class="ks__row ks__row--wrap">
        <UiButton variant="primary">主按钮</UiButton>
        <UiButton variant="secondary">次要</UiButton>
        <UiButton variant="danger">删除</UiButton>
        <UiButton variant="ghost">幽灵</UiButton>
        <UiButton variant="danger-text">行内删除</UiButton>
      </div>
      <div class="ks__row ks__row--wrap">
        <UiButton size="sm" variant="secondary">sm 32</UiButton>
        <UiButton size="md">md（手机 48 / 桌面 40）</UiButton>
        <UiButton size="lg">lg（KDS 56）</UiButton>
      </div>
      <div class="ks__row ks__row--wrap">
        <UiButton loading>保存中</UiButton>
        <UiButton disabled>禁用</UiButton>
        <UiButton variant="secondary" icon-only aria-label="更多">
          <MoreHorizontal :size="20" />
        </UiButton>
      </div>
      <div class="ks__row">
        <UiButton block variant="primary">block 全宽（手机底部 CTA）</UiButton>
      </div>
      <p class="ks__tip">⚠️ 一行里只能有一个实心主按钮；sm 视觉 32px，已用伪元素补足 44×44 热区。</p>
    </UiCard>

    <!-- ================= Card ================= -->
    <UiCard>
      <template #header> UiCard · 默认 / 选中 / 去饱和 </template>
      <div class="ks__grid">
        <UiCard hoverable>
          <p class="ks__strong">默认卡片</p>
          <p class="ks__p ks__p--dim">白底 + 1px 暖灰边 + sh-xs + radius 12</p>
        </UiCard>
        <UiCard selected>
          <p class="ks__strong">选中态</p>
          <p class="ks__p ks__p--dim">1.5px 橙边 + 底 brand-50 + 右上角对勾</p>
        </UiCard>
        <UiCard muted>
          <p class="ks__strong">去饱和（售罄）</p>
          <p class="ks__p ks__p--dim">图片降饱和 + 文字转 neutral-600</p>
        </UiCard>
      </div>
    </UiCard>

    <!-- ================= Tag / Badge / Chip ================= -->
    <UiCard>
      <template #header> UiTag · 状态四件套（颜色 + 文字双编码）</template>
      <div class="ks__row ks__row--wrap">
        <UiTag
          v-for="t in ['idle', 'dining', 'clearing', 'reserved', 'pending', 'cooking', 'done', 'refunded', 'canceled', 'sold_out']"
          :key="t"
          :tone="t"
        >
          {{ TONE_LABEL[t] }}
        </UiTag>
      </div>
      <div class="ks__row ks__row--wrap">
        <UiTag tone="dining" size="sm">sm 22</UiTag>
        <UiTag tone="dining" size="md">md 24</UiTag>
        <UiTag tone="dining" size="lg">lg 28（KDS）</UiTag>
        <UiTag tone="dining" :dot="false">无圆点</UiTag>
        <UiTag tone="dining" disabled>禁用（3.18:1）</UiTag>
      </div>
      <div class="ks__row ks__row--wrap ks__row--center">
        <UiBadge :value="8" />
        <UiBadge :value="128" />
        <UiBadge dot />
        <span class="ks__inline">
          <span>桌台 A01</span><UiBadge :value="3" />
        </span>
      </div>
      <div class="ks__row ks__row--wrap">
        <UiChip
          v-for="c in chips"
          :key="c"
          :selected="chipActive === c"
          @click="chipActive = c"
        >
          {{ c }}
        </UiChip>
      </div>
    </UiCard>

    <!-- ================= Switch ================= -->
    <UiCard>
      <template #header> UiSwitch · 46×26（外层热区 44×44）</template>
      <div class="ks__row ks__row--wrap">
        <span class="ks__inline">
          <UiSwitch v-model="switchOn" label="在售" />
          <span>{{ switchOn ? '在售' : '已售罄' }}</span>
          <UiTag v-if="!switchOn" tone="sold_out">售罄</UiTag>
        </span>
        <span class="ks__inline">
          <UiSwitch v-model="switchDanger" danger label="停用账号" />
          <span>危险开启（停用）</span>
        </span>
        <UiSwitch :model-value="true" disabled label="禁用" />
      </div>
      <p class="ks__tip">⚠️ 开启售罄时，卡片上必须同步出现「售罄」红色 Tag（§5.3 血泪规则）。</p>
    </UiCard>

    <!-- ================= Input / Select ================= -->
    <UiCard>
      <template #header> UiInput / UiSelect · 44px（手机）/ 40px（桌面）</template>
      <div class="ks__grid">
        <UiInput v-model="priceValue" label="金额输入" money hint="右对齐、20px/700 tabular" />
        <UiInput v-model="secretValue" label="脱敏输入" secret hint="mch_id / 密钥：默认 ••••，可显示" />
        <UiInput placeholder="搜索菜品" search>
          <template #prefix><Search :size="20" /></template>
        </UiInput>
        <UiInput model-value="" label="错误态" error="价格不能低于 ¥1" />
        <UiInput model-value="已禁用" label="禁用" disabled />
        <UiSelect v-model="category" :options="categoryOptions" label="分类选择" />
      </div>
    </UiCard>

    <!-- ================= Modal / Drawer / Toast ================= -->
    <UiCard>
      <template #header> UiModal / UiDrawer / UiToast</template>
      <div class="ks__row ks__row--wrap">
        <UiButton variant="secondary" @click="modalOpen = true">普通模态</UiButton>
        <UiButton variant="danger" @click="confirmOpen = true">破坏性确认框</UiButton>
        <UiButton variant="secondary" @click="drawerBottom = true">底部抽屉</UiButton>
        <UiButton variant="secondary" @click="drawerRight = true">右侧抽屉</UiButton>
      </div>
      <div class="ks__row ks__row--wrap">
        <UiButton variant="secondary" size="sm" @click="toast.success('保存成功')">Toast 成功</UiButton>
        <UiButton variant="secondary" size="sm" @click="toast.error('网络异常，请重试')">Toast 错误</UiButton>
        <UiButton variant="secondary" size="sm" @click="toast.warning('库存告急')">Toast 警告</UiButton>
        <UiButton variant="secondary" size="sm" @click="toast.show({ type: 'success', text: '已停售 3 个菜品' })">
          Toast 带操作
        </UiButton>
      </div>
      <p class="ks__tip">破坏性确认框：禁止点遮罩关闭，按钮写具体动作而非「确定」；Toast 同时最多 1 条。</p>
    </UiCard>

    <!-- ================= Table / DataList ================= -->
    <UiCard>
      <template #header>
        UiTable / UiDataList · 同一份字段配置，{{ showTable ? '当前：表格' : '当前：卡片流' }}
      </template>

      <UiTable
        v-if="showTable"
        v-model:selection="selection"
        v-model:sort-key="sortKey"
        v-model:sort-order="sortOrder"
        :columns="dishColumns"
        :rows="dishes"
        selectable
        empty-title="还没有菜品"
        empty-desc="新增第一个菜品后，这里会显示卡片流 / 表格两种形态"
      >
        <template #cell-price="{ value }">
          <span class="num ks__price">{{ money(value) }}</span>
        </template>
        <template #cell-actions="{ row }">
          <span class="ks__actions">
            <UiButton variant="ghost" size="sm" icon-only :aria-label="`编辑 ${row.name}`">
              <Pencil :size="16" />
            </UiButton>
            <UiButton variant="danger-text" size="sm" icon-only :aria-label="`删除 ${row.name}`">
              <Trash2 :size="16" />
            </UiButton>
          </span>
        </template>
      </UiTable>

      <UiDataList
        v-else
        :columns="dishColumns"
        :items="dishes"
        :is-muted="isSoldOut"
        empty-title="还没有菜品"
      >
        <template #cell-actions="{ row }">
          <!-- 卡片右下角：最多 1 个实心主操作 + 1 个图标 -->
          <UiSwitch
            :model-value="row.status === 'sold_out'"
            danger
            :label="`${row.name} 售罄`"
            @update:model-value="row.status = $event ? 'sold_out' : 'on_sale'"
          />
          <UiButton variant="ghost" icon-only size="sm" :aria-label="`更多操作 ${row.name}`">
            <MoreHorizontal :size="20" />
          </UiButton>
        </template>
      </UiDataList>

      <p class="ks__tip">
        手机卡片只放 P0（≤4 个）：菜名 / 分类 / 单价 / 状态；月售与更新时间只在表格出现。
        列的顺序 = 卡片从上到下的顺序（扫视路径一致）。
      </p>
    </UiCard>

    <!-- ================= Skeleton / Empty ================= -->
    <UiCard>
      <template #header> UiSkeleton / UiEmpty</template>
      <div class="ks__grid">
        <div>
          <p class="ks__label">卡片流骨架</p>
          <UiSkeleton variant="card" :count="2" />
        </div>
        <div>
          <p class="ks__label">表格骨架</p>
          <UiSkeleton variant="table" :count="4" />
        </div>
      </div>
      <UiEmpty
        title="还没有菜品"
        description="新增第一个菜品后，服务员就能在手机上下单了"
        illustration="plate"
      >
        <template #action>
          <UiButton variant="secondary">新增菜品</UiButton>
        </template>
      </UiEmpty>
    </UiCard>

    <!-- ================= Stat ================= -->
    <UiCard>
      <template #header> UiStat · 数字全部 tabular-nums</template>
      <div class="ks__grid">
        <UiCard>
          <UiStat label="今日营业额" :value="12846.5" format="money" unit="元" :delta="12.4" size="xl" />
        </UiCard>
        <UiCard>
          <UiStat label="订单数" :value="328" :delta="-3.2" />
        </UiCard>
        <UiCard>
          <UiStat label="客单价" :value="39.2" format="money" :delta="5.1" />
        </UiCard>
        <UiCard>
          <UiStat label="会员新增" :value="17" :delta="8.6" />
        </UiCard>
        <UiCard>
          <!--
            持平（delta = 0）：必须有自己的方向字形，且是 **SVG**（01 §7.1 纪律 4）。
            `—` 没有形状可依，只靠灰色一种编码的话，色弱用户分不出「持平」和「无数据」。
            ★ 这个演示位不能省：概览页 mock 的三个 delta 全非 0，
              flat 分支在真实业务页永远走不到 —— 缺了它，flat 渲染成空 span 的 bug
              能一路活到上线（这正是上一版的问题）。
          -->
          <UiStat label="会员新增（持平）" :value="0" :delta="0" />
        </UiCard>
        <UiCard>
          <!-- error：数字位显示「—」而不是 0（03 §3.13） -->
          <UiStat label="今日营业额" format="money" error="数据加载失败" @retry="toast.info('重试中')" />
        </UiCard>
      </div>
    </UiCard>

    <!-- ================= KDS 深色主题预览 ================= -->
    <UiCard>
      <template #header> KDS 深色主题预览（同一批组件，只加 .theme-kds）</template>
      <div class="theme-kds ks__dark">
        <div class="ks__grid">
          <UiCard>
            <p class="ks__kds-no num">A01</p>
            <p class="ks__strong">宫保鸡丁 × 1</p>
            <p class="ks__note">不要辣</p>
            <div class="ks__row ks__row--wrap">
              <UiTag tone="pending" size="lg">待接单</UiTag>
              <UiTag tone="cooking" size="lg">制作中</UiTag>
              <UiTag tone="done" size="lg">已完成</UiTag>
              <UiTag tone="refunded" size="lg">已退单</UiTag>
            </div>
            <div class="ks__row ks__row--wrap">
              <UiButton variant="secondary" size="lg">接单</UiButton>
              <UiButton variant="primary" size="lg">完成出品</UiButton>
            </div>
          </UiCard>
          <UiCard>
            <UiStat label="待出品" :value="12" size="lg" />
            <UiStat label="超时订单" :value="2" size="lg" />
            <div class="ks__row">
              <UiSwitch :model-value="true" label="估清" />
              <UiInput model-value="" placeholder="搜索菜品" search />
            </div>
          </UiCard>
        </div>
        <p class="ks__tip ks__tip--dark">
          深色不是纯黑：底 #1A1614、卡片 #262019；状态色换成亮化版（橙 #FF8A4C / 金 #F5C451 / 绿 #5FD08C / 红 #FF8A80）。
        </p>
      </div>
    </UiCard>
  </div>

  <!-- ================= 浮层 ================= -->
  <UiModal v-model="modalOpen" title="编辑菜品" :close-on-mask="true">
    <p>普通模态：可点遮罩关闭、支持 Esc。标题写在上面，底部按钮右对齐（主按钮在右）。</p>
    <template #footer>
      <UiButton variant="secondary" @click="modalOpen = false">取消</UiButton>
      <UiButton variant="primary" @click="modalOpen = false">保存</UiButton>
    </template>
  </UiModal>

  <UiModal v-model="confirmOpen" title="确认把「宫保鸡丁」改为 ¥18？" destructive size="lg">
    <div class="ks__compare">
      <span class="num ks__compare-from">¥180.00</span>
      <span class="ks__compare-arrow">→</span>
      <span class="num ks__compare-to">¥18.00</span>
      <UiTag tone="danger">−90%</UiTag>
    </div>
    <p class="ks__p">已下单的订单仍按原价执行，新价格对之后的订单生效。</p>
    <template #footer>
      <UiButton variant="secondary" @click="confirmOpen = false">取消</UiButton>
      <UiButton variant="danger" @click="confirmOpen = false">确认改为 ¥18</UiButton>
    </template>
  </UiModal>

  <UiDrawer v-model="drawerBottom" title="更多操作">
    <p>底部抽屉：顶部 20px 圆角 + 拖拽条，最大高 85vh，可下滑关闭，按钮全宽。</p>
    <template #footer>
      <UiButton block variant="primary">确认</UiButton>
      <UiButton block variant="secondary" @click="drawerBottom = false">取消</UiButton>
    </template>
  </UiDrawer>

  <UiDrawer v-model="drawerRight" title="右侧抽屉" placement="right">
    <p>平板/桌面形态的侧边抽屉（placement="right"）。</p>
  </UiDrawer>
</template>

<style scoped>
.ks {
  display: flex;
  flex-direction: column;
  gap: var(--gap-section);
}

.ks__h2 {
  margin: 0 0 4px;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.ks__p {
  margin: 0;
  font-size: var(--fs-body);
  color: var(--n-800);
}
.ks__p--dim {
  color: var(--n-600);
}
.ks__strong {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.ks__label {
  margin: 0 0 8px;
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-600);
}
.ks__tip {
  margin: 12px 0 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.ks__tip--dark {
  color: var(--n-600);
}

.ks__row {
  display: flex;
  gap: 12px;
  margin-top: 12px;
}
.ks__row--wrap {
  flex-wrap: wrap;
  align-items: center;
}
.ks__row--center {
  align-items: center;
}
.ks__grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: var(--gap-card);
  margin-top: 12px;
}
@media (min-width: 640px) {
  .ks__grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (min-width: 1025px) {
  .ks__grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

.ks__inline {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.ks__actions {
  display: inline-flex;
  gap: 4px;
}
.ks__price {
  color: var(--brand-600);
  font-weight: 700;
}

/* 二次确认里的金额对比（display-md 24px tabular） */
.ks__compare {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  font-size: var(--fs-display-md);
  font-weight: 700;
}
.ks__compare-from {
  color: var(--n-600);
  text-decoration: line-through;
}
.ks__compare-arrow {
  color: var(--n-600);
  font-weight: 400;
}
.ks__compare-to {
  color: var(--danger); /* 下降用红；上升用 brand-600 */
}

/* KDS 深色预览区 */
.ks__dark {
  margin-top: 12px;
  padding: 12px;
  border-radius: var(--r-md);
  background: var(--page-bg);
  color: var(--n-800);
}
.ks__kds-no {
  margin: 0 0 4px;
  font-size: var(--kds-table-no);
  font-weight: 800;
  color: var(--n-900);
}
.ks__note {
  margin: 4px 0 8px;
  padding: 4px 8px;
  border-radius: var(--r-xs);
  background: var(--warning-bg);
  color: var(--warning-text);
  font-size: var(--kds-note);
}
</style>
