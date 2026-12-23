<script setup>
/**
 * UiCard · 卡片（01 §5.2 + 03-component-states.md §3.2）
 * 白底 + 1px 暖灰边 + sh-xs + radius 12 + padding 16/20
 * - selected：1.5px 品牌橙边 + 底 brand-50 + 右上角对勾角标
 * - muted：去饱和（售罄 / 停用）　- disabled：底 warm-50 + 字 warm-600（禁用不用 opacity）
 * - clickable 时自动补 role / tabindex / Enter·Space（03 §2.1-5）
 */
defineProps({
  selected: Boolean,
  muted: Boolean,
  disabled: Boolean,
  hoverable: Boolean,
  clickable: Boolean,
  padded: { type: Boolean, default: true },
})

const emit = defineEmits(['click'])

function onKeydown(e) {
  if (e.key === 'Enter' || e.key === ' ') {
    e.preventDefault()
    emit('click', e)
  }
}
</script>

<template>
  <div
    class="ui-card"
    :class="[
      {
        'is-selected': selected,
        'is-muted': muted,
        'is-disabled': disabled,
        'is-hoverable': hoverable,
        'is-clickable': clickable && !disabled,
        'ui-focusable': clickable && !disabled,
      },
    ]"
    :role="clickable ? 'button' : undefined"
    :tabindex="clickable && !disabled ? 0 : undefined"
    :aria-disabled="disabled || undefined"
    @click="clickable && !disabled && emit('click', $event)"
    @keydown="clickable && !disabled && onKeydown($event)"
  >
    <span v-if="selected" class="ui-card__check" aria-hidden="true">
      <svg viewBox="0 0 20 20" fill="none">
        <!-- 橙底白勾只有 2.84:1，改用 brand-600 #D6430B（白勾 4.50:1） -->
        <circle cx="10" cy="10" r="10" fill="var(--brand-600)" />
        <path d="M5.6 10.4l2.8 2.8 6-6" stroke="#fff" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" />
      </svg>
    </span>

    <header v-if="$slots.header" class="ui-card__header">
      <slot name="header" />
    </header>
    <div class="ui-card__body" :class="{ 'no-pad': !padded }">
      <slot />
    </div>
    <footer v-if="$slots.footer" class="ui-card__footer">
      <slot name="footer" />
    </footer>
  </div>
</template>

<style scoped>
.ui-card {
  position: relative;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-xs);
  transition: box-shadow var(--dur-micro) var(--ease), background-color var(--dur-micro) var(--ease),
    border-color var(--dur-micro) var(--ease);
}
.ui-card__body {
  padding: var(--card-pad);
}
.ui-card__body.no-pad {
  padding: 0;
}
.ui-card__header,
.ui-card__footer {
  padding: 12px var(--card-pad);
}
.ui-card__header {
  border-bottom: 1px solid var(--divider);
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.ui-card__footer {
  border-top: 1px solid var(--divider);
}

/* hover：仅指针设备，KDS 不定义 */
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-card.is-hoverable:hover {
    box-shadow: var(--sh-md);
  }
}

/* active：触屏唯一反馈（03 规则 C） */
.ui-card.is-clickable {
  cursor: pointer;
}
.ui-card.is-clickable:active {
  background: var(--ui-active-bg);
}

/*
 * disabled：显式色值，不用 opacity（03 规则 B）。
 * ★ 文字用 --ui-disabled-text #8C8177（3.47），**不要提档**：
 *   禁用卡必须「看起来就是禁用的」。提到 --n-700（6.85）后它只比正常卡差一点，
 *   用户会去点它 —— 那比差 0.86 的对比度严重得多。禁用态 WCAG 1.4.3 本就豁免，
 *   我们自己的下限是 3:1，3.47 达标。全站禁用文字统一这个色，UiCard 原本是唯一例外。
 */
.ui-card.is-disabled {
  background: var(--n-50);
  border-color: var(--border);
  color: var(--ui-disabled-text);
  box-shadow: none;
  cursor: not-allowed;
}

.ui-card.is-selected {
  border-color: var(--brand-500);
  border-width: 1.5px;
  background: var(--brand-50);
}
.ui-card.is-selected .ui-card__body,
.ui-card.is-selected .ui-card__header,
.ui-card.is-selected .ui-card__footer {
  padding-left: calc(var(--card-pad) - 0.5px);
  padding-right: calc(var(--card-pad) - 0.5px);
}

/*
 * muted（售罄 / 停用）：**图片去饱和 + 卡面文字降调，但状态 Tag 保持原色**。
 * ⚠️ 不要「修正」成整卡 filter: saturate() / opacity ——
 *   那会把红色「售罄」Tag 一起洗成灰，丢掉状态的颜色编码，
 *   而这个红 Tag 恰恰是列表里唯一需要被一眼看到的信号（01 §2.4「有标记 = 要处理」）。
 *   表格形态同口径：见 UiTable 的 .ui-table__row.is-muted。
 */
/*
 * 文字降调用 --n-700 而不是 --n-600：卡底是可切换的（白 / 选中后 --brand-50 #FFF5F0），
 * 按「最差的那个底」取色 —— --n-600 在 #FFF5F0 上只有 4.42 ❌，--n-700 是 7.00 ✅。
 * 这样 .is-muted + .is-selected 同时命中也自动达标，不用写组合选择器。
 */
.ui-card.is-muted {
  color: var(--n-700);
}
.ui-card.is-muted :deep(img) {
  opacity: 0.6;
  filter: saturate(0.4);
}

.ui-card__check {
  position: absolute;
  top: 8px;
  right: 8px;
  width: 20px;
  height: 20px;
  z-index: 1;
}
.ui-card__check svg {
  width: 20px;
  height: 20px;
  display: block;
}
</style>
