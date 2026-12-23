<script setup>
/**
 * F-04 新商户开通 · 待开通队列（PO01 GET /platform/onboarding/list）
 *
 * - 队列只含 status=2 待开通商户（后端口径）；被驳回 / 已开业商户不在队列（入口在商户管理）；
 * - 步骤筛选 chips（全部 / 第 2–6 步）走 PO01 的 step/page/pageSize 服务端分页；
 *   当前筛选总数只在本次查询成功后展示（IF-AUDIT-015）；
 * - 表格列：商户（编号+名称）/ 联系人（催办对象）/ 注册时间 / 当前步骤（六步迷你进度条）/
 *   阻塞原因（该催谁、在等什么，PO01 blockingReason 原文展示）/ 操作（详情 / 推进 / 驳回）；
 * - 推进（PO03）与驳回（PO04）按钮按 onboard:operate v-if；推进走骨架 confirm 二次确认
 *   （确认文案写明初始化内容 / 部署口径 / 开业后果），驳回弹域内必填原因弹窗（RejectModal）；
 * - 创建走 NewMerchantModal（PM03 POST /platform/merchant/onboard，merchant:create），
 *   支持 /onboarding?new=1 直开（商户管理页「新建商户」入口跳转）。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Plus, RefreshCw } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth.js'
import { useConfirmStore } from '@/stores/confirm.js'
import { useToastStore } from '@/stores/toast.js'
import { getToken } from '@/api/client.js'
import { advanceOnboarding, getAdvanceResult, getOnboardingDetail, listOnboarding } from './api.js'
import { makeAdvanceIntent, readAdvanceIntents, saveAdvanceIntent, clearAdvanceIntent, validateAdvanceResult } from './intent.js'
import { fmtDateTime } from '@/utils/format.js'
import DetailDrawer from './DetailDrawer.vue'
import NewMerchantModal from './NewMerchantModal.vue'
import RejectModal from './RejectModal.vue'

const route = useRoute()
const auth = useAuthStore()
const confirm = useConfirmStore()
const toast = useToastStore()

/** 六步名称（PO02 steps[].name 同口径） */
const STEP_NAMES = [
  '销售/自助注册',
  '收款开通',
  '平台应用配置',
  '系统初始化',
  '平台版本发布',
  '商户登录后台开业',
]
const stepName = (i) => STEP_NAMES[i - 1] || `第 ${i} 步`

/** 步骤筛选 chips：0=全部（第 1 步在创建即完成，队列从第 2 步起） */
const STEP_FILTERS = [
  { step: 0, label: '全部' },
  { step: 2, label: '待配商户号' },
  { step: 3, label: '待授权' },
  { step: 4, label: '待初始化' },
  { step: 5, label: '待部署' },
  { step: 6, label: '待开业' },
]

/* ---------------- 列表 ---------------- */
const rows = ref([])
const listLoading = ref(true)
const listError = ref(false)
const stepFilter = ref(0)

const retryPage = ref(1)
const page = ref(1), pageSize = ref(20), total = ref(0)
let listGeneration = 0, disposed = false
async function loadList(targetPage = retryPage.value) {
  // Vue click handlers pass an event when no argument is specified.
  if (!Number.isInteger(targetPage)) targetPage = retryPage.value
  retryPage.value = targetPage
  const generation = ++listGeneration, session = auth.sessionVersion, token = getToken()
  const current = () => !disposed && generation === listGeneration && session === auth.sessionVersion && token === getToken()
  listLoading.value = true; listError.value = false; rows.value = []
  try {
    const data = await listOnboarding({ page: targetPage, pageSize: pageSize.value, step: stepFilter.value }, { onErrorToast: message => { if (current()) toast.error(message) } })
    if (!current()) return
    if (!data || !Array.isArray(data.records) || !Number.isSafeInteger(data.total) || data.total < 0 || data.page !== targetPage || !Number.isSafeInteger(data.pageSize) || data.pageSize < 1) throw new Error('开通队列分页信息不完整')
    rows.value = data.records; total.value = data.total; page.value = data.page; pageSize.value = data.pageSize
  } catch {
    if (current()) listError.value = true
  } finally {
    if (current()) listLoading.value = false
  }
}
const filteredRows = computed(() => rows.value)
watch(stepFilter, () => loadList(1))
watch(() => auth.sessionVersion, () => { ++listGeneration; rows.value = []; total.value = 0; drawerRow.value = null; rejectTarget.value = null; createOpen.value = false; resetAdvanceView() }, { flush: 'sync' })
onBeforeUnmount(() => { disposed = true; ++listGeneration; resetAdvanceView() })

const advanceLabel = (step) =>
  step === 4 ? '执行初始化并推进' : step === 5 ? '确认部署状态' : '完成开通配置'

/* ---------------- 详情抽屉 ---------------- */
const drawerRow = ref(null) // PO01 行数据（PO02 不含联系人/注册时间，从行带入）
const drawerRef = ref(null)
const advancingId = ref('') // 正在推进的商户 id（String），行/抽屉按钮共用 loading

function openDetail(row) {
  drawerRow.value = row
}

/* ---------------- 推进（PO03，列表行与抽屉共用） ---------------- */
const pendingAdvances = ref([]), advanceMessage = ref(''), storageError = ref('')
let advanceJob = null, confirmingAdvance = false
const advanceContext = () => ({ actorId: String(auth.userId ?? ''), session: auth.sessionVersion, token: getToken() })
const advanceCurrent = context => !disposed && context.actorId === String(auth.userId ?? '') && context.session === auth.sessionVersion && context.token === getToken()
const silent = { onErrorToast: () => {} }
function resetAdvanceView() {
  advanceJob = null; advancingId.value = ''; pendingAdvances.value = []; advanceMessage.value = ''; storageError.value = ''
  if (confirmingAdvance) { confirmingAdvance = false; confirm.settle(false) }
}
function readPending() {
  try { pendingAdvances.value = readAdvanceIntents(auth.userId); storageError.value = ''; return true }
  catch { storageError.value = '本地原操作记录无法读取，请恢复存储后再核对，当前未提交新操作。'; return false }
}
function applyAdvanceDetail(id, detail) {
  if (String(detail?.merchantId) !== id) throw new Error('开通详情与原商户不一致')
  if (drawerRow.value && String(drawerRow.value.merchantId) === id) drawerRef.value?.applyDetail(detail)
}
async function confirmAdvance(intent, context, retry = false) {
  const body = intent.expectedStep === 4
    ? '将为原商户初始化默认角色、普通会员等级、大厅桌台区域及默认菜品分类。'
    : intent.expectedStep === 5 ? '仅核对原商户的平台版本发布状态；完成开通配置需要另行确认。'
      : '将完成原商户的开通配置并退出待开通队列。当前合同、支付和发布资格仍需分别核对。'
  confirmingAdvance = true
  try {
    const accepted = await confirm.ask({ title: `${retry ? '重试原操作' : '确认操作'} · ${intent.name} · 第 ${intent.expectedStep} 步`, body, confirmText: retry ? '重试原操作' : advanceLabel(intent.expectedStep), danger: false })
    return accepted && advanceCurrent(context) && auth.can('onboard:operate')
  } finally { if (advanceCurrent(context)) confirmingAdvance = false }
}
async function consumeAdvance(intent, result, context) {
  if (!advanceCurrent(context) || !auth.can('onboard:operate')) return
  validateAdvanceResult(intent, result)
  clearAdvanceIntent(intent); readPending()
  applyAdvanceDetail(intent.merchantId, result.detail)
  advanceMessage.value = result.outcome === 'STEP_CHANGED' ? '步骤已变化，已读取最新事实。请针对当前步骤重新明确确认。'
    : result.outcome === 'NOT_READY' ? '原步骤的前提尚未满足，请核对最新详情后再确认。'
      : intent.action === 'OPEN' ? `「${intent.name}」开通配置已完成。` : `「${intent.name}」的原第 ${intent.expectedStep} 步操作已确认完成。`
  if (result.outcome === 'SUCCEEDED') toast.success(advanceMessage.value)
  try {
    const latest = await getOnboardingDetail(intent.merchantId, silent)
    if (!advanceCurrent(context)) return
    applyAdvanceDetail(intent.merchantId, latest)
  } catch { if (advanceCurrent(context)) advanceMessage.value += ' 最新详情暂未读取，请刷新核对。' }
  if (advanceCurrent(context)) await loadList()
}
async function submitAdvance(intent, context) {
  const result = await advanceOnboarding(intent.merchantId, intent, silent)
  if (advanceCurrent(context)) await consumeAdvance(intent, result, context)
}
async function doAdvance(target) {
  if (disposed || advanceJob || !auth.can('onboard:operate') || !readPending()) return
  const saved = pendingAdvances.value.find(intent => intent.merchantId === String(target?.merchantId))
  if (saved) return recoverAdvance(saved)
  const context = advanceContext()
  let intent
  try { intent = makeAdvanceIntent(context.actorId, target) }
  catch (error) { advanceMessage.value = error.message; return }
  const job = {}; let persisted = false; advanceJob = job; advancingId.value = intent.merchantId
  try {
    if (!await confirmAdvance(intent, context)) return
    saveAdvanceIntent(intent); persisted = true; readPending()
    await submitAdvance(intent, context)
  } catch (error) {
    if (advanceCurrent(context)) { readPending(); advanceMessage.value = persisted ? `${error.message || '结果未知'}。请核对原操作；原商户、步骤和请求保持不变。` : `原操作未保存，未提交：${error.message}` }
  } finally { if (advanceJob === job) { advanceJob = null; advancingId.value = '' } }
}
async function recoverAdvance(intent, retry = false) {
  if (disposed || advanceJob || !auth.can('onboard:operate')) return
  const context = advanceContext()
  if (intent.actorId !== context.actorId || !readPending() || !pendingAdvances.value.some(row => row.requestId === intent.requestId && row.merchantId === intent.merchantId)) return
  const job = {}; advanceJob = job; advancingId.value = intent.merchantId
  try {
    const receipt = await getAdvanceResult(intent.merchantId, intent.requestId, silent)
    if (!advanceCurrent(context) || !auth.can('onboard:operate')) return
    if (receipt?.state === 'SUCCEEDED' && receipt.result?.outcome === 'SUCCEEDED') return await consumeAdvance(intent, receipt.result, context)
    if (receipt?.state !== 'NOT_FOUND' || receipt.result !== null) throw new Error('原操作回执尚未核对')
    advanceMessage.value = '尚未查到原操作的已提交回执，可能仍在处理中。可继续核对，或显式重试原操作。'
    if (retry && await confirmAdvance(intent, context, true)) await submitAdvance(intent, context)
  } catch (error) {
    if (advanceCurrent(context)) advanceMessage.value = `${error.message || '结果未知'}。原操作已保留，请继续核对。`
  } finally { if (advanceJob === job) { advanceJob = null; advancingId.value = '' } }
}
async function restoreAdvances() {
  if (!readPending() || !auth.can('onboard:operate')) return
  const context = advanceContext()
  for (const intent of [...pendingAdvances.value]) {
    if (!advanceCurrent(context)) return
    await recoverAdvance(intent)
  }
}

/* ---------------- 驳回（PO04） ---------------- */
const rejectTarget = ref(null) // { merchantId, name }

function openReject(t) {
  rejectTarget.value = { merchantId: String(t.merchantId), name: t.name }
}
function onRejected() {
  // 商户已退出队列：关掉同商户抽屉（若开着）并刷新列表
  const id = rejectTarget.value?.merchantId
  if (drawerRow.value && String(drawerRow.value.merchantId) === id) drawerRow.value = null
  rejectTarget.value = null
  loadList()
  restoreAdvances()
}

/* ---------------- 新建商户（PM03） ---------------- */
const createOpen = ref(false)

function onCreated() {
  loadList(1) // 新商户立即进入待开通队列（成功弹窗仍停留展示商户编号）
}

/* ---------------- Esc / 挂载 ---------------- */
function onKeydown(e) {
  // 抽屉可 Esc 关闭；驳回/新建弹窗按二次确认铁律不吃 Esc
  if (e.key === 'Escape' && drawerRow.value && !rejectTarget.value && !createOpen.value) {
    drawerRow.value = null
  }
}
onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  // Resume this actor's original request before relying on the queue. A
  // committed OPEN may already have removed its merchant from that queue.
  restoreAdvances()
  loadList()
  // 商户管理页「新建商户」入口：#/onboarding?new=1 直开创建弹窗
  if (route.query.new === '1' && auth.can('merchant:create')) createOpen.value = true
})
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))
</script>

<template>
  <div class="ob-page">
    <div class="page-head">
      <div>
        <h1>开通流程</h1>
        <p>仅展示「待开通」商户 · 第 4 步初始化、第 5 步核对部署、第 6 步完成开通配置；第 2/3 步须商户自助</p>
      </div>
      <button
        v-if="auth.can('merchant:create')"
        type="button"
        class="btn btn--primary ui-focusable"
        @click="createOpen = true"
      >
        <Plus :size="15" aria-hidden="true" />
        新建商户
      </button>
    </div>

    <section v-if="storageError || advanceMessage || pendingAdvances.length" class="card advance-status" aria-label="原开通操作核对" aria-live="polite">
      <p v-if="storageError" role="alert">{{ storageError }}</p>
      <p v-if="advanceMessage">{{ advanceMessage }}</p>
      <div v-for="intent in pendingAdvances" :key="intent.requestId" class="ops">
        <span>{{ intent.name }} · 原第 {{ intent.expectedStep }} 步 · 结果待核对</span>
        <button v-if="auth.can('onboard:operate')" class="btn btn--secondary btn--sm ui-focusable" :disabled="!!advancingId" @click="recoverAdvance(intent)">核对原操作</button>
        <button v-if="auth.can('onboard:operate')" class="btn btn--secondary btn--sm ui-focusable" :disabled="!!advancingId" @click="recoverAdvance(intent, true)">重试原操作</button>
      </div>
    </section>

    <div class="card">
      <div class="card__head">
        <div class="chips" role="group" aria-label="按当前步骤筛选">
          <button
            v-for="f in STEP_FILTERS"
            :key="f.step"
            type="button"
            class="chip ui-focusable"
            :class="{ 'is-on': stepFilter === f.step }"
            :aria-pressed="stepFilter === f.step"
            @click="stepFilter = f.step"
          >
            {{ f.label }}

          </button>
        </div>
      </div>

      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>商户</th>
              <th>联系人（催办）</th>
              <th>注册时间</th>
              <th>当前步骤</th>
              <th>阻塞原因（在等什么）</th>
              <th class="ta-r">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="listLoading">
              <td colspan="6" class="state">加载中…</td>
            </tr>
            <tr v-else-if="listError">
              <td colspan="6" class="state">
                <span>列表加载失败</span>
                <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="loadList">
                  <RefreshCw :size="13" aria-hidden="true" />
                  重试
                </button>
              </td>
            </tr>
            <tr v-else-if="!filteredRows.length">
              <td colspan="6" class="state">
                <template v-if="rows.length">这一步暂无待开通商户</template>
                <template v-else>
                  <span>没有待开通商户</span>
                  <span class="state__sub">驳回 / 已开业商户不在本队列（各有入口：商户管理）</span>
                </template>
              </td>
            </tr>
            <template v-else>
              <tr v-for="row in filteredRows" :key="String(row.merchantId)">
                <td>
                  <button type="button" class="rowlink ui-focusable" @click="openDetail(row)">{{ row.name }}</button>
                  <span class="mono sub block">{{ row.merchantNo }}</span>
                </td>
                <td>{{ row.contactName || '—' }}</td>
                <td><span class="sub num">{{ fmtDateTime(row.createdAt) }}</span></td>
                <td>
                  <div class="stepcell">
                    <span class="minibar" :aria-label="`第 ${row.currentStep} 步 · ${stepName(row.currentStep)}`">
                      <i
                        v-for="n in 6"
                        :key="n"
                        :class="{ on: n < row.currentStep, cur: n === row.currentStep }"
                      />
                    </span>
                    <span class="steptext">第 {{ row.currentStep }} 步 · {{ stepName(row.currentStep) }}</span>
                  </div>
                </td>
                <td class="blockcell">{{ row.blockingReason || '—' }}</td>
                <td>
                  <div class="ops">
                    <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="openDetail(row)">
                      详情
                    </button>
                    <button
                      v-if="auth.can('onboard:operate') && row.currentStep >= 4"
                      type="button"
                      class="btn btn--primary btn--sm ui-focusable"
                      :disabled="!!advancingId || !!storageError"
                      @click="doAdvance(row)"
                    >
                      {{ advancingId === String(row.merchantId) ? '推进中…' : advanceLabel(row.currentStep) }}
                    </button>
                    <button
                      v-if="auth.can('onboard:operate')"
                      type="button"
                      class="btn btn--danger-text btn--sm ui-focusable"
                      @click="openReject(row)"
                    >
                      驳回
                    </button>
                  </div>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
      <nav class="card__head" aria-label="开通队列分页">
        <span v-if="listLoading" role="status">当前筛选加载中…</span>
        <span v-else-if="listError" role="status">当前筛选加载失败，数量暂不可用</span>
        <span v-else>当前筛选共 {{ total }} 家 · 第 {{ page }} / {{ Math.max(1, Math.ceil(total / pageSize)) }} 页</span>
        <button class="btn btn--secondary btn--sm ui-focusable" :disabled="listLoading || listError || page <= 1" @click="loadList(page - 1)">上一页</button>
        <button class="btn btn--secondary btn--sm ui-focusable" :disabled="listLoading || listError || page * pageSize >= total" @click="loadList(page + 1)">下一页</button>
      </nav>
    </div>

    <!-- 详情抽屉 / 弹窗层 -->
    <DetailDrawer
      v-if="drawerRow"
      ref="drawerRef"
      :row="drawerRow"
      :advancing="!!advancingId || !!storageError"
      @close="drawerRow = null"
      @advance="doAdvance"
      @reject="openReject"
    />
    <RejectModal
      v-if="rejectTarget"
      :target="rejectTarget"
      @close="rejectTarget = null"
      @rejected="onRejected"
    />
    <NewMerchantModal v-if="createOpen" @close="createOpen = false" @created="onCreated" />
  </div>
</template>

<style scoped>
.ob-page {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}
.advance-status { padding: 16px 20px; }
.advance-status p { margin: 0 0 8px; }

/* ---------- 页头 ---------- */
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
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
  color: var(--n-700);
}

/* ---------- 卡片与筛选 chips ---------- */
.card {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-xs);
}
.card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px var(--card-pad);
  border-bottom: 1px solid var(--divider);
}
.chips {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 12px;
  border: 1px solid var(--n-300);
  border-radius: var(--r-pill);
  background: var(--card-bg);
  color: var(--n-700);
  font-size: var(--fs-caption);
  cursor: pointer;
  transition: background var(--dur-micro) var(--ease), border-color var(--dur-micro) var(--ease),
    color var(--dur-micro) var(--ease);
}
.chip:hover:not(.is-on) {
  background: var(--n-100);
}
.chip.is-on {
  /* 选中蓝底（视觉规范：可切换底色上的文字用 --n-700 / 选中态蓝阶） */
  background: var(--brand-50);
  border-color: var(--brand-300);
  color: var(--brand-700);
  font-weight: 600;
}
.chip__count {
  font-size: var(--fs-micro);
  opacity: 0.85;
}

/* ---------- 表格 ---------- */
.table-wrap {
  overflow-x: auto;
}
.table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-body-sm);
}
.table th {
  padding: 10px 14px;
  text-align: left;
  white-space: nowrap;
  background: var(--n-100);
  border-bottom: 1px solid var(--divider);
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-700);
}
.table td {
  padding: 12px 14px;
  border-bottom: 1px solid var(--divider);
  vertical-align: middle;
  color: var(--n-800);
}
.table tbody tr:hover {
  background: var(--n-50);
}
.table .ta-r {
  text-align: right;
}
.sub {
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.mono {
  font-family: var(--font-mono);
}
.block {
  display: block;
}
.blockcell {
  max-width: 280px;
  color: var(--n-700);
}
.rowlink {
  padding: 0;
  border: none;
  background: none;
  font-size: var(--fs-body-sm);
  font-weight: 600;
  color: var(--brand-700);
  cursor: pointer;
}
.rowlink:hover {
  text-decoration: underline;
}

/* 迷你六步进度条（点/块双编码之外的辅助图形，旁边始终伴随「第 X 步 · 名称」文字） */
.stepcell {
  display: flex;
  align-items: center;
  gap: 8px;
  white-space: nowrap;
}
.minibar {
  display: inline-flex;
  gap: 3px;
}
.minibar i {
  width: 12px;
  height: 5px;
  border-radius: 2px;
  background: var(--n-200);
}
.minibar i.on {
  background: var(--brand-500);
}
.minibar i.cur {
  background: var(--brand-500);
  outline: 1px solid var(--brand-700);
  outline-offset: 1px;
}
.steptext {
  font-size: var(--fs-caption);
  color: var(--n-700);
}

/* 操作列 */
.ops {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  justify-content: flex-end;
}

/* 加载 / 错误 / 空态 */
.state {
  padding: 40px 16px !important;
  text-align: center;
  color: var(--n-700);
  font-size: var(--fs-body-sm);
}
.state > * {
  vertical-align: middle;
}
.state .btn {
  margin-left: 12px;
}
.state__sub {
  display: block;
  margin-top: 4px;
  font-size: var(--fs-caption);
  color: var(--n-700);
}

/* 文字态危险按钮（驳回）：页面级 scoped 样式 */
.btn--danger-text {
  background: var(--card-bg);
  border-color: var(--danger-border);
  color: var(--danger-text);
}
.btn--danger-text:not(:disabled):hover {
  background: var(--danger-bg);
  border-color: var(--danger);
}
</style>
