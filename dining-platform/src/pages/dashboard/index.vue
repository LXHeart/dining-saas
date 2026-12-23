<script setup>
/**
 * F-02 运营看板（PB04 GET /platform/dashboard/stats，权限 merchant:view）
 *
 * 结构（F-02 分册「页面与视图」，沿用商户端概览页 hero 化指标组语言）：
 *   hero 双卡（display-xl）：近 30 天全平台净营业额 GMV + ARR（当前在营商户年费总额）
 *   副指标组（display-lg）：近 30 天订单数 / 近 30 天新增会员 / 在营商户数
 *   商户状态卡：在营（含历史欠费标记）/ 待开通 / 停用 三档，点击跳转商户列表对应状态筛选
 *   套餐版本分布：在营商户按套餐的水平条（序号 + 套餐名 + 商户数 + 条，单序列单色）
 *   最近操作摘要：PL03 GET /platform/merchant/logs（注意路径偏差）取最近 N 条
 *
 * 业务规则（F-02 分册）：
 *   - 指标标签带统计窗口文案（「近 30 天」「当前」），不裸写数字；
 *   - GMV 净口径脚注：剔除已退款，与商户端营业额报表同源（平台看到的必须和商户自己对得上）；
 *   - 活跃商户口径 = status 1 正常 + 3 历史欠费标记；ARR 只统计 status=1；
 *   - 看板只读：无任何写操作、不留痕 → 本页无确认弹窗、无写权限按钮；
 *   - 金额分转元两位小数 + 千分位 + tabular-nums（.num），计数类取整千分位。
 *
 * D4 过渡（PL03 无分页参数）：全量拉取（后端固定返回最近 50 条）后本地截断展示，
 * 卡片脚注放「数据量增长后需接口分页」轻提示。
 */
import { computed, onMounted, ref } from 'vue'
import { ArrowRight, Info, RotateCcw } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth.js'
import { getDashboardStats, getRecentLogs } from './api.js'
import { fmtDateTime, money, thousands } from '@/utils/format.js'

const auth = useAuthStore()

/* ---------------- 主数据（PB04） ---------------- */

const loading = ref(true)
const error = ref('')
const stats = ref(null)

async function load() {
  loading.value = true
  error.value = ''
  try {
    stats.value = await getDashboardStats()
  } catch (e) {
    // client 已统一 toast 具体原因（网络 / 2003 / 3xxx），页面只落错误态供重试
    error.value = '看板数据加载失败'
  } finally {
    loading.value = false
  }
}

/* ---------------- 最近操作摘要（PL03） ---------------- */

/** 摘要条数：50 条全量拉回后本地截断（D4），够运营巡检定位「刚发生了什么」 */
const DIGEST_SIZE = 6

const logs = ref([])
const logsLoading = ref(false)
const logsFailed = ref(false)

/** 摘要区块仅对持 platform:log:view 的账号渲染与请求（无权限调 PL03 会 2003） */
const canViewLogs = computed(() => auth.can('platform:log:view'))
const recentLogs = computed(() => logs.value.slice(0, DIGEST_SIZE))

async function loadLogs() {
  if (!canViewLogs.value) return
  logsLoading.value = true
  logsFailed.value = false
  try {
    const list = await getRecentLogs()
    logs.value = Array.isArray(list) ? list : []
  } catch (e) {
    logs.value = []
    logsFailed.value = true // client 已 toast；摘要区降级为可重试提示
  } finally {
    logsLoading.value = false
  }
}

/* ---------------- 展示映射 ---------------- */

/** module / action / targetType 中文标签（doc/09 PL03 字段枚举；与 F-07 日志页同口径） */
const MOD_CN = { merchant: '商户管理', onboard: '开通流程', plan: '套餐', bill: '账单' }
const ACT_CN = {
  create: '创建',
  edit: '编辑',
  disable: '停用',
  enable: '启用',
  change: '变更套餐',
  feature: '功能开关',
  impersonate: '代入查看',
  advance: '推进开通',
  reject: '驳回',
  generate: '生成账单',
  paid: '标记收款',
}
const TARGET_CN = { merchant: '商户', saas_package: '套餐', platform_bill: '账单' }

/** 动作 Tag 色（点 + 文字双编码）：代入=红（高危留痕），停用/驳回=金，其余中性 */
function actTone(action) {
  if (action === 'impersonate') return 'tag--bad'
  if (action === 'disable' || action === 'reject') return 'tag--warn'
  return ''
}

function targetText(l) {
  const type = TARGET_CN[l.targetType] || l.targetType || '—'
  return l.targetId !== null && l.targetId !== undefined ? `${type} ${l.targetId}` : type
}

/* ---------------- 套餐分布（单序列单色水平条） ---------------- */

const planDist = computed(() =>
  stats.value && Array.isArray(stats.value.planDistribution) ? stats.value.planDistribution : []
)
const distMax = computed(() => Math.max(1, ...planDist.value.map((d) => Number(d.merchantCount) || 0)))
const distTotal = computed(() => planDist.value.reduce((s, d) => s + (Number(d.merchantCount) || 0), 0))

/* ---------------- 商户状态卡 → 商户列表（原型契约 ?status=） ---------------- */

/** 在营/待开通/停用 三档（PD6 色：ok / pur / 中性）；status 值与商户列表筛选对齐（原型 #/merchants?status=） */
const STATUS_TILES = [
  { key: 'active', label: '在营', countKey: 'merchantActive', tag: 'tag--ok', status: '1' },
  { key: 'pending', label: '待开通', countKey: 'merchantPending', tag: 'tag--pur', status: '2' },
  { key: 'disabled', label: '停用', countKey: 'merchantDisabled', tag: '', status: '0' },
]

onMounted(() => {
  load()
  loadLogs()
})
</script>

<template>
  <div class="flex flex-col gap-4">
    <!-- 页头 -->
    <div class="flex items-start gap-4">
      <div>
        <h1 class="text-title-page text-n-900">运营看板</h1>
        <p class="mt-0.5 text-body-sm text-n-700">
          平台整体经营状况 · 数据统计窗口：近 30 天（ARR 为当前时点） · 看板只读、不留痕
        </p>
      </div>
    </div>

    <!-- 主数据加载失败：整组指标让位给错误态（可重试） -->
    <div v-if="error" class="card flex flex-col items-center gap-3 px-card py-10 text-center">
      <p class="text-title-card text-n-900">{{ error }}</p>
      <p class="text-caption text-n-700">具体原因见页面顶部提示；请检查网络或稍后重试。</p>
      <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="load">
        <RotateCcw :size="14" aria-hidden="true" />
        重试
      </button>
    </div>

    <!-- 骨架态：与真实结构同形（hero 2 卡 + 副指标 3 卡 + 下排 2 卡），加载完成不跳版 -->
    <template v-else-if="loading">
      <div class="grid gap-card lg:grid-cols-2">
        <div v-for="i in 2" :key="'h' + i" class="card p-card">
          <div class="h-3 w-44 rounded-xs bg-n-100 animate-pulse" />
          <div class="mt-3 h-10 w-64 rounded-xs bg-n-100 animate-pulse" />
          <div class="mt-3 h-3 w-full max-w-md rounded-xs bg-n-100 animate-pulse" />
        </div>
      </div>
      <div class="grid gap-card md:grid-cols-3">
        <div v-for="i in 3" :key="'s' + i" class="card p-card">
          <div class="h-3 w-28 rounded-xs bg-n-100 animate-pulse" />
          <div class="mt-3 h-8 w-24 rounded-xs bg-n-100 animate-pulse" />
        </div>
      </div>
      <div class="grid gap-card lg:grid-cols-2">
        <div v-for="i in 2" :key="'b' + i" class="card p-card">
          <div class="h-3 w-32 rounded-xs bg-n-100 animate-pulse" />
          <div class="mt-5 space-y-4">
            <div v-for="j in 3" :key="j" class="h-6 w-full rounded-xs bg-n-100 animate-pulse" />
          </div>
        </div>
      </div>
    </template>

    <template v-else-if="stats">
      <!-- hero 双指标（display-xl）：GMV + ARR -->
      <div class="grid gap-card lg:grid-cols-2">
        <section class="card p-card" aria-label="近 30 天全平台净营业额">
          <p class="text-label text-n-700">近 30 天全平台净营业额（GMV）</p>
          <p class="mt-1 text-display-xl text-n-900 num">
            ¥{{ money(stats.gmv30d, { thousands: true }) }}
          </p>
          <p class="mt-2 text-caption text-n-700">
            净口径：剔除已退款订单，与商户端营业额报表同源
          </p>
        </section>
        <section class="card p-card" aria-label="ARR 在营商户年费总额">
          <p class="text-label text-n-700">ARR · 在营商户年费总额（当前）</p>
          <p class="mt-1 text-display-xl text-n-900 num">
            ¥{{ money(stats.arrAmount, { thousands: true }) }}
          </p>
          <p class="mt-2 text-caption text-n-700">
            按正常商户（status=1）当前套餐年费合计 · 平台不碰交易资金，计费为年费制
          </p>
        </section>
      </div>

      <!-- 副指标组（display-lg）：订单 / 新增会员 / 在营商户 -->
      <div class="grid gap-card md:grid-cols-3">
        <section class="card p-card" aria-label="近 30 天订单数">
          <p class="text-label text-n-700">近 30 天订单数</p>
          <p class="mt-1 text-display-lg text-n-900 num">{{ thousands(stats.orderCount30d) }}</p>
        </section>
        <section class="card p-card" aria-label="近 30 天新增会员">
          <p class="text-label text-n-700">近 30 天新增会员</p>
          <p class="mt-1 text-display-lg text-n-900 num">{{ thousands(stats.newMember30d) }}</p>
        </section>
        <section class="card p-card" aria-label="在营商户数">
          <p class="text-label text-n-700">已开通商户（含历史欠费标记）</p>
          <p class="mt-1 text-display-lg text-n-900 num">{{ thousands(stats.merchantActive) }}</p>
          <p class="mt-2 text-caption text-n-700">正常 + 历史欠费标记，当前服务以合同为准</p>
        </section>
      </div>

      <!-- 下排：商户状态（可点击跳转）+ 套餐版本分布 -->
      <div class="grid gap-card lg:grid-cols-2">
        <section class="card" aria-label="商户状态">
          <header class="flex items-center gap-2.5 border-b border-surface-divider px-card py-3.5">
            <h3 class="text-title-card text-n-900">商户状态</h3>
            <span class="text-caption text-n-600">点击跳转商户列表对应筛选</span>
          </header>
          <div class="grid grid-cols-3 gap-3 p-card">
            <RouterLink
              v-for="t in STATUS_TILES"
              :key="t.key"
              :to="{ path: '/merchants', query: { status: t.status } }"
              class="ui-focusable flex flex-col items-center gap-2 rounded-md border border-surface-border bg-surface-card px-2 py-4 no-underline transition-shadow duration-base ease-std hover:shadow-md"
            >
              <span class="tag" :class="t.tag">{{ t.label }}</span>
              <span class="text-display-md text-n-900 num">{{ thousands(stats[t.countKey]) }}</span>
            </RouterLink>
          </div>
        </section>

        <section class="card" aria-label="套餐版本分布">
          <header class="flex items-center gap-2.5 border-b border-surface-divider px-card py-3.5">
            <h3 class="text-title-card text-n-900">套餐版本分布</h3>
            <span class="text-caption text-n-600">在营商户</span>
          </header>
          <div class="p-card">
            <p v-if="!planDist.length" class="py-6 text-center text-body-sm text-n-700">
              暂无在营商户，分布数据为空
            </p>
            <ul v-else class="m-0 flex list-none flex-col gap-3 p-0">
              <li
                v-for="(d, i) in planDist"
                :key="d.planCode"
                class="grid grid-cols-[18px_72px_minmax(0,1fr)_64px] items-center gap-3"
              >
                <span class="num text-title-card font-extrabold text-brand-700">{{ i + 1 }}</span>
                <span class="truncate text-body-sm font-semibold text-n-900" :title="d.name">
                  {{ d.name || d.planCode }}
                </span>
                <span class="h-2 overflow-hidden rounded-pill bg-n-100">
                  <span
                    class="block h-full min-w-[4px] rounded-pill bg-brand-500 transition-all duration-base ease-std"
                    :style="{ width: Math.max(2, Math.round(((Number(d.merchantCount) || 0) / distMax) * 100)) + '%' }"
                  />
                </span>
                <span class="text-right text-body-sm text-n-700 num">
                  {{ thousands(d.merchantCount) }} 家
                </span>
              </li>
            </ul>
            <p class="mt-3 flex items-start gap-1.5 px-0.5 text-caption text-n-700">
              <Info :size="14" class="mt-0.5 flex-none text-n-600" aria-hidden="true" />
              分布总和 {{ thousands(distTotal) }} = 在营商户数 {{ thousands(stats.merchantActive) }}（口径自洽校验）
            </p>
          </div>
        </section>
      </div>
    </template>

    <!-- 最近操作摘要（PL03；仅持 platform:log:view 的账号可见，独立于 PB04 的成败） -->
    <section v-if="canViewLogs" class="card" aria-label="最近操作摘要">
      <header class="flex items-center gap-2.5 border-b border-surface-divider px-card py-3.5">
        <h3 class="text-title-card text-n-900">最近操作摘要</h3>
        <span class="text-caption text-n-600">平台侧写操作强制留痕 · 表只增不改，保留 180 天</span>
        <RouterLink
          to="/logs"
          class="ui-focusable ml-auto inline-flex items-center gap-1 rounded-xs text-body-sm font-medium text-brand-700 no-underline hover:underline"
        >
          查看全部
          <ArrowRight :size="14" aria-hidden="true" />
        </RouterLink>
      </header>

      <div class="p-card">
        <!-- 摘要加载中：与行同高的脉冲占位 -->
        <div v-if="logsLoading" class="flex flex-col gap-3">
          <div v-for="i in DIGEST_SIZE" :key="i" class="h-6 w-full rounded-xs bg-n-100 animate-pulse" />
        </div>

        <template v-else-if="logsFailed">
          <p class="py-2 text-body-sm text-n-700">摘要加载失败。</p>
          <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="loadLogs">
            <RotateCcw :size="14" aria-hidden="true" />
            重试
          </button>
        </template>

        <template v-else-if="recentLogs.length">
          <ul class="m-0 flex list-none flex-col p-0">
            <li
              v-for="l in recentLogs"
              :key="l.id"
              class="grid grid-cols-[118px_auto_minmax(0,1fr)] items-center gap-3 border-b border-surface-divider py-2 last:border-b-0"
            >
              <span class="num text-caption text-n-700">{{ fmtDateTime(l.createdAt) }}</span>
              <span class="tag" :class="actTone(l.action)">{{ ACT_CN[l.action] || l.action }}</span>
              <span class="truncate text-body-sm text-n-800" :title="`${targetText(l)} · 操作人 #${l.userId}`">
                {{ MOD_CN[l.module] || l.module }} · {{ targetText(l) }}
                <span v-if="l.impersonate === 1" class="font-semibold text-bad-tx">［高危 · 代入］</span>
                · 操作人 #{{ l.userId }}
              </span>
            </li>
          </ul>
          <!-- D4 过渡轻提示：PL03 无分页参数，全量拉取后本地截断 -->
          <p class="mt-3 flex items-start gap-1.5 px-0.5 text-caption text-n-700">
            <Info :size="14" class="mt-0.5 flex-none text-n-600" aria-hidden="true" />
            展示最近 {{ recentLogs.length }} 条操作记录。
          </p>
        </template>

        <p v-else class="py-6 text-center text-body-sm text-n-700">
          暂无操作记录
        </p>
      </div>
    </section>
  </div>
</template>

<style scoped>
/* 卡片基类：白底 + 默认边框 + xs 阴影 + md 圆角（全部走令牌，颜色不写死） */
.card {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-xs);
}
</style>
