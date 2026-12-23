<script setup>
/**
 * UiSelect · 选择器（01 §5.5 + 03-component-states.md §3.7）
 * 触发区同 UiInput；面板 sh-md + radius 12 + max-height 60vh 可滚 + 选中项底 brand-50 + 对勾
 * - 面板打开期间保持 focus 样式不撤（03 §3.7）
 * - loading：面板内 3 条骨架行（选项远程加载时面板不能是空白）
 * - 选项 selected 必须有对勾（色盲 + 快速扫视）
 */
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { Check, ChevronDown } from '@/icons.js'

const props = defineProps({
  modelValue: { type: [String, Number], default: '' },
  options: { type: Array, default: () => [] }, // [{ value, label, disabled }]
  label: { type: String, default: '' },
  placeholder: { type: String, default: '请选择' },
  disabled: Boolean,
  loading: Boolean,
  error: { type: String, default: '' },
  hint: { type: String, default: '' },
})

const emit = defineEmits(['update:modelValue', 'change'])

const open = ref(false)
const root = ref(null)

const current = computed(() => props.options.find((o) => o.value === props.modelValue) || null)

function onDocClick(e) {
  if (!root.value?.contains(e.target)) open.value = false
}
function onKey(e) {
  if (e.key === 'Escape') open.value = false
}

watch(open, (val) => {
  if (val) {
    document.addEventListener('mousedown', onDocClick)
    document.addEventListener('keydown', onKey)
  } else {
    document.removeEventListener('mousedown', onDocClick)
    document.removeEventListener('keydown', onKey)
  }
})

onBeforeUnmount(() => {
  document.removeEventListener('mousedown', onDocClick)
  document.removeEventListener('keydown', onKey)
})

function toggle() {
  if (props.disabled) return
  open.value = !open.value
}

function pick(opt) {
  if (opt.disabled) return
  open.value = false
  emit('update:modelValue', opt.value)
  emit('change', opt.value)
  nextTick(() => root.value?.querySelector('button')?.focus())
}
</script>

<template>
  <div ref="root" class="ui-field ui-select" :class="{ 'is-disabled': disabled, 'is-error': !!error }">
    <label v-if="label" class="ui-select__label">{{ label }}</label>

    <div class="ui-select__inner">
      <button
        type="button"
        class="ui-select__trigger"
        :class="{ 'is-open': open, 'is-placeholder': !current }"
        :disabled="disabled"
        :aria-expanded="open"
        aria-haspopup="listbox"
        @click="toggle"
      >
        <span class="ui-select__value">{{ current ? current.label : placeholder }}</span>
        <ChevronDown :size="16" class="ui-select__chevron" />
      </button>

      <div v-if="open" class="ui-select__panel" role="listbox">
        <template v-if="loading">
          <div v-for="i in 3" :key="i" class="ui-select__option is-skeleton ui-shimmer" />
        </template>
        <template v-else>
          <button
            v-for="opt in options"
            :key="opt.value"
            type="button"
            class="ui-select__option"
            :class="{ 'is-active': opt.value === modelValue }"
            :disabled="opt.disabled"
            role="option"
            :aria-selected="opt.value === modelValue"
            @click="pick(opt)"
          >
            <span>{{ opt.label }}</span>
            <Check v-if="opt.value === modelValue" :size="18" />
          </button>
        </template>
      </div>
    </div>

    <p v-if="error" class="ui-select__msg ui-select__msg--error">{{ error }}</p>
    <p v-else-if="hint" class="ui-select__msg">{{ hint }}</p>
  </div>
</template>

<style scoped>
.ui-select__label {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-label);
  font-weight: 500;
  letter-spacing: 0.02em;
  color: var(--n-700);
}

.ui-select__inner {
  position: relative;
}

.ui-select__trigger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  height: var(--h-control);
  padding: 0 12px;
  background: var(--n-0);
  border: 1px solid var(--n-300);
  border-radius: var(--r-sm);
  color: var(--n-800);
  font-size: var(--fs-body);
  cursor: pointer;
  transition: border-color var(--dur-micro) var(--ease);
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-select__trigger:hover:not(:disabled) {
    border-color: var(--n-400);
  }
}
/* 打开期间保持 focus 样式不撤（03 §3.7）：等价于 :focus 语义，点击也有反馈 */
.ui-select__trigger.is-open {
  border-color: var(--brand-500);
  outline: var(--ui-focus-w) solid var(--ui-focus-ring);
  outline-offset: 2px;
  box-shadow: 0 0 0 2px var(--ui-focus-gap);
}
.ui-select__trigger:disabled {
  background: var(--ui-disabled-surface);
  border-color: var(--ui-disabled-border);
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}
.ui-select__trigger:disabled .ui-select__chevron {
  color: var(--n-400);
}
.ui-select.is-error .ui-select__trigger {
  border-color: var(--danger);
  box-shadow: 0 0 0 3px var(--ui-error-halo);
}
.ui-select.is-error .ui-select__trigger.is-open {
  box-shadow: 0 0 0 2px var(--ui-focus-gap);
}
.ui-select__value {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ui-select__trigger.is-placeholder .ui-select__value {
  color: var(--n-500);
}
.ui-select__chevron {
  flex: none;
  /* 箭头是功能性图形，不是装饰：--n-500 只有 2.25:1（图形也要求 3:1） */
  color: var(--n-600);
  transition: transform var(--dur-micro) var(--ease);
}
.ui-select__trigger.is-open .ui-select__chevron {
  transform: rotate(180deg);
}

.ui-select__panel {
  position: absolute;
  z-index: 60;
  left: 0;
  right: 0;
  top: calc(100% + 6px);
  max-height: 60vh;
  overflow-y: auto;
  padding: 6px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-md);
  animation: select-in var(--dur-base) var(--ease);
}
@keyframes select-in {
  from {
    opacity: 0;
    transform: translateY(-4px);
  }
}

.ui-select__option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  min-height: var(--tap-min);
  padding: 0 12px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--n-800);
  font-size: var(--fs-body);
  text-align: left;
  cursor: pointer;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-select__option:hover:not(:disabled):not(.is-active) {
    background: var(--n-50);
  }
}
.ui-select__option:active:not(:disabled) {
  background: var(--n-100);
}
.ui-select__option.is-active {
  background: var(--brand-50);
  color: var(--brand-700);
  font-weight: 600;
}
.ui-select__option:disabled {
  /* 禁用文字统一用 --ui-disabled-text（#8C8177），不用只够 placeholder 的 --n-500 */
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}
.ui-select__option.is-skeleton {
  height: 40px;
  border-radius: var(--r-sm);
}

.ui-select__msg {
  margin: 6px 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
.ui-select__msg--error {
  color: var(--danger-text);
}

@media (prefers-reduced-motion: reduce) {
  .ui-select__panel {
    animation: none;
  }
}
</style>
