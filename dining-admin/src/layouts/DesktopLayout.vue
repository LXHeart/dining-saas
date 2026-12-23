<script setup>
/** 桌面形态（≥1025）：顶部标题栏 + 158px 完整侧栏（可折叠 56px）+ 内容区（最大 1440 居中） */
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import TopBar from './partials/TopBar.vue'
import SideNav from './partials/SideNav.vue'

const route = useRoute()
const title = computed(() => route.meta.title || '')
const subtitle = computed(() => route.meta.subtitle || '')
</script>

<template>
  <div class="layout layout--desktop">
    <TopBar :title="title" :subtitle="subtitle" class="layout__topbar">
      <template #actions>
        <slot name="actions" />
      </template>
    </TopBar>

    <div class="layout__body">
      <SideNav />
      <main class="layout__main" :class="{ 'has-actionbar': !!route.meta.actionBar }">
        <div class="layout__inner">
          <slot />
        </div>
      </main>
    </div>
  </div>
</template>

<style scoped>
/*
 * ★ 高度约束：这条 CLS 的根因修复（2026-10）
 *   原 `.layout--desktop { min-height: 100vh }` —— 只有 min-height，容器**可以**被内容撑高。
 *   于是 .sidenav（flex column，flex:1）跟着长：实测（_qa/sidenav-cls.mjs @1440）
 *     /dashboard : sidenav 844 → 1084.94px，脚注 top 跳 +241px
 *     /account   : sidenav 844 → 1754.89px，脚注 top 跳 +911px  ← 更严重
 *   菜单项高度全程恒定 40px、组高不变，所以不是菜单在长，是**侧栏被主内容区撑开**，
 *   底部的账号栏/折叠按钮被推下去 → layout-shift。
 *
 *   改成 `height: 100vh` + `overflow: hidden`：侧栏锁定视口高、内部自己滚（.sidenav__nav
 *   已有 overflow-y:auto），主内容区在 .layout__main 里正常滚动。
 *   ⚠️ 归属说明：这是 AppShell/布局的既有缺陷，与本轮概览页 hero 化无关
 *      （/account 本轮从未触碰且位移更大即为证）。一并修是因为它落在本轮验收页面上、
 *      只需一处改动、且不改变任何视觉设计。是否保留请主理人裁定。
 */
.layout--desktop {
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
  overflow-y: auto;
  padding: var(--pad-x);
  overflow-x: hidden;
}
.layout__main.has-actionbar {
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
.layout__inner {
  max-width: var(--content-max);
}
</style>
