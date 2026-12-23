<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { UiButton, UiCard, UiInput, UiSwitch, UiTag, ActionBar } from '@/components/ui/index.js'
import PageNavigation from '@/components/ui/PageNavigation.vue'
import { useShopContextStore } from '@/stores/shopContext.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { api } from '@/api/index.js'
import { operationKey } from '@/utils/fundsOperation.js'
import { catalogCopy, catalogKey, readCatalogDraft, writeCatalogDraft, catalogReceipt, catalogRejected, homePublishFields, shanghaiInput } from '@/utils/catalogDraft.js'
import { money } from '@/utils/format.js'

const props = defineProps({ blockId: { type: String, default: null } })
const shops = useShopContextStore(), perm = usePermissionStore(), active = useContextLifetime(), router = useRouter()
const initialId = props.blockId, blockId = ref(initialId), key = catalogKey(shops, 'home-content', initialId || 'new')
const form = ref({ title: '', sort: 0, status: 1, startAt: '', endAt: '', items: [] })
const loading = ref(true), ready = ref(false), busy = ref(false), dirty = ref(false), error = ref(''), notice = ref('')
const expectedRevision = ref(null), conflict = ref(false), pending = ref(null), lastReceipt = ref(null), published = ref(null)
const preview = ref(null), previewBusy = ref(false), previewError = ref('')
const candidates = ref([]), candidatePage = ref(1), candidateTotal = ref(0), candidateLoading = ref(false), candidateError = ref(''), keyword = ref(''), addingId = ref(null)
const failedImages = ref({})
const allowed = computed(() => perm.can('home:config'))
let editRevision = 0, hydration = false, readSequence = 0, previewSequence = 0
function persist(nextPending = pending.value) {
  writeCatalogDraft(key, { form: form.value, editRevision, blockId: blockId.value, expectedRevision: expectedRevision.value, pending: nextPending })
}
watch(form, () => {
  if (hydration || loading.value || !active()) return
  editRevision++; dirty.value = true; preview.value = null; previewSequence++
  try { persist() } catch { error.value = '推荐草稿保存失败，请勿离开' }
}, { deep: true, flush: 'sync' })
function canLeave() {
  if (busy.value) return false
  if (!ready.value || (!dirty.value && !pending.value)) return true
  try { persist(); return true } catch { error.value = '推荐草稿保存失败，请勿离开'; return false }
}
defineExpose({ canLeave })
function saveDraft() {
  if (!ready.value || !active()) return
  try { persist(); notice.value = '推荐草稿已保存到当前账号与门店，顾客仍看到上次发布内容' }
  catch { error.value = '推荐草稿保存失败，请勿离开' }
}
function content(value, id) {
  if (!value?.block || String(value.block.id) !== String(id) || String(value.block.shopId) !== String(shops.selection.shopId)
    || value.block.type !== 3 || typeof value.revision !== 'string' || !/^[a-f0-9]{64}$/.test(value.revision) || !Array.isArray(value.items)
    || value.items.some(item => !item.refId || typeof item.available !== 'boolean')) throw new Error('商品推荐内容或版本不一致，请重新读取')
  return value
}
function editForm(data) {
  return { title: data.block.title, sort: data.block.sort, status: data.block.status,
    startAt: shanghaiInput(data.block.startAt), endAt: shanghaiInput(data.block.endAt), items: catalogCopy(data.items) }
}
async function load() {
  if (!active() || busy.value) return
  loading.value = true; ready.value = false; error.value = ''
  try {
    const saved = readCatalogDraft(key)
    if (saved && (!Array.isArray(saved.form.items) || (initialId && String(saved.blockId) !== initialId))) throw new Error('推荐草稿对象不一致，原记录未覆盖')
    if (saved?.pending && (saved.pending.operation !== 'HOME_PUBLISH' || !saved.pending.body?.requestId || !Number.isSafeInteger(saved.pending.editRevision))) throw new Error('原发布请求待核对，原记录未覆盖')
    const id = saved?.blockId || initialId, data = id ? content(await api.homeBlock.content(id), id) : null
    if (!active()) return
    hydration = true; blockId.value = id; published.value = data
    form.value = saved ? saved.form : data ? editForm(data) : { title: '', sort: 0, status: 1, startAt: '', endAt: '', items: [] }
    expectedRevision.value = saved ? saved.expectedRevision : data?.revision || null
    pending.value = saved?.pending || null; editRevision = saved?.editRevision || 0; dirty.value = !!saved
    conflict.value = !!data && expectedRevision.value !== data.revision
    if (saved) notice.value = '已恢复本店推荐草稿；发布前请重新预览，待核对请求沿原编号查询'
    hydration = false; ready.value = true
  } catch (failure) { if (active()) error.value = failure.message || '推荐内容读取失败' }
  finally { hydration = false; if (active()) loading.value = false }
}
async function loadCandidates(page = 1) {
  if (!active() || !allowed.value) return
  const sequence = ++readSequence
  candidateLoading.value = true; candidateError.value = ''; candidatePage.value = page
  try {
    const data = await api.dish.page({ page, pageSize: 20, keyword: keyword.value.trim() })
    if (!active() || sequence !== readSequence) return
    candidates.value = data.records; candidateTotal.value = data.total
  } catch (failure) { if (active() && sequence === readSequence) candidateError.value = failure.message || '候选菜品未加载，请重试' }
  finally { if (active() && sequence === readSequence) candidateLoading.value = false }
}
onMounted(async () => { await load(); if (ready.value && active()) await loadCandidates() })
async function addDish(row) {
  if (!ready.value || !allowed.value || addingId.value || !active()) return
  if (form.value.items.some(item => String(item.refId) === String(row.id))) return
  if (form.value.items.length >= 50) { error.value = '每块最多选择 50 道菜'; return }
  addingId.value = String(row.id); error.value = ''
  try {
    const data = await api.dish.detail(row.id)
    if (!active()) return
    const dish = data?.dish
    if (!dish || String(dish.id) !== String(row.id) || String(dish.shopId) !== String(shops.selection.shopId) || dish.type !== 1 || dish.status !== 1) throw new Error('请选择本店已上架的普通菜品；套餐或下架菜品不能加入')
    if (form.value.items.length >= 50 || form.value.items.some(item => String(item.refId) === String(row.id))) return
    form.value.items.push({ itemId: null, refType: 1, refId: String(dish.id), sort: form.value.items.length, available: true, reason: null,
      dish: { type: dish.type, name: dish.name, imageUrl: dish.imageUrl, price: dish.price, vipPrice: dish.vipPrice, soldOut: dish.soldOut === 1, monthlySales: dish.monthlySales } })
  } catch (failure) { if (active()) error.value = failure.message || '菜品详情未核对，未加入推荐' }
  finally { if (active()) addingId.value = null }
}
function move(index, delta) {
  const target = index + delta
  if (target < 0 || target >= form.value.items.length) return
  const items = [...form.value.items]; [items[index], items[target]] = [items[target], items[index]]; form.value.items = items
}
function remove(index) { if (index >= 0 && index < form.value.items.length) form.value.items.splice(index, 1) }
async function previewDraft() {
  if (!ready.value || !allowed.value || previewBusy.value || !active()) return
  let body
  try { body = { blockId: blockId.value, ...homePublishFields(form.value) } } catch (failure) { previewError.value = failure.message; return }
  const revision = editRevision, sequence = ++previewSequence
  previewBusy.value = true; previewError.value = ''; preview.value = null
  try {
    const value = await api.homeBlock.preview(body)
    if (!active() || revision !== editRevision || sequence !== previewSequence) return
    if (value?.renderModel?.block?.type !== 3 || !Array.isArray(value.renderModel.items) || !Array.isArray(value.invalidRefs)
      || value.renderModel.items.some(item => item.refType !== 1 || !item.refId || !item.dish) || !value.serverTime) throw new Error('预览返回格式不完整，请重试')
    const seen = [...value.renderModel.items, ...value.invalidRefs].map(item => String(item.refId))
    if (value.renderModel.block.title !== body.title || String(value.renderModel.block.blockId ?? '') !== String(body.blockId ?? '')
      || seen.length !== body.items.length || new Set(seen).size !== seen.length || seen.some(id => !body.items.some(item => item.dishId === id))) throw new Error('预览对象与当前草稿不一致，请重试')
    preview.value = value
  } catch (failure) { if (active() && sequence === previewSequence) previewError.value = failure.message || '推荐预览失败，请重试' }
  finally { if (active()) previewBusy.value = false }
}
function publish() {
  if (!ready.value || !allowed.value || busy.value || pending.value || conflict.value || !active()) return
  error.value = ''; notice.value = ''
  if (!preview.value || preview.value.invalidRefs.length) { error.value = '请先预览当前草稿并移除失效引用，再发布'; return }
  try {
    const body = { blockId: blockId.value, expectedRevision: expectedRevision.value, ...homePublishFields(form.value), requestId: operationKey('home') }
    pending.value = { operation: 'HOME_PUBLISH', body: catalogCopy(body), editRevision }
    try { persist() } catch { pending.value = null; throw new Error('原发布请求无法保存在本机，本次尚未发送') }
    return run(false)
  } catch (failure) { error.value = failure.message }
}
async function run(queryOnly) {
  if (!allowed.value || !pending.value || busy.value || !active()) return
  const intent = pending.value
  let received = false
  busy.value = true; error.value = ''; notice.value = ''
  try {
    const result = queryOnly ? await api.homeBlock.request(intent.body.requestId) : await api.homeBlock.publish(intent.body)
    received = true
    if (!active() || pending.value !== intent) return
    catalogReceipt(result, intent, shops.selection.shopId, 'blockId')
    if (!/^[a-f0-9]{64}$/.test(result.revision) || typeof result.online !== 'boolean' || ![0, 1].includes(result.status)) throw new Error('发布回执不完整，请查询原请求')
    lastReceipt.value = result
    const data = content(await api.homeBlock.content(result.blockId), result.blockId)
    if (!active() || pending.value !== intent) return
    published.value = data; blockId.value = String(result.blockId); expectedRevision.value = result.revision
    preview.value = null; previewSequence++
    conflict.value = data.revision !== result.revision
    if (editRevision !== intent.editRevision || conflict.value) {
      dirty.value = true; persist(null); pending.value = null
      notice.value = conflict.value ? '本次发布已完成，线上随后已有变化；本地草稿保留，请核对当前版本' : '提交版本已发布，仍有新修改保存在草稿'
    } else {
      localStorage.removeItem(key); pending.value = null; dirty.value = false
      hydration = true; form.value = editForm(data); hydration = false
      notice.value = result.online ? '商品推荐已发布；提交时处于展示时段，顾客展示以当前启用状态与时段为准' : '商品推荐已发布；提交时未启用或不在展示时段，顾客展示以当前状态为准'
      if (!initialId) { busy.value = false; await router.replace(`/home-block/${encodeURIComponent(result.blockId)}/edit`) }
    }
  } catch (failure) {
    if (!active() || pending.value !== intent) return
    if (!queryOnly && !received && catalogRejected(failure)) {
      try { persist(null); pending.value = null } catch { error.value = '发布被拒绝，本地请求记录更新失败，请留页核对'; return }
      if (String(failure.message).includes('CATALOG_VERSION_CONFLICT')) conflict.value = true
    }
    error.value = failure.code === 404 ? '暂未查询到已提交回执，请保留原编号，稍后查询或重试原提交' : failure.message || '发布结果未知，请查询原请求'
  } finally { hydration = false; if (active()) busy.value = false }
}
async function useLatest() {
  if (!blockId.value || busy.value || pending.value || !active()) return
  busy.value = true; error.value = ''
  try {
    const data = content(await api.homeBlock.content(blockId.value), blockId.value)
    if (!active()) return
    if (dirty.value) localStorage.setItem(`${key}:before-reload:${Date.now()}`, JSON.stringify({ form: form.value, expectedRevision: expectedRevision.value }))
    localStorage.removeItem(key)
    hydration = true; form.value = editForm(data); hydration = false
    published.value = data; expectedRevision.value = data.revision; conflict.value = false; dirty.value = false; editRevision++; preview.value = null; previewSequence++
    notice.value = '已载入当前发布内容；先前草稿保存在本机恢复记录'
  } catch (failure) { if (active()) error.value = failure.message || '当前内容读取失败，草稿仍保留' }
  finally { hydration = false; if (active()) busy.value = false }
}
const imageVisible = item => /^https:\/\//i.test(item.dish?.imageUrl || '') && !failedImages.value[item.refId]
</script>

<template>
  <div class="recommendation">
    <p class="recommendation__scope">{{ shops.label }} · 商品推荐</p>
    <p v-if="loading" role="status">正在读取推荐内容…</p>
    <p v-if="error" role="alert" class="recommendation__error">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <UiButton v-if="!loading && !ready" variant="secondary" @click="load">重新读取内容与草稿</UiButton>
    <UiCard v-if="pending">
      <template #header>原发布请求待核对</template><p class="recommendation__request">{{ pending.body.requestId }}</p>
      <p>查询原请求；重试会沿用原来的内容和编号。</p>
      <div class="recommendation__actions"><UiButton variant="secondary" :disabled="busy" @click="run(true)">查询原请求</UiButton><UiButton variant="secondary" :disabled="busy" @click="run(false)">重试原提交</UiButton></div>
    </UiCard>
    <p v-if="conflict" role="alert">线上版本已变化。请核对后载入当前版本，再编辑与发布。</p>
    <UiButton v-if="blockId" variant="secondary" :disabled="busy || !!pending" @click="useLatest">载入当前发布内容</UiButton>
    <template v-if="ready && allowed">
      <UiCard>
        <template #header>区块设置</template>
        <div class="recommendation__fields">
          <UiInput v-model="form.title" label="区块标题" maxlength="64" />
          <UiInput v-model="form.sort" label="区块排序" inputmode="numeric" />
          <UiSwitch :model-value="Number(form.status) === 1" label="发布后启用" @update:model-value="form.status = $event ? 1 : 0" />
          <label>开始时间（上海，可留空）<input v-model="form.startAt" type="datetime-local" step="0.001" /></label>
          <label>结束时间（上海，可留空）<input v-model="form.endAt" type="datetime-local" step="0.001" /></label>
        </div><p>开始时间包含，结束时间不包含。保存草稿和预览都不会改变线上推荐。</p>
      </UiCard>
      <UiCard>
        <template #header>推荐菜品 · {{ form.items.length }}/50</template>
        <p v-if="!form.items.length">尚未选择菜品，请从本店候选中添加。</p>
        <ol class="recommendation__items">
          <li v-for="(item, i) in form.items" :key="item.refId" class="recommendation__item">
            <img v-if="imageVisible(item)" :src="item.dish.imageUrl" :alt="item.dish.name" @error="failedImages[item.refId] = true" /><span v-else class="recommendation__placeholder">无图片</span>
            <div class="recommendation__details"><strong>{{ item.dish?.name || `失效引用 ${item.refId}` }}</strong><span v-if="item.dish">{{ money(item.dish.price / 100) }}</span><UiTag v-if="item.dish?.soldOut" tone="danger">售罄</UiTag><p v-if="!item.available" role="alert">{{ item.reason || '引用不可用，请移除' }}</p><span v-else class="recommendation__hint">以当前预览和发布校验为准</span></div>
            <div class="recommendation__actions"><UiButton variant="ghost" :disabled="i === 0" :aria-label="`${item.dish?.name || item.refId} 上移`" @click="move(i,-1)">上移</UiButton><UiButton variant="ghost" :disabled="i === form.items.length-1" :aria-label="`${item.dish?.name || item.refId} 下移`" @click="move(i,1)">下移</UiButton><UiButton variant="secondary" @click="remove(i)">移除</UiButton></div>
          </li>
        </ol>
      </UiCard>
      <UiCard>
        <template #header>本店菜品</template>
        <div class="recommendation__actions"><UiInput v-model="keyword" label="搜索菜品" /><UiButton variant="secondary" :disabled="candidateLoading" @click="loadCandidates(1)">搜索</UiButton></div>
        <p v-if="candidateLoading" role="status">正在读取菜品…</p><p v-if="candidateError" role="alert">{{ candidateError }}</p><UiButton v-if="candidateError" variant="secondary" @click="loadCandidates(candidatePage)">重试当前页</UiButton>
        <p v-if="!candidateLoading && !candidateError && !candidates.length">没有符合条件的菜品，请先在菜品管理发布本店普通菜品。</p>
        <ul class="recommendation__candidates"><li v-for="row in candidates" :key="row.id"><span>{{ row.name }} · {{ money(row.price) }} · {{ row.status === 'off_sale' ? '已下架' : row.status === 'sold_out' ? '售罄' : '在售' }}</span><UiButton variant="secondary" :disabled="!!addingId || row.status === 'off_sale' || form.items.some(item => String(item.refId) === String(row.id))" @click="addDish(row)">{{ addingId === String(row.id) ? '核对中…' : '加入推荐' }}</UiButton></li></ul>
        <PageNavigation :page="candidatePage" :page-size="20" :total="candidateTotal" :loading="candidateLoading" @change="loadCandidates" />
      </UiCard>
      <UiCard>
        <template #header>当前草稿预览</template>
        <UiButton variant="secondary" :disabled="previewBusy" @click="previewDraft">{{ previewBusy ? '预览中…' : '预览当前草稿' }}</UiButton>
        <p v-if="previewError" role="alert">{{ previewError }}</p>
        <p v-if="!preview">修改后需要重新预览；预览读取当前菜名、图片和价格。</p>
        <template v-else>
          <p>服务器核对时间：{{ preview.serverTime }}。{{ Number(form.status) === 0 ? '当前草稿停用，发布后不会展示。' : '顾客展示还需满足设置的生效时段。' }}</p>
          <ul v-if="preview.invalidRefs.length" role="alert"><li v-for="ref in preview.invalidRefs" :key="ref.refId">菜品 {{ ref.refId }}：{{ ref.reason }}<UiButton variant="ghost" @click="remove(form.items.findIndex(item => String(item.refId) === String(ref.refId)))">移除失效引用</UiButton></li></ul>
          <h3>{{ preview.renderModel.block.title }}</h3>
          <div v-for="item in preview.renderModel.items" :key="item.refId" class="recommendation__item" :class="{'is-sold-out':item.dish.soldOut}"><img v-if="imageVisible(item)" :src="item.dish.imageUrl" :alt="item.dish.name" @error="failedImages[item.refId] = true" /><span v-else class="recommendation__placeholder">无图片</span><div class="recommendation__details"><strong>{{ item.dish.name }}</strong><span>{{ money(item.dish.price / 100) }}</span><UiTag v-if="item.dish.soldOut" tone="danger">售罄 · 顾客不可点购</UiTag></div></div>
        </template>
      </UiCard>
    </template>
    <ActionBar :show="true"><UiButton variant="secondary" :disabled="busy" @click="router.push('/home-block')">返回列表</UiButton><UiButton v-if="ready && allowed" variant="secondary" @click="saveDraft">保存草稿</UiButton><UiButton v-if="ready && allowed" :disabled="busy || !!pending || conflict || !preview || preview.invalidRefs.length > 0" @click="publish">{{ busy ? '处理中…' : '发布此区块' }}</UiButton></ActionBar>
  </div>
</template>

<style scoped>
.recommendation { display:grid; gap:16px; padding-bottom:calc(var(--actionbar-h) + 32px + var(--safe-b)); }
.recommendation__scope,.recommendation__hint { color:var(--n-600); }
.recommendation__error { color:var(--danger-text); }
.recommendation__fields { display:grid; gap:16px; }
.recommendation__fields label { display:grid; gap:8px; }
.recommendation__fields input { min-height:44px; padding:8px 12px; border:1px solid var(--border); border-radius:var(--r-sm); background:var(--card-bg); font:inherit; min-width:0; }
.recommendation__items,.recommendation__candidates { padding:0; margin:12px 0 0; list-style:none; }
.recommendation__item { display:flex; align-items:center; gap:12px; padding:16px 0; border-bottom:1px solid var(--divider); flex-wrap:wrap; }
.recommendation__item img,.recommendation__placeholder { width:72px; height:64px; object-fit:cover; border-radius:var(--r-sm); }
.recommendation__placeholder { display:grid; place-items:center; background:var(--n-100); color:var(--n-600); font-size:var(--fs-caption); }
.recommendation__details { display:grid; gap:8px; flex:1; min-width:120px; overflow-wrap:anywhere; }
.recommendation__actions { display:flex; gap:8px; flex-wrap:wrap; align-items:end; }
.recommendation__candidates li { display:flex; justify-content:space-between; gap:12px; align-items:center; padding:12px 0; border-bottom:1px solid var(--divider); }
.recommendation__request { overflow-wrap:anywhere; }.is-sold-out { opacity:.72; }
@media(min-width:769px) { .recommendation { max-width:1000px; }.recommendation__fields { grid-template-columns:repeat(2,minmax(0,1fr)); } }
@media(max-width:768px) { .recommendation__item>.recommendation__actions { flex-basis:100%; justify-content:flex-end; } }
</style>
