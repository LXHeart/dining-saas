<script setup>
/**
 * F-03 商户列表（/merchants，PM01）
 * ============================================================================
 * - 工具条：搜索（商户编号/名称/简称）+ 状态筛选 chips（PD6 四态）+「新建商户」
 *   （merchant:create → 开通流程表单 /onboarding?new=1，原型锚点同参）；
 * - 表格：编号/名称(+简称)/联系人/套餐/到期(≤30 天临期 warning)/状态 Tag/创建时间/操作；
 * - 行操作：详情（永远可见）+ 停用/启用（merchant:disable，按状态二选一）；
 * - D4 过渡（prd §8）：PM01 全量返回无分页/过滤参数——前端全量拉取后本地
 *   搜索/筛选/分页，页面放「数据量增长后需接口分页」轻提示；
 * - 停用必填原因（写 remark）：表单弹窗收集 → 骨架 confirm 二次确认（CONVENTIONS §6）；
 * - 金额/日期一律走 utils/format（分转元两位小数 + tabular-nums）。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Plus, Search } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth.js'
import { useToastStore } from '@/stores/toast.js'
import { useConfirmStore } from '@/stores/confirm.js'
import { fmtDate, fmtDateTime } from '@/utils/format.js'
import {
  daysToExpiry,
  disableMerchant,
  enableMerchant,
  fetchMerchants,
  planName,
  statusMeta,
} from './api.js'
import ModalDialog from './components/ModalDialog.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()
const confirm = useConfirmStore()

/* ---------------- 数据与加载 ---------------- */

const merchants = ref([])
const loading = ref(true)
const loadError = ref(false)

async function load() {
  loading.value = true
  loadError.value = false
  try {
    const list = await fetchMerchants() // PM01 全量（D4：本地过滤）
    merchants.value = Array.isArray(list) ? list : []
  } catch (e) {
    loadError.value = true // client 已 toast（2003/网络等），这里只管空态
  } finally {
    loading.value = false
  }
}
onMounted(load)

/* ---------------- 搜索 / 筛选 / 本地分页（D4 过渡） ---------------- */

const PAGE_SIZE = 10
const kw = ref('')
const statusFilter = ref('all') // 'all' | 0 | 1 | 2 | 3

// 看板状态卡片跳转（#/merchants?status=N 原型锚点）：初值取 query，后续变化跟随
onMounted(() => {
  const q = Number(route.query.status)
  if ([0, 1, 2, 3].includes(q)) statusFilter.value = q
})
watch(
  () => route.query.status,
  (v) => {
    const q = Number(v)
    if ([0, 1, 2, 3].includes(q)) statusFilter.value = q
  },
)

const STATUS_CHIPS = [
  { value: 'all', label: '全部' },
  { value: 1, label: '正常' },
  { value: 2, label: '待开通' },
  { value: 0, label: '停用' },
  { value: 3, label: '历史欠费标记' },
]

const chipCount = (value) =>
  value === 'all' ? merchants.value.length : merchants.value.filter((m) => m.status === value).length

const filtered = computed(() => {
  const k = kw.value.trim().toLowerCase()
  return merchants.value.filter((m) => {
    if (statusFilter.value !== 'all' && m.status !== statusFilter.value) return false
    if (!k) return true
    return [m.merchantNo, m.name, m.shortName].some((v) => v && String(v).toLowerCase().includes(k))
  })
})

const page = ref(1)
const totalPages = computed(() => Math.max(1, Math.ceil(filtered.value.length / PAGE_SIZE)))
const paged = computed(() =>
  filtered.value.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE),
)

// 条件变化回到第 1 页
watch([kw, statusFilter], () => {
  page.value = 1
})
watch(totalPages, (n) => {
  if (page.value > n) page.value = n
})

function setStatus(value) {
  statusFilter.value = value
}

/* ---------------- 到期临期（F-03：≤30 天 warning，停用态不高亮） ---------------- */

function expiryInfo(m) {
  const d = daysToExpiry(m.expireAt)
  if (d === null || m.status === 0) return null
  if (d < 0) return { cls: 'tag--bad', text: `已到期 ${-d} 天` }
  if (d <= 30) return { cls: 'tag--warn', text: `剩 ${d} 天` }
  return null
}

/* ---------------- 停用（必填原因 → 二次确认 → PM05） ---------------- */

const dis = ref(null) // 待停用商户行
const disReason = ref('')
const disErr = ref('')
const disBusy = ref(false)

function askDisable(row) {
  dis.value = row
  disReason.value = ''
  disErr.value = ''
}

async function submitDisable() {
  const reason = disReason.value.trim()
  if (!reason) {
    disErr.value = '停用必须填写原因（将写入商户备注并展示给商户侧）'
    return
  }
  const row = dis.value
  const ok = await confirm.ask({
    title: `停用商户「${row.name}」`,
    body:
      `商户将立即无法登录商户后台（数据保留不删除，可重新启用）。\n` +
      `停用原因将写入备注：${reason}`,
    confirmText: '确认停用',
    danger: true,
  })
  if (!ok) return // 取消确认：表单仍开着，可改原因或再取消
  disBusy.value = true
  try {
    await disableMerchant(row.id, reason) // 失败 client 已 toast（3000 等）
    dis.value = null
    toast.success(`已停用「${row.name}」，原因已写入备注`)
    await load() // 列表状态即时变化（F-03 验收）
  } finally {
    disBusy.value = false
  }
}

/* ---------------- 启用（二次确认 → PM06） ---------------- */

async function askEnable(row) {
  const ok = await confirm.ask({
    title: `启用商户「${row.name}」`,
    body:
      `商户状态将置为「正常」，可重新登录商户后台。\n` +
      `原停用原因（备注）不会自动清除${row.remark ? `（当前备注：「${row.remark}」）` : ''}，需要时请在编辑中处理。`,
    confirmText: '确认启用',
    danger: true,
  })
  if (!ok) return
  await enableMerchant(row.id)
  toast.success(`已启用「${row.name}」`)
  await load()
}

function createMerchant() {
  // 新建商户入口 = 开通流程页表单（F-04 域；原型锚点 #/onboarding?new=1）
  router.push({ path: '/onboarding', query: { new: '1' } })
}
</script>

<template>
  <div class="m-page">
    <!-- 页头 -->
    <div class="m-head">
      <div>
        <h2 class="m-title">商户管理</h2>
        <p class="m-sub">全部商户（含各状态）· 停用不删除数据</p>
      </div>
      <button
        v-if="auth.can('merchant:create')"
        type="button"
        class="btn btn--primary ui-focusable"
        @click="createMerchant"
      >
        <Plus :size="15" aria-hidden="true" />
        新建商户
      </button>
    </div>

    <!-- D4 过渡提示（轻提示：数据量增长后需接口分页） -->
    <div class="m-d4" role="note">
      搜索与筛选覆盖已加载的商户列表。
    </div>

    <!-- 工具条 + 表格 -->
    <div class="m-card">
      <div class="m-toolbar">
        <div class="m-search">
          <Search :size="15" aria-hidden="true" class="m-search__icon" />
          <input
            v-model="kw"
            class="m-input ui-focusable"
            type="text"
            placeholder="搜索商户编号 / 名称 / 简称"
            aria-label="搜索商户"
          />
        </div>
        <div class="m-chips" role="group" aria-label="按状态筛选">
          <button
            v-for="c in STATUS_CHIPS"
            :key="String(c.value)"
            type="button"
            class="m-chip ui-focusable"
            :class="{ 'is-on': statusFilter === c.value }"
            :aria-pressed="statusFilter === c.value"
            @click="setStatus(c.value)"
          >
            {{ c.label }}
            <span class="num">{{ chipCount(c.value) }}</span>
          </button>
        </div>
      </div>

      <!-- 加载 / 错误 / 空态 -->
      <div v-if="loading" class="m-state">加载中…</div>
      <div v-else-if="loadError" class="m-state">
        <p>列表加载失败。</p>
        <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="load">重试</button>
      </div>
      <div v-else-if="!merchants.length" class="m-state">
        <p>还没有商户。{{ auth.can('merchant:create') ? '点右上角「新建商户」创建第一家。' : '' }}</p>
      </div>

      <table v-else class="m-table">
        <thead>
          <tr>
            <th>商户编号</th>
            <th>名称</th>
            <th>联系人</th>
            <th>历史套餐参考</th>
            <th>历史到期记录</th>
            <th>状态</th>
            <th>创建时间</th>
            <th class="m-ops-head">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-if="!paged.length">
            <td colspan="8" class="m-state m-state--cell">没有符合条件的商户，调整搜索或筛选条件。</td>
          </tr>
          <tr v-for="row in paged" :key="String(row.id)">
            <td class="m-mono">{{ row.merchantNo }}</td>
            <td>
              <RouterLink :to="`/merchants/${String(row.id)}`" class="m-link ui-focusable">
                {{ row.name }}
              </RouterLink>
              <span v-if="row.shortName" class="m-cell-sub">{{ row.shortName }}</span>
            </td>
            <td>{{ row.contactName || '—' }}</td>
            <td>{{ planName(row.planCode) }}</td>
            <td>
              <span class="num">{{ fmtDate(row.expireAt) }}</span>

            </td>
            <td>
              <span class="tag" :class="statusMeta(row.status).tag">{{ statusMeta(row.status).label }}</span>
            </td>
            <td><span class="num m-cell-sub">{{ fmtDateTime(row.createdAt) }}</span></td>
            <td>
              <div class="m-ops">
                <RouterLink
                  :to="`/merchants/${String(row.id)}`"
                  class="btn btn--secondary btn--sm ui-focusable"
                >
                  详情
                </RouterLink>
                <button
                  v-if="auth.can('merchant:disable') && (row.status === 1 || row.status === 3)"
                  type="button"
                  class="btn btn--sm m-btn-danger ui-focusable"
                  @click="askDisable(row)"
                >
                  停用
                </button>
                <button
                  v-else-if="auth.can('merchant:disable') && row.status === 0"
                  type="button"
                  class="btn btn--secondary btn--sm ui-focusable"
                  @click="askEnable(row)"
                >
                  启用
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>

      <!-- 本地分页（目标形态） -->
      <div v-if="!loading && !loadError && filtered.length" class="m-pager">
        <span class="m-pager__info">
          共 <span class="num">{{ filtered.length }}</span> 条 · 第
          <span class="num">{{ page }}</span> / <span class="num">{{ totalPages }}</span> 页（每页
          <span class="num">{{ PAGE_SIZE }}</span> 条）
        </span>
        <div class="m-pager__btns">
          <button
            type="button"
            class="btn btn--secondary btn--sm ui-focusable"
            :disabled="page <= 1"
            @click="page--"
          >
            上一页
          </button>
          <button
            type="button"
            class="btn btn--secondary btn--sm ui-focusable"
            :disabled="page >= totalPages"
            @click="page++"
          >
            下一页
          </button>
        </div>
      </div>
    </div>

    <!-- 停用：必填原因表单（二次确认走骨架 confirm，见 submitDisable） -->
    <ModalDialog
      v-if="dis"
      :title="`停用商户「${dis.name}」`"
      confirm-text="下一步"
      :danger="true"
      :busy="disBusy"
      @cancel="dis = null"
      @confirm="submitDisable"
    >
      <p class="m-note">
        商户将立即无法登录商户后台，数据全部保留、不会删除（停用 ≠ 删除，可重新启用）。
      </p>
      <label class="m-field">
        <span>停用原因 <em class="m-req">*</em></span>
        <input
          v-model="disReason"
          class="m-input ui-focusable"
          type="text"
          placeholder="必填，将写入商户备注并展示给商户侧（如：安全原因停用）"
          :aria-invalid="!!disErr"
        />
        <span v-if="disErr" class="m-err" role="alert">{{ disErr }}</span>
      </label>
    </ModalDialog>
  </div>
</template>

<style scoped>
.m-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

/* ---------- 页头 ---------- */
.m-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}
.m-title {
  margin: 0;
  font-size: var(--fs-title-page);
  font-weight: 600;
  color: var(--n-900);
}
.m-sub {
  margin: 4px 0 0;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}

/* ---------- D4 轻提示（中性 info，不抢警示） ---------- */
.m-d4 {
  padding: 10px 14px;
  border-radius: var(--r-sm);
  background: var(--info-bg);
  border: 1px solid var(--info-border);
  color: var(--info-text);
  font-size: var(--fs-caption);
  line-height: 1.6;
}

/* ---------- 卡片与工具条 ---------- */
.m-card {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-xs);
  overflow: hidden;
}
.m-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--divider);
}
.m-search {
  position: relative;
  flex: 1 1 260px;
  max-width: 360px;
}
.m-search__icon {
  position: absolute;
  left: 10px;
  top: 50%;
  transform: translateY(-50%);
  color: var(--n-500);
  pointer-events: none;
}
.m-input {
  width: 100%;
  height: var(--h-btn-sm);
  padding: 0 10px;
  border: 1px solid var(--n-300);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  font-size: var(--fs-body-sm);
}
.m-search .m-input {
  padding-left: 30px; /* 让出搜索图标位 */
}
.m-input::placeholder {
  color: var(--n-500);
}
.m-input:hover:not(:disabled) {
  border-color: var(--n-400);
}
.m-input:focus {
  border-color: var(--brand-500);
}
.m-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.m-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: var(--h-btn-sm);
  padding: 0 12px;
  border-radius: var(--r-pill);
  border: 1px solid var(--n-200);
  background: var(--card-bg);
  color: var(--n-700);
  font-size: var(--fs-caption);
  cursor: pointer;
  transition: all var(--dur-micro) var(--ease);
}
.m-chip:hover {
  border-color: var(--brand-200);
  color: var(--brand-700);
}
.m-chip.is-on {
  background: var(--brand-50);
  border-color: var(--brand-200);
  color: var(--brand-700);
  font-weight: 600;
}

/* ---------- 表格 ---------- */
.m-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-body-sm);
}
.m-table th {
  padding: 10px 16px;
  text-align: left;
  font-size: var(--fs-caption);
  font-weight: 500;
  color: var(--n-700);
  background: var(--n-100);
  border-bottom: 1px solid var(--border);
  white-space: nowrap;
}
.m-table td {
  padding: 12px 16px;
  border-bottom: 1px solid var(--divider);
  color: var(--n-800);
  vertical-align: middle;
}
.m-table tbody tr:hover {
  background: var(--n-50);
}
.m-mono {
  font-family: var(--font-mono);
  font-size: var(--fs-caption);
}
.m-link {
  color: var(--brand-700);
  text-decoration: none;
  font-weight: 500;
}
.m-link:hover {
  text-decoration: underline;
}
.m-cell-sub {
  display: block;
  font-size: var(--fs-caption);
  color: var(--n-700); /* 行存在 hover 灰底，按灰阶降级规则用 --n-700 */
  margin-top: 2px;
}
.m-expiry {
  height: 20px;
  padding: 0 8px;
  font-size: var(--fs-micro);
  margin-left: 6px;
}
.m-ops-head {
  text-align: right;
}
.m-ops {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
/* 停用按钮：danger 文字态（不用实心，行内级别降一档） */
.m-btn-danger {
  background: transparent;
  border-color: transparent;
  color: var(--danger-text);
}
.m-btn-danger:not(:disabled):hover {
  background: var(--danger-bg);
  border-color: var(--danger-border);
  color: var(--danger-text);
}

/* ---------- 状态 / 分页 ---------- */
.m-state {
  padding: 40px 16px;
  text-align: center;
  color: var(--n-700);
  font-size: var(--fs-body-sm);
}
.m-state--cell {
  padding: 32px 16px;
}
.m-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-top: 1px solid var(--divider);
}
.m-pager__info {
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.m-pager__btns {
  display: flex;
  gap: 8px;
}

/* ---------- 弹窗表单 ---------- */
.m-note {
  margin: 0 0 12px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.m-field {
  display: block;
}
.m-field > span:first-child {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-700);
}
.m-field .m-input {
  height: var(--h-control); /* 弹窗内输入用控件高度，区别于工具条小搜索框 */
}
.m-req {
  color: var(--danger-text);
  font-style: normal;
}
.m-err {
  display: block;
  margin-top: 6px;
  font-size: var(--fs-caption);
  color: var(--danger-text);
}
</style>
