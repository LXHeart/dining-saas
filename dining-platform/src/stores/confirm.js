import { defineStore } from 'pinia'
import { ref } from 'vue'

/**
 * 危险操作二次确认（PRD PD2：高危操作全部走「写明具体动作的二次确认」）。
 * 复用商户端二次确认规范：**不许点遮罩关闭、不许 Esc 关闭**，
 * 必须显式点「取消」或「确认」；确认按钮 = danger 实心 + 具体动作文案。
 *
 * 用法：
 *   const confirm = useConfirmStore()
 *   if (!await confirm.ask({
 *         title: '停用商户',
 *         body: '停用后「巷子烤肉」全部员工与小程序端立即不可用；停用≠删除，可重新启用。',
 *         confirmText: '确认停用',   // 必须：具体动作文案，不许只写「确定」
 *         danger: true,             // 高危操作一律 true（danger 实心按钮）
 *       })) return
 *   await httpPost(...)
 */
export const useConfirmStore = defineStore('confirm', () => {
  const visible = ref(false)
  const options = ref({})
  let resolver = null

  /** @returns {Promise<boolean>} true=确认执行，false=取消 */
  function ask(opts) {
    options.value = {
      title: opts.title || '请确认',
      body: opts.body || '',
      confirmText: opts.confirmText || '确认',
      cancelText: opts.cancelText || '取消',
      danger: opts.danger !== false, // 默认危险态：骨架只服务高危二次确认
    }
    visible.value = true
    return new Promise((resolve) => {
      resolver = resolve
    })
  }

  function settle(result) {
    visible.value = false
    if (resolver) {
      resolver(result)
      resolver = null
    }
  }

  return { visible, options, ask, settle }
})
