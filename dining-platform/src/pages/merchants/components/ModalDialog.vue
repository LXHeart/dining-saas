<script setup>
/**
 * F-03 域内弹窗外壳（CONVENTIONS.md §1：子组件放自己目录，不触共享组件）。
 * ============================================================================
 * 职责边界（与骨架 ConfirmDialog 的分工）：
 *  - 本组件只承担「收集输入的表单弹窗」与「展示结果的信息弹窗」——
 *    编辑 6 字段、变更套餐、停用/代入的原因填写、代入成功后的凭证说明；
 *  - 危险操作的**二次确认**一律走骨架 useConfirmStore().ask()（CONVENTIONS §6），
 *    不用本组件替代；本组件的「继续」只是进入下一步（表单校验→二次确认）。
 *  - 与 ConfirmDialog 同纪律：点遮罩不关闭、Esc 不关闭，必须显式选取消/继续。
 *  - 层级：本组件固定 --z-mask 档，恒低于骨架 ConfirmDialog（--z-confirm）；
 *    「表单弹窗之上再开二次确认」时确认层必须在最上（E2E-BUG-PLATGUI-02 修法①）。
 */
import { nextTick, ref } from 'vue'

defineProps({
  title: { type: String, required: true },
  confirmText: { type: String, default: '继续' },
  cancelText: { type: String, default: '取消' },
  /** true = 确认键 danger 实心（进入高危流程的表单用） */
  danger: { type: Boolean, default: false },
  /** 禁用确认键（校验不通过时） */
  disabled: { type: Boolean, default: false },
  /** 请求进行中（防重复提交） */
  busy: { type: Boolean, default: false },
  wide: { type: Boolean, default: false },
  /** 纯信息态：隐藏默认按钮组，用 #foot 插槽自备 */
  hideActions: { type: Boolean, default: false },
})

const emit = defineEmits(['confirm', 'cancel'])

const box = ref(null)

// 打开即把焦点移入弹窗容器（键盘可达；焦点环由 .ui-focusable / 浏览器默认处理）
nextTick(() => box.value?.focus?.())
</script>

<template>
  <Teleport to="body">
    <!-- 遮罩刻意不绑任何关闭事件（同骨架 ConfirmDialog 铁律） -->
    <div class="fmask">
      <div
        ref="box"
        class="fdialog"
        :class="{ 'fdialog--wide': wide }"
        role="dialog"
        aria-modal="true"
        :aria-label="title"
        tabindex="-1"
      >
        <h3 class="ftitle">{{ title }}</h3>
        <div class="fbody">
          <slot />
        </div>
        <div v-if="!hideActions" class="faction">
          <button type="button" class="btn btn--secondary ui-focusable" @click="emit('cancel')">
            {{ cancelText }}
          </button>
          <button
            type="button"
            class="btn ui-focusable"
            :class="danger ? 'btn--danger' : 'btn--primary'"
            :disabled="disabled || busy"
            @click="emit('confirm')"
          >
            {{ busy ? '处理中…' : confirmText }}
          </button>
        </div>
        <div v-else class="faction">
          <slot name="foot" />
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.fmask {
  position: fixed;
  inset: 0;
  z-index: var(--z-mask);
  background: var(--mask);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}
.fdialog {
  width: 100%;
  max-width: 460px;
  max-height: calc(100vh - 48px);
  overflow-y: auto;
  background: var(--card-bg);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-lg);
  padding: 24px;
}
.fdialog--wide {
  max-width: 560px;
}
.ftitle {
  margin: 0 0 12px;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.fbody {
  font-size: var(--fs-body);
  color: var(--n-800);
  line-height: 1.6;
}
.faction {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
  margin-top: 20px;
}
</style>
