<script setup>
/**
 * before/after 快照单侧面板（F-07 行展开，审计核心）：
 * - 按 JSON key 排序逐行展示；「值有变化 / 仅一侧存在」的 key 高亮（浅蓝底 + 左侧蓝条）；
 * - 已知分值字段（amount / priceAmount）保留原文（审计保真）并附「≈ ¥xx.xx」元换算注释；
 * - 非法 JSON 容错：按原文展示并标注（F-07「非法 JSON 容错」）；
 * - 无快照：占位提示（创建类操作常只有 after）。
 * side 结构由父页 snapshotView() 生成：
 *   { kind: 'none' } | { kind: 'bad', raw } | { kind: 'lines', lines: [{ key, text, moneyText, changed }] }
 */
import { AlertTriangle } from 'lucide-vue-next'

defineProps({
  side: { type: Object, required: true },
})
</script>

<template>
  <div v-if="side.kind === 'none'" class="snap snap--none">— 无快照 —</div>

  <div v-else-if="side.kind === 'bad'" class="snap snap--bad">
    <p class="snap__note">
      <AlertTriangle :size="12" aria-hidden="true" />
      快照非合法 JSON，按原文展示（审计容错）
    </p>
    <div class="snap__raw">{{ side.raw }}</div>
  </div>

  <div v-else class="snap">
    <div
      v-for="line in side.lines"
      :key="line.key !== '' ? line.key : line.text"
      class="snap__line"
      :class="{ 'is-changed': line.changed }"
    >
      <span v-if="line.key !== ''" class="snap__key">"{{ line.key }}"</span><span v-if="line.key !== ''">: </span><span>{{ line.text }}</span><span v-if="line.moneyText" class="snap__money"> ≈ ¥{{ line.moneyText }}</span>
    </div>
  </div>
</template>

<style scoped>
.snap {
  background: var(--card-bg);
  border: 1px solid var(--divider);
  border-radius: var(--r-xs);
  padding: 10px 12px;
  font-family: var(--font-mono);
  font-size: var(--fs-caption);
  line-height: 1.6;
  color: var(--n-800);
  min-width: 0;
}
.snap--none {
  background: var(--n-50);
  border-style: dashed;
  color: var(--n-700); /* 非纯白底（--n-50）用 700（灰阶降级铁律） */
  font-family: var(--font-sans);
  text-align: center;
}
.snap--bad {
  background: var(--warning-bg);
  border-color: var(--warning-border);
}
.snap__note {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 6px;
  font-family: var(--font-sans);
  font-size: var(--fs-micro);
  color: var(--warning-text);
}
.snap__raw {
  white-space: pre-wrap;
  word-break: break-all;
}
.snap__line {
  white-space: pre-wrap;
  word-break: break-all;
  padding: 1px 6px;
  margin: 0 -6px;
  border-radius: var(--r-xs);
}
/* 值有变化 / 仅一侧存在的 key：浅蓝底 + 左侧 2px 品牌条 */
.snap__line.is-changed {
  background: var(--brand-50);
  box-shadow: inset 2px 0 0 0 var(--brand-500);
}
.snap__key {
  color: var(--brand-700); /* 白底 8.72:1 */
}
.snap__money {
  color: var(--n-700); /* 可能落在 --brand-50 高亮底上，统一 700 */
}
</style>
