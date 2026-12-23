<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useExceptionContext } from './context.js'
import { label, showTime, checkedPage, persist, clone, terminalNotice, noticeDeliveryText, retryableNotice } from './model.js'
import './exceptions.css'
const context = useExceptionContext(), api = context.api, route = useRoute(), router = useRouter()
const mode = computed(() => route.meta.exceptionMode || 'cases')
const filters = ref({}), rows = ref([]), page = ref(1), total = ref(0), loading = ref(false), busy = ref(false), error = ref(''), message = ref('')
const pendingNotice = ref(null), pageNotice = ref('')
const noticeKey = () => `exception-notice:v1:${context.identity()}`
let generation = 0, disposed = false, lastQuery = '', attempted = null, sequence = 0
const state = () => `${generation}:${mode.value}:${context.snapshot()}`
const current = value => !disposed && value === state()
function queryFromRoute() {
  const fields = mode.value === 'inbox' ? ['readState'] : ['merchantId','shopId','type','status','severity','orderNo','dateStart','dateEnd','mine']
  const out = { page: Math.max(1, Number(route.query.page) || 1), pageSize: 20 }
  for (const field of fields) if (typeof route.query[field] === 'string' && route.query[field]) out[field] = route.query[field]
  if (!context.platform) delete out.merchantId
  return out
}
function filterQuery() {
  const out = { page: 1, pageSize: 20 }
  for (const [field,value] of Object.entries(filters.value)) if (value !== '' && value != null && value !== false) out[field] = value === true ? 'true' : value
  if (!context.platform) delete out.merchantId
  return out
}
async function load(candidate = attempted || queryFromRoute()) {
  if (!context.can('view') || busy.value) return
  const captured = state(), request = ++sequence; const valid = () => current(captured) && request === sequence; loading.value = true; error.value = ''; attempted = { ...candidate }
  if (mode.value !== 'inbox' && !context.platform && context.selectedShop()) attempted.shopId = context.selectedShop()
  const params = { ...attempted }
  try {
    let value
    while (true) {
      value = checkedPage(await (mode.value === 'inbox' ? api.inbox(params) : mode.value === 'unbound' ? api.unbound(params) : api.list(params)), params.page)
      if (!valid()) return
      const last = Math.max(1, Math.ceil(value.total / params.pageSize))
      if (params.page <= last) break
      params.page = last; attempted = { ...params }
    }
    rows.value = value.records; total.value = value.total; page.value = value.page
    pageNotice.value = params.page !== candidate.page ? value.total ? `当前筛选结果已变化，已返回第 ${value.page} 页。` : '当前筛选已无记录，已返回第 1 页。' : ''
    const query = Object.fromEntries(Object.entries(params).filter(([key]) => key !== 'pageSize').map(([key,value]) => [key,String(value)]))
    lastQuery = JSON.stringify(query); filters.value = Object.fromEntries(Object.entries(params).filter(([key]) => !['page','pageSize'].includes(key))); attempted = null
    if (JSON.stringify(route.query) !== lastQuery) await router.replace({ path: route.path, query })
  } catch (value) { if (valid()) { error.value = value.message || '加载失败，保留原页，请重试本次查询'; if ([2001,2002,2003,2004].includes(value.code)) { rows.value = []; total.value = 0 } } }
  finally { if (valid()) loading.value = false }
}
function open(item) { router.push({ path: `/exceptions/${encodeURIComponent(item.caseNo)}`, query: { returnTo: route.fullPath } }) }
async function noticeAction(item, action, recover = false) {
  if (busy.value || loading.value || !context.can('view') || !['read','retry'].includes(action)) return
  if (pendingNotice.value && !recover) return
  if (action === 'retry' && (!context.can('handle') && !context.can('policy') || item.channel !== 'IN_APP' || !recover && !retryableNotice(item))) return
  const captured = state(); busy.value = true; error.value = ''; message.value = ''
  try {
    if (!item.caseNo) throw Error('原通知缺少工单关联，请读取原收件')
    if (recover || action === 'retry') {
      const detail = await api.detail(item.caseNo)
      if (!current(captured)) return
      const original = detail?.notices?.find(value => value.noticeNo === item.noticeNo)
      if (!original) throw Error('原工单未读到该通知，不能据此判定失败或重新发送')
      if (action === 'retry' && (terminalNotice(original) || detail.status === 'RESOLVED')) {
        persist(noticeKey(), null); pendingNotice.value = null; message.value = terminalNotice(original) ? noticeDeliveryText(original) : '工单已解决，原通知不再重试'; busy.value = false; await load(queryFromRoute()); return
      }
      if (action === 'read' && original.readAt || action === 'retry' && original.channel === 'IN_APP' && ['QUEUED','SENDING','ACCEPTED','DELIVERED'].includes(original.deliveryState)) {
        persist(noticeKey(), null); pendingNotice.value = null; message.value = action === 'read' ? '原通知已读事实已核对' : '原通知已进入投递或已入箱，未再次重试'; busy.value = false; await load(queryFromRoute()); return
      }
      if (action === 'retry' && (!retryableNotice(original, detail.status))) throw Error('原通知结果未知或不可重试，请继续核对')
    }
    if (!recover) { const intent = { noticeNo: item.noticeNo, caseNo: item.caseNo, channel: item.channel, action }; persist(noticeKey(), intent); pendingNotice.value = intent }
    const value = await api[action](item.noticeNo)
    if (!current(captured)) return
    if (!value || value.noticeNo !== item.noticeNo) throw Error('原通知响应不匹配，请读取原收件')
    persist(noticeKey(), null); pendingNotice.value = null; message.value = action === 'read' ? '已记录本人已读，认领和关闭状态未因此改变' : '已处理原通知重试，当前投递状态请读取原收件'
    busy.value = false; await load(queryFromRoute())
  } catch (value) { if (current(captured)) { error.value = `${value.message || '通知操作结果未知'}。请读取原收件核对原通知号`; if ([1000,3014,404].includes(value.code)) { persist(noticeKey(), null); pendingNotice.value = null } if ([2001,2002,2003,2004].includes(value.code)) rows.value = [] } }
  finally { if (current(captured)) busy.value = false }
}
function reset() { generation++; rows.value = []; total.value = 0; busy.value = false; loading.value = false; error.value = ''; message.value = ''; pageNotice.value = ''; pendingNotice.value = null; attempted = null; lastQuery = ''; filters.value = queryFromRoute(); delete filters.value.page; delete filters.value.pageSize
  try { const saved = sessionStorage.getItem(noticeKey()); if (saved && mode.value === 'inbox') { const value = JSON.parse(saved); if (!value.caseNo || !value.noticeNo || !['read','retry'].includes(value.action)) throw Error('原通知操作记录无法识别'); pendingNotice.value = value } } catch (value) { error.value = value.message; return }
  load(queryFromRoute())
}
watch(() => `${mode.value}:${context.snapshot()}`, reset, { flush: 'sync' })
watch(() => JSON.stringify(route.query), value => { if (value !== lastQuery) { attempted = null; load(queryFromRoute()) } })
onMounted(reset)
onBeforeUnmount(() => { generation++; disposed = true })
</script>
<template>
  <main class="ex-page">
    <header class="ex-head"><div><p class="ex-eyebrow">{{ context.platform ? '平台诊断与协调' : '商户异常工作台' }}</p><h1>{{ mode === 'inbox' ? '我的站内收件' : mode === 'unbound' ? '未绑定来源' : '异常处置' }}</h1></div><nav class="ex-actions"><RouterLink class="btn btn--secondary ex-button" to="/exceptions">异常列表</RouterLink><RouterLink class="btn btn--secondary ex-button" to="/exception-inbox">我的收件</RouterLink><RouterLink v-if="context.platform" class="btn btn--secondary ex-button" to="/exceptions/unbound-sources">未绑定来源</RouterLink></nav></header>
    <p v-if="!context.can('view')" role="alert">当前账号无异常查看权限</p><p v-if="error" class="ex-error" role="alert">{{ error }}</p><p v-if="message" class="ex-note" role="status">{{ message }}</p>
    <p v-if="pageNotice" class="ex-note" role="status">{{ pageNotice }}</p>
    <form v-if="mode !== 'unbound'" class="ex-card ex-filters" @submit.prevent="load(filterQuery())">
      <template v-if="mode === 'cases'"><label v-if="context.platform">商户 ID<input v-model.trim="filters.merchantId" inputmode="numeric"></label><label>原店 ID<input v-model.trim="filters.shopId" :disabled="!context.platform && !!context.selectedShop()" inputmode="numeric"></label><label>类型<select v-model="filters.type"><option value="">全部</option><option v-for="item in ['REFUND_REVIEW','PAYMENT_REVIEW','ASSET_ADJUSTMENT_REVIEW']" :key="item" :value="item">{{ label(item) }}</option></select></label><label>状态<select v-model="filters.status"><option value="">全部</option><option v-for="item in ['OPEN','CLAIMED','WAITING_VERIFICATION','RESOLVED']" :key="item" :value="item">{{ label(item) }}</option></select></label><label>严重度<select v-model="filters.severity"><option value="">全部</option><option v-for="item in ['INFO','WARNING','CRITICAL']" :key="item" :value="item">{{ label(item) }}</option></select></label><label>原订单号<input v-model.trim="filters.orderNo" maxlength="64"></label><label>开始日（上海）<input v-model="filters.dateStart" type="date"></label><label>结束日（上海）<input v-model="filters.dateEnd" type="date"></label><label>我的处置<select v-model="filters.mine"><option value="">全部</option><option value="true">仅本人认领</option></select></label></template>
      <label v-else>阅读状态<select v-model="filters.readState"><option value="">全部</option><option value="UNREAD">未读</option><option value="READ">已读</option></select></label>
      <button class="btn btn--primary ex-button ex-primary" :disabled="loading || busy || !context.can('view')" type="submit">应用筛选</button>
    </form>
    <p v-if="mode === 'inbox'">仅展示本人且当前范围可读的收件。站内入箱、本人已读与工单认领分别记录；外部渠道未启用。</p><p v-if="mode === 'unbound'">这些日志尚无可信商户关联，仅展示可诊断的最小事实。不能为其创建虚构商户工单。</p>
    <p v-if="pendingNotice" class="ex-note">待核对原通知 {{ pendingNotice.noticeNo }}，先读取当前收件；不创建新的通知号。<button class="btn btn--secondary ex-button" :disabled="busy || loading" @click="noticeAction(clone(pendingNotice), pendingNotice.action, true)">查询原通知并恢复</button></p>
    <div class="ex-actions"><button class="btn btn--secondary ex-button" :disabled="loading || busy || !context.can('view')" @click="load()">{{ loading ? '读取中…' : error ? '重试本次查询' : '刷新当前查询' }}</button><span>第 {{ page }} 页 · 当前结果共 {{ total }} 条</span></div>
    <section class="ex-card"><p v-if="!rows.length && !loading">当前查询没有记录。</p><ul class="ex-records"><li v-for="item in rows" :key="item.noticeNo || item.caseNo || item.sourceId">
      <template v-if="mode === 'cases'"><strong>{{ item.caseNo }}</strong><p>{{ label(item.type) }} · {{ label(item.status) }} · {{ label(item.severity) }} · 第 {{ item.episode }} 轮</p><p>商户 {{ item.merchantId }} · 原店 {{ item.shopId || '关联缺失' }} · 责任人 {{ item.ownerActorId ? `${item.ownerActorType} ${item.ownerActorId}` : '未认领' }}</p><p>最近发现 {{ showTime(item.lastSeenAt) }}</p><button class="btn btn--secondary ex-button" @click="open(item)">查看来源与处置</button></template>
      <template v-else-if="mode === 'inbox'"><strong>{{ item.title }}</strong><p>{{ item.noticeNo }} · {{ item.caseNo }} · 第 {{ item.episode }} 轮 · 升级层级 {{ item.level }}</p><p>渠道 {{ item.channel }} · {{ noticeDeliveryText(item) }} · {{ item.readAt ? `已读 ${showTime(item.readAt)}` : '未读' }}</p><p>创建 {{ showTime(item.createdAt) }}<span v-if="item.lastErrorCode"> · {{ item.lastErrorCode }}</span></p><div class="ex-actions"><button class="btn btn--secondary ex-button" @click="open(item)">打开同一工单</button><button v-if="!item.readAt" class="btn btn--secondary ex-button" :disabled="busy || loading" @click="noticeAction(item, 'read')">标记本人已读</button><button v-if="retryableNotice(item) && (context.can('handle') || context.can('policy'))" class="btn btn--secondary ex-button" :disabled="busy || loading" @click="noticeAction(item, 'retry')">重试原站内通知</button></div></template>
      <template v-else><strong>日志 {{ item.sourceId }}</strong><p>通知类型 {{ item.notifyType }} · {{ item.errorCode }}</p><p>{{ showTime(item.receivedAt || item.createdAt) }}</p></template>
    </li></ul></section>
    <footer class="ex-actions ex-pager"><button class="btn btn--secondary ex-button" :disabled="loading || busy || page <= 1" @click="load({ ...queryFromRoute(), page: page - 1 })">上一页</button><button class="btn btn--secondary ex-button" :disabled="loading || busy || page * 20 >= total" @click="load({ ...queryFromRoute(), page: page + 1 })">下一页</button></footer>
  </main>
</template>
