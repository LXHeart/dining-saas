import test from 'node:test'
import assert from 'node:assert/strict'
import { nextTick } from 'vue'
import { collectPages } from '../src/utils/pagination.js'
import { refundState, storedRefundState, storedRefundSegmentText } from '../src/utils/refundState.js'
import { apiHarness, harness, page, plain, tick, storage } from './qa-admin-r1-harness.mjs'

// Expected values come from IF010 and IF002 v1.3.0, not candidate constants or author assertions.
const categories = [{id:'90071992547409941',name:'同名'},{id:'90071992547409942',name:'同名'},{id:'all-real-id',name:'全部'}]
test('QA-AD002 API preserves distinct IDs, real 全部, filtered totals and page parameters', async () => {
  const h=apiHarness()
  for (const [categoryId,total,number] of [[categories[1].id,81,5],['all-real-id',3,1],['',140,7]]) {
    const start=h.requests.length, pending=h.api.dish.page({categoryId,page:number,pageSize:20,keyword:'独立',saleState:'sold_out'}), cats=h.api.dish.categories()
    assert.equal(h.requests.length,start+1)
    h.requests[start].reply(categories);await tick()
    const request=h.requests[start+1], params=new URL(request.url,'http://qa').searchParams
    assert.equal(params.get('categoryId'),categoryId||null);assert.equal(params.get('page'),String(number));assert.equal(params.get('pageSize'),'20')
    assert.equal(params.get('keyword'),'独立');assert.equal(params.get('saleState'),'sold_out')
    request.reply(page([{id:'dish-'+number,name:'独立',categoryId:categoryId||categories[0].id,status:1,soldOut:1}],total,number,20))
    const result=await pending
    assert.equal(result.total,total);assert.equal(result.page,number);assert.equal(result.records[0].categoryId,categoryId||categories[0].id)
    assert.deepEqual(plain(await cats),[{id:'',name:'全部'},...categories])
  }
})
test('QA-AD002 DishPage clears filters to page 1 and preserves subsequent selected category IDs', async () => {
  const calls=[],h=harness({useRoute:()=>({query:{}}),useRouter:()=>({push(){}}),usePermissionStore:()=>({can:()=>true}),useUiStore:()=>({}),useToastStore:()=>({}),useContextLifetime:()=>()=>true,
    PERM:{PRICE_EDIT:'edit'},DISH_COLUMNS:[],api:{dish:{categories:async()=>[{id:'',name:'全部'},...categories],
      page:async params=>{calls.push(plain(params));return page([{id:'later',categoryId:params.categoryId}],81,params.page,20)}}}})
  const p=h.load('src/pages/dish/DishPage.vue','load,activeCategory,keyword,onlySoldOut,clearFilters,page,total,dishes')
  p.activeCategory.value=categories[1].id;await nextTick();await tick();await p.load(5)
  assert.equal(calls.at(-1).categoryId,categories[1].id);assert.equal(calls.at(-1).page,5);assert.equal(p.total.value,81)
  p.activeCategory.value='all-real-id';await nextTick();await tick();assert.equal(calls.at(-1).categoryId,'all-real-id')
  p.clearFilters();await nextTick();await tick();assert.deepEqual(calls.at(-1),{page:1,pageSize:20,keyword:'',categoryId:'',saleState:''})
  assert.equal(p.page.value,1)
})
test('QA-AD009 two-page batches and record batches both reach a real last-page ID', async () => {
  for (const limits of [{maxPages:2,maxRecords:100},{maxPages:100,maxRecords:2}]) {
    const calls=[],pauses=[]
    const rows=await collectPages(async({page:p})=>{calls.push(p);return page([{id:`object-${p}`}],5,p,1)},
      {...limits,onContinue:progress=>{pauses.push({...progress});return true}})
    assert.deepEqual(calls,[1,2,3,4,5]);assert.deepEqual(rows.map(x=>x.id),['object-1','object-2','object-3','object-4','object-5'])
    assert.deepEqual(pauses,[{loaded:2,total:5,nextPage:3},{loaded:4,total:5,nextPage:5}])
  }
})
test('QA-AD009 cancellation exposes no partial result and retries from page 1', async () => {
  const h=harness(), loader=h.ctx.makeCandidateLoad(()=>true),calls=[];let exposed=[]
  const run=loader.run(async options=>{const rows=await collectPages(async({page:p})=>{calls.push(p);return page([{id:`id-${p}`}],3,p,1)},
    {...options,maxPages:1});options.checkActive();exposed=rows})
  await tick();assert.equal(loader.state.value.phase,'waiting');assert.equal(loader.state.value.loaded,1);assert.deepEqual(exposed,[])
  loader.cancel();await run;assert.equal(loader.state.value.phase,'cancelled');assert.deepEqual(calls,[1]);assert.deepEqual(exposed,[])
  const retry=loader.continueLoad();await tick();assert.deepEqual(calls,[1,1]);assert.equal(loader.state.value.phase,'waiting')
  loader.continueLoad();await tick();assert.equal(loader.state.value.phase,'waiting');loader.continueLoad();await retry
  assert.equal(loader.state.value.phase,'done');assert.deepEqual(exposed.map(x=>x.id),['id-1','id-2','id-3']);assert.deepEqual(calls,[1,1,2,3])
})
test('QA-AD009 inflight cancel and queued reload discard old response before the fresh fetch', async () => {
  const h=harness(),loader=h.ctx.makeCandidateLoad(()=>true),calls=[];let exposed=[],resolveFirst
  const running=loader.run(async options=>{const rows=await collectPages(async({page:p})=>{calls.push(p);return calls.length===1?new Promise(resolve=>{resolveFirst=resolve}):page([{id:'new'}],1,p)},options);options.checkActive();exposed=rows})
  loader.cancel();loader.continueLoad();assert.deepEqual(calls,[1]);resolveFirst(page([{id:'old'}],1));await running
  assert.deepEqual(calls,[1,1]);assert.deepEqual(exposed.map(x=>x.id),['new']);assert.equal(loader.state.value.phase,'done')
})
test('QA-AD009 network failure is observable and manual retry completes from page 1', async () => {
  const h=harness(),loader=h.ctx.makeCandidateLoad(()=>true),calls=[];let first=true,exposed=[]
  const task=async options=>{const rows=await collectPages(async({page:p})=>{calls.push(p);if(first){first=false;throw Error('qa-network-outage')}return page([{id:'retry-id'}],1,p)},options);exposed=rows}
  await loader.run(task);assert.equal(loader.state.value.phase,'error');assert.equal(loader.state.value.error,'qa-network-outage');assert.deepEqual(exposed,[])
  await loader.continueLoad();assert.deepEqual(calls,[1,1]);assert.equal(loader.state.value.phase,'done');assert.equal(exposed[0].id,'retry-id')
})
test('QA-AD009 malformed metadata, empty tail, duplicate IDs and page/total drift never yield partial candidates', async () => {
  const cases=[
    {label:'missing-meta',fetch:async()=>({records:[{id:'a'}]}),message:/分页信息不完整/,pages:[1]},
    {label:'empty-tail',fetch:async({page:p})=>page(p===1?[{id:'a'}]:[],2,p),message:/未完整/,pages:[1,2]},
    {label:'duplicate',fetch:async({page:p})=>page([{id:'a'}],2,p),message:/列表已变化/,pages:[1,2]},
    {label:'total-drift',fetch:async({page:p})=>page([{id:String(p)}],p===1?3:4,p),message:/列表已变化/,pages:[1,2]},
    {label:'page-drift',fetch:async({page:p})=>page([{id:String(p)}],3,p+1),message:/列表已变化/,pages:[1]},
  ]
  for(const c of cases){const calls=[];let exposed=null;await assert.rejects(async()=>{exposed=await collectPages(params=>{calls.push(params.page);return c.fetch(params)})},c.message,c.label);assert.equal(exposed,null,c.label);assert.deepEqual(calls,c.pages,c.label)}
})
test('QA-AD009 old identity cannot fetch a later batch or publish an in-flight response', async () => {
  const h=apiHarness({collectPages:(fetch,options)=>collectPages(fetch,{...options,maxPages:1})});let decide
  const pending=h.api.price.list({onContinue:()=>new Promise(resolve=>{decide=resolve})})
  h.requests[0].reply(categories);h.requests[1].reply(page([{id:'old',categoryId:categories[0].id,price:100,status:1}],2,1));await tick();assert.equal(h.requests.length,2)
  h.configureShopContext({tenantId:'qa-tenant',actorId:'other-actor',shopId:'qa-shop',mode:'SHOP',optionsState:'READY'})
  decide(true);await assert.rejects(pending,error=>error.code===4090);assert.equal(h.requests.length,2)
  const second=h.api.price.list();assert.equal(h.requests.length,4)
  h.requests[2].reply(categories);h.configureShopContext({tenantId:'qa-tenant',actorId:'third-actor',shopId:'qa-shop',mode:'SHOP',optionsState:'READY'})
  h.requests[3].reply(page([{id:'stale'}],1));await assert.rejects(second,error=>error.code===4090)
})
test('QA-AD009 actual PricePage and API logic can continue, search and send a later-page ID', async () => {
  const h=apiHarness({collectPages:(fetch,options)=>collectPages(fetch,{...options,maxPages:1}),useToastStore:()=>({success(){},info(){},error(){}}),
    useBatchStore:()=>({}),usePermissionStore:()=>({can:()=>true}),PERM:{PRICE_EDIT:'edit'},useContextLifetime:()=>()=>true,
    useShopContextStore:()=>({tenantId:'qa-tenant',actorId:'qa-actor',selection:{shopId:'qa-shop'},registerSwitchGuard:()=>()=>{}})})
  const p=h.load('src/pages/price/PricePage.vue','dishes,rows,draft,keyword,candidates,loading,toggleSoldOut')
  const loading=h.mounted.at(-1)();h.requests[0].reply(categories)
  h.requests[1].reply(page([{id:'first',name:'早页',categoryId:categories[0].id,price:1000,status:1}],3,1));await tick()
  assert.equal(p.candidates.state.value.phase,'waiting');assert.equal(p.loading.value,true);assert.equal(p.dishes.value.length,0)
  p.candidates.continueLoad();await tick();h.requests[2].reply(page([{id:'second',name:'中页',categoryId:categories[0].id,price:1000,status:1}],3,2));await tick()
  p.candidates.continueLoad();await tick();h.requests[3].reply(page([{id:'last-real-id',name:'后页目标',categoryId:categories[1].id,price:1000,status:1}],3,3));await loading
  assert.equal(p.candidates.state.value.phase,'done');assert.equal(p.dishes.value.length,3)
  p.keyword.value='后页目标';assert.deepEqual(plain(p.rows.value.map(x=>x.id)),['last-real-id']);p.draft.value={'last-real-id':'99.00'}
  const sale=p.toggleSoldOut(p.rows.value[0],true),request=h.requests[4]
  assert.match(request.url,/\/admin\/dish\/last-real-id\/sold-out$/);assert.deepEqual(JSON.parse(request.options.body),{soldOut:1})
  request.reply({dishId:'last-real-id',soldOut:1,status:1});await sale
  assert.equal(p.rows.value[0].status,'sold_out');assert.equal(p.rows.value[0].price,10);assert.equal(p.draft.value['last-real-id'],'99.00');assert.equal(h.requests.length,5)
})

const orderDone={refundNo:'original-refund',orderNo:'order',tableId:'table',status:1,executionPhase:'COMPLETED',wxpayAmount:300,refundedAt:'2026-11-28T20:30:00+08:00',result:{refundNo:'original-refund'},channelStatus:'SUCCESS'}
test('QA-AD003 order historical evidence never becomes credible success from old result/date alone',()=>{
  for(const channelStatus of ['LEGACY_UNVERIFIED',null,undefined]){const actual=refundState({...orderDone,channelStatus});assert.equal(actual.recorded,true);assert.equal(actual.confirmed,false);assert.equal(actual.needsReview,true);assert.match(actual.title,/历史渠道待核实/);assert.doesNotMatch(actual.title,/退款已完成/)}
  assert.equal(refundState(orderDone).confirmed,true);assert.equal(refundState({...orderDone,wxpayAmount:0,channelStatus:null}).confirmed,true)
  for(const [channelStatus,pattern] of [['PROCESSING',/处理中/],['ABNORMAL',/异常.*处理/]]) {const actual=refundState({...orderDone,status:0,executionPhase:'CONFIRMED',channelStatus,result:null,refundedAt:null});assert.equal(actual.confirmed,false);assert.match(actual.title,pattern)}
  const closed=refundState({...orderDone,status:2,executionPhase:'FAILED',channelStatus:'CLOSED',result:null,refundedAt:null});assert.equal(closed.confirmed,false);assert.match(closed.title,/终止/)
})
test('QA-AD003 stored parent/segments distinguish NULL, PROCESSING, ABNORMAL and success plus CLOSED',()=>{
  const good={refundNo:'stored-original',state:'COMPLETED',status:1,channelStatus:'SUCCESS',segments:[{seq:1,amount:100,status:1,channelStatus:'SUCCESS'},{seq:2,amount:200,status:1,channelStatus:'SUCCESS'}]}
  for(const value of [{...good,channelStatus:'LEGACY_UNVERIFIED'},{...good,segments:[{seq:1,amount:300,status:null,channelStatus:null}]}]){const actual=storedRefundState(value);assert.equal(actual.confirmed,false);assert.equal(actual.terminal,false);assert.equal(actual.needsReview,true);assert.match(actual.title,/历史渠道待核实/)}
  assert.equal(storedRefundState(good).confirmed,true);assert.equal(storedRefundState(good).terminal,true)
  for(const [segment,text] of [[{status:null},'历史证据缺失'],[{status:0,channelStatus:'PROCESSING'},'处理中'],[{status:0,channelStatus:'ABNORMAL'},'渠道异常，需处理'],[{status:1,channelStatus:'SUCCESS'},'已成功'],[{status:2,channelStatus:'CLOSED'},'已终止']])assert.equal(storedRefundSegmentText(segment),text)
  const partial={...good,state:'FAILED',status:2,channelStatus:'CLOSED',segments:[good.segments[0],{...good.segments[1],status:2,channelStatus:'CLOSED'}]}
  assert.match(storedRefundState(partial).title,/失败.*已成功分段不会重复退款/);assert.equal(storedRefundState(partial).confirmed,false);assert.equal(storedRefundState(partial).terminal,true)
})
test('QA-AD003 actual RefundPage preserves legacy plan, history text and recovery without next/finish/apply',async()=>{
  const saved=[],cleared=[],queries=[],refreshes=[],writes=[],route={params:{id:'table'},query:{}},legacy={...orderDone,channelStatus:'LEGACY_UNVERIFIED'}
  const operation={kind:'refund',version:3,key:'original-key',tableId:'table',requests:[{idemKey:'first'},{idemKey:'second'}],index:0,completed:[],plan:legacy,context:{originalShopId:'qa-shop'}}
  const h=harness({useRoute:()=>route,useRouter:()=>({replace:async next=>{route.query=next.query}}),usePermissionStore:()=>({can:()=>true,user:{merchantId:'qa-tenant',id:'qa-actor'}}),
    useToastStore:()=>({error(){}}),useContextLifetime:()=>()=>true,useShopContextStore:()=>({label:'原店'}),PERM:{REFUND:'refund',PRICE_EDIT:'edit'},
    readOperation:()=>plain(operation),saveOperation:(key,value)=>saved.push({key,value:plain(value)}),clearOperation:key=>cleared.push(key),moneyToFen:x=>Number(x)*100,
    api:{context:{verifyTable:async()=>({}),bindOperation:async op=>op},refund:{plans:async()=>page([legacy],1,1,20),query:async no=>{queries.push(no);return legacy},refresh:async plan=>{refreshes.push(plan.refundNo);return legacy},preparePlan:async op=>{writes.push(op)}}}})
  const p=h.load('src/pages/table/RefundPage.vue','operation,outcome,pendingPlans,finish,nextRefund,queryChannel,phaseVerified')
  await h.mounted[0]();assert.equal(p.phaseVerified.value,true);assert.equal(p.outcome.value.confirmed,false)
  assert.match(refundState(p.pendingPlans.value[0]).title,/历史渠道待核实/)
  await p.finish();await p.nextRefund();await p.queryChannel()
  assert.deepEqual(cleared,[]);assert.deepEqual(writes,[]);assert.deepEqual(queries,['original-refund']);assert.deepEqual(refreshes,['original-refund'])
  assert.equal(p.operation.value.index,0);assert.equal(p.operation.value.key,'original-key');assert.equal(saved.at(-1).value.plan.refundNo,'original-refund')
})
test('QA-AD003 actual MemberPage persists query-only legacy intent across recreation and 404',async()=>{
  const session=storage(),writes=[],queries=[],intent={requestId:'original-request',memberId:'member',refundAmount:300,reason:'原退款'},key='dining_member_refund:qa-tenant:qa-actor'
  const legacy={refundNo:'stored-original',status:1,state:'COMPLETED',channelStatus:'LEGACY_UNVERIFIED',segments:[{seq:1,amount:300,status:null}]}
  const create=()=>{const h=harness({sessionStorage:session,useRoute:()=>({query:{}}),useRouter:()=>({replace:async()=>{},push:async()=>{}}),getToken:()=> 'fixed-token',usePermissionStore:()=>({can:()=>true,user:{merchantId:'qa-tenant',id:'qa-actor'},shopScope:{mode:'ALL'}}),
    api:{account:{memberList:async()=>page([],0,1,20),memberStoredRefund:async(...args)=>{writes.push(args)},memberStoredRefundResult:async(...args)=>{queries.push(args);throw {code:404}}}}})
    return {h,p:h.load('src/pages/member/MemberPage.vue','pending,outcome,applyResult,submitRefund,queryRefund,restore,resultText,segmentText,refundError')}}
  let {p}=create();p.pending.value=plain(intent);p.applyResult(legacy)
  assert.match(p.resultText.value,/历史渠道待核实/);assert.equal(p.segmentText(legacy.segments[0]),'历史证据缺失')
  const persisted=JSON.parse(session.getItem(key));assert.deepEqual(persisted,{...intent,queryOnly:true,refundNo:'stored-original'})
  await p.submitRefund(true);assert.deepEqual(writes,[])
  ;({p}=create());await p.restore();assert.deepEqual(queries,[['member','original-request']]);assert.match(p.refundError.value,/不能据此判断未受理/)
  await p.submitRefund(true);assert.deepEqual(writes,[]);assert.deepEqual(JSON.parse(session.getItem(key)),persisted);assert.equal(p.pending.value.requestId,'original-request')
})
