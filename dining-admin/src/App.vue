<script setup>
import { computed, watchEffect } from 'vue'
import { useRoute } from 'vue-router'
import OpeningOrigin from '@/components/OpeningOrigin.vue'
import AppShell from '@/layouts/AppShell.vue'
import UiToastHost from '@/components/ui/UiToastHost.vue'
import ShopContextBar from '@/components/ShopContextBar.vue'
import { useShopContextStore } from '@/stores/shopContext.js'
import { useUiStore } from '@/stores/ui.js'

const route = useRoute()
const ui = useUiStore()
const shops = useShopContextStore()
const policy = computed(() => route.meta.shopContext || 'NONE')
const needsShop = computed(() => ['SHOP', 'SHOP_EDIT'].includes(policy.value))
const blocked = computed(() => needsShop.value ? !shops.canReadShop : policy.value === 'AGGREGATE' && !shops.canReadAggregate)
const pageKey = computed(() => `${String(route.name)}:${String(route.params.id || '')}:${route.meta.identityOnly ? `${shops.identityVersion}:${shops.authorizationVersion}` : shops.epoch}`)

/**
 * KDS 深色主题：只在 /kitchen 路由把 .theme-kds 挂到 <html>，
 * 这样 Teleport 到 body 的模态 / Toast 也能吃到深色变量，组件库零改动。
 */
const kdsDark = computed(() => !!route.meta.kds && !ui.kdsLight)

watchEffect(() => {
  document.documentElement.classList.toggle('theme-kds', kdsDark.value)
})
</script>

<template>
  <AppShell>
    <ShopContextBar v-if="!route.meta.noLayout" />
    <section v-if="blocked" class="context-gate" role="status">
      <p>{{ shops.gateMessage }}</p>
      <p v-if="shops.optionsState === 'READY'">使用上方门店选择器继续。</p>
    </section>
    <OpeningOrigin v-else-if="route.query.openingShop && ['shop', 'account', 'account-detail', 'service', 'pay-config'].includes(route.name)" :key="`${pageKey}:${route.query.openingShop}`"><RouterView :key="pageKey" /></OpeningOrigin>
    <RouterView v-else :key="pageKey" />

    <template #actions>
      <button
        v-if="route.meta.kds"
        type="button"
        class="kds-theme-btn"
        @click="ui.toggleKdsTheme()"
      >
        {{ ui.kdsLight ? '切深色' : '切浅色' }}
      </button>
    </template>
  </AppShell>

  <UiToastHost />
</template>

<style scoped>
.context-gate { padding:32px 16px; text-align:center; color:var(--n-700); }
.kds-theme-btn {
  display: inline-flex;
  align-items: center;
  height: 32px;
  padding: 0 12px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-pill);
  background: transparent;
  color: inherit;
  font-size: var(--fs-caption);
  cursor: pointer;
}
</style>
