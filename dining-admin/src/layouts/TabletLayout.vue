<script setup>
/** 平板形态（769–1024）：顶部标题栏 + 56px 图标侧栏 + 内容区 */
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import TopBar from './partials/TopBar.vue'
import SideNav from './partials/SideNav.vue'

const route = useRoute()
const title = computed(() => route.meta.title || '')
</script>

<template>
  <div class="layout layout--tablet">
    <TopBar :title="title" class="layout__topbar">
      <template #actions>
        <slot name="actions" />
      </template>
    </TopBar>

    <div class="layout__body">
      <SideNav />
      <main class="layout__main" :class="{ 'has-actionbar': !!route.meta.actionBar }">
        <slot />
      </main>
    </div>
  </div>
</template>

<style scoped>
/* 同 DesktopLayout：min-height 允许被内容撑高 → 侧栏跟着长 → 底部账号栏位移。
   改 height:100vh + overflow:hidden，侧栏内部自己滚。详见 DesktopLayout.vue 注释。 */
.layout--tablet {
  display: flex;
  flex-direction: column;
  height: 100vh;
  overflow: hidden;
}
.layout__body {
  flex: 1;
  display: flex;
  min-height: 0;
}
.layout__main {
  flex: 1;
  min-width: 0;
  padding: var(--pad-x);
  overflow-y: auto;
  overflow-x: hidden;
}
.layout__main.has-actionbar {
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
</style>
