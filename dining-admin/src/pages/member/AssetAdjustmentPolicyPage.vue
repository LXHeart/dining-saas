<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter, onBeforeRouteLeave } from 'vue-router'
import { UiButton, UiCard } from '@/components/ui/index.js'
import { api, getToken } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { ADJUSTABLE, cloneAdjustment, policyBody, policyForm, adjustmentGap } from '@/utils/assetAdjustment.js'
const router = useRouter(), perm = usePermissionStore(), shops = useShopContextStore()
const currentPolicy = ref(null), form = ref(policyForm({})), pending = ref(null), revision = ref(null), ready = ref(false), busy = ref(false), error = ref(''), notice = ref(''), confirmed = ref(false), conflict = ref(false)
const allowed = computed(() => perm.can('member:asset:view'))
const canEdit = computed(() => allowed.value && perm.can('account:manage') && perm.shopScope?.mode === 'ALL')
const identity = () => `${perm.user?.merchantId || ''}:${perm.user?.id || ''}`
const context = () => JSON.stringify([identity(), getToken(), perm.shopScope, canEdit.value, allowed.value, shops.selection])
const key = () => `asset-policy:v1:${identity()}`
let generation = 0, disposed = false, hydration = false, editRevision = 0
const capture = () => ({ generation, context: context() })
const current = value => !disposed && value.generation === generation && value.context === context()
function valid(value) {
  if (!value || !Number.isSafeInteger(value.revision) || !Array.isArray(value.applicants) || !Array.isArray(value.reviewers) || typeof value.enabled !== 'boolean' || !value.limits) throw Error('政策响应不完整')
  return value
}
function persist(next = pending.value) {
  const text = JSON.stringify({ version: 1, form: form.value, revision: revision.value, editRevision, pending: next })
  sessionStorage.setItem(key(), text); if (sessionStorage.getItem(key()) !== text) throw Error('政策草稿未保存')
}
watch(form, () => { if (hydration || !ready.value) return; ++editRevision; confirmed.value = false; try { persist() } catch { error.value = '政策草稿保存失败，请勿离页' } }, { deep: true, flush: 'sync' })
function canLeave() { if (!ready.value) return true; try { persist(); return true } catch { error.value = '政策草稿未保存，请先处理'; return false } }
onBeforeRouteLeave(canLeave)
async function load() {
  const state = capture(); busy.value = true; ready.value = false; error.value = ''
  try {
    if (!allowed.value) throw Error('需要会员资产查看权限')
    const saved = JSON.parse(sessionStorage.getItem(key()) || 'null'), value = valid(await api.account.assetPolicy())
    if (!current(state)) return
    if (saved && (saved.version !== 1 || !saved.form || !Number.isSafeInteger(saved.revision) || !Number.isSafeInteger(saved.editRevision))) throw Error('政策草稿不可读取，原记录保留')
    if (saved?.pending && (!saved.pending.body || !Number.isSafeInteger(saved.pending.body.expectedRevision) || !Number.isSafeInteger(saved.pending.editRevision))) throw Error('原政策操作不可读取，原记录保留')
    hydration = true; currentPolicy.value = value; form.value = saved?.form || policyForm(value); revision.value = saved?.revision ?? value.revision; editRevision = saved?.editRevision || 0; pending.value = saved?.pending || null; hydration = false
    conflict.value = revision.value !== value.revision; confirmed.value = false; ready.value = true
  } catch (failure) { if (current(state)) error.value = failure.message || '政策读取失败' } finally { hydration = false; if (current(state)) busy.value = false }
}
async function save() {
  if (!ready.value || !canEdit.value || busy.value || pending.value || conflict.value || !confirmed.value) return
  let body; try { body = policyBody(form.value, revision.value); const intent = { body, editRevision }; persist(intent); pending.value = intent } catch (failure) { error.value = failure.message || '原政策保存失败，尚未提交'; return }
  return run(false)
}
function samePolicy(value, body) {
  const normalize = value => { const result = cloneAdjustment(value); result.applicants.sort(); result.reviewers.sort(); return result }
  return JSON.stringify(normalize(policyBody(policyForm(value), body.expectedRevision))) === JSON.stringify(normalize(body))
}
async function run(queryOnly = true) {
  if (!ready.value || busy.value || !allowed.value || !pending.value || !queryOnly && !canEdit.value) return
  const state = capture(), intent = cloneAdjustment(pending.value); busy.value = true; error.value = ''
  try {
    const result = valid(await (queryOnly ? api.account.assetPolicy() : api.account.saveAssetPolicy(intent.body)))
    if (!current(state)) return
    currentPolicy.value = result
    if (result.revision === intent.body.expectedRevision + 1 && samePolicy(result, intent.body)) {
      const previous = revision.value; revision.value = result.revision
      try { persist(null) } catch (failure) { revision.value = previous; throw failure }
      pending.value = null; conflict.value = false; confirmed.value = false; notice.value = '原政策保存结果已核对；后续草稿仍保留'
    } else { conflict.value = result.revision !== intent.body.expectedRevision; notice.value = '原保存结果尚不能确认，请保留原版本核对；不会自动提交新版本' }
  } catch (failure) { if (current(state)) { error.value = failure.message || '连接中断，政策保存结果未知，请查询原版本'; if ([2001, 2002, 2003, 2004].includes(failure.code)) { ready.value = false; currentPolicy.value = null } } }
  finally { if (current(state)) busy.value = false }
}
async function useCurrent() {
  if (busy.value || !ready.value || !canEdit.value) return
  const state = capture(); busy.value = true; error.value = ''
  try {
    const value = valid(await api.account.assetPolicy()); if (!current(state)) return
    if (pending.value && value.revision <= pending.value.body.expectedRevision) { currentPolicy.value = value; notice.value = '原保存仍可能在途，继续保留原内容与版本，请先查询原保存结果'; return }
    const old = sessionStorage.getItem(key()); if (old) sessionStorage.setItem(`${key()}:before-reload:${Date.now()}`, old)
    const nextForm = policyForm(value), serialized = JSON.stringify({ version: 1, form: nextForm, revision: value.revision, editRevision: editRevision + 1, pending: null })
    sessionStorage.setItem(key(), serialized); if (sessionStorage.getItem(key()) !== serialized) throw Error('当前政策草稿保存失败')
    hydration = true; form.value = nextForm; revision.value = value.revision; ++editRevision; pending.value = null; currentPolicy.value = value; conflict.value = false; confirmed.value = false; hydration = false
    notice.value = '原草稿与待核对记录已留档，当前政策已重新读取；原操作未据此认定成功'
  } catch (failure) { if (current(state)) error.value = failure.message || '读取当前政策失败，原记录保留' } finally { hydration = false; if (current(state)) busy.value = false }
}
watch(context, () => { ++generation; currentPolicy.value = null; pending.value = null; return load() })
onMounted(load); onBeforeUnmount(() => { disposed = true; ++generation })
</script>
<template>
  <div class="policy"><div class="policy__bar"><UiButton variant="ghost" @click="router.push('/member/asset-adjustments')">返回调整申请</UiButton><h2>资产调整政策</h2></div>
    <p>只配置本主体的申请人、复核人和单次限额，不自动授予任何角色权限。储值操作还须有储值退款权限。</p>
    <p v-if="!canEdit">当前只读；修改需要全商户范围、资产查看与账号管理权限。</p><p v-if="busy" role="status">正在核对政策…</p><p v-if="error" role="alert">{{ error }} <UiButton v-if="!ready" :disabled="busy" @click="load">重新读取</UiButton></p><p v-if="notice" role="status">{{ notice }}</p>
    <UiCard v-if="currentPolicy"><h3>当前生效政策 · 版本 {{ currentPolicy.revision }}</h3><p>{{ currentPolicy.enabled ? '已启用' : '未启用' }} · 申请人 {{ currentPolicy.applicants.join('、') || '未配置' }} · 复核人 {{ currentPolicy.reviewers.join('、') || '未配置' }}</p><ul><li v-for="gap in currentPolicy.gaps" :key="gap">{{ adjustmentGap(gap) }}</li></ul></UiCard>
    <UiCard v-if="pending"><h3>原政策保存待核对</h3><p>原版本 {{ pending.body.expectedRevision }}；原内容已保存，未知结果不会自动更换版本。</p><div class="policy__bar"><UiButton :disabled="busy || !ready" @click="run(true)">查询当前政策核对</UiButton><UiButton variant="secondary" :disabled="busy || !ready || !canEdit" @click="run(false)">按原版本重试保存</UiButton></div></UiCard>
    <UiCard v-if="ready"><form @submit.prevent="save" class="policy__form"><h3>政策草稿 · 基于版本 {{ revision }}</h3><label class="policy__check"><input type="checkbox" v-model="form.enabled" :disabled="!canEdit">启用资产调整</label>
      <label>申请账号编号（逗号分隔）<textarea v-model="form.applicants" :disabled="!canEdit" rows="2" /></label><label>复核账号编号（逗号分隔）<textarea v-model="form.reviewers" :disabled="!canEdit" rows="2" /></label><p>从账号与权限中核对真实账号编号。服务器逐位核验有效账号与权限；申请和复核须有不同人员。</p><UiButton v-if="perm.can('account:manage')" variant="ghost" @click="router.push('/account')">打开账号与权限</UiButton>
      <fieldset v-for="(label,kind) in ADJUSTABLE" :key="kind"><legend>{{ label }} · {{ kind === 'POINT' ? '整数数量' : '元，最多两位小数' }}</legend><label>单次增加限额<input v-model="form.limits[kind].increase" :disabled="!canEdit" inputmode="decimal"></label><label>单次扣减限额<input v-model="form.limits[kind].decrease" :disabled="!canEdit" inputmode="decimal"></label></fieldset>
      <p>空限额表示不可执行，0 表示该方向禁止调整。</p><p v-if="conflict" role="alert">当前政策版本已变化。请核对后重新读取当前政策。</p>
      <label v-if="canEdit" class="policy__check"><input type="checkbox" v-model="confirmed">已核对账号、两人分离和全部资产限额</label>
      <div class="policy__bar"><UiButton v-if="canEdit" type="submit" :disabled="busy || !!pending || conflict || !confirmed">保存本版政策</UiButton><UiButton v-if="canEdit" variant="secondary" :disabled="busy" @click="useCurrent">保留原记录并读取当前政策</UiButton></div>
    </form></UiCard>
  </div>
</template>
<style scoped>
.policy{display:grid;gap:var(--gap-card)}.policy__bar{display:flex;align-items:center;gap:12px;flex-wrap:wrap}h2{font-size:var(--fs-title-section);margin:0}h3{font-size:var(--fs-title-card)}.policy__form{display:grid;gap:16px;max-width:760px}label{display:grid;gap:8px}input:not([type=checkbox]),textarea{min-height:var(--tap-min);border:1px solid var(--border);border-radius:var(--r-sm);padding:10px 12px;background:var(--card-bg);color:var(--n-800);font:inherit}fieldset{display:flex;flex-wrap:wrap;gap:16px;border:1px solid var(--border);border-radius:var(--r-sm);padding:16px}.policy__check{display:flex;align-items:center;gap:12px;min-height:var(--tap-min)}p{color:var(--n-700);overflow-wrap:anywhere}
</style>
