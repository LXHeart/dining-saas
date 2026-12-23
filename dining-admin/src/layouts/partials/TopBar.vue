<script setup>
/**
 * TopBar · 顶部标题栏（01 §4.1 / 02 §0.4）
 * - 手机 48px / 平板桌面 56px；sticky z-40
 * - 左：返回箭头（二级页）或店名（一级页）；中：页面标题 title-page；右：工具图标区 + 头像 popup
 * - variant=brand：橙渐变底（作业态标识，桌台 / KDS）
 */
import { ChevronLeft } from '@/icons.js'
import AvatarMenu from '@/components/ui/AvatarMenu.vue'

defineProps({
  title: { type: String, default: '' },
  subtitle: { type: String, default: '' },
  back: Boolean,
  variant: { type: String, default: 'plain' }, // plain | brand
  showAvatar: { type: Boolean, default: true },
})

const emit = defineEmits(['back'])
</script>

<template>
  <header class="topbar" :class="`topbar--${variant}`">
    <div class="topbar__side">
      <button v-if="back" type="button" class="topbar__btn ui-focusable" aria-label="返回" @click="emit('back')">
        <ChevronLeft :size="24" />
      </button>
      <slot v-else name="left" />
    </div>

    <div class="topbar__center">
      <h1 class="topbar__title">{{ title }}</h1>
      <p v-if="subtitle" class="topbar__subtitle">{{ subtitle }}</p>
    </div>

    <div class="topbar__side topbar__side--right">
      <slot name="actions" />
      <AvatarMenu v-if="showAvatar" />
    </div>
  </header>
</template>

<style scoped>
.topbar {
  position: sticky;
  top: 0;
  z-index: var(--z-sticky-top);
  display: flex;
  align-items: center;
  gap: 4px;
  height: var(--topbar-h);
  padding: 0 4px;
  background: var(--card-bg);
  border-bottom: 1px solid var(--border);
}
.topbar--brand {
  /* ★ 04 §E.1（主理人裁定）：白字压原 --brand-gradient 实测 2.16 / 2.84 / 3.65 全部不达标，
     且出现在 KDS 作业态（后厨隔着油烟看不清是真实风险）。
     加深为 --brand-gradient-deep（#D6430B → #B23909 → #8A2C07），白字 4.50 / 6.03 / 8.59，
     色相不变（仍 hsl 16）。注意：白字 on #D6430B = 4.50 恰好卡线（普通正文下限），不要再用
     更浅的起点色。3px 品牌线（.brand-line）无文字承载，保持原渐变不动。 */
  background: var(--brand-gradient-deep);
  border-bottom-color: transparent;
}
.topbar--brand .topbar__title,
.topbar--brand .topbar__subtitle,
.topbar--brand .topbar__btn {
  color: #fff;
}
/* ★ 04 §F-1 最终裁定：渐变维持 #D6430B → #B23909 → #8A2C07（不再压深到 #C83D0A），
   裕度改由「升入大文本类别」解决——标题 19px/700（手机）· 20px/700（≥769）跨过 WCAG
   大文本门槛（≥18.66px 且 weight≥700），判定阈值由 4.5 降为 3:1，此时白字压 #D6430B
   的 4.50 相对 3:1 有 50% 裕度，且品牌色相一个都没改。
   为什么不用压深色值：① #D6430B 已是 tokens 里「实心主按钮底（白字 4.50:1）」放行值，
   另造 #C83D0A 会在 01 §2.1 橙色家族外多出第三种橙，破坏色阶收敛；② 4.50 相对 3:1 的
   裕度（+50%）大于 5.09 相对 4.5 的裕度（+13%）。
   注意副标题 11px 仍是普通文本门槛，不得再加 opacity 压低。 */
.topbar--brand .topbar__title {
  font-size: 19px;
  font-weight: 700;
}
@media (min-width: 769px) {
  .topbar--brand .topbar__title {
    font-size: 20px;
  }
}

.topbar__side {
  display: flex;
  align-items: center;
  min-width: var(--tap-min);
}
.topbar__side--right {
  justify-content: flex-end;
}

.topbar__btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--n-800);
  cursor: pointer;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .topbar__btn:hover {
    background: var(--n-100);
  }
}

.topbar__center {
  flex: 1;
  min-width: 0;
  text-align: center;
}
.topbar__title {
  margin: 0;
  font-size: var(--fs-title-page);
  font-weight: 600;
  line-height: 1.4;
  color: var(--n-900);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.topbar__subtitle {
  margin: 0;
  font-size: var(--fs-micro);
  color: var(--n-600);
  line-height: 1.2;
}

@media (min-width: 769px) {
  .topbar {
    padding: 0 12px;
  }
  .topbar__center {
    text-align: left;
  }
}
</style>
