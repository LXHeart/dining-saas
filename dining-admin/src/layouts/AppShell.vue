<script setup>
/**
 * AppShell · 三形态调度（02 §0.4）
 *   mobile ≤768   → 顶部标题栏 + 底部 Tab（含「更多」）
 *   tablet 769–1024 → 顶部标题栏 + 56px rail
 *   desktop ≥1025 → 顶部标题栏 + 158px full
 *   kds（/kitchen 或后厨角色）→ 全屏作业态，不渲染侧栏 / Tab
 *
 * 顶部 3px 品牌渐变线是「商户层 = 橙 / 平台层 = 蓝」的物理锚点，**KDS 也要有**
 *
 * ★ BannerSlot 挂这里（05 §B.4）：离线 / 断线 / 新版本 / 安装引导是**全站**信号，
 *   之前只有 KitchenPage 挂了 OfflineBanner，其余页面断网毫无提示。
 *   挂 AppShell 一处，全站生效，且全站同一时刻只有一条横幅 DOM。
 *   **KDS 例外**：`current === 'kds'` 时跳过 —— KDS 是全屏作业态，
 *   保留 KitchenPage 自己那一条（KitchenPage 能上报 reconnecting + 断线文案更完整），
 *   两条同时存在会叠成两条 z-48 横条。
 */
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useBreakpoint } from '@/composables/useBreakpoint.js'
import { useOnline } from '@/composables/useOnline.js'
import { useUiStore } from '@/stores/ui.js'
import { usePermissionStore } from '@/stores/permission.js'
import TopBar from './partials/TopBar.vue'
import SideNav from './partials/SideNav.vue'
import BottomTabBar from './partials/BottomTabBar.vue'
import MoreSheet from './partials/MoreSheet.vue'
import { useShopContextStore } from '@/stores/shopContext.js'
import { useBatchStore } from '@/stores/batch.js'

/**
 * ★ BannerSlot 走异步组件（体积闸门）
 *   挂 AppShell = 首屏关键路径。BannerSlot 连同 WifiOff 图标、装机体预闸门约 5.2 kB，
 *   静态 import 会把主 chunk 从 160.47 顶到 165.58 kB，**超出 ≤165 kB 预算**。
 *   异步化后主 chunk 163.25 kB，BannerSlot 独立成 2.36 kB chunk。
 *
 *   代价（实测，localhost 无 throttle）：横幅 chunk 在 138ms（冷）/ 208ms（热缓存命中）
 *   开始加载，响应 166ms / 78ms —— 断网提示会比同步版晚约 0.1–0.3s 出现。
 *   取舍依据：横幅是**状态告知**而非操作入口，晚 0.1–0.3s 不阻断任何操作；
 *   而 2.8 kB 常驻首屏是每个用户每次开 App 都要付的。
 *   ⚠️ 若将来要求「断网提示必须与其他内容同帧出现」，就把这里改回静态 import，
 *     并从别处（例：把 UiStat 的 ladder 逻辑瘦身）腾出预算。
 */
const BannerSlot = defineAsyncComponent(() => import('@/components/ui/BannerSlot.vue'))

const route = useRoute()
const { form } = useBreakpoint()
const { online } = useOnline()
const ui = useUiStore()
const perm = usePermissionStore()

watch(form, (v) => ui.setForm(v), { immediate: true })

const isKds = computed(() => !!route.meta.kds)

const current = computed(() => {
  if (isKds.value) return 'kds'
  if (perm.isKdsOnly) return 'kds' // 后厨角色：平板 / 桌面同样全屏 KDS（§1.5）
  return form.value
})

/** KDS 自己的 OfflineBanner 负责，不参与全局槽（保证同一时刻只有一条横幅 DOM） */
const showBanner = computed(() => current.value !== 'kds')

const batch = useBatchStore()
const shops = useShopContextStore()
watch(() => shops.epoch, () => batch.reset(), { flush: 'sync' })
const moreOpen = ref(false)
</script>

<template>
  <div class="app-shell" :class="`app-shell--${current}`">
    <div class="brand-line" />
    <BannerSlot v-if="showBanner && !route.meta.noLayout" :offline="!online" />
    <div class="shell-layout" :class="{ 'shell-layout--plain': current === 'kds' || route.meta.noLayout }">
      <TopBar v-if="(current !== 'kds' || !shops.canReadShop) && !route.meta.noLayout" :title="route.meta.title || ''" :variant="route.meta.topBar || 'plain'" :back="!!route.meta.back" @back="$router.back()">
        <template #actions><slot name="actions" /></template>
      </TopBar>
      <div class="shell-body">
        <SideNav v-if="current !== 'mobile' && current !== 'kds' && !route.meta.noLayout" />
        <main class="shell-main" :class="{ 'has-tabs': current === 'mobile' && !route.meta.noTabs && !route.meta.noLayout, 'has-actionbar': !!route.meta.actionBar || batch.active }">
          <div class="shell-inner"><slot /></div>
        </main>
      </div>
      <BottomTabBar v-if="current === 'mobile' && !route.meta.noTabs && !route.meta.noLayout" @more="moreOpen = true" />
      <MoreSheet v-model="moreOpen" />
    </div>
  </div>
</template>
<style scoped>
.app-shell { min-height:100vh; background:var(--page-bg); }
.brand-line { position:sticky; top:0; z-index:calc(var(--z-sticky-top) + 1); }
.shell-layout { display:flex; flex-direction:column; height:calc(100dvh - 3px); overflow:hidden; }
.shell-body { display:flex; flex:1; min-height:0; }
.shell-main { flex:1; min-width:0; overflow:auto; padding:var(--pad-x); }
.shell-inner { max-width:var(--content-max); }
.shell-main.has-actionbar { padding-bottom:calc(var(--actionbar-h) + 32px + var(--safe-b)); }
.shell-layout--plain { height:auto; overflow:visible; }
.shell-layout--plain .shell-main { padding:0; overflow:visible; }
.shell-layout--plain .shell-inner { max-width:none; }
@media (max-width:768px) {
  .shell-layout { height:auto; min-height:calc(100dvh - 3px); overflow:visible; }
  .shell-main { overflow:visible; padding-bottom:calc(16px + var(--safe-b)); }
  .shell-main.has-tabs { padding-bottom:calc(var(--tab-h) + var(--safe-b) + 16px); }
  .shell-main.has-actionbar { padding-bottom:calc(var(--actionbar-h) + 32px + var(--safe-b)); }
  .shell-main.has-tabs.has-actionbar { padding-bottom:calc(var(--tab-h) + var(--actionbar-h) + 32px + var(--safe-b)); }
}
</style>
