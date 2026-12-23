<template>
  <view class="asset-flows">
    <view class="between"><text class="flow-heading">{{ title }}</text><button class="flow-action" :disabled="flow.status === 'LOADING'" @click="refresh">刷新明细</button></view>
    <text class="muted flow-caption">发生时间按北京时间显示 · {{ unitLabel }}</text>
    <view class="flow-filters">
      <picker mode="date" :value="dateStart" @change="dateStart = $event.detail.value"><view class="flow-date">{{ dateStart || '开始日期' }}</view></picker>
      <text>至</text>
      <picker mode="date" :value="dateEnd" @change="dateEnd = $event.detail.value"><view class="flow-date">{{ dateEnd || '结束日期' }}</view></picker>
      <button class="flow-action" @click="applyDates">筛选</button><button class="flow-action" @click="clearDates">全部</button>
    </view>
    <text v-if="filterError" class="flow-error">{{ filterError }}</text>
    <text v-if="flow.total != null" class="muted flow-caption">已读取 {{ flow.records.length }} 条 · 当前范围共 {{ flow.total }} 条</text>
    <text v-if="flow.totalChanged" class="flow-caption">流水总数有变化，刷新可读取最新记录。</text>
    <text v-if="flow.records.length && (flow.status === 'LOADING' || flow.status === 'ERROR')" class="flow-caption">新读取尚未完成，以下保留上次已读记录。</text>
    <view v-for="record in flow.records" :key="record.flowId" class="flow-row">
      <view class="between"><text>{{ record.remark || '资产变动' }}</text><text class="flow-amount" :class="{ minus: record.amount < 0 }">{{ valueText(record.amount, record.unit, true) }}</text></view>
      <text class="muted flow-caption">{{ timeText(record.occurredAt) }}</text>
      <text class="muted flow-caption">变动前 {{ valueText(record.beforeBalance, record.unit) }} · 变动后 {{ valueText(record.afterBalance, record.unit) }}</text>
      <button class="flow-source" :disabled="sourceLoading" @click="openSource(record)">{{ record.source.canOpen ? '查看来源' : '查看来源说明' }}</button>
    </view>
    <view v-if="sourceRecord" class="source-detail">
      <text class="flow-heading">来源详情</text>
      <text v-if="sourceLoading" class="flow-caption">正在核对来源权限…</text>
      <text v-if="sourceError" class="flow-error">{{ sourceError }}</text>
      <template v-if="sourceDetail">
        <text class="flow-caption">{{ sourceDetail.businessNo || '暂无可核对的来源单号' }}</text>
        <text class="flow-caption">{{ sourceDetail.reason || sourceExplanation(sourceDetail) }}</text>
        <template v-if="sourceDetail.type === 'ASSET_ADJUSTMENT' && sourceDetail.canOpen">
          <text class="flow-caption">{{ valueText(sourceRecord.amount, sourceRecord.unit, true) }}</text>
          <text class="flow-caption">变动前 {{ valueText(sourceRecord.beforeBalance, sourceRecord.unit) }} · 变动后 {{ valueText(sourceRecord.afterBalance, sourceRecord.unit) }}</text>
        </template>
        <template v-if="sourceDetail.type === 'STORED_REFUND' && sourceDetail.canOpen && sourceDetail.detail">
          <text class="flow-heading flow-caption">储值本金退款 · 只读详情</text>
          <text class="flow-caption">申请退还本金 {{ sourceMoney(sourceDetail.detail.refundAmount) }}</text>
          <text class="flow-caption">{{ refundStatus(sourceDetail.detail.status, sourceDetail.detail.integrity) }}</text>
          <text v-if="sourceDetail.detail.integrity === 'UNVERIFIED'" class="flow-caption flow-error">退款分段关联或金额不完整，来源待核</text>
          <text class="flow-caption">{{ refundEffect(sourceDetail.detail.flow.effect) }}</text>
          <text v-if="sourceDetail.detail.flow.segmentSeq !== null" class="flow-caption">对应关闭分段 {{ sourceDetail.detail.flow.segmentSeq }}</text>
          <text class="flow-caption">本次账户变动 {{ sourceMoney(sourceDetail.detail.flow.amount, true) }}</text>
          <text class="flow-caption">变动前 {{ sourceMoney(sourceDetail.detail.flow.beforeBalance) }} · 变动后 {{ sourceMoney(sourceDetail.detail.flow.afterBalance) }}</text>
          <text class="flow-caption">流水时间 {{ timeText(sourceDetail.detail.flow.occurredAt) }}</text>
          <text class="flow-caption">退款创建时间 {{ timeText(sourceDetail.detail.createdAt) }}</text>
          <text class="flow-caption">退款完成时间 {{ timeText(sourceDetail.detail.refundedAt) }}</text>
          <text class="flow-heading flow-caption">退款分段（{{ sourceDetail.detail.segments.length }}）</text>
          <text v-if="!sourceDetail.detail.segments.length" class="flow-caption">暂无可核对分段，来源待核</text>
          <view v-for="(segment, index) in sourceDetail.detail.segments" :key="segment.seq + '-' + index" class="source-segment">
            <text class="flow-caption">分段 {{ segment.seq }} · {{ segmentStatus(segment.status) }}</text>
            <text class="flow-caption">原充值单 {{ segment.rechargeNo }}</text>
            <text class="flow-caption">本金 {{ sourceMoney(segment.amount) }}</text>
            <text class="flow-caption">渠道状态 {{ channelStatus(segment.channelStatus) }}</text>
            <text class="flow-caption">渠道确认时间 {{ timeText(segment.channelConfirmedAt) }}</text>
          </view>
        </template>
      </template>
      <button v-if="sourceError" class="flow-action" @click="openSource(sourceRecord)">重试来源读取</button>
    </view>
    <view v-if="flow.status === 'ERROR'" class="flow-status"><text>{{ flow.error }}</text><button @click="loadMore">重试本页</button></view>
    <text v-else-if="flow.status === 'LOADING'" class="flow-status">流水读取中…</text>
    <text v-else-if="flow.status === 'SUCCESS' && !flow.records.length" class="flow-status">当前范围暂无流水</text>
    <button v-else-if="flow.hasMore" class="flow-more" @click="loadMore">加载更多明细</button>
    <text v-else class="muted flow-status">已读取全部明细</text>
  </view>
</template>
<script>
import { mapStores } from 'pinia'
import { useShopStore } from '../store/shop.js'
import { captureMiniIdentity, currentCustomerIdentity, onMiniIdentityChange, onCustomerIdentityChange } from '../api/http.js'
import * as api from '../api/mini.js'
import { createAssetFlowState, invalidateAssetFlow, loadAssetFlowPage, mapAssetFlowSource, flowValue, flowTime, assetSourceDestination } from '../common/asset-flow.mjs'
export default {
  props: {kind:{type:String,required:true},active:{type:Boolean,default:false}},
  data(){return {flow:createAssetFlowState(this.kind),ready:false,identityUnsubscribe:null,customerUnsubscribe:null,
    dateStart:'',dateEnd:'',filters:{},filterError:'',sourceRecord:null,sourceDetail:null,sourceError:'',sourceLoading:false,sourceSequence:0,sourceReturn:null}},
  computed:{
    ...mapStores(useShopStore),
    title(){return {POINT:'积分明细',GROWTH:'成长值明细',PRINCIPAL:'本金明细',GIFT:'赠送金明细'}[this.kind]},
    unitLabel(){return ['PRINCIPAL','GIFT'].includes(this.kind)?'金额单位：元':'数量单位：'+(this.kind==='POINT'?'积分':'成长值')},
    shopContext(){return JSON.stringify([this.shopStore.shopId,this.shopStore.shopEpoch])}
  },
  watch:{
    active(value){
      if(!this.ready)return
      if(value){this.resume();return}
      const ticket=this.sourceReturn
      this.invalidate(false)
      if(ticket&&ticket.context===this.context()&&ticket.kind===this.kind){ticket.hidden=true;this.sourceReturn=ticket}
    },
    kind(){this.invalidate(true);this.flow.kind=this.kind;if(this.active&&this.ready)this.refresh()},
    shopContext(){this.resetContext()}
  },
  mounted(){
    this.ready=true
    this.identityUnsubscribe=onMiniIdentityChange(()=>this.resetContext())
    this.customerUnsubscribe=onCustomerIdentityChange(()=>this.resetContext())
    if(this.active)this.refresh()
  },
  beforeUnmount(){this.ready=false;this.invalidate(true);this.identityUnsubscribe?.();this.customerUnsubscribe?.()},
  methods:{
    context(){const identity=captureMiniIdentity();return JSON.stringify([this.shopContext,identity.token,identity.epoch,currentCustomerIdentity()?.version])},
    invalidate(clear){invalidateAssetFlow(this.flow,clear);this.sourceReturn=null;this.sourceSequence++;this.sourceRecord=null;this.sourceDetail=null;this.sourceError='';this.sourceLoading=false},
    resetContext(){if(this.flow.context===this.context())return;this.invalidate(true);if(this.active&&this.ready)this.refresh()},
    read(refresh){if(!this.active||!this.ready)return;return loadAssetFlowPage(this.flow,{read:api.getAssetFlows,context:()=>this.context(),current:()=>this.active&&this.ready,refresh,filters:this.filters})},
    refresh(){this.sourceReturn=null;this.sourceSequence++;this.sourceRecord=null;this.sourceDetail=null;this.sourceLoading=false;return this.read(true)},
    // Scroll observations stay off reactive data: they never trigger view updates.
    rememberScroll(top){if(Number.isFinite(top)&&top>=0)this._flowScrollTop=top},
    resume(){
      const ticket=this.sourceReturn
      this.sourceReturn=null
      if(!ticket?.opened||!ticket.hidden||ticket.context!==this.context()||ticket.kind!==this.kind
        ||this.flow.context!==ticket.context||this.flow.page<1)return this.refresh()
      const sequence=this.sourceSequence
      this.$nextTick(()=>{
        if(this.ready&&this.active&&sequence===this.sourceSequence&&ticket.context===this.context()&&ticket.kind===this.kind)
          uni.pageScrollTo({scrollTop:ticket.scrollTop,duration:0})
      })
    },
    navigateSource(url){
      this.sourceReturn={context:this.context(),kind:this.kind,scrollTop:this._flowScrollTop||0,opened:false,hidden:false}
      const ticket=this.sourceReturn
      uni.navigateTo({url,
        success:()=>{if(this.sourceReturn===ticket)ticket.opened=true},
        fail:()=>{
          if(this.sourceReturn!==ticket)return
          this.sourceReturn=null
          if(this.ready&&this.active&&ticket.context===this.context())this.sourceError='来源页面打开失败，请重试'
        }
      })
    },
    loadMore(){return this.read(false)},
    applyDates(){
      if((!this.dateStart)!==(!this.dateEnd)||this.dateStart>this.dateEnd){this.filterError='请同时选择开始和结束日期，开始日期不能晚于结束日期';return}
      this.filterError='';this.filters=this.dateStart?{dateStart:this.dateStart,dateEnd:this.dateEnd}:{};return this.refresh()
    },
    clearDates(){this.dateStart='';this.dateEnd='';return this.applyDates()},
    valueText:flowValue,timeText:flowTime,
    sourceExplanation(source){
      if(!source.canOpen)return '当前来源不可打开'
      if(source.type==='STORED_REFUND'&&(source.detail.integrity==='UNVERIFIED'||source.detail.flow.effect==='UNVERIFIED'))return '来源待核'
      return '来源已核对'
    },
    sourceMoney(value,signed=false){return value===null?'金额待核':flowValue(value,'FEN',signed)},
    refundStatus(value,integrity){return value===1&&integrity==='UNVERIFIED'?'退款状态待核，请核对分段':['退款处理中','主单标记退款完成，请核对分段','部分或全部分段已关闭，请核对分段'][value]},
    segmentStatus(value){return value===null?'状态待核':['待处理','已确认退款','已关闭'][value]},
    channelStatus(value){return {PROCESSING:'处理中',SUCCESS:'已确认退款',CLOSED:'已关闭',ABNORMAL:'异常待核'}[value]||'状态待核'},
    refundEffect(value){return {REFUND_DEBIT:'受理退款，已扣除账户本金；到账结果请核对分段',CLOSED_RESTORE:'该退款分段关闭，本金已恢复到账户',UNVERIFIED:'本条流水与退款分段关系待核'}[value]},
    async openSource(record){
      if(this.sourceLoading||!this.active||!this.flow.records.some(row=>row.flowId===record.flowId&&row.kind===record.kind))return
      const context=this.context(),sequence=++this.sourceSequence
      const current=()=>this.ready&&this.active&&sequence===this.sourceSequence&&context===this.context()
      this.sourceRecord=record;this.sourceDetail=null;this.sourceError='';this.sourceLoading=true
      try{
        const source=mapAssetFlowSource(await api.getAssetFlowSource(record.kind,record.flowId))
        if(!current())return
        if(source.type==='STORED_REFUND'&&source.canOpen&&(record.kind!=='PRINCIPAL'||source.detail.flow.flowId!==record.flowId))throw new Error('来源与当前流水不一致，请重试')
        this.sourceDetail=source
        const url=assetSourceDestination(source)
        if(url)this.navigateSource(url)
      }catch(error){if(current()){this.sourceReturn=null;this.sourceError=error?.msg||error?.message||'来源读取失败，请重试'}}
      finally{if(sequence===this.sourceSequence)this.sourceLoading=false}
    }
  }
}
</script>
<style scoped>
.flow-heading { font-size:28rpx;font-weight:600; }
.flow-caption { display:block;font-size:24rpx;line-height:1.7;margin-top:8rpx;overflow-wrap:anywhere; }
.flow-filters { display:flex;flex-wrap:wrap;align-items:center;gap:10rpx;margin:16rpx 0; }
.flow-date { min-height:88rpx;display:flex;align-items:center;font-size:24rpx;background:var(--bg);padding:0 12rpx; }
.flow-action,.flow-source { min-height:88rpx;font-size:24rpx;line-height:88rpx;margin:0;padding:0 18rpx; }
.flow-row { padding:24rpx 0;border-bottom:2rpx solid var(--line); }
.flow-amount { font-weight:600;color:var(--green);font-size:28rpx; }
.flow-amount.minus,.flow-error { color:var(--red); }
.flow-source { display:inline-block;margin-top:12rpx; }
.source-detail { padding:20rpx;background:var(--bg);margin:20rpx 0;border-radius:12rpx; }
.source-segment { padding:12rpx 0;margin-top:12rpx;border-top:2rpx solid var(--line); }
.flow-status { display:block;padding:24rpx 0;text-align:center;font-size:26rpx; }
.flow-more { min-height:88rpx;font-size:26rpx;margin-top:20rpx; }
</style>
