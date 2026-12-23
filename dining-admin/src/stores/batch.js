import { defineStore } from 'pinia'

/**
 * 批量模式（02 §4.1）
 * 状态机：IDLE → SELECTING → EXECUTING → RESULT
 * - 进入批量模式时**隐藏底部 Tab 栏**（ui.hideTabbar），退出恢复
 * - 选择状态在 store 内保留 5 分钟，误退出后重进可恢复
 */
const RETAIN_MS = 5 * 60 * 1000

export const useBatchStore = defineStore('batch', {
  state: () => ({
    active: false,
    selected: [],
    executing: false,
    scope: '', // 用于区分不同页面的批量态（如 'price' / 'dish'）
    updatedAt: 0,
  }),
  getters: {
    count: (s) => s.selected.length,
    has: (s) => (key) => s.selected.includes(key),
  },
  actions: {
    enter(scope = '') {
      // 5 分钟内重进且是同一页面 → 恢复选择
      const fresh = Date.now() - this.updatedAt < RETAIN_MS && this.scope === scope
      this.active = true
      this.scope = scope
      if (!fresh) this.selected = []
    },
    exit() {
      this.active = false
      this.executing = false
      this.updatedAt = Date.now()
    },
    toggle(key) {
      this.selected = this.has(key) ? this.selected.filter((k) => k !== key) : [...this.selected, key]
      this.updatedAt = Date.now()
    },
    selectAll(keys) {
      this.selected = [...keys]
      this.updatedAt = Date.now()
    },
    clear() {
      this.selected = []
      this.updatedAt = Date.now()
    },
    reset() {
      this.active = false
      this.selected = []
      this.executing = false
      this.scope = ''
      this.updatedAt = 0
    },
  },
})
