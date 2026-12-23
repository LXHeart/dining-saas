<template>
 <view v-if="render?.design" class="design" :style="themeStyle">
  <view class="canvas" :style="{height:height+'px'}">
   <view v-for="block in render.design.blocks" :key="block.id" class="position" :style="position(block)">
    <view class="content" :class="'kind-'+block.type">
     <template v-if="block.type==='BANNER'"><image v-if="block.image" :src="block.image" mode="aspectFill" class="banner-image"/><view class="banner-copy"><text class="banner-title">{{block.title}}</text><text class="paragraph">{{block.text}}</text></view></template>
     <template v-else-if="block.type==='PRODUCTS'"><text class="title">{{block.title}}</text><view class="products"><view v-for="id in block.dishIds.filter(id=>render.products[id])" :key="id" class="product" @click="choose(id)"><image v-if="render.products[id].imageUrl" :src="render.products[id].imageUrl" mode="aspectFill"/><text>{{render.products[id].name}}</text><text class="price">{{render.products[id].soldOut?'暂时售罄':'¥'+(Number(render.products[id].price)/100).toFixed(2)}}</text></view><text v-if="!block.dishIds.some(id=>render.products[id])" class="paragraph">暂无推荐商品</text></view></template>
     <template v-else-if="block.type!=='SPACER'"><text class="title">{{block.title}}</text><text class="paragraph">{{block.text}}</text></template>
    </view>
   </view>
  </view>
 </view>
</template>
<script>
export default {
 props:{render:Object},emits:['select'],
 computed:{
  height(){return Math.max(8,...(this.render?.design?.blocks||[]).map(b=>b.y+b.h))*32},
  themeStyle(){const t=this.render.design.theme;return {'--design-primary':t.primary,'--design-background':t.background,'--design-surface':t.surface,'--design-text':t.text,'--design-radius':t.radius+'px',fontFamily:t.font==='serif'?'Songti SC, serif':'PingFang SC, sans-serif'}}
 },
 methods:{position(b){return {left:b.x/12*100+'%',top:b.y*32+'px',width:b.w/12*100+'%',height:b.h*32+'px'}},choose(id){if(!this.render.products[id]?.soldOut)this.$emit('select',this.render.products[id])}}
}
</script>
<style scoped>
.design{background:var(--design-background);color:var(--design-text)}.canvas{position:relative;width:100%;overflow:hidden}.position{position:absolute;padding:4px;box-sizing:border-box}.content{height:100%;background:var(--design-surface);border-radius:var(--design-radius);overflow:hidden;padding:14px;box-sizing:border-box;white-space:pre-wrap;word-break:break-word}.title{display:block;font-size:16px;font-weight:600}.paragraph{display:block;font-size:13px;line-height:1.7;margin:7px 0}.kind-BANNER{position:relative;background:var(--design-primary);color:white;display:flex;align-items:flex-end}.banner-image{position:absolute;top:0;left:0;width:100%;height:100%}.banner-copy{position:relative;z-index:1;padding:12px;background:rgba(0,0,0,.25);border-radius:8px;width:100%}.banner-title{font-family:STKaiti,KaiTi,serif;font-size:26px;font-weight:600}.kind-NOTICE{border-left:4px solid var(--design-primary);padding:8px 12px}.kind-NOTICE .title{font-size:13px}.kind-NOTICE .paragraph{font-size:12px;margin:3px 0}.kind-SPACER{background:transparent}.products{display:flex;flex-wrap:wrap;gap:10px;margin-top:12px}.product{width:calc(50% - 5px);min-width:0;display:flex;flex-direction:column;font-size:12px;gap:4px}.product image{width:100%;height:86px;border-radius:8px}.price{color:var(--design-primary)}
</style>
