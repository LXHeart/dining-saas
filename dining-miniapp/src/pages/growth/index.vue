<template>
  <view class="page">
    <!-- ===== 当前等级 ===== -->
    <asset-resource :state="memberStore.resourceState('profile')" label="成长值档案" @retry="memberStore.retryResource('profile')">
    <view class="card level-card">
      <view class="between">
        <view>
          <text class="level-name">{{ profile.levelIcon }} {{ profile.levelName }}</text>
          <text class="muted block-tip">成长值 {{ profile.growth || 0 }} / {{ profile.nextLevelGrowth || 0 }}</text>
        </view>
        <text class="next">{{ profile.nextLevelName }}</text>
      </view>
      <view class="bar"><view class="bar-in" :style="{ width: growthPercent + '%' }" /></view>
      <text class="muted">{{ growthToNext > 0 ? `再消费可获得 ${growthToNext} 成长值升级` : '已达最高等级' }}</text>
    </view>
    </asset-resource>

    <!-- ===== 等级规则 ===== -->
    <view class="card">
      <text class="sec-title">等级规则</text>
      <asset-resource :state="memberStore.resourceState('levels')" label="等级规则" @retry="memberStore.retryResource('levels')">
      <view v-for="l in levels" :key="l.levelId" class="rule-row" :class="{ on: l.levelId === profile.levelId }">
        <text class="rule-name">{{ l.icon }} {{ l.name }}</text>
        <text class="muted">{{ l.minGrowth }} 成长值</text>
      </view>
      </asset-resource>
    </view>

    <view class="card"><asset-flow-list ref="assetFlows" kind="GROWTH" :active="flowActive" /></view>

    <view class="card">
      <text class="muted">退款会按退款比例冲正成长值，避免出现「下单再退款白刷等级」。</text>
    </view>
  </view>
</template>

<script>
import { mapStores } from 'pinia'
import AssetFlowList from '../../components/asset-flow-list.vue'
import AssetResource from '../../components/asset-resource.vue'
import { useMemberStore } from '../../store/member.js'

export default {
  components: { AssetResource, AssetFlowList },
  data() { return {flowActive:false} },
  computed: {
    ...mapStores(useMemberStore),
    profile() {
      return this.memberStore.profile || {}
    },
    levels() {
      return this.memberStore.levels
    },
    growthToNext() {
      return this.memberStore.growthToNext
    },
    growthPercent() {
      return this.memberStore.growthPercent
    }
  },
  onShow() { this.flowActive=true;this.memberStore.load() },
  onHide() { this.flowActive=false },
  onUnload() { this.flowActive=false },
  onReachBottom() { this.$refs.assetFlows?.loadMore() },
  onPageScroll(event) { this.$refs.assetFlows?.rememberScroll(event.scrollTop) },
  methods: {

  }
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  background: var(--bg);
  padding-bottom: 40rpx;
}

.level-card {
  background: linear-gradient(135deg, #FF8A4C 0%, #FF6B35 100%);
  color: #fff;
}

.level-card .muted {
  color: rgba(255, 255, 255, 0.85);
}

.level-name {
  font-size: 34rpx;
  font-weight: 700;
}

.block-tip {
  display: block;
  margin-top: 6rpx;
}

.next {
  font-size: 24rpx;
  background: rgba(255, 255, 255, 0.25);
  padding: 6rpx 18rpx;
  border-radius: 20rpx;
}

.bar {
  margin: 24rpx 0 12rpx;
  height: 10rpx;
  background: rgba(255, 255, 255, 0.3);
  border-radius: 5rpx;
  overflow: hidden;
}

.bar-in {
  height: 100%;
  background: #FFE7B0;
}

.sec-title {
  font-size: 28rpx;
  font-weight: 600;
  display: block;
  margin-bottom: 12rpx;
}

.rule-row {
  display: flex;
  justify-content: space-between;
  padding: 18rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.rule-row.on .rule-name {
  color: var(--brand-dark);
  font-weight: 700;
}

.rule-name {
  font-size: 26rpx;
}

.flow {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 20rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.flow-remark {
  display: block;
  font-size: 26rpx;
}

.flow-amt {
  font-size: 30rpx;
  font-weight: 700;
  color: var(--green);
}

.flow-amt.minus {
  color: var(--red);
}

.empty {
  padding: 40rpx 0;
  text-align: center;
}

.empty-emoji {
  display: block;
  font-size: 90rpx;
  margin-bottom: 20rpx;
}

.err-go {
  display: inline-block;
  margin-top: 24rpx;
  background: var(--brand);
  color: #fff;
  padding: 16rpx 48rpx;
  border-radius: 36rpx;
  font-size: 28rpx;
}
</style>
