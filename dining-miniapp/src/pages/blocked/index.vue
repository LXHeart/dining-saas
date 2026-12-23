<template>
  <view class="page">
    <view class="inner">
      <text class="icon">🚫</text>
      <text class="title">{{ title }}</text>
      <text class="sub">{{ sub }}</text>

      <view class="ops">
        <view class="btn" @click="goHome">返回首页</view>
        <!-- 打烊沿用现有口径：可浏览菜单不可下单（F-01 异常表） -->
        <view v-if="kind === 'closed'" class="btn btn-ghost" @click="goMenu">先看看菜单</view>
      </view>

      <text class="tip">如需帮助，请联系店员处理</text>
    </view>
  </view>
</template>

<script>
/**
 * 扫码拦截页（F-01 异常表）：桌码无效 / 待清理 / 停用 / 门店打烊 四种，
 * 由首页扫码链路 classify 后带文案跳入，此处只负责展示与止步。
 */
export default {
  data() {
    return {
      kind: '',
      title: '',
      sub: ''
    }
  },
  onLoad(q) {
    this.kind = q.kind || ''
    this.title = q.title ? decodeURIComponent(q.title) : '无法进入点餐'
    this.sub = q.sub ? decodeURIComponent(q.sub) : '请重新扫码或联系店员'
    uni.setNavigationBarTitle({ title: '扫码点餐' })
  },
  methods: {
    goHome() {
      uni.reLaunch({ url: '/pages/home/index' })
    },
    goMenu() {
      uni.switchTab({ url: '/pages/menu/index' })
    }
  }
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  background: var(--bg);
  display: flex;
  align-items: flex-start;
  justify-content: center;
}

.inner {
  margin-top: 140rpx;
  width: 78%;
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.icon {
  font-size: 96rpx;
}

.title {
  margin-top: 28rpx;
  font-size: 36rpx;
  font-weight: 700;
  color: var(--text);
}

.sub {
  margin-top: 16rpx;
  font-size: 26rpx;
  color: var(--text3);
  line-height: 1.7;
}

.ops {
  margin-top: 64rpx;
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 24rpx;
}

.btn {
  height: 88rpx;
  line-height: 88rpx;
  text-align: center;
  border-radius: 44rpx;
  background: var(--brand);
  color: #fff;
  font-size: 30rpx;
  font-weight: 600;
}

.btn-ghost {
  background: #fff;
  color: var(--text);
  border: 2rpx solid var(--line);
}

.tip {
  margin-top: 40rpx;
  font-size: 22rpx;
  color: var(--text3);
}
</style>
