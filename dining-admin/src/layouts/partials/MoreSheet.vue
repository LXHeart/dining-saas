<script setup>
/**
 * MoreSheet · 手机「更多」抽屉（02 §1.4）
 * - 底部升起，高度自适应最大 72vh，圆角 20，含顶部拖拽条
 * - 3 列九宫格，每格 44×44 图标 + 12px 文字，**整体热区 ≥72×72**
 * - 分组顺序与侧栏一致（N2）；当前所在页对应的格子显示选中态
 * - 右上可带红色 Badge（改价「待调 N」、KDS「待接单 N」）—— 只有需要立刻处理的才配
 */
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import UiDrawer from '@/components/ui/UiDrawer.vue'
import UiBadge from '@/components/ui/UiBadge.vue'
import { usePermissionStore } from '@/stores/permission.js'
import { PERM } from '@/constants/permission.js'
import { api, captureContext, isCurrentContext } from '@/api/index.js'

const props = defineProps({
  modelValue: Boolean,
  /** { key: number } —— 只有需要立刻处理的才配 Badge（外部覆盖用） */
  badges: { type: Object, default: () => ({}) },
})

const emit = defineEmits(['update:modelValue'])

const perm = usePermissionStore()
const route = useRoute()

const groups = computed(() => perm.more)

/**
 * 打开时现拉一次待处理数：**只有需要立刻处理的才配 Badge**，
 * 否则九宫格全是红点，反而分不清哪个是真的。
 *   - 改价 → 售罄菜品数（待调 N）
 *   - KDS  → 待接单数
 */
const fetched = ref({})
let generation = 0
watch(
  () => props.modelValue,
  async (open) => {
    const request = ++generation, context = captureContext()
    fetched.value = {}
    if (!open) return
    const next = {}
    try {
      if (perm.can(PERM.PRICE_EDIT)) {
        const result = await api.dish.page({ page: 1, pageSize: 1, saleState: 'sold_out' })
        const n = result.total
        if (n) next.price = n
      }
    } catch {
      /* 拉取失败就不显示 Badge，不阻塞抽屉打开 */
    }
    try {
      if (perm.can(PERM.KDS)) {
        const orders = await api.kitchen.orders()
        const n = orders.filter((o) => o.status === 'pending').length
        if (n) next.kitchen = n
      }
    } catch {
      /* 同上 */
    }
    if (request === generation && props.modelValue && isCurrentContext(context)) fetched.value = next
  },
)
const merged = computed(() => ({ ...fetched.value, ...props.badges }))

</script>

<template>
  <UiDrawer
    :model-value="modelValue"
    title="更多"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="ms">
      <div v-for="g in groups" :key="g.group" class="ms__group">
        <p class="ms__title">{{ g.group }}</p>
        <div class="ms__grid">
          <RouterLink
            v-for="item in g.items"
            :key="item.key"
            :to="item.to"
            class="ms__cell"
            :class="{ 'is-active': route.path.startsWith(item.to) }"
            @click="emit('update:modelValue', false)"
          >
            <span class="ms__icon">
              <component :is="item.icon" :size="24" />
              <UiBadge v-if="merged[item.key]" :value="merged[item.key]" class="ms__badge" />
            </span>
            <span class="ms__label">{{ item.short || item.label }}</span>
          </RouterLink>
        </div>
      </div>
    </div>
  </UiDrawer>
</template>

<style scoped>
.ms {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.ms__group {
  padding: 4px 0;
}
.ms__title {
  margin: 0 0 4px;
  font-size: var(--fs-micro);
  font-weight: 500;
  letter-spacing: 0.06em;
  /* 11px 分组标题更要保证可读：--n-500 只有 2.25:1 */
  color: var(--n-600);
}
.ms__grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 4px;
}
.ms__cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 72px;
  padding: 8px 4px;
  border-radius: var(--r-md);
  color: var(--n-700);
  text-decoration: none;
  -webkit-tap-highlight-color: transparent;
}
.ms__cell:active {
  background: var(--ui-active-bg);
}
.ms__cell.is-active {
  background: var(--brand-50);
}
.ms__cell.is-active .ms__icon {
  color: var(--brand-600);
}
.ms__cell.is-active .ms__label {
  color: var(--brand-700);
  font-weight: 600;
}
.ms__icon {
  position: relative;
  display: inline-flex;
  color: var(--n-600);
}
.ms__badge {
  position: absolute;
  top: -4px;
  right: -8px;
}
.ms__label {
  font-size: var(--fs-label);
  line-height: 1.2;
  text-align: center;
}
</style>
