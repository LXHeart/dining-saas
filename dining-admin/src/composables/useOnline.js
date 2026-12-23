import { onBeforeUnmount, onMounted, readonly, ref } from 'vue'

/**
 * useOnline · 浏览器在线状态（BannerSlot 的离线信号源）
 *
 * ★ 为什么不能在组件里直接读一次 navigator.onLine：那是**一次性快照**，
 *   只在应用启动那一刻正确 —— 之后拔网线 / 连上 Wi-Fi 不会更新，
 *   横幅会一直卡在错误的状态上。必须同时注册 online / offline 两个事件。
 *
 * 模块级单例 + 引用计数（与 useBreakpoint 同一套写法）：多个组件同时用也只挂一次监听。
 * 初值取 `navigator.onLine`：首帧就是对的，避免「刷新时先闪一下离线再消失」。
 */
const online = ref(typeof navigator !== 'undefined' ? navigator.onLine !== false : true)
let refCount = 0
let bound = false

function onOnline() {
  online.value = true
}
function onOffline() {
  online.value = false
}

function attach() {
  refCount += 1
  if (!bound) {
    window.addEventListener('online', onOnline)
    window.addEventListener('offline', onOffline)
    bound = true
  }
}

function detach() {
  refCount -= 1
  if (refCount <= 0 && bound) {
    window.removeEventListener('online', onOnline)
    window.removeEventListener('offline', onOffline)
    bound = false
    refCount = 0
  }
}

export function useOnline() {
  onMounted(() => {
    // 挂载时再取一次：模块首次求值可能早于用户切网
    online.value = navigator.onLine !== false
    attach()
  })
  onBeforeUnmount(detach)
  return { online: readonly(online) }
}
