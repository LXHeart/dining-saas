<script setup>
/**
 * UiButton · 按钮（01 §5.1 + 03-component-states.md §3.1）
 * - 半径统一胶囊 999px；最小触控 44×44（sm 视觉 32px，用 ::after 补 44 热区）
 * - 一行里只能有一个实心主按钮（primary）—— 其余请用 secondary / ghost
 * - hover 全部包在 @media (hover:hover) and (pointer:fine) 里，并排除 KDS（03 规则 A）
 * - disabled 用显式色值（--ui-disabled-*），禁止 opacity（03 规则 B / §2.2）
 * - loading 保留原宽度 + 原底色 + 最短展示 400ms（03 §2.3）
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps({
  variant: {
    type: String,
    default: 'primary',
    validator: (v) => ['primary', 'secondary', 'danger', 'ghost', 'danger-text'].includes(v),
  },
  size: {
    type: String,
    default: 'md',
    validator: (v) => ['sm', 'md', 'lg'].includes(v),
  },
  type: { type: String, default: 'button' },
  loading: Boolean,
  disabled: Boolean,
  /**
   * 「不可用但要说清为什么」（02 §4.8）
   * 用 aria-disabled 而不是原生 disabled —— 原生 disabled 会把按钮移出焦点顺序，
   * 键盘和读屏都到不了旁边那段「为什么不能点」的 12px 文案。
   * 此时按钮仍可聚焦、仍会拦截 click，但样式与 disabled 一致。
   */
  ariaDisabled: Boolean,
  block: Boolean,
  iconOnly: Boolean,
})

const emit = defineEmits(['click'])

const isDisabled = computed(() => props.disabled || props.loading)
const isBlocked = computed(() => isDisabled.value || props.ariaDisabled)

/* ---- loading 最短展示 400ms（03 §2.3 配套 1） ---- */
const busy = ref(props.loading)
let startedAt = 0
let timer = null

watch(
  () => props.loading,
  (v) => {
    if (timer) clearTimeout(timer)
    if (v) {
      startedAt = Date.now()
      busy.value = true
    } else {
      const rest = 400 - (Date.now() - startedAt)
      if (rest > 0) timer = setTimeout(() => (busy.value = false), rest)
      else busy.value = false
    }
  },
)
onBeforeUnmount(() => timer && clearTimeout(timer))

function onClick(e) {
  if (isBlocked.value) return
  emit('click', e)
}
</script>

<template>
  <button
    class="ui-btn ui-focusable"
    :class="[
      `ui-btn--${variant}`,
      `ui-btn--${size}`,
      { 'is-block': block, 'is-icon': iconOnly, 'is-loading': busy, 'is-aria-disabled': ariaDisabled },
    ]"
    :type="type"
    :disabled="isDisabled"
    :aria-busy="busy || undefined"
    :aria-disabled="ariaDisabled || undefined"
    @click="onClick"
  >
    <span class="ui-btn__label"><slot /></span>
    <span v-if="busy" class="ui-btn__spinner" aria-hidden="true" />
  </button>
</template>

<style scoped>
.ui-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  border: 1px solid transparent;
  border-radius: var(--r-pill);
  font-weight: 600;
  line-height: 1;
  white-space: nowrap;
  user-select: none;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
  box-shadow: var(--btn-shadow, 0 0 0 0 transparent);
  transition: background-color var(--dur-micro) var(--ease), color var(--dur-micro) var(--ease),
    border-color var(--dur-micro) var(--ease), box-shadow var(--dur-micro) var(--ease),
    transform var(--dur-micro) var(--ease);
}

/* ---------- 尺寸 ---------- */
.ui-btn--sm {
  height: var(--h-btn-sm);
  min-width: 64px;
  padding: 0 12px;
  font-size: var(--fs-btn-sm);
}
.ui-btn--md {
  height: var(--h-btn-md);
  min-width: 96px;
  padding: 0 20px;
  font-size: var(--fs-btn-md);
}
.ui-btn--lg {
  height: var(--h-btn-lg);
  min-width: 140px;
  padding: 0 24px;
  font-size: var(--fs-btn-lg);
}
.is-icon {
  min-width: 0;
  padding: 0;
  width: var(--h-btn-md);
}
.is-icon.ui-btn--sm {
  width: var(--h-btn-sm);
}
.is-icon.ui-btn--lg {
  width: var(--h-btn-lg);
}
.is-block {
  display: flex;
  width: 100%;
}

/* sm 视觉 32px，热区补足 44×44 */
.ui-btn--sm::after {
  content: '';
  position: absolute;
  left: 50%;
  top: 50%;
  width: var(--tap-min);
  height: var(--tap-min);
  transform: translate(-50%, -50%);
}

/* ---------- 变体 ---------- */
.ui-btn--primary {
  --btn-shadow: var(--sh-brand);
  background: var(--btn-primary-bg);
  color: var(--btn-primary-fg);
}
/* secondary 全部走按钮专属变量：KDS 只需覆写变量，不会漏出白色药丸（P0-4） */
.ui-btn--secondary {
  background: var(--btn-secondary-bg);
  color: var(--btn-secondary-fg);
  border-color: var(--btn-secondary-border);
}
.ui-btn--danger {
  background: var(--danger);
  color: #fff;
}
.ui-btn--ghost {
  background: transparent;
  color: var(--brand-700);
  padding: 0 12px;
  min-width: 0;
}
.ui-btn--danger-text {
  background: transparent;
  color: var(--danger-text);
  padding: 0 12px;
  min-width: 0;
}

/* ---------- hover：只在真·指针设备生效，KDS 完全不定义（03 规则 A / §4） ---------- */
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-btn--primary:hover:not(:disabled) {
    background: var(--btn-primary-hover);
  }
  html:not(.theme-kds) .ui-btn--secondary:hover:not(:disabled) {
    background: var(--btn-secondary-hover-bg);
    border-color: var(--btn-secondary-hover-border);
    color: var(--btn-secondary-hover-fg);
  }
  html:not(.theme-kds) .ui-btn--danger:hover:not(:disabled) {
    background: #b92a22;
  }
  html:not(.theme-kds) .ui-btn--ghost:hover:not(:disabled) {
    background: var(--brand-50);
  }
  html:not(.theme-kds) .ui-btn--danger-text:hover:not(:disabled) {
    background: var(--danger-bg);
  }
}

/* ---------- active：触屏唯一的「我点到了」反馈，必须有（03 规则 C） ---------- */
.ui-btn--primary:active:not(:disabled):not(.is-aria-disabled) {
  background: var(--btn-primary-active);
  transform: scale(0.98);
}
.ui-btn--secondary:active:not(:disabled):not(.is-aria-disabled) {
  background: var(--btn-secondary-active-bg);
  border-color: var(--btn-secondary-active-border);
  transform: scale(0.98);
}
.ui-btn--danger:active:not(:disabled):not(.is-aria-disabled) {
  background: var(--danger-text);
  transform: scale(0.98);
}
.ui-btn--ghost:active:not(:disabled):not(.is-aria-disabled) {
  background: var(--brand-100);
}
.ui-btn--danger-text:active:not(:disabled):not(.is-aria-disabled) {
  background: var(--danger-border);
}

/* ---------- disabled：显式色值，禁止 opacity（03 §2.2） ---------- */
/* :not(.is-loading) —— loading 时也是 :disabled，但不能套灰底，否则转圈被读成「功能坏了」 */
.ui-btn:disabled:not(.is-loading),
.ui-btn.is-aria-disabled:not(.is-loading) {
  --btn-shadow: 0 0 0 0 transparent;
  background: var(--ui-disabled-bg);
  color: var(--ui-disabled-text);
  border-color: transparent;
  cursor: not-allowed;
}
/* aria-disabled 时抑制 active 反馈（点了也没有反应，不该假装按下了） */
.ui-btn.is-aria-disabled:active {
  transform: none;
}

/* ---------- loading：保留原底色 + 原宽度（03 §2.3） ---------- */
.ui-btn.is-loading {
  cursor: progress;
  pointer-events: none;
}
.ui-btn.is-loading.ui-btn--primary {
  /* 不套 disabled 灰底：灰底 + 转圈会被理解成「功能坏了」 */
  background: var(--btn-primary-bg);
  color: var(--btn-primary-fg);
  --btn-shadow: var(--sh-brand);
}
.ui-btn.is-loading.ui-btn--danger {
  background: var(--danger);
  color: #fff;
}
/* 四个变体各自保住底色：ghost 是透明底，套灰底会变成一颗灰药丸，最明显 */
.ui-btn.is-loading.ui-btn--secondary {
  background: var(--btn-secondary-bg);
  color: var(--btn-secondary-fg);
  border-color: var(--btn-secondary-border);
}
.ui-btn.is-loading.ui-btn--ghost,
.ui-btn.is-loading.ui-btn--danger-text {
  background: transparent;
  border-color: transparent;
}
.ui-btn.is-loading.ui-btn--ghost {
  color: var(--brand-700);
}
.ui-btn.is-loading.ui-btn--danger-text {
  color: var(--danger-text);
}
.ui-btn__label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.ui-btn.is-loading .ui-btn__label {
  visibility: hidden; /* 不是 display:none —— 保留占位，宽度不变 */
}
.ui-btn__spinner {
  position: absolute;
  inset: 0;
  margin: auto;
  width: 16px;
  height: 16px;
  border-radius: 999px;
  border: 2px solid currentColor;
  border-top-color: transparent;
  opacity: 0.55;
  animation: ui-spin 0.7s linear infinite;
}

.ui-btn :deep(svg) {
  width: 20px;
  height: 20px;
  flex: none;
}
.ui-btn--sm :deep(svg) {
  width: 16px;
  height: 16px;
}
.ui-btn--lg :deep(svg) {
  width: 22px;
  height: 22px;
}

@media (prefers-reduced-motion: reduce) {
  .ui-btn__spinner {
    animation: none;
  }
}
</style>
