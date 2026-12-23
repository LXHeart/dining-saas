import { entryFixture } from './support/unified-entry.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import vm from 'node:vm'
import * as Vue from 'vue'
import { createPinia, defineStore } from 'pinia'
import { parse } from '@vue/compiler-sfc'
import { compile } from '@vue/compiler-dom'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from '../src/common/shop-sales.mjs'
const sourceRoot = process.env.AD009_SOURCE_ROOT || fileURLToPath(new URL('../src/', import.meta.url))
const read = name => fs.readFileSync(path.join(sourceRoot, name), 'utf8')
const strip = text => text.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const copy = value => JSON.parse(JSON.stringify(value))
const flush = () => new Promise(resolve => setImmediate(resolve))
const blockPath = '/mini/home/block/9/items'
const dish = (name = '已读菌菇汤') => ({itemId:'I18',refType:1,refId:'18',dish:{type:1,name,imageUrl:'https://img.example/18.jpg',price:1800,soldOut:false}})
const shopView = id => ({ shopId:id,lifecycle:'OPENED',businessStatus:1,canAcceptNewOrder:true,statusReason:null,isOpenNow:true,
  tradingContractVersion:1,calendarVersion:'1',calendarStatus:'ACTIVE',scheduleState:'OPEN',scheduleDate:'2026-12-01',businessDate:null,
  businessDayStatus:'UNCONFIGURED',zone:'Asia/Shanghai',evaluatedAt:1796054400000,nextBoundaryAt:1796061600000 })
function harness({ token = 'A', defaultShopId = '1001', binding = null } = {}) {
  const pinia=createPinia(),storage=new Map(binding ? [['shop.tableBinding', binding]] : []),requests=[],navigation=[],toasts=[]
  let pullDone
  const routes={
    '/mini/auth/me': () => { if (storage.get('dining_token') === 'expired') throw { code: 2001, msg: '未登录或登录已失效' }; return { identityType: 'GUEST', customerId: 'guest' } },
    '/mini/auth/login': { token: 'renewed',shopId:defaultShopId,merchantId:'1' },
    '/mini/home/design':{design:null,products:{},invalidRefs:[]},
    '/mini/home/blocks':[{blockId:'9',type:3,title:'今日推荐'}], [blockPath]:[dish()],
    '/mini/shop/1001/menu':{categories:[{categoryId:'C',name:'热菜'}],dishes:[{dishId:'18',categoryId:'C',name:'已读菌菇汤',price:1800}]},
    '/mini/shop/1001':shopView('1001'),'/mini/shop/1002':shopView('1002'),
    '/mini/shop/1002/menu':{categories:[],dishes:[]},
    '/mini/service/status':{canCreateOrder:true,canViewOwnOrders:true,aftercareAvailable:true}
  }
  const ctx=vm.createContext({...entryFixture(),Date,Promise,DEFAULT_SHOP_ID:defaultShopId,shopSales,shopSalesMessage,shopSalesRefreshDelay,BASE_URL:'https://fixture.invalid',APP_ID:'A',TIMEOUT:100,USE_MOCK:false,
    setTimeout:()=>0,clearTimeout(){},mapStores:()=>({}),ServiceNotice:{},DishThumb:{},CartBar:{},fmtFen:value=>(value/100).toFixed(2),
    defineStore:(name,definition)=>{const use=defineStore(name,definition);return ()=>use(pinia)},useMemberStore:()=>({}),useCartStore:()=>({detachSubject(){}}),
    uni:{getStorageSync:key=>storage.get(key),setStorageSync:(key,value)=>storage.set(key,value),removeStorageSync:key=>storage.delete(key),
      login: ({success}) => queueMicrotask(() => success({code:'controlled-code'})),
      setNavigationBarTitle(){},stopPullDownRefresh(){pullDone?.()},showToast:value=>toasts.push(value.title),switchTab:value=>navigation.push(value.url),navigateTo:value=>navigation.push(value.url),
      request:options=>{
        const route=new URL(options.url).pathname;requests.push({route,body:copy(options.data),authorization:options.header.Authorization})
        assert.ok(Object.hasOwn(routes,route),'unexpected transport '+route)
        Promise.resolve().then(()=>typeof routes[route]==='function'?routes[route]():routes[route]).then(
          value=>options.success({data:{code:0,data:copy(value)}}),
          error=>error?.code>0?options.success({data:{code:error.code,msg:error.msg}}):options.fail(error))
      }}
  })
  vm.runInContext(strip(read('api/http.js'))+';globalThis.http={setToken}',ctx);ctx.http.setToken(token)
  vm.runInContext('{'+strip(read('api/mini.js'))+';globalThis.api={getShop,getShopDesign,getHomeBlocks,getHomeBlockItems,getMenu,getServiceStatus,getCustomerIdentity,login}}',ctx)
  Object.assign(ctx,{getShop:ctx.api.getShop,getServiceStatus:ctx.api.getServiceStatus})
  vm.runInContext(strip(read('common/recommendation-selection.mjs')),ctx)
  vm.runInContext('{'+strip(read('store/shop.js'))+';globalThis.useShopStore=useShopStore}',ctx)
  vm.runInContext(strip(read('common/service-status-page.js')).replace('export default','globalThis.serviceStatusPage='),ctx)
  const store=ctx.useShopStore(),descriptor=parse(read('pages/home/index.vue')).descriptor
  vm.runInContext('{'+strip(descriptor.script.content).replace('export default','globalThis.definition=')+'}',ctx)
  const definition=ctx.definition,mixin=ctx.serviceStatusPage
  const page=Vue.reactive({...mixin.data(),...definition.data(),shopStore:store,memberStore:{profile:null,load:async()=>{}}})
  for(const [key,fn] of Object.entries({...mixin.methods,...definition.methods}))page[key]=fn.bind(page)
  for(const [key,fn] of Object.entries({...mixin.computed,...definition.computed}))Object.defineProperty(page,key,{get:fn.bind(page)})
  const render=new Function('Vue',compile(descriptor.template.content,{mode:'function',prefixIdentifiers:true,isCustomElement:()=>true}).code)(Vue)
  function hold(route=blockPath){let release,reject,arrived;const response=new Promise((resolve,fail)=>{release=resolve;reject=fail});const received=new Promise(resolve=>arrived=resolve);routes[route]=()=>{arrived();return response};return {release,reject,received}}
  return {store,page,routes,requests,navigation,toasts,storage,render:()=>render(page,[]),hold,
    enter: () => page.resumeHome(),
    onShow: () => { mixin.onShow.call(page); return definition.onShow.call(page) },
    async seed(){await page.resumeHome();await store.pending;await flush();assert.equal(store.loaded,true)},
    async pull(expireCache=true){if(expireCache)store.loadedAt=0;await new Promise(resolve=>{pullDone=resolve;definition.onPullDownRefresh.call(page)})},
    fail(code=5000){routes[blockPath]=()=>{throw {code,msg:code===3000?'内容已下架':'M08暂时读取失败'}}},
    identity(){ctx.http.setToken('B')},hide(){mixin.onHide.call(page)},show(){page.serviceVisible=true},
    count(route=blockPath){return requests.filter(call=>call.route===route).length}
  }
}
function nodes(node){return node&&typeof node==='object'?[node,...(Array.isArray(node.children)?node.children.flatMap(nodes):[])]:[]}
const button=(h,text)=>nodes(h.render()).find(node=>node.type==='button'&&node.children===text)
const texts=h=>nodes(h.render()).filter(node=>typeof node.children==='string').map(node=>node.children).join('\n')
const cards=h=>nodes(h.render()).filter(node=>typeof node.props?.class==='string'&&node.props.class.split(' ').includes('dish-row'))

test('home validates expired cached identity, relogs once and loads without another pull', async () => {
  const h=harness({token:'expired'}), entry=h.enter(); h.onShow(); await entry
  assert.equal(h.count('/mini/auth/login'),1)
  assert.equal(h.store.loaded,true)
  assert.equal(h.page.homeLoadError,'')
  assert.equal(h.storage.get('dining_token'),'renewed')
  assert.ok(h.requests.filter(r=>r.route.startsWith('/mini/shop/')).every(r=>r.authorization==='Bearer renewed'))
  assert.equal(h.page.serviceView.canCreateOrder,true)
})

test('home reuses valid identity and does not replace it with a stub login', async () => {
  const h=harness(); await h.enter()
  assert.equal(h.count('/mini/auth/me'),1)
  assert.equal(h.count('/mini/auth/login'),0)
  assert.equal(h.storage.get('dining_token'),'A')
  assert.equal(h.store.loaded,true)
})

test('home login is shared by concurrent entry attempts', async () => {
  const h=harness({token:''}); const a=h.page.ensureLogin(), b=h.page.ensureLogin()
  assert.equal(a,b); assert.equal(await a,true)
  assert.equal(h.count('/mini/auth/login'),1)
})

for(const code of [-1,2003,5000])test('home identity failure '+code+' preserves token and offers a working retry',async()=>{
  const h=harness(), valid=h.routes['/mini/auth/me']
  h.routes['/mini/auth/me']=()=>{throw {code,msg:'temporary failure'}}
  await h.enter()
  assert.equal(h.count('/mini/auth/login'),0)
  assert.equal(h.count('/mini/shop/1001'),0)
  assert.equal(h.storage.get('dining_token'),'A')
  const retry=button(h,'重新加载首页');assert.ok(retry)
  h.routes['/mini/auth/me']=valid; await retry.props.onClick()
  assert.equal(h.store.loaded,true);assert.equal(h.page.homeLoadError,'')
})

test('failed relogin stops business reads and remains retryable',async()=>{
  const h=harness({token:'expired'})
  h.routes['/mini/auth/login']=()=>{throw {code:2001,msg:'login failed'}}
  await h.enter()
  assert.equal(h.count('/mini/auth/login'),1);assert.equal(h.count('/mini/shop/1001'),0)
  assert.ok(button(h,'重新加载首页'))
  h.routes['/mini/auth/login']={token:'renewed',shopId:'1001',merchantId:'1'}
  await button(h,'重新加载首页').props.onClick();assert.equal(h.store.loaded,true)
})

test('identity changed during validation never relogs or loads for the old entry',async()=>{
  const h=harness(), pending=h.hold('/mini/auth/me'), entry=h.enter()
  await pending.received;h.identity();pending.reject({code:2001,msg:'expired'});await entry
  assert.equal(h.count('/mini/auth/login'),0);assert.equal(h.count('/mini/shop/1001'),0)
  assert.equal(h.storage.get('dining_token'),'B')
})

test('hidden page discards a late login without replacing cached identity',async()=>{
  const h=harness({token:''}), pending=h.hold('/mini/auth/login'), entry=h.enter()
  await pending.received;h.hide();pending.release({token:'late'});await entry
  assert.equal(h.storage.get('dining_token'),undefined)
  assert.equal(h.count('/mini/shop/1001'),0)
})

test('verified current shop retains full Long ID and current-entry binding takes priority',async()=>{
  const id='990200000000000301',h=harness({defaultShopId:id})
  h.routes['/mini/shop/'+id]=shopView(id)
  h.routes['/mini/shop/'+id+'/menu']={categories:[],dishes:[]}
  await h.enter();assert.equal(h.store.shopId,id);assert.equal(h.store.loaded,true)
  assert.equal(h.count('/mini/shop/1001'),0)
  const bound=harness({defaultShopId:id,binding:{shopId:'1002',sessionNo:'existing-session',tableNo:'A02',ts:Date.now()}})
  assert.equal(bound.store.shopId,'1002');assert.equal(bound.store.sessionNo,'existing-session')
})

test('nonexistent shop exits skeleton and page retry recovers after a successful response',async()=>{
  const h=harness(), valid=h.routes['/mini/shop/1001']
  h.routes['/mini/shop/1001']=()=>{throw {code:3000,msg:'门店不存在或已停用'}}
  await h.enter();assert.equal(h.store.loaded,false);assert.match(texts(h),/门店不存在/)
  h.routes['/mini/shop/1001']=valid
  await button(h,'重新加载首页').props.onClick();assert.equal(h.store.loaded,true)
})

for(const failure of [-1,5000,5001,'malformed'])test('AD009 success then only M08 '+failure+' keeps visible previous content and actual retry restores current items',async()=>{
  const h=harness();await h.seed();assert.ok(texts(h).includes('已读菌菇汤'))
  if(failure==='malformed')h.routes[blockPath]={};else h.fail(failure)
  await h.pull()
  assert.equal(h.store.blocks[0].itemsStatus,'ERROR')
  assert.equal(h.store.blocks[0].items.length,1,'same-context previous successful items survive M08 failure')
  assert.equal(h.store.blocks[0].items[0].dishId,'18');assert.ok(texts(h).includes('已读菌菇汤'))
  assert.ok(texts(h).includes('上次读取'));assert.ok(texts(h).includes('当前不可选择'))
  const staleCard=cards(h)[0];assert.ok(staleCard)
  await staleCard.props.onClick();assert.equal(h.navigation.length,0)
  const retry=button(h,'重新读取推荐');assert.ok(retry)
  const before=h.count(),menuBefore=h.count('/mini/shop/1001/menu')
  h.routes[blockPath]=[dish('刚更新菌菇汤')];await retry.props.onClick()
  assert.equal(h.count(),before+1);assert.equal(h.count('/mini/shop/1001/menu'),menuBefore,'single-block retry does not read unrelated menu')
  assert.equal(h.store.blocks[0].itemsStatus,'SUCCESS');assert.ok(!texts(h).includes('上次读取'))
  assert.ok(texts(h).includes('刚更新菌菇汤'));assert.ok(!texts(h).includes('已读菌菇汤'))
  await cards(h)[0].props.onClick();assert.deepEqual(h.navigation,['/pages/menu/index'])
})
test('AD009 actual pull-to-refresh re-reads even a fresh cache and never calls mutation APIs',async()=>{
  const h=harness();await h.seed();h.fail();await h.pull(false)
  assert.equal(h.count(),2);assert.equal(h.store.blocks[0].itemsStatus,'ERROR');assert.equal(h.store.blocks[0].items.length,1)
  assert.ok(h.requests.every(call=>!call.route.includes('/create')&&!call.route.includes('/pay')))
})
for(const via of ['retry','refresh'])test('AD009 successful empty '+via+' clears old items and later failure cannot resurrect them',async()=>{
  const h=harness();await h.seed();h.fail();await h.pull()
  h.routes[blockPath]=[]
  if(via==='retry')await button(h,'重新读取推荐').props.onClick();else await h.pull()
  assert.equal(h.store.blocks[0].itemsStatus,'SUCCESS');assert.equal(h.store.blocks[0].items.length,0)
  assert.ok(texts(h).includes('暂无推荐'));assert.ok(button(h,'查看完整菜单'))
  h.fail();await h.pull();assert.equal(h.store.blocks[0].items.length,0);assert.ok(!texts(h).includes('已读菌菇汤'))
})
for(const via of ['retry','refresh'])test('AD009 explicit offline/expired M08 '+via+' clears previous content and does not resurrect on later network failure',async()=>{
  const h=harness();await h.seed();h.fail();await h.pull();h.fail(3000)
  if(via==='retry')await button(h,'重新读取推荐').props.onClick();else await h.pull()
  assert.equal(h.store.blocks[0].items.length,0);assert.ok(texts(h).includes('内容已下架'))
  h.fail();await h.pull();assert.equal(h.store.blocks[0].items.length,0);assert.ok(!texts(h).includes('已读菌菇汤'))
})
test('AD009 authoritative M07 omission removes expired block; reappearance with failed M08 cannot revive discarded cache',async()=>{
  const h=harness();await h.seed();h.routes['/mini/home/blocks']=[];await h.pull();assert.equal(h.store.blocks.length,0)
  h.routes['/mini/home/blocks']=[{blockId:'9',type:3,title:'新时窗推荐'}];h.fail();await h.pull()
  assert.equal(h.store.blocks[0].items.length,0);assert.ok(!texts(h).includes('已读菌菇汤'))
})
for(const change of ['identity','shop','shop-A-B-A','hide'])test('AD009 failed or late retry cannot restore old items across '+change,async()=>{
  const h=harness();await h.seed();h.fail();await h.pull();const held=h.hold()
  const retry=button(h,'重新读取推荐').props.onClick();await held.received
  if(change==='identity')h.identity()
  else if(change==='shop'||change==='shop-A-B-A'){h.store.switchShop('1002');if(change==='shop-A-B-A')h.store.switchShop('1001')}
  else h.hide()
  held.release([dish('迟到旧菜')]);await retry;assert.ok(!texts(h).includes('迟到旧菜'))
  if(change!=='hide'){assert.equal(h.store.blocks.length,0);h.fail();await h.store.load(true);assert.equal(h.store.blocks[0].items.length,0)}
  else {assert.equal(h.store.blocks[0].itemsStatus,'ERROR');h.show();assert.ok(texts(h).includes('上次读取'))}
})
test('AD009 duplicate retry is single-flight and older block success cannot overwrite a newer authoritative empty result',async()=>{
  const h=harness();await h.seed();h.fail();await h.pull();const held=h.hold(),before=h.count()
  const click=button(h,'重新读取推荐').props.onClick;const a=click(),b=click();await held.received;assert.equal(h.count(),before+1)
  h.routes[blockPath]=[];await h.store.load(true);held.release([dish('迟到旧菜')]);await Promise.all([a,b])
  assert.equal(h.store.blocks[0].items.length,0);assert.equal(h.store.blocks[0].itemsStatus,'SUCCESS');assert.ok(!texts(h).includes('迟到旧菜'))
})
test('AD009 a healthy second block stays current while only failing block retains old values',async()=>{
  const h=harness();h.routes['/mini/home/blocks'].push({blockId:'10',type:3,title:'另一推荐'});h.routes['/mini/home/block/10/items']=[dish('原第二块')]
  await h.seed();h.fail();h.routes['/mini/home/block/10/items']=[dish('当前第二块')];await h.pull()
  assert.equal(h.store.blocks[0].itemsStatus,'ERROR');assert.equal(h.store.blocks[1].itemsStatus,'SUCCESS')
  assert.ok(texts(h).includes('已读菌菇汤'));assert.ok(texts(h).includes('当前第二块'));assert.ok(!texts(h).includes('原第二块'))
})

test('AD009 a changed block type cannot inherit old dish items on failed M08',async()=>{
  const h=harness();await h.seed();h.routes['/mini/home/blocks'][0].type=4;h.fail();await h.pull()
  assert.equal(h.store.blocks[0].items.length,0);assert.ok(!texts(h).includes('已读菌菇汤'))
})
for(const [type,name] of [[1,'BANNER'],[2,'COMBO'],[4,'COUPON']])test('AD009 shared '+name+' template preserves its normal display and labels failed previous display without action',async()=>{
  const h=harness();h.routes['/mini/home/blocks'][0].type=type
  if(type===4)h.routes[blockPath]=[{itemId:'C',refType:3,refId:'77',coupon:{name:'热汤代金券',type:2,faceValue:100}}]
  await h.seed();const content=type===4?'减 ¥1':'已读菌菇汤';assert.ok(texts(h).includes(content))
  h.fail();await h.pull();assert.ok(texts(h).includes(content));assert.ok(texts(h).includes('上次读取'))
  if(type===4){const entry=nodes(h.render()).find(n=>n.props?.class==='entry-card');await entry.props.onClick();assert.equal(h.navigation.length,0)}
  if(type===2){const entry=nodes(h.render()).find(n=>n.props?.class==='combo-card');await entry.props.onClick();assert.equal(h.navigation.length,0);assert.ok(h.toasts.includes('推荐内容待刷新，请重新读取后选择'))}
  if(type===4){h.routes[blockPath]=[{itemId:'C',refType:3,refId:'77',coupon:{name:'新代金券',type:2,faceValue:200}}];await button(h,'重新读取推荐').props.onClick();const entry=nodes(h.render()).find(n=>n.props?.class==='entry-card');await entry.props.onClick();assert.deepEqual(h.navigation,['/pages/coupon/index'])}
})

for(const expires of [false,true])test('AD009 shared combo checks its current block after service eligibility await: '+expires,async()=>{
  const h=harness();h.routes['/mini/home/blocks'][0].type=2;await h.seed();await h.page.refreshBusiness()
  let release,arrived;const ready=new Promise(resolve=>arrived=resolve)
  h.page.requireNewOrderService=async()=>{arrived();await new Promise(resolve=>release=resolve);return true}
  const entry=nodes(h.render()).find(n=>typeof n.props?.class==='string'&&n.props.class.split(' ').includes('combo-card'))
  const click=entry.props.onClick();await ready
  if(expires){h.routes['/mini/home/blocks']=[];await h.pull()}
  release();await click;assert.deepEqual(h.navigation,expires?[]:['/pages/menu/index'])
})
