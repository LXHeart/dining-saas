<script setup>
/**
 * 驳回弹窗（PO04 POST /platform/onboarding/{id}/reject）—— 必填原因在前端校验。
 * 骨架 ConfirmDialog 只承载纯文案确认，无法容纳必填原因输入，故按同一铁律在域内实现：
 *   不许点遮罩关闭、不许 Esc 关闭，必须显式选「取消 / 确认驳回」（确认键 danger 实心 + 具体动作文案）。
 * 后端兜底：1001 驳回必须填写原因 / 3000 非 status=2 状态拒绝族（client 统一 toast，本组件恢复编辑态）。
 */
import { nextTick, ref } from 'vue'
import { useToastStore } from '@/stores/toast.js'
import { rejectOnboarding } from './api.js'

const props = defineProps({
  /** 目标商户：{ merchantId, name }（来自 PO01 行或 PO02 详情） */
  target: { type: Object, required: true },
})
const emit = defineEmits(['close', 'rejected'])

const toast = useToastStore()

const reason = ref('')
const error = ref(false)
const submitting = ref(false)
const inputRef = ref(null)

nextTick(() => inputRef.value?.focus())

async function submit() {
  if (submitting.value) return
  const val = reason.value.trim()
  if (!val) {
    error.value = true
    inputRef.value?.focus()
    return
  }
  submitting.value = true
  try {
    await rejectOnboarding(props.target.merchantId, val)
    toast.success('已驳回；商户数据保留，处理完问题后可在商户管理重新启用')
    emit('rejected')
  } catch (e) {
    /* 1001/3000 等：client 已 toast 后端 msg，保持弹窗与已填原因，便于改后重试 */
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <Teleport to="body">
    <!-- 遮罩刻意不绑关闭事件（二次确认铁律）；也不监听 Esc -->
    <div class="mask" />
    <div class="dialog" role="alertdialog" aria-modal="true" :aria-label="`驳回「${target.name}」的开通申请`">
      <h3 class="title">驳回「{{ target.name }}」的开通申请</h3>
      <p class="body">
        驳回 ≠ 删除：商户退出开通队列（状态置为停用）、原因写入备注，<strong>数据全部保留</strong>；
        处理完问题后到「商户管理」重新启用。
      </p>

      <form class="field" novalidate @submit.prevent="submit">
        <label class="label" for="ob-reject-reason">
          驳回原因 <span class="req" aria-hidden="true">*</span>
        </label>
        <input
          id="ob-reject-reason"
          ref="inputRef"
          v-model="reason"
          class="input ui-focusable"
          :class="{ 'is-err': error }"
          type="text"
          placeholder="如：营业执照经营范围不符"
          :disabled="submitting"
          aria-required="true"
          :aria-invalid="error || undefined"
          @input="error = false"
        />
        <p v-if="error" class="err" role="alert">驳回必须填写原因</p>
      </form>

      <div class="actions">
        <button type="button" class="btn btn--secondary ui-focusable" :disabled="submitting" @click="emit('close')">
          取消
        </button>
        <button type="button" class="btn btn--danger ui-focusable" :disabled="submitting" @click="submit">
          {{ submitting ? '驳回中…' : '确认驳回' }}
        </button>
      </div>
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
  width: min(460px, calc(100vw - 32px));
  background: var(--card-bg);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-lg);
  padding: 24px;
}
.title {
  margin: 0 0 8px;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.body {
  margin: 0 0 16px;
  font-size: var(--fs-body-sm);
  line-height: 1.7;
  color: var(--n-700);
}
.field {
  margin: 0 0 20px;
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
.err {
  margin: 6px 0 0;
  font-size: var(--fs-caption);
  color: var(--danger-text);
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
}
</style>
