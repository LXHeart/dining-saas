<template>
  <view class="page">
    <service-notice :message="serviceMessage" :loading="businessLoading" :view="serviceView" @refresh="refreshBusiness" @orders="goOwnOrders" />
    <!--
      ===== F-03（D3 拼桌隔离）：本人订单头 =====
      只展示「您下的单」：订单列表由后端按 token 过滤（本人），
      同桌/拼桌他人的单与全桌合计不在此出现（全桌视图仅商户端）。
    -->
    <view class="mine-head">
      <view class="mine-info">
        <text class="mine-title">{{ shopStore.tableNo ? `${shopStore.tableNo} 桌 · 我的订单` : '我的订单' }}</text>
        <text class="muted">仅显示您下的单 · 同桌/拼桌互不可见</text>
      </view>
      <view class="mine-total">
        <text class="mine-amount">¥{{ fen(myPaidTotal) }}</text>
        <text class="muted">当前筛选已载入 · 已支付 {{ myPaidCount }} 单</text>
        <text class="muted">原支付金额</text>
      </view>
    </view>

    <view class="tabs">
      <view
        v-for="t in tabs"
        :key="t.key"
        class="tab"
        :class="{ on: cur === t.key }"
        @click="switchTab(t.key)"
      >{{ t.name }}</view>
    </view>

    <view v-for="o in list" :key="o.orderNo" class="card order" @click="goDetail(o)">
      <view class="between">
        <text class="order-no">订单号 {{ o.orderNo }}</text>
        <text class="status" :class="statusClass(o.status)">{{ o.statusName }}</text>
      </view>
      <text class="muted">{{ o.createdAt }}<template v-if="shopStore.tableNo"> · {{ shopStore.tableNo }} 桌</template></text>

      <view class="items">
        <text v-for="it in o.items" :key="it.itemId" class="item-name">
          {{ it.dishName }}<template v-if="o.itemCount > 1"> 等 {{ o.itemCount }} 件</template><template v-else>×{{ it.qty }}</template>
        </text>
      </view>

      <view class="between foot-row">
        <view>
          <text class="pay">{{ o.paymentDisplay.label }} {{ o.paymentDisplay.amountText }}</text>
          <text v-if="o.paymentDisplay.notice" class="muted payment-notice">{{ o.paymentDisplay.notice }}</text>
        </view>
        <view class="ops">
          <view v-if="o.status === 1" class="op op-main" @click.stop="pay(o)">去支付</view>
          <view v-if="o.status === 2 || o.status === 3" class="op" @click.stop="goDetail(o)">查看进度</view>
          <view v-if="o.status === 4" class="op" @click.stop="goDetail(o)">再来一单</view>
        </view>
      </view>
    </view>

    <view v-if="!loading && loadError && !list.length" class="empty">
      <text class="empty-emoji">📡</text>
      <text class="muted">加载失败，请检查网络</text>
      <view class="go" @click="retry">重试</view>
    </view>

    <view v-if="!loading && !loadError && !list.length" class="empty">
      <text class="empty-emoji">🧾</text>
      <text class="muted">{{ cur === 0 ? '您还没有下单' : '暂无符合条件的订单' }}</text>
      <view class="go" @click="goOrderMore">去点餐</view>
    </view>

    <view v-if="loading" class="empty"><text class="muted">加载中…</text></view>
    <view v-else-if="list.length && (loadError || list.length < total)" class="page-more">
      <text v-if="loadError" class="muted">本页加载失败，已加载订单保留</text>
      <view class="go" @click="load(true)">{{ loadError ? '重试加载' : '加载更多' }}</view>
    </view>

    <!-- F-03：加菜入口常驻 —— 会话内再下单即加菜（每单即付，新订单新支付新厨工票） -->
    <view class="add-dish-bar">
      <view class="add-dish-btn" @click="goOrderMore">＋ 加菜 / 再来一单</view>
    </view>
    <view class="add-dish-pad" />
  </view>
</template>

<script>
import serviceStatusPage from '../../common/service-status-page.js'
import ServiceNotice from '../../components/service-notice.vue'
import { mapStores } from 'pinia'
import { useShopStore } from '../../store/shop.js'
import { fmtFen } from '../../common/money.js'
import { payOrder } from '../../common/payment.js'
import * as api from '../../api/mini.js'
import { guard } from '../../config/features.js'
import { clearAddTo } from '../../common/addto.js'
import { beginPage, resetPagination } from '../../common/pagination.mjs'

export default {
  mixins: [serviceStatusPage],
  components:{ServiceNotice},
  data() {
    return {
      tabs: [
        { key: 0, name: '全部' },
        { key: 1, name: '待支付' },
        { key: 2, name: '进行中' },
        { key: 4, name: '已完成' },
        { key: 'refund', name: '退款' }
      ],
      cur: 0,
      list: [],
      loading: true,
      /** REC-02：网络失败与「确实没单」分开——失败不能渲染成空态误导用户 */
      loadError: false,
      page: 0,
      total: 0, listSequence:0,paying:false
    }
  },
  computed: {
    ...mapStores(useShopStore),
    /** 我的消费合计（F-03：仅本人已支付单之和；全桌合计只在商户端）。
     *  以已加载的分页为口径 —— 后端无汇总接口，翻页后累加更完整 */
    myPaidOrders() {
      return this.list.filter((o) => [2, 3, 4].includes(o.status)
        && o.paymentDisplay?.kind === 'paid' && Number.isSafeInteger(o.payAmount) && o.payAmount >= 0)
    },
    myPaidTotal() {
      return this.myPaidOrders.reduce((a, o) => a + (o.payAmount || 0), 0)
    },
    myPaidCount() {
      return this.myPaidOrders.length
    }
  },
  onShow() {
    this.paying=false
    if (guard('order')) return
    this.load()
  },
  onHide() { resetPagination(this) },
  onUnload() { resetPagination(this) },
  onPullDownRefresh() {
    this.load().then(() => uni.stopPullDownRefresh())
  },
  onReachBottom() {
    return this.load(true)
  },
  watch: {
    'shopStore.shopEpoch'() { this.resetServiceSubject() }
  },
  methods: {
    fen(v) {
      return fmtFen(v || 0)
    },
    resetServiceSubject(){resetPagination(this);this.paying=false;if(this.serviceVisible)return this.load()},
    async load(append = false) {
      const filter=this.cur, epoch=this.shopStore.shopEpoch, shopId=this.shopStore.shopId, pageLive=this.captureServiceAction()
      const request=beginPage(this, append, ()=>pageLive()&&epoch===this.shopStore.shopEpoch&&shopId===this.shopStore.shopId&&filter===this.cur)
      if (!request) return
      try {
        const statusGroup = { 0: 'all', 1: 'pending', 2: 'ongoing', 4: 'completed', refund: 'refund' }[filter]
        const r = await api.orderList({ page: request.page, pageSize: 20, statusGroup })
        request.commit(r)
      } catch (e) {
        if(!request.isCurrent())return
        this.showServiceError(e)
        request.fail()
        uni.showToast({ title: '加载失败', icon: 'none' })
      } finally {
        request.finish()
      }
    },
    retry() {
      return this.load(this.page > 0)
    },
    switchTab(key) {
      if (this.cur === key) return
      this.cur = key
      return this.load()
    },
    statusClass(s) {
      if (s === 1 || s === 6) return 'warn'
      if (s === 5 || s === 7) return 'grey'
      return 'ok'
    },
    goDetail(o) {
      uni.navigateTo({ url: '/pages/order/index?orderNo=' + o.orderNo })
    },
    /**
     * F-03 加菜入口：会话内再下单（新订单 → 新支付 → 新厨工票）。
     * 退出旧「追加到原单」的加菜模式（setAddTo），回到普通点餐即可——
     * sessionNo 在 shop store，新单自动挂同一桌台会话。
     */
    async goOrderMore() {
      if(!await this.requireNewOrderService())return
      clearAddTo()
      uni.switchTab({ url: '/pages/menu/index' })
    },
    async pay(o) {
      if(this.paying)return
      const live=this.captureServiceAction();this.paying=true
      try {
        // payOrder 内部：prepay 契约映射 → requestPayment → 回调确认轮询（R07）
        const paid = await payOrder(o.orderNo,{isCurrent:live})
        if(!live())return
        if (!paid.ok) {
          uni.showToast({ title: paid.cancelled ? '支付已取消，原单已保留' : '付款结果待核对，请查询原订单', icon: 'none' })
          return
        }
        uni.showToast({ title: '支付成功', icon: 'success' })
        await this.load()
      } catch (e) {
        if(!live())return
        this.showServiceError(e)
        uni.showToast({ title: (e && e.msg) || '支付失败', icon: 'none' })
      } finally {if(live())this.paying=false}
    }
  }
}
</script>

<style scoped>
.page-more { text-align: center; padding: 24rpx; }
.page-more .muted { display: block; }
.page-more .go { min-height: 88rpx; display: inline-flex; align-items: center; justify-content: center; box-sizing: border-box; }
.payment-notice { display: block; margin-top: 6rpx; }
.mine-total .muted { display: block; }
.page {
  min-height: 100vh;
  background: var(--bg);
  /* 给常驻加菜条留位，最后一张卡不被盖住 */
  padding-bottom: 40rpx;
}

/* ===== F-03 本人订单头（拼桌隔离标注 + 我的消费合计） ===== */
.mine-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #fff;
  padding: 26rpx 28rpx;
  border-bottom: 2rpx solid var(--line);
}

.mine-title {
  display: block;
  font-size: 32rpx;
  font-weight: 700;
  margin-bottom: 8rpx;
}

.mine-total {
  text-align: right;
}

.mine-amount {
  display: block;
  font-size: 34rpx;
  font-weight: 700;
  color: var(--brand);
  margin-bottom: 6rpx;
}

/* ===== F-03 常驻加菜条 ===== */
.add-dish-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: var(--window-bottom, 0px);
  background: #fff;
  border-top: 2rpx solid var(--line);
  /* 原生 tab 已接管底部安全区；H5 由 --window-bottom 避让 tab。 */
  padding: 16rpx 28rpx;
}

.add-dish-btn {
  height: 84rpx;
  line-height: 84rpx;
  text-align: center;
  border-radius: 42rpx;
  background: var(--brand);
  color: #fff;
  font-size: 30rpx;
  font-weight: 600;
}

.add-dish-pad {
  height: 140rpx;
}

.tabs {
  display: flex;
  background: #fff;
  position: sticky;
  top: 0;
  z-index: 10;
}

.tab {
  flex: 1;
  text-align: center;
  padding: 26rpx 0;
  font-size: 27rpx;
  color: var(--text2);
}

.tab.on {
  color: var(--brand-dark);
  font-weight: 700;
  border-bottom: 4rpx solid var(--brand);
}

.order-no {
  font-size: 24rpx;
  color: var(--text3);
}

.status {
  font-size: 26rpx;
  font-weight: 600;
}

.status.ok {
  color: var(--green);
}

.status.warn {
  color: var(--brand);
}

.status.grey {
  color: var(--text3);
}

.items {
  margin: 14rpx 0;
  display: flex;
  flex-wrap: wrap;
  gap: 14rpx;
}

.item-name {
  font-size: 26rpx;
}

.foot-row {
  margin-top: 8rpx;
}

.pay {
  font-size: 28rpx;
  font-weight: 600;
}

.ops {
  display: flex;
  gap: 16rpx;
}

.op {
  border: 2rpx solid var(--line);
  border-radius: 26rpx;
  padding: 8rpx 26rpx;
  font-size: 24rpx;
  color: var(--text2);
}

.op-main {
  background: var(--brand);
  color: #fff;
  border-color: var(--brand);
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

.go {
  display: inline-block;
  margin-top: 24rpx;
  background: var(--brand);
  color: #fff;
  padding: 16rpx 48rpx;
  border-radius: 36rpx;
  font-size: 28rpx;
}
</style>
