<script setup>
/**
 * SideNav · 侧栏（平板 56px rail / 桌面 158px full，01 §5.9 + 02 §1.5）
 * 与手机「更多」抽屉**共用 constants/menu.js 的同一份数组**，只换渲染宽度。
 * - 四个分组：经营 / 商品 / 作业 / 设置；无权限的整组不渲染（连标题也不渲染）
 * - 激活：左 3px 橙竖条 + 底 brand-50 + 图标 brand-600 + 文字 brand-700
 */
import { computed } from 'vue'
import { usePermissionStore } from '@/stores/permission.js'
import { useUiStore } from '@/stores/ui.js'
import { PanelLeft, PanelLeftClose } from '@/icons.js'

const perm = usePermissionStore()
const ui = useUiStore()

const collapsed = computed(() => ui.sidebarCollapsed)
const groups = computed(() => perm.menu)
</script>

<template>
  <aside class="sidenav" :class="{ 'is-collapsed': collapsed }">
    <div class="sidenav__logo">
      <span class="sidenav__logo-mark">{{ perm.shop.logoText }}</span>
      <span v-if="!collapsed" class="sidenav__logo-name" :title="perm.shop.name">{{ perm.shop.name }}</span>
    </div>

    <nav class="sidenav__nav">
      <div v-for="g in groups" :key="g.group" class="sidenav__group">
        <p v-if="!collapsed" class="sidenav__group-title">{{ g.group }}</p>
        <div v-else class="sidenav__group-divider" />

        <RouterLink
          v-for="item in g.items"
          :key="item.key"
          :to="item.to"
          class="sidenav__item"
          active-class="is-active"
          :title="collapsed ? item.label : undefined"
        >
          <span class="sidenav__bar" aria-hidden="true" />
          <component :is="item.icon" :size="collapsed ? 22 : 18" class="sidenav__icon" />
          <span v-if="!collapsed" class="sidenav__text">{{ item.label }}</span>
          <!-- tooltip 的 aria-hidden 版本由 title 提供，屏幕阅读器读 .sr-only 文本 -->
          <span class="sr-only">{{ item.label }}</span>
        </RouterLink>
      </div>
    </nav>

    <div class="sidenav__foot">
      <button
        type="button"
        class="sidenav__collapse ui-focusable"
        :aria-label="collapsed ? '展开侧栏' : '折叠侧栏'"
        @click="ui.toggleSidebar()"
      >
        <PanelLeftClose v-if="!collapsed" :size="20" />
        <PanelLeft v-else :size="20" />
      </button>

      <div v-if="!collapsed" class="sidenav__account">
        <span class="sidenav__avatar">{{ perm.user.name.slice(0, 1) }}</span>
        <span class="sidenav__account-info">
          <span class="sidenav__account-name">{{ perm.user.name }}</span>
          <!-- BUG-c10-01：真实模式无角色可显时隐藏，不显示误导性标签 -->
          <span v-if="perm.roleLabel" class="sidenav__account-role">{{ perm.roleLabel }}</span>
        </span>
      </div>
    </div>
  </aside>
</template>

<style scoped>
.sidenav {
  display: flex;
  flex-direction: column;
  width: var(--sidebar-w);
  flex: none;
  background: var(--n-0);
  border-right: 1px solid var(--border);
  transition: width var(--dur-panel) var(--ease);
}
.sidenav.is-collapsed {
  width: 56px;
}

.sidenav__logo {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 56px;
  padding: 0 16px;
  flex: none;
  overflow: hidden;
}
.sidenav.is-collapsed .sidenav__logo {
  padding: 0;
  justify-content: center;
}
.sidenav__logo-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  flex: none;
  border-radius: var(--r-xs);
  background: var(--brand-gradient);
  color: #fff;
  font-size: var(--fs-label);
  font-weight: 700;
}
.sidenav__logo-name {
  font-size: var(--fs-body-sm);
  font-weight: 600;
  color: var(--n-900);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.sidenav__nav {
  flex: 1;
  /* ★ min-height: 0 —— flex 子项默认 min-height:auto，导航内容比视口高时
     它不肯收缩，会把 .sidenav__foot 整体往下顶。
     实测（_qa/sidenav-cls.mjs @1440）：脚注 top 在 538ms 跳了 +241px，
     高度恒定 103.39px —— 是「被上面顶下去」，不是它自己变了。
     这条 CLS 归属 AppShell 既有实现，非概览页 hero 化引入；
     一并修掉是因为它就在本轮验收的页面上，且只需一行、不改任何视觉。 */
  min-height: 0;
  padding: 8px;
  overflow-y: auto;
  overflow-x: hidden;
}
.sidenav__group + .sidenav__group {
  margin-top: 4px;
}
.sidenav__group-title {
  margin: 12px 12px 4px;
  font-size: var(--fs-micro);
  font-weight: 500;
  letter-spacing: 0.06em;
  /* 11px 分组标题：--n-500 只有 2.25:1，改用 --n-600 */
  color: var(--n-600);
}
.sidenav__group-divider {
  height: 1px;
  margin: 8px 8px;
  background: var(--divider);
}

.sidenav__item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 40px;
  margin-bottom: 2px;
  padding: 0 12px;
  border-radius: var(--r-sm);
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  font-weight: 500;
  text-decoration: none;
  white-space: nowrap;
  transition: background-color var(--dur-micro) var(--ease), color var(--dur-micro) var(--ease);
}
.sidenav.is-collapsed .sidenav__item {
  justify-content: center;
  padding: 0;
  height: 56px;
  border-radius: 0;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .sidenav__item:hover {
    background: var(--n-50);
  }
}
.sidenav__item.is-active {
  background: var(--brand-50);
  color: var(--brand-700);
}
.sidenav__bar {
  position: absolute;
  left: 0;
  top: 50%;
  width: 3px;
  height: 24px;
  border-radius: 0 var(--r-pill) var(--r-pill) 0;
  background: var(--brand-500);
  transform: translateY(-50%) scaleY(0);
  transition: transform var(--dur-micro) var(--ease);
}
.sidenav__item.is-active .sidenav__bar {
  transform: translateY(-50%) scaleY(1);
}
.sidenav__icon {
  flex: none;
}
.sidenav__item.is-active .sidenav__icon {
  color: var(--brand-600);
}

.sidenav__foot {
  flex: none;
  padding: 8px;
  border-top: 1px solid var(--divider);
}
.sidenav__collapse {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--n-600);
  cursor: pointer;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .sidenav__collapse:hover {
    background: var(--n-50);
  }
}
.sidenav__account {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px 0;
  overflow: hidden;
}
.sidenav__avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  flex: none;
  border-radius: 50%;
  background: var(--brand-100);
  color: var(--brand-700);
  font-size: var(--fs-label);
  font-weight: 600;
}
.sidenav__account-info {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.sidenav__account-name {
  font-size: var(--fs-caption);
  color: var(--n-900);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.sidenav__account-role {
  font-size: var(--fs-micro);
  color: var(--n-600);
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
</style>
