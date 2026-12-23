<script setup>
/**
 * 主布局（桌面优先，PRD PD3）：
 *   ┌ 3px 品牌线（App.vue 全局，固定顶部）
 *   ├ 侧栏 220px：蓝渐变 logo 区 + 菜单（按权限点渲染，F-02~F-07 六项）；≤1024 收窄为 64px 图标态
 *   └ 顶栏 56px：页面标题 + 账号区（账号名 / 角色标记 / 权限点数 / 退出）
 * 骨架所有：功能域工程师不改本文件；页面在 <slot/> 内渲染，自己管内边距之外的内容。
 */
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { LogOut, ShieldCheck } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth.js'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const title = computed(() => route.meta.title || '')

function isActive(item) {
  return route.path === item.path || route.path.startsWith(`${item.path}/`)
}

function logout() {
  auth.logout()
  router.replace('/login')
}
</script>

<template>
  <div class="layout">
    <aside class="sidebar">
      <!-- 侧栏 logo 区色块：蓝渐变（§2.6 层间物理锚点之二） -->
      <RouterLink :to="auth.home" class="logo" aria-label="平台运营后台 首页">
        <span class="logo__mark">平</span>
        <span class="logo__text">
          <strong>平台运营后台</strong>
          <small>点餐 SaaS</small>
        </span>
      </RouterLink>

      <nav class="nav" aria-label="主导航">
        <RouterLink
          v-for="item in auth.menu"
          :key="item.key"
          :to="item.path"
          class="nav__item ui-focusable"
          :class="{ 'is-active': isActive(item) }"
          :title="item.title"
        >
          <component :is="item.icon" class="nav__icon" :size="18" :stroke-width="1.75" aria-hidden="true" />
          <span class="nav__label">{{ item.title }}</span>
        </RouterLink>
      </nav>

      <div class="sidebar__foot">
        <span class="nav__label">v0.1 · 骨架</span>
      </div>
    </aside>

    <div class="main">
      <header class="topbar">
        <h1 class="topbar__title">{{ title }}</h1>

        <div class="account">
          <div class="account__meta">
            <span class="account__name">{{ auth.displayName }}</span>
            <span class="account__role" :class="{ 'is-super': auth.isSuper }">
              <ShieldCheck v-if="auth.isSuper" :size="12" aria-hidden="true" />
              {{ auth.roleLabel }}
            </span>
          </div>
          <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="logout">
            <LogOut :size="14" aria-hidden="true" />
            退出
          </button>
        </div>
      </header>

      <main class="content">
        <div class="content__inner">
          <slot />
        </div>
      </main>
    </div>
  </div>
</template>

<style scoped>
.layout {
  display: flex;
  height: 100vh;
  padding-top: 3px; /* 让出全局 3px 品牌线 */
  overflow: hidden;
}

/* ---------- 侧栏 ---------- */
.sidebar {
  flex: none;
  width: var(--sidebar-w);
  display: flex;
  flex-direction: column;
  background: var(--card-bg);
  border-right: 1px solid var(--border);
  transition: width var(--dur-base) var(--ease);
}
.logo {
  display: flex;
  align-items: center;
  gap: 10px;
  height: var(--h-topbar);
  padding: 0 14px;
  text-decoration: none;
  color: inherit;
  border-bottom: 1px solid var(--divider);
}
.logo__mark {
  flex: none;
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  border-radius: var(--r-sm);
  background: var(--brand-gradient-deep); /* 白字压深蓝渐变 ≥6.72:1 */
  color: #ffffff;
  font-weight: 700;
  font-size: 16px;
  box-shadow: var(--sh-brand);
}
.logo__text {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
  white-space: nowrap;
  overflow: hidden;
}
.logo__text strong {
  font-size: var(--fs-body);
  color: var(--n-900);
}
.logo__text small {
  font-size: var(--fs-micro);
  color: var(--brand-700);
  letter-spacing: 0.04em;
}
.nav {
  flex: 1;
  padding: 12px 10px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  overflow-y: auto;
}
.nav__item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  height: 40px;
  padding: 0 12px;
  border-radius: var(--r-sm);
  color: var(--n-700);
  text-decoration: none;
  font-size: var(--fs-body);
  white-space: nowrap;
  transition: background var(--dur-micro) var(--ease), color var(--dur-micro) var(--ease);
}
.nav__item:hover {
  background: var(--n-50);
  color: var(--n-900);
}
.nav__item.is-active {
  background: var(--brand-50);
  color: var(--brand-700);
  font-weight: 600;
}
.nav__item.is-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--brand-500);
}
.nav__icon {
  flex: none;
}
.sidebar__foot {
  padding: 12px 22px;
  border-top: 1px solid var(--divider);
  font-size: var(--fs-micro);
  color: var(--n-600);
}

/* ---------- 主区 ---------- */
.main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.topbar {
  flex: none;
  height: var(--h-topbar);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 var(--page-pad);
  background: var(--card-bg);
  border-bottom: 1px solid var(--border);
  z-index: var(--z-topbar);
}
.topbar__title {
  margin: 0;
  font-size: var(--fs-title-page);
  font-weight: 600;
  color: var(--n-900);
}
.account {
  display: flex;
  align-items: center;
  gap: 16px;
}
.account__meta {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  line-height: 1.3;
}
.account__name {
  font-size: var(--fs-body-sm);
  font-weight: 500;
  color: var(--n-900);
}
.account__role {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--fs-micro);
  color: var(--n-600);
}
.account__role.is-super {
  color: var(--brand-700);
  font-weight: 600;
}
.content {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: var(--page-pad);
}
.content__inner {
  max-width: var(--content-max);
  margin: 0 auto;
}

/* ---------- ≤1024：侧栏图标态 ---------- */
@media (max-width: 1024px) {
  .logo {
    justify-content: center;
    padding: 0;
  }
  .logo__text,
  .nav__label {
    display: none;
  }
  .nav__item {
    justify-content: center;
    padding: 0;
  }
  .sidebar__foot {
    display: none;
  }
}
</style>
