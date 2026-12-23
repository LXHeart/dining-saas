<script setup>
// 明确DRAFT_ONLY建档；无服务期或套餐授予。
import { computed, nextTick, ref } from 'vue'
import { useToastStore } from '@/stores/toast.js'
import { createMerchant } from './api.js'

const emit = defineEmits(['close', 'created'])

const toast = useToastStore()

const form = ref({
  name: '',
  shortName: '',
  contactName: '',
  adminUsername: '',
  adminPassword: '',
})

const submitted = ref(false) // 提交过一次后，字段错误常显
const submitting = ref(false)
const created = ref(null) // PM03 成功响应（Merchant，字段同 PM01）→ 成功页回显

/** 实时校验（密码≥8 位输入即校，其余空值在提交时校） */
const passLen = computed(() => form.value.adminPassword.length)
const passLiveError = computed(() => passLen.value > 0 && passLen.value < 8)

const errors = computed(() => {
  const e = {}
  if (!form.value.name.trim()) e.name = '商户名称必填'
  if (!form.value.adminUsername.trim()) e.adminUsername = '管理员账号必填'
  if (passLen.value < 8) e.adminPassword = '密码至少 8 位'
  return e
})
const showError = (k) => (submitted.value || (k === 'adminPassword' && passLiveError.value)) && errors.value[k]

const nameRef = ref(null)
nextTick(() => nameRef.value?.focus())

async function submit() {
  if (submitting.value) return
  submitted.value = true
  if (Object.keys(errors.value).length) {
    // 聚焦第一个出错字段
    if (errors.value.name) nameRef.value?.focus()
    return
  }
  submitting.value = true
  try {
    const payload = {
      contractMode: 'DRAFT_ONLY',
      name: form.value.name.trim(),
      adminUsername: form.value.adminUsername.trim(),
      adminPassword: form.value.adminPassword,
    }
    if (form.value.shortName.trim()) payload.shortName = form.value.shortName.trim()
    if (form.value.contactName.trim()) payload.contactName = form.value.contactName.trim()
    const result = await createMerchant(payload)
    if (!result?.id || result.status !== 2 || result.expireAt != null) {
      toast.error('建档回执未确认，请先查询商户列表核对')
      return
    }
    created.value = result
    toast.success('商户草稿已创建，服务合同尚未配置')
    emit('created')
  } catch (e) {
    /* 1001/1000/5000/2003 等：client 已 toast 具体原因，保留已填表单便于修正重试 */
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <Teleport to="body">
    <!-- 遮罩刻意不绑关闭事件：表单有已填内容，只能显式取消，防误触丢失 -->
    <div class="mask" />
    <div
      class="dialog"
      role="dialog"
      aria-modal="true"
      aria-label="新建商户"
    >
      <!-- ============ 表单态 ============ -->
      <template v-if="!created">
        <h3 class="title">创建商户草稿</h3>
        <p class="intro">
          创建商户档案和初始管理员，进入待开通队列。服务期限、价格及功能权益须通过明确的合同另行配置。
        </p>

        <form class="form" novalidate @submit.prevent="submit">
          <div class="row">
            <div class="field">
              <label class="label" for="ob-new-name">商户名称 <span class="req" aria-hidden="true">*</span></label>
              <input
                id="ob-new-name"
                ref="nameRef"
                v-model.trim="form.name"
                class="input ui-focusable"
                :class="{ 'is-err': showError('name') }"
                type="text"
                placeholder="如：蜀香烧烤"
                :disabled="submitting"
                aria-required="true"
              />
              <p v-if="showError('name')" class="err" role="alert">商户名称必填</p>
            </div>
            <div class="field">
              <label class="label" for="ob-new-short">简称</label>
              <input
                id="ob-new-short"
                v-model.trim="form.shortName"
                class="input ui-focusable"
                type="text"
                placeholder="选填"
                :disabled="submitting"
              />
            </div>
          </div>

          <div class="row">
            <div class="field">
              <label class="label" for="ob-new-contact">联系人</label>
              <input
                id="ob-new-contact"
                v-model.trim="form.contactName"
                class="input ui-focusable"
                type="text"
                placeholder="选填（开通队列中的催办对象）"
                :disabled="submitting"
              />
            </div>

          </div>

          <div class="row">
            <div class="field">
              <label class="label" for="ob-new-admin">超级管理员登录名 <span class="req" aria-hidden="true">*</span></label>
              <input
                id="ob-new-admin"
                v-model.trim="form.adminUsername"
                class="input ui-focusable"
                :class="{ 'is-err': showError('adminUsername') }"
                type="text"
                placeholder="商户后台登录名"
                :disabled="submitting"
                autocomplete="off"
                aria-required="true"
              />
              <p v-if="showError('adminUsername')" class="err" role="alert">管理员账号必填</p>
            </div>
            <div class="field">
              <label class="label" for="ob-new-pass">初始密码 <span class="req" aria-hidden="true">*</span></label>
              <input
                id="ob-new-pass"
                v-model="form.adminPassword"
                class="input ui-focusable"
                :class="{ 'is-err': showError('adminPassword') }"
                type="text"
                placeholder="至少 8 位"
                :disabled="submitting"
                autocomplete="new-password"
                aria-required="true"
                aria-describedby="ob-new-pass-hint"
              />
              <p id="ob-new-pass-hint" class="hint">请通过安全方式告知商户初始密码</p>
              <p v-if="showError('adminPassword')" class="err" role="alert">密码至少 8 位</p>
            </div>
          </div>


        </form>

        <div class="actions">
          <button type="button" class="btn btn--secondary ui-focusable" :disabled="submitting" @click="emit('close')">
            取消
          </button>
          <button type="button" class="btn btn--primary ui-focusable" :disabled="submitting" @click="submit">
            {{ submitting ? '创建中…' : '创建草稿' }}
          </button>
        </div>
      </template>

      <!-- ============ 成功页：回显商户编号 + 超管账号 ============ -->
      <template v-else>
        <h3 class="title title--center">商户草稿已创建</h3>
        <div class="result">
          <p class="result__label">商户编号</p>
          <p class="result__no num">{{ created.merchantNo || '—' }}</p>
          <p class="result__meta">
            超级管理员：<strong>{{ form.adminUsername }}</strong> · 状态：待开通（第 2 步等待商户收款开通）
          </p>
          <ul class="result__list">
            <li>请抄送商户：商户编号 + 超管账号 + 初始密码；<strong>商户后台登录需提供商户编号</strong></li>
            <li>商户登录后台后自行完成：收款资料提交、微信审核与签约；统一小程序由平台配置和发布</li>
            <li>完成开通配置后，还需核对服务合同；建档不会自动获得服务期</li>
          </ul>
        </div>
        <div class="actions actions--center">
          <button type="button" class="btn btn--primary ui-focusable actions__main" @click="emit('close')">
            前往开通列表跟进
          </button>
        </div>
      </template>
    </div>
  </Teleport>
</template>

<style scoped>
.mask {
  position: fixed;
  inset: 0;
  z-index: var(--z-mask);
  background: var(--mask);
}
.dialog {
  position: fixed;
  z-index: var(--z-overlay);
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  width: min(640px, calc(100vw - 32px));
  max-height: calc(100vh - 48px);
  overflow-y: auto;
  background: var(--card-bg);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-lg);
  padding: 24px;
}
.title {
  margin: 0 0 6px;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.title--center {
  text-align: center;
}
.intro {
  margin: 0 0 18px;
  font-size: var(--fs-body-sm);
  line-height: 1.7;
  color: var(--n-700);
}
.form {
  margin: 0;
}
.row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 16px;
}
.row--single .field {
  max-width: 260px;
}
.field {
  margin-bottom: 14px;
}
.label {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-700);
}
.req {
  color: var(--danger-text);
}
.input {
  width: 100%;
  height: var(--h-control);
  padding: 0 12px;
  border: 1px solid var(--n-300);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  font-size: var(--fs-body);
}
select.input {
  cursor: pointer;
}
.input::placeholder {
  color: var(--n-500);
}
.input:focus {
  border-color: var(--brand-500);
}
.input.is-err {
  border-color: var(--danger);
  background: var(--ui-error-halo);
}
.hint {
  margin: 5px 0 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.err {
  margin: 5px 0 0;
  font-size: var(--fs-caption);
  color: var(--danger-text);
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
  margin-top: 6px;
}
.actions--center {
  justify-content: center;
}
.actions__main {
  min-width: 200px;
}

/* ---------- 成功页 ---------- */
.result {
  text-align: center;
  padding: 8px 0 4px;
}
.result__label {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.result__no {
  margin: 4px 0 6px;
  font-family: var(--font-mono);
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 0.08em;
  color: var(--brand-700);
}
.result__meta {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.result__list {
  margin: 16px auto 0;
  padding: 12px 16px 12px 32px;
  max-width: 460px;
  text-align: left;
  list-style: none;
  background: var(--brand-50);
  border: 1px solid var(--brand-200);
  border-radius: var(--r-md);
}
.result__list li {
  position: relative;
  font-size: var(--fs-caption);
  line-height: 1.7;
  color: var(--n-700);
}
.result__list li + li {
  margin-top: 4px;
}
.result__list li::before {
  content: '';
  position: absolute;
  left: -16px;
  top: 0.65em;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--brand-500);
}

@media (max-width: 640px) {
  .row {
    grid-template-columns: 1fr;
  }
}
</style>
