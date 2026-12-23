import { defineStore } from 'pinia'
import { ref } from 'vue'
import { __bindToast } from '@/api/client.js'

/**
 * 轻量 Toast（全局唯一提示出口）。
 * api/client.js 的统一错误码处理（2003 无权限 / 3xxx 业务 msg / 网络异常）
 * 直接从这里弹，页面不再重复 try/catch 提示。
 * 页面自己需要提示成功/失败时也用它：useToastStore().success('已保存')。
 */
export const useToastStore = defineStore('toast', () => {
  const items = ref([])
  let seq = 0

  function push(text, tone = 'info', duration = 3000) {
    const id = ++seq
    items.value.push({ id, text, tone })
    setTimeout(() => {
      items.value = items.value.filter((t) => t.id !== id)
    }, duration)
  }

  const success = (text) => push(text, 'success')
  const error = (text) => push(text, 'error')
  const info = (text) => push(text, 'info')

  return { items, push, success, error, info }
})

// 绑定给 api client（模块级单例调用，不经过组件上下文）
__bindToast((text, tone) => {
  useToastStore()[tone === 'success' ? 'success' : tone === 'info' ? 'info' : 'error'](text)
})
