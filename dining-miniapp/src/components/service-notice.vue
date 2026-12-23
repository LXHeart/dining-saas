<template>
  <view v-if="message" class="service-notice" role="status">
    <text class="service-message">{{ message }}</text>
    <text v-if="view && view.canViewOwnOrders" class="service-detail">仍可查看本人订单{{ view.aftercareAvailable ? '；已付款订单及售后按原单和当前身份办理' : '' }}。</text>
    <view class="service-actions"><button :disabled="loading" @click="$emit('refresh')">重新核对</button><button @click="$emit('orders')">查看我的订单</button></view>
  </view>
</template>
<script>
export default {props:{message:{type:String,default:''},loading:Boolean,view:{type:Object,default:null}},emits:['refresh','orders']}
</script>
<style scoped>
.service-notice{flex-shrink:0;padding:20rpx 28rpx;background:#fff4e0;color:#704900;border-bottom:1rpx solid #ead5b4}.service-message,.service-detail{display:block;font-size:26rpx;line-height:1.6}.service-detail{font-size:24rpx;margin-top:6rpx}.service-actions{display:flex;flex-wrap:wrap;gap:16rpx;margin-top:12rpx}.service-actions button{font-size:24rpx;min-height:88rpx;line-height:1.4;padding:16rpx 24rpx;background:#fff;color:#704900;display:flex;align-items:center;margin:0}
</style>
