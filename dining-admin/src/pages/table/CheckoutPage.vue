<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { AlertTriangle } from '@/icons.js'
import { UiButton, UiChip, UiInput, UiTag, ActionBar, ConfirmSheet } from '@/components/ui/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { api } from '@/api/index.js'
import { PERM } from '@/constants/permission.js'
import { money } from '@/utils/format.js'
import { moneyToFen, readOperation, saveOperation, clearOperation } from '@/utils/fundsOperation.js'

const route = useRoute()
const router = useRouter()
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
const operationStorage = `checkout:${perm.user.merchantId || 'demo'}:${perm.user.id}:${tableId.value}`
const lines = ref([])
const loading = ref(true)
const loadError = ref('')
const recoveryError = ref('')
const payMethod = ref('cash')
const memberId = ref('')
const principal = ref('')
const gift = ref('')
const point = ref('')
const confirmOpen = ref(false)
const paying = ref(false)
const preparing = ref(false)
const querying = ref(false)
const statusQueried = ref(false)
const cashNotReceived = ref(false)
const unknown = ref(false)
const resultMessage = ref('')
const operation = ref(null)
const PAY_METHODS = [{ value: 'cash', label: '现金' }, { value: 'member', label: '会员资产 + 现金' }]
const CHANNEL_LABELS = { 2: '储值本金', 3: '储值赠金', 4: '积分抵扣', 5: '现金' }
const bill = ref({ subtotal: 0, refunded: 0, deduct: 0, payable: 0, paid: 0, orders: [] })
const subtotal = computed(() => bill.value.subtotal)
const refunded = computed(() => bill.value.refunded)
const memberDeduct = computed(() => bill.value.deduct)
const payable = computed(() => bill.value.payable)
const assetPayments = computed(() => payMethod.value !== 'member' ? [] : [[2, principal.value], [3, gift.value], [4, point.value]]
  .filter(([, value]) => String(value).trim() !== '').map(([channel, value]) => ({ channel, amount: moneyToFen(value) })).filter((p) => p.amount > 0))
const blockReason = computed(() => {
  if (!objectVerified.value) return objectError.value
  if (loading.value || preparing.value) return '正在核对账单'
  if (recoveryError.value) return recoveryError.value
  if (loadError.value) return '账单未取回，请重试'
  if (!perm.can(PERM.CHECKOUT)) return '没有收款权限'
  if (operation.value) return '请先处理当前逐单收款计划'
  if (payable.value <= 0) return '没有待收款订单，可继续加菜或返回桌台'
  if (memberId.value.trim() && !/^\d+$/.test(memberId.value.trim())) return '请填写有效会员编号'
  try {
    if (payMethod.value === 'member') {
      if (!memberId.value.trim()) return '请填写有效会员编号'
      if (!assetPayments.value.length) return '请填写会员资产抵扣金额'
      if (assetPayments.value.reduce((sum, p) => sum + p.amount, 0) > moneyToFen(payable.value)) return '抵扣金额不能超过待收金额'
    }
  } catch (error) { if (!active()) return; return error.message }
  return ''
})
const canPay = computed(() => !blockReason.value && !paying.value && !unknown.value)
const current = computed(() => operation.value?.current)
const cashAmount = computed(() => (current.value?.cashAmount || 0) / 100)
const confirmedAmount = computed(() => (current.value?.payAmount || 0) / 100)
const canRefund = computed(() => perm.can(PERM.REFUND))
const lineSum = (line) => Math.round(Number(line.price || 0) * 100) * (line.qty || 0) / 100
function persist(value = operation.value) { if (!active()) throw new Error('原页面已离开，原请求已保留'); saveOperation(operationStorage, value) }
async function load() {
  loading.value = true
  loadError.value = ''
  try {
    bill.value = await api.order.bill(tableId.value, true)
    if (!active()) return
    lines.value = await api.order.lines(tableId.value)
  } catch (error) { if (!active()) return; loadError.value = error.message || '账单加载失败' }
  finally { if (!active()) return; loading.value = false }
}
onMounted(async () => {
  try {
    operation.value = readOperation(operationStorage, 'checkout', tableId.value)
    if (operation.value?.current) {
      unknown.value = true
      resultMessage.value = '已恢复当前一单申请，请先查询记录。若已收现金，请勿再次收取。'
    }
  } catch { recoveryError.value = '存在无法识别的旧收款记录，请联系管理员核对后继续'; loading.value = false; return }
  await verifyObject()
  if (active()) await load()
})
async function submit() {
  if (!canPay.value) return
  preparing.value = true
  try {
    operation.value = await api.table.prepareCheckout({ tableId: tableId.value, method: payMethod.value,
      amount: payable.value, memberId: memberId.value.trim(), payments: assetPayments.value })
    if (!active()) return
    persist()
  } catch (error) { if (!active()) return; operation.value = null; active() && toast.error(error.message); await load() }
  finally { if (!active()) return; preparing.value = false }
}
async function nextOrder() {
  if (!objectVerified.value || preparing.value || current.value || unknown.value || !perm.can(PERM.CHECKOUT)) return
  preparing.value = true
  try { await api.table.planNextCheckout(operation.value); if (!active()) return; persist(); resultMessage.value = '' }
  catch (error) { if (!active()) return; resultMessage.value = `${error.message}。后续订单尚未收款，请核对后重新规划。` }
  finally { if (!active()) return; preparing.value = false }
}
function openConfirmation() {
  if (!objectVerified.value || !current.value || paying.value || !perm.can(PERM.CHECKOUT) || (unknown.value && !statusQueried.value)) return
  confirmOpen.value = true
}
async function doPay() {
  if (!objectVerified.value || paying.value || !current.value || !perm.can(PERM.CHECKOUT)) return
  paying.value = true
  const timer = setTimeout(() => {
    if (!active()) return
    unknown.value = true; confirmOpen.value = false
    resultMessage.value = '当前一单请求仍在处理中，请勿再次收现金。请查询原记录。'
  }, 8000)
  try {
    statusQueried.value = false
    current.value.confirmed = true
    persist()
    await api.table.checkout(operation.value, persist)
    if (!active()) return
    confirmOpen.value = false
    unknown.value = false
    resultMessage.value = '当前一单收款已确认。下一单需重新规划并单独收款。'
    await load()
  } catch (error) { if (!active()) return;
    unknown.value = !!current.value; confirmOpen.value = false
    resultMessage.value = `${error.message || '未能确认收款结果'}。请勿再次收现金，请查询记录或使用原申请核对。`
  } finally { clearTimeout(timer); if (active()) paying.value = false }
}
async function replanUncollected() {
  if (!cashNotReceived.value || paying.value || !current.value || current.value.confirmed || !statusQueried.value) return
  operation.value.current = null
  unknown.value = false
  await nextOrder()
}
async function queryResult() {
  if (querying.value || !current.value) return
  querying.value = true
  try {
    const status = await api.table.checkoutStatus(operation.value)
    if (!active()) return
    if (status.status == null) {
      statusQueried.value = false
      resultMessage.value = '当前账单未包含原订单，结果仍待核对。原申请已保留，请勿再次收款。'
      return
    }
    statusQueried.value = true
    resultMessage.value = status.status === 0
      ? '当前单仍待支付。若已收现金，请使用原申请重试；未收现金时先核对再收当前一单。'
      : '已取回当前订单状态，请使用原申请核对原支付回执；不要再次收取现金。'
  } catch (error) { if (!active()) return; resultMessage.value = `${error.message}。请勿再次收款，稍后核对。` }
  finally { if (!active()) return; querying.value = false }
}
function finishBatch() {
  if (current.value || unknown.value) return
  clearOperation(operationStorage)
  operation.value = null
  resultMessage.value = ''
  load()
}
</script>

<template>
  <div class="ck">
    <p role="status">{{ objectVerified ? `原单门店：${shops.label}` : objectError }} <UiButton v-if="!objectVerified" variant="ghost" @click="verifyObject">核对原门店</UiButton></p>
    <section v-if="recoveryError" class="ck__card" role="alert"><p>{{ recoveryError }}</p></section>
    <section v-else-if="operation" class="ck__card" role="status">
      <h3 class="ck__title">逐单收款</h3>
      <p v-if="operation.plan" class="ck__reason">计划汇总 {{ money(operation.plan.totalAmount / 100) }}；现金汇总 {{ money(operation.plan.totalCashAmount / 100) }}，仅供核对。</p>
      <p class="ck__reason">每次只收当前一单现金；后续订单重新核对后再收款。</p>
      <dl v-if="operation.completed.length" class="ck__sums">
        <div v-for="row in operation.completed" :key="row.orderNo"><dt>{{ row.orderNo }} · 已确认</dt><dd class="num">{{ money(row.payAmount / 100) }}</dd></div>
      </dl>
      <template v-if="current">
        <p class="ck__order-no">当前订单 {{ current.body.orderNo }}</p>
        <p>会员归属：{{ current.body.memberId || '未选会员，保留原归属' }}</p>
        <dl class="ck__sums">
          <div v-for="payment in current.body.payments" :key="payment.channel"><dt>{{ CHANNEL_LABELS[payment.channel] }}</dt><dd class="num">{{ money(payment.amount / 100) }}</dd></div>
          <div><dt>本单积分上限</dt><dd class="num">{{ money(current.pointCapAmount / 100) }}</dd></div>
          <div class="ck__payable"><dt>本单现金</dt><dd class="num">{{ money(cashAmount) }}</dd></div>
        </dl>
        <p v-if="unknown" class="ck__reason"><AlertTriangle :size="16" /> 当前一单记录待核对，请勿再次收现金。</p>
        <p v-if="resultMessage" class="ck__reason">{{ resultMessage }}</p>
        <div class="ck__unknown-actions">
          <UiButton v-if="unknown" variant="secondary" :loading="querying" @click="queryResult">查询本单记录</UiButton>
          <UiButton variant="primary" :disabled="!objectVerified || paying || preparing || (unknown && !statusQueried)" @click="openConfirmation">{{ unknown ? '核对原申请' : '确认当前一单' }}</UiButton>
        </div>
        <div v-if="unknown && statusQueried && !current.confirmed" class="ck__assets">
          <label><input v-model="cashNotReceived" type="checkbox" /> 已核实本单尚未收取任何现金</label>
          <UiButton variant="secondary" :disabled="!cashNotReceived || paying" @click="replanUncollected">重新规划未收款本单</UiButton>
        </div>
        <section v-if="operation.plan?.orders.length > 1" class="ck__upcoming">
          <h3 class="ck__title">后续计划 · 尚未收款</h3>
          <dl v-for="row in operation.plan.orders.slice(1)" :key="row.orderNo" class="ck__sums">
            <div><dt>{{ row.orderNo }} · 会员 {{ row.memberId || '原归属' }}</dt><dd class="num">{{ money(row.payAmount / 100) }}</dd></div>
            <div v-for="payment in row.payments" :key="payment.channel"><dt>{{ CHANNEL_LABELS[payment.channel] }}</dt><dd class="num">{{ money(payment.amount / 100) }}</dd></div>
            <div><dt>积分上限</dt><dd class="num">{{ money(row.pointCapAmount / 100) }}</dd></div>
          </dl>
        </section>
      </template>
      <template v-else>
        <p>{{ resultMessage || '当前一单已确认。' }}</p>
        <div class="ck__unknown-actions">
          <UiButton v-if="operation.remainingOrderNos.length" :loading="preparing" :disabled="!objectVerified" @click="nextOrder">重新规划下一单</UiButton>
          <UiButton variant="secondary" @click="finishBatch">{{ operation.remainingOrderNos.length ? '结束本批，返回账单' : '完成，返回账单' }}</UiButton>
        </div>
      </template>
    </section>

    <section v-else-if="loading || loadError" class="ck__card" role="status">
      <p>{{ loading ? '正在加载账单…' : loadError }}</p>
      <UiButton v-if="loadError" variant="secondary" @click="load">重新加载</UiButton>
    </section>
    <template v-else>
      <section class="ck__card">
        <h3 class="ck__title">消费明细</h3>
        <ul class="ck__lines">
          <li v-for="l in lines" :key="l.id" :class="{ 'is-refunded': l.refunded > 0 }">
            <span class="ck__line-name">
              {{ l.name }}
              <span class="ck__line-qty num">×{{ l.qty }}</span>
              <UiTag v-if="l.refunded > 0" tone="refunded" size="sm">已退 {{ l.refunded }}</UiTag>
            </span>
            <span class="ck__line-sum num">{{ money(lineSum(l)) }}</span>
          </li>
        </ul>

        <dl class="ck__sums">
          <div><dt>合计</dt><dd class="num">{{ money(subtotal) }}</dd></div>
          <div v-if="refunded"><dt>已退</dt><dd class="num">−{{ money(refunded) }}</dd></div>
          <div v-if="memberDeduct"><dt>会员抵扣</dt><dd class="num">−{{ money(memberDeduct) }}</dd></div>
          <div v-if="bill.paid"><dt>已收款</dt><dd class="num">{{ money(bill.paid) }}</dd></div>
          <div class="ck__payable"><dt>待收</dt><dd class="num">{{ money(payable) }}</dd></div>
        </dl>
      </section>

      <section v-if="bill.orders?.some((order) => order.cashAmount != null && order.status !== 0)" class="ck__card">
        <h3 class="ck__title">已付订单 · 现金实付</h3>
        <dl class="ck__sums"><div v-for="order in bill.orders.filter((o) => o.status !== 0 && o.cashAmount != null)" :key="order.orderNo">
          <dt>{{ order.orderNo }}</dt><dd class="num">{{ money(order.cashAmount) }}</dd>
        </div></dl>
      </section>
      <section class="ck__card">
        <h3 class="ck__title">支付方式</h3>
        <div class="ck__methods">
          <UiChip
            v-for="m in PAY_METHODS"
            :key="m.value"
            :selected="payMethod === m.value"
            @click="payMethod = m.value"
          >
            {{ m.label }}
          </UiChip>
        </div>

        <p class="ck__reason">微信请由顾客在小程序完成支付；付款确认后出餐。支付宝、挂账暂不支持。</p>
        <UiInput v-model="memberId" label="会员编号（可选）" inputmode="numeric" hint="所选会员归属本批每一单，包括纯现金单；与原会员冲突时拒绝。使用资产时必填。" />
        <div v-if="payMethod === 'member'" class="ck__assets">
          
          <UiInput v-model="principal" label="储值本金抵扣" money />
          <UiInput v-model="gift" label="储值赠金抵扣" money />
          <UiInput v-model="point" label="积分抵扣金额" money hint="填写折合金额，不是积分数量；不符合积分规则时整单拒绝。" />
          <p class="ck__reason">未抵扣部分使用现金，确认时会单列现金金额。</p>
        </div>
        <!-- 禁用原因：相邻可见 -->
        <p v-if="blockReason" :id="`ck-reason`" class="ck__reason">{{ blockReason }}</p>
      </section>

      <!-- 订单详情也是退款入口之一（§5.4）；服务员无 refund → 不渲染 -->
      <UiButton v-if="canRefund" variant="ghost" size="md" block @click="router.push(`/table/${tableId}/refund`)">
        退款
      </UiButton>
    </template>

    <!-- 吸底：主操作在拇指弧区，确认按钮必须带金额 -->
    <ActionBar :above-tab="false" :show="!operation && !recoveryError">
      <UiButton variant="secondary" size="md" @click="router.back()">返回</UiButton>
      <UiButton
        variant="primary"
        size="md"
        :loading="paying || preparing"
        :aria-disabled="!canPay"
        aria-describedby="ck-reason"
        @click="submit"
      >
        规划逐单收款
      </UiButton>
    </ActionBar>

    <ConfirmSheet
      v-model="confirmOpen"
      :title="unknown ? '核对当前一单原申请' : `确认本单 ${money(confirmedAmount)}？`"
      :confirm-text="unknown && current?.confirmed ? '重试原收款记录' : cashAmount > 0 ? `已收现金 ${money(cashAmount)}` : '确认本单抵扣'"
      :loading="paying"
      consequence="只确认当前这一单。付款确认后出餐，可继续加菜；已收现金不能由软件撤回。"
      @confirm="doPay"
      @cancel="confirmOpen = false"
    >
      <p class="ck__order-no">订单 {{ current?.body.orderNo }}</p>
      <p>会员 {{ current?.body.memberId || '未选，保留原归属' }}</p>
      <dl class="ck__sums"><div v-for="payment in current?.body.payments || []" :key="payment.channel"><dt>{{ CHANNEL_LABELS[payment.channel] }}</dt><dd class="num">{{ money(payment.amount / 100) }}</dd></div></dl>
      <p v-if="current?.confirmed">已确认收到本单现金，请勿再次收取；本次沿用原请求与原幂等键。</p>
      <p v-else>只收本单现金 {{ money(cashAmount) }}，确认按钮表示已实际收到。</p>
    </ConfirmSheet>
  </div>
</template>

<style scoped>
.ck {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
.ck__card {
  padding: var(--card-pad);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.ck__title {
  margin: 0 0 8px;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.ck__lines {
  list-style: none;
  margin: 0;
  padding: 0;
}
.ck__lines li {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  min-height: 44px;
  padding: 8px 0;
  border-bottom: 1px solid var(--divider);
}
.ck__lines li.is-refunded {
  color: var(--n-600);
}
.ck__line-name {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: var(--fs-body);
  color: var(--n-900);
}
.ck__line-qty {
  display: inline;
  margin-left: 6px;
  color: var(--n-600);
}
.ck__line-sum {
  font-weight: 600;
  white-space: nowrap;
}

/* 金额区：右对齐一列 + tabular-nums */
.ck__sums {
  margin: 12px 0 0;
}
.ck__sums > div {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 4px 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.ck__sums dt {
  margin: 0;
}
.ck__sums dd {
  margin: 0;
}
.ck__payable {
  margin-top: 4px;
  padding-top: 8px;
  border-top: 1px solid var(--divider);
  font-size: var(--fs-display-md) !important;
  font-weight: 700;
  color: var(--n-900) !important;
}
.ck__payable dd {
  color: var(--brand-600);
}

.ck__order-no { overflow-wrap: anywhere; }
.ck__upcoming { margin-top: 24px; padding-top: 16px; border-top: 1px solid var(--divider); }
.ck__assets { display: grid; gap: 12px; margin-top: 16px; }
.ck__sums dt { overflow-wrap: anywhere; }
.ck__methods {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.ck__reason {
  margin: 8px 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}

/* 支付结果未知状态页 */
.ck__unknown {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 32px 20px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
  text-align: center;
}
.ck__unknown-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 48px;
  height: 48px;
  border-radius: var(--r-pill);
  background: var(--warning-bg);
  color: var(--warning-text);
}
.ck__unknown-icon :deep(svg) {
  width: 24px;
  height: 24px;
}
.ck__unknown-title {
  margin: 0;
  font-size: var(--fs-title-section);
  font-weight: 700;
  color: var(--n-900);
}
.ck__unknown-text {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
  max-width: 420px;
}
.ck__unknown-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 4px;
}
</style>
