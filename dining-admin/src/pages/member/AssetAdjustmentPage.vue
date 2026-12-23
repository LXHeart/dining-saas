<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router'
import { UiButton, UiCard } from '@/components/ui/index.js'
import { api, getToken } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { operationKey } from '@/utils/fundsOperation.js'
import { assetValue } from '@/utils/memberAsset.js'
import { ADJUSTABLE, cloneAdjustment, emptyAdjustment, adjustmentContent, formFromAdjustment, adjustmentDetail, adjustmentStatus, adjustmentGap, verifiedAdjustmentPreview, adjustmentNoWriteRejection, adjustmentExceptionReturn } from '@/utils/assetAdjustment.js'

const route = useRoute(), router = useRouter(), perm = usePermissionStore(), shops = useShopContextStore()
const no = computed(() => route.params.no ? String(route.params.no) : null), memberId = computed(() => String(route.params.id || detail.value?.memberId || ''))
const form = ref(emptyAdjustment()), detail = ref(null), policy = ref(null), preview = ref(null), confirmed = ref(false)
const ready = ref(false), loading = ref(false), busy = ref(false), previewBusy = ref(false), error = ref(''), notice = ref(''), pending = ref(null), lastResult = ref(null), actionReason = ref('')
const viewAllowed = computed(() => perm.can('member:asset:view') && perm.shopScope?.mode === 'ALL')
const actor = () => String(perm.user?.id || '')
const permittedMoney = kind => kind === 'POINT' || perm.can('stored:refund')
const applicant = computed(() => viewAllowed.value && perm.can('member:asset:adjust') && permittedMoney(no.value ? detail.value?.kind : form.value.kind))
const policyApplicant = computed(() => applicant.value && policy.value?.enabled && policy.value.applicants?.includes(actor()))
const owner = computed(() => detail.value?.applicantId === actor())
const reviewer = computed(() => viewAllowed.value && perm.can('member:asset:review') && detail.value && permittedMoney(detail.value.kind) && !owner.value && policy.value?.reviewers?.includes(actor()))
const editMode = computed(() => !no.value || detail.value?.status === 'RECHECK_REQUIRED' && owner.value)
const canCancel = computed(() => viewAllowed.value && perm.can('member:asset:adjust') && permittedMoney(detail.value?.kind) && owner.value && ['PENDING_REVIEW', 'RECHECK_REQUIRED'].includes(detail.value?.status))
const canReview = computed(() => reviewer.value && policy.value?.enabled && detail.value?.status === 'PENDING_REVIEW')
const canResume = computed(() => viewAllowed.value && perm.can('member:asset:review') && detail.value && permittedMoney(detail.value.kind) && (policy.value?.reviewers?.includes(actor()) || detail.value.reviewerId === actor()) && ['EXECUTING', 'FAILED'].includes(detail.value.status) && detail.value.reviewerId)
const canRetry = computed(() => {
  if (!pending.value || pending.value.rejection || !viewAllowed.value) return false
  const action = pending.value.action, kind = no.value ? detail.value?.kind : pending.value.body.kind
  if (no.value && pending.value.body.kind && pending.value.body.kind !== kind) return false
  return permittedMoney(kind) && (['create', 'cancel', 'revise'].includes(action) ? perm.can('member:asset:adjust') : perm.can('member:asset:review'))
})
const identity = () => `${perm.user?.merchantId || ''}:${actor()}`
const authorization = () => JSON.stringify([perm.shopScope, ...['member:asset:view', 'member:asset:adjust', 'member:asset:review', 'stored:refund', 'exception:view'].map(code => perm.can(code))])
const key = () => `asset-adjustment:v1:${identity()}:${no.value ? `application:${no.value}` : `member:${route.params.id}:new`}`
let generation = 0, disposed = false, hydration = false, editRevision = 0, previewSequence = 0
const exceptionOrigin = { identity: identity(), no: no.value, value: route.query.exceptionReturn }
const exceptionInvalidated = ref(false)
const exceptionBack = computed(() => !exceptionInvalidated.value && exceptionOrigin.identity === identity() && exceptionOrigin.no === no.value && exceptionOrigin.value === route.query.exceptionReturn && perm.can('exception:view') ? adjustmentExceptionReturn(route.query.exceptionReturn) : null)
const returning = ref(false)
watch(() => `${identity()}:${no.value}:${route.query.exceptionReturn}`, () => { exceptionInvalidated.value = true }, { flush: 'sync' })
const capture = () => ({ generation, token: getToken(), identity: identity(), authorization: authorization(), route: no.value || String(route.params.id), shop: JSON.stringify(shops.selection) })
const current = state => !disposed && state.generation === generation && state.token === getToken() && state.identity === identity() && state.authorization === authorization() && state.route === (no.value || String(route.params.id)) && state.shop === JSON.stringify(shops.selection)
function persist(next = pending.value) {
  const value = JSON.stringify({ version: 1, form: form.value, editRevision, pending: next, actionReason: actionReason.value })
  sessionStorage.setItem(key(), value)
  if (sessionStorage.getItem(key()) !== value) throw Error('恢复记录未保存')
}
function saveDraft() {
  if (!ready.value) return
  try { persist(); notice.value = '当前账号草稿和原操作已保存' } catch { error.value = '草稿保存失败，请勿离页或发起操作' }
}
watch([form, actionReason], () => {
  if (hydration || !ready.value) return
  ++editRevision; ++previewSequence; preview.value = null; confirmed.value = false
  try { persist() } catch { error.value = '草稿保存失败，请勿离页或发起操作' }
}, { deep: true, flush: 'sync' })
function canLeave() { if (!ready.value) return true; try { persist(); return true } catch { error.value = '草稿保存失败，请先处理后再离开'; return false } }
onBeforeRouteLeave(canLeave)
function failure(value) {
  if ([2001, 2002, 2003, 2004].includes(value.code)) { ready.value = false; detail.value = null; preview.value = null; error.value = '当前授权已变化，原请求保留；恢复权限后查询原请求'; return }
  error.value = value.code === 404 ? '暂未查到原请求，不能认定未受理；请保留原编号查询或按原内容重试' : value.code === 4090 ? '页面上下文已变化，原请求保留，请查询原记录' : value.message || '连接中断，结果未知，请查询原请求'
}
async function load() {
  const state = capture(); loading.value = true; ready.value = false; error.value = ''; notice.value = ''; preview.value = null; confirmed.value = false
  try {
    if (!viewAllowed.value) throw Error('需要全商户范围及会员资产查看权限')
    const saved = JSON.parse(sessionStorage.getItem(key()) || 'null')
    if (saved && (saved.version !== 1 || !saved.form || !Number.isSafeInteger(saved.editRevision) || saved.pending && (!saved.pending.body || !['create','review','cancel','revise','resume'].includes(saved.pending.action)))) throw Error('原草稿记录不可读，原记录已保留，请核对')
    if (saved?.pending && (no.value ? saved.pending.no !== no.value || saved.pending.action === 'create' : saved.pending.action !== 'create' || saved.pending.memberId !== String(route.params.id))) throw Error('原请求与当前对象不一致，记录已保留，请核对')
    const [currentPolicy, value] = await Promise.all([api.account.assetPolicy(), no.value ? api.account.assetAdjustment(no.value) : Promise.resolve(null)])
    if (!current(state)) return
    if (!currentPolicy || !Array.isArray(currentPolicy.applicants) || !Array.isArray(currentPolicy.reviewers)) throw Error('政策未完整加载')
    const result = value ? adjustmentDetail(value, null, no.value) : null
    hydration = true; policy.value = currentPolicy; detail.value = result; form.value = saved?.form || (result ? formFromAdjustment(result) : emptyAdjustment())
    editRevision = saved?.editRevision || 0; pending.value = saved?.pending || null; actionReason.value = saved?.actionReason || ''; hydration = false; ready.value = true
    if (pending.value) notice.value = '已恢复原操作，请先查询原请求；不会自动重新提交'
  } catch (value) { if (current(state)) failure(value) } finally { hydration = false; if (current(state)) loading.value = false }
}
async function previewDraft() {
  if (!ready.value || !applicant.value || !editMode.value || pending.value || previewBusy.value || busy.value) return
  let content; try { content = adjustmentContent(form.value) } catch (value) { error.value = value.message; return }
  if (no.value && (content.kind !== detail.value.kind || content.relatedBizNo !== detail.value.relatedBizNo)) { error.value = '重新核对时不能改变资产类型或关联业务号'; return }
  const state = capture(), revision = editRevision, sequence = ++previewSequence; previewBusy.value = true; error.value = ''; preview.value = null; confirmed.value = false
  try {
    const value = await api.account.assetAdjustmentPreview(memberId.value, content)
    if (!current(state) || revision !== editRevision || sequence !== previewSequence) return
    if (!value || String(value.memberId) !== memberId.value || !/^[a-f0-9]{64}$/.test(value.snapshotToken) || !Number.isSafeInteger(value.policyRevision) || typeof value.eligibility?.eligible !== 'boolean' || !Array.isArray(value.eligibility.reasons)) throw Error('预览快照不可用，请重新读取')
    if (value.eligibility.eligible && !verifiedAdjustmentPreview(value, content)) value.eligibility = { eligible: false, reasons: [...value.eligibility.reasons, '预览余额、冻结值或账户状态不能完整核对，请重新读取'] }
    preview.value = { ...value, content, editRevision: revision }
  } catch (value) { if (current(state) && sequence === previewSequence) failure(value) } finally { if (current(state)) previewBusy.value = false }
}
async function submit() {
  if (!ready.value || busy.value || pending.value || !policyApplicant.value || !confirmed.value || !preview.value?.eligibility.eligible || preview.value.editRevision !== editRevision || !editMode.value) return
  const body = { ...cloneAdjustment(preview.value.content), snapshotToken: preview.value.snapshotToken, policyRevision: preview.value.policyRevision, confirm: true }
  const action = no.value ? 'revise' : 'create'
  if (no.value) body.expectedVersion = detail.value.version; else body.requestId = operationKey('asset')
  const intent = { action, no: no.value, memberId: memberId.value, body, editRevision }
  try { persist(intent); pending.value = intent } catch { error.value = '原请求保存失败，尚未提交，请勿离页'; return }
  return run(false)
}
async function act(action, decision) {
  if (!ready.value || busy.value || pending.value || !(action === 'review' ? canReview.value : action === 'cancel' ? canCancel.value : action === 'resume' && canResume.value)) return
  if (action === 'review' && !['APPROVE', 'REJECT'].includes(decision)) return
  const reason = actionReason.value.trim()
  if (reason.length > 500 || action === 'review' && !reason) { error.value = '复核必须填写1–500字意见'; return }
  const body = { expectedVersion: detail.value.version, reason }
  if (action === 'review') { body.requestId = operationKey('asset-review'); body.decision = decision }
  const intent = { action, no: no.value, memberId: memberId.value, body, editRevision }
  try { persist(intent); pending.value = intent } catch { error.value = '原操作保存失败，尚未发送'; return }
  return run(false)
}
async function run(queryOnly = true) {
  if (!ready.value || !pending.value || busy.value || !viewAllowed.value) return
  if (!queryOnly && !canRetry.value || queryOnly && pending.value.action === 'create' && !perm.can('member:asset:adjust')) { error.value = '当前账号缺少原操作对应权限，请先核对权限'; return }
  const state = capture(), intent = cloneAdjustment(pending.value); busy.value = true; error.value = ''
  try {
    let result
    if (queryOnly) result = intent.action === 'create' ? await api.account.assetAdjustmentRequest(intent.body.requestId) : await api.account.assetAdjustment(intent.no)
    else result = intent.action === 'create' ? await api.account.createAssetAdjustment(intent.memberId, intent.body) : await api.account.assetAdjustmentAction(intent.no, intent.action, intent.body)
    if (!current(state)) return
    return await acceptResult(result, intent, queryOnly)
  } catch (value) {
    if (current(state)) {
      if (!queryOnly && ['create','revise'].includes(intent.action) && adjustmentNoWriteRejection(value)) {
        if (intent.action === 'revise') {
          const rejected = { ...intent, rejection: { code: value.code, message: value.message, identity: identity() } }
          try { persist(rejected); pending.value = rejected; preview.value = null; confirmed.value = false }
          catch { error.value = '拒绝结果留档失败，原请求仍保留'; return }
          try {
            const original = await api.account.assetAdjustment(intent.no)
            if (current(state)) await acceptResult(original, rejected, true)
          } catch (readFailure) { if (current(state)) failure(readFailure) }
          return
        }
        try {
          archiveRejection(intent, value.message)
          persist(null); pending.value = null; preview.value = null; confirmed.value = false
        } catch { error.value = '拒绝结果留档失败，原请求仍保留'; return }
      }
      failure(value)
    }
  } finally { if (current(state)) busy.value = false }
}
function archiveRejection(intent, message) {
  const name = `${key()}:rejected:${intent.body.requestId || `${intent.action}-v${intent.body.expectedVersion}`}`
  const value = JSON.stringify({ ...intent, rejection: message })
  try {
    sessionStorage.setItem(name, value)
    if (sessionStorage.getItem(name) !== value) throw Error('未保存')
  } catch { throw Error('拒绝结果留档失败，原请求仍保留') }
}
async function acceptResult(value, intent, queryOnly) {
    const result = adjustmentDetail(value, intent.memberId, intent.no)
    const requestId = intent.body.requestId || `${intent.action}-v${intent.body.expectedVersion}`
    const observed = result.events.some(event => event.requestId === requestId && event.actorId === actor() && event.action === (intent.action === 'create' ? 'SUBMIT' : intent.action.toUpperCase()))
    if (!queryOnly && !observed || queryOnly && intent.action === 'create' && !observed) throw Error('原动作缺少匹配记录，请继续查询原申请')
    const rejectedRevision = queryOnly && !observed && intent.action === 'revise' && adjustmentNoWriteRejection(intent.rejection)
      && intent.rejection.identity === identity() && result.version === intent.body.expectedVersion && result.status === 'RECHECK_REQUIRED'
      && result.applicantId === actor() && result.kind === intent.body.kind && result.relatedBizNo === intent.body.relatedBizNo
    if (queryOnly && !observed && result.version <= intent.body.expectedVersion && !rejectedRevision) { detail.value = result; notice.value = '当前未看到原动作结果，请保留原内容继续核对'; return }
    if (intent.action === 'create' && (result.kind !== intent.body.kind || result.delta !== intent.body.delta || result.relatedBizNo !== intent.body.relatedBizNo)) throw Error('原申请结果与提交内容不一致，请核对')
    if (rejectedRevision) archiveRejection(intent, intent.rejection.message)
    persist(null); pending.value = null; lastResult.value = result
    if (no.value) detail.value = result
    preview.value = null; confirmed.value = false
    notice.value = rejectedRevision ? `原修订已明确拒绝且原申请版本和事件已核对：${intent.rejection.message}。可重新预览、修订或取消原申请。`
      : observed ? `原操作已有记录：${adjustmentStatus(result)}` : '申请已由其他操作推进，以当前详情为准；原动作未确认执行'
    if (intent.action === 'create' && editRevision === intent.editRevision) {
      await router.replace({ path: `/member/asset-adjustments/${encodeURIComponent(result.applicationNo)}`, query: route.query })
    }
}
async function refreshDetail() {
  if (busy.value || loading.value || !no.value) return
  if (pending.value) return run(true)
  const state = capture(); loading.value = true; error.value = ''
  try { const value = adjustmentDetail(await api.account.assetAdjustment(no.value), memberId.value, no.value); if (current(state)) detail.value = value }
  catch (value) { if (current(state)) failure(value) } finally { if (current(state)) loading.value = false }
}
async function backToList() {
  if (!canLeave()) return
  if (exceptionBack.value) {
    if (returning.value) return
    const state = capture(), target = exceptionBack.value
    returning.value = true; error.value = ''
    try {
      const value = await api.exceptions.detail(target.caseNo)
      if (!current(state) || exceptionBack.value?.path !== target.path) return
      if (value?.caseNo !== target.caseNo || value.source?.sourceType !== 'ASSET_ADJUSTMENT' || value.source.businessNo !== no.value
        || value.source.merchantId !== String(perm.user?.merchantId) || value.source.caseNo !== target.caseNo) throw Error('原工单与当前申请关联未核对，请重新读取原工单')
      return router.push(target.path)
    } catch (value) { if (current(state)) error.value = value.message || '原工单读取失败，请重试返回' }
    finally { if (current(state)) returning.value = false }
    return
  }
  if (typeof route.query.assetMember === 'string' && /^[1-9]\d*$/.test(route.query.assetMember)) return router.push({ path: `/member/${route.query.assetMember}/assets`, query: { listPage: route.query.assetListPage || '1', listKeyword: route.query.assetListKeyword || '' } })
  let query = {}; try { const value = JSON.parse(route.query.list || '{}'); for (const key of ['status','kind','memberId','page']) if (typeof value[key] === 'string') query[key] = value[key] } catch {}
  return router.push({ path: '/member/asset-adjustments', query })
}
function contextChanged() { ++generation; ++previewSequence; detail.value = null; preview.value = null; pending.value = null; lastResult.value = null; busy.value = false; previewBusy.value = false; returning.value = false; return load() }
watch(() => `${identity()}:${no.value || route.params.id}:${authorization()}:${JSON.stringify(shops.selection)}`, contextChanged)
onMounted(load); onBeforeUnmount(() => { disposed = true; ++generation; ++previewSequence })
</script>

<template>
  <div class="adjust">
    <div class="adjust__bar"><UiButton variant="ghost" :disabled="returning" @click="backToList">{{ exceptionBack ? '返回异常工单' : route.query.assetMember ? '返回资产流水' : '返回调整申请' }}</UiButton><h2>{{ no ? '调整申请详情' : '新资产调整申请' }}</h2><UiButton variant="secondary" @click="router.push('/member/asset-adjustment-policy')">查看政策</UiButton></div>
    <p>申请人与复核人须为两个不同的当前账号。每份申请只调整一种资产，批准后由系统执行。</p>
    <p v-if="loading" role="status">正在读取当前政策和申请…</p><p v-if="error" role="alert">{{ error }} <UiButton v-if="!ready" variant="secondary" :disabled="loading" @click="load">重新读取</UiButton></p><p v-if="notice" role="status">{{ notice }}</p>
    <UiCard v-if="pending"><h3>原操作待核对</h3><p>{{ pending.action }} · {{ pending.no || pending.body.requestId }} · 会员 #{{ pending.memberId }}</p><p>保留原申请编号与原内容；结果未知不能新建申请冒充恢复。</p><div class="adjust__bar"><UiButton :disabled="busy || !ready" @click="run(true)">查询原请求</UiButton><UiButton variant="secondary" :disabled="busy || !ready || !canRetry" @click="run(false)">按原内容重试</UiButton></div></UiCard>
    <UiCard v-if="detail && ready"><h3>{{ detail.applicationNo }}</h3><p class="adjust__status">{{ adjustmentStatus(detail) }}</p><p>会员 #{{ detail.memberId }} · {{ assetValue(detail.delta, detail.kind, true) }} · 修订 {{ detail.revision }} / 版本 {{ detail.version }}</p>
      <dl class="adjust__details"><dt>申请人</dt><dd>#{{ detail.applicantId }}</dd><dt>复核人</dt><dd>{{ detail.reviewerId ? '#' + detail.reviewerId : '尚未复核' }}</dd><dt>业务来源</dt><dd>{{ detail.relatedBizNo }}</dd><dt>原因</dt><dd>{{ detail.reason }}</dd><dt>执行前 / 后</dt><dd>{{ assetValue(detail.before, detail.kind) }} → {{ assetValue(detail.after, detail.kind) }}</dd><dt>流水</dt><dd>{{ detail.flowId || '尚无成功流水' }}</dd></dl>
      <p v-if="detail.errorMessage">{{ detail.errorMessage.split(',').map(adjustmentGap).join('；') }}</p>
      <ul v-if="detail.evidenceRefs?.length"><li v-for="(item,index) in detail.evidenceRefs" :key="index">{{ item }}</li></ul>
      <UiButton variant="secondary" :disabled="busy || loading" @click="refreshDetail">查询原申请最新结果</UiButton>
      <template v-if="canReview || canCancel || canResume"><label class="adjust__field">操作意见<textarea v-model="actionReason" maxlength="500" rows="3" /></label><div class="adjust__bar">
        <UiButton v-if="canReview" :disabled="busy || !!pending || !actionReason.trim()" @click="act('review', 'APPROVE')">批准本版并由系统执行</UiButton><UiButton v-if="canReview" variant="danger-text" :disabled="busy || !!pending || !actionReason.trim()" @click="act('review', 'REJECT')">拒绝申请</UiButton>
        <UiButton v-if="canCancel" variant="danger-text" :disabled="busy || !!pending" @click="act('cancel')">取消原申请</UiButton><UiButton v-if="canResume" :disabled="busy || !!pending" @click="act('resume')">沿原申请恢复执行</UiButton>
      </div></template>
      <p v-if="owner && detail.status === 'PENDING_REVIEW'">等待另一位有权账号复核；申请人不能自批。</p>
      <h3>操作记录</h3><ol><li v-for="(event,index) in detail.events" :key="index"><strong>{{ event.action }}</strong> · 账号 #{{ event.actorId }} · 修订 {{ event.applicationRevision }}<p>{{ event.beforeStatus || '新申请' }} → {{ event.afterStatus }} · {{ event.createdAt }}</p></li></ol>
    </UiCard>
    <UiCard v-if="ready && editMode"><h3>{{ no ? '重新核对原申请' : '会员 #' + memberId + ' · 新调整' }}</h3><p v-if="!policyApplicant" role="alert">当前政策未启用或当前账号不在有权申请人员中，请检查政策、范围和权限。</p>
      <ul v-if="policy?.gaps?.length"><li v-for="gap in policy.gaps" :key="gap">{{ adjustmentGap(gap) }}</li></ul>
      <form @submit.prevent="previewDraft" class="adjust__form">
        <label class="adjust__field">资产<select v-model="form.kind" :disabled="!!no"><option v-for="(label,key) in ADJUSTABLE" :key="key" :value="key">{{ label }}</option></select></label>
        <label class="adjust__field">方向<select v-model="form.direction"><option value="increase">增加</option><option value="decrease">扣减</option></select></label>
        <label class="adjust__field">{{ form.kind === 'POINT' ? '积分数量（整数）' : '金额（元，最多两位小数）' }}<input v-model="form.amount" inputmode="decimal"></label>
        <p>本方向政策限额：{{ assetValue(policy?.limits?.[form.kind]?.[form.direction], form.kind) }}。空缺表示不可执行。</p>
        <label class="adjust__field">关联业务号<input v-model="form.relatedBizNo" maxlength="64" :disabled="!!no"></label>
        <label class="adjust__field">调整原因<textarea v-model="form.reason" maxlength="500" rows="3" /></label>
        <label class="adjust__field">内部证据引用或说明（每行一条，最多10条）<textarea v-model="form.evidenceText" rows="3" /></label>
        <div class="adjust__bar"><UiButton type="submit" :disabled="previewBusy || busy || !!pending || !applicant">读取账户并预览</UiButton><UiButton variant="secondary" @click="saveDraft">保存草稿</UiButton></div>
      </form>
      <section v-if="preview" class="adjust__preview"><h3>只读预览</h3><p>账户：{{ preview.accountState === 'ABSENT' ? '尚未创建，执行时建立' : '已创建' }} · 状态 {{ preview.status === 1 ? '正常' : '停用或异常' }} · 政策版本 {{ preview.policyRevision }}</p><p>{{ assetValue(preview.before, form.kind) }} → {{ assetValue(preview.after, form.kind) }}</p>
        <p v-for="(balance, asset) in preview.balances" :key="asset">当前{{ ADJUSTABLE[asset] || asset }}：{{ assetValue(balance, asset) }}</p>
        <p v-if="form.kind !== 'POINT'">冻结本金 {{ assetValue(preview.frozen?.principal, 'PRINCIPAL') }} · 冻结赠金 {{ assetValue(preview.frozen?.gift, 'GIFT') }}</p>
        <ul v-if="preview.eligibility.reasons.length"><li v-for="gap in preview.eligibility.reasons" :key="gap">{{ adjustmentGap(gap) }}</li></ul>
        <template v-if="preview.relatedApplications?.length"><p>同来源已有申请，请核对是否为独立新意图：</p><ul><li v-for="item in preview.relatedApplications" :key="item.applicationNo">{{ item.applicationNo }} · {{ item.status }}</li></ul></template>
        <label v-if="preview.eligibility.eligible" class="adjust__confirm"><input type="checkbox" v-model="confirmed">我已核对会员、资产、方向、数额和原因，确认提交本次{{ no ? '修订并重新复核' : '独立新申请' }}</label>
        <UiButton :disabled="busy || !!pending || !policyApplicant || !preview.eligibility.eligible || !confirmed" @click="submit">{{ no ? '提交原申请新修订' : '提交待复核申请' }}</UiButton>
      </section>
    </UiCard>
    <UiButton v-if="lastResult && !no" variant="secondary" @click="router.push('/member/asset-adjustments/' + encodeURIComponent(lastResult.applicationNo))">查看已建立申请 {{ lastResult.applicationNo }}</UiButton>
  </div>
</template>
<style scoped>
.adjust{display:grid;gap:var(--gap-card)}.adjust__bar{display:flex;align-items:center;flex-wrap:wrap;gap:12px}h2{font-size:var(--fs-title-section);margin:0}h3{font-size:var(--fs-title-card)}p,li{color:var(--n-700);overflow-wrap:anywhere}.adjust__form,.adjust__field{display:grid;gap:8px}.adjust__form{max-width:720px;gap:16px}.adjust__field{margin:12px 0}input:not([type=checkbox]),select,textarea{min-height:var(--tap-min);border:1px solid var(--border);border-radius:var(--r-sm);padding:10px 12px;background:var(--card-bg);color:var(--n-800);font:inherit}textarea{resize:vertical}.adjust__details{display:grid;grid-template-columns:120px 1fr;gap:12px}.adjust__details dt{color:var(--n-600)}.adjust__details dd{margin:0;overflow-wrap:anywhere}.adjust__preview{margin-top:20px;padding:16px;border:1px solid var(--border);border-radius:var(--r-md)}.adjust__confirm{display:flex;align-items:center;gap:12px;min-height:var(--tap-min);margin:16px 0}.adjust__status{font-weight:600;color:var(--n-900)}
</style>
