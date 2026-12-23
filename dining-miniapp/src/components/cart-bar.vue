<template>
  <view v-if="cart.totalQty > 0" class="bar" :style="barStyle">
    <view class="icon-wrap" @click="toggle">
      <text class="cart-emoji">🛒</text>
      <view v-if="cart.totalQty > 0" class="badge">{{ cart.totalQty }}</view>
    </view>

    <view class="amount">
      <text class="label">预计实付</text>
      <text class="price">¥{{ payText }}</text>
      <text v-if="saved > 0" class="saved">已省 ¥{{ savedText }}</text>
    </view>

    <view class="btn-go" @click="go">{{ restricted ? '查看购物车' : '去结算' }}</view>
  </view>
</template>

<script>
import { mapStores } from 'pinia'
import { useCartStore } from '../store/cart.js'
import { fmtFen } from '../common/money.js'

export default {
  name: 'CartBar',
  props: {
    restricted: { type: Boolean, default: false },
    /**
     * 距离底部的偏移，tabBar 页面**传 0 就行**：
     * 小程序 tabBar 页的视口不包含 tabBar 区域，fixed 元素的 bottom:0
     * 天然贴在 tabBar 正上方，不需要（也不应该）再手动避让 ——
     * 多让一段就会像悬在半空。普通页面同样传 0。
     */
    bottom: { type: String, default: '0rpx' }
  },
  computed: {
    ...mapStores(useCartStore),
    barStyle() {
      return `bottom: ${this.bottom};`
    },
    cart() {
      return this.cartStore
    },
    preview() {
      return this.cart.localPreview
    },
    payText() {
      if (!this.preview) return '0.00'
      return fmtFen(this.preview.payAmount)
    },
    saved() {
      if (!this.preview) return 0
      return this.preview.discountAmount
    },
    savedText() {
      return fmtFen(this.saved)
    }
  },
  methods: {
    toggle() {
      // 预留：展开购物车浮层
    },
    go() {
      uni.navigateTo({ url: '/pages/cart/index' })
    }
  }
}
</script>

<style scoped>
.bar {
  position: fixed;
  left: 0;
  right: 0;
  height: 100rpx;
  background: #2B2B2F;
  display: flex;
  align-items: center;
  padding: 0 24rpx;
  z-index: 900;
}

.icon-wrap {
  position: relative;
  width: 76rpx;
  height: 76rpx;
  border-radius: 50%;
  background: var(--brand);
  display: flex;
  align-items: center;
  justify-content: center;
  /* 原来用负 margin 做向上凸出的效果，实际观感是图标偏上、和文字没对齐；
     去掉后靠 .bar 的 align-items: center 自然居中，更协调 */
}

.cart-emoji {
  font-size: 36rpx;
}

.badge {
  position: absolute;
  right: -6rpx;
  top: -6rpx;
  min-width: 32rpx;
  height: 32rpx;
  line-height: 32rpx;
  text-align: center;
  border-radius: 16rpx;
  background: var(--red);
  color: #fff;
  font-size: 20rpx;
  padding: 0 6rpx;
}

.amount {
  flex: 1;
  margin-left: 20rpx;
  display: flex;
  align-items: baseline;
  gap: 12rpx;
}

.label {
  color: rgba(255, 255, 255, 0.7);
  font-size: 22rpx;
}

.price {
  color: #fff;
  font-size: 34rpx;
  font-weight: 700;
}

.saved {
  color: #FFB59A;
  font-size: 20rpx;
}

.btn-go {
  background: var(--brand);
  color: #fff;
  font-size: 28rpx;
  font-weight: 600;
  padding: 16rpx 40rpx;
  border-radius: 36rpx;
}
</style>
