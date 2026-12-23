<template>
  <view class="page">
    <view class="tabs">
      <view
        v-for="t in tabs"
        :key="t.key"
        class="tab"
        :class="{ on: cur === t.key }"
        @click="switchTab(t.key)"
      >{{ t.name }}</view>
    </view>

    <view v-for="c in list" :key="c.couponNo" class="coupon" :class="{ off: !isUsable(c) }">
      <view class="coupon-left">
        <text class="coupon-amt" v-if="c.type === 1">¥{{ fen(c.discountAmount) }}</text>
        <text class="coupon-amt" v-else>{{ c.discountPercent / 10 }}折</text>
        <text class="muted">{{ c.threshold ? `满${c.threshold / 100}元可用` : '无门槛' }}</text>
      </view>
      <view class="coupon-mid">
        <text class="coupon-name">{{ c.name }}</text>
        <text class="muted">{{ expiryText(c) }}</text>
        <text v-if="c.type === 2 && c.maxDiscount > 0" class="muted">最多优惠 ¥{{ fen(c.maxDiscount) }}</text>
        <text v-if="c.excludeCombo === 1" class="muted">不可用于套餐</text>
      </view>
      <view class="coupon-right">
        <text v-if="isUsable(c)" class="use">可用</text>
        <text v-else class="bad">{{ statusText(c) }}</text>
      </view>
    </view>

    <view v-if="loading" class="empty">
      <text class="muted">正在加载优惠券{{ loadedCount ? `（已加载 ${loadedCount} 张）` : '' }}…</text>
    </view>
    <view v-else-if="loadError" class="empty">
      <text class="empty-emoji">📡</text>
      <text class="muted">加载失败，请检查网络</text>
      <view class="err-go" @click="retry">重试</view>
    </view>

    <view v-else-if="!list.length" class="empty">
      <text class="empty-emoji">🎟️</text>
      <text class="muted">暂无优惠券</text>
    </view>
  </view>
</template>

<script>
import { fmtFen } from '../../common/money.js'
import { couponInstant, couponValidity } from '../../common/coupon.js'
import * as api from '../../api/mini.js'
import { mapStores } from 'pinia'
import { useShopStore } from '../../store/shop.js'
import { captureMiniIdentity, isCurrentMiniIdentity, onMiniIdentityChange } from '../../api/http.js'

export default {
  data() {
    return {
      tabs: [
        { key: 1, name: '可用' },
        { key: 3, name: '已过期' },
        { key: 2, name: '已使用' }
      ],
      cur: 1,
      all: [],
      clock: Date.now(),
      expiryTimer: null,
      /** REC-02：请求失败与「确实没有券」分开渲染 */
      loadError: false, loading: true, loadedCount: 0, couponSequence: 0, visible: false, unsubscribe: null
    }
  },
  computed: {
    ...mapStores(useShopStore),
    list() {
      return this.all.filter(c => {
        const deadline = couponInstant(c.expireAt)
        const expiredUnused = c.status === 1 && Number.isFinite(deadline) && this.clock >= deadline
        if (this.cur === 3) return c.status === 3 || c.status === 4 || expiredUnused
        return c.status === this.cur && !expiredUnused
      })
    }
  },
  onShow() {
    this.visible = true
    if (!this.unsubscribe) this.unsubscribe = onMiniIdentityChange(() => { this.invalidate(); if (this.visible) this.load() })
    this.load()
  },
  onHide() { this.visible = false; this.invalidate() },
  onUnload() { this.visible = false; this.invalidate(); this.unsubscribe?.(); this.unsubscribe = null },
  onPullDownRefresh() { this.load().finally(() => uni.stopPullDownRefresh()) },
  watch: {
    'shopStore.shopEpoch'() { this.invalidate(); if (this.visible) this.load() }
  },
  methods: {
    invalidate() {
      clearTimeout(this.expiryTimer)
      this.expiryTimer = null
      this.couponSequence++
      this.all = []
      this.loading = false
      this.loadError = false
      this.loadedCount = 0
    },
    updateClock() {
      this.clock = Date.now()
      let next = Infinity
      for (const coupon of this.all) {
        const deadline = couponInstant(coupon.expireAt)
        if (coupon.status === 1 && deadline > this.clock && deadline < next) next = deadline
      }
      if (Number.isFinite(next)) {
        // Recheck long deadlines within the platform's 32-bit timer range.
        this.expiryTimer = setTimeout(() => this.updateClock(), Math.min(next - this.clock, 2147483647))
      }
    },
    switchTab(key) { if (this.cur === key) return; this.cur = key; return this.load() },
    async load() {
      this.invalidate()
      const sequence=this.couponSequence, who=captureMiniIdentity(), status=this.cur, epoch=this.shopStore.shopEpoch, shopId=this.shopStore.shopId
      const live=()=>this.visible&&sequence===this.couponSequence&&isCurrentMiniIdentity(who)&&status===this.cur&&epoch===this.shopStore.shopEpoch&&shopId===this.shopStore.shopId
      this.loading = true
      try {
        // The expired tab also includes void coupons and unused rows that expire after M32's sweep.
        const filter = status === 3 ? undefined : status - 1
        const rows = await api.getAllCoupons(filter, { isCurrent: live,
          onProgress: ({ loaded }) => { if (live()) this.loadedCount = loaded } })
        if (!live()) return
        this.all = rows
        this.updateClock()
      } catch (e) {
        if (live()) this.loadError = true
      } finally { if (sequence === this.couponSequence) this.loading = false }
    },
    retry() {
      this.load()
    },
    fen(v) {
      return fmtFen(v || 0)
    },
    expiryText(c) {
      const deadline = couponInstant(c.expireAt)
      if (!Number.isFinite(deadline)) return '有效期以确认结果为准'
      // M32 deadlines without an offset use Shanghai business time, independent of the device timezone.
      const shanghai = new Date(deadline + 8 * 60 * 60 * 1000)
      if (!Number.isFinite(shanghai.getTime())) return '有效期以确认结果为准'
      return '有效期至 ' + shanghai.toISOString().replace('T', ' ').replace(/(?:\.000)?Z$/, '')
    },
    isUsable(c) {
      return c.status === 1 && c.usable && couponValidity(c).valid === true
    },
    statusText(c) {
      if (c.status === 2) return '已使用'
      if (c.status === 3) return '已过期'
      if (c.status === 4) return '已作废'
      return couponValidity(c).reason || c.disabledReason || '不可用'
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

.tabs {
  display: flex;
  background: #fff;
  padding: 0 24rpx;
}

.tab {
  flex: 1;
  text-align: center;
  padding: 28rpx 0;
  font-size: 28rpx;
  color: var(--text2);
}

.tab.on {
  color: var(--brand-dark);
  font-weight: 700;
  border-bottom: 4rpx solid var(--brand);
}

.coupon {
  display: flex;
  align-items: center;
  background: #fff;
  margin: 20rpx 24rpx;
  border-radius: 14rpx;
  overflow: hidden;
  position: relative;
}

.coupon.off .coupon-left {
  color: var(--text2);
  background: var(--bg);
}

.coupon-left {
  width: 200rpx;
  text-align: center;
  padding: 30rpx 0;
  background: var(--brand-soft);
  color: var(--brand-dark);
}

.coupon-amt {
  display: block;
  font-size: 44rpx;
  font-weight: 700;
}

.coupon-mid {
  flex: 1;
  min-width: 0;
  padding: 16rpx 20rpx;
}

.coupon-mid .muted {
  display: block;
  line-height: 1.5;
}

.coupon-name {
  display: block;
  font-size: 28rpx;
  font-weight: 600;
  margin-bottom: 6rpx;
}

.coupon-right {
  padding: 0 28rpx;
}

.use {
  color: var(--brand);
  font-size: 26rpx;
  font-weight: 600;
}

.bad {
  color: var(--text3);
  font-size: 24rpx;
}

.empty {
  text-align: center;
  padding: 160rpx 0;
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
  min-height: 88rpx;
  box-sizing: border-box;
}
</style>
