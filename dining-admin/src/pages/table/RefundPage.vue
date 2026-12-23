<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { AlertTriangle, Info } from '@/icons.js'
import { UiButton, UiChip, UiInput, UiStepper, UiSwitch, UiTag, ActionBar, ConfirmSheet } from '@/components/ui/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { refundState } from '@/utils/refundState.js'
import { api } from '@/api/index.js'
import { PERM } from '@/constants/permission.js'
import { money } from '@/utils/format.js'
import { moneyToFen, readOperation, saveOperation, clearOperation, operationKey } from '@/utils/fundsOperation.js'

const route = useRoute()
const router = useRouter()
const exceptionReturn = computed(() => {
  const value = route.query.exceptionReturn
  if (typeof value !== 'string' || value.length > 4000 || /[\\#\u0000-\u001f]/.test(value) || !/^\/exceptions\/EC\d+(?:\?[^#]*)?$/.test(value)) return null
  const query = new URLSearchParams(value.split('?')[1] || '')
  if ([...query.keys()].some(key => key !== 'returnTo') || query.getAll('returnTo').length > 1) return null
  const back = query.get('returnTo')
  if (back != null && (/[\\#\u0000-\u001f]/.test(back) || !/^\/(?:exceptions|exception-inbox|report\/daily-check(?:\/[1-9]\d*)?)(?:\?[^#]*)?$/.test(back))) return null
  return value
})
const perm = usePermissionStore()
const toast = useToastStore()
const active = useContextLifetime(), shops = useShopContextStore()
const objectVerified = ref(false), objectError = ref('原单门店待核对')
async function verifyObject() {
  try {
    await api.context.verifyTable(tableId.value)
    if (!active()) return
    if (operation.value) {
      const bound = await api.context.bindOperation(operation.value, tableId.value)
      if (!active()) return
      operation.value = bound; persist()
    }
    objectVerified.value = true; objectError.value = ''
  } catch (error) { if (!active()) return; if (active()) { objectVerified.value = false; objectError.value = error.message || '原单门店待核对' } }
}
const tableId = computed(() => route.params.id)
const storageKey = `refund:${perm.user.merchantId || 'demo'}:${perm.user.id}:${tableId.value}`
const lines = ref([])
const reasons = ref([])
const loading = ref(true)
const loadError = ref('')
const picked = ref({})
const reason = ref('')
const note = ref('')
const manualOn = ref(false)
const manualAmount = ref('')
const preview = ref({ amount: 0, cap: null, allocation: [], lines: [] })
const previewing = ref(false)
const previewFailed = ref(false)
const previewError = ref('')
const confirmOpen = ref(false)
const cancelOpen = ref(false)
const submitting = ref(false)
const preparing = ref(false)
const failReason = ref('')
const algoOpen = ref(false)
const operation = ref(null)
const cashConfirmed = ref(false)
const cashNotDelivered = ref(false)
const recoveryError = ref('')
const phaseVerified = ref(false)
const pendingPlans = ref([])
const plansError = ref('')
const plansPage = ref(1)
const plansTotal = ref(0)
const plansLoading = ref(false)
let previewRevision = 0
const canManual = computed(() => perm.can(PERM.PRICE_EDIT))
const refundable = (line) => Math.max(0, line.qty - (line.refunded || 0))
const maxRefundable = computed(() => preview.value.cap)
const plan = computed(() => operation.value?.plan)
const phase = computed(() => plan.value?.executionPhase || '')
const outcome = computed(() => refundState(plan.value))

const planChannels = computed(() => !plan.value ? [] : [[1, '微信', 'wxpayAmount'], [2, '储值本金', 'storedPrincipalAmount'], [3, '储值赠金', 'storedGiftAmount'], [4, '积分抵扣', 'pointAmount'], [5, '现金', 'cashAmount']]
  .filter(([, , field]) => plan.value[field] > 0).map(([channel, label, field]) => ({ channel, label, amount: plan.value[field] })))
const cashRefund = computed(() => (plan.value?.cashAmount || 0) / 100)
const canAct = computed(() => objectVerified.value && phaseVerified.value && !submitting.value && perm.can(PERM.REFUND))
function lineRefund(line) { return preview.value.lines?.find((row) => String(row.id) === String(line.id))?.refund ?? null }
const manualError = computed(() => {
  if (!manualOn.value) return ''
  try {
    const amount = moneyToFen(manualAmount.value)
    if (amount <= 0) return '请输入大于 0 的退款金额'
    if (maxRefundable.value != null && amount > moneyToFen(maxRefundable.value)) return `不能超过可退金额 ${money(maxRefundable.value)}`
  } catch (error) { if (!active()) return; return error.message }
  return ''
})
const blockReason = computed(() => {
  if (!objectVerified.value) return objectError.value
  if (loading.value || preparing.value) return '正在核对退款明细'
  if (loadError.value) return '退款明细加载失败，请重试'
  if (!perm.can(PERM.REFUND)) return '没有退款权限'
  if (!manualOn.value && !Object.values(picked.value).some((qty) => qty > 0)) return '请先选择要退的菜品'
  if (manualError.value) return manualError.value
  if (previewing.value) return '正在获取服务端退款金额'
  if (previewFailed.value) return previewError.value || '金额未取回，请重试；请勿交付现金'
  if (preview.value.amount <= 0) return '没有可退金额'
  if (!reason.value) return '请选择退款原因'
  return ''
})
const canSubmit = computed(() => !blockReason.value && !submitting.value && !operation.value)
const cookingBlocked = computed(() => lines.value.filter((line) => line.cooking && refundable(line) > 0))
const requestedLines = () => Object.entries(picked.value).filter(([, qty]) => qty > 0).map(([id, qty]) => ({ id, qty }))
function persist() { if (!active()) throw new Error('原页面已离开，原请求已保留'); saveOperation(storageKey, operation.value) }
async function refreshPlans(page = plansPage.value) {
  plansLoading.value = true; plansError.value = ''
  try {
    const data = await api.refund.plans(page)
    if (!active()) return
    pendingPlans.value = data.records; plansTotal.value = data.total; plansPage.value = page
  } catch (error) { if (!active()) return; plansError.value = error.message || '本人未完成计划加载失败' }
  finally { if (!active()) return; plansLoading.value = false }
}
async function load() {
  loading.value = true; loadError.value = ''
  try {
    await api.order.bill(tableId.value, true)
    if (!active()) return
    const [ls, ctx] = await Promise.all([api.order.lines(tableId.value), api.refund.context()])
    if (!active()) return
    lines.value = ls.filter((line) => line.orderStatus == null || [1, 2, 3, 5, 6].includes(line.orderStatus))
    reasons.value = ctx.reasons
    await runPreview()
  } catch (error) { if (!active()) return; loadError.value = error.message || '退款明细加载失败' }
  finally { if (!active()) return; loading.value = false }
}
async function acceptPlan(value) {
  if (!active()) return
  if (String(value.tableId) !== String(tableId.value)) throw new Error('退款计划所属桌台不一致，请从本人计划入口恢复')
  phaseVerified.value = false
  operation.value.plan = value
  // A stored confirmation is only a local recovery marker; the server still verifies the actor and phase.
  cashConfirmed.value = !!operation.value.cashConfirmed && value.executionPhase === 'HANDOVER_PENDING'
  persist()
  await router.replace({ query: { ...route.query, refundNo: value.refundNo } })
  if (active()) phaseVerified.value = true
}
async function queryChannel() {
  if (!plan.value || submitting.value || !objectVerified.value || !perm.can(PERM.REFUND)) return
  submitting.value = true; phaseVerified.value = false; failReason.value = ''
  try { await acceptPlan(await api.refund.refresh(plan.value, operation.value.context)) }
  catch (error) { if (active()) failReason.value = `${error.message}。渠道结果待核对；请保留原单号，勿再次交付现金。` }
  finally { if (active()) submitting.value = false }
}
async function queryPlan() {
  if (!plan.value || submitting.value) return
  submitting.value = true; phaseVerified.value = false; failReason.value = ''
  try { await acceptPlan(await api.refund.query(plan.value.refundNo)) }
  catch (error) { if (!active()) return; failReason.value = `${error.message}。当前阶段未核实，请勿再次交付现金。` }
  finally { if (!active()) return; submitting.value = false }
}
onMounted(async () => {
  await refreshPlans(1)
  if (!active()) return
  try {
    const saved = readOperation(storageKey, 'refund', tableId.value)
    if (saved && route.query.refundNo && saved.plan?.refundNo !== String(route.query.refundNo)) {
      throw new Error('该桌已有另一笔待核对申请，已保留原记录。请先移除地址中的退款单号，核对原申请后再恢复此计划')
    }
    if (route.query.refundNo) {
      operation.value = saved?.plan?.refundNo === String(route.query.refundNo) ? saved : { kind: 'refund', version: 3, key: operationKey('refund-recovery'), tableId: String(tableId.value), requests: [], index: 0, completed: [], plan: null }
      await acceptPlan(await api.refund.query(String(route.query.refundNo)))
      if (!active()) return
      await verifyObject()
      loading.value = false
      return
    }
    operation.value = saved
    await verifyObject()
    if (!active()) return
    if (operation.value) {
      loading.value = false
      if (plan.value) await queryPlan()
      else failReason.value = '退款准备结果待核对，请使用保存的原请求重试准备；不要交付现金。'
      return
    }
  } catch (error) { if (!active()) return; recoveryError.value = error.message || '无法恢复退款申请'; phaseVerified.value = false; loading.value = false; return }
  await load()
})
async function runPreview() {
  if (operation.value) return
  const revision = ++previewRevision
  previewing.value = true; previewFailed.value = false
  try {
    const data = await api.refund.preview({ tableId: tableId.value, lines: manualOn.value ? [] : requestedLines(), manualAmount: manualOn.value ? manualAmount.value : null })
    if (active() && revision === previewRevision) { preview.value = data; previewError.value = '' }
  } catch (error) { if (!active()) return;
    if (active() && revision === previewRevision) { previewFailed.value = true; previewError.value = error.message || '退款预览失败' }
  } finally { if (!active()) return; if (active() && revision === previewRevision) previewing.value = false }
}
watch([picked, manualOn, manualAmount], runPreview, { deep: true })
watch(cashConfirmed, (confirmed) => {
  if (!confirmed || !operation.value || phase.value !== 'HANDOVER_PENDING') return
  operation.value.cashConfirmed = true
  try { persist() }
  catch { phaseVerified.value = false; failReason.value = '现金交付确认无法保存在本机，请留存退款单号并联系管理员核对；勿再次交付。' }
}, { flush: 'sync' })
function setQty(line, qty) { picked.value = { ...picked.value, [line.id]: Math.min(refundable(line), Math.max(0, qty)) } }
async function prepareCurrent() {
  if (!objectVerified.value || submitting.value || !operation.value || !perm.can(PERM.REFUND)) return
  submitting.value = true; phaseVerified.value = false
  try {
    persist()
    await acceptPlan(await api.refund.preparePlan(operation.value))
    if (!active()) return
    failReason.value = '服务端已固定本单渠道金额并预占。请重新核对；此时尚未允许交付现金。'
  } catch (error) { if (!active()) return; failReason.value = `${error.message}。准备结果待核对，请勿交付现金；重试沿用原键与原请求。` }
  finally { if (!active()) return; submitting.value = false }
}
async function submit() {
  if (!canSubmit.value) return
  preparing.value = true
  try {
    operation.value = await api.refund.prepareOperation({ tableId: tableId.value, lines: manualOn.value ? [] : requestedLines(), manual: manualOn.value,
      amount: preview.value.amount, reason: reason.value, note: note.value })
    if (!active()) return
    persist()
  } catch (error) { if (!active()) return; operation.value = null; active() && toast.error(error.message); preparing.value = false; return }
  preparing.value = false
  await prepareCurrent()
}
async function startHandover() {
  if (!canAct.value || phase.value !== 'PREPARED') return
  submitting.value = true; phaseVerified.value = false; failReason.value = ''
  try {
    operation.value.startAttempted = true; persist()
    await acceptPlan(await api.refund.start(plan.value, operation.value.context))
    if (!active()) return
    failReason.value = '开始交付已获服务端确认。请仅交付本计划固定现金；若此前可能已交付，请先核对。'
  } catch (error) { if (!active()) return; failReason.value = `${error.message}。开始交付结果未知，请先查询计划；未核实前不要交付现金。` }
  finally { if (!active()) return; submitting.value = false }
}
function openConfirm() {
  if (!canAct.value || !['PREPARED', 'HANDOVER_PENDING', 'CONFIRMED'].includes(phase.value)) return
  confirmOpen.value = true
}
async function confirmRefund() {
  if (!canAct.value || (plan.value.cashAmount > 0 && phase.value === 'HANDOVER_PENDING' && !cashConfirmed.value)) return
  if (plan.value.cashAmount > 0 && !['HANDOVER_PENDING', 'CONFIRMED'].includes(phase.value)) return
  submitting.value = true; phaseVerified.value = false
  try {
    operation.value.confirmAttempted = true
    operation.value.cashConfirmed = plan.value.cashAmount > 0
    persist()
    await acceptPlan(await api.refund.confirm(plan.value, operation.value.context))
    if (!active()) return
    failReason.value = outcome.value.recorded ? `${outcome.value.title}，请勿再次交付现金。` : '退款确认已提交，请勿再次交付现金；继续查询原渠道结果。'
    confirmOpen.value = false
    await refreshPlans(1)
  } catch (error) { if (!active()) return; confirmOpen.value = false; failReason.value = `${error.message}。确认结果待核对，请勿再次交付现金；先查询同一计划。` }
  finally { if (!active()) return; submitting.value = false }
}
function openCancel() { cashNotDelivered.value = false; cancelOpen.value = true }
async function cancelPlan() {
  if (!canAct.value || !['PREPARED', 'HANDOVER_PENDING'].includes(phase.value) || operation.value.cashConfirmed || (phase.value === 'HANDOVER_PENDING' && !cashNotDelivered.value)) return
  submitting.value = true; phaseVerified.value = false
  try {
    operation.value.cancelAttempted = true; persist()
    await acceptPlan(await api.refund.cancel(plan.value, cashNotDelivered.value, operation.value.context))
    cancelOpen.value = false
    if (!active()) return
    failReason.value = '本计划已取消并释放预占；未执行退款。'
    await refreshPlans(1)
  } catch (error) { if (!active()) return; cancelOpen.value = false; failReason.value = `${error.message}。取消结果未知，请查询同一计划，勿另建退款。` }
  finally { if (!active()) return; submitting.value = false }
}
async function nextRefund() {
  if (!canAct.value || !outcome.value.confirmed || !operation.value.requests.length) return
  operation.value.completed.push(plan.value)
  operation.value.index += 1
  operation.value.plan = null
  operation.value.cashConfirmed = false
  operation.value.confirmAttempted = false
  operation.value.startAttempted = false
  cashConfirmed.value = false; phaseVerified.value = false
  persist()
  await router.replace({ query: exceptionReturn.value ? { exceptionReturn: exceptionReturn.value } : {} })
  if (active()) await prepareCurrent()
}
async function finish() {
  if (outcome.value.needsReview) return
  if (!outcome.value.recorded && !['CANCELLED', 'FAILED'].includes(phase.value)) return
  clearOperation(storageKey)
  await router.replace({ query: exceptionReturn.value ? { exceptionReturn: exceptionReturn.value } : {} })
  if (!active()) return
  operation.value = null; phaseVerified.value = false; failReason.value = ''
  await load(); await refreshPlans(1)
}
function recoverOriginal() { window.location.assign(`/table/${encodeURIComponent(tableId.value)}/refund`) }
function recoverPlan(row) {
  window.location.assign(`/table/${encodeURIComponent(row.tableId)}/refund?refundNo=${encodeURIComponent(row.refundNo)}`)
}
</script>

<template>
  <div class="rf">
    <RouterLink v-if="exceptionReturn" :to="exceptionReturn">返回异常工单继续核证</RouterLink>
    <p role="status">{{ objectVerified ? `原单门店：${shops.label}` : objectError }} <UiButton v-if="!objectVerified" variant="ghost" @click="verifyObject">核对原门店</UiButton></p>
    <section class="rf__card">
      <h3 class="rf__title">本人获准门店未完成退款计划</h3>
      <p v-if="plansLoading" class="rf__reason">正在加载…</p>
      <p v-else-if="plansError" class="rf__reason" role="alert">{{ plansError }}</p>
      <p v-else-if="!pendingPlans.length" class="rf__reason">没有未完成计划</p>
      <ul v-else class="rf__plans"><li v-for="row in pendingPlans" :key="row.refundNo">
        <span>{{ row.refundNo }} · {{ refundState(row).title }}</span>
        <UiButton variant="secondary" size="sm" @click="recoverPlan(row)">恢复此计划</UiButton>
      </li></ul>
      <div class="rf__actions">
        <UiButton variant="ghost" size="sm" :disabled="plansLoading" @click="refreshPlans(plansPage)">刷新计划</UiButton>
        <UiButton v-if="plansPage > 1" variant="ghost" size="sm" @click="refreshPlans(plansPage - 1)">上一页</UiButton>
        <UiButton v-if="plansPage * 20 < plansTotal" variant="ghost" size="sm" @click="refreshPlans(plansPage + 1)">下一页</UiButton>
      </div>
    </section>
    <section v-if="recoveryError" class="rf__card" role="alert"><p>{{ recoveryError }}。请从本人计划列表核对原退款；未核实前不交付现金。</p><UiButton v-if="route.query.refundNo" @click="recoverOriginal">核对本桌原申请</UiButton></section>
    <section v-else-if="operation" class="rf__card" role="status">
      <h3 class="rf__title">{{ plan ? outcome.title : '退款准备结果待核对' }}</h3>
      <p v-if="operation.completed?.length" class="rf__reason">本批此前 {{ operation.completed.length }} 单已完成；当前只处理下列一单。</p>
      <p v-if="failReason" class="rf__reason" role="alert">{{ failReason }}</p>
      <template v-if="plan">
        <dl class="rf__confirm">
          <div><dt>固定退款单号</dt><dd>{{ plan.refundNo }}</dd></div>
          <div><dt>原订单</dt><dd>{{ plan.orderNo }}</dd></div>
          <div><dt>本单退款</dt><dd class="num">{{ money(plan.refundAmount / 100) }}</dd></div>
          <div v-for="channel in planChannels" :key="channel.channel"><dt>{{ channel.label }}</dt><dd class="num">{{ money(channel.amount / 100) }}</dd></div>
        </dl>
        <p v-if="phase === 'PREPARED'" class="rf__reason">金额已固定并预占，请以本单计划重新核对。开始交付获确认前，不交付现金。</p>
        <p v-if="phase === 'HANDOVER_PENDING'" class="rf__reason">现金交付待核对。若现金已交付，请勿再次交付；确认实际情况后记录本单 {{ money(cashRefund) }}。</p>
        <p v-if="phase === 'CONFIRMED'" class="rf__reason">退款正在核对，请勿再次交付现金；请使用原退款单号继续查询。</p>
        <p v-if="outcome.recorded" class="rf__reason">已保留本计划退款记录，请勿重复退款或再次交付现金。</p>
        <p v-if="outcome.channel" class="rf__reason">{{ outcome.channel }}</p>
        <p v-if="outcome.points" class="rf__reason">{{ outcome.points }}</p>
        <p v-if="plan.refundedAt" class="rf__reason">{{ outcome.needsReview ? '历史账务记录时间（非渠道成功证明）' : '退款完成时间' }}：{{ new Date(plan.refundedAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) }}</p>
        <p v-if="!phaseVerified" class="rf__reason">当前阶段尚未核实，请先查询计划。</p>
        <div class="rf__actions">
          <UiButton variant="secondary" :loading="submitting" @click="queryPlan">查询固定计划</UiButton>
          <UiButton v-if="plan.wxpayAmount > 0 && (phase === 'CONFIRMED' || phase === 'COMPLETED' || phase === 'LEGACY_REVIEW' || plan.channelStatus)" variant="secondary" :disabled="submitting || !objectVerified" @click="queryChannel">查询原渠道结果</UiButton>
          <UiButton v-if="phase === 'PREPARED' && plan.cashAmount > 0" :disabled="!canAct" @click="startHandover">开始本单现金交付</UiButton>
          <UiButton v-if="(phase === 'PREPARED' && !plan.cashAmount) || (phase === 'HANDOVER_PENDING' || (phase === 'CONFIRMED' && !plan.wxpayAmount))" variant="danger" :disabled="!canAct" @click="openConfirm">{{ phase === 'CONFIRMED' ? '重试完成原计划' : '核对并确认本单退款' }}</UiButton>
          <UiButton v-if="['PREPARED', 'HANDOVER_PENDING'].includes(phase) && !operation.cashConfirmed" variant="ghost" :disabled="!canAct" @click="openCancel">核对后取消计划</UiButton>
          <UiButton v-if="outcome.confirmed && operation.index + 1 < operation.requests.length" :disabled="!canAct" @click="nextRefund">准备下一单退款</UiButton>
          <UiButton v-if="!outcome.needsReview && (outcome.recorded || ['CANCELLED', 'FAILED'].includes(phase))" variant="secondary" @click="finish">返回退款明细</UiButton>
          <UiButton v-if="outcome.needsReview" variant="secondary" @click="router.push('/table')">保留原请求并返回桌台</UiButton>
          <UiButton v-if="outcome.recorded && plan.sourceKitchenItemId" variant="secondary" @click="router.replace('/kitchen')">返回后厨查看真实状态</UiButton>
        </div>
      </template>
      <template v-else><p class="rf__reason">准备尚未核实，禁止交付现金；原请求和幂等键已保留。</p><UiButton :loading="submitting" @click="prepareCurrent">原请求重试准备</UiButton></template>
    </section>
    <section v-else-if="loading || loadError" class="rf__card" role="status">
      <p>{{ loading ? '正在加载退款明细…' : loadError }}</p>
      <UiButton v-if="loadError" variant="secondary" @click="load">重新加载</UiButton>
    </section>
    <template v-else>
    <!-- 3 本次退款金额：display-lg 32/700 tabular，随选择实时变 -->
    <section class="rf__amount">
      <span class="rf__amount-label">本次退款</span>
      <span class="rf__amount-value num" :class="{ 'is-busy': previewing }">
        {{ previewFailed ? '—' : money(preview.amount) }}
      </span>
      <!-- 可退上限同样来自服务端（preview.cap）；未取回显示占位，不显示 ¥0.00 -->
      <span class="rf__amount-cap">可退 {{ preview.cap != null ? money(preview.cap) : '—' }}</span>
    </section>

    <!-- preview 失败：可见错误 + 重试（不静默降级） -->
    <p v-if="previewFailed" class="rf__preview-err" role="alert">
      <AlertTriangle :size="16" />
      <span>{{ previewError || '退款金额未取回，请重试；请勿交付现金。' }}</span>
      <UiButton variant="ghost" size="sm" :loading="previewing" @click="runPreview">重试</UiButton>
    </p>

    <!-- 2 菜品选择：步进器上限 已点−已退；制作中的整行禁用 + 常驻说明 -->
    <section class="rf__card">
      <h3 class="rf__title">选择要退的菜品</h3>
      <ul class="rf__lines">
        <li
          v-for="l in lines"
          :key="l.id"
          class="rf__line"
          :class="{ 'is-blocked': l.cooking, 'is-partial': (l.refunded || 0) > 0 }"
        >
          <div class="rf__line-head">
            <span class="rf__name">
              {{ l.name }}
              <!-- 退款页标价用单份实付价（退多少看实付，菜单价只留在点单/结账页） -->
              <span class="rf__price num">{{ money(l.paidPrice ?? l.price) }}</span>
            </span>
            <UiTag v-if="(l.refunded || 0) > 0" tone="refunded" size="sm">已退 {{ l.refunded }}</UiTag>
          </div>

          <!-- ★ 常驻显示上限（§4.8 第 16 条）：不按到禁用才知道 -->
          <p v-if="(l.refunded || 0) > 0" class="rf__quota">
            已退 {{ l.refunded }} 份 · 可退 {{ refundable(l) }} 份
          </p>
          <!-- ★ 已在制作中：整行禁用 + 常驻说明（§4.8 第 17 条），不是点了才弹 -->
          <p v-if="l.cooking" class="rf__blocked-note">已在制作中，请先联系后厨退菜</p>

          <div class="rf__line-ctrl">
            <UiStepper
              v-if="!l.cooking"
              :model-value="picked[l.id] || 0"
              :min="0"
              :max="refundable(l)"
              :disabled="refundable(l) === 0"
              @update:model-value="setQty(l, $event)"
            />
            <span v-else class="rf__line-locked">不可直接退</span>
            <!-- 行小计取服务端返回值；未回时用占位，不本地算一遍 -->
            <span class="rf__line-sum num">{{ lineRefund(l) == null ? '—' : money(lineRefund(l)) }}</span>
          </div>
        </li>
      </ul>

      <!-- 2 手动金额：**默认关闭**；店长打开后必须 ≤ 可退金额 -->
      <div v-if="canManual" class="rf__manual">
        <span class="rf__manual-label">手动调整金额</span>
        <UiSwitch v-model="manualOn" label="手动调整金额" />
      </div>
      <template v-if="canManual && manualOn">
        <UiInput
          v-model="manualAmount"
          label="手动调整金额"
          money
          inputmode="decimal"
          :error="manualError"
          :hint="
            preview.cap
              ? `最多 ${money(preview.cap)}（服务端校验），确认时会标注「手动调整」`
              : '可退上限由服务端返回，确认时会再校验一次'
          "
          placeholder="0.00"
        />
      </template>
    </section>

    <!-- 4 分摊明细（只读）：尾差必须显式标出 -->
    <section class="rf__card">
      <h3 class="rf__title">
        分摊明细
        <button type="button" class="rf__algo ui-focusable" :aria-expanded="algoOpen" @click="algoOpen = !algoOpen">
          <Info />
        </button>
      </h3>
      <p v-if="algoOpen" class="rf__algo-text">
        各渠道金额与尾差由服务端按原支付明细、已退金额及处理中预占计算。
        页面展示服务端结果；任何渠道金额不一致时，请先核对，不交付现金。
      </p>

      <table class="rf__alloc">
        <thead>
          <tr>
            <th>原支付方式</th>
            <th class="num">实付</th>
            <th class="num">本次退款</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="a in preview.allocation" :key="a.code" :class="{ 'is-tail': a.tail }">
            <th>{{ a.label }}</th>
            <td class="num">{{ money(a.paid) }}</td>
            <td class="num">
              {{ money(a.refund) }}
              <span v-if="a.tail" class="rf__tail">含尾差 {{ money(Math.abs(a.tailDiff)) }}</span>
            </td>
          </tr>
        </tbody>
      </table>
      <p class="rf__alloc-note">按原支付明细分摊；渠道退款金额及尾差以服务端结果为准</p>
    </section>

    <!-- 5 退款原因：必选 chips + 可选备注 -->
    <section class="rf__card">
      <h3 class="rf__title">退款原因</h3>
      <div class="rf__chips">
        <UiChip v-for="r in reasons" :key="r" :selected="reason === r" @click="reason = r">{{ r }}</UiChip>
      </div>
      <UiInput v-model="note" label="备注（可选）" placeholder="补充说明" class="rf__note-input" />
    </section>

    <p v-if="blockReason" id="rf-reason" class="rf__reason">{{ blockReason }}</p>

    <!-- 吸底：主操作带具体金额 -->
    <ActionBar :above-tab="false" :show="true">
      <UiButton variant="secondary" size="md" @click="router.back()">返回</UiButton>
      <UiButton
        variant="danger"
        size="md"
        :loading="submitting || preparing"
        :aria-disabled="!canSubmit"
        aria-describedby="rf-reason"
        @click="submit"
      >
        退款 {{ money(preview.amount) }}
      </UiButton>
    </ActionBar>

    </template>
    <ConfirmSheet
      v-model="confirmOpen"
      :title="phase === 'CONFIRMED' ? '重试完成原退款计划' : `核对本单退款 ${money((plan?.refundAmount || 0) / 100)}`"
      :confirm-text="phase === 'CONFIRMED' ? '重试完成记录' : '确认本单退款'"
      :loading="submitting"
      :disabled="!canAct || (plan?.cashAmount > 0 && phase === 'HANDOVER_PENDING' && !cashConfirmed)"
      consequence="仅处理当前固定计划；物理现金无法由软件撤回，网络异常时先查询同一计划。"
      @confirm="confirmRefund"
      @cancel="confirmOpen = false"
    >
      <p class="rf__reason">退款单 {{ plan?.refundNo }}</p>
      <dl class="rf__confirm"><div v-for="channel in planChannels" :key="channel.channel"><dt>{{ channel.label }}</dt><dd class="num">{{ money(channel.amount / 100) }}</dd></div></dl>
      <label v-if="plan?.cashAmount > 0 && phase === 'HANDOVER_PENDING'" class="rf__cash-confirm">
        <input v-model="cashConfirmed" type="checkbox" :disabled="!!operation?.cashConfirmed" />
        <span>已核对，现金 {{ money(cashRefund) }} 已交付给顾客；不会再次交付</span>
      </label>
      <p v-if="phase === 'CONFIRMED'" class="rf__reason">现金已确认，此次只重试完成原计划，不再交现金。</p>
    </ConfirmSheet>
    <ConfirmSheet v-model="cancelOpen" title="核对后取消本退款计划" confirm-text="确认取消计划" :loading="submitting"
      :disabled="!canAct || (phase === 'HANDOVER_PENDING' && !cashNotDelivered)" @confirm="cancelPlan" @cancel="cancelOpen = false"
      consequence="取消仅释放本计划预占。现金交付情况不明时保留计划，先联系操作员核对。">
      <p class="rf__reason">退款单 {{ plan?.refundNo }}</p>
      <label v-if="phase === 'HANDOVER_PENDING'" class="rf__cash-confirm"><input v-model="cashNotDelivered" type="checkbox" /><span>已核实本计划现金确实未交付给顾客</span></label>
      <p v-else>本计划尚未开始交付；取消后不执行退款。</p>
    </ConfirmSheet>
  </div>
</template>

<style scoped>
.rf__actions { display:flex; flex-wrap:wrap; gap:12px; margin-top:16px; }
.rf__plans { list-style:none; padding:0; margin:0; }
.rf__plans li { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:8px; padding:12px 0; border-bottom:1px solid var(--divider); overflow-wrap:anywhere; }
.rf__confirm dt { flex:none; }
.rf__confirm dd { min-width:0; overflow-wrap:anywhere; text-align:right; }
.rf__cash-confirm { display: flex; align-items: center; gap: 10px; min-height: 48px; color: var(--n-900); }
.rf__cash-confirm input { width: 22px; height: 22px; accent-color: var(--brand-600); }
.rf__confirm dd { overflow-wrap: anywhere; }
.rf {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}

/* ---------- 3 退款金额 ---------- */
.rf__amount {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: var(--card-pad);
  border-radius: var(--r-md);
  background: var(--brand-50);
  border: 1px solid var(--brand-200);
}
.rf__amount-label {
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.rf__amount-value {
  font-size: var(--fs-display-lg);
  font-weight: 700;
  color: var(--brand-700);
  transition: opacity var(--dur-micro) var(--ease);
}
.rf__amount-value.is-busy {
  opacity: 0.5;
}
.rf__amount-cap {
  font-size: var(--fs-label);
  /* 底是 --brand-50 #FFF5F0：--n-600 只有 4.42 → --n-700（7.00） */
  color: var(--n-700);
}

/* preview 失败：可见错误 + 重试（不静默降级成「禁止提交」） */
.rf__preview-err {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
  padding: 8px 12px;
  border: 1px solid var(--danger-border);
  border-radius: var(--r-sm);
  background: var(--danger-bg);
  color: var(--danger-text);
  font-size: var(--fs-label);
}
.rf__preview-err span {
  flex: 1;
}

/* ---------- 通用卡片 ---------- */
.rf__card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: var(--card-pad);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.rf__title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}

/* ---------- 2 菜品行 ---------- */
.rf__lines {
  list-style: none;
  margin: 0;
  padding: 0;
}
.rf__line {
  padding: 10px 0;
  border-bottom: 1px solid var(--divider);
}
/* 已在制作中：整行置灰（不是禁用按钮了事） */
.rf__line.is-blocked {
  background: var(--n-50);
  margin: 0 -8px;
  padding: 10px 8px;
  border-radius: var(--r-sm);
}
.rf__line-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.rf__name {
  font-size: var(--fs-body);
  font-weight: 600;
  color: var(--n-900);
}
.rf__price {
  margin-left: 6px;
  font-weight: 400;
  color: var(--n-600);
}
/* 常驻上限 */
.rf__quota {
  margin: 2px 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
/* 常驻禁用说明（--n-600，不用 disabled 色） */
.rf__blocked-note {
  margin: 4px 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
.rf__line-ctrl {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  margin-top: 8px;
}
.rf__line-locked {
  font-size: var(--fs-label);
  color: var(--n-600);
}
.rf__line-sum {
  min-width: 72px;
  text-align: right;
  font-weight: 700;
}
.rf__manual {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 4px;
  padding-top: 8px;
  border-top: 1px solid var(--divider);
}
.rf__manual-label {
  font-size: var(--fs-body);
  color: var(--n-800);
}
.rf__note-input {
  margin-top: 4px;
}

/* ---------- 4 分摊明细 ---------- */
.rf__algo {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--n-600);
  cursor: pointer;
}
.rf__algo :deep(svg) {
  width: 18px;
  height: 18px;
}
.rf__algo-text {
  margin: 0;
  padding: 10px;
  border-radius: var(--r-sm);
  background: var(--n-50);
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.rf__alloc {
  width: 100%;
  border-collapse: collapse;
}
.rf__alloc th,
.rf__alloc td {
  height: 40px;
  padding: 0;
  border-bottom: 1px solid var(--divider);
  font-size: var(--fs-body-sm);
  font-weight: 400;
  text-align: left;
  color: var(--n-800);
}
.rf__alloc thead th {
  font-size: var(--fs-label);
  color: var(--n-600);
}
.rf__alloc td {
  text-align: right;
  width: 30%;
}
/* 尾差所在行显式标出 */
.rf__alloc tr.is-tail td {
  color: var(--n-900);
  font-weight: 700;
}
.rf__tail {
  display: block;
  font-size: var(--fs-micro);
  font-weight: 400;
  color: var(--n-600);
}
.rf__alloc-note {
  margin: 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}

.rf__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.rf__reason {
  margin: 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}

/* ---------- 确认 / 失败 ---------- */
.rf__confirm {
  margin: 0 0 8px;
}
.rf__confirm > div {
  display: flex;
  justify-content: space-between;
  padding: 4px 0;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
.rf__confirm dt {
  color: var(--n-600);
}
.rf__confirm dd {
  margin: 0;
  font-weight: 700;
}
.rf__confirm-manual {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 8px 0 0;
  font-size: var(--fs-caption);
  color: var(--warning-text);
}
.rf__confirm-reason {
  margin: 6px 0 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.rf__fail {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}
.rf__fail-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  flex: none;
  border-radius: var(--r-pill);
  background: var(--danger-bg);
  color: var(--danger-text);
}
.rf__fail-icon :deep(svg) {
  width: 20px;
  height: 20px;
}
.rf__fail-text {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
</style>
