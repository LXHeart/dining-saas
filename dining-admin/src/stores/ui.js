import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getForm } from '@/composables/useBreakpoint.js'

const KDS_LIGHT_KEY = 'kds-light'

/**
 * 读取持久化开关：SSR（无 window）与隐私模式（localStorage 抛错）都静默降级，
 * 降级结果就是「不记住」，不影响功能。
 */
function readFlag(key, fallback) {
  try {
    if (typeof localStorage === 'undefined') return fallback
    const raw = localStorage.getItem(key)
    return raw == null ? fallback : raw === '1'
  } catch {
    return fallback
  }
}
function writeFlag(key, value) {
  try {
    if (typeof localStorage === 'undefined') return
    localStorage.setItem(key, value ? '1' : '0')
  } catch {
    /* 配额满 / 隐私模式：记不住也不该报错 */
  }
}

/**
 * 全局 UI 状态：形态（mobile/tablet/desktop）、侧栏折叠、KDS 深浅色
 * form 由 AppShell 通过 useBreakpoint 写入，其它组件只读。
 */
export const useUiStore = defineStore('ui', () => {
  const form = ref(getForm()) // mobile | tablet | desktop
  const sidebarCollapsed = ref(false)
  /** KDS 一键切浅色：01 §660 要求「记住选择」，落 localStorage（刷新不回弹） */
  const kdsLight = ref(readFlag(KDS_LIGHT_KEY, false))

  function setForm(next) {
    form.value = next
  }
  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
  }
  function toggleKdsTheme() {
    kdsLight.value = !kdsLight.value
    writeFlag(KDS_LIGHT_KEY, kdsLight.value)
  }

  return { form, sidebarCollapsed, kdsLight, setForm, toggleSidebar, toggleKdsTheme }
})
