<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { UiButton, UiCard } from '@/components/ui/index.js'
import PageNavigation from '@/components/ui/PageNavigation.vue'
import { api, getToken } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { ADJUSTMENT_STATUS, assetValue } from '@/utils/memberAsset.js'
import { ADJUSTABLE, adjustmentStatus } from '@/utils/assetAdjustment.js'
const route = useRoute(), router = useRouter(), perm = usePermissionStore()
const filter = ref({ status: '', kind: '', memberId: '' }), applied = ref({}), page = ref(1), total = ref(0), rows = ref([]), loading = ref(false), error = ref('')
const retry = ref(null)
const allowed = computed(() => perm.can('member:asset:view') && perm.shopScope?.mode === 'ALL' && (perm.can('member:asset:adjust') || perm.can('member:asset:review')))
const identity = () => `${perm.user?.merchantId}:${perm.user?.id}:${JSON.stringify(perm.shopScope)}:${allowed.value}`
let sequence = 0, disposed = false
async function load(number = page.value, query = applied.value) {
  if (!allowed.value || disposed) return
  if (loading.value) return
  const request = ++sequence, actor = identity(), token = getToken(); loading.value = true; error.value = ''; retry.value = { number, query: { ...query } }
  try {
    const result = await api.account.assetAdjustments({ ...query, page: number, pageSize: 20 })
    if (disposed || request !== sequence || actor !== identity() || token !== getToken()) return
    if (!Array.isArray(result?.records) || result.page !== number || result.pageSize !== 20 || !Number.isSafeInteger(result.total)) throw Error('申请列表响应不一致')
    if (!result.records.length && number > 1 && result.total < (number - 1) * 20 + 1) { loading.value = false; return load(Math.max(1, Math.ceil(result.total / 20)), query) }
    rows.value = result.records; page.value = number; total.value = result.total; applied.value = { ...query }
    retry.value = null
    await router.replace({ path: '/member/asset-adjustments', query: { ...query, page: String(number) } })
  } catch (failure) {
    if (!disposed && request === sequence && actor === identity()) { error.value = failure.message || '列表读取失败，原页已保留'; if ([2001, 2002, 2003, 2004].includes(failure.code)) rows.value = [] }
  } finally { if (!disposed && request === sequence) loading.value = false }
}
function search() {
  if (filter.value.memberId && !/^[1-9]\d*$/.test(filter.value.memberId)) { error.value = '会员编号须为有效整数编号'; return }
  return load(1, { ...filter.value })
}
function retryLoad() { return retry.value ? load(retry.value.number, retry.value.query) : load() }
function detail(row) { return router.push({ path: `/member/asset-adjustments/${encodeURIComponent(row.applicationNo)}`, query: { list: JSON.stringify({ ...applied.value, page: String(page.value) }) } }) }
function start() {
  filter.value = { status: route.query.status || '', kind: route.query.kind || '', memberId: route.query.memberId || '' }; applied.value = { ...filter.value }
  const number = Number(route.query.page); return load(Number.isSafeInteger(number) && number > 0 ? number : 1)
}
watch(identity, () => { ++sequence; rows.value = []; loading.value = false; error.value = '身份或授权已变化，请重新加载' })
onMounted(start); onBeforeUnmount(() => { disposed = true; ++sequence })
</script>
<template>
  <div class="adjust-list">
    <div class="adjust-list__bar"><UiButton variant="ghost" @click="router.push('/member')">返回会员列表</UiButton><h2>资产调整申请</h2><UiButton variant="secondary" @click="router.push('/member/asset-adjustment-policy')">查看调整政策</UiButton></div>
    <p v-if="!allowed" role="alert">需要全商户范围、资产查看权限及申请或复核权限。</p>
    <p v-else>申请只生成待复核记录；仅系统执行成功后产生资产流水。申请人查看自己的申请，复核人按当前权限查看。</p>
    <form v-if="allowed" class="adjust-list__bar" @submit.prevent="search">
      <label>状态<select v-model="filter.status"><option value="">全部</option><option v-for="(label,key) in ADJUSTMENT_STATUS" :key="key" :value="key">{{ label }}</option></select></label>
      <label>资产<select v-model="filter.kind"><option value="">全部</option><option v-for="(label,key) in ADJUSTABLE" :key="key" :value="key">{{ label }}</option></select></label>
      <label>会员编号<input v-model="filter.memberId" inputmode="numeric"></label><UiButton type="submit" :disabled="loading">查询申请</UiButton>
    </form>
    <p v-if="error" role="alert">{{ error }} <UiButton variant="secondary" :disabled="loading || !allowed" @click="retryLoad">重试原查询</UiButton></p>
    <UiCard v-if="allowed"><p v-if="loading" role="status">正在读取申请…</p><p v-if="!loading && !error && !rows.length">没有符合条件的申请。从会员列表选择会员可发起调整。</p>
      <div v-for="row in rows" :key="row.applicationNo" class="adjust-list__row"><div><strong>{{ row.applicationNo }}</strong><p>会员 #{{ row.memberId }} · {{ assetValue(row.delta, row.kind, true) }}</p><p>{{ adjustmentStatus(row) }}</p></div><UiButton variant="secondary" @click="detail(row)">查看申请</UiButton></div>
      <PageNavigation :page="page" :page-size="20" :total="total" :loading="loading" @change="load($event)" />
    </UiCard>
  </div>
</template>
<style scoped>
.adjust-list { display:grid; gap:var(--gap-card); }.adjust-list__bar { display:flex;align-items:end;gap:12px;flex-wrap:wrap; }h2{font-size:var(--fs-title-section);margin:0}label{display:grid;gap:4px;font-size:var(--fs-body-sm)}input,select{min-height:var(--tap-min);border:1px solid var(--border);border-radius:var(--r-sm);padding:8px 12px;background:var(--card-bg);color:var(--n-800)}.adjust-list__row{display:flex;align-items:center;justify-content:space-between;gap:16px;padding:16px 0;border-bottom:1px solid var(--border)}p{color:var(--n-700);overflow-wrap:anywhere}
</style>
