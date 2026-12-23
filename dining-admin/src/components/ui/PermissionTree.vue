<script setup>
/**
 * PermissionTree · 分组权限树（02 §2.7）
 * 手机编辑权限用树而不是矩阵：一行 = 一个热区（48px 通栏），触屏可靠；
 * 点一个 18×18 的勾选框在手机上误触率极高。
 * - 父项：三态（全选 / 半选 / 未选）→ 用 UiSwitch 表示整体开关
 * - 子项：18×18 勾选框 + 44×44 热区
 * - 超管账号：整体置灰、全选且 disabled
 */
import { computed } from 'vue'
import UiSwitch from './UiSwitch.vue'
import UiTag from './UiTag.vue'
import { Check } from '@/icons.js'

const props = defineProps({
  /** [{ group, code, children: [{ code, label }] }] */
  groups: { type: Array, required: true },
  /** 已选中的权限点 */
  modelValue: { type: Array, default: () => [] },
  disabled: Boolean,
  /** 超管：全选且不可改 */
  locked: Boolean,
  /**
   * 「为什么不能点」的可见说明（§4.8）—— 主通道是**相邻可见 12px 文案**，
   * 用 --n-600（4.75:1），不用 disabled 配色（--n-500 只有 2.69:1）。
   * 同时挂 aria-describedby，让读屏也能读到。
   */
  hint: { type: String, default: '' },
})

const emit = defineEmits(['update:modelValue'])

const selected = computed(() => new Set(props.modelValue))
const blocked = computed(() => props.disabled || props.locked)
const hintId = `pt-hint-${Math.random().toString(36).slice(2, 8)}`

function has(code) {
  return props.locked || selected.value.has(code)
}

function groupState(g) {
  const codes = g.children.map((c) => c.code)
  const on = codes.filter((c) => has(c)).length
  return on === 0 ? 'none' : on === codes.length ? 'all' : 'partial'
}

function toggle(code, on) {
  if (props.disabled || props.locked) return
  const next = new Set(selected.value)
  if (on) next.add(code)
  else next.delete(code)
  emit('update:modelValue', [...next])
}

function toggleGroup(g, on) {
  if (props.disabled || props.locked) return
  const next = new Set(selected.value)
  g.children.forEach((c) => (on ? next.add(c.code) : next.delete(c.code)))
  emit('update:modelValue', [...next])
}
</script>

<template>
  <div class="pt" :class="{ 'is-disabled': blocked }">
    <!-- 「为什么不能点」：相邻可见 12px，作为 aria-describedby 的目标 -->
    <p v-if="hint && blocked" :id="hintId" class="pt__hint">{{ hint }}</p>

    <div v-for="g in groups" :key="g.code" class="pt__group">
      <div class="pt__parent">
        <span class="pt__parent-label">{{ g.group }}</span>
        <UiTag v-if="groupState(g) === 'partial'" tone="warning" size="sm">部分</UiTag>
        <UiSwitch
          :model-value="groupState(g) === 'all'"
          :disabled="disabled || locked"
          :label="g.group"
          @update:model-value="toggleGroup(g, $event)"
        />
      </div>

      <button
        v-for="c in g.children"
        :key="c.code"
        type="button"
        class="pt__child"
        role="checkbox"
        :aria-checked="has(c.code)"
        :aria-disabled="blocked || undefined"
        :aria-describedby="blocked && hint ? hintId : undefined"
        @click="toggle(c.code, !has(c.code))"
      >
        <span class="pt__box" :class="{ 'is-on': has(c.code) }">
          <Check v-if="has(c.code)" :size="14" />
        </span>
        <span class="pt__child-label">{{ c.label }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.pt {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.pt__group {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  overflow: hidden;
}
.pt__parent {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: var(--tap-min);
  padding: 4px 8px 4px 16px;
}
.pt__parent-label {
  flex: 1;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}

/* 一行 = 一个热区，48px 通栏 */
.pt__child {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 48px;
  padding: 0 16px 0 24px;
  border: 0;
  border-top: 1px solid var(--divider);
  background: transparent;
  color: var(--n-800);
  font-size: var(--fs-body);
  text-align: left;
  cursor: pointer;
}
.pt__child:active:not([aria-disabled='true']) {
  background: var(--ui-active-bg);
}
/* 用 aria-disabled 而不是原生 disabled：原生 disabled 会把控件移出焦点顺序，
   键盘与读屏都到不了「为什么不能点」的说明（§4.8） */
.pt__child[aria-disabled='true'] {
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}
.pt__hint {
  margin: 0 0 4px;
  font-size: var(--fs-label);
  /* 「为什么不能点」恰恰是此刻最需要被读到的信息 → --n-600（4.75:1），不用 disabled 色 */
  color: var(--n-600);
}
.pt__box {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border: 1px solid var(--n-400);
  border-radius: var(--r-xs);
  background: var(--n-0);
  color: #fff;
  flex: none;
}
.pt__box.is-on {
  background: var(--brand-600); /* 白勾在 #FF6B35 上只有 2.84:1，用 #D6430B */
  border-color: var(--brand-600);
}
.pt.is-disabled .pt__box.is-on {
  background: var(--brand-200);
  border-color: var(--brand-200);
}
</style>
