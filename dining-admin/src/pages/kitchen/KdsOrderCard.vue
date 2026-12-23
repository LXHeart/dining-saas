<script setup>
/**
 * KdsOrderCard · 后厨订单卡（02 §5.3 卡片操作矩阵）
 *
 * - **全程不出现金额**（后厨不得看经营数据）
 * - 卡片操作矩阵：待接单 → 接单(secondary) + 退菜(ghost) + 取消(ghost，K09 权限可见)；
 *   制作中 → 完成出品(primary) + 退菜(ghost) + 菜品行可划；已完成 → 恢复制作(ghost)
 * - 等待时长从**下单时间**起算，不是接单时间（客人等了多久永远准确）
 * - >15min 超时红条 + 呼吸描边；>30min 追加「催」badge
 */
import { computed } from 'vue'
import { Check } from '@/icons.js'
import { UiBadge, UiButton, UiTag } from '@/components/ui/index.js'

const props = defineProps({
  order: { type: Object, required: true },
  /** 已等待分钟数（由父级按秒 tick 传入） */
  mins: { type: Number, default: 0 },
  /** 已划掉的菜品行下标 */
  struck: { type: Array, default: () => [] },
  /** 断线期间有操作在队列里 */
  queued: Boolean,
  /** K09 取消票入口是否可见（父级按 kitchen:cancel 权限传入；仅待接单卡渲染） */
  showCancel: Boolean,
  showRefund: Boolean,
  allowResume: Boolean,
  syncError: { type: String, default: '' },
})

const emit = defineEmits(['accept', 'finish', 'resume', 'refund', 'strike', 'cancel', 'retry'])

const STATUS_LABEL = {
  pending: '待接单',
  cooking: '制作中',
  done: '已完成',
  refunded: '已退单',
  canceled: '已取消',
}

const overtime = computed(() => props.mins > 15)
const urging = computed(() => props.mins > 30)
const canStrike = computed(() => props.order.status === 'cooking' && !props.order.detailsError)
const isStruck = (i) => props.struck.includes(i)
</script>

<template>
  <article
    class="kc"
    :class="[
      `is-${order.status}`,
      { 'is-overtime': overtime, 'is-urging': urging },
    ]"
  >
    <header class="kc__head">
      <span class="kc__no num">{{ order.tableNo }}</span>
      <UiTag :tone="order.status" size="sm">{{ STATUS_LABEL[order.status] }}</UiTag>
      <span class="kc__wait num" :class="{ 'is-over': overtime }">{{ mins }} 分钟</span>
      <UiBadge v-if="urging" value="催" />
      <UiTag v-if="queued" tone="neutral" size="sm">待同步</UiTag>
    </header>

    <p class="kc__meta">{{ order.orderNo }} · {{ order.channel }} · 当前会话 {{ order.pax || '待补' }}<template v-if="order.pax"> 人</template></p>
    <p v-if="order.detailsError" role="alert">{{ order.detailsError }}，请刷新厨房单。</p>
    <p v-if="syncError" role="alert">同步失败：{{ syncError }} <UiButton variant="ghost" @click="emit('retry')">重试</UiButton></p>

    <ul class="kc__items">
      <li
        v-for="(it, i) in order.items"
        :key="i"
        :class="{ 'is-struck': isStruck(i), 'is-refunded': it.refunded, 'is-clickable': canStrike && !isStruck(i) }"
        :aria-disabled="canStrike && !isStruck(i) ? undefined : 'true'"
        @click="canStrike && !isStruck(i) && emit('strike', i)"
      >
        <span class="kc__item-copy">
          <span class="kc__dish">{{ it.name }}</span>
          <span v-if="it.spec" class="kc__spec">{{ it.spec }}</span>
          <span v-if="it.specMissing" class="kc__spec">规格未记录，请核对原单</span>
        </span>
        <span class="kc__qty num">×{{ it.qty }}</span>
        <Check v-if="isStruck(i)" class="kc__check" />
      </li>
    </ul>

    <p v-if="order.remark" class="kc__remark">{{ order.remark }}</p>

    <footer class="kc__foot">
      <template v-if="order.status === 'pending'">
        <UiButton variant="secondary" size="lg" block :disabled="!!order.detailsError" @click="emit('accept')">接单</UiButton>
        <UiButton v-if="showRefund" variant="ghost" size="lg" @click="emit('refund')">退菜</UiButton>
        <!-- K09 取消票：仅待接单卡渲染，无权限账号整颗不出现（服务端 @RequirePermission 才是边界） -->
        <UiButton v-if="showCancel" variant="ghost" size="lg" @click="emit('cancel')">取消</UiButton>
      </template>
      <template v-else-if="order.status === 'cooking'">
        <UiButton variant="primary" size="lg" block :disabled="!!order.detailsError" @click="emit('finish')">完成出品</UiButton>
        <UiButton v-if="showRefund" variant="ghost" size="lg" @click="emit('refund')">退菜</UiButton>
      </template>
      <template v-else-if="order.status === 'done'">
        <UiButton v-if="allowResume" variant="ghost" size="lg" @click="emit('resume')">恢复制作</UiButton>
        <span v-else class="kc__meta">恢复制作尚未接通，请与前台核对</span>
      </template>
    </footer>
  </article>
</template>

<style scoped>
.kc {
  position: relative;
  padding: 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
  overflow: hidden;
}
/* 状态主导：左侧 4px 竖条 —— 1 米外也能扫到 */
.kc::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 4px;
  background: var(--state-pending-dot);
}
.kc.is-cooking::before {
  background: var(--state-cooking-dot);
}
.kc.is-done::before {
  background: var(--state-done-dot);
}
.kc.is-refunded::before {
  background: var(--state-refunded-dot);
}
.kc.is-canceled::before {
  background: var(--state-canceled-dot);
}

/* 超时 >15min：红条 + 1.2s 呼吸描边（prefers-reduced-motion 下关掉） */
.kc.is-overtime::before {
  background: var(--danger);
}
.kc.is-overtime {
  border-color: var(--danger);
  animation: kc-breathe 1.2s var(--ease) infinite;
}
@keyframes kc-breathe {
  0%,
  100% {
    box-shadow: 0 0 0 0 rgba(255, 138, 128, 0);
  }
  50% {
    box-shadow: 0 0 0 3px rgba(255, 138, 128, 0.35);
  }
}
@media (prefers-reduced-motion: reduce) {
  .kc.is-overtime {
    animation: none;
  }
}

.kc__head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}
.kc__no {
  font-size: var(--kds-table-no);
  font-weight: 800;
  color: var(--n-900);
  letter-spacing: -0.5px;
}
.kc__wait {
  margin-left: auto;
  font-size: 20px;
  font-weight: 700;
  color: var(--n-700);
  white-space: nowrap;
}
.kc__wait.is-over {
  color: var(--danger-text);
}
.kc__meta {
  margin: 0 0 8px;
  font-size: var(--fs-label);
  color: var(--n-600);
}
.kc__items {
  list-style: none;
  margin: 0;
  padding: 0;
}
.kc__items li {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 44px;
  padding: 4px 0;
  font-size: var(--kds-dish-name);
  font-weight: 600;
  color: var(--n-900);
}
.kc__items li.is-clickable {
  cursor: pointer;
}
.kc__items li.is-clickable:active {
  background: var(--ui-active-bg);
}
/* 划菜：删除线 + 绿勾，120ms；再点一次取消（划错一行天天发生） */
.kc__items li.is-struck {
  text-decoration: line-through;
  color: var(--state-done-text);
}
.kc__items li.is-refunded {
  text-decoration: line-through;
  color: var(--danger-text);
}
.kc__spec {
  display: block;
  font-size: var(--fs-caption);
  font-weight: 400;
  color: var(--n-600);
}
.kc__item-copy {
  min-width: 0;
  overflow-wrap: anywhere;
}
.kc__qty {
  flex: none;
  white-space: nowrap;
  margin-left: auto;
  font-size: var(--fs-title-card);
  color: var(--n-800);
}
.kc__check {
  width: 20px;
  height: 20px;
  flex: none;
  /* W-OBS-05：×N 与绿勾之间的观感间距，在 li 的 8px gap 上再加 4px */
  margin-left: 4px;
  color: var(--state-done-text);
}
.kc__remark {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  margin: 8px 0 0;
  padding: 8px 10px;
  border-left: 3px solid var(--warning);
  border-radius: var(--r-sm);
  background: var(--warning-bg);
  color: var(--warning-text);
  font-size: var(--kds-note);
  font-weight: 600;
}
.kc__foot {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
}
.kc__foot > :deep(.is-block) {
  flex: 1;
}
</style>
