<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { UiButton, UiCard, UiInput, UiSwitch, ActionBar } from '@/components/ui/index.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { api } from '@/api/index.js'
import { operationKey } from '@/utils/fundsOperation.js'
import { catalogCopy, catalogKey, readCatalogDraft, writeCatalogDraft, catalogReceipt, catalogRejected, dishPublishFields, dishEditFields } from '@/utils/catalogDraft.js'
import { money } from '@/utils/format.js'
import DefaultSkuPanel from './DefaultSkuPanel.vue'

const route = useRoute(), router = useRouter(), shops = useShopContextStore(), perm = usePermissionStore(), active = useContextLifetime()
const initialId = route.params.id ? String(route.params.id) : null, dishId = ref(initialId)
const key = catalogKey(shops, 'dish', initialId || 'new')
const form = ref(dishEditFields({ status: 1 })), details = ref(null), categories = ref([])
const loading = ref(true), busy = ref(false), dirty = ref(false), error = ref(''), notice = ref(''), pending = ref(null), receipt = ref(null)
const ready = ref(false)
const imageFailed = ref(false)
const categoryName = ref(''), categorySort = ref(0), defaultSkuPanel = ref(null), expectedRevision = ref(null), conflict = ref(false)
const allowed = computed(() => perm.can('dish:price:edit'))
let editRevision = 0, hydration = false
function persist(nextPending = pending.value) { writeCatalogDraft(key, { form: form.value, editRevision, dishId: dishId.value, expectedRevision: expectedRevision.value, pending: nextPending, categoryName: categoryName.value, categorySort: categorySort.value }) }
function edited() { if (hydration || loading.value || !active()) return; editRevision++; dirty.value = true; try { persist() } catch { error.value = '本地草稿保存失败，请勿离开' } }
watch(form, edited, { deep: true, flush: 'sync' })
watch(() => form.value.imageUrl, () => { imageFailed.value = false })
function saveDraft() { try { persist(); notice.value = '草稿已保存在当前账号和门店，仅发布后顾客可见' } catch { error.value = '本地草稿保存失败，请勿离开' } }
function canLeave() { if (busy.value) return false; if (!dirty.value && !pending.value) return true; try { persist(); return true } catch { error.value = '草稿保存失败，请勿离开'; return false } }
const release = shops.registerSwitchGuard(() => canLeave() ? dirty.value || pending.value ? '本店草稿与待核对请求已保留，确认切换门店？' : true : false)
onBeforeUnmount(release); onBeforeRouteLeave(canLeave)
function checkDetails(value, id) {
  if (!value?.dish || String(value.dish.id) !== String(id) || String(value.dish.shopId) !== String(shops.selection.shopId) || !value.revision || !Array.isArray(value.skus) || !Array.isArray(value.specs)) throw new Error('菜品详情版本或门店不一致，请重新读取')
  return value
}
async function load() {
  if (!active() || busy.value) return
  loading.value = true; ready.value = false; error.value = ''
  try {
    const saved = readCatalogDraft(key)
    if (saved && initialId && String(saved.dishId) !== initialId) throw new Error('草稿对象不一致，未覆盖原记录')
    if (saved?.pending && (!['CATEGORY_CREATE', 'DISH_PUBLISH'].includes(saved.pending.operation) || !saved.pending.body?.requestId || !Number.isSafeInteger(saved.pending.editRevision))) throw new Error('原发布请求格式待核对，未覆盖原记录')
    const id = saved?.dishId || initialId
    const [cats, data] = await Promise.all([api.dish.categories(), id ? api.dish.detail(id) : Promise.resolve(null)])
    if (!active()) return
    categories.value = cats.filter(row => row.id)
    if (data) details.value = checkDetails(data, id)
    hydration = true
    dishId.value = id; expectedRevision.value = data?.revision || null
    form.value = saved ? saved.form : data ? dishEditFields(data.dish) : dishEditFields({ status: 1 })
    if (saved) {
      editRevision = saved.editRevision; pending.value = saved.pending || null; dirty.value = true
      categoryName.value = saved.categoryName || ''; categorySort.value = saved.categorySort ?? 0
      expectedRevision.value = saved.expectedRevision
      conflict.value = !!data && saved.expectedRevision !== data.revision
      notice.value = '已恢复本店草稿；线上仍保持上次发布内容'
    }
    hydration = false
    ready.value = true
  } catch (failure) { if (active()) error.value = failure.message || '菜品读取失败' }
  finally { hydration = false; if (active()) loading.value = false }
}
onMounted(load)
async function useLatest() {
  if (!dishId.value || busy.value || pending.value || !active()) return
  busy.value = true; error.value = ''
  try {
    const data = checkDetails(await api.dish.detail(dishId.value), dishId.value)
    if (!active()) return
    // Preserve the old local input as a recovery record before explicit replacement.
    if (dirty.value) localStorage.setItem(`${key}:before-reload:${Date.now()}`, JSON.stringify({ form: form.value, expectedRevision: expectedRevision.value }))
    hydration = true; details.value = data; expectedRevision.value = data.revision; form.value = dishEditFields(data.dish); hydration = false
    editRevision++; conflict.value = false; dirty.value = false; localStorage.removeItem(key); notice.value = '已载入线上当前版本；原草稿保存在本机恢复记录'
  } catch (failure) { if (active()) error.value = failure.message || '读取失败，草稿保留' }
  finally { hydration = false; if (active()) busy.value = false }
}
function begin(operation, body) {
  const intent = { operation, body: { ...catalogCopy(body), requestId: operationKey('catalog') }, editRevision }
  pending.value = intent
  try { persist() } catch (failure) { pending.value = null; throw new Error('原请求无法保存在本机，本次尚未发送') }
  return run(false)
}
function publish() {
  if (!allowed.value || !ready.value || busy.value || loading.value || pending.value || conflict.value || !active()) return
  error.value = ''; notice.value = ''
  try { return begin('DISH_PUBLISH', { ...dishPublishFields(form.value, details.value?.dish.type || 1), dishId: dishId.value, expectedRevision: expectedRevision.value }) }
  catch (failure) { error.value = failure.message }
}
function createCategory() {
  if (!allowed.value || !ready.value || busy.value || pending.value || !active()) return
  error.value = ''
  const name = categoryName.value.trim(), sort = Number(categorySort.value)
  if (!name || name.length > 64 || !Number.isSafeInteger(sort)) { error.value = '分类名称需为 1–64 字，排序需为整数'; return }
  try { return begin('CATEGORY_CREATE', { name, sort }) } catch (failure) { error.value = failure.message }
}
async function accept(result, intent) {
  const field = intent.operation === 'CATEGORY_CREATE' ? 'categoryId' : 'dishId'
  catalogReceipt(result, intent, shops.selection.shopId, field)
  receipt.value = result
  if (intent.operation === 'CATEGORY_CREATE') {
    const cats = await api.dish.categories()
    if (!active() || pending.value !== intent) return
    categories.value = cats.filter(row => row.id)
    if (!categories.value.some(row => String(row.id) === String(result.categoryId))) throw new Error('分类已提交，列表暂未核对到；请查询原请求')
    form.value.categoryId = String(result.categoryId)
    if (categoryName.value.trim() === intent.body.name) categoryName.value = ''
    persist(null); pending.value = null
    notice.value = `分类「${result.name || intent.body.name}」已创建，可继续编辑菜品`
    return
  }
  if (typeof result.revision !== 'string' || !result.revision) throw new Error('发布回执缺少版本，请查询原请求')
  const data = checkDetails(await api.dish.detail(result.dishId), result.dishId)
  if (!active() || pending.value !== intent) return
  details.value = data; dishId.value = String(result.dishId)
  conflict.value = data.revision !== result.revision
  expectedRevision.value = result.revision
  if (editRevision !== intent.editRevision || conflict.value) {
    dirty.value = true; persist(null); pending.value = null
    notice.value = conflict.value ? '本次发布已完成，线上随后已有变化；本地输入保留，请核对当前版本' : '提交版本已发布，仍有新修改保存在草稿'
  } else {
    localStorage.removeItem(key); pending.value = null; dirty.value = false; notice.value = '已发布并读取当前菜品'; busy.value = false
    await router.replace({ path: `/dish/${encodeURIComponent(result.dishId)}/edit`, query: route.query })
  }
}
async function run(queryOnly) {
  if (!allowed.value || busy.value || !pending.value || !active()) return
  const intent = pending.value
  let received = false
  busy.value = true; error.value = ''; notice.value = ''
  try {
    const result = queryOnly ? await api.dish.request(intent.operation, intent.body.requestId)
      : intent.operation === 'CATEGORY_CREATE' ? await api.dish.createCategory(intent.body) : await api.dish.publish(intent.body)
    received = true
    if (!active() || pending.value !== intent) return
    await accept(result, intent)
  } catch (failure) {
    if (!active() || pending.value !== intent) return
    if (!queryOnly && !received && catalogRejected(failure)) {
      try { persist(null); pending.value = null } catch { error.value = '请求已被拒绝，但本地记录未能更新，请留在本页核对'; return }
    }
    error.value = failure.code === 404 ? '暂未查询到原请求；保留原键，可稍后查询或重试原提交' : failure.message || '响应未确认，请先查询原请求'
  } finally { if (active()) busy.value = false }
}
function back() { router.push({ path: '/dish', query: route.query }) }
</script>

<template>
  <div class="dish-edit">
    <p class="dish-edit__scope">{{ shops.label }} · {{ dishId ? '编辑菜品' : '新建标准份菜品' }}</p>
    <p v-if="loading" role="status">正在读取菜品与分类…</p>
    <p v-if="error" class="dish-edit__error" role="alert">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <UiButton v-if="!loading && !ready" variant="secondary" :disabled="busy" @click="load">重新读取菜品与草稿</UiButton>
    <UiCard v-if="pending">
      <template #header>原请求待核对</template>
      <p>{{ pending.operation === 'CATEGORY_CREATE' ? '分类创建' : '菜品发布' }}：{{ pending.body.requestId }}</p>
      <p>先查询本次请求；再次发送会沿用相同字段和请求编号。</p>
      <div class="dish-edit__actions"><UiButton variant="secondary" :disabled="busy" @click="run(true)">查询原请求</UiButton><UiButton variant="secondary" :disabled="busy" @click="run(false)">重试原提交</UiButton></div>
    </UiCard>
    <p v-if="conflict" role="alert">线上版本已更新，发布已暂停。核对后可载入当前版本；本地输入会先保留。</p>
    <UiButton v-if="dishId" variant="secondary" :disabled="busy || !!pending" @click="useLatest">载入线上当前版本</UiButton>
    <template v-if="!loading && ready && allowed">
      <UiCard>
        <template #header>菜品资料</template>
        <div class="dish-edit__fields">
          <label>本店分类<select v-model="form.categoryId"><option value="">请选择分类</option><option v-for="c in categories" :key="c.id" :value="String(c.id)">{{ c.name }}</option></select></label>
          <UiInput v-model="form.name" label="菜品名称" maxlength="128" />
          <UiInput v-model="form.unit" label="单位" maxlength="16" />
          <UiInput v-model="form.price" label="售价（元）" money />
          <UiInput v-model="form.vipPrice" label="会员价（元，可留空）" money :disabled="details?.dish.type === 2" />
          <UiInput v-model="form.originPrice" label="划线原价（元，可留空）" money />
          <UiInput v-model="form.imageUrl" label="已有图片地址（HTTPS，可留空）" maxlength="500" />
          <div class="dish-edit__image"><img v-if="/^https:\/\//i.test(form.imageUrl) && !imageFailed" :src="form.imageUrl" alt="菜品预览" @error="imageFailed = true" /><span v-else>{{ imageFailed ? '图片读取失败，可检查地址或留空' : '未设置有效图片' }}</span></div>
          <label>菜品介绍<textarea v-model="form.description" rows="3" maxlength="500" /></label>
          <UiInput v-model="form.sort" label="排序" inputmode="numeric" />
          <UiSwitch :model-value="Number(form.status) === 1" label="发布后上架" @update:model-value="form.status = $event ? 1 : 0" />
          <p>售价可以为 0；零价上架需商户已配置许可，发布时由服务端核对。保存草稿不会改变线上菜品。</p>
        </div>
      </UiCard>
      <UiCard>
        <template #header>新建分类</template>
        <div class="dish-edit__fields"><UiInput v-model="categoryName" label="分类名称" maxlength="64" /><UiInput v-model="categorySort" label="分类排序" inputmode="numeric" /><UiButton variant="secondary" :disabled="busy || !!pending" @click="createCategory">创建分类</UiButton></div>
      </UiCard>
      <UiCard v-if="details">
        <template #header>当前规格与 SKU</template>
        <p>{{ details.dish.type === 2 ? '套餐内容保持现有配置' : '发布仅更新菜品资料，保留规格、SKU 和售罄状态' }}</p>
        <ul><li v-for="s in details.specs" :key="s.id">{{ s.specGroup }} · {{ s.specValue }} · 加价 {{ money(s.priceDelta / 100) }}</li></ul>
        <ul><li v-for="s in details.skus" :key="s.id">{{ s.specSignature || '标准份' }} · {{ money((details.dish.price + s.priceDelta) / 100) }} · {{ s.status === 1 ? '启用' : '停用' }}</li></ul>
        <UiButton variant="secondary" :disabled="busy" @click="defaultSkuPanel.open({id: dishId, name: form.name})">查看标准份配置</UiButton>
      </UiCard>
    </template>
    <ActionBar :show="true"><UiButton variant="secondary" :disabled="busy" @click="back">返回列表</UiButton><UiButton v-if="allowed && ready" variant="secondary" :disabled="loading" @click="saveDraft">保存草稿</UiButton><UiButton v-if="allowed && ready" :disabled="loading || busy || !!pending || conflict" @click="publish">{{ busy ? '处理中…' : '保存并发布' }}</UiButton></ActionBar>
    <DefaultSkuPanel ref="defaultSkuPanel" />
  </div>
</template>

<style scoped>
.dish-edit { display: grid; gap: 16px; padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b)); }
.dish-edit__scope { color: var(--n-600); margin: 0; }
.dish-edit__fields { display: grid; gap: 16px; }
.dish-edit__fields label { display: grid; gap: 8px; }
.dish-edit__fields select, .dish-edit__fields textarea { padding: 10px 12px; border: 1px solid var(--border); border-radius: var(--r-sm); background: var(--card-bg); font: inherit; min-height: 44px; }
.dish-edit__fields p { font-size: var(--fs-caption); color: var(--n-600); }
.dish-edit__actions { display: flex; gap: 12px; flex-wrap: wrap; }
.dish-edit__error { color: var(--danger-text); }
.dish-edit__image { min-height: 48px; color: var(--n-600); }
.dish-edit__image img { width: 120px; height: 90px; object-fit: cover; border-radius: var(--r-sm); }
@media (min-width: 769px) { .dish-edit { max-width: 960px; } .dish-edit__fields { grid-template-columns: repeat(2,minmax(0,1fr)); } }
</style>
