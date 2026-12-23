export const designTypes={BANNER:'门店招牌',TEXT:'品牌介绍',NOTICE:'公告',PRODUCTS:'推荐商品',SPACER:'留白'}
export function designBlock(type, y=0){return {id:`b_${globalThis.crypto?.randomUUID?.()||Date.now()}`.replaceAll('-',''),type,x:0,y,w:12,h:type==='PRODUCTS'?7:type==='BANNER'?5:3,title:designTypes[type]||'',text:'',image:'',dishIds:[]}}
export function designTemplate(template='bistro'){
 const themes={bistro:{primary:'#D44927',background:'#F5F6F8',surface:'#FFFFFF',text:'#24312F',radius:16,font:'sans'},tea:{primary:'#28645D',background:'#F1F6F3',surface:'#FFFFFF',text:'#253D38',radius:6,font:'serif'},night:{primary:'#F5BD52',background:'#202A36',surface:'#2D3A49',text:'#F4F6F8',radius:12,font:'sans'}}
 const banner={...designBlock('BANNER'),title:'欢迎来到本店',text:'今天，也好好吃饭。',h:6}
 const notice={...designBlock('NOTICE',6),title:'到店提示',text:'堂食请扫描桌台码开始点餐。',h:2}
 const product={...designBlock('PRODUCTS',8),title:'本店推荐',h:8}
 const about={...designBlock('TEXT',16),title:'关于我们',text:'把新鲜的食材，做成你喜欢的味道。',h:4}
 return {schemaVersion:1,template,theme:{...themes[template]||themes.bistro},blocks:[banner,notice,product,about]}
}
export function designHeight(design){return Math.max(8,...(design?.blocks||[]).map(b=>b.y+b.h))*32}
export function blockStyle(b){return {left:`${b.x/12*100}%`,top:`${b.y*32}px`,width:`${b.w/12*100}%`,height:`${b.h*32}px`}}
export function themeStyle(theme){return {'--design-primary':theme.primary,'--design-background':theme.background,'--design-surface':theme.surface,'--design-text':theme.text,'--design-radius':`${theme.radius}px`,fontFamily:theme.font==='serif'?'"Songti SC", "Noto Serif CJK SC", serif':'"PingFang SC", "Microsoft YaHei", sans-serif'}}
export function positionAllowed(block,all){return Number.isInteger(block.x)&&Number.isInteger(block.y)&&Number.isInteger(block.w)&&Number.isInteger(block.h)&&block.x>=0&&block.y>=0&&block.w>=1&&block.h>=1&&block.x+block.w<=12&&block.y+block.h<=200&&block.h<=24&&!all.some(b=>b.id!==block.id&&block.x<b.x+b.w&&block.x+block.w>b.x&&block.y<b.y+b.h&&block.y+block.h>b.y)}
export function moveBlock(design,id,x,y){const item=design.blocks.find(b=>b.id===id);if(!item)return false;const next={...item,x:Math.max(0,Math.min(12-item.w,Math.round(x))),y:Math.max(0,Math.min(200-item.h,Math.round(y)))};if(!positionAllowed(next,design.blocks))return false;Object.assign(item,next);return true}
