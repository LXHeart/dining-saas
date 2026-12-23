<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useExceptionContext } from './context.js'
import { label, showTime, allowed, actionBody, checkedCase, observed, returnPath, persist, pendingFor, clone, closureGuidance, terminalNotice, noticeDeliveryText, retryableNotice } from './model.js'
import OriginalPlan from './OriginalPlan.vue'
import { UiButton } from '@/components/ui/index.js'
import './exceptions.css'
const route = useRoute(), router = useRouter(), context = useExceptionContext(), api = context.api
const no = computed(() => String(route.params.caseNo || ''))
const detail = ref(null), loading = ref(false), busy = ref(false), error = ref(''), message = ref(''), pending = ref(null)
const reason = ref(''), targetType = ref(context.actorType), targetId = ref(''), review = ref(null), reviewPanel = ref(null)
const noticePending = ref(null)
let generation = 0, disposed = false
const state = () => `${generation}:${no.value}:${context.snapshot()}`
const current = captured => !disposed && captured === state()
const key = () => `exception-command:v1:${context.identity()}:${no.value}`
const noticeKey = () => `exception-config-notice:v1:${context.identity()}:${no.value}`
const back = computed(() => returnPath(route.query.returnTo))
const can = action => !busy.value && !loading.value && !pending.value && allowed(detail.value, action, context)
function fail(value) {
  error.value = value.message || '请求失败，请读取原工单后再核对'
  if ([2001,2002,2003,2004].includes(value.code)) { detail.value = null; review.value = null; error.value = '当前权限或范围已变化，请恢复权限后读取原工单；原请求已保留' }
}
function accept(value) {
  detail.value = checkedCase(value, no.value)
  if (pending.value && observed(value, pending.value, context)) {
    persist(key(), null); pending.value = null; message.value = '原操作已有本人同请求记录，已核对当前工单'
  }
}
async function load() {
  if (!context.can('view') || busy.value) return
  generation++; const captured = state(); loading.value = true; error.value = ''; review.value = null
  try {
    pending.value = pendingFor(key(), no.value, context)
    const noticeSaved = sessionStorage.getItem(noticeKey())
    noticePending.value = noticeSaved ? JSON.parse(noticeSaved) : null
    if (noticePending.value && (noticePending.value.caseNo !== no.value || !noticePending.value.noticeNo)) throw Error('原通知恢复记录与当前工单不一致')
    const value = await api.detail(no.value)
    if (!current(captured)) return
    accept(value)
    if (pending.value) message.value = '原操作结果未确认。先读取原工单，再按原请求核对；不会生成新的动作号'
  } catch (value) { if (current(captured)) fail(value) }
  finally { if (current(captured)) loading.value = false }
}
async function retryNotice(item, recover = false) {
  if (busy.value || loading.value || !context.can('view') || (!context.can('policy') && (!context.can('handle') || !item?.currentRecipient)) || !item?.noticeNo || noticePending.value && !recover) return
  const captured = state(); busy.value = true; error.value = ''
  try {
    const fresh = checkedCase(await api.detail(no.value), no.value)
    if (!current(captured)) return
    accept(fresh)
    const original = fresh.notices?.find(value => value.noticeNo === item.noticeNo)
    if (!original) throw Error('原通知尚未核对到，不据此重发')
    if (terminalNotice(original) || fresh.status === 'RESOLVED') { persist(noticeKey(), null); noticePending.value = null; message.value = terminalNotice(original) ? noticeDeliveryText(original) : '工单已解决，原通知不再重试'; return }
    if (!context.can('policy') && (!context.can('handle') || !original.currentRecipient)) throw Error('当前账号不是原通知收件人或没有工单处理权')
    if (recover && original.channel === 'IN_APP' && ['QUEUED','SENDING','ACCEPTED','DELIVERED'].includes(original.deliveryState)) { persist(noticeKey(), null); noticePending.value = null; message.value = '原通知已进入投递或入箱，未重复提交'; return }
    if (!retryableNotice(original, fresh.status)) throw Error('仅能重试原站内失败通知，未知或外部渠道请继续核对')
    if (!recover) { const intent = { caseNo: no.value, noticeNo: original.noticeNo }; persist(noticeKey(), intent); noticePending.value = intent }
    const value = await api.retry(original.noticeNo)
    if (!current(captured)) return
    if (value?.noticeNo !== original.noticeNo) throw Error('原通知响应未核对')
    persist(noticeKey(), null); noticePending.value = null
    const latest = checkedCase(await api.detail(no.value), no.value)
    if (!current(captured)) return
    accept(latest); message.value = '已处理原通知重试，投递状态与工单状态分别记录'
  } catch (value) {
    if (current(captured)) { if ([1000,3014,404].includes(value.code)) { persist(noticeKey(), null); noticePending.value = null } fail(value) }
  } finally { if (current(captured)) busy.value = false }
}
async function prepare(action) {
  if (!can(action)) return
  error.value = ''
  try {
    review.value = { action, no: no.value, actorType: context.actorType, actorId: context.actorId(), body: actionBody(detail.value, action, reason.value, targetType.value, targetId.value), captured: state() }
    await nextTick(); reviewPanel.value?.focus()
  } catch (value) { fail(value) }
}
async function submit() {
  const value = review.value
  if (!value || !current(value.captured) || !can(value.action)) { review.value = null; return }
  try {
    const { captured, ...intent } = value
    persist(key(), intent); pending.value = intent; review.value = null
  } catch (error) { fail(error); return }
  await runPending(false)
}
async function runPending(recover = true) {
  if (!pending.value || busy.value || loading.value || !context.can('view') || !context.can('handle')) return
  if (pending.value.action === 'assign' && !context.can('assign')) return
  const captured = state(), intent = clone(pending.value); busy.value = true; error.value = ''; message.value = ''
  try {
    if (recover) {
      const fresh = await api.detail(intent.no)
      if (!current(captured)) return
      accept(fresh)
      if (!pending.value) return
    }
    const value = await api.action(intent.no, intent.action, intent.body)
    if (!current(captured)) return
    accept(value)
    if (pending.value) throw Error('返回结果缺少原请求记录，请继续查询原工单')
    reason.value = ''; message.value = `${label(intent.action)}已记录。资金事实以原业务状态和服务端核证为准`
  } catch (value) {
    if (!current(captured)) return
    // A definite application rejection can end this intent; a transport failure cannot.
    if ([1000,3014,404].includes(value.code)) {
      try { const fresh = await api.detail(intent.no); if (!current(captured)) return; accept(fresh); persist(key(), null); pending.value = null }
      catch (readError) { if (current(captured)) fail(readError); return }
    }
    fail(value)
  } finally { if (current(captured)) busy.value = false }
}
function reset() { generation++; detail.value = null; pending.value = null; noticePending.value = null; review.value = null; loading.value = false; busy.value = false; error.value = ''; message.value = ''; reason.value = ''; targetId.value = ''; load() }
watch(() => `${no.value}:${context.snapshot()}`, reset, { flush: 'sync' })
onMounted(load)
onBeforeUnmount(() => { disposed = true; generation++ })
</script>

<template>
  <main class="ex-page">
    <header class="ex-head"><div><p class="ex-eyebrow">异常处置 · {{ context.platform ? '平台诊断' : '商户工作台' }}</p><h1>{{ no }}</h1></div><UiButton class="ex-button" @click="router.push(back)">返回原查询</UiButton></header>
    <p v-if="!context.can('view')" role="alert">当前账号无异常查看权限</p>
    <p v-if="error" class="ex-error" role="alert">{{ error }}</p><p v-if="message" class="ex-note" role="status">{{ message }}</p>
    <div class="ex-actions"><UiButton class="ex-button" :disabled="loading || busy || !context.can('view')" @click="load">{{ loading ? '读取中…' : '读取原工单' }}</UiButton><UiButton v-if="pending" class="ex-button" :disabled="busy || loading || !context.can('handle')" @click="runPending(true)">查询后按原请求核对{{ label(pending.action) }}</UiButton></div>
    <p v-if="pending" class="ex-note">原请求 {{ pending.body.requestId }} · 原版本 {{ pending.body.expectedVersion }}。结果未知时保留原号；资金操作不由此请求执行。</p>
    <template v-if="detail">
      <section class="ex-card"><h2>处置状态</h2><dl class="ex-grid"><div><dt>工单</dt><dd>{{ label(detail.status) }} · 第 {{ detail.episode }} 轮 · v{{ detail.version }}</dd></div><div><dt>责任人</dt><dd>{{ detail.ownerActorId ? `${detail.ownerActorType} · ${detail.ownerActorId}` : '尚未认领' }}</dd></div><div><dt>类型 / 严重度</dt><dd>{{ label(detail.type) }} / {{ label(detail.severity) }}</dd></div><div><dt>原店 / 商户</dt><dd>{{ detail.shopId || '原店关联缺失' }} / {{ detail.merchantId }}</dd></div></dl>
        <p>认领确定处置责任；关闭需要原来源的完整服务端证据。通知已读与业务完成分别记录。</p>
        <div class="ex-actions"><UiButton v-if="allowed(detail, 'claim', context)" class="ex-button ex-primary" :disabled="!can('claim')" @click="prepare('claim')">认领此工单</UiButton><UiButton v-if="allowed(detail, 'recheck', context)" class="ex-button" :disabled="!can('recheck')" @click="prepare('recheck')">再次核证</UiButton><UiButton v-if="allowed(detail, 'close', context)" class="ex-button ex-primary" :disabled="!can('close')" @click="prepare('close')">核证关闭</UiButton></div>
        <p class="ex-note" role="status">{{ closureGuidance(detail, context) }}</p>
        <label v-if="context.can('handle')" class="ex-field">处置说明 / 关闭结论<textarea v-model="reason" rows="3" maxlength="500" :disabled="busy || !!pending || !!review" placeholder="说明已核对的事实与结论，不填写支付凭据或敏感数据"></textarea></label>
        <div class="ex-actions"><UiButton v-for="action in ['notes','wait','release']" v-show="allowed(detail, action, context)" :key="action" class="ex-button" :disabled="!can(action)" @click="prepare(action)">{{ label(action) }}</UiButton></div>
        <fieldset v-if="allowed(detail, 'assign', context)" :disabled="busy || !!pending || !!review"><legend>分配处置责任</legend><div class="ex-filters"><label>身份<select v-model="targetType"><option value="ADMIN">商户人员</option><option value="PLATFORM">平台人员</option></select></label><label>有权人员 ID<input v-model.trim="targetId" inputmode="numeric" autocomplete="off"></label><UiButton class="ex-button" :disabled="!can('assign')" @click="prepare('assign')">核对分配</UiButton></div><p>目标人员的当前权限及原店范围由服务端重新核验。</p></fieldset>
      </section>
      <section v-if="review" ref="reviewPanel" tabindex="-1" class="ex-card ex-review" aria-label="确认处置摘要"><h2>确认{{ label(review.action) }}</h2><p>{{ no }} · v{{ review.body.expectedVersion }} · {{ context.actorType }} {{ context.actorId() }}</p><p v-if="review.body.reason || review.body.conclusion">{{ review.body.reason || review.body.conclusion }}</p><p v-if="review.action === 'assign'">目标：{{ review.body.targetActorType }} {{ review.body.targetActorId }}</p><p>仅记录此工单处置。关闭时服务端再次核验证据。</p><div class="ex-actions"><UiButton class="ex-button" @click="review = null">取消，保留说明</UiButton><UiButton class="ex-button ex-primary" :disabled="busy" @click="submit">确认{{ label(review.action) }}</UiButton></div></section>
      <section class="ex-card"><h2>原来源与业务事实</h2><dl class="ex-grid"><div><dt>来源</dt><dd>{{ detail.source.sourceType }} · {{ detail.source.sourceId }}</dd></div><div><dt>原业务号</dt><dd>{{ detail.source.businessNo || '可信关联尚未建立' }}</dd></div><div><dt>原记录状态</dt><dd>{{ detail.source.observedStatus }}</dd></div><div><dt>当前业务状态</dt><dd>{{ detail.source.currentBusinessStatus }}</dd></div><div><dt>发生时间</dt><dd>{{ showTime(detail.source.occurredAt) }}</dd></div><div><dt>错误 / 来源版本</dt><dd>{{ detail.source.exceptionCode }}<br>{{ detail.source.sourceVersion }}</dd></div></dl><h3>待核事实</h3><ul v-if="detail.source.unknownFacts?.length"><li v-for="gap in detail.source.unknownFacts" :key="gap">{{ label(gap) }}</li></ul><p v-else>来源当前未列出缺项；能否关闭仍以服务端验证为准。</p><details><summary>已知事实</summary><pre>{{ JSON.stringify(detail.source.knownFacts, null, 2) }}</pre></details><details><summary>最近服务端核证</summary><pre>{{ JSON.stringify(detail.evidence, null, 2) }}</pre></details>
        <p v-if="context.platform">平台可跨商户诊断和协调处置。原退款和资产执行由原有权商户人员在原业务入口完成。</p>
        <OriginalPlan v-if="!context.platform" :source="detail.source" :case-no="no" @refreshed="load" />
      </section>
      <section class="ex-card"><h2>通知与值班覆盖</h2><p v-if="noticePending" class="ex-note">待核对原通知 {{ noticePending.noticeNo }}。<UiButton class="ex-button" :disabled="busy || loading || (!context.can('policy') && (!context.can('handle') || !detail.notices?.some(item => item.noticeNo === noticePending.noticeNo && item.currentRecipient)))" @click="retryNotice(detail.notices?.find(item => item.noticeNo === noticePending.noticeNo) || noticePending, true)">查询后恢复原通知重试</UiButton></p><ul v-if="detail.notificationConfigGaps?.length"><li v-for="gap in detail.notificationConfigGaps" :key="gap">{{ label(gap) }}</li></ul><p v-else>当前配置未报告缺项。</p><p>IN_APP 已送达表示持久入箱；已读时间独立记录。外部企微、短信与电话尚未配置。</p><ul class="ex-records"><li v-for="item in detail.notices" :key="item.noticeNo"><strong>{{ item.noticeNo }} · {{ item.channel }}</strong><p>投递：{{ noticeDeliveryText(item) }} · 已读：{{ item.readAt ? showTime(item.readAt) : '未读' }} · 升级层级 {{ item.level }}</p><UiButton v-if="(context.can('policy') || (context.can('handle') && item.currentRecipient)) && retryableNotice(item, detail.status)" class="ex-button" :disabled="busy || loading || !!noticePending" @click="retryNotice(item)">核对并重试原站内通知</UiButton></li></ul><p v-if="!detail.notices?.length">尚无通知记录，请查看配置缺项。</p></section>
      <section class="ex-card"><h2>处置时间线</h2><ol class="ex-records"><li v-for="(event, index) in detail.timeline" :key="index"><strong>{{ event.action }} · {{ event.actorType }} {{ event.actorId }}</strong><p>{{ showTime(event.createdAt) }} · 第 {{ event.episode }} 轮 · v{{ event.beforeVersion }} → v{{ event.afterVersion }}</p><p v-if="event.content?.command?.reason || event.content?.command?.conclusion">{{ event.content.command.reason || event.content.command.conclusion }}</p><details><summary>查看原动作与核证记录</summary><pre>{{ JSON.stringify(event.content, null, 2) }}</pre></details></li></ol></section>
    </template>
  </main>
</template>
