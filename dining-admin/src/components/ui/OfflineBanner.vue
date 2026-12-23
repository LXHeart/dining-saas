<script setup>
/**
 * OfflineBanner · 离线 / 断线横幅（02 §4.4 / §5.3）
 * - 顶部琥珀 banner，z-48：「当前离线，数据更新于 10:24」+ 内容仍可浏览
 * - KDS 断线：红色条 + 「重连中…」；离线仍允许接单 / 完成（操作进本地队列）
 */
import { WifiOff } from '@/icons.js'

defineProps({
  show: Boolean,
  /** 离线时的最后更新时间；KDS 断线时传空 */
  updatedAt: { type: String, default: '' },
  variant: {
    type: String,
    default: 'offline', // offline | reconnecting
  },
})
</script>

<template>
  <Transition name="ui-banner">
    <div v-if="show" class="ui-offline" :class="`ui-offline--${variant}`" role="status">
      <WifiOff :size="16" />
      <span v-if="variant === 'reconnecting'">连接已断开，正在重连…（操作会先记在本地）</span>
      <span v-else>
        当前离线<template v-if="updatedAt">，数据更新于 {{ updatedAt }}</template>
      </span>
      <slot />
    </div>
  </Transition>
</template>

<style scoped>
.ui-offline {
  position: sticky;
  top: 0;
  z-index: var(--z-banner);
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 36px;
  padding: 6px 16px;
  background: var(--warning-bg);
  border-bottom: 1px solid var(--warning-border);
  color: var(--warning-text);
  font-size: var(--fs-caption);
  font-weight: 500;
}
.ui-offline--reconnecting {
  background: var(--danger-bg);
  border-bottom-color: var(--danger-border);
  color: var(--danger-text);
}

.ui-banner-enter-active,
.ui-banner-leave-active {
  transition: opacity var(--dur-base) var(--ease), transform var(--dur-base) var(--ease);
}
.ui-banner-enter-from,
.ui-banner-leave-to {
  opacity: 0;
  transform: translateY(-8px);
}
</style>
