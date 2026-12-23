<script setup>
/**
 * UiBadge · 数字角标（01 §5.4 + 03-component-states.md §3.4）
 * 18×18（≥2 位数时 padding 0 5px），底 danger，白字 11/600，外描边 2px 同底色
 * - Badge 是装饰性角标：不响应指针、不可聚焦（焦点给父元素）
 * - disabled 实际语义是「事件不存在」→ 业务层应不渲染，这里提供置灰版兜底
 */
import { computed } from 'vue'

const props = defineProps({
  value: { type: [Number, String], default: 0 },
  max: { type: Number, default: 99 },
  dot: Boolean,
  muted: Boolean,
})

const text = computed(() => {
  if (props.dot) return ''
  const n = Number(props.value)
  if (!Number.isFinite(n)) return String(props.value)
  return n > props.max ? `${props.max}+` : String(n)
})
</script>

<template>
  <span
    v-if="dot"
    class="ui-badge ui-badge--dot"
    :class="{ 'is-muted': muted }"
    aria-hidden="true"
  />
  <span v-else class="ui-badge" :class="{ 'is-muted': muted }">{{ text }}</span>
</template>

<style scoped>
.ui-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  border-radius: var(--r-pill);
  background: var(--danger);
  color: #fff;
  font-size: var(--fs-micro);
  font-weight: 600;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  /* 外描边 2px 同底色，防压在图上糊掉 */
  box-shadow: 0 0 0 2px var(--badge-ring, var(--card-bg));
}
.ui-badge--dot {
  min-width: 8px;
  width: 8px;
  height: 8px;
  padding: 0;
}
.ui-badge.is-muted {
  background: var(--n-400);
}
</style>
