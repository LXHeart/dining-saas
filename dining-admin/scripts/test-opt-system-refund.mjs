import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import * as Vue from 'vue'
import {parse,compileScript} from '@vue/compiler-sfc'
import * as model from '../src/pages/exceptions/model.js'
import {apiHarness, storage, plain} from './qa-admin-r1-harness.mjs'

const read = name => fs.readFileSync(new URL('../src/pages/exceptions/'+name,import.meta.url),'utf8')
const settle = async () => { for(let i=0;i<45;i++) {await Promise.resolve();await Vue.nextTick()} }
const deferred = () => {let resolve,reject; const promise=new Promise((a,b)=>{resolve=a;reject=b});return{resolve,reject,promise}}
const source = (no='R1',id='10') => ({sourceType:'REFUND_PLAN',sourceId:id,sourceVersion:'v1',businessNo:no,caseNo:'EC1',unknownFacts:[],allowedActions:[{action:'OPEN_SYSTEM_REFUND',method:'GET',path:`/admin/refund/system/${no}`,businessNo:no,planVersion:1,presentation:'INLINE_SYSTEM_PLAN'}],originalPlan:{refundAmount:99999999}})
const plan = (no='R1',extra={}) => ({refundNo:no,orderNo:'O1',origin:'SYSTEM_LATE_PAYMENT',originLabel:'迟到支付自动补偿',planVersion:1,executionPhase:'CONFIRMED',status:0,refundAmount:500,wxpayAmount:500,storedPrincipalAmount:0,storedGiftAmount:0,pointAmount:0,cashAmount:0,channelStatus:'UNKNOWN',blockedReasons:[],allowedActions:[{action:'GET',method:'GET',path:`/admin/refund/system/${no}`},{action:'REFRESH',method:'POST',path:`/admin/refund/system/${no}/refresh`},{action:'RECOVER',method:'POST',path:`/admin/refund/system/${no}/recover`,planVersion:1}],...extra})
function hostNode(type,text='') {return{type,text,children:[],props:{},style:{},parent:null,focus(){},addEventListener(){},removeEventListener(){},tagName:type.toUpperCase()}}
const renderer=Vue.createRenderer({createElement:tag=>hostNode(tag),createText:text=>hostNode('#text',text),createComment:text=>hostNode('#comment',text),setText:(n,t)=>{n.text=t},setElementText:(n,t)=>{n.children=[];n.text=t},parentNode:n=>n.parent,nextSibling:n=>n.parent?.children[n.parent.children.indexOf(n)+1]||null,patchProp:(n,k,old,v)=>{n.props[k]=v},insert(n,p,a){if(n.parent){const i=n.parent.children.indexOf(n);if(i>=0)n.parent.children.splice(i,1)}n.parent=p;const i=a?p.children.indexOf(a):-1;i<0?p.children.push(n):p.children.splice(i,0,n)},remove(n){if(n.parent){const i=n.parent.children.indexOf(n);if(i>=0)n.parent.children.splice(i,1);n.parent=null}}})
const text=n=>n.type==='#comment'?'':n.text+n.children.map(text).join('')
const nodes=n=>[n,...n.children.flatMap(nodes)]
function compiled(file,deps) {
  let code=compileScript(parse(read(file)).descriptor,{id:file,inlineTemplate:true}).content
  code=code.replace(/import\s+\{([^}]+)\}\s+from\s+["']vue["'];?/g,(_,names)=>`const {${names.replace(/\bas\b/g,':')}}=Vue;`)
    .replace(/^import\s.*from\s+['"][^'"]+['"];?\s*$/gm,'').replace(/^import\s+['"][^'"]+['"];?\s*$/gm,'').replace('export default','return')
  return new Function('Vue',...Object.keys(deps),code)(Vue,...Object.values(deps))
}
function mount(custom={}) {
  const calls=[],local=custom.storage||storage(),identity=Vue.reactive({tenant:'t1',refund:true,revision:1}),route=Vue.reactive({params:{sourceType:'REFUND_PLAN',sourceId:'10',caseNo:'EC1'},query:{},fullPath:'/exception-sources/REFUND_PLAN/10'})
  let currentSource=custom.source||source(),currentPlan=custom.plan||plan()
  const transport=async(url,options)=>{
    calls.push({url,method:options.method,body:options.body ? JSON.parse(options.body):undefined})
    let result
    if(custom.respond) result=await custom.respond(url,options,{source:currentSource,plan:currentPlan,calls})
    if(result===undefined) result=url.includes('/exception-sources/')?currentSource:url==='/admin/exceptions/EC1'?{caseNo:'EC1',version:1,status:'OPEN',episode:1,source:currentSource,timeline:[],canClose:false,notices:[]}:currentPlan
    return{status:200,json:async()=>result?.envelope || ({code:0,data:plain(result)})}
  }
  const adapter=apiHarness({fetch:transport})
  const context={api:adapter.api.exceptions,platform:false,actorType:'ADMIN',actorId:()=> '1',identity:()=>`ADMIN:${identity.tenant}:1`,snapshot:()=>JSON.stringify(identity),can:key=>key==='refund'?identity.refund:['view','source'].includes(key),selectedShop:()=> '1',shops:{}}
  const UiButton=Vue.defineComponent({inheritAttrs:false,setup(_,ctx){return()=>Vue.h('button',ctx.attrs,ctx.slots.default?.())}})
  const scopedModel=new Function('sessionStorage',read('model.js').replace(/export (?=(?:const|function))/g,'')+';return {'+Object.keys(model).join(',')+'}')(local)
  const deps={...scopedModel,UiButton,useExceptionContext:()=>context,useRoute:()=>route,useRouter:()=>({push:()=>{}}),sessionStorage:local}
  const OriginalPlan=compiled('OriginalPlan.vue',deps)
  const props=Vue.reactive({source:currentSource,caseNo:'EC1'})
  const component=custom.page ? compiled(custom.page,{...deps,OriginalPlan}) : OriginalPlan
  const root=hostNode('root'), app=renderer.createApp({render:()=>Vue.h(component,custom.page?{}:props)});app.config.warnHandler=()=>{};app.mount(root)
  return{calls,root,app,props,identity,route,local,adapter,context,setSource:value=>{currentSource=value},setPlan:value=>{currentPlan=value},text:()=>text(root),button:label=>nodes(root).find(n=>n.type==='button'&&text(n)===label),async click(label){const button=this.button(label);assert.ok(button,`missing rendered button ${label}: ${text(root)}`);assert.ok(!button.props.disabled,`disabled ${label}`);await button.props.onClick();await settle()},stop(){app.unmount()}}
}
test('OPT04 real source page -> request adapter -> rendered original system plan -> versioned recover',async()=>{
  const h=mount({page:'ExceptionSourcePage.vue',respond:(url,options)=>url.endsWith('/recover')?plan('R1',{channelStatus:'PROCESSING'}):undefined})
  await settle();assert.match(h.text(),/迟到支付自动补偿/);assert.match(h.text(),/¥5.00/);assert.doesNotMatch(h.text(),/¥999999.99/)
  assert.ok(h.calls.some(x=>x.url==='/admin/refund/system/R1'&&x.method==='GET'));assert.ok(!h.calls.some(x=>x.url==='/admin/refund/R1'))
  await h.click('核对并恢复原系统退款');await h.click('确认恢复原系统退款')
  const writes=h.calls.filter(x=>x.method==='POST');assert.equal(writes.length,1);assert.equal(writes[0].url,'/admin/refund/system/R1/recover');assert.deepEqual(writes[0].body,{planVersion:1});h.stop()
})
test('OPT04 actual case page mounts the same system consumer and refresh sends no payload',async()=>{
  const h=mount({page:'ExceptionCasePage.vue'});await settle();await h.click('查询原渠道结果')
  const write=h.calls.find(x=>x.method==='POST');assert.equal(write.url,'/admin/refund/system/R1/refresh');assert.equal(write.body,undefined);h.stop()
})
test('OPT04 permission and exact server action are both required; originalPlan cannot open system funds',async()=>{
  for(const change of [s=>({...s,allowedActions:[]}),s=>({...s,allowedActions:[{...s.allowedActions[0],path:'/wrong'}]})]){
    const h=mount({source:change(source())});await settle();assert.equal(h.calls.length,0);assert.equal(h.button('读取系统原退款'),undefined);h.stop()
  }
  const h=mount();h.identity.refund=false;await settle();assert.doesNotMatch(h.text(),/¥5.00/);assert.equal(h.button('确认恢复原系统退款'),undefined);h.stop()
})
test('OPT04 legacy unverified redacts even supplied money and excludes writes',async()=>{
  const h=mount({plan:plan('R1',{origin:'LEGACY_UNVERIFIED',blockedReasons:['原支付或系统来源证据不足，仅可诊断']})});await settle()
  assert.match(h.text(),/历史来源待核实/);assert.doesNotMatch(h.text(),/¥|渠道真实状态/);assert.equal(h.button('查询原渠道结果'),undefined);assert.equal(h.button('核对并恢复原系统退款'),undefined);h.stop()
})
test('OPT04 changed version after review rejects the rendered confirmation before mutation',async()=>{
  const h=mount();await settle();await h.click('核对并恢复原系统退款')
  h.setPlan(plan('R1',{planVersion:2,allowedActions:plan().allowedActions.map(a=>a.action==='RECOVER'?{...a,planVersion:2}:a)}))
  await h.click('确认恢复原系统退款');assert.equal(h.calls.filter(x=>x.method==='POST').length,0);assert.match(h.text(),/版本或金额已变化/);h.stop()
})
test('OPT04 lost recover response automatically reads same original number and never reposts',async()=>{
  let wrote=false
  const h=mount({respond:(url,options)=>{if(options.method==='POST'){wrote=true;throw TypeError('lost response')}if(wrote&&url==='/admin/refund/system/R1')return plan('R1',{channelStatus:'PROCESSING'});}})
  await settle();await h.click('核对并恢复原系统退款');await h.click('确认恢复原系统退款')
  const at=h.calls.findIndex(x=>x.method==='POST');assert.equal(h.calls.filter(x=>x.method==='POST').length,1);assert.ok(h.calls.slice(at+1).some(x=>x.url==='/admin/refund/system/R1'&&x.method==='GET'));assert.match(h.text(),/未自动重发/);assert.match(h.text(),/渠道处理中/);h.stop()
})
test('OPT04 failed readback retains intent for manual GET recovery of original number',async()=>{
  let wrote=false
  const h=mount({respond:(url,options)=>{if(options.method==='POST'){wrote=true;throw TypeError('offline')}if(wrote)throw TypeError('offline')}})
  await settle();await h.click('核对并恢复原系统退款');await h.click('确认恢复原系统退款')
  assert.equal(h.local.data.size,1);assert.equal(h.button('核对并恢复原系统退款'),undefined);assert.match(h.text(),/待核对/)
  wrote=false;await h.click('读取系统原退款');assert.equal(h.local.data.size,0);assert.equal(h.calls.filter(x=>x.method==='POST').length,1);h.stop()
})
test('OPT04 slow old source GET and tenant changes cannot replace current system plan',async()=>{
  const old=deferred();const h=mount({respond:url=>url==='/admin/refund/system/R1'?old.promise:undefined});await settle()
  const next=source('R2','20');h.setSource(next);h.setPlan(plan('R2',{refundAmount:700,wxpayAmount:700}));h.props.source=next;await settle()
  assert.match(h.text(),/¥7.00/);old.resolve(plan());await settle();assert.doesNotMatch(h.text(),/¥5.00/)
  h.identity.tenant='t2';h.setSource({...next,allowedActions:[]});await settle();assert.doesNotMatch(h.text(),/¥7.00/);h.stop()
})
test('OPT04 current refund permission revoked during verification blocks POST',async()=>{
  const h=mount();await settle();await h.click('核对并恢复原系统退款');h.identity.refund=false;await settle();assert.equal(h.button('确认恢复原系统退款'),undefined);assert.equal(h.calls.filter(x=>x.method==='POST').length,0);h.stop()
})
test('OPT04 adapter restricts action and recover version without leaking override fields',async()=>{
  const h=apiHarness();assert.throws(()=>h.api.exceptions.systemPlanAction('R1','start',1),/仅可/);assert.throws(()=>h.api.exceptions.systemPlanAction('R1','recover',0),/版本/)
  const p=h.api.exceptions.systemPlanAction('R1','recover',3);assert.deepEqual(JSON.parse(h.requests[0].options.body),{planVersion:3});h.requests[0].reply(plan());await p
})


test('OPT04 remount recovers persisted original intent by GET before allowing any new click',async()=>{
  const local=storage();local.setItem('exception-system-plan:v1:ADMIN:t1:1:REFUND_PLAN:10:R1',JSON.stringify({refundNo:'R1',operation:'recover',planVersion:1}))
  const h=mount({storage:local});await settle();assert.equal(local.data.size,0);assert.ok(h.calls.some(x=>x.url==='/admin/refund/system/R1'));assert.equal(h.calls.filter(x=>x.method==='POST').length,0);assert.match(h.text(),/已读取原退款当前事实/);h.stop()
})
test('OPT04 fresh server permission rejection clears summary and blocks recovery POST',async()=>{
  let denied=false
  const h=mount({respond:url=>denied&&url==='/admin/refund/system/R1'?{envelope:{code:2003,msg:'当前没有退款权限'}}:undefined});await settle();await h.click('核对并恢复原系统退款');denied=true;await h.click('确认恢复原系统退款')
  assert.equal(h.calls.filter(x=>x.method==='POST').length,0);assert.doesNotMatch(h.text(),/¥5.00/);assert.match(h.text(),/当前没有退款权限/);h.stop()
})
test('OPT04 failed durable intent storage prevents original system mutation',async()=>{
  const local=storage();local.setItem=()=>{throw Error('本机记录空间不可用')}
  const h=mount({storage:local});await settle();await h.click('核对并恢复原系统退款');await h.click('确认恢复原系统退款');assert.equal(h.calls.filter(x=>x.method==='POST').length,0);assert.match(h.text(),/本机记录空间不可用/);h.stop()
})
