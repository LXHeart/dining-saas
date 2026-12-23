<template>
  <view class="stepper">
    <view v-if="qty > 0" class="btn-minus" @click.stop="onDec">－</view>
    <text v-if="qty > 0" class="qty">{{ qty }}</text>
    <view class="btn-plus" :class="{ disabled: disabled }" @click.stop="onInc">＋</view>
  </view>
</template>

<script>
export default {
  name: 'QtyStepper',
  props: {
    qty: { type: Number, default: 0 },
    disabled: { type: Boolean, default: false }
  },
  methods: {
    onInc() {
      if (this.disabled) return
      this.$emit('inc')
    },
    onDec() {
      this.$emit('dec')
    }
  }
}
</script>

<style scoped>
.stepper {
  display: flex;
  align-items: center;
  gap: 16rpx;
}

.btn-minus,
.btn-plus {
  width: 44rpx;
  height: 44rpx;
  line-height: 40rpx;
  text-align: center;
  border-radius: 50%;
  font-size: 30rpx;
  color: #fff;
  background: var(--brand);
}

.btn-minus {
  background: #fff;
  color: var(--text2);
  border: 2rpx solid var(--line);
}

.btn-plus.disabled {
  background: #D8D8DD;
}

.qty {
  min-width: 32rpx;
  text-align: center;
  font-weight: 600;
}
</style>
