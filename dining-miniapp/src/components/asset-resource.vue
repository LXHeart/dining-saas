<template>
  <view class="asset-resource">
    <template v-if="state.status === 'SUCCESS'"><slot /></template>
    <template v-else>
      <text class="resource-state">{{ label }}{{ state.status === 'LOADING' ? '读取中…' : state.status === 'ERROR' ? '读取失败' : '尚未读取' }}</text>
      <view v-if="state.value != null" class="resource-previous"><text>上次读取 · 待刷新</text><slot /></view>
      <text v-if="state.error" class="resource-error">{{ state.error }}</text>
      <button v-if="state.status !== 'LOADING'" class="resource-retry" @click.stop="$emit('retry')">重新读取{{ label }}</button>
    </template>
  </view>
</template>
<script>
export default {
  props: { state: { type: Object, required: true }, label: { type: String, default: '' } },
  emits: ['retry']
}
</script>
<style scoped>
.resource-state,.resource-error,.resource-previous>text { display:block;font-size:24rpx;line-height:1.6; }
.resource-previous { opacity:.8;margin-top:12rpx; }
.resource-retry { min-height:88rpx;margin-top:12rpx;font-size:24rpx;color:var(--brand-dark);background:var(--card); }
</style>
