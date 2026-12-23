<script setup>
/** 全局 Toast 宿主（App.vue 挂载一次）。api client 统一错误提示与页面主动提示共用。 */
import { useToastStore } from '@/stores/toast.js'

const toast = useToastStore()
</script>

<template>
  <div class="toast-host" aria-live="polite">
    <div v-for="t in toast.items" :key="t.id" class="toast" :data-tone="t.tone">
      <span class="dot"></span>
      <span>{{ t.text }}</span>
    </div>
  </div>
</template>

<style scoped>
.toast-host {
  position: fixed;
  top: 20px;
  left: 50%;
  transform: translateX(-50%);
  z-index: var(--z-toast);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  pointer-events: none;
}
.toast {
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: 480px;
  padding: 10px 16px;
  border-radius: var(--r-md);
  background: var(--n-900);
  color: #ffffff;
  font-size: var(--fs-body-sm);
  box-shadow: var(--sh-md);
  animation: toast-in var(--dur-base) var(--ease);
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #ffffff;
  flex: none;
}
.toast[data-tone='success'] .dot {
  background: #5fd08c;
}
.toast[data-tone='error'] .dot {
  background: #ff8a80;
}
@keyframes toast-in {
  from {
    opacity: 0;
    transform: translateY(-8px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
@media (prefers-reduced-motion: reduce) {
  .toast {
    animation: none;
  }
}
</style>
