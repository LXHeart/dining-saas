<script setup>
/**
 * 危险操作二次确认弹窗（骨架所有，功能域只调用 useConfirmStore().ask()，不改本组件）。
 * 铁律（PRD PD2 + 商户端二次确认规范）：
 *  - 不许点遮罩关闭、不许 Esc 关闭 —— 必须显式点「取消」或「确认」；
 *  - 确认按钮 = danger 实心 + 具体动作文案（调用方必须传 confirmText，不许只写「确定」）；
 *  - body 写明对象与后果（如「停用后『巷子烤肉』全部员工立即不可用」）。
 */
import { useConfirmStore } from '@/stores/confirm.js'

const confirm = useConfirmStore()

function onConfirm() {
  confirm.settle(true)
}
function onCancel() {
  confirm.settle(false)
}
</script>

<template>
  <Teleport to="body">
    <!-- 遮罩**刻意**不绑任何关闭事件（铁律：点遮罩不关闭）；也不监听 Esc -->
    <div v-if="confirm.visible" class="mask">
      <div
        class="dialog"
        role="alertdialog"
        aria-modal="true"
        :aria-label="confirm.options.title"
      >
        <h3 class="title">{{ confirm.options.title }}</h3>
        <p v-if="confirm.options.body" class="body">{{ confirm.options.body }}</p>

        <div class="actions">
          <button type="button" class="btn btn--secondary ui-focusable" @click="onCancel">
            {{ confirm.options.cancelText || '取消' }}
          </button>
          <button
            type="button"
            class="btn ui-focusable"
            :class="confirm.options.danger ? 'btn--danger' : 'btn--primary'"
            @click="onConfirm"
          >
            {{ confirm.options.confirmText || '确认' }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.mask {
  position: fixed;
  inset: 0;
  /* 危险二次确认层专用档位（--z-confirm 105）：恒高于普通弹窗遮罩（--z-mask 100），
     避免「原因表单弹窗 + 骨架二次确认」同层时后者被前者的 Teleport 挂载序压住、
     确认按钮点不到（E2E-BUG-PLATGUI-02 修法①：叠层提升，不动表单弹窗）。 */
  z-index: var(--z-confirm);
  background: var(--mask);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}
.dialog {
  width: 100%;
  max-width: 420px;
  background: var(--card-bg);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-lg);
  padding: 24px;
}
.title {
  margin: 0 0 8px;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.body {
  margin: 0 0 20px;
  font-size: var(--fs-body);
  line-height: 1.6;
  color: var(--n-700);
  white-space: pre-line;
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
}
</style>
