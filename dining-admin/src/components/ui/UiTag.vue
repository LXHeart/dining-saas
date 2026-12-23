<script setup>
/**
 * UiTag · 状态标签（01 §5.4 + 03-component-states.md §3.3）
 * 结构 = 6px 圆点 + 文字；底/边/字取状态四件套（tones.js）
 * 尺寸：sm 22px(表格) / md 24px(默认) / lg 28px(KDS、桌台角标)
 * - 纯展示 Tag 不可聚焦（否则 Tab 序列被几十个状态标签塞满）；只有 clickable 才给焦点环
 * - disabled 用显式色值（--ui-disabled-*），圆点 warm-400
 */
import { computed } from 'vue'
import { toneVars, TONE_LABEL } from './tones.js'

const props = defineProps({
  tone: { type: String, default: 'neutral' },
  size: {
    type: String,
    default: 'md',
    validator: (v) => ['sm', 'md', 'lg'].includes(v),
  },
  dot: { type: Boolean, default: true },
  label: { type: String, default: '' },
  disabled: Boolean,
  clickable: Boolean,
})

const style = computed(() => (props.disabled ? null : toneVars(props.tone)))
const text = computed(() => props.label || TONE_LABEL[props.tone] || props.tone)
</script>

<template>
  <component
    :is="clickable ? 'button' : 'span'"
    class="ui-tag"
    :class="[
      `ui-tag--${size}`,
      { 'is-disabled': disabled, 'is-clickable': clickable, 'ui-focusable': clickable },
    ]"
    :style="style"
    :type="clickable ? 'button' : undefined"
    :disabled="clickable && disabled ? true : undefined"
  >
    <i v-if="dot" class="ui-tag__dot" aria-hidden="true" />
    <slot>{{ text }}</slot>
  </component>
</template>

<style scoped>
.ui-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border: 1px solid;
  border-radius: var(--r-pill);
  font-weight: 500;
  line-height: 1;
  white-space: nowrap;
  font-size: inherit;
}

.ui-tag--sm {
  height: 22px;
  padding: 0 8px;
  font-size: var(--fs-micro);
}
.ui-tag--md {
  height: 24px;
  padding: 0 10px;
  font-size: var(--fs-label);
}
.ui-tag--lg {
  height: 28px;
  padding: 0 12px;
  font-size: var(--fs-caption);
}

.ui-tag__dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--dot);
  flex: none;
}

/* 可点（兼作筛选 chip）时才有交互态 */
.ui-tag.is-clickable {
  cursor: pointer;
  background: transparent;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-tag.is-clickable:hover:not(:disabled) {
    filter: brightness(0.97);
  }
}
.ui-tag.is-clickable:active:not(:disabled) {
  filter: brightness(0.94);
}

/* disabled：显式色值，不用 opacity */
.ui-tag.is-disabled {
  background: var(--ui-disabled-bg);
  border-color: var(--ui-disabled-border);
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}
.ui-tag.is-disabled .ui-tag__dot {
  background: var(--n-400);
}
</style>
