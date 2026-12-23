<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { UiButton, UiInput, UiSelect } from '@/components/ui/index.js'
import { api, API_BASE, requireShopContext, isCurrentContext, onIdentityChange } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { configurationId, configurationJournal, configurationRejected, tableConfigurationRows } from '@/utils/configurationIntent.js'

const perm = usePermissionStore(), shops = useShopContextStore()
const canManage = computed(() => perm.can('account:manage'))
const rows = ref([]), areas = ref([]), areaFilter = ref(''), keyword = ref('')
const loading = ref(false), busy = ref(false), loaded = ref(false), error = ref(''), message = ref('')
const mode = ref(''), editing = ref(null), formError = ref(''), pending = ref(null), checked = ref(false), storageError = ref('')
const form = reactive({ tableNo: '', seats: '4', areaId: '', name: '' })
const filterOptions = computed(() => [{ value: '', label: '全部区域' }, { value: 'NONE', label: '未分区' }, ...areas.value.map(row => ({ value: row.id, label: row.name }))])
const areaOptions = computed(() => [{ value: '', label: '未分区', disabled: !!editing.value?.areaId }, ...areas.value.map(row => ({ value: row.id, label: row.name }))])
const visibleRows = computed(() => rows.value.filter(row => (!keyword.value || row.tableNo.includes(keyword.value.trim())) && (!areaFilter.value || (areaFilter.value === 'NONE' ? row.areaId === null : row.areaId === areaFilter.value))))
const locked = computed(() => busy.value || loading.value || !!pending.value || !!storageError.value)
const statusText = row => ['空闲', '用餐中', '待清台', '已停用'][row.status] || '状态待核对'
const areaName = row => areas.value.find(area => area.id === row.areaId)?.name || (row.areaId ? '区域待核对' : '未分区')
const observedPending = computed(() => pending.value?.body.kind === 'CREATE' ? rows.value.find(row => row.tableNo === pending.value.body.tableNo) : null)
let context = null, store = null, generation = 0, readGeneration = 0, alive = true
const live = (turn = generation) => alive && turn === generation && context && isCurrentContext(context) && canManage.value
function clearEditor() { mode.value = ''; editing.value = null; formError.value = ''; Object.assign(form, { tableNo: '', seats: '4', areaId: '', name: '' }) }
function reset() { generation++; readGeneration++; context = null; store = null; rows.value = []; areas.value = []; loading.value = false; busy.value = false; loaded.value = false; error.value = ''; message.value = ''; pending.value = null; checked.value = false; storageError.value = ''; clearEditor() }
async function initialize() {
  reset()
  if (!canManage.value) return
  try {
    context = { ...requireShopContext(), environment: new URL(API_BASE || '/', window.location.origin).href }
    store = configurationJournal(context, 'table-config')
    try { pending.value = store.read() } catch { storageError.value = '原配置请求记录无法读取，暂不能提交修改。' }
    if (pending.value) {
      const body = pending.value.body
      if (!['CREATE', 'EDIT', 'AREA'].includes(body.kind)) storageError.value = '原配置请求类型待核对，暂不能提交修改。'
      else {
        mode.value = body.kind
        editing.value = body.targetId ? { tableId: body.targetId, areaId: body.areaId } : null
        Object.assign(form, { tableNo: typeof body.tableNo === 'string' ? body.tableNo : '', seats: String(body.seats ?? 4), areaId: typeof body.areaId === 'string' ? body.areaId : '', name: typeof body.name === 'string' ? body.name : '' })
      }
    }
    await load()
  } catch (failure) { error.value = failure.message || '请先选择可访问门店' }
}
async function load(keepMessage = false) {
  if (!live() || busy.value) return
  const turn = generation, read = ++readGeneration, scope = context
  loading.value = true; checked.value = false; error.value = ''
  if (!keepMessage) message.value = ''
  try {
    const [tables, groups] = await Promise.all([api.tableConfig.list(), api.tableConfig.areas()])
    const next = tableConfigurationRows(tables, scope)
    if (!Array.isArray(groups) || groups.some(row => configurationId(row.id) !== row.id || row.merchantId !== scope.tenantId || row.shopId !== scope.shopId || typeof row.name !== 'string')) throw new Error('区域归属未核对，请刷新重试')
    if (!live(turn) || read !== readGeneration) return
    rows.value = next; areas.value = groups.map(row => ({ id: row.id, name: row.name })); loaded.value = true; checked.value = true
  } catch (failure) { if (live(turn) && read === readGeneration) { error.value = failure.message || '桌台配置读取失败，请重试'; loaded.value = false } }
  finally { if (live(turn) && read === readGeneration) loading.value = false }
}
function edit(row = null) {
  if (!live() || locked.value || !loaded.value) return
  clearEditor(); message.value = ''; mode.value = row ? 'EDIT' : 'CREATE'; editing.value = row ? { ...row } : null
  Object.assign(form, { tableNo: row?.tableNo || '', seats: String(row?.seats ?? 4), areaId: row?.areaId || '', name: '' })
}
function newArea() { if (!live() || locked.value || !loaded.value) return; clearEditor(); message.value = ''; mode.value = 'AREA' }
function cancel() { if (busy.value || pending.value) return; clearEditor() }
function acknowledge() {
  if (!live() || !checked.value || !pending.value || busy.value || loading.value) return
  try {
    const original = pending.value
    if (original.body.kind === 'EDIT') {
      const current = rows.value.find(row => row.tableId === original.body.targetId)
      if (!current) { formError.value = '原桌台当前不可见，请核对门店和权限。'; return }
      editing.value = { ...current }
    }
    store.clear(original.id); pending.value = null; message.value = '已核对当前列表；再次保存是新的修改，不代表原请求成功。'
  } catch (failure) { formError.value = failure.message || '原请求仍待核对' }
}
function payload() {
  if (mode.value === 'AREA') {
    const name = form.name.trim()
    if (!name || name.length > 32 || /[,\u0000-\u001f\u007f]/.test(name)) throw new Error('区域名称须为 1–32 字，不能包含逗号或换行')
    return { kind: 'AREA', name }
  }
  const tableNo = form.tableNo.trim(), seats = Number(form.seats)
  if (!tableNo || tableNo.length > 32) throw new Error('桌号须为 1–32 字，首尾空白会自动去除')
  if (!/^\d+$/.test(form.seats) || !Number.isSafeInteger(seats) || seats < 1 || seats > 2147483647) throw new Error('座位数须为正整数')
  const areaId = form.areaId || null
  if (areaId && !areas.value.some(row => row.id === areaId)) throw new Error('区域已变化，请重新选择')
  if (mode.value === 'EDIT' && (!editing.value || !rows.value.some(row => row.tableId === editing.value.tableId))) throw new Error('原桌台待重新读取')
  return { kind: mode.value, targetId: editing.value?.tableId || null, tableNo, seats, areaId }
}
async function save() {
  if (!live() || locked.value || !loaded.value || !mode.value) return
  let body, marker
  try { body = payload(); marker = store.save(body) } catch (failure) { formError.value = failure.message || '原请求未能保存，尚未提交修改'; return }
  const turn = generation, ownStore = store
  busy.value = true; pending.value = marker; checked.value = false; readGeneration++; formError.value = ''; message.value = ''
  let succeeded = false
  try {
    if (body.kind === 'AREA') {
      const id = await api.tableConfig.createArea(body.name)
      configurationId(id)
    } else if (body.kind === 'CREATE') {
      const result = await api.tableConfig.create(body)
      if (configurationId(result?.tableId) !== result.tableId || result.tableNo !== body.tableNo) throw new Error('新建桌台结果待核对')
    } else await api.tableConfig.update(body.targetId, body)
    succeeded = true
    let cleanupFailed = false
    try { ownStore.clear(marker.id) } catch { cleanupFailed = true }
    if (!live(turn)) return
    pending.value = null; clearEditor()
    if (cleanupFailed) storageError.value = '配置已保存，本地原请求记录未能清理，暂不能继续修改。'
    message.value = body.kind === 'AREA' ? '区域创建已成功。' : '配置已保存；请以下方当前列表为准。'
  } catch (failure) {
    let rejected = configurationRejected(failure)
    if (rejected) {
      try { ownStore.clear(marker.id) } catch { rejected = false }
    }
    if (!live(turn)) return
    if (rejected) pending.value = null
    formError.value = rejected ? failure.message || '本次配置未提交' : '原请求结果未确认；输入已保留，请先核对当前列表。'
  } finally { if (live(turn)) busy.value = false }
  if (live(turn)) {
    await load(true)
    if (live(turn) && succeeded && !loaded.value) message.value = body.kind === 'AREA' ? '区域创建已成功，列表读取失败，可刷新。' : '配置已保存，列表读取失败，可刷新。'
  }
}
const stopIdentity = onIdentityChange(reset)
watch(() => [shops.epoch, shops.identityVersion, canManage.value], initialize, { flush: 'sync' })
onMounted(initialize)
onBeforeUnmount(() => { alive = false; reset(); stopIdentity() })
</script>

<template>
  <div class="table-config">
    <p class="table-config__intro">配置当前门店的区域、桌号和座位数；同店桌号唯一，已停用桌台仍保留桌号。</p>
    <div class="table-config__toolbar">
      <UiInput v-model="keyword" label="查找桌号" placeholder="输入桌号" />
      <UiSelect v-model="areaFilter" :options="filterOptions" label="区域" />
      <UiButton variant="secondary" :disabled="busy || loading" @click="load()">读取当前列表</UiButton>
      <UiButton v-if="canManage" variant="secondary" :disabled="locked || !loaded" @click="newArea">新建区域</UiButton>
      <UiButton v-if="canManage" :disabled="locked || !loaded" @click="edit()">新建桌台</UiButton>
    </div>
    <p v-if="loading" role="status">正在读取桌台配置…</p>
    <p v-if="error || storageError" class="table-config__error" role="alert">{{ error || storageError }}</p>
    <p v-if="message" role="status">{{ message }}</p>
    <section v-if="pending" class="table-config__pending" role="status">
      <strong>原配置请求结果待核对</strong>
      <p>原输入保留在下方，未自动重复提交。当前列表只能证明现在的配置，不能确认原请求结果。</p>
      <p v-if="observedPending">当前已读取到桌号 {{ observedPending.tableNo }}，{{ observedPending.seats }} 个座位，{{ areaName(observedPending) }}。</p>
      <UiButton v-if="checked && !busy && !loading && !storageError" variant="secondary" @click="acknowledge">已核对，准备新修改</UiButton>
    </section>
    <section v-if="mode" class="table-config__editor">
      <h2>{{ mode === 'AREA' ? '新建区域' : mode === 'CREATE' ? '新建桌台' : `编辑桌台 · ${editing?.tableNo || form.tableNo}` }}</h2>
      <UiInput v-if="mode === 'AREA'" v-model="form.name" label="区域名称" :maxlength="32" :disabled="busy || !!pending" placeholder="例如：大厅" />
      <template v-else>
        <UiInput v-model="form.tableNo" label="桌号" :maxlength="32" :disabled="busy || !!pending" placeholder="例如：A01" />
        <UiInput v-model="form.seats" label="座位数" inputmode="numeric" :disabled="busy || !!pending" />
        <UiSelect v-model="form.areaId" :options="areaOptions" label="所属区域" :disabled="busy || !!pending" />
      </template>
      <p v-if="formError" class="table-config__error" role="alert">{{ formError }}</p>
      <div class="table-config__actions"><UiButton variant="ghost" :disabled="busy || !!pending" @click="cancel">取消</UiButton><UiButton :disabled="locked || !loaded" :loading="busy" @click="save">保存配置</UiButton></div>
    </section>
    <p v-if="loaded && !loading && visibleRows.length === 0">{{ rows.length ? '当前筛选没有桌台，可更换区域或桌号条件。' : '当前门店还没有桌台，可先创建区域或直接新建桌台。' }}</p>
    <div class="table-config__list">
      <article v-for="row in visibleRows" :key="row.tableId" class="table-config__row">
        <strong>{{ row.tableNo }}</strong><span>{{ areaName(row) }}</span><span>{{ row.seats }} 座 · {{ statusText(row) }}</span>
        <UiButton v-if="canManage" variant="secondary" :disabled="locked || !loaded" @click="edit(row)">编辑</UiButton>
      </article>
    </div>
  </div>
</template>

<style scoped>
.table-config { display: grid; gap: 16px; }.table-config p { margin: 0; }
.table-config__intro { color: var(--n-600); }.table-config__error { color: var(--danger-text); }
.table-config__toolbar { display: flex; align-items: flex-end; flex-wrap: wrap; gap: 12px; }
.table-config__toolbar > .ui-field { flex: 1; min-width: 160px; }
.table-config__editor { display: grid; gap: 16px; max-width: 640px; padding: 20px; background: var(--card-bg); border: 1px solid var(--border); border-radius: var(--r-md); }
.table-config__editor h2 { font-size: var(--fs-title-card); margin: 0; }.table-config__actions { display: flex; justify-content: flex-end; gap: 8px; }
.table-config__pending { display: grid; gap: 10px; padding: 16px; background: var(--warning-bg); color: var(--warning-text); border-radius: var(--r-sm); }
.table-config__row { display: grid; grid-template-columns: minmax(80px, 1fr) minmax(100px, 1fr) minmax(140px, 1fr) auto; gap: 16px; align-items: center; padding: 16px; border-bottom: 1px solid var(--border); background: var(--card-bg); }
.table-config__row strong, .table-config__row span { overflow-wrap: anywhere; }
@media(max-width: 768px) { .table-config__row { grid-template-columns: minmax(0, 1fr) auto; gap: 10px; }.table-config__toolbar > .ui-field { flex-basis: calc(50% - 12px); min-width: 120px; } }
</style>
