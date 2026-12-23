<script setup>
/**
 * UiInput · 输入框（01 §5.5 + 03-component-states.md §3.6）
 * 高 44px（手机）/ 40px（桌面）；radius 8（search 形态 999）
 * - focus 用 `.ui-focusable-field`（:focus 而非 :focus-visible，点击也要有反馈）；
 *   focus 与 error 同时存在时 **focus 环优先**，error 的 box-shadow 让位（03 §2.1-6）
 * - money：右对齐 + 20px/700 tabular + 前置 ¥ + inputmode=decimal
 * - secret：脱敏输入（支付配置 mch_id / 密钥）+ 显示隐藏眼睛 44×44 + 等宽字体
 * - loading：远程校验中，保持默认底色不转灰不转红 + 右侧 16px spinner（校验中不显示 error）
 */
import { computed, ref, useId } from 'vue'
import { Eye, EyeOff } from '@/icons.js'

const props = defineProps({
  modelValue: { type: [String, Number], default: '' },
  label: { type: String, default: '' },
  placeholder: { type: String, default: '' },
  type: { type: String, default: 'text' },
  inputmode: { type: String, default: '' },
  hint: { type: String, default: '' },
  error: { type: String, default: '' },
  disabled: Boolean,
  readonly: Boolean,
  loading: Boolean,
  money: Boolean,
  secret: Boolean,
  search: Boolean,
  maxlength: { type: [Number, String], default: undefined },
})

const emit = defineEmits(['update:modelValue', 'blur'])

const uid = useId()
const revealed = ref(false)
const focused = ref(false)

const inputType = computed(() => {
  if (props.secret) return revealed.value ? 'text' : 'password'
  return props.type
})
const resolvedInputmode = computed(() => {
  if (props.inputmode) return props.inputmode
  if (props.money) return 'decimal'
  return undefined
})
const msgId = computed(() => `${uid}-msg`)

function onInput(e) {
  emit('update:modelValue', e.target.value)
}
</script>

<template>
  <div class="ui-field" :class="{ 'is-disabled': disabled, 'is-error': !!error && !loading }">
    <label v-if="label" class="ui-field__label" :for="uid">{{ label }}</label>

    <div
      class="ui-input"
      :class="{ 'is-search': search, 'is-money': money, 'is-mono': secret && revealed, 'is-focused': focused }"
    >
      <span v-if="$slots.prefix || money" class="ui-input__affix">
        <slot name="prefix"><span v-if="money" class="ui-input__yuan">¥</span></slot>
      </span>

      <input
        :id="uid"
        class="ui-input__el"
        :value="modelValue"
        :type="inputType"
        :placeholder="placeholder"
        :disabled="disabled"
        :readonly="readonly"
        :inputmode="resolvedInputmode"
        :maxlength="maxlength"
        :aria-invalid="!!error || undefined"
        :aria-describedby="error || hint ? msgId : undefined"
        autocomplete="off"
        @input="onInput"
        @focus="focused = true"
        @blur="focused = false; emit('blur', $event)"
      />

      <span v-if="loading" class="ui-input__affix ui-input__spinner" aria-hidden="true" />
      <button
        v-else-if="secret"
        type="button"
        class="ui-input__affix ui-input__reveal ui-focusable"
        :aria-label="revealed ? '隐藏' : '显示'"
        @click="revealed = !revealed"
      >
        <EyeOff v-if="revealed" :size="20" />
        <Eye v-else :size="20" />
      </button>
      <span v-else-if="$slots.suffix" class="ui-input__affix">
        <slot name="suffix" />
      </span>
    </div>

    <p
      v-if="error && !loading"
      :id="msgId"
      class="ui-field__msg ui-field__msg--error"
    >
      <svg viewBox="0 0 16 16" aria-hidden="true">
        <circle cx="8" cy="8" r="7" fill="none" stroke="currentColor" stroke-width="1.5" />
        <path d="M8 4.6v4.2M8 11.2v.6" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
      </svg>
      {{ error }}
    </p>
    <p v-else-if="hint" :id="msgId" class="ui-field__msg">{{ hint }}</p>
  </div>
</template>

<style scoped>
.ui-field {
  display: block;
  width: 100%;
}
.ui-field__label {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-label);
  font-weight: 500;
  letter-spacing: 0.02em;
  color: var(--n-700);
}

.ui-input {
  display: flex;
  align-items: center;
  gap: 8px;
  height: var(--h-control);
  padding: 0 12px;
  background: var(--n-0);
  border: 1px solid var(--n-300);
  border-radius: var(--r-sm);
  transition: border-color var(--dur-micro) var(--ease), box-shadow var(--dur-micro) var(--ease),
    background-color var(--dur-micro) var(--ease);
}
.ui-input.is-search {
  border-radius: var(--r-pill);
}
.ui-input.is-focused {
  border-color: var(--brand-500);
}
/* 文本框：点击也要有反馈 → 用 :focus-within（等价于 .ui-focusable-field 的 :focus 语义）。
   环画在外层上，才能完整包住边框；内层 input 不再单独画环。 */
.ui-input:focus-within {
  outline: var(--ui-focus-w) solid var(--ui-focus-ring);
  outline-offset: 2px;
  box-shadow: 0 0 0 2px var(--ui-focus-gap);
}
.ui-input__el:focus {
  outline: none;
}

/* hover：仅指针设备 */
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-input:hover {
    border-color: var(--n-400);
  }
}

/* error：边框 + 3px 光晕；focus 时让位给焦点环（03 §2.1-6）
   光晕走 --ui-error-halo 而不是 --danger-bg：后者在 KDS 里是 #33211F，
   当光晕用对比只有 1.06，深色下等于没有错误提示 */
.ui-field.is-error .ui-input {
  border-color: var(--danger);
  box-shadow: 0 0 0 3px var(--ui-error-halo);
}
/* focus 与 error 同时存在 → focus 环优先，error 光晕让位（03 §2.1-6） */
.ui-field.is-error .ui-input.is-focused {
  box-shadow: 0 0 0 2px var(--ui-focus-gap);
}

/* disabled：显式色值（03 §2.2），对比度 3.47 ✅ */
.ui-field.is-disabled .ui-input {
  background: var(--ui-disabled-surface);
  border-color: var(--ui-disabled-border);
}
.ui-field.is-disabled .ui-input__el {
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}

.ui-input__el {
  flex: 1;
  min-width: 0;
  height: 100%;
  border: 0;
  background: transparent;
  font-size: var(--fs-body);
  color: var(--n-800);
}
.ui-input__el::placeholder {
  color: var(--n-500);
}
.ui-input.is-money .ui-input__el {
  text-align: right;
  font-size: var(--fs-display-sm);
  font-weight: 700;
  font-family: var(--font-num);
  font-variant-numeric: tabular-nums;
  font-feature-settings: 'tnum' 1;
  color: var(--brand-600);
}
.ui-input.is-mono .ui-input__el {
  font-family: var(--font-mono);
  font-size: var(--fs-body-sm);
  letter-spacing: 0.04em;
}
.ui-input__yuan {
  font-size: var(--fs-body);
  /* 「¥」是常驻可见符号，不是 placeholder：--n-500 只有 2.25:1 */
  color: var(--n-600);
}

/* 前后置元素热区 44×44 */
.ui-input__affix {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: var(--tap-min);
  min-height: var(--tap-min);
  margin: 0 -8px;
  padding: 0;
  border: 0;
  background: transparent;
  /* 前后置图标（非装饰）：图形也要 3:1，--n-500 只有 2.25:1 */
  color: var(--n-600);
  cursor: default;
  flex: none;
}
.ui-input__reveal {
  cursor: pointer;
  color: var(--n-600);
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-input__reveal:hover {
    color: var(--brand-700);
  }
}

.ui-input__spinner {
  position: relative;
}
.ui-input__spinner::after {
  content: '';
  width: 16px;
  height: 16px;
  border-radius: 999px;
  border: 2px solid var(--brand-500);
  border-top-color: transparent;
  animation: ui-spin 0.7s linear infinite;
}

.ui-field__msg {
  display: flex;
  align-items: center;
  gap: 4px;
  margin: 6px 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
.ui-field__msg--error {
  color: var(--danger-text);
}
.ui-field__msg svg {
  width: 14px;
  height: 14px;
  flex: none;
}

@media (prefers-reduced-motion: reduce) {
  .ui-input__spinner::after {
    animation: none;
  }
}
</style>
