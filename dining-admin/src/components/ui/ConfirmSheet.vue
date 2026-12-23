<script setup>
/**
 * ConfirmSheet · 二次确认（01 §5.6 六条固化 + 02 §5.5）
 * - 标题写**具体动作与数值**（"确认把「宫保鸡丁」改为 ¥18？"），禁止「确定 / 提交」
 * - 变更对比用 display-md 24px tabular：`¥180 → ¥18`，下降红 / 上升 brand-600，右侧标幅度
 * - 确认按钮 = danger 实心（文案 = 动作本身）；取消 = secondary；手机上左右等宽 50/50
 * - **禁止点遮罩关闭**、禁止 Esc（destructive 恒为 true）
 * - 手机上用底部 Sheet 形态，平板桌面用居中模态
 */
import { computed } from 'vue'
import UiModal from './UiModal.vue'
import UiDrawer from './UiDrawer.vue'
import UiButton from './UiButton.vue'
import UiTag from './UiTag.vue'
import { useUiStore } from '@/stores/ui.js'

const props = defineProps({
  modelValue: Boolean,
  title: { type: String, required: true },
  confirmText: { type: String, default: '确认' },
  cancelText: { type: String, default: '取消' },
  loading: Boolean,
  disabled: Boolean,
  /** 变更前 / 后的对比值（如 '¥180.00' / '¥18.00'） */
  from: { type: String, default: '' },
  to: { type: String, default: '' },
  /** 幅度文案，如 '−90%' */
  delta: { type: String, default: '' },
  /** 下降（红） / 上升（橙 brand-600） */
  direction: { type: String, default: 'down' },
  /** 后果说明 */
  consequence: { type: String, default: '' },
})

const emit = defineEmits(['update:modelValue', 'confirm', 'cancel'])

const ui = useUiStore()
const useSheet = computed(() => ui.form === 'mobile')

function close() {
  emit('update:modelValue', false)
  emit('cancel')
}
function confirm() {
  emit('confirm')
}
</script>

<template>
  <!-- 手机：底部 Sheet -->
  <UiDrawer
    v-if="useSheet"
    :model-value="modelValue"
    :title="title"
    destructive
    :close-on-mask="false"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="from && to" class="cs__compare">
      <span class="num cs__from">{{ from }}</span>
      <span class="cs__arrow">→</span>
      <span class="num cs__to" :class="direction === 'down' ? 'is-down' : 'is-up'">{{ to }}</span>
      <UiTag v-if="delta" tone="danger">{{ delta }}</UiTag>
    </div>
    <div class="cs__body"><slot /></div>
    <p v-if="consequence" class="cs__note">{{ consequence }}</p>

    <template #footer>
      <div class="cs__foot">
        <UiButton variant="secondary" size="md" :disabled="loading" @click="close">{{ cancelText }}</UiButton>
        <UiButton variant="danger" size="md" :loading="loading" :disabled="disabled" @click="confirm">{{ confirmText }}</UiButton>
      </div>
    </template>
  </UiDrawer>

  <!-- 平板 / 桌面：居中模态 -->
  <UiModal
    v-else
    :model-value="modelValue"
    :title="title"
    destructive
    size="lg"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="from && to" class="cs__compare">
      <span class="num cs__from">{{ from }}</span>
      <span class="cs__arrow">→</span>
      <span class="num cs__to" :class="direction === 'down' ? 'is-down' : 'is-up'">{{ to }}</span>
      <UiTag v-if="delta" tone="danger">{{ delta }}</UiTag>
    </div>
    <div class="cs__body"><slot /></div>
    <p v-if="consequence" class="cs__note">{{ consequence }}</p>

    <template #footer>
      <UiButton variant="secondary" size="md" :disabled="loading" @click="close">{{ cancelText }}</UiButton>
      <UiButton variant="danger" size="md" :loading="loading" :disabled="disabled" @click="confirm">{{ confirmText }}</UiButton>
    </template>
  </UiModal>
</template>

<style scoped>
.cs__compare {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  font-size: var(--fs-display-md);
  font-weight: 700;
}
.cs__from {
  color: var(--n-600);
  text-decoration: line-through;
  font-size: var(--fs-title-card);
  font-weight: 500;
}
.cs__arrow {
  /* 「→」是金额变更的方向信息，不是装饰 */
  color: var(--n-600);
  font-weight: 400;
}
.cs__to.is-down {
  color: var(--danger);
}
.cs__to.is-up {
  color: var(--brand-600);
}
.cs__body {
  margin: 0;
  font-size: var(--fs-body);
  color: var(--n-800);
}
.cs__note {
  margin: 8px 0 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
/* 手机上确认框按钮左右等宽 50/50（01 §5.6 第 5 条） */
.cs__foot {
  display: flex;
  gap: 8px;
}
.cs__foot > * {
  flex: 1;
}
</style>
