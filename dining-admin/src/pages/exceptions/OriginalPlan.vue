<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { UiButton } from '@/components/ui/index.js'
import { useExceptionContext } from './context.js'
import { originalAction, checkedPlan, planOperations, systemRefundAction, checkedSystemPlan, systemPlanActions, refundStatusLabel, channelStatusLabel, fen, count, label, persist, clone } from './model.js'
const props = defineProps({ source: { type: Object, required: true }, caseNo: { type: String, required: true } }), emit = defineEmits(['refreshed'])
const context = useExceptionContext(), api = context.api, route = useRoute(), router = useRouter()
const action = computed(() => context.can('refund') ? originalAction(props.source) : null)
const systemAction = computed(() => context.can('refund') && !context.platform ? systemRefundAction(props.source) : null)
const systemPlan = ref(null), systemBusy = ref(false), systemError = ref(''), systemMessage = ref(''), systemReview = ref(null), systemPending = ref(null)
const systemOps = computed(() => systemPlanActions(systemPlan.value).map(row => row.action))
const plan = ref(null), busy = ref(false), error = ref(''), message = ref(''), review = ref(null), cashConfirmed = ref(false), pending = ref(null)
const adjustment = computed(() => props.source.allowedActions?.find(item => item.action === 'OPEN_ORIGINAL_ADJUSTMENT' && item.method === 'GET' && item.businessNo && item.path === `/admin/member/asset-adjustments/${item.businessNo}`))
let generation = 0, disposed = false
const state = () => `${generation}:${props.caseNo}:${props.source.sourceType}:${props.source.sourceId}:${props.source.businessNo}:${context.snapshot()}`
const current = captured => !disposed && state() === captured
const key = () => `exception-original-plan:v1:${context.identity()}:${props.caseNo}`
const reviewPanel = ref(null)
const amounts = { refundAmount: '退款合计', wxpayAmount: '微信原路退回', storedPrincipalAmount: '储值本金', storedGiftAmount: '储值赠送金', pointAmount: '积分抵现金额', cashAmount: '现金交付', confirmedCashAmount: '已确认现金' }
function hydrate() {
  systemPlan.value = null; systemBusy.value = false; systemReview.value = null; systemPending.value = null; systemError.value = ''; systemMessage.value = ''
  generation++; busy.value = false; review.value = null; cashConfirmed.value = false; error.value = ''; message.value = ''; plan.value = action.value ? props.source.originalPlan : null; pending.value = null
  try {
    const raw = sessionStorage.getItem(key())
    if (raw) {
      const value = JSON.parse(raw)
      if (!action.value || value.refundNo !== action.value.businessNo || !['start','confirm','refresh'].includes(value.operation) || !Number.isSafeInteger(value.planVersion)) throw Error('保存的原计划请求需核对，请保留记录')
      pending.value = value; message.value = '已恢复原计划请求，请先读取原计划；不会自动再次交付现金'
    }
  } catch (value) { error.value = value.message }
  if (systemAction.value) {
    try {
      const raw = sessionStorage.getItem(systemKey())
      if (raw) {
        const value = JSON.parse(raw)
        if (value.refundNo !== systemAction.value.businessNo || !['refresh','recover'].includes(value.operation) || !Number.isSafeInteger(value.planVersion) || value.planVersion < 1) throw Error('保存的系统原退款请求需核对，请保留记录')
        systemPending.value = value
      }
    } catch (value) { systemError.value = value.message; return }
    readSystem()
  }
}
watch(() => `${props.caseNo}:${props.source.sourceType}:${props.source.sourceId}:${props.source.businessNo}:${context.snapshot()}:${props.source.sourceVersion}:${JSON.stringify(props.source.allowedActions)}`, hydrate, { immediate: true, flush: 'sync' })
async function fresh(captured) {
  const source = await api.source(props.source.sourceType, props.source.sourceId)
  if (!current(captured)) return null
  const verified = context.can('refund') ? originalAction(source) : null
  if (!verified || verified.businessNo !== action.value?.businessNo) throw Object.assign(Error('当前原操作者权限已变化，请刷新工单'), { code: 2003 })
  const result = checkedPlan(await api.originalPlan(verified.businessNo), verified)
  if (!current(captured)) return null
  plan.value = result
  return { value: result, action: verified, allowed: source.originalPlan?.allowedOperations || [] }
}
function reconciled(value, intent) {
  if (value.refundNo !== intent.refundNo || value.planVersion !== intent.planVersion) return false
  if (intent.operation === 'start') return ['HANDOVER_PENDING','CONFIRMED','COMPLETED'].includes(value.executionPhase)
  if (intent.operation === 'confirm') return !!value.confirmedAt && value.confirmedCashAmount === intent.body.confirmedCashAmount
  return true // refresh only queries the same original channel intention
}
async function read() {
  if (busy.value || !action.value) return
  const captured = state(); busy.value = true; error.value = ''; review.value = null; cashConfirmed.value = false
  try {
    const result = await fresh(captured)
    if (!result || !current(captured)) return
    if (pending.value && reconciled(result.value, pending.value)) { persist(key(), null); pending.value = null; message.value = '已读取原计划当前事实；未发起新的资金意图' }
    else if (pending.value) message.value = '原操作仍未确认，可在核对原版本与原现金交付事实后恢复原操作'
  } catch (value) { if (current(captured)) { error.value = value.message; if ([2001,2002,2003,2004].includes(value.code)) plan.value = null } }
  finally { if (current(captured)) busy.value = false }
}
async function prepare(operation) {
  if (busy.value || !action.value || pending.value || !['start','confirm','refresh'].includes(operation)) return
  const captured = state(); busy.value = true; error.value = ''; cashConfirmed.value = false
  try {
    const result = await fresh(captured)
    if (!result || !current(captured)) return
    if (!result.allowed.includes(operation.toUpperCase()) || !planOperations(result.value).includes(operation.toUpperCase())) throw Error('原计划阶段已变化，请按最新状态核对')
    review.value = { operation, refundNo: result.value.refundNo, planVersion: result.value.planVersion, cashAmount: result.value.cashAmount, captured, body: operation === 'refresh' ? null : operation === 'start' ? { planVersion: result.value.planVersion } : { planVersion: result.value.planVersion, confirmedCashAmount: result.value.cashAmount, cashRefundConfirmed: result.value.cashAmount > 0 } }
    await nextTick(); reviewPanel.value?.focus()
  } catch (value) { if (current(captured)) error.value = value.message }
  finally { if (current(captured)) busy.value = false }
}
async function execute(recover = false) {
  const candidate = recover ? pending.value : review.value
  if (busy.value || !candidate || !action.value || (!recover && !current(candidate.captured))) return
  if (!recover && candidate.operation === 'confirm' && candidate.cashAmount > 0 && !cashConfirmed.value) { error.value = '请独立确认已按原计划交付现金'; return }
  const captured = state(); busy.value = true; error.value = ''
  try {
    const latest = await fresh(captured)
    if (!latest || !current(captured)) return
    if (recover && reconciled(latest.value, candidate)) { persist(key(), null); pending.value = null; message.value = '原操作已有业务事实，无需重复执行'; return }
    if (latest.value.planVersion !== candidate.planVersion || latest.value.cashAmount !== candidate.cashAmount || !latest.allowed.includes(candidate.operation.toUpperCase()) || !planOperations(latest.value).includes(candidate.operation.toUpperCase())) { review.value = null; throw Error('原计划版本、分摊或阶段已变化，禁止沿旧确认提交，请读取原计划') }
    if (!recover) { const { captured: unused, ...intent } = candidate; persist(key(), intent); pending.value = clone(intent); review.value = null }
    const intent = clone(pending.value)
    const value = await api.originalPlanAction(intent.refundNo, intent.operation, intent.body || undefined)
    if (!current(captured)) return
    plan.value = checkedPlan(value, latest.action)
    if (reconciled(value, intent)) { persist(key(), null); pending.value = null; cashConfirmed.value = false; message.value = '原计划处理已返回，业务状态见摘要；请回工单再次核证'; emit('refreshed') }
    else message.value = '原计划仍在处理，请先读取原计划；勿重复交付现金'
  } catch (value) { if (current(captured)) { error.value = value.message || '结果未知，请保留原计划请求并查询'; if ([2001,2002,2003,2004].includes(value.code)) { plan.value = null; review.value = null } } }
  finally { if (current(captured)) busy.value = false }
}
function systemKey() { return `exception-system-plan:v1:${context.identity()}:${props.source.sourceType}:${props.source.sourceId}:${systemAction.value?.businessNo || ''}` }
async function freshSystem(captured) {
  const source = await api.source(props.source.sourceType, props.source.sourceId)
  if (!current(captured)) return null
  const verified = context.can('refund') && !context.platform ? systemRefundAction(source) : null
  if (!verified || verified.businessNo !== systemAction.value?.businessNo) throw Object.assign(Error('当前系统原退款入口或退款权限已变化，请刷新原来源'), { code: 2003 })
  const result = checkedSystemPlan(await api.systemPlan(verified.businessNo), verified)
  if (!current(captured)) return null
  systemPlan.value = result
  return result
}
function failSystem(value) {
  systemError.value = value.message || '系统原退款结果未知，请读取原号核对'
  systemReview.value = null
  // A failed fresh read cannot leave a previously permitted money action clickable.
  systemPlan.value = null
}
function acceptSystemRead(value) {
  if (systemPending.value) { persist(systemKey(), null); systemPending.value = null }
  systemMessage.value = value.origin === 'LEGACY_UNVERIFIED' ? '历史来源证据不足，仅展示诊断信息。' : '已读取原退款当前事实；渠道受理或处理中均不代表退款到账。'
}
async function readSystem() {
  if (systemBusy.value || !systemAction.value) return
  const captured = state(); systemBusy.value = true; systemError.value = ''; systemReview.value = null
  try {
    const value = await freshSystem(captured)
    if (value && current(captured)) acceptSystemRead(value)
  } catch (value) { if (current(captured)) failSystem(value) }
  finally { if (current(captured)) systemBusy.value = false }
}
async function prepareSystem() {
  if (systemBusy.value || !systemAction.value || systemPending.value) return
  const captured = state(); systemBusy.value = true; systemError.value = ''; systemReview.value = null
  try {
    const value = await freshSystem(captured)
    if (!value || !current(captured)) return
    if (!systemPlanActions(value).some(row => row.action === 'RECOVER')) throw Error('当前原计划不允许恢复，请核对最新状态及受阻原因')
    systemReview.value = { refundNo: value.refundNo, orderNo: value.orderNo, planVersion: value.planVersion, refundAmount: value.refundAmount, captured }
    await nextTick(); reviewPanel.value?.focus()
  } catch (value) { if (current(captured)) failSystem(value) }
  finally { if (current(captured)) systemBusy.value = false }
}
async function executeSystem(operation) {
  if (systemBusy.value || !systemAction.value || systemPending.value || !['refresh','recover'].includes(operation)) return
  const candidate = systemReview.value
  if (operation === 'recover' && (!candidate || !current(candidate.captured))) return
  const captured = state(); systemBusy.value = true; systemError.value = ''
  try {
    const latest = await freshSystem(captured)
    if (!latest || !current(captured)) return
    if (!systemPlanActions(latest).some(row => row.action === operation.toUpperCase())) throw Error('当前原计划不允许此操作，请按最新状态核对')
    if (operation === 'recover' && (candidate.planVersion !== latest.planVersion || candidate.orderNo !== latest.orderNo || candidate.refundAmount !== latest.refundAmount)) throw Error('原系统计划版本或金额已变化，请重新核对后确认')
    const intent = { refundNo: latest.refundNo, operation, planVersion: latest.planVersion }
    persist(systemKey(), intent); systemPending.value = intent; systemReview.value = null
    const value = await api.systemPlanAction(intent.refundNo, operation, intent.planVersion)
    if (!current(captured)) return
    systemPlan.value = checkedSystemPlan(value, systemAction.value)
    acceptSystemRead(systemPlan.value); emit('refreshed')
  } catch (value) {
    if (!current(captured)) return
    failSystem(value)
    if (systemPending.value && ![2001,2002,2003,2004].includes(value.code)) {
      // Unknown writes are followed only by GETs of the same source and original number.
      try {
        const latest = await freshSystem(captured)
        if (latest && current(captured)) { acceptSystemRead(latest); systemError.value = ''; systemMessage.value = '上次操作响应未确认，已按原退款号回读当前状态；未自动重发。' }
      } catch (readError) { if (current(captured)) failSystem(readError) }
    }
  } finally { if (current(captured)) systemBusy.value = false }
}
function tableEntry() {
  if (action.value?.presentation !== 'TABLE_REFUND_PAGE' || busy.value) return
  router.push({ path: `/table/${action.value.tableId}/refund`, query: { refundNo: action.value.businessNo, exceptionReturn: route.fullPath } })
}
onBeforeUnmount(() => { disposed = true; generation++ })
</script>
<template>
  <section v-if="action || systemAction || adjustment" class="ex-subsection">
    <h3>原业务恢复入口</h3>
    <UiButton v-if="adjustment" class="ex-button" @click="router.push({path: `/member/asset-adjustments/${encodeURIComponent(adjustment.businessNo)}`, query: { exceptionReturn: route.fullPath }})">查看原资产调整 {{ adjustment.businessNo }}</UiButton>
    <section v-if="systemAction" aria-label="系统原退款" class="ex-system-plan">
      <h3>系统原退款 · {{ systemAction.businessNo }}</h3>
      <p>按原订单、原退款号核对渠道状态；恢复沿用系统已建立的退款义务。</p>
      <p v-if="systemBusy" class="ex-note" role="status">正在核对系统原退款…</p>
      <p v-if="systemError" class="ex-error" role="alert">{{ systemError }}</p>
      <p v-if="systemMessage" class="ex-note" role="status">{{ systemMessage }}</p>
      <dl v-if="systemPlan" class="ex-grid"><div><dt>来源</dt><dd>{{ systemPlan.origin === 'SYSTEM_LATE_PAYMENT' ? '迟到支付自动补偿' : '历史来源待核实' }}</dd></div><div><dt>原订单 / 原退款号</dt><dd>{{ systemPlan.orderNo }} / {{ systemPlan.refundNo }}</dd></div>
        <template v-if="systemPlan.origin === 'SYSTEM_LATE_PAYMENT'"><div><dt>原计划阶段 / 资金状态</dt><dd>{{ label(systemPlan.executionPhase) }} / {{ refundStatusLabel(systemPlan.status) }}</dd></div><div><dt>渠道真实状态</dt><dd>{{ channelStatusLabel(systemPlan.channelStatus) }}</dd></div><div><dt>原计划版本</dt><dd>{{ systemPlan.planVersion }}</dd></div><div><dt>原退款合计</dt><dd class="ex-money">{{ fen(systemPlan.refundAmount) }}</dd></div><div><dt>微信原路退回</dt><dd class="ex-money">{{ fen(systemPlan.wxpayAmount) }}</dd></div></template>
      </dl>
      <ul v-if="systemPlan?.blockedReasons.length"><li v-for="reason in systemPlan.blockedReasons" :key="reason">{{ reason }}</li></ul>
      <p v-if="systemPending" class="ex-note">原操作 {{ systemPending.operation === 'recover' ? '恢复' : '渠道查询' }} · {{ systemPending.refundNo }} · v{{ systemPending.planVersion }} 待核对，请读取原号。</p>
      <div class="ex-actions"><UiButton class="ex-button" :disabled="systemBusy" @click="readSystem">读取系统原退款</UiButton><UiButton v-if="systemOps.includes('REFRESH')" class="ex-button" :disabled="systemBusy || !!systemPending" @click="executeSystem('refresh')">查询原渠道结果</UiButton><UiButton v-if="systemOps.includes('RECOVER')" class="ex-button ex-primary" :disabled="systemBusy || !!systemPending" @click="prepareSystem">核对并恢复原系统退款</UiButton></div>
      <section v-if="systemReview" ref="reviewPanel" tabindex="-1" class="ex-card ex-review"><h3>确认恢复原系统退款</h3><p>原订单 {{ systemReview.orderNo }} · 原退款 {{ systemReview.refundNo }} · v{{ systemReview.planVersion }} · {{ fen(systemReview.refundAmount) }}</p><p>沿原退款号恢复，结果以渠道查询或回调核对为准。</p><div class="ex-actions"><UiButton class="ex-button" :disabled="systemBusy" @click="systemReview = null">取消</UiButton><UiButton class="ex-button ex-primary" :disabled="systemBusy" @click="executeSystem('recover')">确认恢复原系统退款</UiButton></div></section>
    </section>
    <template v-if="action && !systemAction">
      <p>原退款 {{ action.businessNo }}。每次恢复前重新读取原计划版本，沿原退款号处理。</p>
      <p v-if="error" class="ex-error" role="alert">{{ error }}</p><p v-if="message" class="ex-note" role="status">{{ message }}</p>
      <UiButton v-if="action.presentation === 'TABLE_REFUND_PAGE'" class="ex-button ex-primary" :disabled="busy" @click="tableEntry">打开原桌台退款计划</UiButton>
      <template v-else>
        <p>该计划无可信桌台，按原计划在此恢复。</p>
        <dl v-if="plan" class="ex-grid"><div><dt>原计划阶段 / 资金状态</dt><dd>{{ label(plan.executionPhase) }} / {{ plan.status }}</dd></div><div><dt>原计划版本</dt><dd>{{ plan.planVersion }}</dd></div><div v-for="(title, field) in amounts" :key="field"><dt>{{ title }}</dt><dd class="ex-money">{{ fen(plan[field]) }}</dd></div><div><dt>获赠积分应回收 / 已回收</dt><dd>{{ count(plan.pointEarnDue) }} / {{ count(plan.pointEarnBack) }}</dd></div><div><dt>获赠积分恢复</dt><dd>{{ label(plan.pointRecoveryState) }}</dd></div></dl>
        <p v-if="plan?.pointRecoveryState === 'SHORTFALL'">原退款已完成有据短收；缺少的获赠积分不另行追收。当前工单关闭仍由服务端核对原回执。</p>
        <div class="ex-actions"><UiButton class="ex-button" :disabled="busy" @click="read">读取原退款计划</UiButton><template v-if="plan && !pending"><UiButton v-if="planOperations(plan).includes('START')" class="ex-button" :disabled="busy" @click="prepare('start')">核对原计划并开始</UiButton><UiButton v-if="planOperations(plan).includes('CONFIRM')" class="ex-button" :disabled="busy" @click="prepare('confirm')">核对原计划并确认</UiButton><UiButton v-if="planOperations(plan).includes('REFRESH')" class="ex-button" :disabled="busy" @click="prepare('refresh')">查询原渠道结果</UiButton></template><UiButton v-if="pending" class="ex-button" :disabled="busy" @click="execute(true)">查询后恢复原计划操作</UiButton></div>
        <p v-if="pending">待核对原操作：{{ pending.operation }} · {{ pending.refundNo }} · v{{ pending.planVersion }}。原现金交付确认已保留，禁止再次交付。</p>
        <section v-if="review" ref="reviewPanel" tabindex="-1" class="ex-card ex-review"><h3>确认原计划{{ review.operation === 'start' ? '开始' : review.operation === 'confirm' ? '交付与处理' : '渠道查询' }}</h3><p>{{ review.refundNo }} · v{{ review.planVersion }} · 原现金 {{ fen(review.cashAmount) }}</p><label v-if="review.operation === 'confirm' && review.cashAmount > 0" class="ex-field"><input v-model="cashConfirmed" type="checkbox"> 我确认已按原计划实际交付 {{ fen(review.cashAmount) }} 现金，并核对未重复交付。</label><p v-if="review.operation === 'confirm' && !review.cashAmount">原计划无现金交付，提交现金确认为 false。</p><div class="ex-actions"><UiButton class="ex-button" :disabled="busy" @click="review = null; cashConfirmed = false">取消</UiButton><UiButton class="ex-button ex-primary" :disabled="busy || review.operation === 'confirm' && review.cashAmount > 0 && !cashConfirmed" @click="execute(false)">确认本次原计划操作</UiButton></div></section>
      </template>
    </template>
  </section>
</template>
