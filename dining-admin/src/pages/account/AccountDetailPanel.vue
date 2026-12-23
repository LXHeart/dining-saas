<script setup>
/**
 * AccountDetailPanel · 账号详情 + 权限编辑（02 §2.7 区块 C）
 * 手机二级页与平板/桌面右栏**共用这一个面板**，避免两处规则漂移。
 *
 * 两条容易踩的规范：
 *  - 超管账号：整体置灰、全选且不可改，并给**行内可见说明**（§4.8），不是只用 tooltip
 *  - 停用自己的账号：二次确认必须写「停用后将立即退出登录」（每年总有人误点一次）
 */
import { computed, ref, watch } from 'vue'
import { UiButton, UiInput, UiModal, UiSelect, UiSwitch, UiTag, PermissionTree } from '@/components/ui/index.js'
import { ROLE_PERMISSIONS } from '@/constants/permission.js'
import { ROLES, ROLE_LABEL } from '@/constants/menu.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'

const props = defineProps({
  account: { type: Object, default: null },
  groups: { type: Array, default: () => [] },
})
const emit = defineEmits(['save', 'reset'])

const perm = usePermissionStore()
const toast = useToastStore()

const ROLE_OPTIONS = ROLES.map((r) => ({ value: r, label: ROLE_LABEL[r] }))
const STORE_OPTIONS = [
  { value: '总店', label: '总店' },
  { value: '分店', label: '分店' },
]

const form = ref({ name: '', phone: '', store: '', role: 'waiter', status: 'active', codes: [] })
const dirty = ref(false)
const saving = ref(false)
const stopSelf = ref(false)

const isSuperAccount = computed(() => form.value.role === 'super')
const isSelf = computed(() => props.account?.id === perm.user.id)
const allCodes = computed(() => props.groups.flatMap((g) => g.children.map((c) => c.code)))

/**
 * dirty 用「快照比对比」而不是「一改就置脏」——
 * 后者在切换账号时会被 form 的赋值反向触发，刚打开就显示可保存。
 */
const snapshot = ref('')

watch(
  () => props.account,
  (a) => {
    if (!a) return
    form.value = {
      name: a.avatarName || '',
      phone: a.phone || '',
      store: a.store || '总店',
      role: a.role || 'waiter',
      status: a.status || 'active',
      codes: [...(ROLE_PERMISSIONS[a.role] || [])],
    }
    snapshot.value = JSON.stringify(form.value)
    dirty.value = false
  },
  { immediate: true },
)

/** 换角色 → 权限点整体换成该角色的默认值 */
watch(
  () => form.value.role,
  (role, prev) => {
    if (!prev) return
    form.value.codes = [...(ROLE_PERMISSIONS[role] || [])]
  },
)

watch(form, () => (dirty.value = JSON.stringify(form.value) !== snapshot.value), { deep: true })

/** 超管：勾选框全部选中且不可改 —— 同时给出可见的原因文案 */
const effectiveCodes = computed(() => (isSuperAccount.value ? allCodes.value : form.value.codes))

function onStatus(next) {
  // 停用自己的账号：确认文案必须写明后果
  if (!next && isSelf.value) {
    stopSelf.value = true
    return
  }
  form.value.status = next ? 'active' : 'disabled'
}
function confirmStopSelf() {
  form.value.status = 'disabled'
  stopSelf.value = false
  toast.warning('你停用了自己的账号，保存后将立即退出登录')
}

async function save() {
  saving.value = true
  emit('save', { id: props.account?.id, ...form.value, codes: effectiveCodes.value })
  saving.value = false
  dirty.value = false
  toast.success('已保存账号与权限')
}

/** 手机二级页的吸底「保存」要能驱动面板内部的方法 */
defineExpose({ save, dirty, saving })
</script>

<template>
  <div v-if="account" class="adp">
    <header class="adp__head">
      <div class="adp__title">
        <h3 class="adp__name">{{ form.name }}</h3>
        <UiTag :tone="form.status === 'active' ? 'success' : 'danger'" size="sm">
          {{ form.status === 'active' ? '启用' : '已停用' }}
        </UiTag>
        <UiTag v-if="isSuperAccount" tone="purple" size="sm">超级管理员</UiTag>
      </div>
      <p class="adp__sub">最近登录 {{ account.lastLogin }} · 由 {{ account.createdBy }} 创建</p>
    </header>

    <section class="adp__section">
      <h4 class="adp__section-title">基本信息</h4>
      <UiInput v-model="form.name" label="姓名" placeholder="请输入姓名" />
      <UiInput :model-value="form.phone" label="手机号" readonly hint="手机号由本人绑定，管理员不可修改" />
      <UiSelect v-model="form.store" :options="STORE_OPTIONS" label="所属门店" />
      <UiSelect
        v-model="form.role"
        :options="ROLE_OPTIONS"
        label="角色"
        :disabled="isSelf"
        :hint="isSelf ? '不能修改自己的角色' : ''"
      />
      <div class="adp__row">
        <span class="adp__row-label">账号状态</span>
        <UiSwitch :model-value="form.status === 'active'" :label="form.name" @update:model-value="onStatus" />
      </div>
      <p class="adp__hint">停用后该账号无法登录，历史操作日志保留。</p>
    </section>

    <section class="adp__section">
      <h4 class="adp__section-title">权限</h4>
      <PermissionTree
        v-model="form.codes"
        :groups="groups"
        :locked="isSuperAccount"
        hint="超级管理员默认拥有全部权限，不可修改"
      />
    </section>

    <!-- 平板 / 桌面：表单底部右对齐；手机由外层 ActionBar 承载 -->
    <div class="adp__actions">
      <UiButton variant="secondary" size="md" :disabled="!dirty" @click="$emit('reset')">重置</UiButton>
      <UiButton variant="primary" size="md" :loading="saving" :disabled="!dirty" @click="save">保存</UiButton>
    </div>

    <UiModal v-model="stopSelf" title="确认停用你自己的账号？" destructive>
      <p class="adp__modal-text">停用后将立即退出登录，需要其他管理员重新启用才能再次进入。</p>
      <template #footer>
        <UiButton variant="secondary" size="md" @click="stopSelf = false">取消</UiButton>
        <UiButton variant="danger" size="md" @click="confirmStopSelf">确认停用</UiButton>
      </template>
    </UiModal>
  </div>
  <p v-else class="adp__placeholder">请选择左侧的账号</p>
</template>

<style scoped>
.adp {
  display: flex;
  flex-direction: column;
  gap: var(--gap-section);
}
.adp__head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.adp__title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.adp__name {
  margin: 0;
  font-size: var(--fs-title-section);
  font-weight: 700;
  color: var(--n-900);
}
.adp__sub {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.adp__section {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.adp__section-title {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-800);
}
.adp__row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: var(--tap-min);
}
.adp__row-label {
  font-size: var(--fs-body);
  color: var(--n-800);
}
.adp__hint {
  margin: 0;
  font-size: var(--fs-label);
  /* 说明文案用 --n-600（4.75:1），不用 disabled 色（--n-500 仅 2.69:1） */
  color: var(--n-600);
}
.adp__actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.adp__modal-text {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.adp__placeholder {
  margin: 0;
  padding: 32px 0;
  text-align: center;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}
@media (max-width: 768px) {
  /* 手机由 ActionBar 承载保存，表单内不重复渲染 */
  .adp__actions {
    display: none;
  }
}
</style>
