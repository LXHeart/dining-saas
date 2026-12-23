import { onBeforeUnmount, watch } from 'vue'

let lockCount = 0
let savedOverflow = ''
let savedPaddingRight = ''

/** 模态/抽屉打开时锁 body 滚动（支持嵌套：计数归零才解锁） */
export function useScrollLock(active) {
  const lock = () => {
    if (lockCount === 0) {
      const el = document.body
      savedOverflow = el.style.overflow
      savedPaddingRight = el.style.paddingRight
      // 补偿滚动条宽度，避免桌面端背景横向跳动
      const scrollbar = window.innerWidth - document.documentElement.clientWidth
      el.style.overflow = 'hidden'
      if (scrollbar > 0) el.style.paddingRight = `${scrollbar}px`
    }
    lockCount += 1
  }

  const unlock = () => {
    lockCount = Math.max(0, lockCount - 1)
    if (lockCount === 0) {
      document.body.style.overflow = savedOverflow
      document.body.style.paddingRight = savedPaddingRight
    }
  }

  watch(
    active,
    (val) => {
      if (val) lock()
      else unlock()
    },
    { immediate: true },
  )

  onBeforeUnmount(() => unlock())
}
