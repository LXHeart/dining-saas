<template>
  <view class="page">
    <service-notice :message="serviceMessage" :loading="businessLoading" :view="serviceView" @refresh="refreshBusiness" @orders="goOwnOrders" />
    <view class="head between">
      <text class="table">桌号 {{ shop.tableNo || '—' }}</text>
      <view class="clear" @click="clearAll">清空</view>
    </view>

    <scroll-view class="body" scroll-y>
      <view v-if="!items.length" class="card">
        <text>当前没有新选菜品；上次点单申请仍可核对。</text>
        <button @click="goConfirm">核对上次点单</button>
      </view>
      <!-- ===== 菜品行 ===== -->
      <view class="card">
        <view v-for="it in items" :key="it.key" class="line">
          <dish-thumb :emoji="it.emoji" :bg="it.bg" size="100rpx" />
          <view class="line-info">
            <text class="line-name">{{ it.dishName }}</text>
            <text v-if="it.skuName || it.specNames.length" class="muted">
              {{ [it.skuName, it.specNames.join('/')].filter(Boolean).join(' · ') }}
            </text>
            <view class="row">
              <text class="price">¥{{ fen(it.unitPrice) }}</text>
              <text v-if="it.vipPrice && it.vipPrice < it.unitPrice" class="tag tag-gold">
                会员 ¥{{ fen(it.vipPrice) }}
              </text>
              <text v-if="it.isCombo === 1" class="tag">套餐不叠加券</text>
            </view>
          </view>
          <qty-stepper :qty="it.qty" :disabled="!salesAllowed" @inc="increase(it.key)" @dec="cart.dec(it.key)" />
        </view>
      </view>

      <!-- ===== 优惠券（限 1 张；F-02 游客单不可用主动资产，仅会员可选） ===== -->
      <view v-if="isMember" class="card">
        <view class="between" @click="toggleCoupons">
          <text class="sec-title">优惠券</text>
          <text class="sec-value" :class="{ muted: !couponNo }">
            {{ couponName || '不使用' }} ›
          </text>
        </view>

        <view v-if="showCoupons" class="coupon-list">
          <view v-if="memberStore.couponsLoading" class="coupon-row muted">正在加载优惠券（已加载 {{ memberStore.couponsRead }} 张）…</view>
          <view v-else-if="!memberStore.couponsCurrent" class="coupon-row" @click="memberStore.loadCoupons(true)">优惠券尚未完整读取，点击重试</view>
          <view v-else-if="!availableCoupons.length" class="coupon-row muted">暂无可用优惠券</view>
          <view class="coupon-row" :class="{ on: !couponNo }" @click="pickCoupon('')">
            <text>不使用优惠券</text>
            <text v-if="!couponNo" class="check">✓</text>
          </view>
          <view
            v-for="c in availableCoupons"
            :key="c.couponNo"
            class="coupon-row"
            :class="{ on: couponNo === c.couponNo, off: !c.usable && !c.requiresServerCheck }"
            @click="pickCoupon(c)"
          >
            <view class="coupon-main">
              <text class="coupon-name">{{ c.name }}</text>
              <text class="muted">{{ c.desc }} {{ c.endDateText ? `有效期至 ${c.endDateText}` : '有效期以确认结果为准' }}</text>
              <text v-if="c.type === 2 && c.maxDiscount > 0" class="muted">最多优惠 ¥{{ fen(c.maxDiscount) }}</text>
              <!-- ★ 不可用的原因必须给出来，顾客才知道为什么点不了 -->
              <text v-if="c.reason" class="reason">{{ c.reason }}</text>
            </view>
            <view class="coupon-right">
              <text v-if="c.usable" class="price">预估 -¥{{ fen(c.discountAmount) }}</text>
              <text v-else-if="c.requiresServerCheck" class="muted">待核对</text>
              <text v-if="couponNo === c.couponNo" class="check">✓</text>
            </view>
          </view>
        </view>
      </view>

      <!-- ===== 积分抵现（≤20%，必须在储值之前；F-02 游客单不出现） ===== -->
      <view v-if="isMember" class="card">
        <view class="between">
          <view>
            <text class="sec-title">积分抵现</text>
            <text v-if="pointBalance != null" class="muted block-tip">可用 {{ pointBalance }} 分，本单最多抵 ¥{{ fen(pointCap) }}（≤{{ pointRule.maxDeductPercent ?? 20 }}%）</text>
            <text v-else class="muted block-tip">积分尚未核对，原选择保留；以确认页报价为准</text>
          </view>
          <switch :checked="pointEnabled" color="#FF6B35" @change="onPointSwitch" />
        </view>
        <!-- ★ 显示条件是「开关开着」，不是「数值 > 0」——否则清空输入框整块就消失了 -->
        <view v-if="pointEnabled" class="point-row">
          <!--
            用 v-model 而不是 :value + @input：
            小程序 input 在聚焦状态下，外部 setData 改 value 不保证刷新显示，
            会出现「点了按钮数字没变」的假死现象。v-model 由组件内部维护，最稳。
          -->
          <input
            v-model="pointInput"
            class="point-input"
            type="number"
            @blur="onPointBlur"
            placeholder="0"
          />
          <text class="muted">分</text>
          <!-- ★ 用 view 而不是 text：text 的点击区只有文字本身，太小且事件不可靠 -->
          <view class="use-all" @click="useAllPoints">全部</view>
        </view>
        <view v-if="pointEnabled && !usePoint" class="point-hint">
          未填写数量，本单不使用积分抵现
        </view>
      </view>

      <!-- ===== 储值支付（F-02 游客单不出现） ===== -->
      <view v-if="isMember" class="card">
        <view class="between">
          <view>
            <text class="sec-title">储值支付</text>
            <text class="muted block-tip">
              {{ stored ? `本金 ¥${fen(stored.principal)} · 赠送金 ¥${fen(stored.gift)}` : '余额尚未核对，原储值选择保留' }}
            </text>
          </view>
          <switch :checked="useStored" color="#FF6B35" @change="onStoredSwitch" />
        </view>
      </view>

      <!-- ===== 费用明细 ===== -->
      <view class="card">
        <text class="sec-title">费用预估</text>
        <text class="muted block-tip">优惠券适用菜品与最终金额以确认页核对结果为准</text>
        <view class="fee"><text>商品合计</text><text>¥{{ fen(p.originAmount) }}</text></view>
        <view v-if="p.memberDiscount > 0" class="fee fee-cut">
          <text>会员价优惠</text><text>-¥{{ fen(p.memberDiscount) }}</text>
        </view>
        <view v-if="p.couponDiscount > 0" class="fee fee-cut">
          <text>优惠券</text><text>-¥{{ fen(p.couponDiscount) }}</text>
        </view>
        <view v-if="p.pointAmount > 0" class="fee fee-cut">
          <text>积分抵现（{{ p.pointUsed }} 分）</text><text>-¥{{ fen(p.pointAmount) }}</text>
        </view>
        <view v-if="p.storedPrincipalAmount > 0" class="fee">
          <text>储值本金</text><text>-¥{{ fen(p.storedPrincipalAmount) }}</text>
        </view>
        <view v-if="p.storedGiftAmount > 0" class="fee">
          <text>储值赠送金</text><text>-¥{{ fen(p.storedGiftAmount) }}</text>
        </view>
        <view class="divider" />
        <view class="fee fee-total">
          <text>微信还需支付</text><text class="price">¥{{ fen(p.wxpayAmount) }}</text>
        </view>
        <view v-for="n in p.notes" :key="n" class="note">{{ n }}</view>
      </view>
    </scroll-view>

    <!-- ===== 底部结算 ===== -->
    <view class="foot">
      <view class="foot-left">
        <text class="muted">合计 </text>
        <text class="foot-price">¥{{ fen(p.payAmount) }}</text>
        <text v-if="p.discountAmount > 0" class="foot-saved">已省 ¥{{ fen(p.discountAmount) }}</text>
      </view>
      <view class="foot-btn" @click="goConfirm">{{ salesAllowed ? '去结算' : '核对上次点单' }}</view>
    </view>
  </view>
</template>

<script>
import serviceStatusPage from '../../common/service-status-page.js'
import ServiceNotice from '../../components/service-notice.vue'
import { mapStores } from 'pinia'
import { useCartStore } from '../../store/cart.js'
import { useMemberStore } from '../../store/member.js'
import { useShopStore } from '../../store/shop.js'
import DishThumb from '../../components/dish-thumb.vue'
import QtyStepper from '../../components/qty-stepper.vue'
import { fmtFen } from '../../common/money.js'
import { evalCoupon } from '../../common/coupon.js'
import { maxPointUsable } from '../../common/settlement.js'

export default {
  mixins: [serviceStatusPage],
  components: { ServiceNotice, DishThumb, QtyStepper },
  data() {
    return {
      showCoupons: false,
      /**
       * 输入框的显示值。
       * 用字符串而不是直接用 usePoint（数字）：用户清空输入框时数字会变成 0，
       * 这时输入框还显示 "0" 就删不动了，得单独留一份字符串状态。
       */
      pointText: '0',
      pointTextRevision: 0
    }
  },
  computed: {
    ...mapStores(useCartStore, useMemberStore, useShopStore),
    /** 进页和资产回显只改文本，输入事件才会更新积分草稿。 */
    pointInput: {
      get() {
        return this.pointText
      },
      set(text) {
        const revision = this.setPointText(text)
        if (text === '') {
          this.cartStore.setUsePoint(0)
          return
        }
        const amount = Number(text) || 0
        const capped = Math.min(Math.max(amount, 0), this.maxPoint())
        this.cartStore.setUsePoint(capped)
        if (capped !== amount) {
          // 先把输入值传给宿主，确保原本就在上限时也能回显修正。
          this.$nextTick(() => {
            if (revision === this.pointTextRevision) this.pointText = String(capped)
          })
        }
      }
    },
    cart() {
      return this.cartStore
    },
    items() {
      return this.cartStore.items
    },
    shop() {
      return this.shopStore.shop || {}
    },
    /** F-02：会员资产（券/积分/储值）仅会员可选，游客单整块不出现（D1/A4） */
    isMember() {
      return this.memberStore.hasMemberIdentity
    },
    couponNo() {
      return this.cartStore.couponNo
    },
    usePoint() {
      return this.cartStore.usePoint
    },
    pointEnabled() {
      return this.cartStore.pointEnabled
    },
    useStored() {
      return this.cartStore.useStored
    },
    /** 本地即时试算结果（与后端同源规则） */
    p() {
      return this.cartStore.localPreview || {
        originAmount: 0, discountAmount: 0, memberDiscount: 0, couponDiscount: 0,
        pointAmount: 0, pointUsed: 0, storedPrincipalAmount: 0, storedGiftAmount: 0,
        wxpayAmount: 0, payAmount: 0, notes: []
      }
    },
    stored() {
      return this.memberStore.currentStored
    },
    pointBalance() {
      return this.memberStore.pointBalance
    },
    pointRule() {
      return this.memberStore.pointRule || { pointValue: 1, maxDeductPercent: 20 }
    },
    /** 本单积分抵现上限（金额，分）—— 与后端 maxPointUsable 同口径 */
    pointCap() {
      const after = this.p.originAmount - this.p.discountAmount
      const n = maxPointUsable(after, this.pointRule.maxDeductPercent, this.pointRule.pointValue)
      return n * (this.pointRule.pointValue || 1)
    },
    /** 可用券列表：每张都算一遍能不能用、能抵多少 */
    availableCoupons() {
      const settleItems = this.items.map((i) => ({
        unitPrice: i.unitPrice, vipPrice: i.vipPrice, combo: i.isCombo === 1, qty: i.qty
      }))
      return this.memberStore.usableCoupons.map((c) => {
        const e = evalCoupon(settleItems, c)
        return {
          ...c,
          usable: e.usable,
          discountAmount: e.discountAmount,
          reason: e.reason,
          requiresServerCheck: e.requiresServerCheck === true,
          desc: c.threshold ? `满 ${c.threshold / 100} 元可用` : '无门槛'
        }
      })
    },
    couponName() {
      const c = this.availableCoupons.find((x) => x.couponNo === this.couponNo)
      return c ? c.name : ''
    }
  },
  onShow() {
    // 从别的页返回时，输入框要反映 store 里的真实数量
    this.setPointText(String(this.cartStore.usePoint))
    this.memberStore.load()
    if (!this.shopStore.loaded) this.shopStore.load()
  },
  methods: {
    toggleCoupons() {
      this.showCoupons = !this.showCoupons
      if (this.showCoupons) this.memberStore.loadCoupons()
    },
    setPointText(text) {
      this.pointText = text
      return ++this.pointTextRevision
    },
    fen(v) {
      return fmtFen(v || 0)
    },
    clearAll() {
      const live = this.captureServiceAction(), epoch = this.shopStore.shopEpoch
      const snapshot = () => JSON.stringify([this.cartStore.ownerScope, this.cartStore.ownerContext,
        this.cartStore.checkoutIdemKey, this.cartStore.items, this.cartStore.couponNo,
        this.cartStore.pointEnabled, this.cartStore.usePoint, this.cartStore.useStored])
      const original = snapshot()
      let handled = false
      uni.showModal({
        title: '清空购物车',
        content: '确定要清空购物车吗？',
        success: (r) => {
          if (handled) return
          handled = true
          if (r.confirm && live() && epoch === this.shopStore.shopEpoch && snapshot() === original) {
            this.cartStore.clear()
            uni.navigateBack()
          }
        }
      })
    },
    pickCoupon(c) {
      if (typeof c === 'string') {
        this.cartStore.setCoupon('')
        this.showCoupons = false
        return
      }
      // Re-evaluate at the tap: the rendered candidate may predate its expiry.
      const source = this.memberStore.usableCoupons.find(value => value.couponNo === c.couponNo)
      const evaluated = evalCoupon(this.items.map(i => ({ unitPrice: i.unitPrice, vipPrice: i.vipPrice, combo: i.isCombo === 1, qty: i.qty })), source)
      if (!evaluated.usable && !evaluated.requiresServerCheck) {
        uni.showToast({ title: evaluated.reason || '该券不可用', icon: 'none' })
        return
      }
      this.cartStore.setCoupon(c.couponNo)
      this.showCoupons = false
    },
    onPointSwitch(e) {
      this.cartStore.setPointEnabled(e.detail.value)
      if (e.detail.value) {
        this.useAllPoints()
      } else {
        this.setPointText('0')
      }
    },
    /** 上限：受「应付额 20%」和「积分余额」双重约束 */
    maxPoint() {
      const byCap = Math.floor(this.pointCap / (this.pointRule.pointValue || 1))
      return this.pointBalance == null ? Number.MAX_SAFE_INTEGER : Math.max(0, Math.min(byCap, this.pointBalance))
    },
    onPointBlur() {
      if (this.pointText === '') this.setPointText('0')
    },
    useAllPoints() {
      if (this.pointBalance == null) {
        uni.showToast({ title: '积分尚未核对，请重试读取或到确认页核对', icon: 'none' })
        return
      }
      const v = this.maxPoint()
      this.cartStore.setUsePoint(v)
      this.setPointText(String(v))
      // ★ 点了必须给反馈：额度算出来是 0 时也要说清楚，否则用户只会以为按钮坏了
      uni.showToast({
        title: v > 0
          ? `已填入 ${v} 分，可抵 ¥${fmtFen(v * (this.pointRule.pointValue || 1))}`
          : '本单暂无可抵扣额度',
        icon: 'none',
        duration: 1800
      })
    },
    onStoredSwitch(e) {
      this.cartStore.setUseStored(e.detail.value)
    },
    async increase(key) {
      if(await this.requireNewOrderService())this.cart.inc(key)
    },
    async goConfirm() {
      // The confirmation page also recovers a submitted original; only its new-intent branch checks admission.
      uni.navigateTo({ url: '/pages/confirm/index' })
    }
  }
}
</script>

<style scoped>
.page {
  height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--bg);
}

.head {
  padding: 20rpx 28rpx;
  background: #fff;
}

.table {
  font-size: 28rpx;
  font-weight: 600;
}

.clear {
  font-size: 24rpx;
  color: var(--text3);
}

.body {
  flex: 1;
  padding-bottom: 200rpx;
}

.line {
  display: flex;
  align-items: center;
  padding: 18rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.line:last-child {
  border-bottom: none;
}

.line-info {
  flex: 1;
  margin-left: 18rpx;
}

.line-name {
  display: block;
  font-size: 28rpx;
  font-weight: 600;
}

.sec-title {
  font-size: 28rpx;
  font-weight: 600;
}

.sec-value {
  font-size: 26rpx;
  color: var(--brand-dark);
}

.block-tip {
  display: block;
  margin-top: 6rpx;
}

.coupon-list {
  margin-top: 20rpx;
  border-top: 2rpx solid var(--line);
}

.coupon-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 20rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.coupon-row.off {
  opacity: 0.5;
}

.coupon-row.on .coupon-name {
  color: var(--brand-dark);
}

.coupon-name {
  display: block;
  font-size: 26rpx;
  font-weight: 600;
}

.reason {
  display: block;
  font-size: 20rpx;
  color: var(--red);
  margin-top: 4rpx;
}

.coupon-right {
  text-align: right;
}

.check {
  color: var(--brand);
  font-size: 30rpx;
  margin-left: 12rpx;
}

.point-row {
  display: flex;
  align-items: center;
  gap: 16rpx;
  margin-top: 20rpx;
}

.point-input {
  width: 220rpx;
  height: 64rpx;
  background: #F3F4F6;
  border-radius: 10rpx;
  padding: 0 20rpx;
  font-size: 28rpx;
}

/* 点击区域必须撑开：只有文字大小的话很难点中 */
.use-all {
  color: var(--brand-dark);
  font-size: 24rpx;
  padding: 14rpx 24rpx;
  margin: -14rpx 0;
  background: var(--brand-soft);
  border-radius: 24rpx;
}

.use-all:active {
  opacity: 0.7;
}

.point-hint {
  margin-top: 14rpx;
  font-size: 22rpx;
  color: var(--text3);
}

.fee {
  display: flex;
  justify-content: space-between;
  padding: 10rpx 0;
  font-size: 26rpx;
  color: var(--text2);
}

.fee-cut {
  color: var(--green);
}

.fee-total {
  color: var(--text);
  font-weight: 600;
  font-size: 28rpx;
}

.note {
  font-size: 22rpx;
  color: var(--gold);
  margin-top: 8rpx;
}

/*
 * ★ 别写 `height: 固定值` + `padding-bottom: 安全区`：
 * 那样内容会在被撑高的盒子里垂直居中，视觉上就浮在半空、离屏幕底部一截。
 * 正确做法是高度自适应，只给底部留安全区内边距。
 */
.foot {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  background: #fff;
  display: flex;
  align-items: center;
  padding: 18rpx 28rpx;
  padding-bottom: calc(18rpx + env(safe-area-inset-bottom));
  border-top: 2rpx solid var(--line);
}

.foot-left {
  flex: 1;
}

.foot-price {
  color: var(--brand);
  font-size: 38rpx;
  font-weight: 700;
}

.foot-saved {
  margin-left: 12rpx;
  font-size: 22rpx;
  color: var(--green);
}

.foot-btn {
  background: var(--brand);
  color: #fff;
  padding: 20rpx 56rpx;
  border-radius: 40rpx;
  font-size: 30rpx;
  font-weight: 600;
}
</style>
