<template>
  <view class="page">
    <view class="hero">
      <text class="icon">{{ confirmed ? '✓' : '…' }}</text>
      <text class="title">{{ confirmed ? '付款已确认' : '付款结果待核对' }}</text>
      <text v-if="order.payAmount != null" class="amount">¥{{ fen(order.payAmount) }}</text>
      <!-- F-03：支付成功已推 KDS 厨工票（票面带桌号快照），这里给顾客一句去向说明 -->
      <text v-if="confirmed" class="earned muted">{{ kitchenText }}</text>
      <text v-if="confirmed && earned > 0" class="earned">🎉 本单获得 {{ earned }} 积分</text>
      <!-- 会员 0 积分时说明规则；游客单本就不计积分（F-02），不显示这句 -->
      <text v-if="!confirmed" class="earned muted">{{ readError || '请查询原订单确认当前状态；不要重新下单或重复付款' }}</text>
    </view>

    <view class="card">
      <view class="fee"><text class="muted">订单号</text><text>{{ orderNo }}</text></view>
      <!-- F-03：桌号带人数（「A01 · 3 人」），未绑桌/非扫码单显示 — -->
      <view class="fee"><text class="muted">桌号</text><text>{{ tableText }}</text></view>
      <view class="fee"><text class="muted">下单时间</text><text>{{ order.createdAt }}</text></view>
      <view class="fee"><text class="muted">支付方式</text><text>{{ payChannels }}</text></view>
      <!--
        F-03「后厨状态」占位：C 端没有 KDS 状态接口，按订单状态推导展示
        （2 已支付=已出票待接单 / 3 制作中 / 4 已完成）；不接真数据前不编造进度。
      -->
      <view v-if="confirmed" class="fee">
        <text class="muted">后厨状态</text>
        <text class="kds">{{ kitchenText }}</text>
      </view>
    </view>

    <view class="ops">
      <view v-if="!confirmed" class="btn btn-ghost" @click="load">{{ loading ? '核对中…' : '重新核对' }}</view>
      <view class="btn btn-ghost" @click="goOrders">查看我的订单</view>
      <view class="btn" @click="goMenu">返回点餐</view>
    </view>
  </view>
</template>

<script>
import { useShopStore } from '../../store/shop.js'
import { useMemberStore } from '../../store/member.js'
import { fmtFen } from '../../common/money.js'
import * as api from '../../api/mini.js'
import { mapStores } from 'pinia'
import { captureMiniIdentity, isCurrentMiniIdentity, onMiniIdentityChange } from '../../api/http.js'

export default {
  data() {
    return {
      orderNo: '',
      order: {},
      earned: 0,
      confirmed: false,
      loadSequence:0, livePage:true, loading:false, readError:'', identityUnsubscribe:null
    }
  },
  computed: {
    ...mapStores(useShopStore, useMemberStore),
    shop() {
      return this.shopStore.shop || {}
    },
    /**
     * 桌号文案：绑桌会话中给「A01 · 3 人」，否则 —（非扫码单如实显示没有桌号）。
     *
     * <p>★ 桌号是订单事实属性，读订单响应自带的 tableNo/peopleCount，
     * 不能按「当前绑桌」反查 —— 待支付单可跨桌续付，反查会显示错桌号。
     */
    tableText() {
      const t = this.order.tableNo
      if (!t) return '—'
      return this.order.peopleCount ? `${t} · ${this.order.peopleCount} 人` : t
    },
    /**
     * 后厨状态占位（F-03）：订单状态 2=已支付（已出票等接单）/3=制作中/4=已完成。
     * 状态枚举前端化后：toOrderDetail 已把后端 1→2、2→3、3→4 映射为前端枚举。
     */
    kitchenText() {
      const MAP = { 2: '付款已确认，制作进度请查看原订单', 3: '后厨制作中', 4: '已完成出餐' }
      return MAP[this.order.status] || '制作进度待核对'
    },
    payChannels() {
      const ps = this.order.payments || []
      if (!ps.length) return '—'
      return ps.map((p) => `${p.channelName} ¥${fmtFen(p.amount)}`).join(' + ')
    }
  },
  onLoad(q) {
    this.orderNo = q.orderNo || ''
    if (!this.shopStore.loaded) this.shopStore.load()
  },
  onShow(){this.livePage=true;this.loading=false;if(!this.identityUnsubscribe)this.identityUnsubscribe=onMiniIdentityChange(()=>{this.loadSequence++;this.order={};this.earned=0;this.confirmed=false;this.loading=false;this.readError='身份已变化，请重新查询本人订单'});if(this.orderNo)this.load()},
  onHide(){this.livePage=false;this.loadSequence++},
  onUnload(){this.livePage=false;this.loadSequence++;this.identityUnsubscribe?.()},
  methods: {
    fen(v) {
      return fmtFen(v || 0)
    },
    /**
     * R07：成功页必须等真实业务确认，不能前端支付完就宣告成功。
     * 先轮询 pay-status（回调延迟时最多等 ~12s），再拉订单详情展示。
     * paid 以 pay-status 的布尔为准 —— mock 与后端的 status 编号不同
     * （后端 0=待支付 1=已支付；mock 1=待支付 2=已支付），比编号可靠。
     */
    async load() {
      if(this.loading||!this.orderNo)return
      const seq=++this.loadSequence,identity=captureMiniIdentity(),no=this.orderNo,live=()=>this.livePage&&seq===this.loadSequence&&no===this.orderNo&&isCurrentMiniIdentity(identity)
      this.confirmed=false;this.order={};this.earned=0;this.loading=true;this.readError=''
      try {
        let paid=false
        for(let i=0;i<8;i++){
          if(!live())return
          const status=await api.payStatus(no)
          if(!live())return
          if(status?.paid===true){paid=true;break}
          if(status?.status===4||status?.status===6)break
          if(i<7)await new Promise(resolve=>setTimeout(resolve,1500))
        }
        if(!live())return
        const order=await api.getOrder(no)
        if(!live())return
        if(order?.orderNo!==no)throw new Error('原订单回执不匹配')
        this.order=order;this.earned=order.earnedPoint||0
        this.confirmed=paid&&[2,3,4].includes(order.status)
      }catch(e){if(live()){this.confirmed=false;this.readError='暂未读取付款结果，请重新核对原订单'}}
      finally{if(live())this.loading=false}
    },
    /** F-03：本人订单（拼桌各看各的），待支付单可在那里续付 */
    goOrders() {
      uni.switchTab({ url: '/pages/order/list' })
    },
    /** 返回点餐（会话内再下单即加菜：F-03 每单即付） */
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
  padding-bottom: 40rpx;
}

.hero {
  background: #fff;
  padding: 70rpx 0 60rpx;
  text-align: center;
}

.icon {
  display: inline-block;
  width: 110rpx;
  height: 110rpx;
  line-height: 110rpx;
  border-radius: 50%;
  background: var(--green);
  color: #fff;
  font-size: 56rpx;
}

.title {
  display: block;
  margin-top: 24rpx;
  font-size: 34rpx;
  font-weight: 700;
}

.amount {
  display: block;
  margin-top: 12rpx;
  font-size: 52rpx;
  font-weight: 700;
  color: var(--brand);
}

.earned {
  display: block;
  margin-top: 16rpx;
  font-size: 24rpx;
  color: var(--gold);
}

/* 后厨状态占位（F-03）：绿色小标签观感 */
.kds {
  color: var(--green);
  font-weight: 600;
}

.fee {
  display: flex;
  justify-content: space-between;
  padding: 10rpx 0;
  font-size: 26rpx;
}

.ops {
  margin: 60rpx 24rpx 0;
  display: flex;
  flex-wrap: wrap;
  gap: 24rpx;
}

.ops .btn {
  flex: 1;
}
</style>
