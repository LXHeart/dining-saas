<script setup>
import { useRoute, useRouter } from 'vue-router'
import ShopCalendarEditor from './ShopCalendarEditor.vue'
import ShopTradingState from './ShopTradingState.vue'
import { createCalendarJournal } from '@/utils/shopCalendarIntent.js'
import { computed, ref, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { api, API_BASE, captureIdentity, isCurrentIdentity, onIdentityChange } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { createShopJournal, shopOperationName, shopLifecycleName, shopFailure, shopBlockerName, validateArchivePreview } from '@/utils/shopResourceIntent.js'

const route = useRoute(), router = useRouter()
const perm = usePermissionStore(), shops = useShopContextStore()
const rows = ref([]), total = ref(0), page = ref(1), keyword = ref(''), lifecycle = ref('ALL')
const loading = ref(false), error = ref(''), quota = ref(null), quotaError = ref('')
const mode = ref(''), original = ref(null), form = ref({}), hours = ref([]), formError = ref(''), formLoading = ref(false)
const pending = ref([]), journalError = ref(''), busy = ref(false), lastReceipt = ref(null), editor = ref(null)
const legacyKey = ref(''), legacyMessage = ref('')
const calendarTarget = ref(null), calendarBusy = ref(false), calendarPending = ref(false)
const tradingTarget = ref(null)
async function calendarSaved() { await Promise.allSettled([load(), shops.loadOptions()]) }
function openCalendar(row) { if (busy.value || calendarBusy.value) return; closeEditor(); tradingTarget.value = null; calendarTarget.value = { id: row.id, name: row.name } }
function openTrading(row) { if (busy.value || calendarBusy.value) return; closeEditor(); calendarTarget.value = null; tradingTarget.value = { id: row.id, name: row.name } }
const archiveCheck = ref(null), confirmed = ref(false)
const currentDetail = ref(null), detailLoading = ref(false), detailError = ref('')
const lifecycleEdit = computed(() => ['ARCHIVE', 'RESTORE'].includes(mode.value))
const canManage = computed(() => perm.can('account:manage'))
const allShops = computed(() => perm.shopScope.mode === 'ALL')
const createBlock = computed(() => {
  if (!canManage.value || !allShops.value) return '新增门店需要全门店管理权限'
  if (journalError.value || pending.value.length || calendarPending.value) return '请先核对原门店申请'
  const q = quota.value?.quota
  if (!q || quota.value.scopeRestricted || q.countingStatus !== 'AVAILABLE' || q.used == null) return '门店用量待核对'
  if (q.mode === 'DISABLED') return '当前服务未开放新增门店'
  if (!['LIMITED', 'UNLIMITED'].includes(q.mode)) return '门店额度待配置'
  if (q.mode === 'LIMITED' && (q.limit == null || q.used >= q.limit)) return '门店额度已用完'
  return ''
})
const lifecycleBlock = computed(() => {
  if (!lifecycleEdit.value) return ''
  if (!canManage.value || !allShops.value) return '归档与恢复需要全门店管理权限'
  if (formLoading.value || !original.value) return '请完成门店与待办检查'
  if (mode.value === 'RESTORE') return original.value.lifecycle !== 'ARCHIVED' ? '门店当前不处于已归档状态' : createBlock.value
  if (original.value.lifecycle !== 'OPENED') return '门店来源或生命周期待核对'
  if (!archiveCheck.value?.canArchive) return '请先由有权限的负责人处理下方事项，再重新检查'
  return ''
})
const editorTitle = computed(() => mode.value === 'CREATE' ? '新建门店' : `${lifecycleEdit.value ? shopOperationName(mode.value) : mode.value === 'HOURS' ? '营业时段' : mode.value === 'VIEW' ? '门店资料' : '编辑资料'} · ${original.value?.name || ''}`)
let alive = true, readEpoch = 0, formEpoch = 0, actionEpoch = 0, detailEpoch = 0, journal = null
const keyOf = entry => `${entry.operation}:${entry.target || 'new'}:${entry.body.requestId}`
const newHour = () => ({ dayType: 8, openTime: '', closeTime: '' })
const tradeText = row => {
  if (!row || !['OPENED', 'ARCHIVED'].includes(row.lifecycle) || ![0, 1].includes(row.status) || ![0, 1].includes(row.businessStatus)) return '状态待核对 · 暂不开放接单'
  return row.lifecycle === 'ARCHIVED' ? '已归档 · 不接新单' : row.status === 0 ? '已停用' : row.businessStatus === 0 ? '暂停接单' : '人工接单已开启 · 请核对营业日历'
}
const ownAction = () => {
  const identity = captureIdentity(), own = ++actionEpoch
  return () => alive && own === actionEpoch && isCurrentIdentity(identity)
}
function readJournal() {
  try {
    journal = createShopJournal(localStorage, { environment: new URL(API_BASE || '/', window.location.origin).href, tenantId: String(perm.user.merchantId), actorId: String(perm.user.id) })
    const old = new Map(pending.value.map(p => [keyOf(p.entry), p]))
    pending.value = journal.all().map(entry => old.get(keyOf(entry)) || { entry, state: 'WAITING', message: '', rejection: null, result: null })
    journalError.value = ''
  } catch (e) { journal = null; journalError.value = e.message || '无法保存原申请，当前不能提交门店修改' }
}
async function load() {
  const identity = captureIdentity(), own = ++readEpoch
  const live = () => alive && own === readEpoch && isCurrentIdentity(identity)
  loading.value = true; error.value = ''; quotaError.value = ''
  const results = await Promise.allSettled([
    api.shop.list({ page: page.value, pageSize: 12, lifecycle: lifecycle.value, keyword: keyword.value.trim() }),
    canManage.value ? api.shop.quota() : Promise.resolve(null),
  ])
  if (!live()) return
  const [listResult, quotaResult] = results
  if (listResult.status === 'fulfilled' && Array.isArray(listResult.value?.records) && typeof listResult.value.total === 'number') {
    rows.value = listResult.value.records; total.value = listResult.value.total
  } else { rows.value = []; total.value = 0; error.value = '门店列表读取失败，请刷新重试' }
  if (quotaResult.status === 'fulfilled') quota.value = quotaResult.value
  else { quota.value = null; quotaError.value = '额度读取失败，请刷新重试；未按零额度显示' }
  loading.value = false
}
async function search() { page.value = 1; await load() }
function clearCurrentDetail() { detailEpoch++; currentDetail.value = null; detailLoading.value = false; detailError.value = '' }
async function refreshCurrentDetail(receipt, actionLive = () => true) {
  if (!receipt || !alive || !actionLive()) return
  const identity = captureIdentity(), own = ++detailEpoch, target = receipt.shopId
  const live = () => alive && own === detailEpoch && isCurrentIdentity(identity) && actionLive()
  currentDetail.value = null; detailLoading.value = true; detailError.value = ''
  try {
    const detail = await api.shop.detail(target)
    if (!live()) return
    if (detail?.id !== target) throw new Error('门店详情不匹配')
    currentDetail.value = detail
  } catch (e) { if (live()) detailError.value = '原申请已保存，当前门店详情读取失败，请重新核对' }
  finally { if (live()) detailLoading.value = false }
}
async function openEditor(operation, row = null) {
  if (busy.value || calendarBusy.value) return
  const identity = captureIdentity(), own = ++formEpoch
  const live = () => alive && own === formEpoch && isCurrentIdentity(identity)
  clearCurrentDetail()
  calendarTarget.value = null
  tradingTarget.value = null
  lastReceipt.value = null; mode.value = operation; formError.value = ''; original.value = null; form.value = {}; hours.value = []; archiveCheck.value = null; confirmed.value = false; formLoading.value = true
  if (operation === 'CREATE') {
    form.value = { name: '', type: 1, contactPhone: '', province: '', city: '', address: '', reason: '' }
    hours.value = [newHour()]; formLoading.value = false
  } else {
    try {
      const detail = await api.shop.detail(row.id)
      if (!live()) return
      original.value = detail
      form.value = { ...detail, contactPhone: detail.contactPhone ?? '', province: detail.province ?? '', city: detail.city ?? '', reason: '' }
      if (operation === 'HOURS') {
        const value = await api.shop.hours(row.id)
        if (!live()) return
        if (value.shopId !== detail.id || value.resourceVersion !== detail.resourceVersion) throw new Error('门店资料刚刚变化，请关闭后重新打开')
        hours.value = value.hours.map(h => ({ dayType: h.dayType, openTime: h.openTime, closeTime: h.closeTime }))
      }
      if (operation === 'ARCHIVE') {
        const value = await api.shop.archivePreview(row.id)
        if (!live()) return
        archiveCheck.value = validateArchivePreview(value, detail)
      } else if (operation === 'RESTORE') {
        quota.value = null
        const value = await api.shop.quota()
        if (!live()) return
        quota.value = value
      }
    } catch (e) { if (live()) formError.value = e.code ? shopFailure(e) : e.message || '门店详情读取失败' }
    finally { if (live()) formLoading.value = false }
  }
  await nextTick(); if (live()) editor.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
function closeEditor() { if (busy.value || calendarBusy.value) return; formEpoch++; mode.value = ''; original.value = null; form.value = {}; hours.value = []; formError.value = ''; archiveCheck.value = null; confirmed.value = false }
function bodyForForm() {
  const reason = form.value.reason.trim()
  if (!reason || reason.length > 500) throw new Error('请填写本次变更原因（1–500字）')
  const body = { contractVersion: 2, requestId: crypto.randomUUID(), reason }
  if (mode.value !== 'CREATE') body.expectedVersion = original.value.resourceVersion
  if (mode.value === 'HOURS' || mode.value === 'CREATE') {
    if (!hours.value.length || hours.value.length > 128) throw new Error('请配置1–128条明确的营业时段')
    const seen = new Set()
    const entries = hours.value.map(h => {
      if (!Number.isInteger(h.dayType) || h.dayType < 1 || h.dayType > 9 || !/^([01]\d|2[0-3]):[0-5]\d$/.test(h.openTime) || !/^([01]\d|2[0-3]):[0-5]\d$/.test(h.closeTime) || h.openTime === h.closeTime) throw new Error('请选择适用日期并填写有效时段，开始与结束时间不能相同')
      const entry = { dayType: h.dayType, openTime: h.openTime, closeTime: h.closeTime }, key = JSON.stringify(entry)
      if (seen.has(key)) throw new Error('请移除重复营业时段')
      seen.add(key); return entry
    })
    body[mode.value === 'CREATE' ? 'businessHours' : 'hours'] = entries
  }
  if (mode.value === 'CREATE') {
    for (const k of ['name', 'contactPhone', 'address']) { body[k] = form.value[k].trim(); if (!body[k]) throw new Error('请填写名称、联系电话和地址') }
    body.type = form.value.type; body.province = form.value.province.trim() || null; body.city = form.value.city.trim() || null
  } else if (mode.value === 'UPDATE') {
    body.patch = {}
    for (const k of ['name', 'type', 'contactPhone', 'province', 'city', 'address', 'status', 'businessStatus']) {
      const value = typeof form.value[k] === 'string' ? form.value[k].trim() : form.value[k]
      const before = original.value[k]
      if (value === before || (value === '' && before == null)) continue
      body.patch[k] = ['province', 'city'].includes(k) && value === '' ? null : value
    }
    if (!Object.keys(body.patch).length) throw new Error('请先修改需要保存的内容')
    if (body.patch.status === 0 && form.value.businessStatus === 1) body.patch.businessStatus = 0
  }
  return body
}
async function finish(item, receipt, live) {
  if (!live()) return
  journal.complete(item.entry, receipt)
  if (!live()) return
  pending.value = pending.value.filter(p => keyOf(p.entry) !== keyOf(item.entry))
  lastReceipt.value = receipt; formEpoch++; mode.value = ''; form.value = {}; original.value = null; hours.value = []
  await Promise.allSettled([load(), shops.loadOptions(), refreshCurrentDetail(receipt, live)])
}
async function query(item) {
  if (busy.value || calendarBusy.value || !journal) return
  const live = ownAction(); busy.value = true; item.message = ''; item.state = 'CHECKING'
  try {
    journal.exact(item.entry)
    const result = await api.shop.result(item.entry.operation, item.entry.body.requestId)
    if (!live()) return
    if (!result || result.operation !== item.entry.operation || result.requestId !== item.entry.body.requestId || !['SUCCEEDED', 'NOT_FOUND'].includes(result.state)) throw new Error('原申请返回内容不完整')
    item.result = result
    if (result.state === 'SUCCEEDED') await finish(item, result.receipt, live)
    else { item.state = 'NOT_FOUND'; item.message = '暂未查到已提交结果；原申请仍可能在处理中。继续时会沿用原内容和原请求。' }
  } catch (e) { if (live()) { item.state = 'UNKNOWN'; item.message = shopFailure(e) } }
  finally { if (live()) busy.value = false }
}
async function send(item) {
  if (busy.value || calendarBusy.value || !journal || !canManage.value) return
  if (['ARCHIVE', 'RESTORE'].includes(item.entry.operation) && !allShops.value) { item.message = '归档与恢复需要全门店管理权限'; return }
  const live = ownAction(); busy.value = true; item.state = 'SENDING'; item.message = ''; item.result = null; item.rejection = null
  try {
    journal.exact(item.entry)
    const receipt = await api.shop.execute(item.entry)
    if (live()) await finish(item, receipt, live)
  } catch (e) {
    if (live()) { item.state = 'UNKNOWN'; item.message = shopFailure(e); item.rejection = [1000, 1001, 3011, 3012, 3013, 3014].includes(e.code) ? e.code : null }
  } finally { if (live()) busy.value = false }
}
async function submit() {
  if (busy.value || calendarBusy.value || calendarPending.value || !canManage.value || !journal || pending.value.length || journalError.value) return
  if (lifecycleEdit.value && (lifecycleBlock.value || !confirmed.value)) return
  formError.value = ''
  try {
    const body = bodyForForm(), operation = mode.value, target = operation === 'CREATE' ? null : original.value.id
    const calendarJournal = createCalendarJournal(localStorage, { environment: new URL(API_BASE || '/', window.location.origin).href, tenantId: String(perm.user.merchantId), actorId: String(perm.user.id) })
    if (calendarJournal.all().some(e => e.target === target)) throw new Error('请先核对本店原营业日历申请')
    const entry = journal.save(operation, target, body)
    readJournal()
    const item = pending.value.find(p => keyOf(p.entry) === keyOf(entry))
    if (!item || !journal) throw new Error('原申请保存未通过核对，未发送')
    await send(item)
  } catch (e) { formError.value = e.message || '原申请无法可靠保存，未发送' }
}
function discard(item) {
  if (busy.value || calendarBusy.value || !journal) return
  try { journal.discardRejected(item.entry, item.rejection, item.result); pending.value = pending.value.filter(p => p !== item); closeEditor(); lastReceipt.value = null }
  catch (e) { item.message = e.message }
}
async function locateLegacy() {
  if (busy.value || !legacyKey.value || !canManage.value || !allShops.value) return
  const live = ownAction(); busy.value = true; legacyMessage.value = ''
  try {
    const result = await api.shop.legacyResult(legacyKey.value)
    if (live()) legacyMessage.value = result?.state === 'LOCATED' ? `已定位原门店 #${result.shopId}，请在门店列表核对资料。` : '暂时无法定位原创建结果，请保留旧请求并联系负责人核对。'
  } catch (e) { if (live()) legacyMessage.value = shopFailure(e) }
  finally { if (live()) busy.value = false }
}
const unsubscribe = onIdentityChange(() => {
  clearCurrentDetail()
  readEpoch++; formEpoch++; actionEpoch++; journal = null; rows.value = []; quota.value = null; pending.value = []; lastReceipt.value = null
  mode.value = ''; form.value = {}; original.value = null; hours.value = []; busy.value = false; loading.value = false; legacyKey.value = ''; legacyMessage.value = ''
  archiveCheck.value = null; confirmed.value = false; calendarTarget.value = null; calendarBusy.value = false; calendarPending.value = false
  tradingTarget.value = null
  journalError.value = '身份已变化，请重新进入门店管理页；原账号申请已保留'
})
onMounted(async () => { readJournal(); await load(); if (canManage.value && typeof route.query.openingShop === 'string') await openEditor('UPDATE', { id: route.query.openingShop }); if (canManage.value) for (const item of [...pending.value]) { if (!alive || !journal) break; await query(item) } })
onBeforeUnmount(() => { alive = false; readEpoch++; formEpoch++; actionEpoch++; clearCurrentDetail(); unsubscribe() })
</script>

<template>
  <section class="shop-page">
    <header class="page-header"><div><h1>门店与营业</h1><p>管理当前授权范围内的门店。暂停和停用仍占用门店额度。</p></div><div class="actions"><button class="btn btn--secondary" :disabled="loading || busy" @click="load">刷新</button><button v-if="canManage" class="btn btn--primary" :disabled="!!createBlock || busy" @click="openEditor('CREATE')">新建门店</button></div></header>
    <section v-if="canManage" class="quota-strip" aria-live="polite"><template v-if="quota?.scopeRestricted">当前仅展示授权门店，商户总额度不可见。</template><template v-else-if="quota?.quota"><strong>门店额度 {{ quota.quota.mode === 'UNLIMITED' ? '不限' : quota.quota.limit ?? '待配置' }}</strong><span>已用 {{ quota.quota.used ?? '待核对' }}</span><span>超限 {{ quota.quota.overLimit ?? '待核对' }}</span><span>按已开通且未归档门店计数</span></template><span v-else>{{ quotaError || '正在读取额度…' }}</span><p v-if="createBlock" class="hint">{{ createBlock }}</p></section>
    <p v-if="journalError" class="warning" role="alert">{{ journalError }}</p>
    <section v-for="item in pending" :key="keyOf(item.entry)" class="recovery" aria-live="polite">
      <h2>核对上次{{ shopOperationName(item.entry.operation) }}</h2><p>申请 {{ item.entry.body.requestId }}<span v-if="item.entry.target"> · 原门店 #{{ item.entry.target }}</span></p><p>{{ item.message || '原申请已保留，正在核对结果。' }}</p>
      <div class="actions"><button class="btn btn--secondary" :disabled="busy || !canManage" @click="query(item)">{{ item.state === 'CHECKING' ? '正在查询…' : '查询原申请' }}</button><button v-if="item.state === 'NOT_FOUND' && !item.rejection" class="btn btn--primary" :disabled="busy || !canManage" @click="send(item)">按原内容继续申请</button><button v-if="item.state === 'NOT_FOUND' && item.rejection" class="btn btn--secondary" :disabled="busy" @click="discard(item)">结束未受理申请，重新填写</button></div>
    </section>
    <section v-if="lastReceipt" class="success" role="status">
      <p>原{{ shopOperationName(lastReceipt.operation) }}申请已保存 · 门店 #{{ lastReceipt.shopId }}。{{ lastReceipt.operation === 'CREATE' ? '创建时保持暂停接单。' : lastReceipt.operation === 'RESTORE' ? '该次恢复已占用门店名额，恢复时保持暂停接单。' : lastReceipt.operation === 'ARCHIVE' ? '该次归档已释放门店名额，历史订单与售后继续保留。' : '' }}当前额度以下方最新数据为准。</p>
      <p v-if="detailLoading">正在核对当前门店状态…</p>
      <p v-else-if="currentDetail">当前门店：{{ currentDetail.name }} · {{ tradeText(currentDetail) }} · {{ shopLifecycleName(currentDetail.lifecycle) }}</p>
      <template v-else-if="detailError"><p role="alert">{{ detailError }}</p><button class="btn btn--secondary" :disabled="busy" @click="refreshCurrentDetail(lastReceipt)">重新读取当前门店</button></template>
    </section>

    <ShopCalendarEditor v-if="canManage" :target="calendarTarget" :blocked="busy || pending.length > 0 || !!journalError" @busy="calendarBusy = $event" @pending="calendarPending = $event" @saved="calendarSaved" @close="calendarTarget = null" />
    <ShopTradingState v-if="tradingTarget" :target="tradingTarget" @close="tradingTarget = null" />

    <section v-if="mode" ref="editor" class="editor" :aria-busy="formLoading">
      <div class="section-header"><h2>{{ editorTitle }}</h2><button v-if="route.query.openingShop && original && canManage" class="btn btn--secondary" :disabled="busy || calendarBusy" @click="openCalendar(original)">本店营业日历</button><button class="btn btn--secondary" :disabled="busy" @click="closeEditor">关闭</button></div>
      <p v-if="formLoading">正在读取当前门店版本…</p><p v-if="formError" class="error" role="alert">{{ formError }}</p>
      <dl v-if="mode === 'VIEW' && original" class="details"><dt>营业状态</dt><dd>{{ tradeText(original) }} · {{ shopLifecycleName(original.lifecycle) }}</dd><dt>联系电话</dt><dd>{{ original.contactPhone || '未记录' }}</dd><dt>地址</dt><dd>{{ original.address || '未记录' }}</dd><dt>资料版本</dt><dd>{{ original.resourceVersion }}</dd></dl>
      <form v-else-if="!formLoading && (mode === 'CREATE' || original)" @submit.prevent="submit">
        <fieldset :disabled="busy || calendarBusy || calendarPending || pending.length > 0 || !!journalError || !canManage">
          <section v-if="lifecycleEdit" class="lifecycle-check" aria-live="polite">
            <p class="lifecycle-summary">{{ mode === 'ARCHIVE' ? '归档后停止新增订单并释放一个门店名额。历史订单、资产及售后保留，原有义务仍需处理。' : '恢复会重新占用一个门店名额，仍保持暂停接单；此前停用的门店继续停用。' }}</p>
            <template v-if="mode === 'ARCHIVE'">
              <p v-if="archiveCheck?.canArchive" class="check-clear">本次检查未发现阻塞事项。确认时将再次核验。</p>
              <ul v-if="archiveCheck?.blockers.length" class="blocker-list"><li v-for="item in archiveCheck.blockers" :key="item.kind"><span>{{ shopBlockerName(item.kind) }}</span><strong>{{ item.count == null ? '数量待核对' : `${item.count} 项` }} · {{ item.status === 'UNKNOWN' ? '待核对' : '未完成' }}</strong></li></ul>
              <p v-if="archiveCheck?.blockers.length" class="hint">请联系具备相应订单、厨房或退款权限的负责人处理。归档检查不会代为取消订单、清台或退款。</p>
              <button type="button" class="btn btn--secondary" :disabled="busy || calendarBusy" @click="openEditor('ARCHIVE', original)">重新检查归档条件</button>
            </template>
            <p v-else class="hint">当前已用 {{ quota?.quota?.used ?? '待核对' }} / {{ quota?.quota?.mode === 'UNLIMITED' ? '不限' : quota?.quota?.limit ?? '待配置' }}。恢复成功后，请在编辑资料中另行核对接单设置。</p>
            <p v-if="lifecycleBlock" class="warning" role="status">{{ lifecycleBlock }}</p>
            <label class="confirmation"><input v-model="confirmed" type="checkbox" :disabled="!!lifecycleBlock" /><span>我已核对“{{ original.name }}”，确认{{ mode === 'ARCHIVE' ? '归档并保留历史与售后' : '恢复并重新占用门店名额' }}。</span></label>
          </section>
          <div v-if="mode === 'CREATE' || mode === 'UPDATE'" class="form-grid">
            <label>门店名称<input v-model="form.name" maxlength="128" required /></label><label>门店类型<select v-model.number="form.type"><option :value="1">直营店</option><option :value="2">加盟店</option></select></label>
            <label>联系电话<input v-model="form.contactPhone" type="tel" maxlength="32" :required="mode === 'CREATE' || !!original?.contactPhone" autocomplete="off" /></label><label>省 / 直辖市<input v-model="form.province" maxlength="32" /></label><label>城市<input v-model="form.city" maxlength="32" /></label><label class="wide">门店地址<input v-model="form.address" maxlength="255" required /></label>
            <template v-if="mode === 'UPDATE'"><label>使用状态<select v-model.number="form.status"><option :value="0">停用</option><option :value="1" :disabled="original.lifecycle !== 'OPENED' && original.status !== 1">启用</option></select></label><label>接单状态<select v-model.number="form.businessStatus"><option :value="0">暂停接单</option><option :value="1" :disabled="form.status === 0 || original.lifecycle !== 'OPENED'">开启接单</option></select></label><p class="hint wide">停用时同时停止接收新单；原已付款订单继续履约和售后。重新启用会核验当前服务资格；实际接单仍须符合营业日历。</p></template>
          </div>
          <template v-if="mode === 'CREATE' || mode === 'HOURS'"><h3>营业时段</h3><p class="hint">选择适用日期；结束早于开始表示跨夜。新门店保存后仍暂停接单。</p><div v-for="(hour, index) in hours" :key="index" class="hour-row"><label>适用日期<select v-model.number="hour.dayType"><option v-for="(label, day) in ['周一','周二','周三','周四','周五','周六','周日','工作日','周末']" :key="day" :value="day + 1">{{ label }}</option></select></label><label>开始<input v-model="hour.openTime" type="time" required /></label><label>结束<input v-model="hour.closeTime" type="time" required /></label><button type="button" class="btn btn--secondary" :aria-label="`移除第${index + 1}条时段`" @click="hours.splice(index, 1)">移除</button></div><button type="button" class="btn btn--secondary" :disabled="hours.length >= 128" @click="hours.push(newHour())">添加营业时段</button></template>
          <label class="reason">本次变更原因<textarea v-model="form.reason" maxlength="500" rows="2" required placeholder="说明本次新增或修改的原因" /></label>
          <div class="form-footer"><p class="hint">{{ mode === 'CREATE' ? '保存后新增一个门店名额。' : `基于资料版本 ${original.resourceVersion} 保存；版本变化时需重新核对。` }}</p><button class="btn btn--primary" type="submit" :disabled="lifecycleEdit && (!!lifecycleBlock || !confirmed)">{{ busy ? '正在核对结果…' : mode === 'ARCHIVE' ? '确认归档门店' : mode === 'RESTORE' ? '确认恢复并占额' : mode === 'CREATE' ? '保存并新建门店' : mode === 'HOURS' ? '保存营业时段' : '保存门店修改' }}</button></div>
        </fieldset>
      </form>
    </section>

    <form class="filters" @submit.prevent="search"><label>搜索门店<input v-model="keyword" maxlength="128" placeholder="输入门店名称" /></label><label>生命周期<select v-model="lifecycle"><option value="ALL">全部状态</option><option value="OPENED">已开通</option><option value="ARCHIVED">已归档</option><option value="UNVERIFIED">来源待核对</option></select></label><button class="btn btn--secondary" :disabled="loading || busy">查询</button></form>
    <p v-if="loading" role="status">正在读取门店…</p><p v-else-if="error" class="error" role="alert">{{ error }}</p>
    <div v-else-if="rows.length" class="shop-grid"><article v-for="row in rows" :key="row.id" class="shop-card"><header><h2>{{ row.name }}</h2><span class="status" >{{ tradeText(row) }}</span></header><p class="hint">{{ row.type === 2 ? '加盟店' : '直营店' }} · {{ shopLifecycleName(row.lifecycle) }} · {{ row.quotaCounted === true ? '占用名额' : row.quotaCounted === false ? '不占名额' : '名额待核对' }}</p><dl class="details"><dt>联系电话</dt><dd>{{ row.contactPhone || '未记录' }}</dd><dt>地址</dt><dd>{{ row.address || '未记录' }}</dd></dl><div class="actions"><button class="btn btn--secondary" :disabled="busy || calendarBusy" @click="openEditor(canManage ? 'UPDATE' : 'VIEW', row)">{{ canManage ? '编辑资料' : '查看资料' }}</button><button class="btn btn--secondary" :disabled="busy || calendarBusy" @click="openTrading(row)">接单状态</button><button v-if="canManage" class="btn btn--secondary" :disabled="busy || calendarBusy" @click="openCalendar(row)">营业日历</button><button v-if="canManage" class="btn btn--secondary" :disabled="busy || calendarBusy || calendarPending" @click="router.push(`/shop/${row.id}/opening`)">开业检查</button><button v-if="canManage && allShops && ['OPENED', 'ARCHIVED'].includes(row.lifecycle)" class="btn btn--secondary" :disabled="busy || pending.length > 0 || !!journalError" @click="openEditor(row.lifecycle === 'ARCHIVED' ? 'RESTORE' : 'ARCHIVE', row)">{{ row.lifecycle === 'ARCHIVED' ? '恢复门店' : '归档检查' }}</button></div></article></div>
    <div v-else class="empty"><h2>当前范围内没有门店</h2><p>{{ keyword || lifecycle !== 'ALL' ? '请调整搜索条件后查询。' : allShops ? '具备管理权限且服务和额度可用时，可新建第一家门店。' : '请联系管理员核对门店授权范围。' }}</p></div>
    <div v-if="!loading && !error && total" class="pagination"><span>共 {{ total }} 家 · 第 {{ page }} 页</span><button class="btn btn--secondary" :disabled="page <= 1 || busy" @click="page--; load()">上一页</button><button class="btn btn--secondary" :disabled="page * 12 >= total || busy" @click="page++; load()">下一页</button></div>
    <details v-if="canManage && allShops" class="legacy"><summary>核对旧版创建申请</summary><p class="hint">填写当时保存的原请求编号，只定位已有门店。无法定位时请联系负责人核对。</p><div class="actions"><input v-model="legacyKey" maxlength="200" aria-label="旧版创建原请求编号" autocomplete="off" /><button class="btn btn--secondary" :disabled="busy || !legacyKey" @click="locateLegacy">定位原门店</button></div><p role="status">{{ legacyMessage }}</p></details>
  </section>
</template>

<style scoped>
.shop-page{max-width:1200px;margin:auto;color:var(--n-800);min-width:0}.page-header,.section-header{display:flex;align-items:center;justify-content:space-between;gap:16px}.page-header{margin-bottom:20px}.page-header h1{font-size:20px;line-height:28px;margin:0}.page-header p,.hint{font-size:13px;line-height:20px;color:var(--n-700);margin:6px 0 0}.actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.quota-strip{display:flex;gap:12px 24px;flex-wrap:wrap;padding:16px 20px;background:var(--brand-50);border:1px solid var(--border);border-radius:12px;font-size:14px;margin-bottom:20px}.quota-strip .hint{width:100%;margin:0}.editor,.shop-card{background:var(--card-bg);border:1px solid var(--border);border-radius:12px;padding:20px}.editor{margin:20px 0;scroll-margin-top:80px}.section-header>.btn{flex-shrink:0;white-space:nowrap}.section-header h2{min-width:0}.section-header h2,.shop-card h2,.recovery h2,.empty h2{font-size:16px;line-height:24px;margin:0;overflow-wrap:anywhere}.shop-card header{display:flex;gap:8px;align-items:flex-start;justify-content:space-between}.status{font-size:12px;line-height:18px;background:#FFF4E0;color:#8A5B00;padding:3px 9px;border-radius:20px;flex:none}.status.trading{background:#E8F6EE;color:#0B7440}.shop-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px}.shop-card .actions{margin-top:20px}.details{display:grid;grid-template-columns:72px minmax(0,1fr);gap:10px;font-size:14px;line-height:22px;margin:18px 0}.details dt{color:var(--n-700)}.details dd{margin:0;overflow-wrap:anywhere}.filters{display:flex;align-items:end;gap:12px;margin:24px 0 16px}.filters label:first-child{flex:1;max-width:380px}label{display:flex;flex-direction:column;gap:7px;font-size:13px;color:var(--n-700);min-width:0}input,select,textarea{font:inherit;color:var(--n-900);background:var(--card-bg);border:1px solid var(--border);border-radius:8px;min-width:0;width:100%;padding:10px 12px;box-sizing:border-box;min-height:42px}input:focus,select:focus,textarea:focus{outline:2px solid var(--brand-600);outline-offset:2px}fieldset{border:0;padding:0;margin:20px 0 0;min-width:0}fieldset:disabled{opacity:.7}.form-grid{display:grid;grid-template-columns:1fr 1fr;gap:16px}.wide{grid-column:1/-1}.editor h3{font-size:14px;margin:24px 0 6px}.hour-row{display:grid;grid-template-columns:1.2fr 1fr 1fr auto;gap:10px;align-items:end;margin:14px 0}.reason{margin-top:24px}.form-footer{display:flex;justify-content:space-between;align-items:center;gap:16px;margin-top:20px}.warning,.recovery{border:1px solid #E9D0A4;background:#FFF4E0;padding:16px;border-radius:12px;overflow-wrap:anywhere}.recovery{margin:16px 0}.recovery p{font-size:13px;line-height:21px}.error{color:#A8231B;padding:12px 0}.success{background:#E8F6EE;color:#0B7440;padding:16px;border-radius:12px;line-height:24px;overflow-wrap:anywhere}.empty{padding:40px 20px;text-align:center;border:1px solid var(--border);border-radius:12px;background:var(--card-bg)}.empty p{font-size:14px;color:var(--n-700);line-height:22px}.pagination{display:flex;gap:12px;align-items:center;justify-content:flex-end;margin:20px 0;font-size:13px}.legacy{margin-top:24px;padding:16px 0;border-top:1px solid var(--border)}.legacy summary{cursor:pointer;font-size:14px;color:var(--brand-700);padding:8px 0}.legacy input{max-width:430px}.legacy p{font-size:13px;line-height:21px}.shop-page .btn{display:inline-flex;align-items:center;justify-content:center;gap:6px;min-height:42px;padding:9px 17px;border:1px solid var(--border);border-radius:999px;font-size:14px;line-height:22px;font-weight:500;white-space:normal;cursor:pointer}.shop-page .btn--primary{background:var(--brand-600);border-color:var(--brand-600);color:white}.shop-page .btn--secondary{background:var(--card-bg);color:var(--n-800)}.shop-page .btn:disabled{cursor:not-allowed;opacity:.55}.shop-page .btn--primary:not(:disabled):hover{background:var(--brand-700)}.shop-page .btn:focus-visible{outline:2px solid var(--brand-600);outline-offset:2px}
.lifecycle-summary{font-size:14px;line-height:24px;margin:0 0 16px}.check-clear{color:#0B7440;line-height:24px}.blocker-list{list-style:none;padding:0;margin:16px 0;border-top:1px solid var(--border)}.blocker-list li{display:flex;justify-content:space-between;gap:16px;padding:12px 0;border-bottom:1px solid var(--border);font-size:14px;line-height:22px}.blocker-list strong{font-weight:500;color:#8A5B00;white-space:nowrap}.lifecycle-check>.btn{margin-top:16px}.confirmation{display:flex;flex-direction:row;align-items:flex-start;gap:10px;margin-top:20px;line-height:24px;color:var(--n-800)}.confirmation input{width:20px;min-height:20px;height:20px;flex:none;margin:2px 0;accent-color:var(--brand-600)}
@media(max-width:700px){.page-header{align-items:flex-start;flex-direction:column}.page-header>.actions{width:100%}.page-header>.actions .btn{flex:1}.shop-grid{grid-template-columns:1fr}.shop-card,.editor{padding:16px}.shop-card header{flex-direction:column}.quota-strip{padding:14px;gap:10px 18px}.filters{flex-wrap:wrap}.filters label:first-child{flex-basis:100%;max-width:none}.filters label:nth-child(2){flex:1}.form-grid{grid-template-columns:1fr}.hour-row{grid-template-columns:1fr 1fr}.hour-row>label:first-child{grid-column:1/-1}.hour-row>.btn{grid-column:1/-1;justify-self:end}.form-footer{flex-direction:column;align-items:stretch}.form-footer .btn{width:100%}.shop-page .btn{min-height:48px}.pagination{flex-wrap:wrap}.pagination span{width:100%;text-align:right}.legacy input{max-width:none}.legacy .actions{align-items:stretch;flex-direction:column}}
</style>
