import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { parse } from '@vue/compiler-sfc'
import { compile } from '@vue/compiler-dom'
import * as flows from '../src/common/asset-flow.mjs'
const read=p=>fs.readFileSync(new URL('../src/'+p,import.meta.url),'utf8')
const strip=s=>s.replace(/^import .*$/gm,'').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g,'')
const flush=()=>new Promise(r=>setImmediate(r))
const clone=v=>JSON.parse(JSON.stringify(v))
const offset=9007199254741000n
const flowId=n=>String(offset+BigInt(n))
const source=(type='ORDER',canOpen=true)=>({type,businessNo:'unprefixed-source',canOpen,reason:canOpen?'本人来源':'无原店访问权限',orderNo:type==='ORDER'||type==='REFUND'?'authorized-order':null})
function record(n,kind='POINT',src=source()) {return {flowId:flowId(n),kind,bizType:1,bizNo:'NOT-A-ROUTE',occurredAt:'2026-12-01T08:30:00+08:00',amount:n===21?-100:100,beforeBalance:1000,afterBalance:n===21?900:1100,unit:['PRINCIPAL','GIFT'].includes(kind)?'FEN':kind,remark:'会员本人资产记录 '+n,source:src}}
function harness(kind='POINT'){
 let who={token:'A',epoch:1},verified={version:1};const listeners=[],customerListeners=[],requests=[],navigation=[]
 const shop=Vue.reactive({shopId:'1001',shopEpoch:0}),rows=Array.from({length:45},(_,i)=>record(45-i,kind))
 let failPage=0,holdPage=0,releasePage,sourceReply=source(),holdSource=false,releaseSource
 const ctx=vm.createContext({...flows,USE_MOCK:false,mapStores:()=>({}),useShopStore:()=>shop,
  captureMiniIdentity:()=>({...who}),currentCustomerIdentity:()=>verified,
  onMiniIdentityChange:fn=>{listeners.push(fn);return()=>{}},onCustomerIdentityChange:fn=>{customerListeners.push(fn);return()=>{}},
  uni:{navigateTo:v=>navigation.push(v.url)},
  get:async(path,params,options)=>{
   requests.push({path,params:clone(params),options:clone(options)})
   if(path.endsWith('/source')){if(holdSource)return new Promise(r=>releaseSource=r);return sourceReply}
   if(holdPage===params.page){await new Promise(r=>releasePage=r)}
   if(failPage===params.page)throw {code:5000,msg:'第二页暂不可读'}
   const snapshot=params.snapshotMaxId||rows[0]?.flowId||'0'
   const all=rows.filter(r=>BigInt(r.flowId)<=BigInt(snapshot))
   const eligible=all.filter(r=>!params.cursorBeforeId||BigInt(r.flowId)<BigInt(params.cursorBeforeId))
   const batch=eligible.slice(0,20)
   return {page:params.page,pageSize:20,total:all.length,snapshotMaxId:snapshot,nextCursor:batch.at(-1)?.flowId||null,hasMore:eligible.length>20,records:batch}
  }})
 vm.runInContext(strip(read('api/mini.js'))+';globalThis.api={getAssetFlows,getAssetFlowSource}',ctx)
 const descriptor=parse(read('components/asset-flow-list.vue')).descriptor
 vm.runInContext(strip(descriptor.script.content).replace('export default','globalThis.definition='),ctx)
 const def=ctx.definition,p=Vue.reactive({kind,active:true,...def.data.call({kind}),shopStore:shop})
 for(const [name,method] of Object.entries(def.methods))p[name]=method.bind(p)
 for(const [name,get] of Object.entries(def.computed))Object.defineProperty(p,name,{get:get.bind(p)})
 const render=new Function('Vue',compile(descriptor.template.content,{mode:'function',prefixIdentifiers:true,isCustomElement:()=>true}).code)(Vue)
 def.mounted.call(p)
 return {p,def,render,rows,requests,navigation,ctx,shop,async ready(){await flush()},fail:n=>failPage=n,
  hold:n=>holdPage=n,release:()=>{holdPage=0;releasePage()},source:s=>sourceReply=s,holdSource:()=>holdSource=true,releaseSource:s=>releaseSource(s),
  identity(){who={token:'A',epoch:who.epoch+2};listeners.forEach(fn=>fn())},member(){verified={version:verified.version+1};customerListeners.forEach(fn=>fn())}}
}
function nodes(n){return n&&typeof n==='object'?[n,...(Array.isArray(n.children)?n.children.flatMap(nodes):[])]:[]}
const button=(h,text)=>nodes(h.render(h.p,[])).find(n=>n.type==='button'&&n.children===text)
const captions=h=>nodes(h.render(h.p,[])).filter(n=>typeof n.children==='string').map(n=>n.children).join('\n')
for(const kind of ['POINT','GROWTH','PRINCIPAL','GIFT'])test('P05 actual API/component 45 rows 20/20/5, cursor preserved as string and correct '+kind+' unit',async()=>{
 const h=harness(kind);await h.ready();assert.equal(h.p.flow.records.length,20)
 await button(h,'加载更多明细').props.onClick();assert.equal(h.p.flow.records.length,40)
 await button(h,'加载更多明细').props.onClick();assert.equal(h.p.flow.records.length,45);assert.equal(h.p.flow.hasMore,false)
 const calls=h.requests.filter(r=>r.path==='/mini/member/asset-flows')
 assert.deepEqual(calls.map(r=>r.params.page),[1,2,3]);assert.equal(calls[1].params.cursorBeforeId,flowId(26));assert.equal(calls[2].params.cursorBeforeId,flowId(6))
 assert.equal(h.p.flow.records[0].flowId,flowId(45));assert.equal(calls[1].params.snapshotMaxId,flowId(45))
 const text=captions(h);assert.ok(text.includes(kind==='POINT'?'100 积分':kind==='GROWTH'?'100 成长值':'¥1.00'))
 if(kind==='POINT'||kind==='GROWTH')assert.ok(!text.includes('¥'))
 await h.p.loadMore();assert.equal(h.requests.length,3)
})
test('P05 actual failed second page keeps 20 records and exact cursor for retry; duplicate bottom is single-flight',async()=>{
 const h=harness();await h.ready();h.fail(2);await h.p.loadMore()
 assert.equal(h.p.flow.status,'ERROR');assert.equal(h.p.flow.records.length,20);assert.equal(h.p.flow.page,1)
 const failed=clone(h.requests.at(-1).params);h.fail(0);h.hold(2)
 const a=button(h,'重试本页').props.onClick(),b=h.p.loadMore();await flush();assert.equal(h.requests.length,3)
 h.release();await Promise.all([a,b]);assert.equal(h.p.flow.records.length,40)
 assert.deepEqual(h.requests.at(-1).params,failed)
})
test('P05 new flow stays outside old snapshot; refresh opens new upper bound and reveals changed total',async()=>{
 const h=harness();await h.ready();h.rows.unshift(record(46));await h.p.loadMore();await h.p.loadMore()
 assert.equal(h.p.flow.records.length,45);assert.equal(h.p.flow.total,45)
 await button(h,'刷新明细').props.onClick();assert.equal(h.p.flow.records[0].flowId,flowId(46));assert.equal(h.p.flow.total,46)
 assert.ok(captions(h).includes('流水总数有变化'));assert.equal(h.requests.at(-1).params.snapshotMaxId,undefined)
})
for(const change of ['identity','member','shop','hide'])test('P05 pending second page/source is discarded on '+change,async()=>{
 const h=harness();await h.ready();h.hold(2);const request=h.p.loadMore();await flush();h.holdSource();const sourceRequest=h.p.openSource(h.p.flow.records[0]);await flush()
 if(change==='identity')h.identity();if(change==='member')h.member();if(change==='shop'){h.shop.shopEpoch++;h.def.watch.shopContext.call(h.p)}
 if(change==='hide'){h.p.active=false;h.def.watch.active.call(h.p,false)}
 h.release();h.releaseSource(source());await Promise.all([request,sourceRequest]);await flush()
 assert.equal(h.navigation.length,0);assert.ok(h.p.flow.records.length<=20)
})
for(const [type,expected] of [['ORDER','/pages/order/index?orderNo=authorized-order'],['REFUND','/pages/order/index?orderNo=authorized-order'],['RECHARGE','/pages/stored/index?rechargeNo=unprefixed-source'],['ASSET_ADJUSTMENT',null],['NONE',null]])test('P05 actual source action uses authorized '+type+' and never bizNo prefix',async()=>{
 const h=harness();await h.ready();await h.p.loadMore();await h.p.loadMore()
 const s=source(type,type!=='NONE');h.source(s)
 const actions=nodes(h.render(h.p,[])).filter(n=>n.type==='button'&&n.children==='查看来源')
 await actions[20].props.onClick();assert.equal(h.requests.at(-1).path,`/mini/member/asset-flows/POINT/${flowId(25)}/source`)
 assert.deepEqual(h.navigation,expected?[expected]:[])
 await actions[40].props.onClick();assert.equal(h.requests.at(-1).path,`/mini/member/asset-flows/POINT/${flowId(5)}/source`)
 if(type==='ASSET_ADJUSTMENT'){assert.ok(captions(h).includes('unprefixed-source'));assert.ok(captions(h).includes('变动前'));assert.ok(!captions(h).includes('/admin/'))}
})
test('P05 source permission revocation keeps readable explanation, error retries same flow, no navigation',async()=>{
 const h=harness();await h.ready();h.source(source('ORDER',false));await h.p.openSource(h.p.flow.records[0])
 assert.equal(h.navigation.length,0);assert.ok(captions(h).includes('无原店访问权限'))
 h.source({type:'ORDER',canOpen:true,businessNo:'x'});await h.p.openSource(h.p.flow.records[0])
 assert.ok(h.p.sourceError);assert.ok(button(h,'重试来源读取'))
})
test('P05 date validation sends paired filters and empty response remains a real empty state',async()=>{
 const h=harness();await h.ready();const previous=h.requests.length
 h.p.dateStart='2026-12-01';await h.p.applyDates();assert.equal(h.requests.length,previous);assert.ok(h.p.filterError)
 h.p.dateEnd='2026-12-01';h.rows.splice(0);await h.p.applyDates()
 assert.equal(h.requests.at(-1).params.dateStart,'2026-12-01');assert.equal(h.requests.at(-1).params.dateEnd,'2026-12-01')
 assert.equal(h.p.flow.total,0);assert.ok(captions(h).includes('当前范围暂无流水'))
 await h.p.clearDates();assert.equal(h.requests.at(-1).params.dateStart,undefined)
})
test('P05 helper deduplicates flowId and exposes total changes without computing cursor from count',async()=>{
 const state=flows.createAssetFlowState('POINT'),pages=[
 {page:1,pageSize:20,total:3,snapshotMaxId:flowId(3),nextCursor:flowId(2),hasMore:true,records:[record(3),record(2)]},
 {page:2,pageSize:20,total:4,snapshotMaxId:flowId(3),nextCursor:flowId(1),hasMore:false,records:[record(2),record(1)]}]
 const read=async()=>pages.shift();await flows.loadAssetFlowPage(state,{read,context:()=> 'A'});await flows.loadAssetFlowPage(state,{read,context:()=> 'A'})
 assert.equal(state.records.length,3);assert.equal(state.total,4);assert.equal(state.totalChanged,true);assert.equal(state.nextCursor,flowId(1))
})
test('P05 current page templates bind new component kinds, active lifecycle and actual onReachBottom',()=>{
 for(const [name,kind] of [['point','POINT'],['growth','GROWTH'],['stored','PRINCIPAL']]){
  const source=read(`pages/${name}/index.vue`),d=parse(source).descriptor;assert.deepEqual(parse(source).errors,[])
  const context={AssetFlowList:{},AssetResource:{},mapStores:()=>({}),useMemberStore(){},fmtFen(){},FEATURES:{},USE_MOCK:false}
  const definition=new Function(...Object.keys(context),strip(d.script.content).replace('export default','return'))(...Object.values(context))
  let called=0;definition.onReachBottom.call({$refs:{assetFlows:{loadMore(){called++}}}});assert.equal(called,1)
  assert.ok(d.template.content.includes('ref="assetFlows"'));assert.ok(d.template.content.includes(':active="flowActive"'))
  assert.ok(name==='stored'?d.template.content.includes("flowKind = 'GIFT'"):d.template.content.includes(`kind="${kind}"`))
  assert.ok(!d.script.content.includes('api.getPointFlow(')&&!d.script.content.includes('api.getGrowthFlow(')&&!d.script.content.includes('api.getStoredFlow('))
 }
})
