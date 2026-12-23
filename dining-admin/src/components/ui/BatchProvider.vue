<script setup>
/**
 * BatchProvider · 手机批量模式容器（02 §4.1）
 * 状态机：IDLE → SELECTING → EXECUTING → RESULT
 * - 批量模式下**隐藏底部 Tab 栏**（交给 batch store，BottomTabBar 自己读）
 * - 选择状态保留 5 分钟（store 里 updatedAt 判定）
 * - 未选任何项时主操作 `aria-disabled` + 相邻可见 12px「请先选择要操作的项」（§4.8）
 */
import { computed } from 'vue'
import { useBatchStore } from '@/stores/batch.js'
import ActionBar from './ActionBar.vue'
import UiButton from './UiButton.vue'

const props = defineProps({
  /** 操作文案，如「批量改价」 */
  label: { type: String, default: '批量操作' },
  /** 是否允许全选 */
  allowAll: { type: Boolean, default: true },
  loading: Boolean,
})
const emit = defineEmits(['execute'])

const batch = useBatchStore()

const selectedCount = computed(() => batch.selected.length)
/** 「为什么不能点」：只给一条，不堆叠 */
const reason = computed(() => (selectedCount.value ? '' : '请先选择要操作的项'))
const canExecute = computed(() => selectedCount.value > 0 && !props.loading)

function enter() {
  batch.enter(props.label)
}
function cancel() {
  batch.exit()
}
</script>

<template>
  <div class="bp">
    <!-- 入口：非批量态时渲染 -->
    <UiButton v-if="!batch.active" variant="ghost" size="sm" @click="enter">{{ label }}</UiButton>

    <!-- 批量态：顶部提示条 + 吸底操作栏 -->
    <template v-else>
      <div class="bp__bar" role="status">
        <span class="bp__count">已选 {{ selectedCount }} 项</span>
        <button type="button" class="bp__all" @click="batch.clear()">清空</button>
        <button type="button" class="bp__cancel" @click="cancel">退出批量</button>
      </div>

      <ActionBar :above-tab="false" :show="true">
        <p v-if="reason" id="bp-reason" class="bp__reason">{{ reason }}</p>
        <UiButton
          variant="primary"
          size="md"
          :loading="loading"
          :aria-disabled="!canExecute"
          aria-describedby="bp-reason"
          @click="emit('execute', batch.selected)"
        >
          {{ label }}（{{ selectedCount }}）
        </UiButton>
      </ActionBar>
    </template>
  </div>
</template>

<style scoped>
.bp__bar {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 44px;
  padding: 0 8px 0 16px;
  margin-bottom: 8px;
  border-radius: var(--r-sm);
  background: var(--brand-50);
  border: 1px solid var(--brand-200);
  color: var(--brand-700);
  font-size: var(--fs-body-sm);
  font-weight: 600;
}
.bp__count {
  flex: 1;
}
.bp__all,
.bp__cancel {
  min-height: var(--tap-min);
  padding: 0 8px;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--brand-700);
  font-size: var(--fs-label);
  cursor: pointer;
}
.bp__all:active,
.bp__cancel:active {
  background: var(--brand-100);
}
/* 禁用原因：相邻可见 12px --n-600，不用 disabled 配色 */
.bp__reason {
  margin: 0 auto 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
</style>
