<script setup>
/**
 * InstallBanner · 安装引导横幅（P2，最低优先级）
 *
 * ★ 为什么要从 BannerSlot 里拆出来：
 *   1. **体积**：BannerSlot 挂在 AppShell = 首屏关键路径。安装引导要 3 个不同自然日
 *      + 停留 60s 才可能触发，绝大多数会话**永远看不到**，却要为它付首屏字节。
 *      拆成独立异步组件 + `v-if` 预闸门后，整块（含 7 kB 的状态机）不进主 chunk。
 *   2. **优先级**：安装引导是唯一「可被 P0/P1 抢占」的那一条。把它关进自己的组件后，
 *      BannerSlot 只需在 P0/P1 缺席时才让它挂载，「同一时刻只有一条」由结构保证，
 *      不再依赖 slot 计算顺序这种容易写错的隐式约定。
 *
 * 判定仍由 useInstallPrompt 独自裁决（05 §B.1.1 六条），本组件只负责「把状态机拉进来」。
 */
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { Store, X } from '@/icons.js'
import { useToastStore } from '@/stores/toast.js'

const emit = defineEmits(['shown', 'hidden'])

const toast = useToastStore()
const mod = shallowRef(null)
/** true = 状态机还在加载，此刻**不渲染**（宁可少一条横幅，也不渲染半截状态） */
const ready = ref(false)
/** 已经真正显示过（资格通过 → 横幅真的进 DOM） */
let shown = false

onMounted(async () => {
  const m = await import('@/composables/useInstallPrompt.js')
  mod.value = m
  ready.value = true
})

/**
 * 规则 2（05 §B.4.2）：被 P0/P1 抢占时**不计入 dismissedCount**
 * （用户根本没看到，不算拒绝），只把 lastShownAt 后挪一天，明天可重试。
 * 抢占的信号就是本组件被卸载 —— 所以在卸载钩子里区分「已展示过」与「未展示过」：
 *   展示过 → 用户看了但没表态，仍按被抢占处理（noteSuppressed，不加计数）
 *   没展示 → 状态机刚加载就被卸载，什么都不记
 */
onBeforeUnmount(() => {
  if (!shown || !mod.value) return
  mod.value.noteSuppressed?.()
  emit('hidden')
})

const eligible = computed(() => !!mod.value && !mod.value.isStandalone() && mod.value.installEligible.value)

// 资格成立后横幅才真的进 DOM —— 用 watch 而不是放在 onMounted 里，
// 因为 installEligible 要等状态机加载完（eligible 由 mod 驱动）才可能为真。
watch(eligible, (v) => {
  if (v && !shown) {
    shown = true
    emit('shown')
  }
})

async function onClick() {
  const m = mod.value
  if (!m) return
  if (m.canNativeInstall.value) {
    // Android：用户点了才调 prompt()（拦截在 useInstallPrompt.interceptInstallPrompt()）
    const outcome = await m.promptInstall()
    if (outcome === 'accepted') {
      // 不能说谎：accepted 只代表用户确认了系统对话框
      toast.success('已添加到桌面，回到手机桌面就能看到「店小管」')
    }
    // dismissed 不发 Toast —— 用户自己取消了，再说一句就是骚扰（05 §B.2.1）
  } else {
    // iOS 无 beforeinstallprompt；桌面 Chrome 也无原生入口 → 都走三步教学 Sheet
    m.iosGuide.show(true)
  }
}

function onClose() {
  mod.value?.bumpDismissed?.()
  emit('hidden')
}
</script>

<template>
  <div v-if="ready && eligible" class="ui-banner-slot ui-banner-slot--install" role="status">
    <Store :size="16" />
    <!-- 文案铁律：不出现「PWA / 安装」这类术语（05 §B.2） -->
    <span class="ui-banner-slot__text">把「店小管」放到手机桌面，下次点图标就能直接开台结账</span>
    <button type="button" class="ui-banner-slot__btn ui-focusable" @click="onClick">放到桌面</button>
    <!-- ✕ 是「关闭」不是「以后再说」：引导本身不阻塞，用户不需要「稍后」这个选项 -->
    <button type="button" class="ui-banner-slot__close ui-focusable" aria-label="关闭" @click="onClose">
      <X :size="18" />
    </button>
  </div>
</template>

<style scoped>
/*
 * 颜色 / 间距 / 圆角全部取既有 token，零新增色阶。
 * P2 是**中性灰**（--info-*），不是琥珀：安装引导不是警告，商户层禁用蓝色，
 * 「有坏事了」的颜色不该出现在一条促销引导上。
 */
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
  background: var(--info-bg);
  border-bottom: 1px solid var(--info-border);
  color: var(--info-text);
}
.ui-banner-slot__text {
  flex: 1;
  min-width: 0;
}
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
.ui-banner-slot__close {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: inherit;
  cursor: pointer;
  transition: background-color var(--dur-micro) var(--ease);
}
.ui-banner-slot__close:active {
  background: var(--ui-active-bg);
}
</style>
