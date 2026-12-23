<script setup>
/**
 * UiStepper · 步进器（01 §5.5）
 * 减/加按钮手机 44×44（桌面 40×40）、中间数字 17px/600 tabular；到下限后减号 disabled
 */
import { computed } from 'vue'
import { Minus, Plus } from '@/icons.js'

const props = defineProps({
  modelValue: { type: Number, default: 1 },
  min: { type: Number, default: 1 },
  max: { type: Number, default: 999 },
  step: { type: Number, default: 1 },
  disabled: Boolean,
})

const emit = defineEmits(['update:modelValue'])

const canMinus = computed(() => !props.disabled && props.modelValue > props.min)
const canPlus = computed(() => !props.disabled && props.modelValue < props.max)

function set(v) {
  emit('update:modelValue', Math.min(props.max, Math.max(props.min, v)))
}
</script>

<template>
  <div class="ui-stepper" :class="{ 'is-disabled': disabled }">
    <button
      type="button"
      class="ui-stepper__btn"
      :disabled="!canMinus"
      aria-label="减少"
      @click="set(modelValue - step)"
    >
      <Minus :size="20" />
    </button>
    <span class="ui-stepper__value num">{{ modelValue }}</span>
    <button
      type="button"
      class="ui-stepper__btn"
      :disabled="!canPlus"
      aria-label="增加"
      @click="set(modelValue + step)"
    >
      <Plus :size="20" />
    </button>
  </div>
</template>

<style scoped>
.ui-stepper {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.ui-stepper__btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 1px solid var(--border-strong);
  border-radius: var(--r-pill);
  background: var(--card-bg);
  color: var(--n-800);
  cursor: pointer;
  transition: background-color var(--dur-micro) var(--ease), color var(--dur-micro) var(--ease);
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-stepper__btn:hover:not(:disabled) {
    border-color: var(--brand-200);
    color: var(--brand-700);
  }
}
.ui-stepper__btn:active:not(:disabled) {
  background: var(--ui-active-bg);
}
.ui-stepper__btn:disabled {
  background: var(--ui-disabled-bg);
  border-color: var(--ui-disabled-border);
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}
.ui-stepper__value {
  min-width: 40px;
  text-align: center;
  font-size: 17px;
  font-weight: 600;
  color: var(--n-900);
}
.ui-stepper.is-disabled .ui-stepper__value {
  color: var(--ui-disabled-text);
}
</style>
