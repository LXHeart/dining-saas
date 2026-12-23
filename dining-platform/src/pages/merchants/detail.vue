<script setup>
// 商户基础信息、当前合同只读投影与合法安全操作。
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, PencilLine, ShieldCheck } from 'lucide-vue-next'
import { ApiError, getToken } from '@/api/client.js'
import { useAuthStore } from '@/stores/auth.js'
import { useToastStore } from '@/stores/toast.js'
import { useConfirmStore } from '@/stores/confirm.js'
import { fmtDate, fmtDateTime, money, thousands } from '@/utils/format.js'
import {
  disableMerchant,
  editMerchant,
  enableMerchant,
  fetchMerchant,
  fetchMerchantStats,
  fetchPlans,
  fetchRecentLogs,
  parseLogJson,
  planName,
  statusMeta,
} from './api.js'
import ModalDialog from './components/ModalDialog.vue'
import EntitlementPanel from './components/EntitlementPanel.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()
const confirm = useConfirmStore()

/* ---------------- 加载（PM02 + PM09 + 按权限 PP01 / PL03） ---------------- */

const merchantId = computed(() => String(route.params.id || ''))

const merchant = ref(null)
const loading = ref(true)
const loadError = ref(false)
const stats = ref(null) // PM09
const plans = ref(null) // PP01（仅 plan:edit；失败置 null 走兜底字典）
const lastImp = ref(null) // PL03 里该商户最近一次代入记录（仅 platform:log:view）

let loadGeneration = 0
let disposed = false
let currentRequest = null
let editTarget = null, disableTarget = null
let confirming = false
function isCurrent(request) {
  return !!request && !disposed && request.generation === currentRequest?.generation && request.generation === loadGeneration
    && request.id === merchantId.value && request.session === auth.sessionVersion && request.token === getToken()
}
function captureTarget() {
  return isCurrent(currentRequest) && merchant.value && String(merchant.value.id) === currentRequest.id
    ? { request: currentRequest, merchant: { ...merchant.value } } : null
}
function targetCurrent(target) {
  return !!target && isCurrent(target.request) && String(merchant.value?.id) === target.request.id
}
function writeOptions(target) {
  return { onErrorToast: message => { if (targetCurrent(target)) toast.error(message) } }
}
function handleWriteError(target, error) {
  // ApiError 已按目标归属提示；失效目标的回执不再交给 Vue 的异步事件错误处理。
  // 当前目标的程序错误仍抛出，不能把未知缺陷当成已处理的请求失败。
  if (targetCurrent(target) && !(error instanceof ApiError)) throw error
}
function clearActions() {
  editOpen.value = false; disOpen.value = false; impOpen.value = false
  editBusy.value = false; disBusy.value = false
  editTarget = null; disableTarget = null
  if (confirming) { confirming = false; confirm.settle(false) }
}
async function confirmTarget(target, options) {
  if (!targetCurrent(target) || confirming) return false
  confirming = true
  try { return await confirm.ask(options) && targetCurrent(target) }
  finally { confirming = false }
}
async function load() {
  clearActions()
  const request = { generation: ++loadGeneration, id: merchantId.value, session: auth.sessionVersion, token: getToken() }
  currentRequest = request
  loading.value = true; loadError.value = false
  merchant.value = null; stats.value = null; plans.value = null; lastImp.value = null
  try {
    const result = await fetchMerchant(request.id)
    if (!isCurrent(request)) return
    if (!result) {
      toast.error('商户不存在')
      router.replace({ name: 'merchants' })
      return
    }
    if (String(result.id) !== request.id) throw new Error('商户详情与当前对象不一致')
    merchant.value = result
    try {
      const data = await fetchMerchantStats(request.id)
      if (isCurrent(request)) stats.value = data
    } catch { /* optional card remains unavailable */ }
    if (!isCurrent(request)) return
    if (auth.can('plan:edit')) {
      try {
        const data = await fetchPlans()
        if (isCurrent(request)) plans.value = data
      } catch { /* optional dictionary remains unavailable */ }
    }
    if (isCurrent(request)) await loadOpLogs(request)
  } catch {
    if (isCurrent(request)) loadError.value = true
  } finally {
    if (isCurrent(request)) loading.value = false
  }
}
async function loadOpLogs(request = currentRequest) {
  if (!isCurrent(request)) return
  lastImp.value = null
  if (!auth.can('platform:log:view')) return
  try {
    const logs = await fetchRecentLogs()
    if (isCurrent(request)) lastImp.value = (logs || []).find(log => String(log.merchantId) === request.id && log.module === 'merchant' && log.action === 'impersonate') || null
  } catch { /* optional history remains unavailable */ }
}
onMounted(load)
watch([merchantId, () => auth.sessionVersion], () => {
  ++loadGeneration; currentRequest = null; clearActions()
  merchant.value = null; stats.value = null; plans.value = null; lastImp.value = null
  if (merchantId.value && auth.loggedIn) load()
}, { flush: 'sync' })
onBeforeUnmount(() => { disposed = true; ++loadGeneration; currentRequest = null; clearActions() })

/* ---------------- 派生展示 ---------------- */

const m = computed(() => merchant.value || {})
const statusM = computed(() => statusMeta(m.value.status))
const region = computed(() => {
  const parts = [m.value.province, m.value.city, m.value.address].filter(Boolean)
  return parts.length ? parts.join(' ') : '—'
})

const curPlan = computed(() =>
  Array.isArray(plans.value) ? plans.value.find((p) => p.packageCode === m.value.planCode) || null : null,
)
const planLabel = computed(() => planName(m.value.planCode, plans.value))

/* ---------------- 编辑基本信息（PM04：仅 6 字段，diff 提交） ---------------- */

const EDIT_FIELDS = [
  { key: 'name', label: '商户名称', required: true },
  { key: 'shortName', label: '简称' },
  { key: 'contactName', label: '联系人' },
  { key: 'province', label: '省份' },
  { key: 'city', label: '城市' },
  { key: 'address', label: '详细地址' },
]

const editOpen = ref(false)
const editForm = ref({})
const editErr = ref('')
const editBusy = ref(false)

function openEdit() {
  editTarget = captureTarget()
  if (!editTarget || !auth.can('merchant:edit')) return
  const src = editTarget.merchant
  editForm.value = {}
  EDIT_FIELDS.forEach((f) => {
    editForm.value[f.key] = src[f.key] || ''
  })
  editErr.value = ''
  editOpen.value = true
}

async function submitEdit() {
  const target = editTarget
  if (!targetCurrent(target) || editBusy.value || !auth.can('merchant:edit')) return
  const body = {}
  for (const f of EDIT_FIELDS) {
    const v = String(editForm.value[f.key] ?? '').trim()
    if (f.required && !v) {
      editErr.value = '商户名称不能为空'
      return
    }
    if (v !== String(target.merchant[f.key] || '')) body[f.key] = v // 只提交改动（部分更新语义）
  }
  if (!Object.keys(body).length) {
    editOpen.value = false
    toast.info('没有需要保存的修改') // 空提交无害（F-03 验收）
    return
  }
  editBusy.value = true
  try {
    await editMerchant(target.request.id, body, writeOptions(target))
    if (!targetCurrent(target)) return // PM04
    editOpen.value = false
    toast.success('商户信息已保存')
    await load()
  } catch (error) {
    handleWriteError(target, error)
  } finally {
    if (targetCurrent(target)) editBusy.value = false
  }
}

/* ---------------- 高危操作：停用 / 启用（PM05 / PM06） ---------------- */

const disOpen = ref(false)
const disReason = ref('')
const disErr = ref('')
const disBusy = ref(false)

function askDisable() {
  disableTarget = captureTarget()
  if (!disableTarget || !auth.can('merchant:disable')) return
  disReason.value = ''
  disErr.value = ''
  disOpen.value = true
}

async function submitDisable() {
  const target = disableTarget
  if (!targetCurrent(target) || disBusy.value || !auth.can('merchant:disable')) return
  const reason = disReason.value.trim()
  if (!reason) {
    disErr.value = '停用必须填写原因（将写入商户备注并展示给商户侧）'
    return
  }
  const ok = await confirmTarget(target, {
    title: `停用商户「${target.merchant.name}」`,
    body:
      `商户将立即无法登录商户后台（数据保留不删除，可重新启用）。\n` +
      `停用原因将写入备注：${reason}`,
    confirmText: '确认停用',
    danger: true,
  })
  if (!ok) return
  disBusy.value = true
  try {
    await disableMerchant(target.request.id, reason, writeOptions(target))
    if (!targetCurrent(target)) return // PM05
    disOpen.value = false
    toast.success(`已停用「${target.merchant.name}」，原因已写入备注`)
    await load()
  } catch (error) {
    handleWriteError(target, error)
  } finally {
    if (targetCurrent(target)) disBusy.value = false
  }
}

async function askEnable() {
  const target = captureTarget()
  if (!target || !auth.can('merchant:disable')) return
  const ok = await confirmTarget(target, {
    title: `启用商户「${target.merchant.name}」`,
    body:
      `商户状态将恢复允许访问，服务资格仍以当前合同为准，不会自动续期。\n` +
      `原停用原因（备注）不会自动清除${target.merchant.remark ? `（当前备注：「${target.merchant.remark}」）` : ''}，需要时请在编辑中处理。`,
    confirmText: '确认启用',
    danger: true,
  })
  if (!ok) return
  try {
    await enableMerchant(target.request.id, writeOptions(target))
    if (!targetCurrent(target)) return // PM06
    toast.success(`已启用「${target.merchant.name}」`)
    await load()
  } catch (error) {
    handleWriteError(target, error)
  }
}

/* ---------------- 代入查看（PM10，权限 merchant:impersonate） ---------------- */

const impOpen = ref(false)
function askImpersonate() {
  if (captureTarget() && auth.can('merchant:impersonate')) impOpen.value = true
}

const lastImpReason = computed(() => {
  const after = parseLogJson(lastImp.value?.afterJson)
  return after && typeof after.reason === 'string' ? after.reason : '—'
})

function backToList() {
  router.push({ name: 'merchants' })
}
</script>

<template>
  <div class="d-page">
    <!-- 加载 / 错误 -->
    <div v-if="loading" class="d-state">加载中…</div>
    <div v-else-if="loadError || !merchant" class="d-state">
      <p>详情加载失败。</p>
      <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="load">重试</button>
    </div>

    <template v-else>
      <!-- 页头：返回 + 名称/编号 + 状态/套餐/临期 Tag + 操作 -->
      <div class="d-head">
        <button type="button" class="btn btn--secondary btn--sm ui-focusable d-back" @click="backToList">
          <ArrowLeft :size="14" aria-hidden="true" />
          返回
        </button>
        <div class="d-head__main">
          <h2 class="d-title">
            {{ m.name }}
            <span class="d-no">{{ m.merchantNo }}</span>
          </h2>
          <div class="d-tags">
            <span class="tag" :class="statusM.tag">{{ statusM.label }}</span>
            <span class="tag">历史套餐：{{ planLabel }}</span>

          </div>
        </div>
        <div class="d-head__actions">
          <RouterLink :to="`/merchants/${merchantId}/pay-materials`" class="btn btn--secondary ui-focusable">收款审核截图</RouterLink>
          <button
            v-if="auth.can('merchant:impersonate') && m.status === 1"
            type="button"
            class="btn btn--secondary ui-focusable"
            @click="askImpersonate"
          >
            <ShieldCheck :size="15" aria-hidden="true" />
            支持会话未启用
          </button>
          <button
            v-if="auth.can('merchant:edit')"
            type="button"
            class="btn btn--primary ui-focusable"
            @click="openEdit"
          >
            <PencilLine :size="15" aria-hidden="true" />
            编辑信息
          </button>
        </div>
      </div>

      <!-- 备注（停用 / 驳回原因存放于此，F-03 分册） -->
      <div v-if="m.remark" class="d-remark" role="note">
        <b>备注</b>{{ m.remark }}（停用 / 驳回原因存放于此；启用后不会自动清除）
      </div>

      <div class="d-grid">
        <!-- 左列 -->
        <div class="d-col">
          <!-- 基本信息 -->
          <section class="d-card">
            <header class="d-card__head">
              <h3>基本信息</h3>
              <span class="d-hint">商户编号、状态及服务合同在此只读</span>
            </header>
            <dl class="d-kv">
              <dt>商户编号</dt>
              <dd class="d-mono">{{ m.merchantNo }}</dd>
              <dt>商户名称</dt>
              <dd>{{ m.name || '—' }}</dd>
              <dt>简称</dt>
              <dd>{{ m.shortName || '—' }}</dd>
              <dt>联系人</dt>
              <dd>{{ m.contactName || '—' }}</dd>
              <dt>地区</dt>
              <dd>{{ region }}</dd>
              <dt>创建时间</dt>
              <dd><span class="num">{{ fmtDateTime(m.createdAt) }}</span></dd>
              <dt>更新时间</dt>
              <dd><span class="num">{{ fmtDateTime(m.updatedAt) }}</span></dd>
            </dl>
          </section>

          <!-- 经营数据（PM09） -->
          <section class="d-card">
            <header class="d-card__head">
              <h3>经营数据</h3>
              <span class="d-hint">PM09 · 只给聚合数</span>
            </header>
            <template v-if="stats">
              <div class="d-stats">
                <div class="d-stat">
                  <span class="d-stat__label">净营业额 30d</span>
                  <span class="d-stat__value num">¥{{ money(stats.gmv30d, { thousands: true }) }}</span>
                </div>
                <div class="d-stat">
                  <span class="d-stat__label">订单数 30d</span>
                  <span class="d-stat__value num">{{ thousands(stats.orderCount30d) }}</span>
                </div>
                <div class="d-stat">
                  <span class="d-stat__label">会员总数</span>
                  <span class="d-stat__value num">{{ thousands(stats.memberTotal) }}</span>
                </div>
              </div>
              <dl class="d-kv d-kv--tight">
                <dt>累计净营业额</dt>
                <dd class="num">¥{{ money(stats.gmvTotal, { thousands: true }) }}</dd>
                <dt>累计订单</dt>
                <dd class="num">{{ thousands(stats.orderCountTotal) }}</dd>
                <dt>门店数</dt>
                <dd class="num">{{ thousands(stats.shopCount) }}</dd>
                <dt>子账号数</dt>
                <dd class="num">{{ thousands(stats.staffCount) }}</dd>
              </dl>
              <p class="d-foot">净口径与商户端营业额同源（剔除已退款、按支付时间统计）；平台支持会话尚未启用。</p>
            </template>
            <div v-else class="d-empty">经营数据暂不可用（该商户可能尚未开业，或加载失败）。</div>
          </section>
        </div>

        <!-- 右列 -->
        <div class="d-col">
          <EntitlementPanel :merchant-id="merchantId" />
          <section class="d-card">
            <header class="d-card__head"><h3>历史套餐参考</h3></header>
            <dl class="d-kv"><dt>历史套餐</dt><dd>{{ planLabel }} · {{ m.planCode || '未指定' }}</dd><dt>历史到期记录</dt><dd>{{ m.expireAt ? fmtDate(m.expireAt) : '未配置' }}</dd></dl>
            <p class="d-foot">这些历史字段不代表当前有效权益。旧套餐变更和功能开关写入已关闭。</p>
          </section>

          <!-- 高危操作 -->
          <section class="d-card d-card--danger">
            <header class="d-card__head">
              <h3 class="d-danger-title">高危操作</h3>
            </header>
            <div class="d-danger-body">
              <template v-if="m.status === 1 || m.status === 3">
                <button
                  v-if="auth.can('merchant:disable')"
                  type="button"
                  class="btn btn--secondary d-danger-btn ui-focusable"
                  @click="askDisable"
                >
                  停用商户（填写原因，数据保留不删除）
                </button>
                <p v-else class="d-hint">当前账号无停用权限。</p>
              </template>
              <template v-else-if="m.status === 0">
                <button
                  v-if="auth.can('merchant:disable')"
                  type="button"
                  class="btn btn--secondary d-danger-btn ui-focusable"
                  @click="askEnable"
                >
                  启用商户
                </button>
                <p v-else class="d-hint">当前账号无启用权限。</p>
              </template>
              <p v-else class="d-hint">待开通商户的停用 / 启用走开通流程的「驳回 / 重新启用」。</p>

              <template v-if="auth.can('merchant:impersonate')">
                <p class="d-hint d-imp-note">
                  平台支持会话尚未启用，当前无法代入商户后台。历史代入记录可按日志权限查询。
                </p>

                <p v-if="lastImp" class="d-hint d-imp-last">
                  最近一次代入：<span class="num">{{ fmtDateTime(lastImp.createdAt) }}</span> ·
                  原因：{{ lastImpReason }} · 操作人 #<span class="num">{{ lastImp.userId }}</span> · IP
                  <span class="d-mono">{{ lastImp.ip || '—' }}</span>
                </p>
                <p v-else-if="auth.can('platform:log:view')" class="d-hint d-imp-last">
                  最近 50 条操作日志内无该商户的代入记录。
                </p>
              </template>
            </div>
          </section>
        </div>
      </div>
    </template>

    <!-- 编辑基本信息（PM04：仅 6 字段，diff 提交，空提交无害） -->
    <ModalDialog
      v-if="editOpen"
      title="编辑商户信息"
      confirm-text="保存修改"
      :busy="editBusy"
      :wide="true"
      @cancel="editOpen = false"
      @confirm="submitEdit"
    >
      <p class="d-note">
        仅以下 6 个字段可编辑；此处不会调整服务合同、功能权益或服务期。
        未修改的字段不会提交（部分更新语义）；清空输入框会提交空串，即清空该字段。
      </p>
      <div class="d-form">
        <label v-for="f in EDIT_FIELDS" :key="f.key" class="d-field" :class="{ 'd-field--full': f.key === 'address' }">
          <span>{{ f.label }} <em v-if="f.required" class="d-req">*</em></span>
          <input v-model="editForm[f.key]" type="text" class="d-input ui-focusable" :aria-label="f.label" />
        </label>
      </div>
      <span v-if="editErr" class="d-err" role="alert">{{ editErr }}</span>
    </ModalDialog>



    <!-- 停用（必填原因 → 骨架二次确认） -->
    <ModalDialog
      v-if="disOpen"
      :title="`停用商户「${m.name}」`"
      confirm-text="下一步"
      :danger="true"
      :busy="disBusy"
      @cancel="disOpen = false"
      @confirm="submitDisable"
    >
      <p class="d-note">商户将立即无法登录商户后台，数据全部保留、不会删除（停用 ≠ 删除，可重新启用）。</p>
      <label class="d-field">
        <span>停用原因 <em class="d-req">*</em></span>
        <input
          v-model="disReason"
          type="text"
          class="d-input ui-focusable"
          placeholder="必填，将写入商户备注并展示给商户侧（如：因安全原因停用，等待核查）"
          :aria-invalid="!!disErr"
        />
        <span v-if="disErr" class="d-err" role="alert">{{ disErr }}</span>
      </label>
    </ModalDialog>

    <!-- 关闭状态说明；不发送代入请求或保存商户凭证。 -->
    <ModalDialog v-if="impOpen" title="平台支持会话尚未启用" hide-actions>
      <p class="d-note">当前无法代入商户后台。支持会话的授权范围与有效期完成接入后才会开放。</p>
      <template #foot>
        <button type="button" class="btn btn--secondary ui-focusable" @click="impOpen = false">知道了</button>
      </template>
    </ModalDialog>
  </div>
</template>

<style scoped>
.d-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.d-state {
  padding: 48px 16px;
  text-align: center;
  color: var(--n-700);
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
}

/* ---------- 页头 ---------- */
.d-head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}
.d-back {
  margin-top: 4px;
}
.d-head__main {
  flex: 1;
  min-width: 0;
}
.d-title {
  margin: 0;
  font-size: var(--fs-title-page);
  font-weight: 600;
  color: var(--n-900);
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.d-no {
  font-family: var(--font-mono);
  font-size: var(--fs-body-sm);
  font-weight: 400;
  color: var(--n-700);
}
.d-tags {
  display: flex;
  gap: 8px;
  margin-top: 8px;
  flex-wrap: wrap;
}
.d-head__actions {
  display: flex;
  gap: 10px;
  margin-top: 4px;
}

/* ---------- 备注横幅（停用/驳回原因） ---------- */
.d-remark {
  padding: 10px 14px;
  border-radius: var(--r-sm);
  background: var(--warning-bg);
  border: 1px solid var(--warning-border);
  color: var(--warning-text);
  font-size: var(--fs-caption);
  line-height: 1.6;
}
.d-remark b {
  margin-right: 8px;
}

/* ---------- 双列网格 ---------- */
.d-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
  align-items: start;
}
.d-col {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}
@media (max-width: 1024px) {
  .d-grid {
    grid-template-columns: 1fr;
  }
}

/* ---------- 卡片 ---------- */
.d-card {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-xs);
  padding: var(--card-pad);
}
.d-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}
.d-card__head h3 {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.d-card__foot {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
.d-hint {
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.d-hint--inline {
  display: inline;
  margin-left: 4px;
}
.d-foot {
  margin: 14px 0 0;
  padding-top: 10px;
  border-top: 1px solid var(--divider);
  font-size: var(--fs-caption);
  color: var(--n-700);
  line-height: 1.6;
}
.d-empty {
  padding: 20px 0;
  text-align: center;
  color: var(--n-700);
  font-size: var(--fs-body-sm);
}

/* ---------- kv 列表 ---------- */
.d-kv {
  display: grid;
  grid-template-columns: 88px 1fr;
  gap: 10px 16px;
  margin: 0;
  font-size: var(--fs-body-sm);
}
.d-kv dt {
  color: var(--n-700);
}
.d-kv dd {
  margin: 0;
  color: var(--n-800);
  word-break: break-all;
}
.d-kv--tight {
  margin-top: 14px;
}
.d-mono {
  font-family: var(--font-mono);
  font-size: var(--fs-caption);
}

/* ---------- 经营数据 ---------- */
.d-stats {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
}
.d-stat {
  padding: 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--n-50);
}
.d-stat__label {
  display: block;
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.d-stat__value {
  display: block;
  margin-top: 4px;
  font-size: 20px;
  font-weight: 600;
  color: var(--n-900);
}

/* ---------- 功能开关 ---------- */
.d-features {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.d-feature {
  display: flex;
  align-items: center;
  gap: 12px;
  cursor: pointer;
}
.d-feature__name {
  flex: 1;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
.d-feature__tag {
  height: 20px;
  padding: 0 8px;
  font-size: var(--fs-micro);
  margin-left: 6px;
}
/* 开关（原生 checkbox 外观重绘：圆点+轨道，颜色双编码由文字/标记承担） */
.d-switch {
  appearance: none;
  flex: none;
  width: 36px;
  height: 20px;
  border-radius: var(--r-pill);
  background: var(--n-200);
  position: relative;
  cursor: pointer;
  transition: background var(--dur-micro) var(--ease);
  margin: 0;
}
.d-switch::after {
  content: '';
  position: absolute;
  left: 2px;
  top: 2px;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--card-bg);
  box-shadow: var(--sh-xs);
  transition: transform var(--dur-micro) var(--ease);
}
.d-switch:checked {
  background: var(--success);
}
.d-switch:checked::after {
  transform: translateX(16px);
}
.d-switch:disabled {
  background: var(--ui-disabled-bg);
  cursor: not-allowed;
}
.d-switch:disabled:checked {
  background: var(--n-300); /* 禁用但开启：灰轨道+右侧滑块，状态仍可读 */
}

/* ---------- 高危操作卡 ---------- */
.d-card--danger {
  border-color: var(--danger-border);
}
.d-danger-title {
  color: var(--danger-text);
}
.d-danger-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.d-danger-btn {
  justify-content: flex-start;
  color: var(--danger-text);
  border-color: var(--danger-border);
}
.d-danger-btn:hover:not(:disabled) {
  background: var(--danger-bg);
  border-color: var(--danger-border);
  color: var(--danger-text);
}
.d-imp-note {
  border-top: 1px solid var(--divider);
  padding-top: 10px;
  line-height: 1.6;
}
.d-imp-last {
  line-height: 1.6;
}

/* ---------- 弹窗表单 ---------- */
.d-note {
  margin: 0 0 12px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
  line-height: 1.6;
}
.d-form {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px 16px;
}
.d-field {
  display: block;
}
.d-field--full {
  grid-column: 1 / -1;
}
.d-field > span:first-child {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-700);
}
.d-input {
  width: 100%;
  height: var(--h-control);
  padding: 0 12px;
  border: 1px solid var(--n-300);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  font-size: var(--fs-body);
}
.d-input::placeholder {
  color: var(--n-500);
}
.d-input:hover:not(:disabled) {
  border-color: var(--n-400);
}
.d-input:focus {
  border-color: var(--brand-500);
}
.d-req {
  color: var(--danger-text);
  font-style: normal;
}
.d-err {
  display: block;
  margin-top: 8px;
  font-size: var(--fs-caption);
  color: var(--danger-text);
}
.d-lines {
  margin: 12px 0 0;
  padding-left: 18px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
  line-height: 1.8;
}
.d-imp-result {
  margin: 0 0 8px;
  font-size: var(--fs-title-card);
  color: var(--n-900);
}
@media (max-width: 640px) {
  .d-head { display: grid; grid-template-columns: auto minmax(0, 1fr); align-items: start; }
  .d-back { white-space: nowrap; min-height: 44px; margin: 0; }
  .d-head__main { grid-column: 2; }
  .d-head__actions { grid-column: 1 / -1; margin: 0; flex-wrap: wrap; }
  .d-head__actions .btn { min-height: 44px; white-space: nowrap; }
  .d-title { overflow-wrap: anywhere; line-height: 1.5; }
  .d-card__head { align-items: flex-start; flex-direction: column; gap: 6px; }
  .d-stats { grid-template-columns: 1fr; }
}
</style>
