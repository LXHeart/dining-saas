import { entryFixture } from './support/unified-entry.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { compile } from '@vue/compiler-dom'
import { parse } from '@vue/compiler-sfc'
import { renderToString } from '@vue/server-renderer'
const read=p=>fs.readFileSync(new URL('../src/'+p,import.meta.url),'utf8')
const strip=s=>s.replace(/^import .*$/gm,'').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g,'')
function harness(){
 const calls=[],nav=[],toasts=[];let who={token:'A',epoch:0},verified={version:1};let visible=true
 const routes={'/mini/home/blocks':[{blockId:'B',type:3,title:'今日推荐'}],'/mini/home/block/B/items':[
  {itemId:'I',refType:1,refId:'9007199254740995',dish:{type:1,name:'菌菇汤',imageUrl:'https://img.example/dish.jpg',price:1200,vipPrice:1000,soldOut:false,monthlySales:8}},
  {itemId:'O',refType:1,refId:'2',dish:{type:1,name:'售罄汤',price:1300,soldOut:true}},
  {itemId:'X',refType:1,refId:'3',dish:null}]}
 const shop={shopId:'1001',shopEpoch:0,loaded:true,categories:[],inSession:false,load:async()=>{},dishes:[{dishId:'9007199254740995',categoryId:'C',name:'菌菇汤',price:1200,skus:[{skuId:'901',name:'大份',status:1,deltaPrice:0}],defaultSkuId:'901'}]}
 const ctx=vm.createContext({...entryFixture(),USE_MOCK:false,get:async(path,params)=>{calls.push({path,params});const r=routes[path];return typeof r==='function'?r():r},
  captureMiniIdentity:()=>({...who}),currentCustomerIdentity:()=>verified,
  mapStores:()=>({}),serviceStatusPage:{},ServiceNotice:{},DishThumb:{},CartBar:{},QtyStepper:{},useShopStore:()=>shop,useMemberStore:()=>({}),useCartStore:()=>({}),fmtFen:v=>(v/100).toFixed(2),
  getAddTo:()=>'',setTimeout:()=>0,clearTimeout(){},uni:{switchTab:v=>nav.push(v.url),showToast:v=>toasts.push(v.title)}})
 vm.runInContext(strip(read('api/mini.js'))+';globalThis.api={getShopDesign,getHomeBlocks,getHomeBlockItems,getMenu}',ctx)
 vm.runInContext(strip(read('common/recommendation-selection.mjs'))+';globalThis.selection={queueRecommendation,takeRecommendation}',ctx)
 function page(name){const d=parse(read(`pages/${name}/index.vue`)).descriptor;vm.runInContext('{'+strip(d.script.content).replace('export default','globalThis.def=')+'}',ctx)
  const def=ctx.def,p={...def.data(),shopStore:shop,memberStore:{},cartStore:{add(){throw Error('must not add cart')}},salesAllowed:true,serviceVisible:true,
   captureServiceAction:()=>{const start=who,epoch=shop.shopEpoch;return()=>visible&&start===who&&epoch===shop.shopEpoch},requireNewOrderService:async()=>true}
  for(const [key,fn] of Object.entries(def.methods))p[key]=fn.bind(p)
  for(const [key,fn] of Object.entries(def.computed))Object.defineProperty(p,key,{get:fn.bind(p)})
  p.measureOffsets=()=>{};p.pickCat=()=>{}
  const render=new Function('Vue',compile(d.template.content,{mode:'function',prefixIdentifiers:true,isCustomElement:()=>true}).code)(Vue)
  return {p,def,render}
 }
 return {ctx,shop,routes,calls,nav,toasts,page,hide:()=>visible=false,identity:()=>{who={token:'A',epoch:who.epoch+2}},membership:()=>verified={version:2}}
}
function nodes(n){return n&&typeof n==='object'?[n,...(Array.isArray(n.children)?n.children.flatMap(nodes):[])]:[]}
test('P03 nested M08 fields retain exact refId, HTTPS image, cents and sold-out; unavailable reference is absent',async()=>{
 const h=harness(),blocks=await h.ctx.api.getHomeBlocks('1001'),[item,out]=blocks[0].items
 assert.equal(blocks[0].items.length,2);assert.equal(item.dishId,'9007199254740995');assert.equal(item.imageUrl,'https://img.example/dish.jpg');assert.equal(item.price,1200);assert.equal(item.vipPrice,1000);assert.equal(out.soldOut,true)
})
test('P03 actual home retry distinguishes M08 failure, empty, and recovered card',async()=>{
 const h=harness(),source=h.routes['/mini/home/block/B/items'];h.routes['/mini/home/block/B/items']=()=>{throw Error('网络中断')}
 h.shop.blocks=await h.ctx.api.getHomeBlocks('1001');const {p,render}=h.page('home')
 let tree=nodes(render(p,[]));const button=tree.find(n=>n.type==='button'&&n.children==='重新读取推荐');assert.ok(button)
 h.routes['/mini/home/block/B/items']=[];await button.props.onClick()
 assert.equal(h.shop.blocks[0].itemsStatus,'SUCCESS');assert.equal(h.shop.blocks[0].items.length,0)
 tree=nodes(render(p,[]));assert.ok(tree.find(n=>n.type==='button'&&n.children==='查看完整菜单'))
 h.routes['/mini/home/block/B/items']=source;await p.retryBlock(h.shop.blocks[0]);assert.equal(p.blocks[0].items.length,2)
})
test('P03 real rendered card selects same refId and menu opens explicit unselected SKU without cart write',async()=>{
 const h=harness();h.shop.blocks=await h.ctx.api.getHomeBlocks('1001');const home=h.page('home')
 const card=nodes(home.render(home.p,[])).find(n=>typeof n.props?.class==='string'&&n.props.class.includes('dish-row'))
 await card.props.onClick();assert.deepEqual(h.nav,['/pages/menu/index'])
 const menu=h.page('menu');let consumptionError;const consume=menu.p.consumeRecommendation;menu.p.consumeRecommendation=()=>{try{return consume()}catch(e){consumptionError=e}};menu.def.onShow.call(menu.p);await new Promise(resolve=>setImmediate(resolve));assert.equal(consumptionError,undefined)
 assert.equal(menu.p.curDish.dishId,'9007199254740995');assert.equal(menu.p.specVisible,true);assert.equal(menu.p.curSku,null)
 await menu.p.confirmAdd();assert.equal(h.toasts.at(-1),'请选择规格')
 assert.equal(h.ctx.selection.takeRecommendation(h.shop),null,'intent consumed exactly once')
})
for(const change of ['identity-A-B-A','membership','shop','hide-before-menu-ready','missing','soldOut'])test('P03 recommendation refuses changed target '+change,async()=>{
 const h=harness();h.shop.blocks=await h.ctx.api.getHomeBlocks('1001');const home=h.page('home');await home.p.selectDish(home.p.blocks[0].items[0]);const menu=h.page('menu')
 if(change==='identity-A-B-A')h.identity();if(change==='membership')h.membership();if(change==='shop')h.shop.shopEpoch++
 if(change==='missing')h.shop.dishes=[];if(change==='soldOut')h.shop.dishes[0].soldOut=true
 if(change==='hide-before-menu-ready'){let release;h.shop.load=()=>new Promise(r=>release=r);menu.def.onShow.call(menu.p);h.hide();menu.def.onHide.call(menu.p);release();await new Promise(resolve=>setImmediate(resolve))}
 else menu.p.consumeRecommendation()
 assert.equal(menu.p.specVisible,false)
})
test('P03 rendered image failure switches to explicit no-image and sold-out handler cannot navigate',async()=>{
 const h=harness();h.shop.blocks=await h.ctx.api.getHomeBlocks('1001');const {p,render}=h.page('home')
 const recommendationImages=()=>nodes(render(p,[])).filter(n=>typeof n.props?.class==='string'&&n.props.class.split(' ').includes('recommendation-cover')).flatMap(nodes).filter(n=>n.type==='image')
 const image=recommendationImages()[0];assert.equal(image.props.src,'https://img.example/dish.jpg');image.props.onError()
 assert.equal(recommendationImages().length,0)
 await p.selectDish(p.blocks[0].items[1]);assert.equal(h.nav.length,0);assert.equal(h.toasts.at(-1),'该菜品已售罄')
})


test('M10 ordinary and recommended dishes expose the same grouped server IDs and quoted single-option prices', async () => {
  const h = harness()
  const path = '/mini/shop/1001/menu'
  const dishId = '9007199254740995'
  const mild = { specGroup:'辣度', specValue:'微辣', priceDelta:0, specId:'121328774463700001' }
  const spicy = { specGroup:'辣度', specValue:'中辣', priceDelta:200, specId:'121328774463700002' }
  const large = { specGroup:'份量', specValue:'大份', priceDelta:300, specId:'121328774463700003' }
  const dish = { dishId, categoryId:'C', name:'标准菜', type:1, price:1800, skus:[{skuId:'901',name:'标准份',priceDelta:0,status:1}], defaultSkuId:'901' }
  const categories = [{ categoryId:'C', name:'主食' }]
  h.routes[path] = { categories, dishes:[{ ...dish, specs:[mild, spicy, large] }] }
  const menu = h.page('menu')
  menu.p.cartStore.items = []
  const render = () => nodes(menu.render(menu.p, []))
  const load = async () => Object.assign(h.shop, await h.ctx.api.getMenu('1001'))
  h.shop.load = load
  await load()
  const option = (tree, id) => tree.find(node => node.key === id)
  const open = () => render().find(node => node.props?.class === 'pick').props.onClick()

  for (const source of ['ordinary', 'recommendation']) {
    if (source === 'ordinary') await open()
    else {
      h.ctx.selection.queueRecommendation(dishId, h.shop)
      menu.p.consumeRecommendation()
    }
    assert.equal(menu.p.specVisible, true)
    assert.equal(menu.p.curDish.dishId, dishId)
    option(render(), mild.specId).props.onClick()
    option(render(), spicy.specId).props.onClick()
    assert.deepEqual(Array.from(menu.p.curSpecs, item => item.specId), [spicy.specId])
    assert.equal(menu.p.computedPrice, 2000)
    option(render(), large.specId).props.onClick()
    assert.deepEqual(Array.from(menu.p.curSpecs, item => item.specId), [spicy.specId, large.specId])
    assert.equal(menu.p.computedPrice, 2300)
    menu.p.closeSpec()
  }

  // Traverse the visible legacy option, refresh control and same ordinary menu entry.
  for (const invalidId of [undefined, 9007199254740992, '', '0', mild.specId]) {
    h.routes[path].dishes[0].specs = [mild, { ...spicy, specId:invalidId }]
    await load()
    await open()
    const tree = render()
    assert.ok(tree.some(node => node.children === '规格信息不完整，请重新读取菜单后选择。'))
    assert.equal(tree.some(node => node.children === '加入购物车'), false)
    assert.ok(tree.find(node => node.key === 'display-1'))
    option(tree, mild.specId).props.onClick()
    assert.equal(menu.p.curSpecs.length, 0)
    let writes = 0
    menu.p.addForSubject = async () => { writes++; return false }
    await menu.p.confirmAdd()
    await menu.p.quickAdd(menu.p.curDish)
    assert.equal(writes, 0)
    h.routes[path].dishes[0].specs = [mild, spicy]
    await tree.find(node => node.children === '重新读取菜单').props.onClick()
    assert.equal(menu.p.specVisible, false)
    await open()
    assert.equal(menu.p.curDish.specOptionsIncomplete, false)
    option(render(), spicy.specId).props.onClick()
    assert.equal(menu.p.computedPrice, 2000)
    menu.p.closeSpec()
  }
})
