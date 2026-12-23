<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useExceptionContext } from './context.js'
import { label, policyForm, policyBody, samePolicy, persist, clone } from './model.js'
import './exceptions.css'
const context = useExceptionContext(), api = context.api, route = useRoute(), router = useRouter()
const types = context.platform ? ['REFUND_REVIEW','PAYMENT_REVIEW','ASSET_ADJUSTMENT_REVIEW'] : ['KDS_DELIVERY','PRINT_DELIVERY']
const type = ref(types.includes(route.query.type) ? route.query.type : types[0]), shopId = ref(context.platform ? '' : String(route.query.shopId || context.selectedShop() || ''))
const currentPolicy = ref(null), form = ref(policyForm()), baseRevision = ref(null), pending = ref(null), review = ref(null)
const reviewPanel = ref(null)
const ready = ref(false), loading = ref(false), busy = ref(false), error = ref(''), message = ref('')
let generation = 0, disposed = false, hydrating = false, sequence = 0
const available = computed(() => context.can('policy') && (context.platform || context.shops?.options?.some(shop => shop.id === shopId.value)))
const state = () => `${generation}:${type.value}:${shopId.value}:${context.snapshot()}`
const current = value => !disposed && state() === value
const key = () => `exception-policy:v1:${context.identity()}:${type.value}:${shopId.value}`
const conflict = computed(() => currentPolicy.value && baseRevision.value != null && currentPolicy.value.revision !== baseRevision.value)
function saveDraft(next = pending.value) { persist(key(), { type: type.value, shopId: shopId.value, form: clone(form.value), baseRevision: baseRevision.value, pending: next }) }
function apply(value) { hydrating = true; currentPolicy.value = value; baseRevision.value = value.revision; form.value = policyForm(value); hydrating = false }
function verify(value) { if (!value || !Number.isSafeInteger(value.revision) || value.type !== type.value || !Array.isArray(value.configGaps) || !Array.isArray(value.dutyWindows) || !Array.isArray(value.channels)) throw Error('政策响应不完整，请读取原配置'); return value }
function settleObserved(value) {
  currentPolicy.value = value
  if (pending.value && value.revision > pending.value.expectedRevision && samePolicy(value, pending.value)) {
    apply(value); saveDraft(null); pending.value = null; message.value = '当前政策与原提交内容一致，已核对现状；回读不单独证明哪次请求写入'
  } else if (pending.value) message.value = value.revision === pending.value.expectedRevision ? '原写入结果未确认，可读取后按原版本重试' : '政策已由其他修改推进且与原内容不同，请核对当前配置后选择重新编辑'
}
async function load() {
  if (!available.value || busy.value) return
  const captured = state(), request = ++sequence, valid = () => current(captured) && request === sequence; loading.value = true; error.value = ''; review.value = null
  try {
    const raw = !ready.value ? sessionStorage.getItem(key()) : null
    const saved = raw ? JSON.parse(raw) : null
    if (saved && (saved.type !== type.value || saved.shopId !== shopId.value || !saved.form || !Number.isSafeInteger(saved.baseRevision))) throw Error('保存的政策草稿与当前对象不一致，请保留核对')
    const value = verify(await api.policy(type.value, shopId.value || undefined)); if (!valid()) return
    if (!ready.value) {
      apply(value)
      if (saved) { hydrating = true; form.value = saved.form; baseRevision.value = saved.baseRevision; pending.value = saved.pending; hydrating = false; if (pending.value) policyBody(form.value, pending.value.expectedRevision) }
    }
    settleObserved(value); ready.value = true
    if (conflict.value && !pending.value) message.value = '已保留原草稿；服务端版本发生变化，保存前须核对当前配置'
    saveDraft()
  } catch (value) { if (valid()) { error.value = value.message || '政策加载失败'; if ([2001,2002,2003,2004].includes(value.code)) { ready.value = false; currentPolicy.value = null; review.value = null } } }
  finally { if (valid()) loading.value = false }
}
async function prepare() {
  if (!ready.value || !available.value || busy.value || loading.value || pending.value || conflict.value) return
  try { error.value = ''; review.value = { body: policyBody(form.value, baseRevision.value), captured: state() }; await nextTick(); reviewPanel.value?.focus() } catch (value) { error.value = value.message }
}
async function submit(recover = false) {
  if (!available.value || !ready.value || busy.value || loading.value || (recover ? !pending.value : !review.value || !current(review.value.captured))) return
  const captured = state(), body = clone(recover ? pending.value : review.value.body); busy.value = true; error.value = ''
  try {
    const fresh = verify(await api.policy(type.value, shopId.value || undefined)); if (!current(captured)) return
    settleObserved(fresh)
    if (recover && !pending.value) return
    if (fresh.revision !== body.expectedRevision) { review.value = null; throw Error('当前政策版本已变化，原草稿保留，请核对后重新编辑') }
    if (!recover) { saveDraft(body); pending.value = body; review.value = null }
    const value = verify(await api.savePolicy(type.value, shopId.value || undefined, body)); if (!current(captured)) return
    if (value.revision <= body.expectedRevision || !samePolicy(value, body)) throw Error('保存响应与原内容未核对，请读取原配置')
    apply(value); saveDraft(null); pending.value = null; message.value = '政策已保存；人员有效性、当前值班覆盖与站内投递以服务端配置缺项为准'
  } catch (value) {
    if (current(captured)) {
      error.value = value.message || '保存结果未知，请保留原版本并读取原配置'
      if ([1000,2003,3014].includes(value.code)) { saveDraft(null); pending.value = null }
      if ([2001,2002,2003,2004].includes(value.code)) { ready.value = false; currentPolicy.value = null; review.value = null }
    }
  } finally { if (current(captured)) busy.value = false }
}
function adoptCurrent() {
  if (!currentPolicy.value || busy.value || loading.value || pending.value && currentPolicy.value.revision <= pending.value.expectedRevision) return
  apply(currentPolicy.value); saveDraft(null); pending.value = null; review.value = null; message.value = '已按当前服务端版本重新编辑'; error.value = ''
}
function selectObject() { router.replace({ path: route.path, query: { type: type.value, ...(shopId.value ? { shopId: shopId.value } : {}) } }); reset() }
function reset() { generation++; sequence++; hydrating = true; ready.value = false; loading.value = false; busy.value = false; form.value = policyForm(); baseRevision.value = null; currentPolicy.value = null; pending.value = null; review.value = null; error.value = ''; message.value = ''; hydrating = false; load() }
watch(form, () => { if (!hydrating && ready.value && !pending.value && !disposed) { review.value = null; try { saveDraft() } catch (value) { error.value = value.message } } }, { deep: true, flush: 'sync' })
watch(() => context.snapshot(), reset, { flush: 'sync' })
watch(() => JSON.stringify(route.query), () => {
  const nextType = types.includes(route.query.type) ? route.query.type : types[0]
  const nextShop = context.platform ? '' : String(route.query.shopId || context.selectedShop() || '')
  if (type.value !== nextType || shopId.value !== nextShop) { type.value = nextType; shopId.value = nextShop; reset() }
})
onMounted(load); onBeforeUnmount(() => { disposed = true; generation++ })
</script>
<template><main class="ex-page"><header class="ex-head"><div><p class="ex-eyebrow">主备值班 · Asia/Shanghai</p><h1>{{ context.platform ? '交易异常提醒政策' : '门店营业提醒政策' }}</h1></div><RouterLink v-if="context.can('view')" class="btn btn--secondary ex-button" to="/exceptions">异常工作台</RouterLink></header><p v-if="!context.platform">本页仅配置后厨与打印送达提醒；本轮尚无 KDS / 打印异常来源适配，保存政策不代表已有业务通知可投递。</p><p v-if="!context.can('policy')" class="ex-error">{{ context.platform ? '需要平台异常配置权限' : '需要全部门店范围、账号管理及异常分配权限' }}</p><div class="ex-card ex-filters"><label>异常类型<select v-model="type" :disabled="busy" @change="selectObject"><option v-for="item in types" :key="item" :value="item">{{ label(item) }}</option></select></label><label v-if="!context.platform">原店<select v-model="shopId" :disabled="busy" @change="selectObject"><option value="">请选择门店</option><option v-for="shop in context.shops.options" :key="shop.id" :value="shop.id">{{ shop.label || shop.name }}</option></select></label><button class="btn btn--secondary ex-button" :disabled="!available || busy || loading" @click="load">{{ loading ? '读取中…' : '读取原配置' }}</button></div><p v-if="error" role="alert" class="ex-error">{{ error }}</p><p v-if="message" role="status" class="ex-note">{{ message }}</p>
  <template v-if="ready && currentPolicy"><section class="ex-card"><h2>当前配置与覆盖</h2><p>服务端 v{{ currentPolicy.revision }} · 当前{{ currentPolicy.onDuty ? '处于值班覆盖时段' : '无值班覆盖' }} · {{ currentPolicy.enabled ? '政策已启用' : '政策未启用' }}</p><ul v-if="currentPolicy.configGaps.length"><li v-for="gap in currentPolicy.configGaps" :key="gap">{{ label(gap) }}</li></ul><p v-else>当前未报告配置缺项。</p><p>站内持久入箱后才记为 DELIVERED；认领后停止待认领升级。主备配置不会授予人员新的权限。</p><details><summary>查看当前服务端配置</summary><pre>{{ JSON.stringify(currentPolicy, null, 2) }}</pre></details><button v-if="conflict || pending && currentPolicy.revision > pending.expectedRevision" class="btn btn--secondary ex-button" :disabled="busy || loading" @click="adoptCurrent">采用当前服务端配置重新编辑</button></section>
  <form class="ex-card" @submit.prevent="prepare"><h2>编辑政策 · 草稿基于 v{{ baseRevision }}</h2><fieldset :disabled="busy || loading || !!pending || !!review"><legend>值班与站内提醒</legend><label class="ex-field"><input v-model="form.enabled" type="checkbox"> 启用此类型政策</label><div class="ex-filters"><label>主值班人员 ID<input v-model.trim="form.primaryActorId" inputmode="numeric" autocomplete="off"></label><label>备值班人员 ID<input v-model.trim="form.backupActorId" inputmode="numeric" autocomplete="off"></label><label>未认领升级（分钟）<input v-model="form.unclaimedEscalationMinutes" inputmode="numeric" placeholder="未配置"></label><label>最低严重度<select v-model="form.severityThreshold"><option value="">未配置</option><option v-for="level in ['INFO','WARNING','CRITICAL']" :key="level" :value="level">{{ label(level) }}</option></select></label></div><p>主备须为不同且当前有处理权限的人员；未配置时不会自动通知全员。</p><h3>上海时间值班窗口</h3><p>开始时刻含、结束时刻不含；跨午夜拆为两天，结束允许 24:00，最多 14 个窗口。</p><div v-for="(window, index) in form.dutyWindows" :key="index" class="ex-filters"><label>星期<select v-model.number="window.weekday"><option v-for="day in 7" :key="day" :value="day">{{ ['周一','周二','周三','周四','周五','周六','周日'][day - 1] }}</option></select></label><label>开始<input v-model="window.start" placeholder="09:00" maxlength="5"></label><label>结束<input v-model="window.end" placeholder="18:00 或 24:00" maxlength="5"></label><button class="btn btn--secondary ex-button" type="button" :aria-label="`移除第 ${index + 1} 个值班窗口`" @click="form.dutyWindows.splice(index, 1)">移除窗口</button></div><button class="btn btn--secondary ex-button" type="button" :disabled="form.dutyWindows.length >= 14" @click="form.dutyWindows.push({weekday: 1, start: '', end: ''})">增加明确时段</button><h3>渠道</h3><label class="ex-field"><input v-model="form.channels" type="checkbox" value="IN_APP"> 站内提醒</label><p>企业微信、短信、电话：未配置，当前不可投递。{{ form.channels.some(channel => channel !== 'IN_APP') ? '原政策请求过外部渠道，其配置缺项将继续保留。' : '' }}</p></fieldset><div class="ex-actions"><button class="btn btn--primary ex-button ex-primary" type="submit" :disabled="busy || loading || !!pending || !!review || conflict || !available">核对保存摘要</button><button v-if="pending" class="btn btn--secondary ex-button" type="button" :disabled="busy || loading || !available" @click="submit(true)">读取后按原版本恢复保存</button></div></form>
  <section v-if="review" ref="reviewPanel" tabindex="-1" class="ex-card ex-review" aria-label="政策保存摘要"><h2>确认政策变更</h2><p>{{ label(type) }}{{ shopId ? ` · 原店 ${shopId}` : '' }} · 原版本 {{ review.body.expectedRevision }}</p><p>{{ review.body.enabled ? '启用' : '停用' }} · 主值班 {{ review.body.primaryActorId || '未配置' }} · 备值班 {{ review.body.backupActorId || '未配置' }} · 未认领 {{ review.body.unclaimedEscalationMinutes || '未配置' }} 分钟升级 · 最低 {{ label(review.body.severityThreshold) }}</p><p>值班窗口 {{ review.body.dutyWindows.length }} 个 · 站内 {{ review.body.channels.includes('IN_APP') ? '启用' : '关闭' }} · 外部渠道仍未配置</p><div class="ex-actions"><button class="btn btn--secondary ex-button" :disabled="busy" @click="review = null">取消，保留输入</button><button class="btn btn--primary ex-button ex-primary" :disabled="busy" @click="submit(false)">确认保存此政策</button></div></section></template>
</main></template>
