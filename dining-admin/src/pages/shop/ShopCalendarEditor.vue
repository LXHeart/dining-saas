<script setup>
import { computed, ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { api, API_BASE, captureIdentity, isCurrentIdentity, onIdentityChange } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { createCalendarJournal, emptyCalendar, canonicalCalendar, tradingText, calendarFailure } from '@/utils/shopCalendarIntent.js'
import { createShopJournal } from '@/utils/shopResourceIntent.js'

const props = defineProps({ target: { type: Object, default: null }, blocked: Boolean })
const emit = defineEmits(['busy', 'pending', 'saved', 'close'])
const perm = usePermissionStore()
const base = ref(null), draft = ref(null), reason = ref(''), at = ref(''), proof = ref(null), current = ref(null)
const loading = ref(false), busy = ref(false), error = ref(''), journalError = ref(''), pending = ref([]), saved = ref(null), currentError = ref('')
const weekdays = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
let alive = true, editorEpoch = 0, actionEpoch = 0, journal = null
const identityScope = () => ({ environment: new URL(API_BASE || '/', window.location.origin).href, tenantId: String(perm.user.merchantId), actorId: String(perm.user.id) })
const canWrite = computed(() => perm.can('account:manage') && !journalError.value)
const key = entry => `${entry.target}:${entry.body.requestId}`
const blocked = computed(() => !canWrite.value || props.blocked || busy.value || loading.value || pending.value.length > 0 || !base.value || base.value.configurationStatus === 'INVALID')
function candidate() {
  if (!base.value || !draft.value) throw new Error('请先明确配置七天营业规则')
  const value = { contractVersion: 1, expectedResourceVersion: base.value.resourceVersion, expectedCalendarVersion: base.value.calendarVersion, calendar: canonicalCalendar(draft.value) }
  if (at.value) { value.at = Date.parse(at.value + ':00+08:00'); if (!Number.isSafeInteger(value.at)) throw new Error('预览时间格式不正确') }
  return value
}
const draftKey = computed(() => { try { return JSON.stringify([props.target?.id, candidate(), reason.value.trim()]) } catch { return '' } })
const ready = computed(() => !blocked.value && proof.value?.valid === true && proof.value.key === draftKey.value && reason.value.trim().length > 0)
watch(busy, value => emit('busy', value))
watch(() => [pending.value.length, journalError.value], () => emit('pending', pending.value.length > 0 || !!journalError.value), { immediate: true })
function readJournal() {
  try { journal = createCalendarJournal(localStorage, identityScope()); const previous = new Map(pending.value.map(p => [key(p.entry), p])); pending.value = journal.all().map(entry => previous.get(key(entry)) || { entry, state: 'WAITING', message: '', rejection: null, result: null }); journalError.value = '' }
  catch (e) { journal = null; journalError.value = e.message || '无法可靠保存日历申请，暂不能提交' }
}
function ownAction() { const who = captureIdentity(), seq = ++actionEpoch; return () => alive && seq === actionEpoch && isCurrentIdentity(who) }
async function load() {
  const target = props.target?.id, who = captureIdentity(), seq = ++editorEpoch
  const live = () => alive && seq === editorEpoch && isCurrentIdentity(who) && props.target?.id === target
  base.value = null; draft.value = null; proof.value = null; current.value = null; currentError.value = ''; reason.value = ''; at.value = ''; error.value = ''
  if (!target) { loading.value = false; return }
  loading.value = true
  const values = await Promise.allSettled([api.shopCalendar.get(target), api.shopCalendar.trading(target)])
  if (!live()) return
  const [config, trading] = values
  if (config.status === 'fulfilled') {
    const v = config.value
    if (v?.contractVersion !== 1 || v.shopId !== target || !/^(0|[1-9]\d*)$/.test(v.resourceVersion) || !/^(0|[1-9]\d*)$/.test(v.calendarVersion) || !['ACTIVE', 'INVALID', 'UNCONFIGURED'].includes(v.configurationStatus) || !Array.isArray(v.issues) || !Array.isArray(v.legacyHours)) error.value = '门店日历返回内容不完整，请重新读取'
    else { try { if (v.configurationStatus === 'ACTIVE') draft.value = canonicalCalendar(v.calendar); else if (v.calendar !== null) throw new Error('日历状态不一致'); base.value = v } catch (e) { error.value = e.message; base.value = null } }
  } else error.value = calendarFailure(config.reason)
  if (trading.status === 'fulfilled') current.value = trading.value
  else currentError.value = '当前接单状态读取失败，请重新读取'
  loading.value = false
}
watch(() => props.target?.id, load)
function setMode(rule) { rule.slots = rule.mode === 'SLOTS' ? [{ start: '', end: '', endDayOffset: 0 }] : [] }
function addSlot(rule) { if (rule.slots.length < 8) rule.slots.push({ start: '', end: '', endDayOffset: 0 }) }
async function preview() {
  if (blocked.value) return
  const who = captureIdentity(), seq = editorEpoch, target = props.target.id, input = candidate(), mark = draftKey.value
  const live = () => alive && seq === editorEpoch && props.target?.id === target && isCurrentIdentity(who)
  busy.value = true; proof.value = null; error.value = ''
  try {
    const result = await api.shopCalendar.preview(target, input)
    if (!live() || mark !== draftKey.value) return
    if (result?.preview !== true || typeof result.valid !== 'boolean' || !Array.isArray(result.issues) || result.currentResourceVersion !== input.expectedResourceVersion || result.currentCalendarVersion !== input.expectedCalendarVersion || result.trading?.shopId !== target || result.trading.tradingContractVersion !== 1 || (result.valid && result.issues.length)) throw new Error('预览结果与当前草稿不匹配，请重新预览')
    proof.value = { ...result, key: mark }
  } catch (e) { if (live()) error.value = calendarFailure(e) }
  finally { if (live()) busy.value = false }
}
async function finish(item, receipt, live, viewEpoch) {
  if (!live()) return
  journal.complete(item.entry, receipt); pending.value = pending.value.filter(p => key(p.entry) !== key(item.entry)); saved.value = receipt
  emit('saved', receipt)
  if (props.target?.id === item.entry.target && viewEpoch === editorEpoch) await load()
}
async function query(item) {
  if (busy.value || !journal) return
  const live = ownAction(), viewEpoch = editorEpoch; busy.value = true; item.state = 'CHECKING'; item.message = ''
  try {
    await journal.verify(item.entry); if (!live()) return
    const result = await api.shopCalendar.result(item.entry.target, item.entry.body.requestId)
    if (!live()) return
    if (result?.requestId !== item.entry.body.requestId || !['SUCCEEDED', 'NOT_FOUND'].includes(result.state) || (result.state === 'NOT_FOUND' && result.receipt !== null)) throw new Error('原申请查询结果不完整')
    item.result = result
    if (result.state === 'SUCCEEDED') await finish(item, result.receipt, live, viewEpoch)
    else { item.state = 'NOT_FOUND'; item.message = '暂未查到成功回执，原请求仍可能正在处理。继续申请时会保留原内容和原版本。' }
  } catch (e) { if (live()) { item.state = 'UNKNOWN'; item.message = calendarFailure(e) } }
  finally { if (live()) busy.value = false }
}
async function send(item) {
  if (busy.value || !canWrite.value || !journal) return
  const live = ownAction(), viewEpoch = editorEpoch; busy.value = true; item.state = 'SENDING'; item.message = ''; item.result = null; item.rejection = null
  try { await journal.verify(item.entry); if (!live()) return; const receipt = await api.shopCalendar.save(item.entry); if (live()) await finish(item, receipt, live, viewEpoch) }
  catch (e) { if (live()) { item.state = 'UNKNOWN'; item.message = calendarFailure(e); item.rejection = [1000, 1001, 3011, 3013, 3014].includes(e.code) ? e.code : null } }
  finally { if (live()) busy.value = false }
}
async function submit() {
  if (!ready.value || !journal) return
  const who = captureIdentity(), viewEpoch = editorEpoch, target = props.target.id, mark = draftKey.value
  const live = () => alive && isCurrentIdentity(who) && viewEpoch === editorEpoch && props.target?.id === target
  error.value = ''; busy.value = true
  try {
    if (createShopJournal(localStorage, identityScope()).all().some(e => e.target === target)) throw new Error('请先核对本店原资料或营业时段申请')
    const input = candidate(); delete input.at
    const entry = await journal.save(target, { ...input, requestId: crypto.randomUUID(), reason: reason.value.trim() })
    if (!live()) return
    readJournal(); busy.value = false
    if (mark !== draftKey.value) { error.value = '草稿已变化，原申请已保留，请先核对原内容'; return }
    const item = pending.value.find(p => key(p.entry) === key(entry)); if (!item) throw new Error('原申请保存后无法读取，未发送')
    await send(item)
  } catch (e) { if (live()) error.value = calendarFailure(e) }
  finally { if (live()) busy.value = false }
}
async function discard(item) {
  if (busy.value || !journal) return
  try { journal.discardRejected(item.entry, item.rejection, item.result); pending.value = pending.value.filter(p => key(p.entry) !== key(item.entry)); proof.value = null; error.value = '原未受理申请已结束，请重新读取最新版本后填写。'; base.value = null }
  catch (e) { item.message = calendarFailure(e) }
}
function storageChanged(event) { if (event.key === null || event.key?.startsWith('shop-calendar:v1:') || event.key?.startsWith('shop-resource:v2:')) { proof.value = null; readJournal() } }
const unsubscribe = onIdentityChange(() => { editorEpoch++; actionEpoch++; journal = null; base.value = null; draft.value = null; current.value = null; proof.value = null; pending.value = []; reason.value = ''; at.value = ''; saved.value = null; error.value = ''; currentError.value = ''; busy.value = false; loading.value = false; journalError.value = '身份已变化，请重新进入门店管理页；原日历申请已保留' })
onMounted(async () => { readJournal(); window.addEventListener('storage', storageChanged); await load(); for (const item of [...pending.value]) { if (!alive || !journal) break; await query(item) } })
onBeforeUnmount(() => { alive = false; editorEpoch++; actionEpoch++; unsubscribe(); window.removeEventListener('storage', storageChanged); emit('busy', false); emit('pending', false) })
</script>

<template>
  <div class="calendar-area">
    <p v-if="journalError" class="warning" role="alert">{{ journalError }}</p>
    <section v-for="item in pending" :key="key(item.entry)" class="recovery" aria-live="polite">
      <h2>核对原营业日历申请 · 门店 #{{ item.entry.target }}</h2><p>申请 {{ item.entry.body.requestId }} · 原资料版本 {{ item.entry.body.expectedResourceVersion }} / 日历版本 {{ item.entry.body.expectedCalendarVersion }}</p><p>{{ item.message || '原申请已保留，请先查询结果。' }}</p>
      <div class="actions"><button class="btn btn--secondary" :disabled="busy" @click="query(item)">查询原申请</button><button v-if="item.state === 'NOT_FOUND' && !item.rejection" class="btn btn--primary" :disabled="busy || !canWrite" @click="send(item)">按原内容继续申请</button><button v-if="item.state === 'NOT_FOUND' && item.rejection" class="btn btn--secondary" :disabled="busy" @click="discard(item)">结束未受理申请，重新填写</button></div>
    </section>
    <p v-if="saved" class="success" role="status">门店 #{{ saved.shopId }} 的原日历申请已保存（该次版本 {{ saved.calendarVersion }}）。当前接单状态以下方最新读取为准。</p>
    <section v-if="target" class="calendar-editor" :aria-busy="loading || busy">
      <header><div><h2>营业日历 · {{ target.name }}</h2><p>门店 #{{ target.id }} · 中国标准时间（上海）</p></div><button class="btn btn--secondary" :disabled="busy" @click="emit('close')">关闭日历</button></header>
      <div class="current"><strong>{{ currentError || tradingText(current, target.id) }}</strong><span v-if="base">资料版本 {{ base.resourceVersion }} · 日历版本 {{ base.calendarVersion }} · {{ { ACTIVE: '已配置', UNCONFIGURED: '待配置', INVALID: '记录待核对' }[base.configurationStatus] }}</span><button class="btn btn--secondary" :disabled="busy || loading" @click="load">重新读取当前日历</button></div>
      <p v-if="loading" role="status">正在读取门店日历…</p><p v-if="error" class="error" role="alert">{{ error }}</p>
      <p class="hint">日期例外替换当日开始的排班，前一天跨夜时段仍可延续。需要立即停止新单，请在门店资料中暂停接单。恢复人工接单仍须处于营业时段。</p>
      <p v-if="props.blocked" class="warning">请先核对原门店资料申请，再提交日历修改。</p>
      <p v-if="base?.configurationStatus === 'INVALID'" class="warning">原日历记录需要核对，暂不能覆盖。请联系负责人处理后重新读取。</p>
      <button v-if="base?.configurationStatus === 'UNCONFIGURED' && !draft" class="btn btn--secondary initialize" :disabled="blocked" @click="draft = emptyCalendar()">开始配置七天规则（先设为休业）</button>
      <form v-if="draft" @submit.prevent="submit">
        <fieldset :disabled="blocked">
          <h3>每周营业安排</h3>
          <div v-for="rule in draft.weekly" :key="rule.dayOfWeek" class="day-rule">
            <div class="rule-head"><strong>{{ weekdays[rule.dayOfWeek - 1] }}</strong><label>营业安排<select v-model="rule.mode" @change="setMode(rule)"><option value="CLOSED">休业</option><option value="ALL_DAY">全天营业</option><option value="SLOTS">指定时段</option></select></label></div>
            <div v-for="(slot, i) in rule.slots" :key="i" class="slot"><label>开始<input v-model="slot.start" type="time" required /></label><label>结束<input v-model="slot.end" type="time" required /></label><label>结束日期<select v-model.number="slot.endDayOffset"><option :value="0">当日</option><option :value="1">次日</option></select></label><button type="button" class="btn btn--secondary" :aria-label="`移除${weekdays[rule.dayOfWeek - 1]}第${i + 1}段`" @click="rule.slots.splice(i, 1)">移除此段</button></div>
            <button v-if="rule.mode === 'SLOTS'" class="btn btn--secondary" type="button" :disabled="rule.slots.length >= 8" @click="addSlot(rule)">添加时段</button>
          </div>
          <h3>指定日期例外</h3><p class="hint">没有例外的日期使用每周安排；删除例外后恢复当天的星期规则。</p>
          <div v-for="(rule, index) in draft.exceptions" :key="index" class="day-rule">
            <div class="rule-head"><label>例外日期<input v-model="rule.date" type="date" min="1000-01-01" max="9999-12-31" required /></label><label>营业安排<select v-model="rule.mode" @change="setMode(rule)"><option value="CLOSED">休业</option><option value="ALL_DAY">全天营业</option><option value="SLOTS">指定时段</option></select></label><button type="button" class="btn btn--secondary" @click="draft.exceptions.splice(index, 1)">移除此日期</button></div>
            <div v-for="(slot, i) in rule.slots" :key="i" class="slot"><label>开始<input v-model="slot.start" type="time" required /></label><label>结束<input v-model="slot.end" type="time" required /></label><label>结束日期<select v-model.number="slot.endDayOffset"><option :value="0">当日</option><option :value="1">次日</option></select></label><button type="button" class="btn btn--secondary" @click="rule.slots.splice(i, 1)">移除此段</button></div>
            <button v-if="rule.mode === 'SLOTS'" type="button" class="btn btn--secondary" :disabled="rule.slots.length >= 8" @click="addSlot(rule)">添加时段</button>
          </div>
          <button type="button" class="btn btn--secondary" :disabled="draft.exceptions.length >= 366" @click="draft.exceptions.push({ date: '', mode: 'CLOSED', slots: [] })">添加日期例外</button>
          <div class="preview-fields"><label>本次变更原因<textarea v-model="reason" required maxlength="500" rows="2" /></label><label>预览时刻（上海时间，可留空使用当前时间）<input v-model="at" type="datetime-local" min="1000-01-01T00:00" max="9999-12-31T23:59" /></label></div>
          <p class="hint">预览只核对候选日历；保存后仍由门店启停、服务资格和实际时段共同决定能否接新单。</p>
          <div class="actions footer"><button type="button" class="btn btn--secondary" :disabled="!draftKey" @click="preview">预览营业安排</button><button type="submit" class="btn btn--primary" :disabled="!ready">保存营业日历</button></div>
        </fieldset>
        <section v-if="proof && proof.key === draftKey" class="preview-result" aria-live="polite"><h3>{{ at ? '指定时刻预览' : '当前时刻预览' }}（尚未保存）</h3><p>{{ proof.valid ? (proof.trading.canAcceptNewOrder ? '此预览时刻符合接单条件' : tradingText(proof.trading, target.id)) : '请修正以下日历规则' }}</p><ul v-if="proof.issues.length"><li v-for="(issue, i) in proof.issues" :key="i">{{ issue.path }} · {{ issue.code }}</li></ul></section>
        <p v-else-if="!blocked" class="hint">请先预览当前草稿；修改规则、原因或预览时刻后需要重新预览。</p>
      </form>
      <details v-if="base?.legacyHours.length" class="legacy"><summary>查看旧版营业时段参考</summary><p class="hint">以下历史资料不会自动生成新日历，也不代表今天的营业安排。</p><p v-for="hour in base.legacyHours" :key="hour.id">{{ [...weekdays, '工作日', '周末'][hour.dayType - 1] || '日期待核对' }} · {{ hour.openTime }} — {{ hour.closeTime }}</p></details>
    </section>
  </div>
</template>

<style scoped>
.calendar-area{min-width:0}.calendar-editor{margin:20px 0;padding:20px;border:1px solid var(--border);border-radius:12px;background:var(--card-bg)}header,.rule-head,.actions,.current{display:flex;align-items:center;gap:12px;flex-wrap:wrap}header{justify-content:space-between}h2{font-size:16px;line-height:24px;margin:0;overflow-wrap:anywhere}h3{font-size:14px;line-height:22px;margin:24px 0 12px}p,.hint{font-size:13px;line-height:21px}.hint,header p{color:var(--n-700)}header p{margin:5px 0}.current{margin:20px 0;padding:14px;background:var(--brand-50);border-radius:8px;font-size:14px;line-height:22px}.current span{font-size:13px;color:var(--n-700)}.current>.btn{margin-left:auto}.day-rule{padding:16px 0;border-bottom:1px solid var(--border)}.rule-head>strong{min-width:40px}.rule-head label{min-width:150px}.slot{display:grid;grid-template-columns:1fr 1fr 1fr auto;gap:10px;align-items:end;margin:14px 0}.preview-fields{display:grid;grid-template-columns:1fr 1fr;gap:16px;margin-top:24px}label{display:flex;flex-direction:column;gap:7px;font-size:13px;color:var(--n-700);min-width:0}input,select,textarea{font:inherit;background:var(--card-bg);color:var(--n-900);width:100%;min-width:0;min-height:42px;padding:10px;border:1px solid var(--border);border-radius:8px;box-sizing:border-box}input:focus,select:focus,textarea:focus{outline:2px solid var(--brand-600);outline-offset:2px}fieldset{border:0;padding:0;margin:0;min-width:0}fieldset:disabled{opacity:.7}.btn{display:inline-flex;justify-content:center;align-items:center;min-height:42px;padding:9px 17px;border:1px solid var(--border);border-radius:999px;font-size:14px;line-height:22px;font-weight:500;cursor:pointer;white-space:normal}.btn--secondary{background:var(--card-bg);color:var(--n-800)}.btn--primary{background:var(--brand-600);border-color:var(--brand-600);color:white}.btn:disabled{opacity:.55;cursor:not-allowed}.btn:focus-visible{outline:2px solid var(--brand-600);outline-offset:2px}.footer{margin-top:20px}.initialize{margin-top:16px}.recovery,.warning{padding:16px;background:#FFF4E0;border:1px solid #E9D0A4;border-radius:12px;overflow-wrap:anywhere}.recovery{margin:16px 0}.success{padding:16px;background:#E8F6EE;color:#0B7440;border-radius:12px;overflow-wrap:anywhere}.error{color:#A8231B}.preview-result{padding:1px 16px 16px;background:var(--brand-50);border-radius:8px;margin-top:20px;font-size:14px;line-height:22px;overflow-wrap:anywhere}.legacy{margin-top:24px;font-size:13px;line-height:22px}.legacy summary{padding:10px 0;cursor:pointer}
@media(max-width:700px){.calendar-editor{padding:16px}.slot{grid-template-columns:1fr 1fr}.slot>.btn{align-self:end}.rule-head{align-items:flex-start}.rule-head label{flex:1}.preview-fields{grid-template-columns:1fr}.btn{min-height:48px}.current{align-items:flex-start}.current>.btn{margin-left:0}.current span{width:100%}.footer{align-items:stretch;flex-direction:column}}
</style>
