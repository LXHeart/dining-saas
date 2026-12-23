<script setup>
/**
 * BannerSlot · 唯一横幅槽（05 §B.4）
 *
 * 为什么要一个槽：OfflineBanner 之前只挂在 KitchenPage，其余页面没有全局离线横幅；
 * 而安装引导又必须以「顶部可关闭 banner」出现 —— 若两处各自渲染，就会出现两条 z-48 横幅叠加。
 * 本组件在 AppShell 内、TopBar 之下只渲染 **一条**，按优先级取第一个为真者：
 *   P0-1 KDS 断线 reconnecting（红）
 *   P0-2 离线 offline（琥珀）
 *   P1   SW 新版本 update（琥珀 + 刷新按钮）
 *   P2   安装引导 install（中性 --info-*，**不是**琥珀警告色）→ InstallBanner
 *   P3   什么都不渲染（不留 0 高度空占位，否则顶栏下会多一条缝）
 *
 * 协同规则（05 §B.4.2）：
 *  1. P0 / P1 存在时禁止渲染 P2；
 *  2. 被抢占不计入 dismissedCount（用户没看到就不算拒绝），只把 lastShownAt 后挪一天；
 *  3. 同一时刻只有一条 DOM。KDS 是全屏作业态，保留它自己的 OfflineBanner 实例，
 *     但 KDS 路由（route.meta.kds）不参与 P2 安装引导。
 *
 * ★ P0/P1 与 P2 的分界是**结构性的**，不是靠 slot 计算顺序：
 *   P0/P1 全部只依赖 props，首帧同步可得 —— 断网时必须**立刻**看到横幅，
 *   不能等一个动态 import。P2（安装引导）是唯一可被抢占的一条，已拆成异步子组件
 *   InstallBanner，由 `v-if` 保证 P0/P1 在场时它根本不挂载。
 *   顺带把 7 kB 的装机体（05 §B.1 状态机）挡在首屏关键路径之外。
 */
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { WifiOff } from '@/icons.js'
import { maybeInstallEligible } from '@/composables/useInstallGate.js'

/**
 * ★ 必须 defineAsyncComponent，不能静态 import：
 *   静态 import 会让 InstallBanner 及其 7 kB 装机体进入**主 chunk**（它挂在 AppShell
 *   = 首屏关键路径）。实测静态 import 时主 chunk 165.37 kB，超 ≤165 kB 预算；
 *   改成异步组件后整块落到独立 chunk，首屏只多一个 0 字节的组件壳。
 *   `v-if="installVisible"` 已经保证只有真正该显示引导时才会去下载它。
 */
const InstallBanner = defineAsyncComponent(() => import('./InstallBanner.vue'))

const props = defineProps({
  /** 离线（!navigator.onLine 或 02 §4.4 判定），由宿主传入 */
  offline: Boolean,
  /** 离线时的最后更新时间，如 '10:24' */
  updatedAt: { type: String, default: '' },
  /** KDS 心跳断线重连中 */
  reconnecting: Boolean,
  /** SW 检测到新版本 */
  updateReady: Boolean,
  /** 宿主强制不渲染安装引导（如 KDS 路由短路）；组件内部也会按 route.meta.kds 短路 */
  suppressInstall: Boolean,
})

const emit = defineEmits(['refresh'])

let route = null
try {
  route = useRoute()
} catch {
  /* 在 router 上下文外（单测 / KitchenSink）也能渲染 */
}
const isKdsRoute = computed(() => !!(route && route.meta && route.meta.kds))

/** P0 / P1：只依赖 props，永远同步可得 */
const urgent = computed(() => {
  if (props.reconnecting) return 'reconnecting'
  if (props.offline) return 'offline'
  if (props.updateReady) return 'update'
  return null
})

/**
 * 规则 1：P0 / P1 存在时禁止渲染 P2 —— 用 `v-if` 挡在**挂载**层面，
 * 而不是在子组件内部算一遍 eligibility（那样 P2 的状态机仍会被拉进首屏）。
 * 预闸门 maybeInstallEligible() 只是一道**体积闸门**（绝大多数会话直接否决），
 * 真正的六条资格判定由 useInstallPrompt 独自裁决，见 useInstallGate 注释。
 *
 * 规则 2（被抢占不计入 dismissedCount，只把 lastShownAt 后挪一天）现在由结构保证：
 * P0/P1 抢占时 InstallBanner 被 v-if 卸载、随之 onBeforeUnmount，状态机由
 * InstallBanner 在卸载时记 noteSuppressed —— 用户没看到就不算拒绝，且冷却顺延一天。
 */
const installVisible = computed(
  () => !urgent.value && !props.suppressInstall && !isKdsRoute.value && maybeInstallEligible(),
)
</script>

<template>
  <!--
    P2 安装引导：独立异步子组件，且被 `installVisible`（= P0/P1 全缺席）挡在挂载层面。
    规则 1「P0/P1 存在时禁止渲染 P2」因此是**结构性**成立的 ——
    离线时这个 v-if 直接为 false，InstallBanner 不会挂载、装机体也不会被拉进来。
    ★ 不监听 @hidden：被抢占 / 用户关闭后的记账都在 InstallBanner 内部完成
      （onBeforeUnmount → noteSuppressed，关闭 → bumpDismissed），父级无需再记一次。
      之前这里挂着 `@hidden="suppressionNoted = true"`，而 suppressionNoted 已在拆分时删除 ——
      用户真去关安装引导时会在模板求值里抛 ReferenceError（默认场景不显示 P2，所以没被测到）。
  -->
  <InstallBanner v-if="installVisible" />

  <!-- P0-1 / P0-2 / P1：只依赖 props，首帧同步可得，断网时立刻可见 -->
  <Transition name="ui-banner">
    <div
      v-if="urgent"
      class="ui-banner-slot"
      :class="`ui-banner-slot--${urgent}`"
      role="status"
    >
      <WifiOff :size="16" />

      <!-- P0-1 / P0-2 / P1 文案沿用 OfflineBanner 规格 -->
      <span v-if="urgent === 'reconnecting'" class="ui-banner-slot__text">
        连接已断开，正在重连…（操作会先记在本地）
      </span>
      <span v-else-if="urgent === 'offline'" class="ui-banner-slot__text">
        当前离线<template v-if="updatedAt">，数据更新于 {{ updatedAt }}</template>
      </span>
      <span v-else class="ui-banner-slot__text">有新版本，点击刷新</span>

      <button
        v-if="urgent === 'update'"
        type="button"
        class="ui-banner-slot__btn ui-focusable"
        @click="emit('refresh')"
      >
        刷新
      </button>
    </div>
  </Transition>
</template>

<style scoped>
.ui-banner-slot {
  position: sticky;
  top: 0;
  z-index: var(--z-banner);
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 36px;
  padding: 6px 16px;
  font-size: var(--fs-caption);
  font-weight: 500;
}
.ui-banner-slot__text {
  flex: 1;
  min-width: 0;
}
/* P0-2 / P1：琥珀（沿用 OfflineBanner 规格，不要新增视觉组件） */
.ui-banner-slot--offline,
.ui-banner-slot--update {
  background: var(--warning-bg);
  border-bottom: 1px solid var(--warning-border);
  color: var(--warning-text);
}
/* P0-1：KDS 断线，红 */
.ui-banner-slot--reconnecting {
  background: var(--danger-bg);
  border-bottom: 1px solid var(--danger-border);
  color: var(--danger-text);
}
/* 主按钮：ghost 文字按钮，热区 ≥44×44 */
.ui-banner-slot__btn {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: var(--tap-min);
  min-height: var(--tap-min);
  padding: 0 10px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: inherit;
  font-size: var(--fs-caption);
  font-weight: 600;
  cursor: pointer;
  transition: background-color var(--dur-micro) var(--ease);
}
.ui-banner-slot__btn:active {
  background: var(--ui-active-bg);
}
.ui-banner-enter-active,
.ui-banner-leave-active {
  transition:
    opacity var(--dur-base) var(--ease),
    transform var(--dur-base) var(--ease);
}
.ui-banner-enter-from,
.ui-banner-leave-to {
  opacity: 0;
  transform: translateY(-8px);
}
</style>
