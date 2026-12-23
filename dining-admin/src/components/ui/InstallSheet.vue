<script setup>
/**
 * InstallSheet · iOS「添加到主屏幕」手动引导（05 §B.2.2）
 *
 * 形态硬约束：
 *  - Bottom Sheet 半屏，最大 60vh，含顶部 4×36 拖拽条
 *  - ★ 禁止点遮罩关闭：它是一次性教学，点了遮罩等于白教（也不允许 Esc / 下滑关闭）
 *  - 步骤①的文案按设备分支：iPad 的分享按钮不在底部，在右上角
 *
 * 文案铁律：不出现「PWA / 安装 / Web App」这类术语。
 * 关闭分支：「我知道了」→ 只写 lastShownAt（学完了，不是拒绝）；「不再提示」→ 永久。
 */
import { computed, ref, watch } from 'vue'
import { useScrollLock } from '@/composables/useScrollLock.js'
import { useFocusTrap } from '@/composables/useFocusTrap.js'
import { isTabletShareButton, acknowledge, permanentDismiss, iosGuide } from '@/composables/useInstallPrompt.js'

const open = iosGuide.open

const panel = ref(null)
const primaryBtn = ref(null)
useScrollLock(open)
useFocusTrap(panel, open, { getInitial: () => primaryBtn.value })

/** 步骤①：iPad / 平板的分享按钮在右上角（05 §B.2.2 判定表） */
const step1 = computed(() =>
  isTabletShareButton
    ? '点右上角的「分享」按钮（一个方框，里面有个向上箭头 ↑）'
    : '点底部的「分享」按钮（一个方框，里面有个向上箭头 ↑）',
)

function onGotIt() {
  acknowledge() // lastShownAt = now，不加 dismissedCount
  iosGuide.hide()
}
function onNever() {
  permanentDismiss() // 永久，不设 7 天冷却
  iosGuide.hide()
}

/* 焦点归位：关闭后焦点回到触发按钮（由宿主处理），这里只保证打开时焦点进 Sheet */
watch(open, (v) => {
  if (v) document.addEventListener('keydown', onKey)
  else document.removeEventListener('keydown', onKey)
})
function onKey(e) {
  // 禁止 Esc 关闭（同遮罩：教学被打断等于白教）
  if (e.key === 'Escape' && open.value) e.stopPropagation()
}
</script>

<template>
  <Teleport to="body">
    <Transition name="ui-sheet">
      <div v-if="open" class="ui-sheet-root">
        <div class="ui-sheet__mask" aria-hidden="true" @click.prevent />
        <div ref="panel" class="ui-sheet ui-sheet--guide" role="dialog" aria-modal="true" aria-labelledby="ios-guide-title">
          <div class="ui-sheet__grab">
            <span class="ui-sheet__handle" />
          </div>
          <div class="ui-sheet__body">
            <h2 id="ios-guide-title" class="ui-sheet__title">把后台放到手机桌面</h2>
            <p class="ui-sheet__lead">以后点一下桌面图标就能直接开台结账，不用每次打开浏览器输网址</p>

            <ol class="ui-sheet__steps">
              <li>
                <p class="ui-sheet__step-t">① {{ step1 }}</p>
                <p class="ui-sheet__step-d">一个方框，里面有个向上箭头 ↑</p>
              </li>
              <li>
                <p class="ui-sheet__step-t">② 在列表里往下找，点「添加到主屏幕」</p>
              </li>
              <li>
                <p class="ui-sheet__step-t">③ 点右上角「添加」</p>
              </li>
            </ol>
          </div>

          <div class="ui-sheet__foot">
            <button ref="primaryBtn" type="button" class="ui-sheet__primary ui-focusable" @click="onGotIt">
              我知道了
            </button>
            <button type="button" class="ui-sheet__ghost ui-focusable" @click="onNever">不再提示</button>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.ui-sheet-root {
  position: fixed;
  inset: 0;
  z-index: 60;
}
.ui-sheet__mask {
  position: absolute;
  inset: 0;
  background: var(--mask);
}
.ui-sheet {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  display: flex;
  flex-direction: column;
  background: var(--card-bg);
  border-radius: var(--r-xl) var(--r-xl) 0 0;
  box-shadow: var(--sh-lg);
  padding-bottom: env(safe-area-inset-bottom);
}
/* 05 §B.2.2：半屏，最大 60vh（不是 UiDrawer 默认的 85vh） */
.ui-sheet--guide {
  max-height: 60vh;
}
.ui-sheet__grab {
  flex: none;
  touch-action: none;
}
.ui-sheet__handle {
  display: block;
  width: 36px;
  height: 4px;
  margin: 8px auto 0;
  border-radius: var(--r-pill);
  background: var(--n-300);
}
.ui-sheet__body {
  flex: 1;
  overflow-y: auto;
  padding: 8px 20px 4px;
}
.ui-sheet__title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--n-900);
}
.ui-sheet__lead {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--n-600);
}
.ui-sheet__steps {
  margin: 16px 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.ui-sheet__step-t {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--n-900);
  line-height: 1.5;
}
.ui-sheet__step-d {
  margin: 2px 0 0;
  font-size: 13px;
  color: var(--n-600);
}
.ui-sheet__foot {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 20px 20px;
  border-top: 1px solid var(--divider);
}
.ui-sheet__primary {
  height: var(--h-btn-md);
  border: 0;
  border-radius: var(--r-sm);
  background: var(--btn-primary-bg);
  color: var(--btn-primary-fg);
  font-size: var(--fs-btn-md);
  font-weight: 600;
  cursor: pointer;
}
.ui-sheet__ghost {
  min-height: var(--tap-min);
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--brand-700);
  font-size: var(--fs-btn-md);
  cursor: pointer;
}

.ui-sheet-enter-active .ui-sheet,
.ui-sheet-leave-active .ui-sheet {
  transition: transform var(--dur-panel) var(--ease-in);
}
.ui-sheet-enter-from .ui-sheet,
.ui-sheet-leave-to .ui-sheet {
  transform: translateY(100%);
}
.ui-sheet-enter-active .ui-sheet__mask,
.ui-sheet-leave-active .ui-sheet__mask {
  transition: opacity var(--dur-panel) var(--ease);
}
.ui-sheet-enter-from .ui-sheet__mask,
.ui-sheet-leave-to .ui-sheet__mask {
  opacity: 0;
}
</style>
