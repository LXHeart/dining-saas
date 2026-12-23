import { entryFixture } from './support/unified-entry.mjs'
import { orderPaymentDisplay } from '../src/common/order-payment-display.mjs'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from '../src/common/shop-sales.mjs'
const read = name => fs.readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const strip = s => s.replace(/^import .*$/gm, '').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g, '')
const tick = () => new Promise(r => setImmediate(r))
const open = (id = '1001') => ({ shopId: id, lifecycle: 'OPENED', businessStatus: 1, canAcceptNewOrder: true, statusReason: null, isOpenNow: true, businessHours: [], tradingContractVersion: 1, calendarVersion: '1', calendarStatus: 'ACTIVE', scheduleState: 'OPEN', scheduleDate: '2026-11-09', businessDate: null, businessDayStatus: 'UNCONFIGURED', zone: 'Asia/Shanghai', evaluatedAt: 1794189600000, nextBoundaryAt: 1794240000000 })
const archived = (id = '1001') => ({ ...open(id), lifecycle: 'ARCHIVED', businessStatus: 0, canAcceptNewOrder: false, statusReason: 'SHOP_ARCHIVED' })
function transport() {
  const storage = new Map(), requests = [], notices = [], timers = []
  const ctx = vm.createContext({...entryFixture(), DEFAULT_SHOP_ID: '1001', orderPaymentDisplay, shopSales, shopSalesMessage, shopSalesRefreshDelay, setTimeout: (fn, ms) => { const t = {fn, ms}; timers.push(t); return t }, clearTimeout: t => { t.cancelled = true }, USE_MOCK: false, BASE_URL: 'http://local', APP_ID: 'app', TIMEOUT: 100,
    uni: { getStorageSync: k => storage.get(k), setStorageSync: (k,v) => storage.set(k,v), removeStorageSync: k => storage.delete(k), showToast: v => notices.push(v), request: r => requests.push(r), login: () => { throw Error('unexpected login') } } })
  vm.runInContext(strip(read('api/http.js')) + '\nglobalThis.http={setToken,captureMiniIdentity,isCurrentMiniIdentity};', ctx)
  vm.runInContext(strip(read('api/mini.js')) + '\nglobalThis.api={getShop,toShop};', ctx)
  ctx.http.setToken('A')
  return { ctx, requests, notices, timers, ...ctx.http, api: ctx.api }
}
for (const [name, value] of Object.entries({ missing: {}, nullBusiness: { ...open(), businessStatus: null }, stringBusiness: { ...open(), businessStatus: '1' }, stringPermit: { ...open(), canAcceptNewOrder: 'true' }, missingReason: { ...open(), statusReason: undefined }, contradiction: { ...open(), statusReason: 'SHOP_PAUSED' }, archivedTrue: { ...open(), lifecycle: 'ARCHIVED' }, unknownTrue: { ...open(), lifecycle: 'OTHER' }, falseWithoutReason: { ...open(), canAcceptNewOrder: false } })) {
  test('strict projection refuses ' + name, () => { assert.equal(shopSales(value).canAcceptNewOrder, false); assert(shopSalesMessage(value)) })
}
test('manual pause, archive, source unknown and disabled retain distinct explanations within a verified calendar projection', () => {
  assert.equal(shopSales(open()).canAcceptNewOrder, true)
  for (const [reason, text] of [['SHOP_ARCHIVED','归档'],['SHOP_DISABLED','停用'],['SHOP_PAUSED','暂停'],['SHOP_SOURCE_UNVERIFIED','来源']]) assert.match(shopSalesMessage({ ...open(), canAcceptNewOrder: false, statusReason: reason }), new RegExp(text))
})
for(const [name,patch] of Object.entries({missingContract:{tradingContractVersion:undefined},oldContract:{tradingContractVersion:0},stringContract:{tradingContractVersion:'1'},invalidDate:{scheduleDate:'2026-02-30'},unknownCalendar:{calendarStatus:'OTHER'},numericVersion:{calendarVersion:1},zeroActive:{calendarVersion:'0'},unsafeVersion:{calendarVersion:'9223372036854775808'},missingTime:{evaluatedAt:undefined},missingBoundary:{nextBoundaryAt:undefined},pastBoundary:{nextBoundaryAt:1794189600000},openWithoutBoundary:{nextBoundaryAt:null},wrongZone:{zone:'UTC'},financialDate:{businessDate:'2026-11-09'},unknownDayStatus:{businessDayStatus:'READY'},closedAllows:{scheduleState:'CLOSED'},missingIsOpen:{isOpenNow:undefined},closedIsOpen:{isOpenNow:false},unconfiguredAllows:{calendarStatus:'UNCONFIGURED',calendarVersion:'0',scheduleState:'UNCONFIGURED'}}))test('calendar protocol denies '+name,()=>{assert.equal(shopSales({...open(),...patch}).canAcceptNewOrder,false);assert.match(shopSalesMessage({...open(),...patch}),/待核/)});
for(const [state,reason,word] of [['CLOSED','SHOP_CALENDAR_CLOSED','未安排'],['OUTSIDE_HOURS','SHOP_OUTSIDE_HOURS','时段'],['UNCONFIGURED','SHOP_CALENDAR_UNCONFIGURED','待确认'],['INVALID','SHOP_CALENDAR_INVALID','待核对']])test('calendar reason '+state,()=>{const v={...open(),canAcceptNewOrder:false,statusReason:reason,isOpenNow:false,calendarStatus:['CLOSED','OUTSIDE_HOURS'].includes(state)?'ACTIVE':state,scheduleState:state,scheduleDate:null,nextBoundaryAt:null,calendarVersion:state==='UNCONFIGURED'?'0':'1'};assert.equal(shopSales(v).canAcceptNewOrder,false);assert.match(shopSalesMessage(v),new RegExp(word))});
test('server calendar permit does not depend on a client wall clock',()=>{const save=Date.now;Date.now=()=>0;try{assert.equal(shopSales(open()).canAcceptNewOrder,true)}finally{Date.now=save}});
test('manual pause may coexist with an open schedule',()=>{assert.equal(shopSales({...open(),businessStatus:0,canAcceptNewOrder:false,statusReason:'SHOP_PAUSED'}).statusReason,'SHOP_PAUSED')});
test('actual GET projects lifecycle and rejects wrong target; missing fields never default to accepting', async () => {
  for (const [value, mismatch] of [[open(), false], [{ shopId: '1001', businessStatus: 1 }, false], [open('2002'), true]]) {
    const h = transport(), pending = h.api.getShop('1001'), req = h.requests[0]
    assert.equal(req.method, 'GET'); assert.equal(req.url, 'http://local/mini/shop/1001')
    req.success({ data: { code: 0, data: value } })
    if (mismatch) await assert.rejects(pending, e => e.code === 5000)
    else { const result = await pending; assert.equal(result.canAcceptNewOrder, value.canAcceptNewOrder === true); assert.equal(result.status, value.canAcceptNewOrder === true ? 1 : 2) }
  }
})
test('legacy hours are not shown as today schedule',()=>{const h=transport();assert.equal(h.api.toShop({...open(),businessHours:[{dayType:8,openTime:'10:00',closeTime:'22:00'}]}).businessHours,'')});
test('shop GET never silently relogs and identity A B A discards old result', async () => {
  const h = transport(), p = h.api.getShop('1001'); h.setToken('B'); h.setToken('A'); h.requests[0].success({ data: { code: 0, data: open() } }); await assert.rejects(p, e => e.code === 4090)
  const q = h.api.getShop('1001'); h.requests[1].success({ data: { code: 2001 } }); await assert.rejects(q, e => e.code === 2001); assert.equal(h.requests.length, 2)
})
function storeHarness() {
  const h = transport(), shops = [], menus = [], blocks = []
  const defer = list => id => new Promise((resolve,reject) => list.push({ id, resolve, reject }))
  h.ctx.api = { getShop: defer(shops), getShopDesign: async()=>({design:null,products:{},invalidRefs:[]}), getHomeBlocks: defer(blocks), getMenu: defer(menus) }
  h.ctx.useCartStore = () => ({ detachSubject() {} })
  h.ctx.defineStore = (_, def) => { const s = def.state(); for (const [k,v] of Object.entries(def.actions)) s[k] = typeof v === 'function' ? v.bind(s) : v; for (const [k,v] of Object.entries(def.getters)) Object.defineProperty(s,k,{get:()=>v(s)}); return s }
  vm.runInContext(strip(read('store/shop.js')) + '\nglobalThis.shop = useShopStore;', h.ctx)
  return { ...h, store: h.ctx.shop, shops, menus, blocks }
}
test('shop and menu old A result cannot overwrite B or clear its pending promise', async () => {
  const h = storeHarness(), s = h.store, old = s.load(); await tick(); s.switchShop('1002'); const next = s.load(); await tick(); const waiting = s.pending
  h.shops[0].resolve(open()); h.blocks[0].resolve(['old']); h.menus[0].resolve({ dishes: ['old'] }); await old
  assert.equal(s.pending, waiting); assert.equal(s.shopData, null); assert.equal(s.loaded, false)
  h.shops[1].resolve(archived('1002')); h.blocks[1].resolve(['new']); h.menus[1].resolve({ dishes: ['new'] }); await next
  assert.equal(s.shopData.shopId, '1002'); assert.equal(s.open, false); assert.match(s.salesMessage, /归档/); assert.equal(s.pending, null)
})
test('same-shop forced refresh supersedes old read and pending finalizer', async () => {
  const h = storeHarness(), s = h.store, a = s.load(); await tick(); const b = s.load(true); await tick(); const waiting = s.pending
  h.shops[0].resolve(open()); h.blocks[0].resolve(['old']); h.menus[0].resolve({}); await a; assert.equal(s.pending,waiting); assert.equal(s.open,false)
  h.shops[1].resolve(archived()); h.blocks[1].resolve([]); h.menus[1].resolve({}); await b; assert.equal(s.open,false); assert.equal(s.shopData.lifecycle,'ARCHIVED')
})
test('store identity change immediately clears loaded data; late same-token result stays discarded', async () => {
  const h = storeHarness(), s = h.store, a = s.load(); await tick(); h.setToken('B'); h.setToken('A')
  h.shops[0].resolve(open()); h.blocks[0].resolve(['secret']); h.menus[0].resolve({ dishes: ['secret'] }); await a
  assert.equal(s.shopData,null); assert.equal(s.loaded,false); assert.equal(s.blocks.length,0); assert.equal(s.open,false)
})
test('menu failure cannot hide a separately loaded archived shop; refresh failure cannot retain old permit', async () => {
  const h=storeHarness(),s=h.store,p=s.load();await tick();h.shops[0].resolve(archived());h.blocks[0].resolve([]);h.menus[0].reject(Error('offline'));await assert.rejects(p);assert.match(s.salesMessage,/归档/)
  const q=s.refreshShop();await tick();h.shops[1].resolve(open());await q;assert.equal(s.open,true)
  const failed=s.refreshShop();await tick();assert.equal(s.open,false);h.shops[2].reject(Error('offline'));await assert.rejects(failed);assert.equal(s.open,false);assert.match(s.salesMessage,/暂未读取/)
})
function pageHarness() {
  const h=transport(), shops=[], services=[];h.ctx.getShop=id=>new Promise((resolve,reject)=>shops.push({id,resolve,reject}));h.ctx.getServiceStatus=()=>new Promise((resolve,reject)=>services.push({resolve,reject}))
  vm.runInContext(strip(read('common/service-status-page.js')).replace('export default','globalThis.def='),h.ctx)
  const def=h.ctx.def,page={...def.data(),shopStore:{shopId:'1001',shopEpoch:0}}
  for(const[k,f]of Object.entries(def.methods))page[k]=f.bind(page)
  for(const[k,f]of Object.entries(def.computed))Object.defineProperty(page,k,{get:f.bind(page)})
  return {...h,def,page,shops,services}
}
test('page denies archived target before tenant request; original-order navigation stays available',async()=>{
  const h=pageHarness(),p=h.page.requireNewOrderService();h.shops[0].resolve(archived());assert.equal(await p,false);assert.equal(h.services.length,0);assert.match(h.page.serviceMessage,/归档/)
  let url;h.ctx.uni.switchTab=x=>url=x.url;h.page.goOwnOrders();assert.equal(url,'/pages/order/list')
})
test('page only permits after both current shop and tenant reads succeed',async()=>{
  const h=pageHarness(),p=h.page.requireNewOrderService();assert.equal(h.page.salesAllowed,false);h.shops[0].resolve(open());await tick();assert.equal(h.services.length,1);assert.equal(h.page.salesAllowed,false);h.services[0].resolve({canCreateOrder:true});assert.equal(await p,true);assert.equal(h.page.salesAllowed,true)
})
test('A B A shop epoch during tenant read cannot authorize the new context',async()=>{
  const h=pageHarness(),p=h.page.requireNewOrderService();h.shops[0].resolve(open());await tick();h.page.shopStore.shopEpoch+=2;h.services[0].resolve({canCreateOrder:true});assert.equal(await p,false);assert.equal(h.page.salesAllowed,false)
})
test('page hide and identity switch discard shop late success without notices',async()=>{
  for(const change of [h=>h.def.onHide.call(h.page),h=>{h.setToken('B');h.setToken('A')}]){const h=pageHarness(),p=h.page.refreshShopStatus();change(h);h.shops[0].resolve(open());assert.equal(await p,false);assert.equal(h.page.shopSalesView,null);assert.equal(h.notices.length,0)}
})
test('order detail checks original shop and does not use the currently selected other shop',async()=>{
  const h=pageHarness();h.page.orderNo='O';h.page.order={shopId:'ORIGINAL'};const p=h.page.requireNewOrderService();assert.equal(h.shops[0].id,'ORIGINAL');h.shops[0].resolve(archived('ORIGINAL'));assert.equal(await p,false);assert.equal(h.page.shopStore.shopId,'1001')
})
function paymentHarness({ shop=archived(), paid=false, status=1, orderShop='1001' }={}) {
  const h=transport(), calls=[];h.ctx.api={payStatus:async()=>{calls.push('status');return{paid,status:paid?1:0}},getOrder:async()=>{calls.push('order');return{orderNo:'O',shopId:orderShop,status}},getShop:async id=>{calls.push('shop:'+id);return shop},pay:async()=>{calls.push('prepay');return{}}};h.ctx.uni.requestPayment=p=>{calls.push('native');p.fail({errMsg:'cancel'})}
  vm.runInContext(strip(read('common/payment.js'))+'\nglobalThis.payOriginal=payOrder;',h.ctx)
  return {...h,calls,pay:()=>h.ctx.payOriginal('O')}
}
test('archived original can be queried but cannot start a new prepay or native payment',async()=>{const h=paymentHarness();await assert.rejects(h.pay(),e=>e.code===3011&&/归档/.test(e.msg));assert.deepEqual(h.calls,['status','order','shop:1001'])})
test('confirmed original payment remains visible after archive without new payment calls',async()=>{const h=paymentHarness({paid:true});const r=await h.pay();assert.equal(r.ok,true);assert.deepEqual(h.calls,['status'])})
test('payment uses matching original shop, not current cart; unknown target is refused',async()=>{const h=paymentHarness({shop:open('1002'),orderShop:'1003'});await assert.rejects(h.pay(),e=>e.code===3011);assert.deepEqual(h.calls,['status','order','shop:1003']);const ok=paymentHarness({shop:open('1003'),orderShop:'1003'});const r=await ok.pay();assert.equal(r.cancelled,true);assert.deepEqual(ok.calls,['status','order','shop:1003','prepay','native'])})
test('cancelled original never starts payment even if shop is currently open',async()=>{const h=paymentHarness({shop:open(),status:5});assert.equal((await h.pay()).ok,false);assert.deepEqual(h.calls,['status','order'])})

function component(name,extra={}) {
  const script=strip(read('pages/'+name+'.vue').match(/<script>([\s\S]*?)<\/script>/)[1]).replace('export default','return')
  const bindings={...entryFixture(),serviceStatusPage:{},ServiceNotice:{},DishThumb:{},QtyStepper:{},CartBar:{},mapStores:()=>({}),useShopStore(){},useCartStore(){},useMemberStore(){},fmtFen:x=>x,evalCoupon(){},api:{},getAddTo:()=>'',setAddTo(){},clearAddTo(){},getToken:()=> 'A',setToken(){},uni:{showToast(){},navigateTo(){},switchTab(){}},...extra}
  return new Function(...Object.keys(bindings),script)(...Object.values(bindings))
}
test('actual home recommendation denies unavailable shop without queuing navigation',async()=>{
  let navigated=0,queued=0
  const home=component('home/index',{queueRecommendation(){queued++},uni:{switchTab:()=>navigated++,showToast(){}}})
  const item={dishId:'D',soldOut:false},block={blockId:'B',items:[item],itemsStatus:'SUCCESS'}
  const page={blocks:[block],shopStore:{shopId:'1001',shopEpoch:0,loading:false},requireNewOrderService:async()=>false,
    captureServiceAction:()=>()=>true}
  page.blockSelectable=home.methods.blockSelectable.bind(page)
  await home.methods.selectDish.call(page,item,block)
  assert.equal(queued,0);assert.equal(navigated,0)
})
test('actual menu add waits for verified subject and refuses late shop epoch changes',async()=>{
  let resolve,added=0
  const page={addTo:'',requireNewOrderService:async()=>true,captureServiceAction:()=>()=>true,salesAllowed:true,shopStore:{shopId:'A',sessionNo:'S',shopEpoch:0},cartStore:{prepareSubject:()=>new Promise(r=>resolve=r),add:()=>added++}}
  const p=component('menu/index').methods.addForSubject.call(page,{dishId:'D'});await tick();page.shopStore.shopEpoch+=2;resolve();assert.equal(await p,false);assert.equal(added,0)
})
test('actual order add and list add refuse closed target without navigation',async()=>{
  let navigations=0
  const overrides={uni:{showToast(){},switchTab:()=>navigations++},guard:()=>false,USE_MOCK:false,payOrder:async()=>({})}
  await component('order/index',overrides).methods.addDish.call({requireNewOrderService:async()=>false})
  await component('order/list',overrides).methods.goOrderMore.call({requireNewOrderService:async()=>false})
  assert.equal(navigations,0)
})

test('store calendar boundary invalidates then rereads without reopening from a timer',async()=>{const h=storeHarness(),p=h.store.refreshShop();await tick();h.shops[0].resolve({...open(),nextBoundaryAt:open().evaluatedAt+1000});await p;assert.equal(h.store.open,true);assert.equal(h.timers.at(-1).ms,1000);h.timers.at(-1).fn();assert.equal(h.store.open,false);await tick();h.shops[1].reject(Error('offline'));await tick();assert.equal(h.store.open,false);assert.match(h.store.salesMessage,/暂未读取/)});
test('page calendar boundary and hide clear the displayed permission before a new response',async()=>{const h=pageHarness(),p=h.page.refreshShopStatus();h.shops[0].resolve({...open(),nextBoundaryAt:open().evaluatedAt+500});await p;h.page.serviceView={canCreateOrder:true};assert.equal(h.page.salesAllowed,true);const timer=h.timers.at(-1);assert.equal(timer.ms,500);timer.fn();assert.equal(h.page.salesAllowed,false);h.def.onHide.call(h.page);h.shops[1].resolve(open());await tick();assert.equal(h.page.salesAllowed,false);assert.equal(h.page.shopSalesView,null)});
test('unknown next boundary still gets bounded revalidation; mismatched calendar reason fails closed',()=>{assert.equal(shopSalesRefreshDelay({...open(),nextBoundaryAt:null}),60000);assert.equal(shopSales({...open(),canAcceptNewOrder:false,statusReason:'SHOP_CALENDAR_CLOSED'}).statusReason,'SHOP_STATE_UNVERIFIED')});

test('CAL-A5-01 numeric and noncanonical shop identifiers never grant sales or pass the actual API adapter', async () => {
  for (const id of [1001, '01001', '0', '-1', '1e3', '9223372036854775808']) {
    const h = transport(), pending = h.api.getShop('1001'); h.requests[0].success({ data: { code: 0, data: open(id) } })
    await assert.rejects(pending, e => e.code === 5000)
    assert.equal(shopSales(open(id)).canAcceptNewOrder, false)
  }
  assert.equal(shopSales(open('9223372036854775807')).canAcceptNewOrder, true)
})
function appHooks(store) {
  return new Function('useShopStore','parseEntry','currentEntry','isDirectLaunch', strip(read('App.vue').match(/<script>([\s\S]*?)<\/script>/)[1]).replace('export default', 'return'))(() => store,entryFixture().parseEntry,entryFixture().currentEntry,entryFixture().isDirectLaunch)
}
test('CAL-A5-02 actual App hide cancels shared-store timers and never reads while hidden', async () => {
  const h = storeHarness(), s = h.store, app = appHooks(s), p = s.refreshShop(); await tick(); h.shops[0].resolve(open()); await p
  const timer = h.timers.at(-1); app.onHide(); assert.equal(s.open, false); assert.equal(s.shopData, null); assert.equal(timer.cancelled, true)
  timer.fn(); await tick(); await s.refreshShop(); assert.equal(h.shops.length, 1)
  app.onShow(); await tick(); assert.equal(s.open, false); assert.equal(h.shops.length, 2)
  h.shops[1].resolve(archived()); await tick(); assert.equal(s.open, false); assert.match(s.salesMessage, /归档/)
})
test('CAL-A5-02 App hide rejects an in-flight shop response through hide and show', async () => {
  const h = storeHarness(), s = h.store, app = appHooks(s), old = s.refreshShop(); await tick(); app.onHide(); h.shops[0].resolve(open()); await old
  assert.equal(s.shopData, null); assert.equal(s.open, false); assert.equal(h.timers.filter(t => !t.cancelled).length, 0)
  app.onShow(); await tick(); h.shops[1].resolve(archived()); await tick(); assert.equal(s.shopData.lifecycle, 'ARCHIVED')
})

test('CAL-A5-02 same-turn App hide suppresses a queued transport before it starts', async () => {
  const h = storeHarness(), p = h.store.refreshShop(); appHooks(h.store).onHide(); await tick()
  assert.equal(h.shops.length, 0); await p; assert.equal(h.store.open, false)
})
test('CAL-A5-01 invalid request identifiers are refused before sending a request', async () => {
  for (const id of [1001, 0, null, undefined, '', '01001', '-1', '9223372036854775808']) {
    const h = transport(), p = h.api.getShop(id), rejected = assert.rejects(p, e => e.code === 5000)
    if (h.requests.length) h.requests[0].success({ data: { code: 0, data: open() } })
    await rejected; assert.equal(h.requests.length, 0)
  }
})
