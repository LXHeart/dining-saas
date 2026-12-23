<script setup>
// 历史账单查询与收款；旧自动出账入口已关闭。
import { computed, onMounted, ref } from 'vue'
import { Banknote, Plus, RefreshCw } from 'lucide-vue-next'
import { useToastStore } from '@/stores/toast.js'
import { useConfirmStore } from '@/stores/confirm.js'
import { useAuthStore } from '@/stores/auth.js'
import { fmtDateTime, money, thousands } from '@/utils/format.js'
import { listBills, listMerchants, markBillPaid } from './api.js'

const toast = useToastStore()
const confirm = useConfirmStore()
const auth = useAuthStore()

/* ---------------- 常量与字典 ---------------- */

/** 账单状态（PD6 色映射：0 待收款=warn / 1 已收款=ok / 2 已取消=中性） */
const BILL_STATUS = {
  0: { label: '待收款', tag: 'tag--warn' },
  1: { label: '已收款', tag: 'tag--ok' },
  2: { label: '已取消', tag: '' }, // 空 = 默认中性 tag
}
/** 套餐码 → 档位名（DDL 种子字典；PB01 只回快照码，PP01 需要 plan:edit 不便借道） */
const PACKAGE_NAMES = { basic: '基础版', pro: '专业版', flagship: '旗舰版' }
const packageLabel = (code) => (PACKAGE_NAMES[code] ? `${PACKAGE_NAMES[code]} · ${code}` : code || '—')

function currentMonth() {
  const d = new Date()
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
}
const MONTH_RE = /^\d{4}-(0[1-9]|1[0-2])$/

/* ---------------- 筛选与数据（PB01） ---------------- */

const filters = ref({ month: currentMonth(), merchantId: '', status: '' }) // status：''=全部
const page = ref(1)
const pageSize = ref(20)
const records = ref([])
const total = ref(0)
const loading = ref(false)
const loadError = ref(false)
const counts = ref(null) // {0:n,1:n,2:n} 当月各状态计数；null=不可用
let loadSeq = 0

const pageCount = computed(() => Math.max(1, Math.ceil(Number(total.value || 0) / pageSize.value)))
const pageItems = computed(() => {
  const c = pageCount.value
  const start = Math.max(1, Math.min(page.value - 3, c - 6))
  const end = Math.min(c, start + 6)
  const arr = []
  for (let i = start; i <= end; i++) arr.push(i)
  return arr
})

async function load() {
  const seq = ++loadSeq
  loading.value = true
  loadError.value = false
  try {
    const data = await listBills({
      month: filters.value.month,
      merchantId: filters.value.merchantId,
      status: filters.value.status,
      page: page.value,
      pageSize: pageSize.value,
    })
    if (seq !== loadSeq) return // 过期响应（筛选已再变），丢弃
    const r = Array.isArray(data?.records) ? data.records : []
    records.value = r
    total.value = Number(data?.total) || 0
    if (Number.isFinite(Number(data?.page)) && Number(data.page) >= 1) page.value = Number(data.page)
    loadCounts()
  } catch (e) {
    if (seq !== loadSeq) return
    loadError.value = true // client 已统一 toast；保留旧数据 + 重试入口
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

/** 当月各状态计数（chips 角标；任何一次失败则整组静默降级为无角标，不再额外 toast） */
async function loadCounts() {
  const month = filters.value.month
  const jobs = [0, 1, 2].map((s) => listBills({ month, status: s, page: 1, pageSize: 1 }))
  const rs = await Promise.allSettled(jobs)
  const next = {}
  let ok = 0
  rs.forEach((r, i) => {
    if (r.status === 'fulfilled' && r.value && Number.isFinite(Number(r.value.total))) {
      next[i] = Number(r.value.total)
      ok += 1
    }
  })
  if (ok === 3 && month === filters.value.month) counts.value = next
  else if (month === filters.value.month) counts.value = null
}

/* 筛选变化 → 回第 1 页再查（显式处理，避免 watcher 连环触发双请求） */
function onFilterChange() {
  page.value = 1
  load()
}
function setStatus(s) {
  if (filters.value.status === s) return
  filters.value.status = s
  onFilterChange()
}
function goPage(p) {
  const target = Math.min(Math.max(1, p), pageCount.value)
  if (target === page.value) return
  page.value = target
  load()
}
function onPageSizeChange() {
  page.value = 1
  load()
}

/* ---------------- 商户映射（PM01，D4 全量拉取） ---------------- */

const merchants = ref([])
const merchantsState = ref('loading') // loading | ok | permission | error
const merchantMap = computed(() => new Map(merchants.value.map((m) => [String(m.id), m])))
const merchantLabel = (id) => merchantMap.value.get(String(id))?.name || `商户 #${String(id)}`
const merchantNo = (id) => merchantMap.value.get(String(id))?.merchantNo || ''

async function loadMerchants() {
  try {
    const data = await listMerchants()
    merchants.value = Array.isArray(data) ? data : []
    merchantsState.value = 'ok'
  } catch (e) {
    merchants.value = []
    merchantsState.value = e.code === 2003 ? 'permission' : 'error'
  }
}

/* ---------------- 标记收款（PB03） ---------------- */

const paidOpen = ref(false)
const paidTarget = ref(null)
const paidRemark = ref('')
const paidSubmitting = ref(false)

function openPaid(bill) {
  paidTarget.value = bill
  paidRemark.value = bill.remark || ''
  paidOpen.value = true
}

const paidConfirmText = computed(() =>
  paidTarget.value ? `确认已收款 ¥${money(paidTarget.value.amount)}` : '确认已收款',
)

async function submitPaid() {
  if (paidSubmitting.value || !paidTarget.value) return
  paidSubmitting.value = true
  const bill = paidTarget.value
  try {
    const updated = await markBillPaid(bill.id, paidRemark.value.trim())
    if (updated) {
      const idx = records.value.findIndex((r) => String(r.id) === String(updated.id))
      if (idx >= 0) records.value[idx] = updated
    } else {
      await load() // 防御：data:null 时回拉当前页
    }
    paidOpen.value = false
    toast.success(`已标记收款 ¥${money(updated ? updated.amount : bill.amount)}`)
    loadCounts()
  } catch (e) {
    /* client 已按错误码 toast：
       3000 账单不存在 / 该账单已取消，不能标记收款 / 该账单已标记过收款（含账单号回显）。
       并发落败说明行数据已过期 —— 关闭弹窗并回拉，让运营看到最新状态。 */
    paidOpen.value = false
    load()
    loadCounts()
  } finally {
    paidSubmitting.value = false
  }
}

function closePaid() {
  if (paidSubmitting.value) return
  paidOpen.value = false
}

/* ---------------- 挂载 ---------------- */

onMounted(() => {
  load()
  loadMerchants()
})
</script>

<template>
  <div class="bills">
    <!-- 页头 -->
    <header class="page-head">
      <div>
        <h1>账单计费</h1>
        <p>历史应收记录 · 原金额不可修改 · 标记收款不会自动续期或开通服务</p>
      </div>
      <span class="tag tag--warn">新出账暂未开放</span>
    </header>

    <div class="card">
      <!-- 工具条：账期 / 商户 / 状态 chips -->
      <div class="toolbar">
        <div class="tb-field">
          <label class="tb-label" for="bMonth">账期</label>
          <input id="bMonth" v-model="filters.month" type="month" class="control ui-focusable num" @change="onFilterChange" />
        </div>

        <div v-if="merchantsState === 'ok'" class="tb-field">
          <label class="tb-label" for="bMerch">商户</label>
          <select id="bMerch" v-model="filters.merchantId" class="control ui-focusable" @change="onFilterChange">
            <option value="">全部商户</option>
            <option v-for="m in merchants" :key="m.id" :value="String(m.id)">
              {{ m.name }}（{{ m.merchantNo }}）
            </option>
          </select>
        </div>

        <div class="chips" role="group" aria-label="状态筛选">
          <button
            type="button"
            class="chip ui-focusable"
            :class="{ 'is-on': filters.status === '' }"
            :aria-pressed="filters.status === ''"
            @click="setStatus('')"
          >
            全部
          </button>
          <button
            v-for="s in [0, 1, 2]"
            :key="s"
            type="button"
            class="chip ui-focusable"
            :class="{ 'is-on': filters.status === s }"
            :aria-pressed="filters.status === s"
            @click="setStatus(s)"
          >
            {{ BILL_STATUS[s].label }}<span v-if="counts" class="chip__n num">{{ counts[s] ?? 0 }}</span>
          </button>
        </div>
      </div>

      <!-- 商户下拉来源说明（PM01 D4 过渡 / 权限降级） -->
      <p v-if="merchantsState === 'ok'" class="tb-note">
        可按商户名称筛选账单。
      </p>
      <p v-else-if="merchantsState === 'permission'" class="tb-note">
        当前账号无商户查看权限：无法按商户筛选，商户列仅展示 ID。
      </p>
      <p v-else-if="merchantsState === 'error'" class="tb-note">
        商户列表加载失败：无法按商户筛选，商户列仅展示 ID。
        <button type="button" class="linklike ui-focusable" @click="loadMerchants">重试</button>
      </p>

      <!-- 列表（刷新失败但仍有旧数据时，提示数据可能过期） -->
      <div v-if="loadError && records.length" class="stale-bar">
        最新一页加载失败，当前展示的是上一次的数据。
        <button type="button" class="linklike ui-focusable" @click="load">重试</button>
      </div>

      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>账单号</th>
              <th>商户</th>
              <th>账期</th>
              <th>套餐快照</th>
              <th class="ta-r">金额</th>
              <th>状态</th>
              <th>收款时间</th>
              <th>收款操作人</th>
              <th>备注</th>
              <th class="ta-r">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !records.length">
              <td colspan="10"><div class="cell-state"><span class="spin"></span>账单加载中…</div></td>
            </tr>
            <tr v-else-if="loadError && !records.length">
              <td colspan="10">
                <div class="cell-state is-error">
                  <span>账单列表加载失败（错误已在右上角提示）。</span>
                  <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="load">
                    <RefreshCw :size="13" aria-hidden="true" />重试
                  </button>
                </div>
              </td>
            </tr>
            <tr v-else-if="!records.length">
              <td colspan="10">
                <div class="empty">
                  <h4>该账期没有符合条件的账单</h4>
                  <p>请调整筛选条件；新出账须完成正式合同与价格配置</p>
                </div>
              </td>
            </tr>
            <template v-else>
              <tr v-for="b in records" :key="String(b.id)">
                <td class="mono">{{ b.billNo }}</td>
                <td>
                  {{ merchantLabel(b.merchantId) }}
                  <span class="t-sub mono">{{ merchantNo(b.merchantId) }}</span>
                </td>
                <td class="num">{{ b.billMonth }}</td>
                <td><span class="mono t-sub">{{ packageLabel(b.packageCode) }}</span></td>
                <td class="ta-r num amt">¥{{ money(b.amount, { thousands: true }) }}</td>
                <td>
                  <span class="tag" :class="BILL_STATUS[b.status]?.tag || ''">
                    {{ BILL_STATUS[b.status]?.label ?? `未知(${b.status})` }}
                  </span>
                </td>
                <td class="t-sub num">{{ b.paidAt ? fmtDateTime(b.paidAt) : '—' }}</td>
                <td class="t-sub mono">{{ b.paidBy ? `#${String(b.paidBy)}` : '—' }}</td>
                <td class="t-sub remark">{{ b.remark || '—' }}</td>
                <td class="ta-r">
                  <button
                    v-if="Number(b.status) === 0 && auth.can('bill:operate')"
                    type="button"
                    class="btn btn--primary btn--sm ui-focusable"
                    @click="openPaid(b)"
                  >
                    <Banknote :size="13" aria-hidden="true" />标记收款
                  </button>
                  <span v-else class="t-sub">{{ Number(b.status) === 1 ? '已到账' : '—' }}</span>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>

      <!-- 分页（PB01 原生能力） -->
      <div class="pager">
        <span class="pager__total">共 <span class="num">{{ thousands(total) }}</span> 条</span>
        <div class="pager__btns">
          <button
            type="button"
            class="pg ui-focusable"
            :disabled="page <= 1 || loading"
            aria-label="上一页"
            @click="goPage(page - 1)"
          >
            ‹
          </button>
          <button
            v-for="p in pageItems"
            :key="p"
            type="button"
            class="pg ui-focusable"
            :class="{ 'is-on': p === page }"
            :aria-current="p === page ? 'page' : undefined"
            @click="goPage(p)"
          >
            <span class="num">{{ p }}</span>
          </button>
          <button
            type="button"
            class="pg ui-focusable"
            :disabled="page >= pageCount || loading"
            aria-label="下一页"
            @click="goPage(page + 1)"
          >
            ›
          </button>
        </div>
        <label class="pager__size">
          每页
          <select v-model.number="pageSize" class="ui-focusable" @change="onPageSizeChange">
            <option :value="20">20</option>
            <option :value="50">50</option>
            <option :value="100">100</option>
          </select>
          条
        </label>
      </div>
    </div>

    <!-- 标记收款弹窗（PB03）：金额只读大字 + 备注 + 并发提示 -->
    <Teleport to="body">
      <div v-if="paidOpen" class="modal-mask">
        <div class="modal modal--narrow" role="dialog" aria-modal="true" aria-label="标记收款">
          <h3 class="modal__title">标记收款</h3>
          <p class="paid__meta">
            账单 <code class="mono">{{ paidTarget.billNo }}</code> · {{ merchantLabel(paidTarget.merchantId) }} ·
            账期 {{ paidTarget.billMonth }}
          </p>
          <div class="paid__amount num">¥{{ money(paidTarget.amount, { thousands: true }) }}</div>
          <p class="paid__amount-note">金额出账时已确定，收款确认不可调整（无任何金额编辑入口）</p>

          <div class="field">
            <label for="payRemark">收款备注（建议填对公流水号）</label>
            <input
              id="payRemark"
              v-model="paidRemark"
              type="text"
              class="control ui-focusable"
              placeholder="如：对公转账，流水 20261024-88"
              autocomplete="off"
            />
          </div>

          <ul class="cf-lines">
            <li>确认前请核对银行流水实际到账；账单是应收记录，收款 = 线下对公到账后的人工确认标记</li>
            <li>并发防护：两个运营同时确认时只有第一个生效，另一个会收到「该账单已标记过收款」的明确报错</li>
          </ul>

          <div class="modal__actions">
            <button type="button" class="btn btn--secondary ui-focusable" :disabled="paidSubmitting" @click="closePaid">
              取消
            </button>
            <button type="button" class="btn btn--danger ui-focusable" :disabled="paidSubmitting" @click="submitPaid">
              {{ paidSubmitting ? '提交中…' : paidConfirmText }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
/* ---------- 页头 ---------- */
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}
.page-head h1 {
  margin: 0 0 4px;
  font-size: var(--fs-title-page);
  font-weight: 600;
  color: var(--n-900);
}
.page-head p {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}

/* ---------- 卡片与工具条 ---------- */
.card {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  padding: 4px 0 0;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px 16px;
  padding: 14px 20px 4px;
}
.tb-field {
  display: flex;
  align-items: center;
  gap: 8px;
}
.tb-label {
  font-size: var(--fs-label);
  color: var(--n-600);
}
.control {
  height: var(--h-control);
  min-width: 0;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--n-0);
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
select.control {
  padding-right: 28px;
}
.tb-note {
  margin: 0;
  padding: 6px 20px 0;
  font-size: var(--fs-caption);
  color: var(--n-400);
}
.linklike {
  border: none;
  background: none;
  padding: 0;
  color: var(--brand-700);
  text-decoration: underline;
  cursor: pointer;
  font-size: inherit;
}

/* chips */
.chips {
  display: inline-flex;
  gap: 8px;
  margin-left: auto;
}
.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-pill);
  background: var(--n-0);
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  cursor: pointer;
  transition: background var(--dur-micro) var(--ease), border-color var(--dur-micro) var(--ease);
}
.chip:hover {
  background: var(--n-50);
}
.chip.is-on {
  background: var(--brand-50);
  border-color: var(--brand-200);
  color: var(--brand-700);
  font-weight: 600;
}
.chip__n {
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.chip.is-on .chip__n {
  color: var(--brand-700);
}

/* ---------- 旧数据提示条 ---------- */
.stale-bar {
  margin: 12px 20px 0;
  padding: 8px 12px;
  border: 1px solid var(--warning-border);
  border-radius: var(--r-md);
  background: var(--warning-bg);
  font-size: var(--fs-caption);
  color: var(--n-700);
}

/* ---------- 表格 ---------- */
.table-wrap {
  overflow-x: auto;
  padding: 10px 0 0;
}
.table {
  width: 100%;
  min-width: 1120px;
  border-collapse: collapse;
  font-size: var(--fs-body-sm);
}
.table th {
  padding: 10px 12px;
  text-align: left;
  font-weight: 500;
  font-size: var(--fs-caption);
  color: var(--n-600);
  border-bottom: 1px solid var(--divider);
  white-space: nowrap;
}
.table td {
  padding: 12px;
  color: var(--n-800);
  border-bottom: 1px solid var(--divider);
  vertical-align: middle;
}
.table tbody tr:hover {
  background: var(--n-50);
}
.ta-r {
  text-align: right;
}
.mono {
  font-family: var(--font-mono);
  font-size: var(--fs-caption);
}
.amt {
  font-weight: 600;
  color: var(--n-900);
  white-space: nowrap;
}
.t-sub {
  color: var(--n-600);
  font-size: var(--fs-caption);
}
.remark {
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cell-state {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 28px 0;
  color: var(--n-600);
}
.cell-state.is-error {
  flex-direction: column;
}
.empty {
  padding: 36px 0;
  text-align: center;
}
.empty h4 {
  margin: 0 0 4px;
  font-size: var(--fs-body);
  font-weight: 600;
  color: var(--n-800);
}
.empty p {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.spin {
  width: 18px;
  height: 18px;
  border-radius: 50%;
  border: 2px solid var(--n-200);
  border-top-color: var(--brand-500);
  animation: spin 0.8s linear infinite;
}
@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

/* ---------- 分页 ---------- */
.pager {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 14px 20px;
}
.pager__total {
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}
.pager__btns {
  display: inline-flex;
  gap: 6px;
  margin-left: auto;
}
.pg {
  min-width: 32px;
  height: 32px;
  padding: 0 8px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--n-0);
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  cursor: pointer;
}
.pg:hover:not(:disabled) {
  background: var(--n-50);
}
.pg.is-on {
  background: var(--brand-50);
  border-color: var(--brand-200);
  color: var(--brand-700);
  font-weight: 600;
}
.pg:disabled {
  color: var(--ui-disabled-text);
  background: var(--ui-disabled-bg);
  cursor: not-allowed;
}
.pager__size {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}
.pager__size select {
  height: 30px;
  padding: 0 6px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--n-0);
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}

/* ---------- 弹窗公共 ---------- */
.modal-mask {
  position: fixed;
  inset: 0;
  z-index: var(--z-mask);
  background: var(--mask);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}
.modal {
  width: 100%;
  max-width: 560px;
  max-height: calc(100vh - 48px);
  overflow-y: auto;
  background: var(--card-bg);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-lg);
  padding: 24px;
}
.modal--narrow {
  max-width: 460px;
}
.modal__title {
  margin: 0 0 12px;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.modal__actions {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
  margin-top: 16px;
}
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 14px;
}
.field > label {
  font-size: var(--fs-label);
  color: var(--n-700);
}
.field .control {
  width: 100%;
}
.field__err {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--danger-text);
}
.cf-lines {
  margin: 0 0 4px;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}

/* ---------- 生成结果三数 ---------- */
.gen-result {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 12px;
  margin: 4px 0 8px;
}
.gen-result__item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 14px 8px;
  border-radius: var(--r-md);
  border: 1px solid var(--border);
  background: var(--n-50);
}
.gen-result__item b {
  font-size: var(--fs-display-md);
  font-weight: 700;
  line-height: 1.1;
}
.gen-result__item span {
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.gen-result__item.is-ok b {
  color: var(--success-text);
}
.gen-result__item.is-warn b {
  color: var(--warning-text);
}
.gen-result__item.is-bad b {
  color: var(--danger-text);
}
.gen-result__caption {
  margin: 0 0 10px;
  text-align: center;
  font-size: var(--fs-caption);
  color: var(--n-600);
}

/* ---------- 标记收款 ---------- */
.paid__meta {
  margin: 0 0 10px;
  text-align: center;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}
.paid__meta code {
  color: var(--n-800);
}
.paid__amount {
  text-align: center;
  font-size: var(--fs-display-md);
  font-weight: 700;
  color: var(--n-900);
}
.paid__amount-note {
  margin: 2px 0 16px;
  text-align: center;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
</style>
