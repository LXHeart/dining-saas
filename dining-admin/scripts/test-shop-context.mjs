import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import { refundState } from '../src/utils/refundState.js'
import { readPage, collectPages } from '../src/utils/pagination.js'
import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
import { webcrypto } from 'node:crypto'
import { ref, reactive, computed, watch, compile, createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'

const read = path => fs.readFileSync(new URL(path, import.meta.url), 'utf8')
const strip = source => source.replace(/^import[\s\S]*?from ['"][^'"]+['"]\s*$/gm, '').replaceAll('import.meta.env', '({VITE_USE_MOCK:"false",VITE_API_BASE:""})')
  .replace(/\bexport (?=(const|function|class)\b)/g, '').replace(/^export default api\s*$/gm, '')
const apiSource = strip(read('../src/api/index.js')) + '\nglobalThis.sut={api,setToken,getToken,captureContext,isCurrentContext,captureIdentity,isCurrentIdentity,configureShopContext};'
function memory() { const data = new Map(); return { data, get length() { return data.size }, key: i => [...data.keys()][i] ?? null,
  getItem: k => data.get(k) ?? null, setItem: (k,v) => data.set(k,String(v)), removeItem: k => data.delete(k) } }
function harness() {
  const calls = [], localStorage = memory(), sessionStorage = memory(), unmount = [], navigation = [], mounted = []
  const context = { ref, reactive, computed, watch, console, URLSearchParams, AbortController, crypto:webcrypto, TextEncoder,
    setTimeout: () => 1, clearTimeout() {}, localStorage, sessionStorage, onBeforeUnmount: f => unmount.push(f), onMounted: f => mounted.push(f),
    defineStore: (name, setup) => { let singleton; return () => singleton ||= reactive(setup()) },
    window: { location: { pathname: '/dashboard', href:'', assign: path => navigation.push(path) }, confirm: () => true },
    mock: { refundChannels:[], refundReasons:[] },
    fetch: (url, options) => new Promise((resolve,reject) => calls.push({url,options,reject,
      reply: (data,code=0,status=200) => resolve({status,json:async()=>({code,msg:'refused',data})}) })),
  }
  Object.assign(context, { readPage, collectPages, refundState }); vm.createContext(Object.assign(context, { createCouponApi, createCouponTransport }))
  vm.runInContext(strip(read('../src/utils/fundsOperation.js')),context)
  vm.runInContext(apiSource,context)
  vm.runInContext(strip(read('../src/stores/shopContext.js')),context)
  const shops=vm.runInContext('useShopContextStore()',context)
  context.sut.setToken('A')
  return { ...context.sut, context, shops, calls, localStorage, sessionStorage, unmount, mounted, navigation }
}
const account=(id='101',mode='ALL',version=1)=>({merchantId:'10',userId:id,displayName:'测试员工',merchantName:'测试商户',permissions:['overview:view'],shopScope:{mode,shopIds:mode==='SET'?['90071992547409931','90071992547409932']:[],authorizationVersion:version}})
const options=[{id:'90071992547409931',name:'甲店'},{id:'90071992547409932',name:'乙店'}]
const tick=async()=>{for(let i=0;i<20;i++) await Promise.resolve()}
async function ready(h, data=account()) { const pending=h.shops.initialize(data);h.calls.at(-1).reply(options);await pending }
const select=(h,index=0)=>h.shops.choose({mode:'SHOP',shopId:options[index].id})
const cards=amount=>({cards:{payAmount:amount,orderCount:1,newMemberCount:null},trend:[],top5Dishes:[]})
let count=0
async function test(name,fn){await fn();count++;console.log(`PASS ${name}`)}
await test('no implicit first shop; exact string ID and explicit aggregate',async()=>{
 const h=harness();await ready(h);assert.equal(h.shops.selection.mode,'UNSELECTED')
 await assert.rejects(h.api.table.list(),e=>e.code===4090);assert.equal(h.calls.length,1)
 select(h);const p=h.api.table.list();assert.equal(new URL(h.calls.at(-1).url,'http://local').searchParams.get('shopId'),options[0].id)
 h.calls.at(-1).reply({areas:[]});await p
 h.shops.choose({mode:'ALL_AUTHORIZED'});await assert.rejects(h.api.table.list(),e=>e.code===4090)
 const summary=h.api.dashboard.overview();assert.equal(new URL(h.calls.at(-1).url,'http://local').searchParams.has('shopId'),false);h.calls.at(-1).reply(cards(32000));assert.equal((await summary).revenue,320)
})
await test('options ERROR cannot downgrade to all tables; retry does not choose first',async()=>{
 const h=harness(),p=h.shops.initialize(account());h.calls[0].reject(new Error('offline'));await p
 assert.equal(h.shops.optionsState,'ERROR');await assert.rejects(h.api.table.list());assert.equal(h.calls.length,1)
 const retry=h.shops.loadOptions();h.calls[1].reply(options);await retry;assert.equal(h.shops.selection.mode,'UNSELECTED')
})
await test('NONE excludes aggregate even if options reply is nonempty',async()=>{
 const h=harness();await ready(h,account('101','NONE'));assert.equal(h.shops.optionsState,'EMPTY');assert.equal(h.shops.choose({mode:'ALL_AUTHORIZED'}),false)
 await assert.rejects(h.api.dashboard.overview());assert.equal(h.calls.length,1)
})
await test('lost selected shop clears selection, including persisted preference',async()=>{
 const h=harness();await ready(h);select(h);const p=h.shops.initialize(account('101','SET',2));h.calls.at(-1).reply([options[1]]);await p
 assert.equal(h.shops.selection.mode,'UNSELECTED');assert.equal(h.sessionStorage.getItem('shop-selection:v1:10:101'),null)
})
await test('fresh options validate stored preference; different actor never inherits it',async()=>{
 const h=harness();await ready(h);select(h,1);h.setToken('A-new');await ready(h);assert.equal(h.shops.selection.shopId,options[1].id)
 h.setToken('B');await ready(h,account('102'));assert.equal(h.shops.selection.mode,'UNSELECTED')
})
for(const result of ['success','business','network']) await test(`late old shop ${result} is stale and cannot evict replacement cache`,async()=>{
 const h=harness();await ready(h);select(h);const old=h.api.dashboard.overview();const rejected=assert.rejects(old,e=>e.code===4090 || e.code===2001)
 select(h,1);const fresh=h.api.dashboard.overview();h.calls[2].reply(cards(23000));assert.equal((await fresh).revenue,230)
 if(result==='success')h.calls[1].reply(cards(9000));else if(result==='business')h.calls[1].reply(null,2003);else h.calls[1].reject(new Error('offline'))
 await rejected;assert.equal((await h.api.dashboard.overview()).revenue,230);assert.equal(h.calls.length,3)
})
await test('same identity shop switch keeps real401 logout, old identity401 cannot logout replacement',async()=>{
 for(const replacement of ['shop','new-token','same-token']){
  const h=harness();await ready(h);select(h);const p=h.api.dashboard.overview();const caught=assert.rejects(p)
  if(replacement==='shop')select(h,1);else h.setToken(replacement==='new-token'?'B':'A')
  h.calls[1].reply(null,2001,401);await caught
  assert.equal(h.getToken(),replacement==='shop'?'':replacement==='new-token'?'B':'A');assert.equal(h.context.window.location.href,replacement==='shop'?'/login':'')
 }
})
await test('old options cannot overwrite new account options or report failure',async()=>{
 const h=harness();const a=h.shops.initialize(account());h.setToken('B');const b=h.shops.initialize(account('102'))
 h.calls[1].reply([options[1]]);await b;h.calls[0].reply([options[0]]);await a
 assert.equal(h.shops.actorId,'102');assert.deepEqual(Array.from(h.shops.options,x=>x.id),[options[1].id])
})
await test('category and dish query use identical explicit shop; daily settle uses same choice',async()=>{
 const h=harness();await ready(h);select(h,1);const dishes=h.api.dish.list()
 assert.equal(h.calls.length,3);for(const call of h.calls.slice(1))assert.equal(new URL(call.url,'http://local').searchParams.get('shopId'),options[1].id)
 h.calls[1].reply([{id:'1',name:'乙分类'}]);h.calls[2].reply({records:[{id:'2',categoryId:'1',name:'乙菜',price:100}],total:1,page:1,pageSize:100});assert.equal((await dishes)[0].category,'乙分类')
 const daily=h.api.table.settlement();assert.equal(new URL(h.calls[3].url,'http://local').searchParams.get('shopId'),options[1].id);h.calls[3].reply({netAmount:23000});assert.equal((await daily).totals.net,230)
})
await test('tenant endpoints never receive selected shop injection and old handover is blocked',async()=>{
 const h=harness();await ready(h);select(h);const audit=h.api.account.logs();assert.ok(!h.calls.at(-1).url.includes('shopId'));h.calls.at(-1).reply({records:[],total:0});await audit
 const before=h.calls.length;await assert.rejects(h.api.settlement.submit({idemKey:'original-key'}));assert.equal(h.calls.length,before)
})
await test('legacy funding context uses actual table membership; preserves original body/key',async()=>{
 const h=harness();await ready(h);select(h);const old={version:3,kind:'checkout',key:'original-key',tableId:'88',remainingOrderNos:['O1'],remainingAssets:[],completed:[],current:{idemKey:'original-key-O1',body:{orderNo:'O1',payments:[{channel:5,amount:1000}]}}}
 const original=JSON.stringify(old);const p=h.api.context.bindOperation(old,'88');h.calls.at(-1).reply({areas:[{tables:[{tableId:'88'}]}]});const bound=await p
 assert.equal(JSON.stringify(old),original);assert.equal(bound.context.originalShopId,options[0].id);assert.equal(JSON.stringify(bound.current),JSON.stringify(old.current))
 select(h,1);await assert.rejects(h.api.table.checkout(bound),e=>e.code===4090)
 const fail=h.api.context.bindOperation(old,'88');h.calls.at(-1).reply({areas:[{tables:[{tableId:'99'}]}]});await assert.rejects(fail,e=>e.code===2003)
})
await test('funds metadata migration archives original raw; wrong-table records never disappear',async()=>{
 const h=harness(),old={version:3,kind:'refund',key:'k-old',tableId:'88',requests:[{idemKey:'exact-key',body:{orderNo:'O1',reason:'原原因'}}],index:0,completed:[]}
 h.sessionStorage.setItem('refund-key',JSON.stringify(old));h.context.operation=old
 vm.runInContext("saveOperation('refund-key', {...operation,context:{version:1}})",h.context)
 assert.equal(h.sessionStorage.getItem('refund-key:preserved:k-old'),JSON.stringify(old))
 assert.throws(()=>vm.runInContext("readOperation('refund-key','refund','99')",h.context));assert.ok(h.sessionStorage.getItem('refund-key'))
})
await test('cancelled dirty switch retains original selection',async()=>{
 const h=harness();await ready(h);select(h);const off=h.shops.registerSwitchGuard(()=>false);assert.equal(await h.shops.requestSelection({mode:'SHOP',shopId:options[1].id}),false);assert.equal(h.shops.selection.shopId,options[0].id)
 off();assert.equal(await h.shops.requestSelection({mode:'SHOP',shopId:options[1].id}),true)
})
await test('permission restore belongs to identity, including reused token and retry after failed me',async()=>{
 for(const replacement of ['B','A']) {
  const h=harness()
  Object.assign(h.context,{ROLE_PERMISSIONS:{},HOME_BY_ROLE:{},HOME_PREFERENCE:[],NO_ACCESS_PATH:'/no-access',ROLE_LABEL:{super:'管理员'},pickMore:()=>[],pickTabs:()=>[],visibleGroups:()=>[],visibleNav:()=>[],mockShop:{name:'演示'}})
  vm.runInContext(strip(read('../src/stores/permission.js')),h.context)
  const perm=vm.runInContext('usePermissionStore()',h.context)
  const first=perm.ensureRestored();const rejected=assert.rejects(first)
  h.setToken(replacement);const second=perm.ensureRestored();h.calls[1].reply(account('102'));await tick();h.calls[2].reply([options[1]]);await second
  h.calls[0].reply(account('101'));await rejected
  assert.equal(String(perm.user.id),'102');assert.equal(h.shops.actorId,'102');assert.equal(h.getToken(),replacement)
  h.setToken('C');const fail=perm.ensureRestored();h.calls.at(-1).reject(new Error('offline'));await assert.rejects(fail)
  const retry=perm.ensureRestored();h.calls.at(-1).reply(account('103'));await tick();h.calls.at(-1).reply(options);await retry
  assert.equal(String(perm.user.id),'103')
 }
})
function pageHarness(h, name, exports, route={params:{id:'88'},query:{},path:'/table/88/refund'}) {
 Object.assign(h.context,{
  useRoute:()=>route,useRouter:()=>({replace:value=>{h.navigation.push(value);return Promise.resolve()},push:value=>h.navigation.push(value)}),
  usePermissionStore:()=>({user:{id:'101',merchantId:'10'},can:()=>true}),useToastStore:()=>({error:value=>h.navigation.push({toast:value}),success:value=>h.navigation.push({toast:value})}),
  PERM:{CHECKOUT:'order:settle',REFUND:'order:refund',PRICE_EDIT:'dish:price:edit'},onBeforeRouteLeave(){},money:v=>String(v),
 })
 vm.runInContext(strip(read('../src/composables/useContextLifetime.js')),h.context)
 vm.runInContext(strip(read('../src/composables/useCandidateLoad.js')),h.context)
 const source=strip(read(`../src/pages/table/${name}.vue`).match(/<script setup>([\s\S]*?)<\/script>/)[1])
 vm.runInContext(`{ ${source}\nglobalThis.page={${exports}}; }`,h.context)
 return h.context.page
}
await test('refund deep link cannot overwrite an unknown prepare or cash-delivered plan',async()=>{
 for(const knownPlan of [null,{refundNo:'R-old',executionPhase:'HANDOVER_PENDING',tableId:'88'}]) {
  const h=harness();await ready(h);select(h)
  const old={version:3,kind:'refund',key:'old',tableId:'88',requests:[{idemKey:'exact-old',body:{orderNo:'O1',reason:'原原因'}}],index:0,completed:[],plan:knownPlan,cashConfirmed:!!knownPlan}
  const raw=JSON.stringify(old);h.sessionStorage.setItem('refund:10:101:88',raw)
  h.api.refund.plans=async()=>({records:[],total:0})
  const page=pageHarness(h,'RefundPage','operation,recoveryError',{params:{id:'88'},query:{refundNo:'R-other'}})
  await h.mounted[0]()
  assert.match(page.recoveryError.value,/另一笔待核对/);assert.equal(h.sessionStorage.getItem('refund:10:101:88'),raw);assert.equal(h.calls.length,1)
 }
})
await test('late refund query after unmount cannot rewrite route or original storage',async()=>{
 const h=harness();await ready(h);select(h);let resolve
 h.api.refund.query=()=>new Promise(done=>resolve=done)
 const page=pageHarness(h,'RefundPage','operation,queryPlan,failReason')
 const old={version:3,kind:'refund',key:'old',tableId:'88',requests:[],index:0,completed:[],plan:{refundNo:'R-old',tableId:'88'}}
 page.operation.value=old;h.sessionStorage.setItem('refund:10:101:88',JSON.stringify(old))
 const raw=h.sessionStorage.getItem('refund:10:101:88'),pending=page.queryPlan();h.unmount.forEach(fn=>fn());h.setToken('B')
 resolve({refundNo:'R-old',tableId:'88',executionPhase:'COMPLETED'});await pending
 assert.equal(h.sessionStorage.getItem('refund:10:101:88'),raw);assert.equal(h.navigation.length,0);assert.equal(page.failReason.value,'')
})
await test('missing original checkout order remains UNKNOWN, cannot unlock replanning',async()=>{
 const h=harness();await ready(h);select(h);h.api.table.checkoutStatus=async()=>({orderNo:'O-old',status:null})
 const page=pageHarness(h,'CheckoutPage','operation,queryResult,statusQueried,resultMessage')
 page.operation.value={version:3,kind:'checkout',key:'original',tableId:'88',current:{idemKey:'original-O-old',body:{orderNo:'O-old',payments:[{channel:5,amount:1000}]}}}
 const raw=JSON.stringify(page.operation.value);await page.queryResult()
 assert.equal(page.statusQueried.value,false);assert.match(page.resultMessage.value,/结果仍待核对/);assert.equal(JSON.stringify(page.operation.value),raw)
})
await test('order v2 migration preserves exact request and stable actor/shop slot across new token',async()=>{
 const h=harness();await ready(h);select(h);const hash=Buffer.from(await webcrypto.subtle.digest('SHA-256',new TextEncoder().encode('A'))).toString('hex')
 const original={version:2,scope:{merchantId:'10',tokenHash:hash,tableId:'88',sessionNo:'S1'},cart:{D1:{dishId:'D1',qty:1,name:'菜',price:10}},operation:{version:1,key:'exact-order',tableId:'88',body:{sessionNo:'S1',items:[{dishId:'D1',qty:1}],remark:'原备注'}}}
 const oldKey=`order-draft:v2:10:${hash}:88`,raw=JSON.stringify(original);h.localStorage.setItem(oldKey,raw)
 h.api.context.verifyTable=async()=>({version:1,tenantId:'10',actorId:'101',originalShopId:options[0].id,objectId:'88'})
 h.api.menu.categories=async()=>['类'];h.api.menu.dishes=async()=>[{id:'D1',status:'on_sale'}];h.api.order.session=async()=> 'S1'
 const page=pageHarness(h,'OrderPage','pendingOrder,draftKey,recoveryBlocked,submitError')
 await h.mounted[0]()
 assert.equal(page.recoveryBlocked.value,false,page.submitError.value);assert.equal(page.draftKey.value,`order-draft:v3:10:101:${options[0].id}:88`)
 assert.equal(page.pendingOrder.value.key,'exact-order');assert.equal(JSON.stringify(page.pendingOrder.value.body),JSON.stringify(original.operation.body));assert.equal(h.localStorage.getItem(oldKey),raw)
 assert.ok(h.localStorage.getItem(page.draftKey.value));h.setToken('A-new');await ready(h);select(h)
 const restored=pageHarness(h,'OrderPage','pendingOrder,recoveryBlocked,submitError');await h.mounted.at(-1)()
 assert.equal(restored.recoveryBlocked.value,false,restored.submitError.value);assert.equal(restored.pendingOrder.value.key,'exact-order')
})
await test('unowned old-token order record blocks silent new order and never reveals its cart',async()=>{
 const h=harness();await ready(h);select(h);const raw=JSON.stringify({version:2,scope:{},cart:{secret:{dishId:'secret'}},operation:{key:'old-key'}})
 h.localStorage.setItem('order-draft:v2:10:other-token:88',raw)
 h.api.context.verifyTable=async()=>({version:1,tenantId:'10',actorId:'101',originalShopId:options[0].id,objectId:'88'})
 h.api.menu.categories=async()=>[];h.api.menu.dishes=async()=>[];h.api.order.session=async()=> 'S1'
 const page=pageHarness(h,'OrderPage','cart,recoveryBlocked,submitError');await h.mounted[0]()
 assert.equal(page.recoveryBlocked.value,true);assert.match(page.submitError.value,/归属待核对/);assert.equal(Object.keys(page.cart.value).length,0)
 assert.equal(h.localStorage.getItem('order-draft:v2:10:other-token:88'),raw)
})
await test('kitchen prepare timeout survives remount with original item/body/key',async()=>{
 const h=harness(),source=read('../src/pages/kitchen/KitchenPage.vue')
 const restore=source.slice(source.indexOf('  try {\n    refundPending.value = readOperation'),source.indexOf('  // BUG-c9-01：订单'))
 const handler=source.slice(source.indexOf('async function doRefund()'),source.indexOf('/* ------------------------------------------------------------ 取消票'))
 const old={kind:'kitchen-refund',version:3,key:'original-kitchen-key',itemId:'K1',body:{qty:2,reason:'原原因'}}
 h.sessionStorage.setItem('kitchen-refund:10:101',JSON.stringify(old))
 let request
 Object.assign(h.context,{pageActive:()=>true,refundPending:ref(null),refundPendingError:ref(''),refundPreparing:ref(false),refundConfirm:ref(false),canRefund:ref(true),offline:ref(false),refundStorage:'kitchen-refund:10:101',exitConfirmed:false,toast:{error(){}},router:{push:value=>{h.navigation.push(value)}}})
 h.api.kitchen.prepareRefund=async value=>{request=JSON.stringify(value);return {refundNo:'R1',tableId:'88'}}
 vm.runInContext(handler+'\nglobalThis.restoreKitchen=async()=>{'+restore+'}',h.context)
 await h.context.restoreKitchen();assert.equal(h.context.refundPending.value.key,old.key)
 await vm.runInContext('doRefund()',h.context)
 assert.equal(request,JSON.stringify(old));assert.match(h.navigation[0],/table\/88\/refund\?refundNo=R1/)
})
await test('old people4090 preserves original raw and never clears replacement actor slot',async()=>{
 for(const kind of ['shop-switch','account-switch']) {
  const h=harness(),source=read('../src/pages/table/TablePage.vue'),storage=h.sessionStorage
  let alive=true,currentActor='101',reject
  const old={id:'T1',sessionNo:'S1',pax:3,expectedVersion:0,requestId:'exact-people'}
  storage.setItem('table.peopleIntent.10.ADMIN.101',JSON.stringify(old));storage.setItem('table.peopleIntent.10.ADMIN.102','new-owner-data')
  Object.assign(h.context,{active:()=>alive,atob,getToken:()=>`x.${Buffer.from(JSON.stringify({mid:'10',tt:'ADMIN',sub:currentActor})).toString('base64')}.x`,selected:ref({id:'T1',no:'A1',sessionNo:'S1',status:'dining'}),tables:ref([]),paxValue:ref(3),paxSheetOpen:ref(true),paxSaving:ref(false),toast:{info(){},success(){},error(){}}})
  h.api.table.updatePax=()=>new Promise((_,refuse)=>reject=refuse)
  vm.runInContext(source.slice(source.indexOf('function paxStorageKey()'),source.indexOf('/* 目标选择模式'))+'\n'+source.slice(source.indexOf('function openPaxEdit()'),source.indexOf('/**\n * ★ R4：')),h.context)
  const pending=vm.runInContext('recoverPax()',h.context);alive=false;if(kind==='account-switch')currentActor='102';reject({code:4090});await pending
  assert.equal(storage.getItem('table.peopleIntent.10.ADMIN.101'),JSON.stringify(old));assert.equal(storage.getItem('table.peopleIntent.10.ADMIN.102'),'new-owner-data')
 }
})
await test('context switch resets actual batch store selected rows and hidden bottom navigation',async()=>{
 const h=harness();await ready(h);select(h)
 h.context.defineStore=(name,definition)=>()=>{
  const value=reactive(definition.state())
  for(const [key,get] of Object.entries(definition.getters || {}))Object.defineProperty(value,key,{get:()=>get(value)})
  for(const [key,fn] of Object.entries(definition.actions))value[key]=fn.bind(value)
  return value
 }
 vm.runInContext(strip(read('../src/stores/batch.js')),h.context)
 const batch=vm.runInContext('useBatchStore()',h.context);h.context.batch=batch;h.context.shops=h.shops
 const shell=read('../src/layouts/AppShell.vue').match(/watch\(\(\) => shops.epoch,[^\n]+/)[0]
 vm.runInContext(shell,h.context)
 batch.enter('price');batch.selectAll(['old-dish']);assert.equal(batch.active,true)
 select(h,1);assert.equal(batch.active,false);assert.equal(batch.selected.length,0)
 const tabs=read('../src/layouts/partials/BottomTabBar.vue');assert.ok(tabs.includes('batch.active'))
})
await test('late KDS load and refund completion after unmount cannot register resources or navigate',async()=>{
 const source=read('../src/pages/kitchen/KitchenPage.vue')
 const mounted=source.slice(source.indexOf('onMounted(async () => {'),source.indexOf('onBeforeUnmount(() => {'))
 const handler=source.slice(source.indexOf('async function doRefund()'),source.indexOf('/* ------------------------------------------------------------ 取消票'))
 const h=harness();let alive=true,resolveOrders,resources=0
 Object.assign(h.context,{board:null,pageActive:()=>alive,refundPending:ref(null),refundPendingError:ref(''),refundStorage:'kitchen-refund:10:101',orders:ref([]),soldOut:ref([]),struck:ref({}),ticker:null,now:ref(0),setInterval:()=>{resources++;return 1},requestWakeLock:()=>resources++,syncLandscape:()=>resources++,sweepArchive(){}})
 h.api.kitchen.orders=()=>new Promise(resolve=>resolveOrders=resolve);h.api.kitchen.soldOut=async()=>[]
 vm.runInContext(mounted,h.context);const pending=h.mounted[0]();alive=false;resolveOrders([]);await pending;assert.equal(resources,0)
 alive=true;let resolvePlan
 const old={kind:'kitchen-refund',version:3,key:'original',itemId:'K1',body:{qty:1,reason:'原理由'}}
 h.sessionStorage.setItem('kitchen-refund:10:101',JSON.stringify(old))
 Object.assign(h.context,{refundPending:ref(old),canRefund:ref(true),refundPreparing:ref(false),offline:ref(false),refundConfirm:ref(false),exitConfirmed:false,toast:{error:v=>h.navigation.push(v)},router:{push:v=>h.navigation.push(v)}})
 h.api.kitchen.prepareRefund=()=>new Promise(resolve=>resolvePlan=resolve)
 vm.runInContext(handler,h.context);const prepare=vm.runInContext('doRefund()',h.context);alive=false;resolvePlan({refundNo:'R1',tableId:'88'});await prepare
 assert.equal(h.navigation.length,0);assert.equal(h.sessionStorage.getItem('kitchen-refund:10:101'),JSON.stringify(old))
})
await test('wake lock arriving after KDS unmount is immediately released',async()=>{
 const h=harness(),source=read('../src/pages/kitchen/KitchenPage.vue');let alive=true,resolve,releases=0
 Object.assign(h.context,{pageActive:()=>alive,navigator:{wakeLock:{request:()=>new Promise(done=>resolve=done)}}})
 vm.runInContext(source.slice(source.indexOf('const wakeLocked ='),source.indexOf('/** 切回前台')),h.context)
 const pending=vm.runInContext('requestWakeLock()',h.context);alive=false;resolve({release:async()=>releases++,addEventListener:()=>assert.fail('must not register release listener')});await pending;assert.equal(releases,1)
})
await test('old rejected order menu error cannot toast into replacement page',async()=>{
 const h=harness();await ready(h);select(h)
 const context={version:1,tenantId:'10',actorId:'101',originalShopId:options[0].id,objectId:'88'}
 h.api.context.verifyTable=async()=>context;h.api.menu.categories=async()=>['类'];h.api.menu.dishes=async()=>[{id:'D1',status:'on_sale'}];h.api.order.session=async()=> 'S1'
 const page=pageHarness(h,'OrderPage','cart,submit,recoveryBlocked');await h.mounted[0]()
 page.cart.value={D1:{dishId:'D1',name:'菜',qty:1,price:10}}
 h.api.order.prepareSubmit=async()=>({version:1,key:'key',tableId:'88',context,body:{sessionNo:'S1',items:[{dishId:'D1',qty:1}]}})
 h.api.order.submit=async()=>{throw vm.runInContext("new ApiError(3002,'sold out')",h.context)}
 let rejectMenu;h.api.menu.dishes=()=>new Promise((_,reject)=>rejectMenu=reject)
 const pending=page.submit();await tick();assert.equal(typeof rejectMenu,'function');h.unmount.forEach(fn=>fn());rejectMenu(new Error('offline'));await pending
 assert.equal(h.navigation.length,0)
})
await test('daily report discovers prior-date handover keys without changing or posting them',async()=>{
 const h=harness();await ready(h);select(h)
 const key='settlement-draft:10:101:2026-11-07',raw=JSON.stringify({request:{idemKey:'original-yesterday',counted:{cash:123}}})
 h.localStorage.setItem(key,raw);h.localStorage.setItem('settlement-draft:10:102:2026-11-07',JSON.stringify({request:{idemKey:'other-actor'}}))
 h.api.settlement.summary=async()=>({asOf:'2026-11-08'})
 const page=pageHarness(h,'SettlementPage','legacy');h.mounted[0]();await tick()
 assert.equal(page.legacy.value.length,1);assert.equal(page.legacy.value[0].request.idemKey,'original-yesterday');assert.equal(h.localStorage.getItem(key),raw);assert.equal(h.calls.length,1)
})
await test('in-app confirmation cancels or commits selection, and stale identity cannot apply pending choice',async()=>{
 const h=harness();await ready(h);select(h);h.shops.registerSwitchGuard(()=> '原店草稿已保存')
 const route={meta:{shopContext:'SHOP'}};h.context.useRoute=()=>route
 const source=strip(read('../src/components/ShopContextBar.vue').match(/<script setup>([\s\S]*?)<\/script>/)[1])
 vm.runInContext(`{ ${source}\nglobalThis.bar={change,answerLeave,confirmOpen}; }`,h.context)
 const change=()=>h.context.bar.change({target:{value:options[1].id}})
 let pending=change();await tick();assert.equal(h.context.bar.confirmOpen.value,true);assert.equal(h.shops.selection.shopId,options[0].id)
 h.context.bar.confirmOpen.value=false;await pending;assert.equal(h.shops.selection.shopId,options[0].id)
 pending=change();await tick();h.context.bar.answerLeave(true);await pending;assert.equal(h.shops.selection.shopId,options[1].id)
 select(h);pending=change();await tick();h.setToken('B');h.context.bar.answerLeave(true);await pending;assert.equal(h.shops.selection.mode,'UNSELECTED')
})
await test('late table-code render cannot download old table under a changed shop',async()=>{
 const h=harness(),source=read('../src/pages/table/QrSheet.vue');let alive=true,resolve,downloads=0
 Object.assign(h.context,{active:()=>alive,props:{table:{id:'88',no:'A1'},shopName:'原店'},unauthorized:ref(false),downloading:ref(false),material:ref({loading:false,image:'test'}),sceneTooLong:ref(false),toast:{info(){},success:()=>assert.fail('late success toast'),error:()=>assert.fail('late error toast')},renderMaterial:()=>new Promise(done=>resolve=done),saveCanvas:()=>downloads++})
 vm.runInContext(source.slice(source.indexOf('async function downloadOne()'),source.indexOf('async function doReset()')),h.context)
 const pending=vm.runInContext('downloadOne()',h.context);alive=false;h.context.props.shopName='新店';resolve({});await pending;assert.equal(downloads,0)
})
await test('KDS list and compensation send exact shop; detail failure stays visible',async()=>{
 const h=harness();await ready(h);select(h)
 const row={id:'90071992547409941',shopId:options[0].id,orderId:'90071992547409961',status:0,createdAt:'2026-11-08T10:00:00'}
 const pending=h.api.kitchen.orders();assert.equal(new URL(h.calls.at(-1).url,'http://local').searchParams.get('shopId'),options[0].id);h.calls.at(-1).reply([row]);await tick();h.calls.at(-1).reject(new Error('detail offline'));const result=await pending
 assert.match(result[0].detailsError,/网络连接异常。请检查网络后重新读取/);assert.equal(result[0].id,row.id)
 const comp=h.api.kitchen.compensate();assert.equal(new URL(h.calls.at(-1).url,'http://local').searchParams.get('shopId'),options[0].id);h.calls.at(-1).reply([]);await comp
})
await test('KDS refuses wrong-shop success rather than labeling aggregate tickets as selected shop',async()=>{
 const h=harness();await ready(h);select(h)
 const pending=h.api.kitchen.orders();h.calls.at(-1).reply([{id:'1',shopId:options[1].id}]);await assert.rejects(pending,e=>e.code===4090)
})
await test('KDS original snapshot and command guard keep shop and exact IDs',async()=>{
 const h=harness();await ready(h);select(h);const id='90071992547409941'
 const detail=h.api.kitchen.snapshot(id);assert.ok(h.calls.at(-1).url.includes(id));assert.equal(new URL(h.calls.at(-1).url,'http://local').searchParams.get('shopId'),options[0].id);h.calls.at(-1).reply({ticket:{id},items:[]});await detail
 const cmd={tenantId:'10',actorId:'101',shopId:options[0].id,ticketId:id,action:'ACCEPT_TICKET'};select(h,1);const n=h.calls.length;await assert.rejects(h.api.kitchen.execute(cmd),e=>e.code===4090);assert.equal(h.calls.length,n)
})
await test('member consumption report scopes explicit and deliberate aggregate; old response rejected',async()=>{
 const h=harness();await ready(h);select(h);const input={dateStart:'2026-11-08',dateEnd:'2026-11-08',page:2}
 const old=h.api.report.member(input),reject=assert.rejects(old,e=>e.code===4090);assert.equal(new URL(h.calls.at(-1).url,'http://local').searchParams.get('shopId'),options[0].id)
 h.shops.choose({mode:'ALL_AUTHORIZED'});const fresh=h.api.report.member(input);assert.equal(new URL(h.calls.at(-1).url,'http://local').searchParams.has('shopId'),false);h.calls.at(-1).reply({total:2,records:[]});await fresh;h.calls.at(-2).reply({total:1,records:[]});await reject
})
await test('actual options store and rendered picker preserve archived selection and explicit lifecycle labels',async()=>{
 const h=harness(), rows=[{...options[0],lifecycle:'OPENED'},{...options[1],lifecycle:'ARCHIVED'},{id:'33',name:'来源店',lifecycle:'UNVERIFIED'},{id:'44',name:'未知店',lifecycle:'future'}]
 const ready=h.shops.initialize(account());h.calls.at(-1).reply(rows);await ready;select(h,1)
 const refresh=h.shops.loadOptions();h.calls.at(-1).reply(rows);await refresh
 assert.equal(h.shops.selection.shopId,options[1].id);assert.equal(h.shops.options.length,4)
 const source=read('../src/components/ShopContextBar.vue'),route={meta:{shopContext:'SHOP'}};h.context.useRoute=()=>route
 vm.runInContext(`{ ${strip(source.match(/<script setup>([\s\S]*?)<\/script>/)[1])}\nglobalThis.bar={shops,policy,scoped,locked,value,busy,confirmOpen,confirmText,change,answerLeave,reloadOptions,labels}; }`,h.context)
 const app=createSSRApp({setup:()=>h.context.bar,render:compile(source.match(/<template>([\s\S]*)<\/template>/)[1])})
 app.component('ConfirmSheet',{render:()=>null})
 const html=await renderToString(app)
 assert.match(html,/乙店 · 已归档/);assert.match(html,/甲店 · 已开通/);assert.match(html,/来源店 · 来源待核对/);assert.match(html,/未知店 · 状态待核对/)
 assert.equal(h.shops.selectedShop.lifecycle,'ARCHIVED');assert.equal(h.shops.label,'乙店 · 已归档')
 assert.equal(h.shops.options.find(x=>x.id==='44').lifecycle,'UNKNOWN')
 await h.context.bar.change({target:{value:options[0].id}});assert.equal(h.shops.selection.shopId,options[0].id)
 await h.context.bar.change({target:{value:options[1].id}});assert.equal(h.shops.selection.shopId,options[1].id)
})
console.log(`${count} shop context regressions passed`)
