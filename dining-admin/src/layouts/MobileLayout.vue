<script setup>
/**
 * 手机形态（≤768）：顶部标题栏 + 内容区（预留 Tab / 吸底栏）+ 底部 4 Tab + 「更多」抽屉
 */
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import TopBar from './partials/TopBar.vue'
import BottomTabBar from './partials/BottomTabBar.vue'
import MoreSheet from './partials/MoreSheet.vue'
import { usePermissionStore } from '@/stores/permission.js'
import { useBatchStore } from '@/stores/batch.js'

const route = useRoute()
const perm = usePermissionStore()
const batch = useBatchStore()

const moreOpen = ref(false)

const title = computed(() => route.meta.title || '')
const variant = computed(() => route.meta.topBar || 'plain')
const showTabs = computed(() => !route.meta.noTabs && !perm.isKdsOnly)
/** 有吸底操作栏 / 批量模式时，内容区要额外预留高度 */
const hasActionBar = computed(() => !!route.meta.actionBar || batch.active)
</script>

<template>
  <div class="layout layout--mobile">
    <TopBar :title="title" :variant="variant" :back="!!route.meta.back" @back="$router.back()">
      <template #actions>
        <slot name="actions" />
      </template>
    </TopBar>

    <main class="layout__main" :class="{ 'has-tabs': showTabs, 'has-actionbar': hasActionBar }">
      <slot />
    </main>

    <BottomTabBar v-if="showTabs" @more="moreOpen = true" />
    <MoreSheet v-model="moreOpen" />
  </div>
</template>

<style scoped>
.layout--mobile {
  min-height: 100vh;
}
.layout__main {
  padding: var(--pad-x);
  /* 预留 Tab 栏 + safe-area + 16（最关键的一条：否则最后一张卡永远被压住） */
  padding-bottom: calc(16px + var(--safe-b));
}
.layout__main.has-tabs {
  padding-bottom: calc(var(--tab-h) + var(--safe-b) + 16px);
}
.layout__main.has-actionbar {
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
.layout__main.has-tabs.has-actionbar {
  padding-bottom: calc(var(--tab-h) + var(--actionbar-h) + 32px + var(--safe-b));
}
</style>
