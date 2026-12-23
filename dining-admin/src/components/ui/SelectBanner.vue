<script setup>
/**
 * SelectBanner · 目标选择模式提示条（02 §4.3）
 * sticky z-48，高 44，底 #FFF5F0，下边框 1px #FFD2BC，文字 14/600 #B23909
 */
defineProps({
  show: Boolean,
  text: { type: String, default: '请选择目标' },
})
const emit = defineEmits(['cancel'])
</script>

<template>
  <Transition name="ui-selectbanner">
    <div v-if="show" class="ui-selectbanner" role="status">
      <span class="ui-selectbanner__body">
        <span class="ui-selectbanner__text">{{ text }}</span>
        <!-- 准入规则前置行（§5.2）：并台/转台的合法目标条件，进模式就写明 -->
        <span v-if="$slots.default" class="ui-selectbanner__rule"><slot /></span>
      </span>
      <button type="button" class="ui-selectbanner__cancel" @click="emit('cancel')">取消</button>
    </div>
  </Transition>
</template>

<style scoped>
.ui-selectbanner {
  position: sticky;
  top: 0;
  z-index: var(--z-banner);
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 44px;
  padding: 0 8px 0 16px;
  background: var(--brand-50);
  border-bottom: 1px solid var(--brand-200);
  color: var(--brand-700);
  font-size: var(--fs-body-sm);
  font-weight: 600;
}
.ui-selectbanner__body {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 6px 0;
}
.ui-selectbanner__rule {
  font-size: var(--fs-label);
  font-weight: 400;
  /* 「为什么不能选」是此刻最该被读到的信息：用 --n-600（4.75:1），不用 disabled 色 */
  color: var(--n-600);
}
.ui-selectbanner__cancel {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: var(--tap-min);
  min-height: var(--tap-min);
  padding: 0 12px;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--brand-700);
  font-size: var(--fs-body-sm);
  cursor: pointer;
}
.ui-selectbanner__cancel:active {
  background: var(--brand-100);
}

.ui-selectbanner-enter-active,
.ui-selectbanner-leave-active {
  transition: opacity var(--dur-base) var(--ease), transform var(--dur-base) var(--ease);
}
.ui-selectbanner-enter-from,
.ui-selectbanner-leave-to {
  opacity: 0;
  transform: translateY(-8px);
}
</style>
