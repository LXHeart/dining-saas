import { defineStore } from 'pinia'

/**
 * Toast 队列（01 §5.7 + 03-component-states.md §3.10）
 * - 同时最多 1 条；同一文案 3s 内不重复弹；新 Toast 替换旧的（不做堆叠）
 * - 成功 2.5s / 错误 4s
 * - 鼠标悬停暂停计时（03 §3.10 hover 行）
 */
let timer = null
let lastText = ''
let lastAt = 0
let remaining = 0

export const useToastStore = defineStore('toast', {
  state: () => ({
    current: null, // { id, type, text, duration }
  }),
  actions: {
    show({ type = 'success', text = '', duration = 0 } = {}) {
      const now = Date.now()
      if (text && text === lastText && now - lastAt < 3000) return
      lastText = text
      lastAt = now

      const ms = duration || (type === 'danger' ? 4000 : 2500)
      this.current = { id: now, type, text, duration: ms }
      this._schedule(ms)
    },
    success(text, opts = {}) {
      this.show({ type: 'success', text, ...opts })
    },
    error(text, opts = {}) {
      this.show({ type: 'danger', text, ...opts })
    },
    warning(text, opts = {}) {
      this.show({ type: 'warning', text, ...opts })
    },
    info(text, opts = {}) {
      this.show({ type: 'info', text, ...opts })
    },
    dismiss() {
      this._clear()
      this.current = null
    },
    /** 悬停暂停（仅指针设备有意义） */
    pause() {
      if (!timer || !this.current) return
      remaining = Math.max(0, (this._deadline || 0) - Date.now())
      clearTimeout(timer)
      timer = null
    },
    resume() {
      if (timer || !this.current) return
      this._schedule(remaining || this.current.duration)
    },
    _schedule(ms) {
      this._clear()
      this._deadline = Date.now() + ms
      remaining = ms
      timer = setTimeout(() => {
        timer = null
        this.current = null
      }, ms)
    },
    _clear() {
      if (timer) clearTimeout(timer)
      timer = null
    },
  },
})
