<template>
  <view class="page">
    <service-notice :message="serviceMessage" :loading="businessLoading" :view="serviceView" @refresh="refreshBusiness" @orders="goOwnOrders" />
    <view class="status-bar">
      <text class="status">{{ order.statusName || stateLabel }}</text>
      <text class="muted">{{ order.createdAt }}</text>
    </view>

    <scroll-view class="body" scroll-y>
      <!-- ===== 非 ok 态：明确告知加载中/失败/单不存在，可重试（OBS-01：空态不再伪装成加载态） ===== -->
      <view v-if="loadState !== 'ok'" class="card state-card">
        <text class="state-title">{{ stateLabel }}</text>
        <text class="muted state-desc">{{ stateDesc }}</text>
        <view v-if="loadState === 'fail'" class="btn-op" @click="load">重试</view>
        <view v-else-if="loadState === 'missing'" class="btn-op btn-ghost" @click="goHome">去点单</view>
      </view>

      <template v-else>
      <!-- ===== 菜品行（含优惠分摊到行的结果） ===== -->
      <view class="card">
        <text class="sec-title">菜品（{{ totalQty }} 件）</text>
        <view v-for="it in items" :key="it.itemId" class="line">
          <dish-thumb :emoji="it.emoji" :bg="it.bg" size="90rpx" />
          <view class="line-info">
            <text class="line-name">{{ it.dishName }}</text>
            <text v-if="it.skuName" class="muted">{{ it.skuName }}</text>
            <text v-if="it.isCombo === 1" class="tag">套餐</text>
          </view>
          <text class="qty">×{{ it.qty }}</text>
          <view class="line-right">
            <!-- 行应计金额 = 原价 - 分摊到本行的优惠，不代表付款结果。 -->
            <text class="line-pay">¥{{ fen(it.payableAmount) }}</text>
            <text v-if="it.discountAmount > 0" class="line-origin">¥{{ fen(it.originAmount) }}</text>
          </view>
        </view>

        <view class="divider" />
        <view class="fee"><text>商品合计</text><text>¥{{ fen(order.originAmount) }}</text></view>
        <view class="fee fee-cut"><text>优惠合计</text><text>-¥{{ fen(order.discountAmount) }}</text></view>
        <view class="fee fee-total"><text>{{ order.paymentDisplay.label }}</text><text class="price">{{ order.paymentDisplay.amountText }}</text></view>
        <text v-if="order.paymentDisplay.notice" class="muted">{{ order.paymentDisplay.notice }}</text>
      </view>

      <view v-if="payments.length" class="card">
        <text class="sec-title">{{ order.paymentDisplay.channelsTitle }}</text>
        <view v-for="p in payments" :key="p.key" class="payment-row">
          <view class="fee"><text>{{ p.channelName }}</text><text>{{ p.amountText }}</text></view>
          <text class="muted payment-note">{{ p.stateText }}</text>
          <text v-if="p.refundText" class="muted payment-note">{{ p.refundText }}</text>
        </view>
      </view>
      </template>
    </scroll-view>

    <!-- ===== 操作 ===== -->
    <view v-if="order.status === 1 || order.status === 2 || order.status === 3" class="foot">
      <view v-if="order.status === 1" class="btn-op btn-ghost" @click="cancel">取消订单</view>
      <view v-if="order.status === 1" class="btn-op btn-pay-continue" @click="continuePay">{{ salesAllowed ? '继续支付' : '核对原单付款' }}</view>
      <view v-else class="btn-op" :class="{ disabled: !salesAllowed }" @click="addDish">加菜</view>
    </view>
  </view>
</template>

<script>
import serviceStatusPage from '../../common/service-status-page.js'
import ServiceNotice from '../../components/service-notice.vue'
import { mapStores } from 'pinia'
import { useShopStore } from '../../store/shop.js'
import DishThumb from '../../components/dish-thumb.vue'
import { fmtFen } from '../../common/money.js'
import { payOrder } from '../../common/payment.js'
import { clearAddTo } from '../../common/addto.js'
import { USE_MOCK } from '../../api/config.js'
import * as api from '../../api/mini.js'

export default {
  mixins: [serviceStatusPage],
  components: { ServiceNotice, DishThumb },
  data() {
    return { orderNo: '', order: {}, loadState: 'loading', orderSequence:0, paying:false, cancelling:false }
  },
  computed: {
    ...mapStores(useShopStore),
    items() {
      return this.order.items || []
    },
    payments() {
      return this.order.paymentDisplay?.rows || []
    },
    totalQty() {
      return this.items.reduce((a, i) => a + i.qty, 0)
    },
    stateLabel() {
      return { loading: '加载中…', fail: '订单加载失败', missing: '订单不存在' }[this.loadState] || ''
    },
    stateDesc() {
      if (this.loadState === 'loading') return '正在获取订单信息'
      if (this.loadState === 'missing') {
        return this.orderNo ? '订单可能已被删除或链接已失效' : '没有带上订单号，无法查看订单'
      }
      return '网络异常或订单已被删除，可重试'
    }
  },
  onLoad(q) {
    this.orderNo = q.orderNo || ''
  },
  onShow() {
    this.paying=false;this.cancelling=false
    this.load()
  },
  methods: {
    fen(v) {
      return fmtFen(v || 0)
    },
    goHome() {
      uni.switchTab({ url: '/pages/menu/index' })
    },
    resetServiceSubject(){this.orderSequence++;this.order={};this.loadState='fail';this.paying=false},
    async load() {
      const seq=++this.orderSequence,no=this.orderNo,pageLive=this.captureServiceAction(),live=()=>pageLive()&&seq===this.orderSequence&&no===this.orderNo
      if (!this.orderNo) {
        this.loadState = 'missing'
        return
      }
      // 已有数据时静默刷新（返回本页 onShow 会再触发），不闪加载态
      if (this.loadState !== 'ok') this.loadState = 'loading'
      try {
        const order=await api.getOrder(no)
        if(!live())return
        this.order=order
        this.loadState = 'ok'
      } catch (e) {
        if(!live())return
        this.showServiceError(e)
        const msg = (e && e.msg) || ''
        // M-OBS-09：业务错（订单不存在）与网络失败分开呈现，不再一律「网络异常」
        this.loadState = msg.includes('不存在') ? 'missing' : 'fail'
        uni.showToast({ title: msg || '订单加载失败', icon: 'none' })
      }
    },
    /**
     * 加菜（F-03 关键规则 3）：会话内再下单 = 新订单 → 新支付 → 新厨工票。
     * 菜单是 tabBar 页，不能用 navigateTo（会报 can not navigateTo a tabbar page），
     * switchTab 不能带参数 —— sessionNo 在 shop store，新单自动挂同一会话，
     * 与「我的订单」页常驻加菜入口（list.vue goOrderMore）同一路径。
     * 不再走 M17「追加到原单」模式（与每单即付口径分叉，复审 L4）。
     */
    async addDish() {
      if(!await this.requireNewOrderService())return
      if(String(this.order.shopId||'')!==String(this.shopStore.shopId||'')){uni.showToast({title:'请扫描原订单门店的桌码后再点餐',icon:'none'});return}
      clearAddTo()
      uni.switchTab({ url: '/pages/menu/index' })
    },
    async continuePay() {
      if(this.paying)return
      const live=this.captureServiceAction();this.paying=true
      try {
        // ★ 用同一个 orderNo 重试支付，绝不重新下单（否则储值会被冻结两次）；
        //   payOrder 内部已含 prepay 契约映射与回调确认轮询（R07）
        const paid = await payOrder(this.orderNo,{isCurrent:live})
        if(!live())return
        if (!paid.ok) {
          uni.showToast({ title: paid.cancelled ? '支付已取消，原单已保留' : '付款结果待核对，请查询原订单', icon: 'none' })
          return
        }
        await this.load()
        if(!live())return
        uni.showToast({ title: '支付成功', icon: 'success' })
      } catch (e) {
        if(!live())return
        this.showServiceError(e)
        uni.showToast({ title: (e && e.msg) || '支付失败', icon: 'none' })
      } finally {if(live())this.paying=false}
    },
    cancel() {
      if(this.cancelling)return
      const pageLive=this.captureServiceAction(),no=this.orderNo,live=()=>pageLive()&&no===this.orderNo
      this.cancelling=true
      uni.showModal({
        title: '取消订单',
        content: '取消后储值与积分将原路退回，确定取消吗？',
        success: async (r) => {
          if (!r.confirm || !live()) {if(live())this.cancelling=false;return}
          try {
            await api.cancelOrder(no)
            if(!live())return
            await this.load()
            if(!live())return
            uni.showToast({ title: '已取消', icon: 'success' })
          } catch (e) {
            if(!live())return
        this.showServiceError(e)
            uni.showToast({ title: (e && e.msg) || '取消结果待核对，请查询原订单', icon: 'none' })
          } finally {if(live())this.cancelling=false}
        }
      })
    }
  }
}
</script>

<style scoped>
.payment-note { display: block; margin-bottom: 8rpx; }
.payment-row + .payment-row { margin-top: 16rpx; }
.page {
  height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--bg);
}

.status-bar {
  background: linear-gradient(135deg, #FF8A4C 0%, #FF6B35 100%);
  padding: 36rpx 28rpx;
  color: #fff;
}

.status {
  font-size: 36rpx;
  font-weight: 700;
  display: block;
}

.status-bar .muted {
  color: rgba(255, 255, 255, 0.85);
}

.body {
  flex: 1;
  padding-bottom: 200rpx;
}

.sec-title {
  font-size: 28rpx;
  font-weight: 600;
  display: block;
  margin-bottom: 12rpx;
}

.line {
  display: flex;
  align-items: center;
  gap: 14rpx;
  padding: 16rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.line-info {
  flex: 1;
}

.line-name {
  display: block;
  font-size: 26rpx;
  font-weight: 600;
}

.qty {
  color: var(--text3);
  font-size: 24rpx;
}

.line-right {
  text-align: right;
  min-width: 150rpx;
}

.line-pay {
  display: block;
  font-size: 26rpx;
  font-weight: 600;
}

.line-origin {
  display: block;
  font-size: 20rpx;
  color: var(--text3);
  text-decoration: line-through;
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
}

.state-card {
  margin: 24rpx 28rpx;
  padding: 60rpx 32rpx;
  text-align: center;
}

.state-title {
  display: block;
  font-size: 32rpx;
  font-weight: 600;
  margin-bottom: 12rpx;
}

.state-desc {
  display: block;
  font-size: 24rpx;
  margin-bottom: 32rpx;
}

.state-card .btn-op {
  margin: 0 auto;
  width: 320rpx;
}

.foot {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  background: #fff;
  display: flex;
  gap: 20rpx;
  padding: 20rpx 28rpx calc(20rpx + env(safe-area-inset-bottom));
  border-top: 2rpx solid var(--line);
}

.btn-op {
  flex: 1;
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
</style>
