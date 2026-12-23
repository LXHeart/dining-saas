<script setup>
/**
 * UiToastHost · Toast 宿主（§5.7）
 * - 手机：底部，距底 72px（在 Tab 栏之上）；平板/桌面：右上角，距顶/右 24px
 * - 底 #2B241F、白字 14px、radius 999、padding 10px 16px、sh-md、前置 16px 图标
 * - 图标色走 --on-dark-*（深底专用亮化版本）
 * 用法：const toast = useToastStore(); toast.success('已保存')
 * 已在 App.vue 全局挂载一次，业务代码不要重复挂载。
 */
import { computed } from 'vue'
import { useToastStore } from '@/stores/toast.js'
import { AlertTriangle, CheckCircle2, Info, XCircle } from '@/icons.js'

const store = useToastStore()
const item = computed(() => store.current)

const ICONS = {
  success: CheckCircle2,
  danger: XCircle,
  warning: AlertTriangle,
  info: Info,
}
const icon = computed(() => ICONS[item.value?.type] || Info)
</script>

<template>
  <Teleport to="body">
    <Transition name="ui-toast">
      <div
        v-if="item"
        class="ui-toast"
        :class="`ui-toast--${item.type}`"
        role="status"
        aria-live="polite"
        @mouseenter="store.pause()"
        @mouseleave="store.resume()"
      >
        <component :is="icon" :size="16" class="ui-toast__icon" />
        <span class="ui-toast__text">{{ item.text }}</span>

      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.ui-toast {
  position: fixed;
  z-index: 80;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  max-width: calc(100vw - 32px);
  padding: 10px 16px;
  border-radius: var(--r-pill);
  background: var(--n-900);
  color: #fff;
  font-size: var(--fs-body-sm);
  box-shadow: var(--sh-md);
}

/* 手机：底部 72px（56 Tab + 16），水平居中 */
@media (max-width: 768px) {
  .ui-toast {
    left: 50%;
    bottom: 72px;
    transform: translateX(-50%);
  }
  .ui-toast.ui-toast-enter-from,
  .ui-toast.ui-toast-leave-to {
    transform: translateX(-50%) translateY(12px);
  }
}
/* 平板/桌面：右上角 24px */
@media (min-width: 769px) {
  .ui-toast {
    top: 24px;
    right: 24px;
  }
}

.ui-toast__icon {
  flex: none;
}
.ui-toast--success .ui-toast__icon {
  color: var(--on-dark-success);
}
.ui-toast--warning .ui-toast__icon {
  color: var(--on-dark-warning);
}
.ui-toast--danger .ui-toast__icon {
  color: var(--on-dark-danger);
}
.ui-toast--info .ui-toast__icon {
  color: var(--on-dark-info);
}

.ui-toast__text {
  min-width: 0;
}

.ui-toast__action {
  flex: none;
  margin: -6px -8px -6px 4px;
  padding: 6px 8px;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--brand-400);
  font-weight: 600;
  font-size: var(--fs-body-sm);
  cursor: pointer;
}
@media (hover: hover) and (pointer: fine) {
  .ui-toast__action:hover {
    background: rgba(255, 255, 255, 0.1);
  }
}
.ui-toast__action:active {
  background: rgba(255, 255, 255, 0.16);
}
/* 操作按钮 loading：保留宽度（03 §2.3） */
.ui-toast__action.is-loading {
  position: relative;
  cursor: progress;
  pointer-events: none;
}
.ui-toast__action.is-loading .ui-toast__action-label {
  visibility: hidden;
}
.ui-toast__action.is-loading::after {
  content: '';
  position: absolute;
  inset: 0;
  margin: auto;
  width: 14px;
  height: 14px;
  border-radius: 999px;
  border: 2px solid currentColor;
  border-top-color: transparent;
  animation: ui-spin 0.7s linear infinite;
}

/* KDS 深色：Toast 底与 KDS 底同色系，加 1px 白描边才不糊在一起（03 §4） */
.theme-kds .ui-toast {
  box-shadow: var(--sh-md), 0 0 0 1px rgba(255, 255, 255, 0.1);
}

/* 悬停加重阴影（03 §3.10） */
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-toast:hover {
    box-shadow: var(--sh-lg);
  }
}

@media (prefers-reduced-motion: reduce) {
  .ui-toast__action.is-loading::after {
    animation: none;
  }
}

.ui-toast-enter-active,
.ui-toast-leave-active {
  transition: opacity var(--dur-base) var(--ease), transform var(--dur-base) var(--ease);
}
.ui-toast-enter-from,
.ui-toast-leave-to {
  opacity: 0;
  transform: translateY(12px);
}
@media (min-width: 769px) {
  .ui-toast-enter-from,
  .ui-toast-leave-to {
    transform: translateY(-8px);
  }
}
</style>
