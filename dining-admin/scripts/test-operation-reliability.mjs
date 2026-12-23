import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { ref, computed, watch } from 'vue'
import { createDishSaleOperation } from '../src/utils/dishSaleOperation.js'
import { refundState } from '../src/utils/refundState.js'
import { readPage, collectPages } from '../src/utils/pagination.js'
const read=path=>fs.readFileSync(new URL('../'+path,import.meta.url),'utf8')
const strip=source=>source.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm,'').replaceAll('import.meta.env','({VITE_USE_MOCK:"false",VITE_API_BASE:""})')
const script=path=>strip(read(path).match(/<script setup>([\s\S]*?)<\/script>/)[1])
const tick=async()=>{for(let i=0;i<20;i++)await Promise.resolve()}
const page=(records,total=records.length,p=1,size=20)=>({records,total,page:p,pageSize:size})
const plain=value=>JSON.parse(JSON.stringify(value))
// Execute the real composable; only Vue's mount lifecycle is outside this Node harness.
function useCandidateLoad(active) {
  const ctx={ref,onBeforeUnmount(){}}
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }))
  vm.runInContext(strip(read('src/composables/useCandidateLoad.js')).replace('export function ','function ')+'\nglobalThis.make=useCandidateLoad;',ctx)
  return ctx.make(active)
}
function apiHarness() {
  const requests=[],tokens=new Map()
  const ctx={readPage,collectPages,URLSearchParams,AbortController,setTimeout,clearTimeout,Date,console,localStorage:{getItem:k=>tokens.get(k),setItem:(k,v)=>tokens.set(k,v),removeItem:k=>tokens.delete(k)},window:{location:{pathname:'/dish',href:''}},
    fetch:(url,options)=>new Promise((resolve,reject)=>requests.push({url,options,reject,reply:data=>resolve({status:200,ok:true,json:async()=>({code:0,data})})}))}
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }));vm.runInContext(strip(read('src/api/index.js')).replace(/\bexport (?=(?:const|function|class)\b)/g,'').replace(/^export default .*$/gm,'')+'\nglobalThis.sut={api,setToken,configureShopContext};',ctx)
  ctx.sut.setToken('A');ctx.sut.configureShopContext({tenantId:'T',actorId:'1',shopId:'S',mode:'SHOP',optionsState:'READY'})
  return {...ctx.sut,requests}
}
test('R10 configuration readers fetch beyond 200 and reject truncation and duplicate pages',async()=>{
  const calls=[],records=Array.from({length:201},(_,i)=>({id:String(i)}))
  const all=await collectPages(async({page:p,pageSize})=>{calls.push(p);return page(records.slice((p-1)*pageSize,p*pageSize),201,p,pageSize)})
  assert.equal(all.length,201);assert.deepEqual(calls,[1,2,3])
  await assert.rejects(collectPages(async({page:p})=>page([],2,p,100)),/未完整/)
  await assert.rejects(collectPages(async({page:p})=>page([{id:'1'}],2,p,100)),/列表已变化/)
})
test('R10 batch protection pauses for continuation without imposing a business total limit',async()=>{
  const calls=[],decisions=[]
  const all=await collectPages(async({page:p})=>{calls.push(p);return page([{id:`D${p}`}],5,p,1)},
    {maxPages:2,maxRecords:100,onContinue:progress=>{decisions.push({...progress});return true}})
  assert.deepEqual(calls,[1,2,3,4,5]);assert.deepEqual(all.map(row=>row.id),['D1','D2','D3','D4','D5'])
  assert.deepEqual(decisions,[{loaded:2,total:5,nextPage:3},{loaded:4,total:5,nextPage:5}])
})
test('R10 API preserves account/member totals and maps requested pages',async()=>{
  const h=apiHarness();let pending=h.api.account.list({page:6,pageSize:20});assert.match(h.requests[0].url,/page=6/)
  h.requests[0].reply(page([{id:'101',username:'late',status:1}],101,6,20));let result=await pending;assert.equal(result.total,101);assert.equal(result.records[0].id,'101')
  pending=h.api.account.memberList('target',{page:3,pageSize:20});assert.match(h.requests[1].url,/page=3/);assert.match(h.requests[1].url,/keyword=target/)
  h.requests[1].reply(page([{id:'51',assetAccess:'RESTRICTED',status:1}],51,3,20));result=await pending;assert.equal(result.total,51);assert.equal(result.page,3);assert.equal(result.records[0].point,'权限受限')
})
test('R10 dish page sends server filters and categories share one in-flight request',async()=>{
  const h=apiHarness(),pending=h.api.dish.page({page:11,keyword:'last',categoryId:'C',saleState:'sold_out'}),cats=h.api.dish.categories()
  assert.equal(h.requests.length,1);h.requests[0].reply([{id:'C',name:'菜'}]);await tick();assert.equal(h.requests.length,2)
  const url=new URL(h.requests[1].url,'http://local');assert.equal(url.searchParams.get('page'),'11');assert.equal(url.searchParams.get('keyword'),'last');assert.equal(url.searchParams.get('saleState'),'sold_out');assert.equal(url.searchParams.get('categoryId'),'C')
  h.requests[1].reply(page([{id:'201',categoryId:'C',soldOut:1,status:1}],201,11));const result=await pending;assert.equal(result.total,201);assert.equal(result.records[0].category,'菜');assert.deepEqual(plain(await cats),[{id:'',name:'全部'},{id:'C',name:'菜'}])
})
test('R10 category requests are isolated when shop/identity changes',async()=>{
  const h=apiHarness(),a=h.api.dish.categories();h.configureShopContext({tenantId:'T',actorId:'1',shopId:'B',mode:'SHOP',optionsState:'READY'});const b=h.api.dish.categories();assert.equal(h.requests.length,2)
  h.requests[1].reply([{id:'B',name:'B'}]);assert.deepEqual(plain(await b),[{id:'',name:'全部'},{id:'B',name:'B'}]);h.requests[0].reply([{id:'A',name:'A'}]);await assert.rejects(a,e=>e.code===4090)
})
test('R13 request carries absolute target and returns confirmed server state',async()=>{
  const h=apiHarness(),p=h.api.dish.update('D',{status:'on_sale'});assert.deepEqual(JSON.parse(h.requests[0].options.body),{soldOut:0});h.requests[0].reply({dishId:'D',soldOut:0,status:0});assert.equal((await p).status,'off_sale')
  const malformed=h.api.dish.update('D',{status:'sold_out'});h.requests[1].reply({dishId:'other',soldOut:1,status:1});await assert.rejects(malformed,e=>e.code===-1)
})
function dishHarness() {
  const writes=[],reads=[],toasts=[];let alive=true
  const deferred=()=>{let resolve,reject;const promise=new Promise((a,b)=>{resolve=a;reject=b});return {promise,resolve,reject}}
  const ctx={createDishSaleOperation,ref,computed,watch,onMounted(){},useRoute:()=>({query:{}}),useRouter:()=>({push(){}}),usePermissionStore:()=>({can:()=>true}),useUiStore:()=>({}),useToastStore:()=>({success:t=>toasts.push(['success',t]),error:t=>toasts.push(['error',t]),info:t=>toasts.push(['info',t])}),useContextLifetime:()=>()=>alive,PERM:{PRICE_EDIT:'dish:price:edit'},DISH_COLUMNS:[],api:{dish:{update:(id,body)=>{const d=deferred();writes.push({id,body,...d});return d.promise},state:id=>{const d=deferred();reads.push({id,...d});return d.promise}}}}
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }));vm.runInContext(script('src/pages/dish/DishPage.vue')+'\nglobalThis.sut={dishes,loading,pendingState,toggleSoldOut,verifySoldOut};',ctx)
  ctx.sut.loading.value=false;ctx.sut.dishes.value=[{id:'D',name:'Dish',status:'on_sale'}]
  return {...ctx.sut,writes,reads,toasts,leave:()=>{alive=false}}
}
test('R13 lost write response queries before next action and never reports unconfirmed success',async()=>{
  const h=dishHarness(),row=h.dishes.value[0],p=h.toggleSoldOut(row,true);assert.equal(row.status,'on_sale');assert.equal(h.toasts.length,0)
  await h.toggleSoldOut(row,true);assert.equal(h.writes.length,1);h.writes[0].reject({code:-1});await tick();assert.equal(h.reads.length,1)
  h.reads[0].resolve({id:'D',status:'sold_out'});await p;assert.equal(row.status,'sold_out');assert.equal(h.pendingState.value,null);assert.equal(h.toasts.filter(t=>t[0]==='success').length,0)
})
test('R13 failed verification remains blocked until explicit read succeeds',async()=>{
  const h=dishHarness(),row=h.dishes.value[0],p=h.toggleSoldOut(row,true);h.writes[0].reject({code:-1});await tick();h.reads[0].reject(Error('offline'));await p
  assert.equal(h.pendingState.value.state,'unknown');await h.toggleSoldOut(row,true);assert.equal(h.writes.length,1)
  const q=h.verifySoldOut();h.reads[1].resolve({id:'D',status:'on_sale'});await q;assert.equal(h.pendingState.value,null);assert.equal(row.status,'on_sale')
})
test('R13 old page response has no display or toast side effect',async()=>{
  const h=dishHarness(),row=h.dishes.value[0],p=h.toggleSoldOut(row,true);h.leave();h.writes[0].resolve({id:'D',status:'sold_out'});await p;assert.equal(row.status,'on_sale');assert.equal(h.toasts.length,0)
})
test('R12 toast API ignores unsupported undo labels and has no false action',()=>{
  const ctx={Date,setTimeout:()=>1,clearTimeout(){},defineStore:(_,definition)=>definition};vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }));vm.runInContext(strip(read('src/stores/toast.js')).replace('export const ','const ')+'\nglobalThis.sut=useToastStore;',ctx)
  const store=Object.assign(ctx.sut.state(),ctx.sut.actions);store.show({text:'Saved',actionLabel:'撤销'});assert.equal(store.current.actionLabel,undefined);assert.equal(store.current.duration,2500)
})

test('R02 accepted and ABNORMAL refunds never display completion; old success keeps duplicate protection',()=>{
  assert.match(refundState({status:0,executionPhase:'CONFIRMED',refundId:'accepted',channelStatus:'PROCESSING'}).title,/处理中/)
  assert.match(refundState({status:0,executionPhase:'CONFIRMED',channelStatus:'ABNORMAL'}).title,/需原商户处理/)
  assert.equal(refundState({status:0,executionPhase:'COMPLETED',result:{}}).recorded,false)
  const old=refundState({status:1,executionPhase:'COMPLETED'});assert.equal(old.recorded,true);assert.match(old.title,/历史渠道待核实/)
  const done=refundState({status:1,executionPhase:'COMPLETED',result:{refundNo:'R'},refundedAt:1795900000000,wxpayAmount:100,channelStatus:'SUCCESS',pointRecoveryState:'WAIVED_LEGACY'})
  assert.equal(done.title,'退款已完成');assert.equal(done.points,'历史规则无法核实，赠积分回收已豁免')
})
test('R02 refresh addresses the original refund and preserves pending plan status',async()=>{
  const h=apiHarness(),plan={refundNo:'R',orderNo:'O',tableId:'T',planVersion:1,refundAmount:100,wxpayAmount:100,storedPrincipalAmount:0,storedGiftAmount:0,pointAmount:0,cashAmount:0,executionPhase:'CONFIRMED',status:0,channelStatus:'ABNORMAL',result:null}
  const context={version:1,tenantId:'T',actorId:'1',originalShopId:'S',objectId:'T'},pending=h.api.refund.refresh(plan,context)
  assert.match(h.requests[0].url,/refund\/R\/refresh$/);assert.equal(h.requests[0].options.method,'POST');h.requests[0].reply(plan)
  const result=await pending;assert.equal(result.result,null);assert.equal(result.status,0);assert.equal(result.channelStatus,'ABNORMAL')
})

test('R13 price page uses the shared state operation without submitting unsaved prices',async()=>{
  const writes=[],reads=[],toasts=[],priceSubmissions=[];let resolveWrite,rejectWrite,resolveRead
  const ctx={createDishSaleOperation,useCandidateLoad,ref,computed,watch,nextTick:async()=>{},onMounted(){},onBeforeUnmount(){},useToastStore:()=>({success:t=>toasts.push(t),info(){},error(){}}),useBatchStore:()=>({enter(){}}),usePermissionStore:()=>({can:()=>true}),PERM:{PRICE_EDIT:'dish:price:edit'},useContextLifetime:()=>()=>true,useShopContextStore:()=>({tenantId:'T',actorId:'1',selection:{shopId:'S'},registerSwitchGuard:()=>()=>{}}),localStorage:{setItem(){},getItem:()=>null},api:{dish:{update:(id,body)=>{writes.push({id,body});return new Promise((resolve,reject)=>{resolveWrite=resolve;rejectWrite=reject})},state:id=>{reads.push(id);return new Promise(resolve=>{resolveRead=resolve})}},price:{submit:payload=>{priceSubmissions.push(payload);return {ok:true}}}}}
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }));vm.runInContext(script('src/pages/price/PricePage.vue')+'\nglobalThis.sut={dishes,draft,loading,toggleSoldOut,pendingState};',ctx)
  const p=ctx.sut;p.loading.value=false;p.dishes.value=[{id:'D',name:'Dish',price:10,status:'on_sale'}];p.draft.value={D:'99.00'}
  let action=p.toggleSoldOut(p.dishes.value[0],true);assert.equal(writes.length,1);assert.deepEqual(writes[0].body,{status:'sold_out'});resolveWrite({id:'D',status:'sold_out'});await action
  assert.equal(p.dishes.value[0].price,10);assert.equal(p.draft.value.D,'99.00');assert.equal(p.dishes.value[0].status,'sold_out')
  // This boundary is outside toggleSoldOut's try/catch. A forbidden call cannot turn itself into a passing rejection.
  assert.equal(priceSubmissions.length,0,'AD008 forbidden price.submit observed outside candidate catch after successful sale update')
  action=p.toggleSoldOut(p.dishes.value[0],false);rejectWrite({code:-1});await tick();assert.deepEqual(reads,['D']);resolveRead({id:'D',status:'on_sale'});await action;assert.equal(p.dishes.value[0].status,'on_sale');assert.equal(p.draft.value.D,'99.00')
  assert.equal(priceSubmissions.length,0,'AD008 forbidden price.submit observed outside candidate catch after readback')
})

test('R10 account page commits only successful pages and retries a failed page',async()=>{
  const requests=[];const ctx={ref,computed,watch,onMounted(){},useRoute:()=>({query:{},path:'/account'}),useRouter:()=>({replace(){}}),usePermissionStore:()=>({can:()=>true,shopScope:{mode:'ALL'}}),useUiStore:()=>({form:'desktop'}),useContextLifetime:()=>()=>true,USE_MOCK:false,api:{account:{list:params=>new Promise((resolve,reject)=>requests.push({params,resolve,reject}))}}}
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }));vm.runInContext(script('src/pages/account/AccountPage.vue')+'\nglobalThis.sut={loadPage,page,total,accounts};',ctx)
  const p=ctx.sut;let action=p.loadPage(1);requests[0].resolve(page([{id:'1'}],101));await action;assert.equal(p.total.value,101)
  action=p.loadPage(2);requests[1].reject(Error('offline'));await action;assert.equal(p.page.value,1)
  action=p.loadPage();assert.equal(requests[2].params.page,2);requests[2].resolve(page([{id:'21'}],101,2));await action;assert.equal(p.page.value,2);assert.equal(p.accounts.value[0].id,'21')
})
