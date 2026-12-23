<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { UiButton } from '@/components/ui/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { api } from '@/api/index.js'
import { PERM } from '@/constants/permission.js'
import { money } from '@/utils/format.js'
const perm = usePermissionStore(), router = useRouter(), active = useContextLifetime()
const summary = ref(null), summaryError = ref(''), loading = ref(false), legacy = ref([])
const canViewReport = computed(() => perm.can(PERM.RECONCILE))
async function loadSummary() {
  if (!canViewReport.value) return
  loading.value = true; summaryError.value = ''; summary.value = null
  try { const result = await api.settlement.summary(); if (active()) summary.value = result }
  catch (error) { if (active()) summaryError.value = error.message || '日结报表加载失败' }
  finally { if (active()) loading.value = false }
}
onMounted(() => {
  const prefix = `settlement-draft:${perm.user.merchantId || 'demo'}:${perm.user.id}:`
  for (let i = 0; i < localStorage.length; i++) {
    const key = localStorage.key(i)
    if (!key?.startsWith(prefix)) continue
    try { legacy.value.push({ date: key.slice(prefix.length), ...JSON.parse(localStorage.getItem(key)) }) }
    catch { legacy.value.push({ date: key.slice(prefix.length), invalid: true }) }
  }
  loadSummary()
})
</script>
<template>
  <div class="st">
    <section class="st__card"><h3 class="st__card-title">门店日结</h3>
      <p class="st__reason">当前提供所选门店的当日收支查询。交班功能待班次范围完善后开放。</p>
      <p v-for="record in legacy" :key="record.date" class="st__reason" role="status">已保留旧交班记录，原门店范围待核对。{{ record.date }} · {{ record.request?.idemKey ? `原申请：${record.request.idemKey}` : '旧草稿未自动用于当前门店。' }} 请联系店长核对原记录。</p>
      <p v-if="loading">正在加载门店日结…</p>
    </section>
      <section v-if="canViewReport" class="st__card">
        <header class="st__card-head"><h3 class="st__card-title">日结 · 五渠道收支</h3><span class="st__asof">{{ summary?.asOf }}</span></header>
        <p v-if="summaryError" class="st__reason" role="alert">{{ summaryError }} <UiButton variant="ghost" @click="loadSummary">重试报表</UiButton></p>
        <template v-if="summary">
          <div class="st__channel-list">
            <div v-for="channel in summary.channels" :key="channel.code" class="st__channel">
              <h4>{{ channel.label }}</h4>
              <dl><div><dt>实收</dt><dd class="num">{{ money(channel.amount) }}</dd></div>
                <div><dt>退款</dt><dd class="num">{{ channel.refund == null ? '—' : money(channel.refund) }}</dd></div>
                <div><dt>净额</dt><dd class="num">{{ channel.net == null ? '—' : money(channel.net) }}</dd></div></dl>
            </div>
          </div>
          <dl class="st__stats">
            <div><dt>实收合计</dt><dd class="num">{{ money(summary.totals?.income) }}</dd></div>
            <div><dt>退款合计</dt><dd class="num">{{ money(summary.totals?.refund) }}</dd></div>
            <div><dt>净额合计</dt><dd class="num">{{ money(summary.totals?.net) }}</dd></div>
            <div><dt>支付订单数</dt><dd class="num">{{ summary.stats.orderCount ?? '—' }}</dd></div>
            <div><dt>退款笔数</dt><dd class="num">{{ summary.stats.refundCount }}</dd></div>
            <div><dt>优惠金额</dt><dd class="num">{{ money(summary.stats.discount) }}</dd></div>
          </dl>
          <p class="st__reason">收款和退款按各自发生日统计；跨日退款可使当天净额为负。储值本金、赠金及积分是资产消费，充值另行统计。</p>
          <p v-if="summary.restrictedMetrics?.includes('TENANT_DAILY_CHECK')" class="st__reason">仅核对当前门店范围内的订单、收款和退款，未包含全主体对账。</p>
          <p v-else-if="summary.restrictedMetrics?.length" class="st__reason">部分对账指标在当前范围不可用。</p>
          <p v-if="summary.checkResult && summary.checkResult !== 'OK'" class="st__reason" role="alert">对账提示：{{ summary.checkResult }}</p>
        </template>
      </section>

    <section v-if="!canViewReport" class="st__card">查看日结报表需要报表权限。</section>
    <UiButton variant="secondary" @click="router.push('/table')">返回桌台</UiButton>
  </div>
</template>
<style scoped>
.st__channel { border-bottom: 1px solid var(--divider); padding: 12px 0; }
.st__channel h4 { margin: 0 0 8px; font-size: var(--fs-body); }
.st__channel dl { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; margin: 0; }
.st__channel dl > div { min-width: 0; }
.st__channel dt { color: var(--n-600); font-size: var(--fs-label); }
.st__channel dd { margin: 4px 0 0; overflow-wrap: anywhere; font-weight: 600; }
.st__receipt-list dd { overflow-wrap: anywhere; }
.st {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
.st__card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: var(--card-pad);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.st__card-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}
.st__card-title {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.st__asof {
  font-size: var(--fs-label);
  color: var(--n-600);
}

.st__tbl {
  width: 100%;
  border-collapse: collapse;
}
.st__tbl th,
.st__tbl td {
  height: 36px;
  padding: 0;
  border-bottom: 1px solid var(--divider);
  font-size: var(--fs-body-sm);
  font-weight: 400;
  color: var(--n-800);
  text-align: left;
}
.st__tbl td {
  text-align: right;
  width: 33%;
}
.st__stats {
  margin: 4px 0 0;
}
.st__stats > div {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 4px 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.st__stats dt {
  margin: 0;
}
.st__stats dd {
  margin: 0 0 0 auto;
}
.st__stats-member {
  flex-wrap: wrap;
}
.st__stats-note {
  flex-basis: 100%;
  font-size: var(--fs-label);
  color: var(--n-600);
}

.st__diff {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.st__diff-num {
  margin-left: auto;
  font-size: var(--fs-title-card);
  font-weight: 700;
}

/* 禁用原因：相邻可见 12px --n-600 */
.st__reason {
  margin: 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}

.st__banner {
  padding: 12px;
  border-radius: var(--r-md);
  background: var(--warning-bg);
  border-left: 3px solid var(--warning);
}
.st__banner p {
  margin: 0 0 8px;
  font-size: var(--fs-caption);
  color: var(--warning-text);
}
.st__ack {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
  cursor: pointer;
}

.st__inline {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.st__confirm {
  margin: 0;
}
.st__confirm > div {
  display: flex;
  justify-content: space-between;
  padding: 4px 0;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
.st__confirm dt {
  color: var(--n-600);
}
.st__confirm dd {
  margin: 0;
  font-weight: 700;
}
.st__confirm .is-bad {
  color: var(--danger-text);
}

/* 回执 */
.st__receipt {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: var(--card-pad);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.st__receipt-title {
  margin: 0;
  font-size: var(--fs-title-section);
  font-weight: 700;
  color: var(--n-900);
}
.st__receipt-no {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.st__receipt-list {
  margin: 0;
}
.st__receipt-list > div {
  display: flex;
  justify-content: space-between;
  padding: 6px 0;
  border-bottom: 1px solid var(--divider);
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
.st__receipt-list dt {
  color: var(--n-600);
}
.st__receipt-list dd {
  margin: 0;
  font-weight: 700;
}
.st__receipt-note {
  margin: 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
.st__receipt-actions {
  display: flex;
  gap: 8px;
  margin-top: 4px;
}
.st__receipt-actions :deep(svg) {
  width: 18px;
  height: 18px;
}

@media print {
  .st__receipt-actions {
    display: none;
  }
}
</style>
