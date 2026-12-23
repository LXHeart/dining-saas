<script setup>
/**
 * ActionBar · 吸底操作栏（02 §4.2）
 * - 高 56，margin 0 16px calc(16px + safe-b)，底 #FFF，radius 16，--sh-md，z-55
 * - 有 Tab 栏时抬到 Tab 之上；批量模式 / KDS（Tab 隐藏）时贴底 16px
 * - 按钮从左到右：次要 → 主要；实心主按钮最多 1 个
 */
defineProps({
  show: { type: Boolean, default: true },
  /** 底部 Tab 栏是否可见（批量模式下为 false） */
  aboveTab: { type: Boolean, default: true },
})
</script>

<template>
  <Transition name="ui-actionbar">
    <div v-if="show" class="ui-actionbar" :class="{ 'is-above-tab': aboveTab }">
      <slot />
    </div>
  </Transition>
</template>

<style scoped>
.ui-actionbar {
  position: fixed;
  left: 16px;
  right: 16px;
  bottom: calc(16px + var(--safe-b));
  z-index: var(--z-actionbar);
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  min-height: var(--actionbar-h);
  padding: 8px 12px;
  background: var(--card-bg);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-md);
}
.ui-actionbar.is-above-tab {
  bottom: calc(var(--tab-h) + var(--safe-b) + 16px);
}

.ui-actionbar-enter-active,
.ui-actionbar-leave-active {
  transition: opacity var(--dur-base) var(--ease), transform var(--dur-base) var(--ease);
}
.ui-actionbar-enter-from,
.ui-actionbar-leave-to {
  opacity: 0;
  transform: translateY(8px);
}
</style>
