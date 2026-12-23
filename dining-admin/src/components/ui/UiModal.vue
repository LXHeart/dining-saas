<script setup>
/**
 * UiModal · 居中模态（01 §5.6 + 03-component-states.md §3.8）
 * - 宽 400px（桌面 480px）、radius 16、sh-lg、底部按钮右对齐（主按钮在右）
 * - ⚠️ closeOnMask 默认 false：破坏性确认框禁止点遮罩关闭（01 §原则 3 / §11）
 * - destructive=true：顶部 4px warning 色条 + 禁止点遮罩 + 禁止 Esc
 * - focus 三条硬要求：打开移到模态内第一个可聚焦元素 / Tab 在模态内循环 / 关闭后焦点归还触发元素
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { AlertTriangle, X } from '@/icons.js'
import { useScrollLock } from '@/composables/useScrollLock.js'
import { useFocusTrap } from '@/composables/useFocusTrap.js'

const props = defineProps({
  modelValue: Boolean,
  title: { type: String, default: '' },
  size: { type: String, default: 'md' },
  closeOnMask: { type: Boolean, default: false },
  showClose: { type: Boolean, default: true },
  destructive: Boolean,
  loading: Boolean,
  error: { type: String, default: '' },
})

const emit = defineEmits(['update:modelValue', 'close'])

const panel = ref(null)
const active = computed(() => props.modelValue)
useScrollLock(active)

useFocusTrap(panel, active)

function close() {
  emit('update:modelValue', false)
  emit('close')
}

function onMask() {
  if (props.closeOnMask && !props.destructive && !props.loading) close()
}

function onKeydown(e) {
  if (e.key !== 'Escape' || !props.modelValue) return
  if (!props.destructive && !props.loading) close()
}

watch(
  () => props.modelValue,
  (val) => {
    if (val) document.addEventListener('keydown', onKeydown)
    else document.removeEventListener('keydown', onKeydown)
  },
)

onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown))
</script>

<template>
  <Teleport to="body">
    <Transition name="ui-modal">
      <div v-if="modelValue" class="ui-modal-root">
        <div class="ui-modal__mask" :class="{ 'is-locked': loading }" @click="onMask" />

        <div
          ref="panel"
          class="ui-modal"
          :class="[`ui-modal--${size}`, { 'is-destructive': destructive }]"
          role="dialog"
          aria-modal="true"
          tabindex="-1"
        >
          <div v-if="destructive" class="ui-modal__strip" />

          <header class="ui-modal__head">
            <AlertTriangle v-if="destructive" :size="24" class="ui-modal__warn-icon" />
            <h2 class="ui-modal__title">{{ title }}</h2>
            <button
              v-if="showClose"
              type="button"
              class="ui-modal__close ui-focusable"
              aria-label="关闭"
              :disabled="loading"
              @click="close"
            >
              <X :size="20" />
            </button>
          </header>

          <!-- 提交失败：模态不关闭，标题下插入错误条 -->
          <p v-if="error" class="ui-modal__error">{{ error }}</p>

          <div class="ui-modal__body">
            <slot />
          </div>

          <footer v-if="$slots.footer" class="ui-modal__foot">
            <slot name="footer" />
          </footer>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.ui-modal-root {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px;
}

.ui-modal__mask {
  position: absolute;
  inset: 0;
  background: var(--mask);
}
.ui-modal__mask.is-locked {
  pointer-events: none;
}

.ui-modal {
  position: relative;
  width: 100%;
  max-height: 85vh;
  display: flex;
  flex-direction: column;
  background: var(--card-bg);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-lg);
  overflow: hidden;
}
.ui-modal--md {
  max-width: 400px;
}
.ui-modal--lg {
  max-width: 480px;
}
@media (min-width: 1025px) {
  .ui-modal--md {
    max-width: 440px;
  }
  .ui-modal--lg {
    max-width: 520px;
  }
}
.ui-modal:focus {
  outline: none;
}

.ui-modal__strip {
  height: 4px;
  background: var(--warning);
}

.ui-modal__head {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 16px 16px 8px 20px;
}
.ui-modal__warn-icon {
  flex: none;
  color: var(--warning);
  margin-top: 2px;
}
.ui-modal__title {
  flex: 1;
  margin: 0;
  font-size: var(--fs-title-section);
  font-weight: 600;
  line-height: 1.5;
  color: var(--n-900);
}
.ui-modal__close {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  margin: -10px -10px 0 0;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--n-600);
  cursor: pointer;
  transition: background-color var(--dur-micro) var(--ease);
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-modal__close:hover:not(:disabled) {
    background: var(--n-100);
  }
}
.ui-modal__close:active:not(:disabled) {
  background: var(--n-200);
}
.ui-modal__close:disabled {
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}

/* 错误条：左边 3px danger 竖条 */
.ui-modal__error {
  margin: 0 20px 4px;
  padding: 8px 12px;
  border-left: 3px solid var(--danger);
  border-radius: var(--r-xs);
  background: var(--danger-bg);
  color: var(--danger-text);
  font-size: var(--fs-caption);
}

.ui-modal__body {
  padding: 4px 20px 20px;
  font-size: var(--fs-body);
  color: var(--n-800);
  overflow-y: auto;
}

.ui-modal__foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding: 12px 20px 20px;
}
/* 手机上确认框按钮左右等宽 50/50（01 §5.6 第 5 条） */
@media (max-width: 768px) {
  .ui-modal__foot.is-equal,
  .ui-modal__foot.is-equal > * {
    flex: 1;
  }
  .ui-modal__foot.is-equal > * {
    justify-content: center;
  }
}

.ui-modal-enter-active .ui-modal,
.ui-modal-leave-active .ui-modal {
  transition: transform var(--dur-panel) var(--ease-in), opacity var(--dur-panel) var(--ease-in);
}
.ui-modal-enter-active .ui-modal__mask,
.ui-modal-leave-active .ui-modal__mask {
  transition: opacity var(--dur-panel) var(--ease);
}
.ui-modal-enter-from .ui-modal,
.ui-modal-leave-to .ui-modal {
  opacity: 0;
  transform: scale(0.96);
}
.ui-modal-enter-from .ui-modal__mask,
.ui-modal-leave-to .ui-modal__mask {
  opacity: 0;
}
</style>
