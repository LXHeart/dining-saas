<script setup>
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { UiButton, UiInput, UiModal, UiTag } from '@/components/ui/index.js'
import { api } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'

const props = defineProps({ account: Object, groups: { type: Array, default: () => [] }, roles: { type: Array, default: () => [] } })
const emit = defineEmits(['save'])
const perm = usePermissionStore(), toast = useToastStore(), router = useRouter()
const name = ref(''), mode = ref('NONE'), shopIds = ref([]), roleIds = ref([]), reason = ref('')
const scope = ref(null), options = ref([]), loading = ref(false), busy = ref(''), error = ref(''), conflict = ref(false)
const confirmDisable = ref(false), resetDialog = ref(false), password = ref('')
let loadEpoch = 0
const isSelf = computed(() => String(props.account?.id) === String(perm.user.id))
const isSuper = computed(() => !!props.account?.isSuper)
const canAll = computed(() => perm.shopScope.mode === 'ALL')
const editableRoles = computed(() => props.roles.filter(r => r.isSuper !== 1))
const effectiveCodes = computed(() => {
  if (isSuper.value) return props.groups.flatMap(g => g.children.map(p => p.label))
  const ids = new Set(props.roles.filter(r => roleIds.value.includes(String(r.id))).flatMap(r => (r.permIds || []).map(String)))
  return props.groups.flatMap(g => g.children.filter(p => ids.has(String(p.id))).map(p => p.label))
})
function applyScope(next) {
  scope.value = next; mode.value = next.mode; shopIds.value = (next.shopIds || []).map(String)
  reason.value = ''; conflict.value = false
}
async function load() {
  const epoch = ++loadEpoch, account = props.account
  if (!account) return
  loading.value = true; error.value = ''; busy.value = ''; confirmDisable.value = false; resetDialog.value = false; password.value = ''
  name.value = account.avatarName; roleIds.value = (account.roleIds || []).map(String)
  scope.value = null
  try {
    const [next, shops] = await Promise.all([api.account.scope(account.id), api.shop.options()])
    if (epoch !== loadEpoch) return
    options.value = shops; applyScope(next)
  } catch (e) { if (epoch === loadEpoch) error.value = e.message }
  finally { if (epoch === loadEpoch) loading.value = false }
}
watch(() => props.account?.id, load, { immediate: true })
async function perform(kind, action, applied) {
  if (busy.value || loading.value) return
  const epoch = loadEpoch, id = props.account.id
  busy.value = kind; error.value = ''
  try {
    const result = await action(id)
    if (epoch !== loadEpoch) return
    await applied?.(result, id)
  } catch (e) {
    if (epoch !== loadEpoch) return
    error.value = e.message
    if (kind === 'scope') { conflict.value = true; error.value += '。请刷新当前范围核对保存结果。' }
  } finally { if (epoch === loadEpoch) busy.value = '' }
}
function saved(update) { emit('save', { id: props.account.id, ...update }) }
function finishAuthorization(message) {
  toast.success(message)
  if (isSelf.value) { perm.resetLogin(); router.replace('/login') }
}
function saveName() {
  if (!name.value.trim()) { error.value = '请输入姓名'; return }
  return perform('name', id => api.account.update(id, { realName: name.value.trim() }), () => { saved({ avatarName: name.value.trim() }); toast.success('姓名已保存') })
}
function saveScope() {
  if (!scope.value || conflict.value) return
  if (!reason.value.trim()) { error.value = '请填写门店授权的变更原因'; return }
  const body = { mode: mode.value, shopIds: mode.value === 'SET' ? [...shopIds.value] : [], expectedVersion: scope.value.authorizationVersion, reason: reason.value.trim() }
  return perform('scope', id => api.account.updateScope(id, body), next => { applyScope(next); saved({ shopScope: next }); finishAuthorization('门店范围已保存，该账号需重新登录') })
}
function saveRoles() {
  return perform('roles', id => api.account.assignRoles(id, [...roleIds.value]), async (_, id) => {
    saved({ roleIds: [...roleIds.value] }); finishAuthorization('角色已保存，该账号需重新登录')
    if (!isSelf.value) {
      const stamp = loadEpoch, next = await api.account.scope(id)
      if (stamp === loadEpoch) applyScope(next)
    }
  })
}
function disable() {
  return perform('disable', id => api.account.disable(id), () => { confirmDisable.value = false; saved({ status: 'disabled' }); finishAuthorization('账号已停用') })
}
function resetPassword() {
  if (password.value.length < 8) { error.value = '新密码至少8位'; return }
  return perform('password', id => api.account.resetPassword(id, password.value), () => { password.value = ''; resetDialog.value = false; finishAuthorization('密码已重置，该账号需重新登录') })
}
</script>

<template>
  <div v-if="account" class="access-panel" :aria-busy="loading || !!busy">
    <header><h3>{{ account.avatarName }}</h3><UiTag :tone="account.status === 'active' ? 'success' : 'danger'">{{ account.status === 'active' ? '启用' : '停用' }}</UiTag><UiTag v-if="isSuper" tone="purple">超级管理员</UiTag></header>
    <p class="hint">登录账号 {{ account.username }} · 最近登录 {{ account.lastLogin }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="loading" role="status">正在加载当前授权…</p>
    <UiButton v-if="!scope && !loading" variant="secondary" @click="load">重新加载</UiButton>
    <template v-if="scope && !loading">
      <section><h4>基本信息</h4><UiInput v-model="name" label="姓名" :maxlength="64" :disabled="!!busy" /><UiButton :disabled="!!busy || name.trim() === account.avatarName" :loading="busy === 'name'" @click="saveName">保存姓名</UiButton></section>
      <section>
        <h4>可访问门店</h4><p class="hint">门店范围与岗位权限分别生效。保存后该账号的原登录会话将失效。</p>
        <fieldset :disabled="isSuper || !!busy"><legend class="sr-only">门店范围</legend>
          <label><input v-model="mode" type="radio" value="NONE" /> 暂不分配门店</label>
          <label><input v-model="mode" type="radio" value="SET" /> 指定门店</label>
          <label v-if="canAll"><input v-model="mode" type="radio" value="ALL" /> 全部门店（含后续新增门店）</label>
        </fieldset>
        <div v-if="mode === 'SET'" class="choices"><label v-for="shop in options" :key="shop.id"><input v-model="shopIds" type="checkbox" :value="String(shop.id)" :disabled="isSuper || !!busy" /> {{ shop.name }}</label><p v-if="!options.length" class="hint">当前没有可授予的门店。</p></div>
        <p v-if="isSuper" class="hint">超级管理员保留全部门店范围。</p>
        <template v-else><UiInput v-model="reason" label="变更原因" placeholder="例如：调岗至二店" :maxlength="256" :disabled="!!busy" /><div class="actions"><UiButton variant="secondary" :disabled="!!busy" @click="load">刷新当前范围</UiButton><UiButton :loading="busy === 'scope'" :disabled="!!busy || conflict || !reason.trim()" @click="saveScope">保存门店范围</UiButton></div><p v-if="mode === 'SET' && !shopIds.length" class="hint">未选择门店，保存后将暂不分配门店。</p></template>
      </section>
      <section><h4>岗位角色</h4><p v-if="isSuper" class="hint">超级管理员自动拥有全部动作权限。</p><template v-else><div class="choices"><label v-for="role in editableRoles" :key="role.id"><input v-model="roleIds" type="checkbox" :value="String(role.id)" :disabled="!!busy || isSelf" /> {{ role.name }}</label></div><p v-if="!editableRoles.length" class="hint">尚未配置可分配的角色。</p><p v-if="isSelf" class="hint">请由其他有权限的管理员调整你的岗位角色。</p><UiButton :loading="busy === 'roles'" :disabled="!!busy || isSelf" @click="saveRoles">保存角色</UiButton></template><p class="hint">动作权限：{{ effectiveCodes.join('、') || '暂未分配' }}</p></section>
      <section v-if="!isSuper"><h4>账号安全</h4><div class="actions"><UiButton variant="secondary" :disabled="!!busy" @click="resetDialog = true">重置密码</UiButton><UiButton v-if="account.status === 'active'" variant="danger" :disabled="!!busy" @click="confirmDisable = true">停用账号</UiButton></div></section>
    </template>
    <UiModal v-model="confirmDisable" :title="isSelf ? '确认停用你自己的账号？' : '确认停用此账号？'" destructive><p>{{ isSelf ? '停用后将立即退出登录。' : '停用后该员工将无法登录，历史记录保留。' }}</p><template #footer><UiButton variant="secondary" :disabled="!!busy" @click="confirmDisable = false">取消</UiButton><UiButton variant="danger" :loading="busy === 'disable'" @click="disable">确认停用</UiButton></template></UiModal>
    <UiModal v-model="resetDialog" title="重置账号密码"><UiInput v-model="password" label="新密码" secret :maxlength="128" hint="至少8位；重置后该账号需要重新登录。" /><p v-if="error" class="error" role="alert">{{ error }}</p><template #footer><UiButton variant="secondary" @click="resetDialog = false; password = ''">取消</UiButton><UiButton :loading="busy === 'password'" @click="resetPassword">确认重置</UiButton></template></UiModal>
  </div>
  <p v-else>请选择一个账号。</p>
</template>

<style scoped>
.access-panel{display:flex;flex-direction:column;gap:16px;color:var(--n-900)}
header,.actions{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
h3,h4,p{margin:0}h3{font-size:var(--fs-title-section)}h4{font-size:var(--fs-title-card)}
section{display:flex;flex-direction:column;gap:12px;padding-top:16px;border-top:1px solid var(--border)}
.hint{color:var(--n-600);font-size:var(--fs-body-sm);line-height:1.6}.error{color:var(--danger-700,#b42318);line-height:1.5}
fieldset,.choices{display:flex;flex-direction:column;gap:4px;border:0;padding:0;margin:0}label{display:flex;align-items:center;gap:10px;min-height:44px;font-size:var(--fs-body-sm)}input{width:18px;height:18px;accent-color:var(--brand-600)}
.sr-only{position:absolute;width:1px;height:1px;overflow:hidden;clip:rect(0,0,0,0)}
</style>
