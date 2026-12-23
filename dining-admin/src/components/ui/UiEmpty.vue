<script setup>
/**
 * UiEmpty · 空状态（§5.10）
 * 96×96 线性橙描边插画（1.75px，#FF9560 / #FFD2BC）+ 标题 15/600 + 说明 13px（≤2 行）+ 1 个按钮
 * illustration: plate（空盘，菜品）/ order（空订单纸）/ table（空桌台）/ none
 * kind: 'empty' | 'error'（错误态用 danger 图标 + 重试按钮，且必须给出可读原因）
 */
defineProps({
  title: { type: String, default: '暂无数据' },
  description: { type: String, default: '' },
  illustration: {
    type: String,
    default: 'plate',
  },
  kind: {
    type: String,
    default: 'empty',
  },
})
</script>

<template>
  <div class="ui-empty">
    <slot name="illustration">
      <svg
        v-if="illustration !== 'none'"
        class="ui-empty__art"
        viewBox="0 0 96 96"
        fill="none"
        aria-hidden="true"
      >
        <!-- 空盘子 -->
        <template v-if="illustration === 'plate' && kind === 'empty'">
          <ellipse cx="48" cy="54" rx="30" ry="18" stroke="#FFD2BC" stroke-width="1.75" />
          <path d="M22 54c0 9.5 11.6 17 26 17s26-7.5 26-17" stroke="#FF9560" stroke-width="1.75" stroke-linecap="round" />
          <path d="M36 36c0-4 4-6 6-3M54 30c2-2 5-1 5 2" stroke="#FFD2BC" stroke-width="1.75" stroke-linecap="round" />
        </template>
        <!-- 空订单纸 -->
        <template v-else-if="illustration === 'order' && kind === 'empty'">
          <rect x="28" y="20" width="40" height="56" rx="6" stroke="#FFD2BC" stroke-width="1.75" />
          <path d="M38 36h20M38 46h20M38 56h12" stroke="#FF9560" stroke-width="1.75" stroke-linecap="round" />
        </template>
        <!-- 空桌台 -->
        <template v-else-if="illustration === 'table' && kind === 'empty'">
          <circle cx="48" cy="44" r="20" stroke="#FFD2BC" stroke-width="1.75" />
          <path d="M48 64v14M34 78h28" stroke="#FF9560" stroke-width="1.75" stroke-linecap="round" />
        </template>
        <!-- 错误态 -->
        <template v-else>
          <circle cx="48" cy="48" r="26" stroke="var(--danger-border)" stroke-width="1.75" />
          <path d="M48 36v16M48 60v2" stroke="var(--danger)" stroke-width="1.75" stroke-linecap="round" />
        </template>
      </svg>
    </slot>

    <p class="ui-empty__title">{{ title }}</p>
    <p v-if="description" class="ui-empty__desc">{{ description }}</p>

    <div v-if="$slots.action" class="ui-empty__action">
      <slot name="action" />
    </div>
  </div>
</template>

<style scoped>
.ui-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  padding: 48px 24px;
}
.ui-empty__art {
  width: 96px;
  height: 96px;
  margin-bottom: 16px;
}
.ui-empty__title {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.ui-empty__desc {
  margin: 6px 0 0;
  max-width: 32em;
  font-size: var(--fs-caption);
  color: var(--n-600);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.ui-empty__action {
  margin-top: 16px;
}
</style>
