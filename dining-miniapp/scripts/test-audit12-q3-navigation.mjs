import { entryFixture } from './support/unified-entry.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import * as Vue from 'vue'
import {parse} from '@vue/compiler-sfc'
import {compile} from '@vue/compiler-dom'
import {beginPage,resetPagination,mapPageResult} from '../src/common/pagination.mjs'
import {orderPaymentDisplay} from '../src/common/order-payment-display.mjs'
const sourceRoot=process.env.AD022_NAV_SOURCE_ROOT||fileURLToPath(new URL('../src/',import.meta.url))
const read=name=>fs.readFileSync(path.join(sourceRoot,name),'utf8')
const config=JSON.parse(read('pages.json'))
const strip=s=>s.replace(/^import .*$/gm,'').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g,'')
const clone=v=>JSON.parse(JSON.stringify(v))
const flush=async()=>{await new Promise(r=>setImmediate(r));await Vue.nextTick()}
const compileTemplate=t=>new Function('Vue',compile(t,{mode:'function',prefixIdentifiers:true,isCustomElement:()=>true}).code)(Vue)
const renderer = Vue.createRenderer({
  createElement: type => ({ type, props: {}, children: [], parent: null }),
  createText: text => ({ type: '#text', text, children: [], parent: null }),
  createComment: text => ({ type: '#comment', text, children: [], parent: null }),
  setText: (node, text) => { node.text = text },
  setElementText: (node, text) => { node.children = [{ type: '#text', text, children: [], parent: node }] },
  patchProp: (node, key, previous, value) => { node.props[key] = value },
  insert(node, parent, anchor = null) {
    if (node.parent) { const index = node.parent.children.indexOf(node); if (index >= 0) node.parent.children.splice(index, 1) }
    const index = anchor ? parent.children.indexOf(anchor) : -1
    parent.children.splice(index < 0 ? parent.children.length : index, 0, node); node.parent = parent
  },
  remove(node) { const index = node.parent?.children.indexOf(node); if (index >= 0) node.parent.children.splice(index, 1); node.parent = null },
  parentNode: node => node.parent,
  nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1] || null
})
const nodes = node => [node, ...node.children.flatMap(nodes)]
const text = node => node.type === '#comment' ? '' : (node.text || '') + node.children.map(text).join('')
function harness(t){
 let token='A',epoch=0,held=null,currentRoute='/pages/home/index',loadNo=0
 const calls=[],routes=[],violations=[],identityListeners=[],instances=new Map(),stack=[]
 const shop=Vue.reactive({shopId:'1001',shopEpoch:0,shop:{name:'北门餐厅'},loaded:true,loading:false,blocks:[],inSession:false,load:async()=>{},dishes:[],categories:[]})
 const member=Vue.reactive({profile:{memberId:'M',nickname:'会员'},hasMemberIdentity:true,storedAccount:{principal:0,gift:0},pointBalance:0,growthToNext:0,growthPercent:0,usableCoupons:[],couponsCurrent:true,load:async()=>{},resourceState:()=>({status:'SUCCESS',value:{}})})
 const registered=new Set(config.pages.map(p=>'/'+p.path)),tabs=new Set(config.tabBar.list.map(p=>'/'+p.pagePath))
 const route=(method,options)=>{
  const target=options.url.split('?')[0];assert.ok(registered.has(target),'registered '+target)
  if(method==='switchTab')assert.ok(tabs.has(target),'switchTab requires declared tab: '+target)
  if(['navigateTo','redirectTo'].includes(method))assert.ok(!tabs.has(target),'ordinary navigation cannot open tab: '+target)
  const prev=instances.get(currentRoute);if(prev)hide(prev)
  if(method==='navigateTo')stack.push(currentRoute);else stack.splice(0)
  currentRoute=target;routes.push({method,url:options.url});options.success?.({})
  if(target==='/pages/order/list'){const item=mount('order/list');show(item)}
 }
 const context=vm.createContext({...entryFixture(),beginPage,resetPagination,mapPageResult,orderPaymentDisplay,USE_MOCK:false,FEATURES:{order:true,growth:true,point:true,stored:true,coupon:true},
  ServiceNotice:{},AssetResource:{},DishThumb:{},CartBar:{},QtyStepper:{},useShopStore(){},useMemberStore(){},useCartStore(){},mapStores:()=>({}),fmtFen:v=>(Number(v)/100).toFixed(2),guard:()=>false,clearAddTo(){},getAddTo:()=>'',takeRecommendation:()=>null,openPrivacyContract(){},getToken:()=>token,setToken:v=>{token=v},payOrder:()=>{throw Error('payment forbidden')},
  captureMiniIdentity:()=>({token,epoch}),isCurrentMiniIdentity:who=>who.token===token&&who.epoch===epoch,onMiniIdentityChange:fn=>{identityListeners.push(fn);return()=>{}},
  getServiceStatus:async()=>({canCreateOrder:false,canViewOwnOrders:true}),getShop:async()=>({shopId:'1001'}),shopSales:()=>({canAcceptNewOrder:false}),shopSalesMessage:()=>'',shopSalesRefreshDelay:()=>60000,
  setTimeout:()=>0,clearTimeout(){},
  uni:{switchTab:o=>route('switchTab',o),navigateTo:o=>route('navigateTo',o),redirectTo:o=>route('redirectTo',o),reLaunch:o=>route('reLaunch',o),showToast(){},setNavigationBarTitle(){},stopPullDownRefresh(){},getStorageSync(){},setStorageSync(){},removeStorageSync(){}},
  get:async(url,params)=>{
   calls.push({url,params:clone(params),token,shopId:shop.shopId})
   assert.equal(url,'/mini/order/list');const no=`${token}-${shop.shopId}-${++loadNo}`
   if(held){const pending=held;held=null;return pending}
   return {records:[{orderNo:no,status:1,originAmount:100,payAmount:100,payableAmount:100,paidAt:'2026-12-01T12:00:00+08:00',createdAt:'2026-12-01T12:00:00+08:00',items:[]}],total:1,page:params.page,pageSize:params.pageSize}
  }
 })
 vm.runInContext(strip(read('api/mini.js'))+';globalThis.api={orderList}',context)
 vm.runInContext(strip(read('common/service-status-page.js')).replace('export default','globalThis.serviceStatusPage='),context)
 vm.runInContext(strip(read('common/recommendation-selection.mjs')),context)
 function definition(name){const d=parse(read('pages/'+name+'.vue')).descriptor;vm.runInContext('{'+strip(d.script.content).replace('export default','globalThis.definition=')+'}',context);return {def:context.definition,d}}
 function mount(name){
  const url='/pages/'+name;if(instances.has(url))return instances.get(url)
  const {def,d}=definition(name),root={type:'root',children:[]}
  const miniTemplate=d.template.content.replace(/<!-- #ifdef H5 -->[\s\S]*?<!-- #endif -->/g,'')
  const component={...def,render:compileTemplate(miniTemplate),computed:{...def.computed,shopStore:()=>shop,memberStore:()=>member,cartStore:()=>({totalQty:0})}}
  const app=renderer.createApp(component),p=app.mount(root),item={p,def,root,app};instances.set(url,item);t.after(()=>app.unmount());return item
 }
 function hooks(item,name){for(const mixin of item.def.mixins||[])mixin[name]?.call(item.p);return item.def[name]?.call(item.p)}
 function show(item){return hooks(item,'onShow')};function hide(item){return hooks(item,'onHide')}
 return {context,config,calls,routes,shop,member,instances,mount,show,hide,ready:flush,
  current:()=>currentRoute,button:(item,label)=>nodes(item.root).find(n=>typeof n.props?.onClick==='function'&&text(n).includes(label)),
  async back(){const prev=instances.get(currentRoute);if(prev)hide(prev);currentRoute=stack.pop();const next=instances.get(currentRoute);if(next)show(next);await flush()},
  at(url){currentRoute=url},identity(){token='B';epoch++;identityListeners.forEach(fn=>fn())},
  hold(){let release;held=new Promise(r=>release=r);return value=>{held=null;release(value)}}
 }
}

test('AD022 q3 first entry chain: actual member entry opens declared order tab, fresh list, detail and return',async t=>{
 const h=harness(t)
 assert.deepEqual(config.tabBar.list.map(item=>[item.pagePath,item.text]),[['pages/menu/index','点餐'],['pages/order/list','订单'],['pages/member/index','我的']])
 assert.equal(config.pages[0].path,'pages/home/index')
 const member=h.mount('member/index');h.at('/pages/member/index');await h.ready()
 await h.button(member,'我的订单').props.onClick();await h.ready();assert.equal(h.current(),'/pages/order/list')
 const orders=h.instances.get('/pages/order/list');assert.equal(orders.p.list.length,1);const first=orders.p.list[0].orderNo
 const card=nodes(orders.root).find(n=>typeof n.props?.class==='string'&&n.props.class.split(' ').includes('order'))
 await card.props.onClick();assert.equal(h.current(),'/pages/order/index');await h.back();assert.equal(h.current(),'/pages/order/list');assert.notEqual(orders.p.list[0].orderNo,first)
 assert.equal(h.calls.filter(c=>c.url==='/mini/order/list').length,2)
})

for(const [label,target] of [['点餐','/pages/menu/index'],['订单','/pages/order/list'],['我的','/pages/member/index']])test(`AD022 actual home local navigation ${label} uses current registered tab`,async t=>{
 const h=harness(t),home=h.mount('home/index');await h.ready()
 const nav=nodes(home.root).find(n=>n.props?.class==='home-nav');assert.ok(nav)
 const button=nodes(nav).find(n=>n.type==='button'&&text(n)===label);assert.ok(button);await button.props.onClick();await h.ready()
 assert.equal(h.current(),target);assert.deepEqual(h.routes.at(-1),{method:'switchTab',url:target})
 if(label==='订单')assert.equal(h.instances.get(target).p.list.length,1)
})

test('AD022 menu shop title opens original home and home navigation returns to menu',async t=>{
 const h=harness(t),menu=h.mount('menu/index');h.at('/pages/menu/index');await h.ready()
 const header=nodes(menu.root).find(n=>n.props?.class==='shop-entry');assert.ok(text(header).includes('北门餐厅'))
 await header.props.onClick();assert.deepEqual(h.routes.at(-1),{method:'navigateTo',url:'/pages/home/index'})
 const home=h.mount('home/index');await h.ready();const nav=nodes(home.root).find(n=>n.props?.class==='home-nav')
 await nodes(nav).find(n=>n.type==='button'&&text(n)==='点餐').props.onClick();assert.equal(h.current(),'/pages/menu/index')
})

test('AD022 actual member entries retain normal pages for all asset kinds, coupons and agreements',async t=>{
 const h=harness(t),member=h.mount('member/index');h.at('/pages/member/index');await h.ready()
 for(const [label,url] of [['成长值明细','/pages/growth/index'],['积分明细','/pages/point/index'],['储值充值','/pages/stored/index'],['我的券包','/pages/coupon/index'],['隐私保护说明','/pages/agreement/index?type=privacy']]){
  const entry=nodes(member.root).find(n=>n.props?.class==='entry'&&text(n).includes(label));assert.ok(entry,label);await entry.props.onClick();assert.deepEqual(h.routes.at(-1),{method:'navigateTo',url})
 }
})

for(const entry of ['menu','payok','service','guest'])test(`AD022 ${entry} existing order entry opens order tab without mutation`,async t=>{
 const h=harness(t)
 if(entry==='menu'){
  h.shop.inSession=true;const page=h.mount('menu/index');h.at('/pages/menu/index');await h.ready();await h.button(page,'我的订单').props.onClick()
 }else if(entry==='payok'){
  const page=h.mount('payok/index');h.at('/pages/payok/index');await h.ready();await h.button(page,'查看我的订单').props.onClick()
 }else if(entry==='guest'){
  h.member.hasMemberIdentity=false;h.member.profile=null;const page=h.mount('member/index');h.at('/pages/member/index');await h.ready();await h.button(page,'我的订单').props.onClick()
 }else{
  const page=h.mount('home/index');h.at('/pages/home/index');await h.ready();const notice=nodes(page.root).find(n=>n.type==='service-notice');assert.ok(notice.props.onOrders);notice.props.onOrders()
 }
 await h.ready();assert.equal(h.current(),'/pages/order/list');assert.equal(h.routes.at(-1).method,'switchTab');assert.equal(h.calls.at(-1).url,'/mini/order/list')
})

test('AD022 blocked home fallback remains original ordinary landing page and menu fallback stays tab',async t=>{
 const h=harness(t),page=h.mount('blocked/index');h.at('/pages/blocked/index');await h.ready();await h.button(page,'返回首页').props.onClick();assert.deepEqual(h.routes.at(-1),{method:'reLaunch',url:'/pages/home/index'})
 page.p.kind='closed';await h.ready();await h.button(page,'先看看菜单').props.onClick();assert.deepEqual(h.routes.at(-1),{method:'switchTab',url:'/pages/menu/index'})
})

test('AD022 feature guard root fallback relaunches non-tab home; stacked pages still navigate back',()=>{
 const actions=[];let count=1
 const ctx=vm.createContext({...entryFixture(),getCurrentPages:()=>Array(count).fill({}),setTimeout:fn=>fn(),uni:{showToast(){},reLaunch:o=>actions.push(['reLaunch',o.url]),navigateBack:()=>actions.push(['navigateBack'])}})
 vm.runInContext(strip(read('config/features.js'))+';globalThis.guard=guard;globalThis.features=FEATURES',ctx);ctx.features.order=false
 assert.equal(ctx.guard('order'),true);assert.deepEqual(actions.pop(),['reLaunch','/pages/home/index']);count=2;ctx.guard('order');assert.deepEqual(actions.pop(),['navigateBack'])
})

test('AD022 order tab repeated visibility refreshes current filter and read-only detail back chain',async t=>{
 const h=harness(t),member=h.mount('member/index');h.at('/pages/member/index');await h.ready();await h.button(member,'我的订单').props.onClick();await h.ready()
 const page=h.instances.get('/pages/order/list'),pending=nodes(page.root).find(n=>n.props?.class==='tab'&&text(n)==='待支付');await pending.props.onClick();await h.ready();const first=page.p.list[0].orderNo
 h.context.uni.switchTab({url:'/pages/member/index'});assert.equal(page.p.list.length,0)
 h.context.uni.switchTab({url:'/pages/order/list'});await h.ready();assert.equal(page.p.cur,1);assert.notEqual(page.p.list[0].orderNo,first);assert.equal(h.calls.at(-1).params.statusGroup,'pending')
})

for(const change of ['identity','shop','hide'])test(`AD022 order tab ${change} rejects old response and next visible read uses current subject`,async t=>{
 const h=harness(t),member=h.mount('member/index');h.at('/pages/member/index');await h.ready();const release=h.hold();await h.button(member,'我的订单').props.onClick();await h.ready();const page=h.instances.get('/pages/order/list')
 if(change==='identity')h.identity();if(change==='shop'){h.shop.shopId='1002';h.shop.shopEpoch++}if(change==='hide')h.context.uni.switchTab({url:'/pages/member/index'})
 await h.ready();release({records:[{orderNo:'OLD',status:1,originAmount:100,payAmount:100,paidAt:'2026-12-01T12:00:00+08:00',createdAt:'2026-12-01T12:00:00+08:00',items:[]}],total:1,page:1,pageSize:20});await h.ready()
 if(change==='hide')assert.equal(page.p.list.length,0)
 else assert.ok(!page.p.list.some(row=>row.orderNo==='OLD'))
 h.context.uni.switchTab({url:'/pages/member/index'});h.context.uni.switchTab({url:'/pages/order/list'});await h.ready()
 assert.ok(!page.p.list.some(row=>row.orderNo==='OLD'));assert.equal(h.calls.at(-1).token,change==='identity'?'B':'A');assert.equal(h.calls.at(-1).shopId,change==='shop'?'1002':'1001')
})

test('AD022 order icon is registered as distinct PNG and home local bar shares the same three targets',()=>{
 const order=config.tabBar.list.find(item=>item.text==='订单');assert.equal(order.pagePath,'pages/order/list')
 for(const name of [order.iconPath,order.selectedIconPath]){const bytes=fs.readFileSync(path.join(sourceRoot,name));assert.equal(bytes.readUInt32BE(16),81);assert.equal(bytes.readUInt32BE(20),81);assert.notDeepEqual(bytes,fs.readFileSync(path.join(sourceRoot,'static/tabbar/menu.png')))}
})
