<template>
  <!-- 菜品图：mock 阶段用渐变 + emoji 占位，不依赖网络图片，离线也能预览 -->
  <view class="thumb" :style="bgStyle">
    <text class="emoji">{{ emoji }}</text>
    <view v-if="soldOut" class="mask">
      <text class="mask-text">已售罄</text>
    </view>
  </view>
</template>

<script>
export default {
  name: 'DishThumb',
  props: {
    emoji: { type: String, default: '🍽️' },
    bg: { type: Array, default: () => ['#FFE1D6', '#FFCDB8'] },
    size: { type: String, default: '120rpx' },
    soldOut: { type: Boolean, default: false }
  },
  computed: {
    bgStyle() {
      const c = this.bg && this.bg.length ? this.bg : ['#FFE1D6', '#FFCDB8']
      return `width:${this.size};height:${this.size};background:linear-gradient(135deg, ${c[0]} 0%, ${c[1]} 100%);`
    }
  }
}
</script>

<style scoped>
.thumb {
  border-radius: 12rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
  flex-shrink: 0;
  overflow: hidden;
}

.emoji {
  font-size: 48rpx;
}

.mask {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  background: rgba(0, 0, 0, 0.45);
  display: flex;
  align-items: center;
  justify-content: center;
}

.mask-text {
  color: #fff;
  font-size: 22rpx;
}
</style>
