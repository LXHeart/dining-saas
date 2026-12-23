<script setup>
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { AlertTriangle, ArrowDown, ArrowRight } from '@/icons.js'
import { UiButton, UiTag, ActionBar, ConfirmSheet, UiInput } from '@/components/ui/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { useUiStore } from '@/stores/ui.js'
import { api, getToken } from '@/api/index.js'
import { operationKey } from '@/utils/fundsOperation.js'

const perm = usePermissionStore(), toast = useToastStore(), ui = useUiStore()
const loading = ref(true), saving = ref(false), confirmOpen = ref(false), error = ref(''), notice = ref('')
const config = ref(null), operation = ref(null), pending = ref(null), permitted = ref(true), resumePassword = ref('')
const form = ref({ mchId: '', appid: '', apiV3Key: '', certSerial: '', privateKeyPem: '', confirmPassword: '' })
const isMobile = computed(() => ui.form === 'mobile')
const allowed = computed(() => permitted.value && perm.can('pay:config'))
const unresolved = computed(() => !!pending.value && (!operation.value || ['UNKNOWN', 'VERIFYING'].includes(operation.value.state)))
const stateLabels = { VERIFYING: '验证中', SUCCEEDED: '检查通过', FAILED: '检查未通过', UNKNOWN: '结果待确认', STALE: '已被新配置替代', DENIED: '授权已变化' }
const sourceLabels = { STUB: '本地模拟检查', WECHAT_CERTIFICATE: '微信平台证书检查', LEGACY_UNVERIFIED: '历史配置，验证来源待确认' }
const FLOW = [{ label: '顾客付款', desc: '微信支付' }, { label: '商户微信支付账户', desc: '按商户配置收款' }, { label: '结算账户', desc: '以微信商户平台配置为准' }]
let generation = 0, disposed = false
const identity = () => `${perm.user?.merchantId || ''}:${perm.user?.id || ''}`
const storageKey = () => `dining_pay_request:${identity()}`
const current = (g, token, who) => !disposed && g === generation && token === getToken() && who === identity()
function clearSecrets() { form.value.apiV3Key = ''; form.value.privateKeyPem = ''; form.value.confirmPassword = ''; resumePassword.value = '' }
function remember(value) {
  pending.value = value
  try { if (value) sessionStorage.setItem(storageKey(), JSON.stringify(value)); else sessionStorage.removeItem(storageKey()) } catch { /* server latestOperation also supports recovery */ }
}
function apply(data, showOutcome = false) {
  config.value = data
  if (data.operation) operation.value = data.operation
  else if (!pending.value && data.latestOperation?.ownedByCurrentActor) operation.value = data.latestOperation
  if (operation.value && ['SUCCEEDED', 'FAILED', 'STALE', 'DENIED'].includes(operation.value.state)) remember(null)
  if (!pending.value && data.latestOperation?.ownedByCurrentActor && ['UNKNOWN', 'VERIFYING'].includes(data.latestOperation.state)) {
    remember({ requestId: data.latestOperation.requestId, operation: data.latestOperation.operation })
  }
  if (showOutcome && data.operation?.state === 'SUCCEEDED') toast.success('配置检查通过；真实支付与退款仍需另行验证')
}
function handleError(e) {
  if (e.code === 4090) return
  error.value = Number.isInteger(e.code) ? (e.message || '请求未完成，请重新查询') : '连接中断，结果尚未确认，请查询原请求'
  if ([2001, 2002, 2003, 2004].includes(e.code)) { permitted.value = false; clearSecrets(); config.value = null; operation.value = null; pending.value = null }
}
async function load() {
  const g = ++generation, token = getToken(), who = identity()
  loading.value = true; error.value = ''; permitted.value = true; operation.value = null
  try {
    const data = await api.pay.config()
    if (!current(g, token, who)) return
    try { const stored = JSON.parse(sessionStorage.getItem(storageKey()) || 'null'); if (stored?.requestId && ['SAVE', 'VERIFY'].includes(stored.operation)) pending.value = stored } catch { /* no recovery record */ }
    apply(data)
    // Only non-secret identifiers are populated; the masked merchant number is display-only.
    form.value.appid = data.appid || ''; form.value.certSerial = data.certSerialNo || ''
    if (pending.value) {
      const result = await api.pay.request(pending.value.requestId, pending.value.operation)
      if (current(g, token, who)) apply(result)
    }
  } catch (e) { if (current(g, token, who)) { if (e.code === 404) { remember(null); notice.value = '未找到原请求，可核对当前配置后重新提交' } else handleError(e) } }
  finally { if (current(g, token, who)) loading.value = false }
}
function submit() {
  error.value = ''; notice.value = ''
  if (!allowed.value || saving.value || loading.value || unresolved.value) return
  if (!form.value.mchId.trim() || !form.value.appid.trim() || !form.value.certSerial.trim() || !form.value.privateKeyPem.trim() || !form.value.confirmPassword) { error.value = '请填写完整配置和当前登录密码'; return }
  if (!/^[0-9]{5,32}$/.test(form.value.mchId.trim()) || !/^[\x21-\x7e]{32}$/.test(form.value.apiV3Key)) { error.value = '请输入完整商户号和 32 位 APIv3 密钥，不能使用脱敏值'; return }
  confirmOpen.value = true
}
async function run(kind) {
  if (!allowed.value || saving.value || !config.value) return
  const g = ++generation, token = getToken(), who = identity()
  saving.value = true; error.value = ''; notice.value = ''
  let body
  if (kind === 'SAVE' || kind === 'VERIFY') {
    if (unresolved.value) { saving.value = false; return }
    const metadata = { requestId: operationKey('pay'), operation: kind, expectedVersion: Number(config.value.version) }
    remember(metadata); operation.value = null
    body = kind === 'SAVE' ? { ...form.value, ...metadata } : { requestId: metadata.requestId, expectedVersion: metadata.expectedVersion }
  } else if (kind === 'RESUME') body = { operation: pending.value?.operation, confirmPassword: resumePassword.value }
  clearSecrets(); confirmOpen.value = false
  try {
    let result
    if (kind === 'SAVE') result = await api.pay.save(body)
    else if (kind === 'VERIFY') result = await api.pay.verify(body)
    else if (kind === 'RESUME') result = await api.pay.resume(pending.value.requestId, body)
    else result = await api.pay.request(pending.value.requestId, pending.value.operation)
    if (!current(g, token, who)) return
    apply(result, kind !== 'QUERY')
  } catch (e) {
    if (!current(g, token, who)) return
    if ([1000, 1001, 3013, 3014, 404].includes(e.code)) {
      if (e.code !== 3014 || kind !== 'QUERY') remember(null)
      error.value = e.message || '请求未被受理，请重新核对'
      if (e.code === 3014) {
        const fresh = await api.pay.config().catch(() => null)
        if (fresh && current(g, token, who)) { apply(fresh); notice.value = '已刷新当前版本，请重新填写并确认后提交' }
      }
    } else {
      handleError(e)
      if (allowed.value && pending.value) operation.value = { ...pending.value, state: 'UNKNOWN', reasonText: '响应未确认，请先查询原请求，勿重复保存', canResume: false }
    }
  } finally { if (body) { delete body.apiV3Key; delete body.privateKeyPem; delete body.confirmPassword } if (current(g, token, who)) saving.value = false }
}
function doSave() { return run('SAVE') }
function verify() { return run('VERIFY') }
function query() { return run('QUERY') }
function resume() { return run('RESUME') }
onMounted(load)
watch(() => identity(), () => { generation++; clearSecrets(); config.value = null; operation.value = null; pending.value = null; loading.value = true; saving.value = false; load() })
onBeforeUnmount(() => { disposed = true; generation++; clearSecrets() })
</script>

<template>
  <div class="pc" :class="{ 'is-split': !isMobile }">
    <div class="pc__main">
      <section class="pc__card">
        <h3 class="pc__card-title">资金路径</h3>
        <div class="pc__flow" :class="{ 'is-vertical': isMobile }">
          <template v-for="(f, i) in FLOW" :key="f.label">
            <div class="pc__flow-node"><span class="pc__flow-label">{{ f.label }}</span><span class="pc__flow-desc">{{ f.desc }}</span></div>
            <span v-if="i < FLOW.length - 1" class="pc__flow-arrow" aria-hidden="true"><ArrowDown v-if="isMobile" /><ArrowRight v-else /></span>
          </template>
        </div>
      </section>
      <p v-if="loading" role="status">正在读取支付配置…</p>
      <p v-if="error" class="pc__message is-error" role="alert">{{ error }}</p>
      <p v-if="notice" class="pc__message" role="status">{{ notice }}</p>
      <UiButton v-if="!loading && !config" variant="secondary" @click="load">重新读取</UiButton>
      <template v-if="config && allowed">
        <section class="pc__card">
          <header class="pc__card-head"><h3 class="pc__card-title">当前生效配置</h3><UiTag :tone="Number(config.activeVersion) > 0 ? 'success' : 'warning'">{{ Number(config.activeVersion) > 0 ? '已有生效配置' : '尚无生效配置' }}</UiTag></header>
          <dl class="pc__confirm">
            <div><dt>商户号</dt><dd>{{ config.mchIdMasked || '未配置' }}</dd></div>
            <div><dt>AppID</dt><dd>{{ config.appid || '未配置' }}</dd></div>
            <div><dt>密钥 / 私钥</dt><dd>{{ config.apiV3KeySet ? '已配置' : '未配置' }} / {{ config.privateKeySet ? '已配置' : '未配置' }}</dd></div>
            <div><dt>生效版本 / 当前版本</dt><dd>{{ config.activeVersion }} / {{ config.version }}</dd></div>
            <div><dt>检查来源</dt><dd>{{ Number(config.version) === 0 ? '尚未检查' : (sourceLabels[config.validationSource] || '来源待确认') }}</dd></div>
          </dl>
          <p class="pc__card-desc">证书检查不证明 AppID 绑定、真实付款或退款已通过。{{ config.validationSource === 'STUB' ? '当前使用本地模拟网关。' : '' }}</p>
          <p v-if="config.failReason" class="pc__message">{{ config.failReason }}</p>
          <UiButton variant="secondary" :loading="saving" :disabled="loading || unresolved || Number(config.activeVersion) === 0" @click="verify">重新检查当前配置</UiButton>
        </section>
        <section v-if="operation || pending || config.latestOperation" class="pc__card" aria-live="polite">
          <h3 class="pc__card-title">本次操作</h3>
          <template v-if="operation"><UiTag :tone="operation.state === 'SUCCEEDED' ? 'success' : 'warning'">{{ stateLabels[operation.state] || '结果待确认' }}</UiTag><p class="pc__card-desc">{{ operation.reasonText || (operation.state === 'SUCCEEDED' ? '本请求已完成配置检查；请以上方当前配置为准。' : '可查询原请求以确认处理结果。') }}</p></template>
          <p v-else-if="config.latestOperation && !config.latestOperation.ownedByCurrentActor" class="pc__card-desc">其他管理员最近的操作：{{ stateLabels[config.latestOperation.state] || '待确认' }}</p>
          <template v-if="pending"><p class="pc__request">请求编号：{{ pending.requestId }}</p><UiButton variant="secondary" :loading="saving" @click="query">查询原请求结果</UiButton>
            <template v-if="operation?.canResume"><UiInput v-if="pending.operation === 'SAVE'" v-model="resumePassword" label="恢复前确认登录密码" secret /><UiButton variant="primary" :loading="saving" :disabled="pending.operation === 'SAVE' && !resumePassword" @click="resume">继续原请求检查</UiButton></template>
          </template>
        </section>
        <section class="pc__card">
          <h3 class="pc__card-title">提交支付配置</h3><p class="pc__card-desc">请填写完整配置。已有生效配置时，本页只支持同一商户号和 AppID 的凭据更新。</p>
          <UiInput v-model="form.mchId" label="完整商户号 mch_id" inputmode="numeric" :disabled="saving || unresolved" placeholder="请重新输入完整商户号" />
          <UiInput v-model="form.appid" label="应用 ID appid" :disabled="saving || unresolved" />
          <UiInput v-model="form.apiV3Key" label="APIv3 密钥" secret :disabled="saving || unresolved" hint="32 位，仅用于本次提交；现有密钥不回填到表单" />
          <UiInput v-model="form.certSerial" label="商户证书序列号" :disabled="saving || unresolved" />
          <label class="pc__pem-label" for="pay-private-key">商户 API 证书私钥（apiclient_key.pem）</label>
          <textarea id="pay-private-key" v-model="form.privateKeyPem" class="pc__pem ui-focusable" rows="5" :disabled="saving || unresolved" autocomplete="off" spellcheck="false" placeholder="粘贴完整 PEM 私钥，仅用于本次提交" />
          <UiInput v-model="form.confirmPassword" label="确认当前登录密码" secret :disabled="saving || unresolved" />
          <p v-if="unresolved" class="pc__message">上次结果尚未确认，请先查询或继续原请求。</p>
          <div v-if="!isMobile" class="pc__inline-actions"><UiButton variant="primary" :loading="saving" :disabled="loading || unresolved" @click="submit">保存并检查配置</UiButton></div>
        </section>
      </template>
    </div>
    <aside v-if="!isMobile" class="pc__aside"><div class="pc__tip"><h4 class="pc__tip-title"><AlertTriangle /> 配置说明</h4><ul class="pc__tip-list"><li>密钥与私钥仅在本次提交中使用，不写入浏览器恢复记录。</li><li>新配置检查通过前，现有配置继续生效。</li><li>网络中断时可查询原请求，确认结果后再继续。</li></ul></div><div class="pc__tip pc__tip--plain"><h4 class="pc__tip-title">结算账户</h4><p class="pc__tip-text">请在微信商户平台管理结算账户。本页展示配置检查结果。</p></div></aside>
    <ActionBar v-if="isMobile && config && allowed" :above-tab="true" :show="true"><UiButton variant="primary" :loading="saving" :disabled="loading || unresolved" @click="submit">保存并检查配置</UiButton></ActionBar>
    <ConfirmSheet v-model="confirmOpen" title="确认提交支付配置检查？" confirm-text="提交并检查" :loading="saving" consequence="检查通过后激活新凭据；未通过或结果未知时保留现有配置。" @confirm="doSave" @cancel="confirmOpen = false"><p>请确认完整商户号、AppID 与商户平台信息一致。密钥和密码不会在确认页回显。</p></ConfirmSheet>
  </div>
</template>

<style scoped>
.pc {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}
.pc.is-split {
  flex-direction: row;
  align-items: flex-start;
  gap: var(--gap-card);
}
.pc__main {
  flex: 1;
  min-width: 0;
  max-width: 640px;
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}

/* ---------- A 资金路径 ---------- */
.pc__card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: var(--card-pad);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.pc__card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.pc__card-title {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.pc__card-desc {
  margin: -4px 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
.pc__flow {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.pc__flow.is-vertical {
  flex-direction: column;
  align-items: stretch;
}
.pc__flow-node {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  border-radius: var(--r-sm);
  background: var(--brand-50);
  border: 1px solid var(--brand-200);
  min-width: 0;
}
.pc__flow-label {
  font-size: var(--fs-body-sm);
  font-weight: 700;
  color: var(--brand-700);
}
.pc__flow-desc {
  font-size: var(--fs-label);
  color: var(--n-600);
}
.pc__flow-arrow {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  /* 资金流向箭头：图形也要 3:1 */
  color: var(--n-600);
  flex: none;
}
.pc__flow-arrow :deep(svg) {
  width: 18px;
  height: 18px;
}

/* ---------- 手机可折叠配置说明 ---------- */
.pc__notes {
  border: 1px solid var(--warning-border);
  border-radius: var(--r-md);
  background: var(--warning-bg);
  overflow: hidden;
}
.pc__notes-toggle {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-height: var(--tap-min);
  padding: 0 12px;
  border: 0;
  background: transparent;
  color: var(--warning-text);
  font-size: var(--fs-body-sm);
  font-weight: 600;
  text-align: left;
  cursor: pointer;
}
.pc__notes-toggle :deep(svg) {
  width: 18px;
  height: 18px;
  flex: none;
}
.pc__notes-caret {
  margin-left: auto;
  transition: transform var(--dur-micro) var(--ease);
}
.pc__notes-caret.is-open {
  transform: rotate(180deg);
}
.pc__notes-list {
  margin: 0;
  padding: 0 12px 12px 34px;
  font-size: var(--fs-caption);
  color: var(--n-800);
}
.pc__notes-list li {
  margin-bottom: 4px;
}

/* ---------- 行 / 验证结果 ---------- */
.pc__row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: var(--tap-min);
}
.pc__row-label {
  font-size: var(--fs-body);
  color: var(--n-800);
}
.pc__verify {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  padding: 8px 10px;
  border-radius: var(--r-sm);
  font-size: var(--fs-caption);
}
.pc__verify :deep(svg) {
  width: 16px;
  height: 16px;
  flex: none;
}
.pc__verify.is-ok {
  background: var(--success-bg);
  color: var(--success-text);
}
.pc__verify.is-bad {
  background: var(--danger-bg);
  color: var(--danger-text);
}

/* ---------- C 右栏 ---------- */
.pc__aside {
  width: 280px;
  flex: none;
  position: sticky;
  top: calc(var(--topbar-h) + 16px);
  display: flex;
  flex-direction: column;
  gap: 12px;
}
@media (min-width: 1025px) {
  .pc__aside {
    width: 320px;
  }
}
.pc__tip {
  padding: 12px;
  border-radius: var(--r-md);
  background: var(--warning-bg);
  border-left: 3px solid var(--warning);
}
.pc__tip--plain {
  background: var(--n-50);
  border-left-color: var(--n-400);
}
.pc__tip-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 6px;
  font-size: var(--fs-title-card);
  font-weight: 700;
  color: var(--n-900);
}
.pc__tip-title :deep(svg) {
  width: 18px;
  height: 18px;
  color: var(--warning-text);
}
.pc__tip-list {
  margin: 0;
  padding-left: 18px;
  font-size: var(--fs-caption);
  color: var(--n-800);
}
.pc__tip-list li {
  margin-bottom: 4px;
}
.pc__tip-text {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--n-700);
}

/* ---------- 操作 ---------- */
.pc__inline-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.pc__confirm {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
.pc__confirm > div {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 4px 0;
}
.pc__confirm dt {
  color: var(--n-600);
}
.pc__confirm dd {
  margin: 0;
  font-weight: 600;
}

.pc__message { padding: 12px; border-radius: var(--r-md); background: var(--warning-bg, #fff7e5); color: var(--text); overflow-wrap: anywhere; }
.pc__message.is-error { background: #fff1f1; color: #a32828; }
.pc__request { color: var(--text-muted); font-size: 12px; overflow-wrap: anywhere; }
.pc__pem { width: 100%; box-sizing: border-box; padding: 12px; border: 1px solid var(--border); border-radius: 8px; background: var(--card-bg); color: var(--text); font: 12px/1.6 monospace; resize: vertical; }
.pc__pem-label { font-size: 13px; font-weight: 600; }
.pc__confirm dd { overflow-wrap: anywhere; }
</style>
