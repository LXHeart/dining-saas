<script setup>
/**
 * 应用外壳：
 *  - 全局 3px 品牌线（视觉规范 §2.6：平台蓝渐变，所有页面顶部物理锚点，含登录页）；
 *  - meta.noLayout（登录页）裸渲染，其余路由套 MainLayout；
 *  - Toast / Confirm 全局宿主（api client 的统一错误弹层依赖它们，见 CONVENTIONS.md）。
 */
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import MainLayout from '@/layouts/MainLayout.vue'
import ToastHost from '@/components/ToastHost.vue'
import ConfirmDialog from '@/components/ConfirmDialog.vue'

const route = useRoute()
const isBare = computed(() => !!route.meta.noLayout)
</script>

<template>
  <div class="brand-line" aria-hidden="true"></div>

  <MainLayout v-if="!isBare">
    <RouterView />
  </MainLayout>
  <RouterView v-else />

  <ToastHost />
  <ConfirmDialog />
</template>
