<script setup>
/**
 * BottomTabBar · 底部 Tab 栏（仅手机，02 §1.3 / 01 §5.8）
 * - 高 56 + safe-area，z-50；**最多 4 个槽**，前 3 槽为高频任务，第 4 槽恒为「更多」
 * - 角色可见页 ≤3 时不渲染「更多」（N1）
 * - **批量模式下整条下滑隐藏**（02 §4.1），避免与吸底操作栏层叠
 * - 图标 24×24 线性 → 激活面性；激活图标 brand-600（R1）
 */
import { computed } from 'vue'
import { MoreHorizontal } from '@/icons.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useBatchStore } from '@/stores/batch.js'

const emit = defineEmits(['more'])

const perm = usePermissionStore()
const batch = useBatchStore()

const tabs = computed(() => perm.tabs)
const hidden = computed(() => batch.active)
</script>

<template>
  <Transition name="tabbar">
    <nav v-if="!hidden" class="tabbar" aria-label="主导航">
      <RouterLink
        v-for="item in tabs"
        :key="item.key"
        :to="item.to || '/dashboard'"
        class="tabbar__item"
        :class="{ 'is-more': item.key === 'more' }"
        active-class="is-active"
        @click="item.key === 'more' && emit('more')"
      >
        <span class="tabbar__icon">
          <component :is="item.icon || MoreHorizontal" :size="24" />
        </span>
        <span class="tabbar__text">{{ item.short || item.label }}</span>
      </RouterLink>
    </nav>
  </Transition>
</template>

<style scoped>
.tabbar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: var(--z-tabbar);
  display: flex;
  height: var(--tab-h);
  padding-bottom: var(--safe-b);
  background: var(--n-0);
  border-top: 1px solid var(--border);
}

.tabbar__item {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  min-width: var(--tap-min);
  /* 常驻导航文字要过 4.5:1：--n-500 在白底只有 2.25:1（它仅用于 placeholder） */
  color: var(--n-600);
  text-decoration: none;
  -webkit-tap-highlight-color: transparent;
  transition: color var(--dur-micro) var(--ease);
}
.tabbar__item.is-more {
  text-decoration: none;
}

.tabbar__icon {
  display: flex;
  color: inherit;
}
/* 线性 → 激活转面性 */
.tabbar__item.is-active .tabbar__icon :deep(svg) {
  fill: currentColor;
}

.tabbar__text {
  font-size: var(--fs-label);
  font-weight: 500;
  line-height: 1.2;
}

/* R1：激活图标 brand-600 #D6430B（白底 4.50:1）；#FF6B35 白底只有 2.84:1 */
.tabbar__item.is-active {
  color: var(--brand-700);
}
.tabbar__item.is-active .tabbar__icon {
  color: var(--brand-600);
}
.tabbar__item.is-active .tabbar__text {
  font-weight: 600;
}

/* 批量模式：整条下滑隐藏（02 §4.1） */
.tabbar-enter-active,
.tabbar-leave-active {
  transition: transform var(--dur-base) var(--ease), opacity var(--dur-base) var(--ease);
}
.tabbar-enter-from,
.tabbar-leave-to {
  transform: translateY(100%);
  opacity: 0;
}
</style>
