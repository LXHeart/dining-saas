import { nextTick, onBeforeUnmount, watch } from 'vue'

const FOCUSABLE =
  'a[href],button:not([disabled]),input:not([disabled]),select:not([disabled]),textarea:not([disabled]),[tabindex]:not([tabindex="-1"])'

/**
 * focus trap（03-component-states.md §3.8 三条硬要求）
 * 1. 打开时焦点移到容器内第一个可聚焦元素（可用 getInitial 指定）
 * 2. Tab / Shift+Tab 在容器内循环
 * 3. 关闭后焦点归还给触发元素
 *
 * @param {import('vue').Ref<HTMLElement|null>} container
 * @param {import('vue').Ref<boolean>|import('vue').ComputedRef<boolean>} active
 */
export function useFocusTrap(container, active, { getInitial } = {}) {
  let lastFocused = null

  function onKeydown(e) {
    if (e.key !== 'Tab') return
    const el = container.value
    if (!el) return
    const items = Array.from(el.querySelectorAll(FOCUSABLE)).filter((x) => x.offsetParent !== null)
    if (!items.length) return
    const first = items[0]
    const last = items[items.length - 1]
    if (!e.shiftKey && document.activeElement === last) {
      e.preventDefault()
      first.focus()
    } else if (e.shiftKey && (document.activeElement === first || document.activeElement === el)) {
      e.preventDefault()
      last.focus()
    }
  }

  watch(active, async (val) => {
    if (val) {
      lastFocused = document.activeElement
      document.addEventListener('keydown', onKeydown)
      await nextTick()
      const target = getInitial?.() || container.value?.querySelector(FOCUSABLE) || container.value
      target?.focus?.()
    } else {
      document.removeEventListener('keydown', onKeydown)
      if (lastFocused && typeof lastFocused.focus === 'function') lastFocused.focus()
      lastFocused = null
    }
  })

  onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown))
}
