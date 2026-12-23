<script setup>
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { UiButton } from '@/components/ui/index.js'
import { api } from '@/api/index.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { money } from '@/utils/format.js'

const route = useRoute(), router = useRouter(), shops = useShopContextStore(), active = useContextLifetime()
const scope = shops.selection.mode === 'SHOP' ? shops.selection.shopId : 'ALL_AUTHORIZED'
const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
const dateStart = ref(today), dateEnd = ref(today), orderBy = ref('totalPayAmount')
const page = ref(1), data = ref(null), loading = ref(false), error = ref('')
let sequence = 0
const dateValue = value => typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : today
async function load() {
  const run = ++sequence
  dateStart.value = dateValue(route.query.dateStart); dateEnd.value = dateValue(route.query.dateEnd)
  orderBy.value = ['totalPayAmount', 'orderCount', 'lastConsumedAt'].includes(route.query.orderBy) ? route.query.orderBy : 'totalPayAmount'
  const requested = Number(route.query.page)
  page.value = route.query.scope === scope && Number.isSafeInteger(requested) && requested > 0 ? requested : 1
  loading.value = true; error.value = ''; data.value = null
  try {
    const result = await api.report.member({ dateStart: dateStart.value, dateEnd: dateEnd.value, orderBy: orderBy.value, page: page.value, pageSize: 20 })
    if (active() && run === sequence) data.value = result
  } catch (failure) { if (active() && run === sequence) error.value = failure.message || '消费报表未加载' }
  finally { if (active() && run === sequence) loading.value = false }
}
async function query(nextPage = 1) {
  if (dateStart.value > dateEnd.value) { error.value = '开始日期不能晚于结束日期'; return }
  const next = { dateStart: dateStart.value, dateEnd: dateEnd.value, orderBy: orderBy.value, page: String(nextPage), scope }
  if (Object.entries(next).every(([key, value]) => route.query[key] === value)) await load()
  else await router.push({ query: next })
}
watch(() => route.query, load)
onMounted(load)
</script>

<template>
  <div class="member-report">
    <header><h1>会员消费报表</h1><p>{{ shops.label }} · 按收款与退款各自发生日统计，时区为北京时间。</p></header>
    <form class="member-report__filters" @submit.prevent="query(1)">
      <label>开始日期<input v-model="dateStart" type="date" required /></label>
      <label>结束日期<input v-model="dateEnd" type="date" required /></label>
      <label>排序<select v-model="orderBy"><option value="totalPayAmount">净消费额</option><option value="orderCount">订单数</option><option value="lastConsumedAt">最近消费</option></select></label>
      <UiButton type="submit" :loading="loading">查询</UiButton>
    </form>
    <p class="member-report__note">仅列出统计期内有有效订单的会员；只有退款且当期无有效订单的会员不入榜。因此榜单合计不代表门店总营收。会员共享资产请在会员管理中按权限查询。</p>
    <p v-if="loading" role="status">正在加载消费报表…</p>
    <p v-else-if="error" role="alert">{{ error }} <UiButton variant="ghost" @click="load">重试</UiButton></p>
    <template v-else-if="data">
      <p v-if="!data.records.length" role="status">当前范围和日期没有符合条件的消费记录。</p>
      <div v-else class="member-report__rows">
        <article v-for="row in data.records" :key="row.memberId" class="member-report__row">
          <h2>{{ row.nickname || '未提供昵称' }}</h2><p>{{ row.phoneMasked || '未提供手机号' }} · 会员 {{ row.memberId }}</p>
          <dl><div><dt>净消费额</dt><dd>{{ money(row.totalPayAmount / 100) }}</dd></div>
            <div><dt>有效订单</dt><dd>{{ row.orderCount }}</dd></div>
            <div><dt>微信净额</dt><dd>{{ money(row.totalWxpayAmount / 100) }}</dd></div>
            <div><dt>现金净额</dt><dd>{{ money(row.totalCashAmount / 100) }}</dd></div></dl>
          <p>最近消费 {{ row.lastConsumedAt?.replace('T', ' ') || '—' }}</p>
        </article>
      </div>
      <nav class="member-report__pager" aria-label="报表分页">
        <UiButton variant="secondary" :disabled="page <= 1 || loading" @click="query(page - 1)">上一页</UiButton>
        <span>第 {{ page }} 页 · 共 {{ data.total }} 位会员</span>
        <UiButton variant="secondary" :disabled="page * 20 >= data.total || loading" @click="query(page + 1)">下一页</UiButton>
      </nav>
    </template>
  </div>
</template>

<style scoped>
.member-report { display:flex; flex-direction:column; gap:16px; padding-bottom:32px; min-width:0; }
h1 { margin:0; font-size:var(--fs-title-page); } h2 { margin:0; font-size:var(--fs-title-card); }
p { margin:8px 0 0; color:var(--n-600); overflow-wrap:anywhere; }
.member-report__filters { display:flex; flex-wrap:wrap; align-items:end; gap:12px; }
label { display:flex; flex-direction:column; gap:6px; flex:1 1 160px; min-width:0; }
input, select { min-height:44px; min-width:0; max-width:100%; padding:8px 10px; border:1px solid var(--border); border-radius:var(--r-sm); color:var(--n-900); background:var(--card-bg); font:inherit; }
.member-report__note { padding:12px; background:var(--n-50); border-radius:var(--r-sm); }
.member-report__rows { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,320px),1fr)); gap:16px; }
.member-report__row { min-width:0; padding:var(--card-pad); border:1px solid var(--border); border-radius:var(--r-md); background:var(--card-bg); }
dl { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:16px; } dt { color:var(--n-600); } dd { margin:4px 0 0; font-size:var(--fs-title-card); font-weight:600; overflow-wrap:anywhere; }
.member-report__pager { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:12px; }
</style>
