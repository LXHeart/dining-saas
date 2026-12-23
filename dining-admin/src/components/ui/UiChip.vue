<script setup>
/**
 * UiChip · 筛选/分类 chip（01 §5.4 + 03 §3.3 的「Tag 兼作 chip」交互态）
 * 高 32px、radius 999、底 #FFF 边 #E3DCD5 字 neutral-700 13px
 * 选中 = 底 brand-50、边 brand-200、字 brand-700、字重 600
 * 视觉 32px，但热区补足 44×44；hover 包指针设备媒体查询；active 必须有
 */
defineProps({
  selected: Boolean,
  disabled: Boolean,
})
</script>

<template>
  <button
    type="button"
    class="ui-chip ui-focusable"
    :class="{ 'is-selected': selected }"
    :disabled="disabled"
    :aria-pressed="selected"
  >
    <slot />
  </button>
</template>

<style scoped>
.ui-chip {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 32px;
  padding: 0 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-pill);
  background: var(--n-0);
  color: var(--n-700);
  font-size: var(--fs-caption);
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
  transition: background-color var(--dur-micro) var(--ease), border-color var(--dur-micro) var(--ease),
    color var(--dur-micro) var(--ease);
}

/* 视觉高 32px，热区补足 44×44 */
.ui-chip::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  top: 50%;
  height: var(--tap-min);
  transform: translateY(-50%);
}

@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-chip:hover:not(:disabled):not(.is-selected) {
    border-color: var(--brand-200);
    color: var(--brand-700);
  }
}
.ui-chip:active:not(:disabled) {
  background: var(--n-100);
}
.ui-chip.is-selected {
  background: var(--brand-50);
  border-color: var(--brand-200);
  color: var(--brand-700);
  font-weight: 600;
}
/* disabled：显式色值，不用 opacity */
.ui-chip:disabled {
  background: var(--ui-disabled-bg);
  border-color: var(--ui-disabled-border);
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}
</style>
