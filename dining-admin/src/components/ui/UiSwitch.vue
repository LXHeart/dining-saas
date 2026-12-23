<script setup>
/**
 * UiSwitch · 开关（01 §5.3 + 03-component-states.md §3.5）
 * 外层热区 44×44（焦点环画在热区上）→ track 46×26（桌面 40×22）→ knob 20×20
 * - 开启 track = brand-500（图形用色，非文字，合规）；danger 时 track = danger
 * - disabled 用显式色值 + 保留 on/off 可辨性，禁止 opacity（03 规则 B）
 * - 没有 loading / error 态（03 §3.5）：点了必须立刻动，请求失败用 Toast + 回滚
 */
const props = defineProps({
  modelValue: Boolean,
  disabled: Boolean,
  danger: Boolean,
  /** 请求中（乐观更新后短暂禁用 + aria-busy） */
  busy: Boolean,
  label: { type: String, default: '' },
})

const emit = defineEmits(['update:modelValue', 'change'])

function toggle() {
  if (props.disabled || props.busy) return
  const next = !props.modelValue
  emit('update:modelValue', next) // 乐观更新：立刻切换
  emit('change', next)
}
</script>

<template>
  <button
    class="ui-switch ui-focusable"
    type="button"
    role="switch"
    :aria-checked="modelValue"
    :aria-label="label || undefined"
    :aria-busy="busy || undefined"
    :disabled="disabled"
    :class="{ 'is-on': modelValue, 'is-danger': danger && modelValue, 'is-busy': busy }"
    @click="toggle"
  >
    <span class="ui-switch__track"><span class="ui-switch__knob" /></span>
  </button>
</template>

<style scoped>
.ui-switch {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: var(--tap-min);
  min-height: var(--tap-min);
  padding: 0;
  border: 0;
  background: transparent;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

.ui-switch__track {
  position: relative;
  display: block;
  width: var(--switch-w);
  height: var(--switch-h);
  border: 1px solid transparent;
  border-radius: var(--r-pill);
  background: var(--n-300);
  transition: background-color var(--dur-micro) var(--ease), border-color var(--dur-micro) var(--ease);
}
.ui-switch.is-on .ui-switch__track {
  background: var(--brand-500);
}
.ui-switch.is-danger .ui-switch__track {
  background: var(--danger);
}

.ui-switch__knob {
  position: absolute;
  top: 3px;
  left: 3px;
  width: calc(var(--switch-h) - 6px);
  height: calc(var(--switch-h) - 6px);
  border-radius: 50%;
  background: var(--n-0);
  box-shadow: var(--sh-xs);
  transition: transform var(--dur-micro) var(--ease), scale var(--dur-micro) var(--ease);
}
.ui-switch.is-on .ui-switch__knob {
  transform: translateX(calc(var(--switch-w) - var(--switch-h)));
}

/* hover：仅指针设备，KDS 不定义 */
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-switch:not(.is-on):hover:not(:disabled) .ui-switch__track {
    background: var(--n-400);
  }
  html:not(.theme-kds) .ui-switch.is-on:hover:not(:disabled) .ui-switch__track {
    background: var(--brand-600);
  }
}

/* active：触屏反馈 */
.ui-switch:active:not(:disabled) .ui-switch__knob {
  scale: 0.94;
}
.ui-switch:active:not(:disabled):not(.is-on) .ui-switch__track {
  background: var(--n-400);
}
.ui-switch:active:not(:disabled).is-on .ui-switch__track {
  background: var(--brand-700);
}

/* disabled：显式色值，保留 on/off 可辨性，不用 opacity */
.ui-switch:disabled {
  cursor: not-allowed;
}
.ui-switch:disabled .ui-switch__track {
  background: var(--ui-disabled-bg);
  border-color: var(--ui-disabled-border);
}
.ui-switch:disabled.is-on .ui-switch__track {
  background: var(--brand-200);
}
.ui-switch.is-busy {
  cursor: progress;
}

@media (prefers-reduced-motion: reduce) {
  .ui-switch__track,
  .ui-switch__knob {
    transition: none;
  }
}
</style>
