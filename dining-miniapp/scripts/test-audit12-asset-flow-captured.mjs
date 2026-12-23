import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import {createAssetFlowState,loadAssetFlowPage,mapAssetFlowPage,mapAssetFlowSource,assetSourceDestination} from '../src/common/asset-flow.mjs'
const events=JSON.parse(fs.readFileSync(new URL('./fixtures/audit12-asset-flow-http.json',import.meta.url),'utf8'))
const script=fs.readFileSync(new URL('../src/api/mini.js',import.meta.url),'utf8').replace(/^import .*$/gm,'').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g,'')
// Captured backend HTTP bytes only: no live server access, identity or native claim.
test('P05 captured actual backend 20/20/5 and source responses pass current mini adapter and snapshot consumer',async()=>{
 const pages=events.filter(e=>e.response.code===0&&e.path.includes('kind=POINT')&&!e.path.includes('date')).slice(0,4)
 const ctx=vm.createContext({mapAssetFlowPage,mapAssetFlowSource,get:async(path,params,options)=>{
  assert.equal(path,'/mini/member/asset-flows');assert.equal(options.retryAuth,false)
  const captured=pages.shift(),url=new URL(captured.path,'https://fixture.invalid')
  assert.equal(params.kind,url.searchParams.get('kind'));assert.equal(params.page,Number(url.searchParams.get('page')||1))
  for(const name of ['snapshotMaxId','cursorBeforeId'])assert.equal(params[name]??null,url.searchParams.get(name))
  return captured.response.data
 }})
 vm.runInContext(script+';globalThis.api={getAssetFlows}',ctx)
 const state=createAssetFlowState('POINT'),args={read:ctx.api.getAssetFlows,context:()=> 'captured-member'}
 await loadAssetFlowPage(state,args);assert.equal(state.records.length,20)
 await loadAssetFlowPage(state,args);assert.equal(state.records.length,40)
 await loadAssetFlowPage(state,args);assert.equal(state.records.length,45)
 assert.equal(state.hasMore,false);assert.equal(state.total,45)
 const sourceEvents=events.filter(e=>e.response.code===0&&e.path.includes('/source'))
 assert.equal(sourceEvents.length,2)
 for(const [index,row] of [state.records[20],state.records[40]].entries()){
  const event=sourceEvents[index];assert.ok(event.path.includes('/'+row.flowId+'/source'))
  const source=mapAssetFlowSource(event.response.data);assert.equal(source.canOpen,true)
  assert.equal(assetSourceDestination(source),'/pages/order/index?orderNo='+encodeURIComponent(source.orderNo))
 }
 await loadAssetFlowPage(state,{...args,refresh:true});assert.equal(state.total,46);assert.equal(state.totalChanged,true)
})
test('P05 captured four-kind, true empty and ownership rejection keep server meaning',()=>{
 for(const event of events){
  if(event.response.code!==0)continue
  const url=new URL(event.path,'https://fixture.invalid'),kind=url.searchParams.get('kind')
  if(kind){const page=mapAssetFlowPage(event.response.data,kind);assert.equal(page.total,event.response.data.total);assert.equal(page.records.length,event.response.data.records.length)}
 }
 assert.ok(events.some(e=>e.response.code===404&&e.path.endsWith('/source')))
 assert.ok(events.some(e=>e.response.code===0&&e.response.data?.total===0))
 const recharge=events.find(e=>e.response.data?.records?.some(r=>r.source.type==='RECHARGE'))
 assert.ok(recharge);const row=recharge.response.data.records.find(r=>r.source.type==='RECHARGE')
 assert.ok(assetSourceDestination(mapAssetFlowSource(row.source)).startsWith('/pages/stored/index?rechargeNo='))
})
