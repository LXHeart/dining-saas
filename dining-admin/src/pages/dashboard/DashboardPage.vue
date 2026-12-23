<script setup>
/**
 * /dashboard 经营概览（02 §2.1「B 区 · 指标组 hero 化」—— 唯一事实源）
 * - B 区结构：hero 卡（营业额，通栏）+ 副指标组（订单数 / 客单价 / 会员新增）
 * - 手机 ≤768：hero 通栏 1 行 + 副卡 2 列 gap 12；hero 值 40px / 副卡 32px
 * - 平板 769–1024 与桌面 ≥1025：hero 通栏 1 行 + 副卡 3 列 gap 16；hero 值 48px / 副卡 36px
 * - 金额永不省略：溢出走 UiStat 内的降级阶梯（缩字号），绝不 moneyShort / ellipsis
 * - 会员新增卡需要「会员数据」权限；无权限时副卡 auto-fit 自动收成 2 列通宽
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { UiCard, UiStat, UiTag, UiSkeleton, UiEmpty, UiSelect, UiButton, TrendChart } from '@/components/ui/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { useBreakpoint } from '@/composables/useBreakpoint.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { api } from '@/api/index.js'
import { money } from '@/utils/format.js'
import { PERM } from '@/constants/permission.js'

const perm = usePermissionStore()
const shops = useShopContextStore()
const toast = useToastStore()
const { form } = useBreakpoint()

const loading = ref(true)
const error = ref('')
const overview = ref(null)
const trend = ref([])
const top = ref([])
const issues = ref([])
const issuesMessage = ref('')
let loadVersion = 0
const range = ref('today')

const ranges = [
  { value: 'today', label: '今日' },
  { value: 'yesterday', label: '昨日' },
  { value: '7d', label: '近 7 日' },
]

const rangeMeta = computed(() => ranges.find((r) => r.value === range.value) || ranges[0])

/** 副指标组是否包含会员新增（仅在有「会员数据」权限时渲染） */
const showMember = computed(() => perm.can(PERM.MEMBER))
/**
 * hero 卡右侧的上下文说明（02 §2.1「hero 卡内部」）。
 * 规格：md+ 右侧空白放一句 13px 上下文，手机不写 —— 通栏卡右侧在 320px 上不足 60px，塞不下会挤压数值。
 * 判定走 useBreakpoint().form（设备形态），**不挂 AppShell 祖先 class**（Modal/Drawer 都 Teleport 到 body）。
 */
const isMdUp = computed(() => form.value === 'tablet' || form.value === 'desktop')
const heroContext = computed(() => (isMdUp.value ? `${rangeMeta.value.label} · 支付减成功退款` : ''))

/**
 * 骨架态的副卡张数：与真实结构同形（02 §2.1 要求 skeleton 也是「1 通栏 + 3 卡」）。
 * 无会员权限时真实只渲染 2 张 → 骨架也只出 2 张，避免加载完成时凭空多出一张卡。
 */
const subSkeletonCount = computed(() => (showMember.value ? 3 : 2))

/**
 * 图表点位。
 * key 用「range#label」而不是数组下标 —— 05 §A.1.4 要求选中态绑定 X 轴稳定键，
 * 60s 轮询刷新后按 key 重新定位；切 range 时 key 前缀变化 → 组件自动回 IDLE。
 * short 是手机 ≤3 字符轴标签（04 §A.2：「11:00」→「11」）。
 */
const chartPoints = computed(() =>
  trend.value.map((t) => ({
    key: `${range.value}#${t.label}`,
    label: t.label,
    short: t.label,
    full: t.date || t.label,
    value: Number(t.value),
  }))
)
/** 服务端返回按营业日汇总的趋势，所有范围均按日呈现。 */
const chartGranularity = computed(() => 'day')
const trendPeak = computed(() => chartPoints.value.reduce((m, p) => (p.value > m ? p.value : m), 0))
const rangeText = computed(() => rangeMeta.value.label)
const unitName = computed(() => '天')
const allZeroText = computed(() =>
  `${rangeMeta.value.label}暂无营业数据`
)
/** TOP5 水平条：条长 = amount / max（04 §A.8.3） */
const topMax = computed(() => Math.max(1, ...top.value.map((d) => d.amount)))

async function load() {
  const version = ++loadVersion
  const selectedRange = range.value
  loading.value = true
  error.value = ''
  issues.value = []
  issuesMessage.value = ''
  // Whole-tenant reconciliation is optional and has a separate permission boundary.
  const canReadIssues = perm.can(PERM.RECONCILE) && perm.shopScope.mode === 'ALL' && shops.selection.mode === 'ALL_AUTHORIZED'
  const issuesTask = canReadIssues
    ? api.dashboard.issues().then(rows => ({ rows, message: '' }))
      .catch(e => ({ rows: [], message: e.code === 2003 ? '当前范围不可查看主体对账' : '对账信息加载失败，可重试' }))
    : Promise.resolve({ rows: [], message: '当前范围不可查看主体对账' })
  try {
    const [o, t, tp, result] = await Promise.all([
      api.dashboard.overview(selectedRange),
      api.dashboard.trend(selectedRange),
      api.dashboard.top(selectedRange),
      issuesTask,
    ])
    if (version !== loadVersion) return
    overview.value = o
    trend.value = t
    top.value = tp
    issues.value = result.rows
    issuesMessage.value = result.message
  } catch (e) {
    if (version !== loadVersion) return
    overview.value = null
    trend.value = []
    top.value = []
    error.value = e.code === 2003 ? '当前账号无权查看经营数据' : '经营数据加载失败'
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

onMounted(load)
onBeforeUnmount(() => { loadVersion += 1 })
watch(range, load)

</script>

<template>
  <div class="db">
    <!-- A 门店 + 日期切换 -->
    <div class="db__head">
      <span class="db__shop">{{ shops.label }}</span>
      <UiSelect v-model="range" :options="ranges" class="db__range" />
    </div>

    <nav v-if="perm.can('report:view')" aria-label="对账入口"><RouterLink to="/report/daily-check">查看当前有权门店的通知对账与来源</RouterLink></nav>

    <UiEmpty
      v-if="error"
      kind="error"
      :title="error"
      description="请检查网络后重试"
      illustration="none"
    >
      <template #action>
        <UiButton variant="secondary" @click="load">重试</UiButton>
      </template>
    </UiEmpty>

    <template v-else>
      <!--
        B 区 · 指标组 hero 化（02 §2.1）
        ★ 两套栅格：hero 独立一格通栏，副指标组是**自己的** auto-fit 网格。
          实测（_qa/autofit-probe.mjs）：若把 hero 与副卡放进同一张 auto-fit 网格并给 hero
          `1 / -1`，hero 的 span 会把所有轨道标记为「已占用」，空轨道折叠不掉 ——
          @1024 副卡只得到 171px 且右侧空 374px，@1440 空 705px；「无会员权限 → 2 列通宽」
          也会退化成留一个大洞。两套栅格才能让 auto-fit 正常折叠，且逐像素命中 §2.1 的
          实测内容宽（769→211 / 1024→296 / 1440→395 卡宽）。
      -->
      <!-- B-1 hero 卡：营业额，通栏 -->
      <UiCard class="db__hero">
        <!--
          skeleton 显式声明 skeletonDelta：hero 终态一定带 revenueDelta 环比行，
          骨架若不预留，数据到达时整卡长高一行，下方所有内容被推下去 → CLS。
        -->
        <UiStat
          v-if="!loading && overview"
          label="净营业额"
          :value="overview.revenue"
          format="money"
          :delta="overview.revenueDelta"
          size="xl"
        />
        <UiStat v-else label="加载中" size="xl" loading skeleton-delta />
        <!--
          环比行右侧的上下文（仅 md+，见 heroContext 注释）。
          ★ loading 期**不换文本**，只把颜色改成 transparent：
            原来骨架期塞一个全角空格「　」，数据到达后换成「较昨日」，
            宽度从 13px 变到 39px，flex 行里 ctx 左边缘移动 → layout-shift。
            heroContext 只依赖 range（不依赖 overview/loading），骨架期直接渲染
            真实文案再透明，宽度全程一致，位移归零。
        -->
        <span v-if="isMdUp" class="db__hero-ctx" :class="{ 'is-loading': loading || !overview }">
          {{ heroContext }}
        </span>
      </UiCard>

      <p v-if="!loading && overview?.restrictedMetrics?.some(code => code !== 'NEW_MEMBER_COUNT')" class="db__unavailable">部分指标在当前范围不可用</p>

      <!-- B-2 副指标组：订单数 / 客单价 / 会员新增 -->
      <div class="db__substats">
        <!--
          skeleton 态与真实结构同形：1 hero 骨架（在 B-1）+ N 张副卡骨架，
          张数随权限走（showMember 决定），否则「无会员权限时加载完成」会凭空多出一张卡。
          skeletonDelta：四张卡终态都带环比行，骨架必须同高预留，否则加载完成瞬间 CLS。
          骨架高度由 UiStat 自己算（复用同一 display token 的 line-box），见 UiStat 注释。
        -->
        <template v-if="loading">
          <UiCard v-for="i in subSkeletonCount" :key="'skel' + i">
            <UiStat label="加载中" size="lg" loading skeleton-delta />
          </UiCard>
        </template>

        <template v-else-if="overview">
          <UiCard>
            <UiStat label="订单数" :value="overview.orders" :delta="overview.ordersDelta" size="lg" />
          </UiCard>
          <UiCard>
            <UiStat
              label="净客单价"
              :value="overview.avgTicket"
              format="money"
              :delta="overview.avgTicketDelta"
              size="lg"
              :digits="0"
            />
          </UiCard>
          <!-- 会员新增卡：仅在有「会员数据」权限时渲染（无权限时 auto-fit 自动收成 2 列通宽） -->
          <UiCard v-if="showMember">
            <UiStat label="会员新增" :value="overview.newMembers" :delta="overview.newMembersDelta" size="lg" />
            <p v-if="overview.restrictedMetrics?.includes('NEW_MEMBER_COUNT')" class="db__unavailable">当前范围不可用</p>
          </UiCard>
        </template>
      </div>

      <div class="db__body">
        <!-- C 趋势图：内联 SVG 面积图（04 §A.1）+ 三层 ARIA（05 §A.5） -->
        <UiCard>
          <template #header>
            <span class="db__card-head">
              <span>净营业额趋势</span>
              <span v-if="!loading && trend.length" class="db__peak num">峰值 {{ money(trendPeak) }}</span>
            </span>
          </template>
          <TrendChart
            :points="chartPoints"
            metric="净营业额"
            :range-text="rangeText"
            :unit-name="unitName"
            :granularity="chartGranularity"
            :loading="loading"
            :all-zero-text="allZeroText"
            empty-title="暂无趋势数据"
          />
        </UiCard>

        <!-- D 热销 TOP5：水平条（04 §A.8.3）—— 比较长度比读 5 个数字快一个数量级 -->
        <UiCard>
          <template #header>热销 TOP5</template>
          <!--
            骨架行高必须 = 真实 .top5__row 的 min-height(52px)，否则加载完成时
            这张卡从 153px 长到 347px，把下方「今日待处理」整体推下去（实测 +40px 位移）。
            不能给 UiSkeleton 加 row 变体去改全局组件 —— 它在列表页也是 14px 文本骨架，
            这里只需要局部覆写，故用本页的 .db__top5-skel。
          -->
          <div v-if="loading" class="db__top5-skel">
            <UiSkeleton v-for="i in 5" :key="i" variant="text" />
          </div>
          <ol v-else-if="top.length" class="top5">
            <li v-for="(d, i) in top" :key="d.id" class="top5__row">
              <span class="top5__no num">{{ i + 1 }}</span>
              <span class="top5__name">{{ d.name }}</span>
              <span class="top5__amt num">{{ money(d.amount) }}</span>
              <span class="top5__bar">
                <i :style="{ width: `${Math.max(6, Math.round((d.amount / topMax) * 100))}%` }" />
              </span>
            </li>
          </ol>
          <p v-else class="db__unavailable">当前范围暂无热销菜品</p>
        </UiCard>

        <!-- E 独立权限的主体对账提醒 -->
        <UiCard v-if="issues.length || issuesMessage" class="db__issues">
          <template #header>主体对账提醒</template>
          <p v-if="issuesMessage" class="db__unavailable">{{ issuesMessage }}</p>
          <div v-for="it in issues" :key="it.id" class="db__issue">
            <RouterLink v-if="it.checkType === 4 && it.windowFrom && it.windowTo && perm.can('report:view')" :to="{path: `/report/daily-check/${it.id}`, query: {dateStart: it.checkDate, dateEnd: it.checkDate}}">查看当日通知来源</RouterLink>
            <UiTag :tone="it.tone" size="sm" :dot="false">{{ it.tone === 'danger' ? '异常' : it.tone === 'warning' ? '提醒' : '信息' }}</UiTag>
            <span>{{ it.text }}</span>
          </div>
          <div v-if="issues.length && perm.can(PERM.RECONCILE)" class="db__issue-more">
            <RouterLink to="/report/daily-check">查看通知对账与来源</RouterLink><p>金额类对账当前只读，尚无来源处置适配。</p>
          </div>
        </UiCard>
      </div>
    </template>
  </div>
</template>

<style scoped>
.db__unavailable { margin: 8px 0 0; color: var(--n-600); font-size: 13px; line-height: 20px; }
.db {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.db__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.db__shop {
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.db__range {
  width: 120px;
  flex: none;
}

/*
 * B 区栅格（02 §2.1「落地口径」，按实测修正为**两套栅格**）
 *
 * ★ 为什么 hero 与副卡要分成两个网格容器，而不是「一个网格 + hero 1/-1」：
 *   auto-fit 只折叠**没有子项落入**的空轨道，而 `grid-column: 1 / -1` 的 hero
 *   会把所有轨道都标记成「已占用」，空轨道于是折叠不掉。
 *   实测（_qa/autofit-probe.mjs，判据是实测卡宽，不是 getComputedStyle 的轨道数 ——
 *   Chrome 返回的是**未折叠**的轨道列表，会骗人）：
 *     同一网格 @1024 3 卡 → 宽 171px，右侧空 374px（期望 296 / 空 0）
 *     同一网格 @1440 3 卡 → 宽 160px，右侧空 705px（期望 395 / 空 0）
 *     同一网格 无会员权限 2 卡 @1440 → 右侧空 881px（auto-fit 免补丁的收益直接消失）
 *   两套栅格下：3 卡 → 211/296/395px 恰好填满；2 卡 → 324.5/452/601px 自动两列通宽，零补丁。
 *
 * 手机 ≤768：副卡 2 列 gap 12（几何与 hero 化前的 2×2 逐像素同值，零回归）
 * md+（769 起）：副卡 repeat(auto-fit, minmax(160px, 1fr)) gap 16
 */
.db__substats {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
@media (min-width: 769px) {
  .db__substats {
    grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
    gap: 16px;
  }
  .db__body {
    display: grid;
    grid-template-columns: 7fr 5fr;
    gap: 16px;
    align-items: start;
  }
  .db__issues {
    grid-column: 1 / -1;
  }
}
@media (max-width: 768px) {
  .db__body {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
}

/*
 * hero 卡：通栏一行。
 * 右侧的「较昨日」是 13px 上下文，与左侧 label 同高对齐 —— 放在卡的右上角，
 * 不参与 flex 挤压数值：context 容器 flex: none，UiStat 独占剩余宽度。
 * 手机不渲染它（见 heroContext 注释），320px 上右侧余量不足 60px。
 *
 * ★ flex 必须加在 `.ui-card__body` 上，不能只加在 `.ui-card`：
 *   UiCard 的默认 slot 是被 `<div class="ui-card__body">` 包着的，
 *   `.db__hero` 的直接子元素只有这一个 body —— 把 `display:flex` 写在卡根上，
 *   实际是「body 作为唯一 flex item 拉伸」，UiStat 和 ctx 仍然竖排。
 *   （这正是之前截图里「较昨日」掉到环比行下方的原因。）
 */
.db__hero :deep(.ui-card__body) {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.db__hero :deep(.ui-stat) {
  min-width: 0;
  flex: 1;
}
.db__hero-ctx {
  flex: none;
  /* 13px = --fs-caption；--n-700 在白底 6.85:1，远超 4.5（--n-600 只有 4.6 且白底会因
     KDS 深色主题变化，取更稳的一档） */
  padding-top: 2px;
  font-size: var(--fs-caption);
  font-weight: 500;
  color: var(--n-700);
  white-space: nowrap;
}
/*
 * loading 期保留上下文位置的**宽高**，但不显示文字。
 * md+ 上下文是常驻元素（不再随 loading 进出 DOM），所以它的出现/消失不再产生位移；
 * 文案在骨架期就已是最终文案（heroContext 不依赖数据），只改颜色为透明，
 * 宽度全程恒定 —— 换占位符会让 flex 行里它的左边缘移动，@1440 实测 0.00214。
 */
.db__hero-ctx.is-loading {
  color: transparent;
  user-select: none;
}

/* 卡片 header：标题 + 右侧峰值（04 §A.2 手机需要二次给出峰值量级） */
.db__card-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}
.db__peak {
  flex: none;
  font-size: var(--fs-label);
  font-weight: 500;
  /* 规则 E：header 是白底，但字体取 --n-700 在任何承载底上都达标 */
  color: var(--n-700);
}

/* 热销 TOP5 的行骨架：高度对齐真实行（实测 52.8px），加载完成不产生位移。
 * 52.8 不是随手写的：真实 .top5__row 的 min-height 是 52px，但行内
 * 文字 18px/800（.top5__no，line-height 1.6 → 28.8）+ padding 6+6 + bar 6+6 已超 52，
 * 最终行盒被内容撑到 52.8px。骨架写 52 就会差 0.8px × 5 行 = 4px（实测整卡 +4px）。
 * 这里跟随真实值 52.8；若将来行内容变化，两边需同步改。 */
.db__top5-skel {
  display: flex;
  flex-direction: column;
}
.db__top5-skel > * {
  min-height: 52.8px;
}

/* ---------- TOP5 水平条（04 §A.8.3） ---------- */
.top5 {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
}
.top5__row {
  display: grid;
  grid-template-columns: 20px minmax(0, 1fr) auto;
  gap: 0 10px;
  align-items: baseline;
  padding: 6px 0;
  min-height: 52px;
  border-radius: var(--r-sm);
}
/* 铁律 3 + E-2：hover/active 底 #FFF5F0 → 序号与文字按最差底取色 */
@media (hover: hover) and (pointer: fine) {
  .top5__row:hover {
    background: var(--brand-50);
  }
}
.top5__row:active {
  background: var(--brand-50);
}
.top5__no {
  font-size: 18px;
  font-weight: 800;
  /* 18px/800 未达大文本门槛 → 按普通正文 ≥4.5；#D6430B on #FFF5F0 = 4.19（01 §R1 已订正） */
  color: var(--brand-600);
  font-variant-numeric: tabular-nums;
}
.top5__name {
  font-size: var(--fs-body-sm);
  font-weight: 600;
  color: var(--n-900);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.top5__amt {
  font-size: var(--fs-caption);
  font-weight: 700;
  color: var(--n-900);
  font-variant-numeric: tabular-nums;
}
.top5__bar {
  grid-column: 2 / -1;
  height: 6px;
  margin-top: 6px;
  border-radius: var(--r-pill);
  background: var(--n-100); /* TOP5 条底槽 #EFEAE5（装饰） */
  overflow: hidden;
}
.top5__bar > i {
  display: block;
  height: 100%;
  min-width: 6px; /* 0 值时也要看得见 */
  border-radius: var(--r-pill);
  background: var(--brand-600); /* 单一序列 → 单色 #D6430B，禁止用 5 种颜色 */
  transition: width var(--dur-base) var(--ease);
}

.db__issue {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0;
  font-size: var(--fs-caption);
  color: var(--n-800);
}
.db__issue + .db__issue {
  border-top: 1px solid var(--divider);
}
.db__issue-more {
  margin-top: 4px;
}
</style>
