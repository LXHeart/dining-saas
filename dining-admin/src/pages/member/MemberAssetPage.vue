<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { UiButton, UiCard, UiDrawer } from '@/components/ui/index.js'
import { api, getToken } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { ASSET_KINDS, assetValue, flowPage, sourceFields, storedRefundSource, storedRefundView } from '@/utils/memberAsset.js'

const route = useRoute(), router = useRouter(), perm = usePermissionStore()
const memberId = computed(() => String(route.params.id))
const kind = ref('POINT'), dateStart = ref(''), dateEnd = ref('')
const rows = ref([]), page = ref(1), total = ref(0), hasMore = ref(false)
const snapshot = ref(null), cursors = ref({ 1: null }), loading = ref(false), error = ref(''), storageError = ref('')
const source = ref(null), sourceRow = ref(null), sourceOpen = ref(false), sourceBusy = ref(false), sourceError = ref('')
const applied = ref({ kind: 'POINT', dateStart: '', dateEnd: '' }), retry = ref(null)
const allowed = computed(() => perm.can('member:asset:view'))
const storedRefund = computed(() => storedRefundView(source.value))
const canOpenAdjustment = computed(() => source.value?.type === 'ASSET_ADJUSTMENT' && source.value.canOpen && source.value.detail?.applicationNo
  && adjustmentSourceAllowed(source.value.detail))
function adjustmentSourceAllowed(detail) {
  return perm.shopScope?.mode === 'ALL' && (perm.can('member:asset:review') || perm.can('member:asset:adjust') && detail?.applicantId === String(perm.user?.id))
    && (detail?.kind === 'POINT' || ['PRINCIPAL','GIFT'].includes(detail?.kind) && perm.can('stored:refund'))
}
let generation = 0, disposed = false, sourceSequence = 0
const identity = () => `${perm.user?.merchantId || ''}:${perm.user?.id || ''}`
const authorization = () => JSON.stringify([perm.shopScope, ...['member:asset:view', 'member:asset:adjust', 'member:asset:review', 'table:operate', 'order:refund', 'stored:refund'].map(code => perm.can(code))])
const storageKey = () => `member-assets:v1:${identity()}:${memberId.value}`
const capture = () => ({ generation, token: getToken(), identity: identity(), member: memberId.value, authorization: authorization() })
const current = state => !disposed && allowed.value && state.generation === generation && state.token === getToken() && state.identity === identity() && state.member === memberId.value && state.authorization === authorization()

function saveView() {
  try {
    sessionStorage.setItem(storageKey(), JSON.stringify({ applied: applied.value, page: page.value, snapshot: snapshot.value, cursors: cursors.value }))
    storageError.value = ''
    return true
  } catch { storageError.value = '当前筛选和页码保存失败，离页后可能无法恢复'; return false }
}
function reset() {
  ++generation; ++sourceSequence
  rows.value = []; page.value = 1; total.value = 0; hasMore.value = false; snapshot.value = null; cursors.value = { 1: null }
  loading.value = false; retry.value = null; source.value = null; sourceRow.value = null; sourceOpen.value = false; sourceBusy.value = false
}
function revoke() { reset(); error.value = '当前账号已无会员资产查看权限' }
async function load(target = page.value, queryOverride = null) {
  if (!allowed.value || disposed || loading.value) return
  const query = queryOverride || { ...applied.value, page: target, pageSize: 20,
    ...(snapshot.value != null ? { snapshotMaxId: snapshot.value } : {}),
    ...(target > 1 ? { cursorBeforeId: cursors.value[target] } : {}) }
  if (target > 1 && (!query.snapshotMaxId || !query.cursorBeforeId)) { error.value = '缺少前页游标，请刷新流水'; return }
  const state = capture(); loading.value = true; error.value = ''; retry.value = { ...query }
  try {
    const result = flowPage(await api.account.memberAssetFlows(memberId.value, query), query)
    if (!current(state)) return
    rows.value = result.records; page.value = result.page; total.value = result.total; hasMore.value = result.hasMore
    snapshot.value = result.snapshotMaxId
    if (result.hasMore) cursors.value[result.page + 1] = result.nextCursor
    retry.value = null; saveView()
  } catch (failure) {
    if (current(state)) {
      if ([2001, 2002, 2003, 2004].includes(failure.code)) revoke()
      else error.value = failure.message || '流水读取失败，原页内容已保留'
    }
  } finally { if (current(state)) loading.value = false }
}
async function applyFilters() {
  if (!ASSET_KINDS[kind.value] || Boolean(dateStart.value) !== Boolean(dateEnd.value) || dateStart.value > dateEnd.value) {
    error.value = '请选择有效的资产，并填写成对且先后正确的上海日期'; return
  }
  reset(); applied.value = { kind: kind.value, dateStart: dateStart.value, dateEnd: dateEnd.value }
  return load(1)
}
function retryLoad() { return retry.value ? load(retry.value.page, retry.value) : load() }
async function restore() {
  reset(); error.value = ''; storageError.value = ''
  if (!allowed.value) { revoke(); return }
  try {
    const saved = JSON.parse(sessionStorage.getItem(storageKey()) || 'null')
    if (saved && ASSET_KINDS[saved.applied?.kind] && Number.isSafeInteger(saved.page) && saved.page > 0 && /^\d+$/.test(saved.snapshot)
      && saved.cursors && (saved.page === 1 || /^[1-9]\d*$/.test(saved.cursors[saved.page]))) {
      applied.value = saved.applied; kind.value = saved.applied.kind; dateStart.value = saved.applied.dateStart || ''; dateEnd.value = saved.applied.dateEnd || ''
      page.value = saved.page; snapshot.value = saved.snapshot; cursors.value = saved.cursors
    } else { applied.value = { kind: 'POINT', dateStart: '', dateEnd: '' }; kind.value = 'POINT'; dateStart.value = ''; dateEnd.value = '' }
  } catch { storageError.value = '上次流水位置不可读取，已从第一页重新加载' }
  return load()
}
async function openSource(row) {
  if (!allowed.value || !row || sourceBusy.value) return
  const state = capture(), sequence = ++sourceSequence
  sourceOpen.value = true; sourceBusy.value = true; source.value = null; sourceRow.value = row; sourceError.value = ''
  try {
    const result = await api.account.memberAssetSource(memberId.value, row.kind, row.flowId)
    if (!current(state) || sequence !== sourceSequence || !sourceOpen.value) return
    if (!result || typeof result.canOpen !== 'boolean') throw new Error('来源响应不可用')
    if (result.canOpen && (result.type === 'STORED_REFUND' && (perm.shopScope?.mode !== 'ALL' || !perm.can('stored:refund'))
      || result.type === 'ASSET_ADJUSTMENT' && result.detail && !adjustmentSourceAllowed(result.detail))) {
      source.value = { type: 'NONE', canOpen: false, reason: '当前来源入口不可打开，请核对该来源的权限与范围' }; return
    }
    source.value = result.canOpen ? result.type === 'STORED_REFUND' ? storedRefundSource(result, row) : result
      : { type: 'NONE', canOpen: false, reason: result.reason || '当前来源入口不可打开' }
  } catch (failure) {
    if (current(state) && sequence === sourceSequence) sourceError.value = failure.message || '来源读取失败，请重试'
  } finally { if (current(state) && sequence === sourceSequence) sourceBusy.value = false }
}
function closeSource() {
  ++sourceSequence; sourceBusy.value = false; sourceOpen.value = false; source.value = null
  return load()
}
function backToMembers() {
  saveView()
  return router.push({ path: '/member', query: { page: route.query.listPage || '1', keyword: route.query.listKeyword || '' } })
}
function openAdjustment() {
  if (!allowed.value || !canOpenAdjustment.value || !saveView()) return
  return router.push({ path: `/member/asset-adjustments/${encodeURIComponent(source.value.detail.applicationNo)}`, query: { assetMember: memberId.value, assetListPage: route.query.listPage || '1', assetListKeyword: route.query.listKeyword || '' } })
}
watch(() => `${identity()}:${memberId.value}`, restore)
watch(authorization, () => { if (allowed.value) { reset(); error.value = '资产或来源授权范围已更新，请重新读取'; } })
watch(allowed, value => { if (!value) revoke() })
onBeforeUnmount(() => { disposed = true; ++generation; ++sourceSequence })
onMounted(restore)
</script>

<template>
  <div class="assets">
    <div class="assets__heading"><UiButton variant="ghost" @click="backToMembers">返回会员列表</UiButton><h2>会员 #{{ memberId }} · 资产流水</h2></div>
    <p class="assets__hint">本主体共享资产；积分、成长值、本金与赠金分别记账。日期按上海自然日，包含开始日和结束日。</p>
    <form class="assets__filters" @submit.prevent="applyFilters">
      <label>资产<select v-model="kind"><option v-for="(label, value) in ASSET_KINDS" :key="value" :value="value">{{ label }}</option></select></label>
      <label>开始日期<input v-model="dateStart" type="date"></label><label>结束日期<input v-model="dateEnd" type="date"></label>
      <UiButton type="submit" :disabled="!allowed">查询 / 刷新流水</UiButton>
    </form>
    <p v-if="storageError" role="alert">{{ storageError }}</p>
    <p v-if="error" role="alert">{{ error }} <UiButton variant="secondary" :disabled="loading || !allowed" @click="retryLoad">重试原页</UiButton></p>
    <UiCard>
      <p v-if="loading" role="status">正在读取 {{ ASSET_KINDS[applied.kind] }} 流水…</p>
      <p v-if="!loading && !error && !rows.length">所选日期没有{{ ASSET_KINDS[applied.kind] }}流水，可调整日期后查询。</p>
      <div v-if="rows.length" class="assets__table">
        <table><thead><tr><th>时间 / 流水</th><th>变动</th><th>变动前</th><th>变动后</th><th>说明 / 来源</th></tr></thead>
          <tbody><tr v-for="row in rows" :key="row.flowId">
            <td>{{ row.occurredAt }}<small>#{{ row.flowId }}</small></td><td>{{ assetValue(row.amount, row.kind, true) }}</td>
            <td>{{ assetValue(row.beforeBalance, row.kind) }}</td><td>{{ assetValue(row.afterBalance, row.kind) }}</td>
            <td>{{ row.remark || '—' }}<div><UiButton variant="ghost" size="sm" :disabled="sourceBusy" @click="openSource(row)">查看来源</UiButton><small v-if="!row.source?.canOpen">{{ row.source?.reason || '来源待核对' }}</small></div></td>
          </tr></tbody>
        </table>
      </div>
      <div class="assets__pagination"><span>第 {{ page }} 页 · {{ total }} 条 · 每页 20 条</span>
        <UiButton variant="secondary" :disabled="loading || page <= 1 || !allowed" @click="load(page - 1)">上一页</UiButton>
        <UiButton variant="secondary" :disabled="loading || !hasMore || !allowed" @click="load(page + 1)">下一页</UiButton>
      </div>
    </UiCard>
    <UiDrawer v-model="sourceOpen" title="流水来源" placement="right" @close="closeSource">
      <p v-if="sourceBusy" role="status">正在重新核验来源权限…</p>
      <p v-if="sourceError" role="alert">{{ sourceError }} <UiButton :disabled="sourceBusy" @click="openSource(sourceRow)">重试来源</UiButton></p>
      <p v-if="source && !source.canOpen">{{ source.reason }}</p>
      <template v-if="source?.canOpen">
        <dl class="assets__detail"><div v-for="field in sourceFields(source)" :key="field.key"><dt>{{ field.label }}</dt><dd>{{ field.text }}</dd></div></dl>
        <template v-if="storedRefund">
          <p v-if="storedRefund.warning" role="alert">{{ storedRefund.warning }}</p>
          <h3>原退款全部分段（{{ storedRefund.segments.length }} 段）</h3>
          <div class="assets__table"><table><thead><tr><th>分段 / 原充值</th><th>本金</th><th>分段状态</th><th>渠道状态 / 确认时间</th></tr></thead>
            <tbody><tr v-for="segment in storedRefund.segments" :key="segment.key"><td>第 {{ segment.seq }} 段<small>{{ segment.rechargeNo }}</small></td><td>{{ segment.amount }}</td><td>{{ segment.status }}</td><td>{{ segment.channelStatus }}<small>{{ segment.channelConfirmedAt }}</small></td></tr></tbody>
          </table></div>
          <p v-if="!storedRefund.segments.length">暂无可核对分段，请重试来源。</p>
        </template>
        <p v-if="!source.detail">来源已授权，但明细暂不可用，请重试查询。<UiButton :disabled="sourceBusy" @click="openSource(sourceRow)">重试来源</UiButton></p>
        <UiButton v-if="storedRefund?.warning" :disabled="sourceBusy" @click="openSource(sourceRow)">重试来源</UiButton>
        <UiButton v-if="canOpenAdjustment" variant="secondary" @click="openAdjustment">查看申请与复核记录</UiButton>
      </template>
    </UiDrawer>
  </div>
</template>

<style scoped>
.assets { display: grid; gap: var(--gap-card); }
.assets__heading,.assets__filters,.assets__pagination { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
h2 { font-size: var(--fs-title-section); margin: 0; }
.assets__hint,small { color: var(--n-600); font-size: var(--fs-caption); }
.assets__filters label { display: grid; gap: 4px; font-size: var(--fs-body-sm); }
input,select { min-height: var(--tap-min); border: 1px solid var(--border); border-radius: var(--r-sm); padding: 8px 12px; color: var(--n-800); background: var(--card-bg); }
.assets__table { overflow-x: auto; } table { width: 100%; border-collapse: collapse; font-size: var(--fs-body-sm); }
th,td { padding: 12px; text-align: left; border-bottom: 1px solid var(--border); vertical-align: top; } th { color: var(--n-600); font-weight: 500; } small { display: block; margin-top: 4px; }
.assets__detail { display: grid; gap: 16px; }.assets__detail div { display: grid; grid-template-columns: 100px 1fr; gap: 12px; }.assets__detail dt { color: var(--n-600); }.assets__detail dd { margin: 0; overflow-wrap: anywhere; }
.assets__pagination { justify-content: flex-end; padding-top: 16px; }
@media(max-width:768px) { .assets__table table { min-width: 650px; } .assets__filters { align-items: flex-end; } }
</style>
