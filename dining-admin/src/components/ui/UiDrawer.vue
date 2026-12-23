<script setup>
/**
 * UiDrawer · 抽屉（01 §5.6 + 03-component-states.md §3.9）
 * - 手机（≤768）= 底部 Sheet：顶部左右 20px 圆角、4×36 拖拽条、最大高 85vh、可下滑关闭
 * - 平板/桌面 = placement="right" 侧边抽屉
 * - focus 三条同 UiModal（打开移到标题 / Tab 循环 / 关闭归还焦点）
 * - destructive：禁止下滑关闭、禁止点遮罩关闭（与 UiModal 一致）
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { X } from '@/icons.js'
import { useScrollLock } from '@/composables/useScrollLock.js'
import { useFocusTrap } from '@/composables/useFocusTrap.js'

const props = defineProps({
  modelValue: Boolean,
  title: { type: String, default: '' },
  placement: { type: String, default: 'bottom' }, // bottom | right
  closeOnMask: { type: Boolean, default: true },
  destructive: Boolean,
  error: { type: String, default: '' },
})

const emit = defineEmits(['update:modelValue', 'close'])

const panel = ref(null)
const closeBtn = ref(null)
const active = computed(() => props.modelValue)
useScrollLock(active)
useFocusTrap(panel, active, { getInitial: () => closeBtn.value })

const dragging = ref(false)
const offset = ref(0)
let startY = 0

function close() {
  offset.value = 0
  dragging.value = false
  emit('update:modelValue', false)
  emit('close')
}

/* ---- 下滑关闭（仅底部抽屉，destructive 时禁用） ---- */
function onPointerDown(e) {
  if (props.placement !== 'bottom' || props.destructive) return
  startY = e.clientY
  dragging.value = true
  offset.value = 0
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerUp)
}
function onPointerMove(e) {
  if (!dragging.value) return
  offset.value = Math.max(0, e.clientY - startY)
}
function onPointerUp() {
  if (!dragging.value) return
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
  if (offset.value > 80) close()
  else offset.value = 0
  dragging.value = false
}
onBeforeUnmount(() => {
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
})

function onMask() {
  if (props.closeOnMask && !props.destructive) close()
}

function onKey(e) {
  if (e.key === 'Escape' && props.modelValue && !props.destructive) close()
}
watch(
  () => props.modelValue,
  (val) => {
    if (val) document.addEventListener('keydown', onKey)
    else {
      document.removeEventListener('keydown', onKey)
      offset.value = 0
    }
  },
)
onBeforeUnmount(() => document.removeEventListener('keydown', onKey))
</script>

<template>
  <Teleport to="body">
    <Transition :name="placement === 'right' ? 'ui-drawer-x' : 'ui-drawer-y'">
      <div v-if="modelValue" class="ui-drawer-root">
        <div class="ui-drawer__mask" @click="onMask" />

        <div
          ref="panel"
          class="ui-drawer"
          :class="[`ui-drawer--${placement}`, { 'is-dragging': dragging }]"
          :style="dragging && offset ? { transform: `translateY(${offset}px)` } : null"
          role="dialog"
          aria-modal="true"
        >
          <div class="ui-drawer__grab" @pointerdown="onPointerDown">
            <span v-if="placement === 'bottom'" class="ui-drawer__handle" />
            <header class="ui-drawer__head">
              <h2 v-if="title" class="ui-drawer__title">{{ title }}</h2>
              <button
                ref="closeBtn"
                type="button"
                class="ui-drawer__close ui-focusable"
                aria-label="关闭"
                @click="close"
              >
                <X :size="20" />
              </button>
            </header>
          </div>

          <p v-if="error" class="ui-drawer__error">{{ error }}</p>

          <div class="ui-drawer__body">
            <slot />
          </div>

          <footer v-if="$slots.footer" class="ui-drawer__foot">
            <slot name="footer" />
          </footer>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.ui-drawer-root {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
}
.ui-drawer__mask {
  position: absolute;
  inset: 0;
  background: var(--mask);
}

.ui-drawer {
  position: relative;
  display: flex;
  flex-direction: column;
  background: var(--card-bg);
  box-shadow: var(--sh-lg);
}
.ui-drawer--bottom {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  max-height: 85vh;
  border-radius: var(--r-xl) var(--r-xl) 0 0;
  padding-bottom: env(safe-area-inset-bottom);
}
.ui-drawer--right {
  margin-left: auto;
  width: min(420px, 100%);
  height: 100%;
  border-radius: var(--r-lg) 0 0 var(--r-lg);
}
.ui-drawer.is-dragging {
  transition: none;
}

.ui-drawer__grab {
  flex: none;
  touch-action: none;
}
.ui-drawer__handle {
  display: block;
  width: 36px;
  height: 4px;
  margin: 8px auto 0;
  border-radius: var(--r-pill);
  background: var(--n-300);
}
.ui-drawer__head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 8px 10px 20px;
  min-height: var(--tap-min);
}
.ui-drawer__title {
  flex: 1;
  margin: 0;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.ui-drawer__close {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--n-600);
  cursor: pointer;
  transition: background-color var(--dur-micro) var(--ease);
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-drawer__close:hover {
    background: var(--n-100);
  }
}
.ui-drawer__close:active {
  background: var(--n-200);
}

.ui-drawer__error {
  margin: 0 20px 4px;
  padding: 8px 12px;
  border-left: 3px solid var(--danger);
  border-radius: var(--r-xs);
  background: var(--danger-bg);
  color: var(--danger-text);
  font-size: var(--fs-caption);
}

.ui-drawer__body {
  flex: 1;
  overflow-y: auto;
  padding: 4px 20px 16px;
  font-size: var(--fs-body);
  color: var(--n-800);
}
.ui-drawer__foot {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 20px 20px;
  border-top: 1px solid var(--divider);
}
.ui-drawer__foot > :deep(*) {
  width: 100%;
}

.ui-drawer-y-enter-active .ui-drawer,
.ui-drawer-y-leave-active .ui-drawer {
  transition: transform var(--dur-panel) var(--ease-in);
}
.ui-drawer-y-enter-from .ui-drawer,
.ui-drawer-y-leave-to .ui-drawer {
  transform: translateY(100%);
}
.ui-drawer-y-enter-active .ui-drawer__mask,
.ui-drawer-y-leave-active .ui-drawer__mask {
  transition: opacity var(--dur-panel) var(--ease);
}
.ui-drawer-y-enter-from .ui-drawer__mask,
.ui-drawer-y-leave-to .ui-drawer__mask {
  opacity: 0;
}

.ui-drawer-x-enter-active .ui-drawer,
.ui-drawer-x-leave-active .ui-drawer {
  transition: transform var(--dur-panel) var(--ease-in);
}
.ui-drawer-x-enter-from .ui-drawer,
.ui-drawer-x-leave-to .ui-drawer {
  transform: translateX(100%);
}
.ui-drawer-x-enter-active .ui-drawer__mask,
.ui-drawer-x-leave-active .ui-drawer__mask {
  transition: opacity var(--dur-panel) var(--ease);
}
.ui-drawer-x-enter-from .ui-drawer__mask,
.ui-drawer-x-leave-to .ui-drawer__mask {
  opacity: 0;
}
</style>
