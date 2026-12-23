<script setup>
/**
 * UiSkeleton · 骨架屏（§5.11）
 * 底 #EFEAE5 → 高光 #F7F4F1，1.2s shimmer；圆角跟随目标元素
 * variant: text / rect / circle / card（卡片流竖排块，含 72×72 图块）/ table（8 行 × 列块）
 * 提示：请求 >300ms 才显示（避免闪烁）—— 由调用方控制，或配合 <Suspense>
 */
defineProps({
  variant: {
    type: String,
    default: 'text',
    validator: (v) => ['text', 'rect', 'circle', 'card', 'table'].includes(v),
  },
  count: { type: Number, default: 1 },
  width: { type: String, default: '' },
  height: { type: String, default: '' },
  radius: { type: String, default: '' },
})
</script>

<template>
  <!-- 卡片流骨架 -->
  <div v-if="variant === 'card'" class="ui-skel-list">
    <div v-for="i in count" :key="i" class="ui-skel-card">
      <div class="ui-skel ui-skel-thumb" />
      <div class="ui-skel-card__lines">
        <div class="ui-skel ui-skel-line" style="width: 60%" />
        <div class="ui-skel ui-skel-line" style="width: 40%; height: 12px" />
        <div class="ui-skel ui-skel-line" style="width: 30%; height: 16px" />
      </div>
    </div>
  </div>

  <!-- 表格骨架 -->
  <div v-else-if="variant === 'table'" class="ui-skel-table">
    <div v-for="i in count || 8" :key="i" class="ui-skel-row">
      <div class="ui-skel ui-skel-line" style="width: 24%" />
      <div class="ui-skel ui-skel-line" style="width: 16%" />
      <div class="ui-skel ui-skel-line" style="width: 12%" />
      <div class="ui-skel ui-skel-line" style="width: 18%" />
      <div class="ui-skel ui-skel-line" style="width: 14%" />
    </div>
  </div>

  <!-- 基础块 -->
  <template v-else>
    <div
      v-for="i in count"
      :key="i"
      class="ui-skel"
      :class="`ui-skel--${variant}`"
      :style="{ width: width || undefined, height: height || undefined, borderRadius: radius || undefined }"
    />
  </template>
</template>

<style scoped>
.ui-skel {
  background-color: var(--n-100);
  background-image: linear-gradient(90deg, var(--n-100) 25%, var(--n-50) 37%, var(--n-100) 63%);
  background-size: 200% 100%;
  animation: ui-shimmer 1.2s ease-in-out infinite;
}
.ui-skel--text {
  height: 14px;
  border-radius: var(--r-xs);
}
.ui-skel--rect {
  height: 72px;
  border-radius: var(--r-sm);
}
.ui-skel--circle {
  width: 40px;
  height: 40px;
  border-radius: 50%;
}

.ui-skel-list {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}
.ui-skel-card {
  display: flex;
  gap: 12px;
  padding: var(--card-pad);
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
}
.ui-skel-thumb {
  width: 72px;
  height: 72px;
  border-radius: var(--r-sm);
  flex: none;
}
.ui-skel-card__lines {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 8px;
  justify-content: center;
}
.ui-skel-line {
  height: 14px;
  border-radius: var(--r-xs);
}

.ui-skel-table {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: var(--card-pad);
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
}
.ui-skel-row {
  display: flex;
  gap: 16px;
}
.ui-skel-row .ui-skel-line {
  height: 16px;
  border-radius: var(--r-xs);
}

@media (prefers-reduced-motion: reduce) {
  .ui-skel {
    animation: none;
  }
}
</style>
