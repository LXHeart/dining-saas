<script setup>
import { blockStyle, designHeight, themeStyle } from '@/utils/shopDesign.js'
defineProps({design:Object,products:{type:Object,default:()=>({})},selected:String,editing:Boolean})
defineEmits(['select','drag'])
</script>
<template>
 <div class="design-canvas" :style="{...themeStyle(design.theme),height:`${designHeight(design)}px`}">
  <section v-for="block in design.blocks" :key="block.id" class="design-position" :style="blockStyle(block)" :class="{selected:editing&&selected===block.id}" :tabindex="editing?0:undefined" @click="$emit('select',block.id)" @keydown.enter="$emit('select',block.id)">
   <button v-if="editing" class="drag-handle" type="button" :aria-label="`拖动${block.title}`" @pointerdown.prevent.stop="$emit('drag',$event,block)">⠿ {{block.title||'组件'}}</button>
   <div class="design-content" :class="[`type-${block.type}`,{editable:editing}]">
    <template v-if="block.type==='BANNER'"><img v-if="block.image" :src="block.image" alt=""/><div class="banner-copy"><strong>{{block.title}}</strong><p>{{block.text}}</p></div></template>
    <template v-else-if="block.type==='PRODUCTS'"><strong>{{block.title}}</strong><div class="products"><article v-for="id in block.dishIds" :key="id"><template v-if="products[id]"><img v-if="products[id].imageUrl" :src="products[id].imageUrl" alt=""/><b>{{products[id].name}}</b><span>{{products[id].soldOut?'暂时售罄':`¥${(Number(products[id].price)/100).toFixed(2)}`}}</span></template><span v-else>商品待预览核对</span></article><p v-if="!block.dishIds.length">{{editing?'选择推荐商品':'暂无推荐商品'}}</p></div></template>
    <template v-else-if="block.type!=='SPACER'"><strong>{{block.title}}</strong><p>{{block.text}}</p></template>
   </div>
  </section>
 </div>
</template>
<style scoped>
.design-canvas{position:relative;width:100%;background:var(--design-background);color:var(--design-text);overflow:hidden}.design-position{position:absolute;padding:4px;box-sizing:border-box;outline-offset:-3px}.design-position.selected{outline:2px solid var(--design-primary);z-index:1}.design-content{height:100%;background:var(--design-surface);border-radius:var(--design-radius);overflow:hidden;padding:14px;box-sizing:border-box;white-space:pre-wrap;overflow-wrap:anywhere}.design-content p{font-size:13px;line-height:1.7;margin:7px 0}.type-BANNER{position:relative;background:var(--design-primary);color:white;display:flex;align-items:flex-end}.type-BANNER>img{position:absolute;inset:0;width:100%;height:100%;object-fit:cover}.banner-copy{position:relative;z-index:1;padding:12px;background:rgba(0,0,0,.25);border-radius:8px;width:100%}.banner-copy strong{font-family:"STKaiti","KaiTi",serif;font-size:26px}.type-NOTICE{border-left:4px solid var(--design-primary);padding:8px 12px}.type-NOTICE strong{font-size:13px}.type-NOTICE p{font-size:12px;margin:3px 0}.type-SPACER{background:transparent}.drag-handle{position:absolute;top:3px;right:4px;max-width:90%;z-index:5;padding:4px 9px;font-size:11px;border:0;background:var(--design-text);color:var(--design-surface);cursor:grab;touch-action:none;border-radius:4px}.products{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-top:12px}.products article{min-width:0;display:flex;flex-direction:column;font-size:12px;gap:4px}.products img{width:100%;height:86px;object-fit:cover;border-radius:8px}.products span{color:var(--design-primary)}.editable{padding-top:26px}
</style>
