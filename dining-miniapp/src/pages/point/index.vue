<template>
  <view class="page">
    <!-- ===== 余额 ===== -->
    <view class="hero">
      <asset-resource :state="memberStore.resourceState('pointAccount')" label="积分" @retry="memberStore.retryResource('pointAccount')">
      <text class="hero-val">{{ pointAccount.balance }}</text>
      <text class="muted light">当前积分 · 累计获得 {{ pointAccount.totalEarned ?? '—' }}</text>
      </asset-resource>
      <asset-resource :state="memberStore.resourceState('pointRule')" label="积分规则" @retry="memberStore.retryResource('pointRule')">
      <text class="hero-tip">1 积分 = ¥{{ fen(rule.pointValue || 1) }}，单笔最多抵应付金额的 {{ rule.maxDeductPercent ?? 20 }}%</text>
      </asset-resource>
    </view>

    <!-- ===== 规则说明 ★ 策略 A ===== -->
    <view v-if="memberStore.resourceState('pointRule').status === 'SUCCESS'" class="card">
      <text class="sec-title">积分规则</text>
      <text class="rule">{{ rule.desc }}</text>
      <view class="rule-list">
        <!-- BUG-c7-08：pointPerYuan 是「每 1 元得多少积分」（每元 2 分时显示「每实付 ¥1 得 2 积分」），
             不能把配置值当「每 X 元得 1 积分」展示（那需要倒数 0.5）。与 desc 同一单位口径。 -->
        <text class="rule-item">· 每实付 ¥1 得 {{ rule.pointPerYuan || 1 }} 积分</text>
        <!-- baseType=2 按订单实付总额计积分（储值同样累积），本条只对 baseType=1 成立 -->
        <text v-if="rule.baseType !== 2" class="rule-item">· <text class="strong">储值本金、赠送金、积分抵现部分均不产生积分</text></text>
        <text class="rule-item">· 退款时按比例冲正已发积分</text>
      </view>
    </view>

    <view class="card"><asset-flow-list ref="assetFlows" kind="POINT" :active="flowActive" /></view>
  </view>
</template>

<script>
import { mapStores } from 'pinia'
import AssetFlowList from '../../components/asset-flow-list.vue'
import AssetResource from '../../components/asset-resource.vue'
import { useMemberStore } from '../../store/member.js'
import { fmtFen } from '../../common/money.js'

export default {
  components: { AssetResource, AssetFlowList },
  data() { return {flowActive:false} },
  computed: {
    ...mapStores(useMemberStore),
    pointBalance() {
      return this.memberStore.pointBalance
    },
    pointAccount() {
      return this.memberStore.pointAccount || {}
    },
    rule() {
      return this.memberStore.pointRule || {}
    }
  },
  onShow() { this.flowActive=true;this.memberStore.load() },
  onHide() { this.flowActive=false },
  onUnload() { this.flowActive=false },
  onReachBottom() { this.$refs.assetFlows?.loadMore() },
  onPageScroll(event) { this.$refs.assetFlows?.rememberScroll(event.scrollTop) },
  methods: {
    fen(v) {
      return fmtFen(v || 0)
    }
  }
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  background: var(--bg);
  padding-bottom: 40rpx;
}

.hero {
  background: linear-gradient(135deg, #FF8A4C 0%, #FF6B35 100%);
  padding: 50rpx 28rpx;
  text-align: center;
  color: #fff;
}

.hero-val {
  display: block;
  font-size: 72rpx;
  font-weight: 700;
}

.light {
  color: rgba(255, 255, 255, 0.85);
}

.hero-tip {
  display: block;
  margin-top: 16rpx;
  font-size: 22rpx;
  color: rgba(255, 255, 255, 0.9);
}

.sec-title {
  font-size: 28rpx;
  font-weight: 600;
  display: block;
  margin-bottom: 12rpx;
}

.rule {
  font-size: 26rpx;
  color: var(--text2);
  line-height: 1.7;
}

.rule-list {
  margin-top: 14rpx;
}

.rule-item {
  display: block;
  font-size: 24rpx;
  color: var(--text2);
  padding: 6rpx 0;
}

.strong {
  color: var(--text);
  font-weight: 600;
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
  font-size: 32rpx;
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
