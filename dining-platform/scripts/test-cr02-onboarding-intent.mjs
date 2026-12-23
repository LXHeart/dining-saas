import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import * as intents from '../src/pages/onboarding/intent.js'
const plain=value=>JSON.parse(JSON.stringify(value))
const strip=code=>code.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm,'').replace(/\bexport (?=(?:const|function|async function)\b)/g,'')
const read=file=>fs.readFileSync(new URL('../'+file,import.meta.url),'utf8')
const tick=async()=>{for(let i=0;i<35;i++)await Promise.resolve();await Vue.nextTick()}
function storage() {const data=new Map();return {data,get length(){return data.size},key:i=>[...data.keys()][i]??null,getItem:key=>data.get(key)??null,setItem:(key,value)=>data.set(key,value),removeItem:key=>data.delete(key)}}
const detail=(step=5,id='11')=>({merchantId:id,name:'原商户',currentStep:step,completed:false,steps:[]})
const result=(body,outcome='SUCCEEDED',step=5)=>({...body,outcome,detail:detail(step)})
function harness(store=storage()) {
 const requests=[],listRequests=[],asks=[],messages=[],errors=[],applied=[],mounted=[],unmounted=[],auth=Vue.reactive({userId:'21',sessionVersion:1,can:()=>true});let token='session-A'
 const ctx=vm.createContext({...Vue,...intents,localStorage:store,readAdvanceIntents:actor=>intents.readAdvanceIntents(actor,store),saveAdvanceIntent:intent=>intents.saveAdvanceIntent(intent,store),clearAdvanceIntent:intent=>intents.clearAdvanceIntent(intent,store),getToken:()=>token,useAuthStore:()=>auth,useRoute:()=>({query:{}}),
  useConfirmStore:()=>({ask:options=>new Promise(resolve=>asks.push({options:plain(options),resolve})),settle:value=>asks.at(-1)?.resolve(value)}),
  useToastStore:()=>({success:message=>messages.push(message),error:message=>errors.push(message)}),onMounted:fn=>mounted.push(fn),onBeforeUnmount:fn=>unmounted.push(fn),
  window:{addEventListener(){},removeEventListener(){}},fmtDateTime:value=>value,
  httpGet:(path,options)=>{if(path==='/onboarding/list'){listRequests.push({path,options});return Promise.resolve({records:[],total:0,page:options.params.page,pageSize:20})}return new Promise((resolve,reject)=>requests.push({method:'GET',path,options,resolve,reject}))},
  httpPost:(path,body,options)=>new Promise((resolve,reject)=>requests.push({method:'POST',path,body:plain(body),options,resolve,reject}))})
 vm.runInContext(strip(read('src/pages/onboarding/api.js')),ctx)
 const source=process.env.ONBOARDING_SOURCE_PATH?fs.readFileSync(process.env.ONBOARDING_SOURCE_PATH,'utf8'):read('src/pages/onboarding/index.vue')
 vm.runInContext(strip(parse(source).descriptor.scriptSetup.content)+'\nglobalThis.p={doAdvance,recoverAdvance,restoreAdvances,loadList,rows,drawerRow,drawerRef,pendingAdvances,advanceMessage,storageError,advancingId};',ctx)
 ctx.p.drawerRow.value=detail();ctx.p.drawerRef.value={applyDetail:value=>applied.push(plain(value))}
 return {ctx,p:ctx.p,source,store,requests,listRequests,asks,messages,errors,applied,auth,mounted,mount:()=>mounted.forEach(fn=>fn()),leave:()=>unmounted.forEach(fn=>fn()),token:value=>token=value}
}
function latestReads(h,step=6) { const request=h.requests.at(-1);assert.equal(request.path,'/onboarding/11');request.resolve(detail(step)) }
function renderedNodes(h) {
 const descriptor=parse(h.source).descriptor,bindings=compileScript(descriptor,{id:'cr02'}).bindings
 const compiled=compileTemplate({id:'cr02',filename:'onboarding/index.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}})
 assert.deepEqual(compiled.errors,[]);h.ctx.Vue=Vue
 vm.runInContext('{'+compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+';globalThis.rendered=render;}',h.ctx)
 vm.runInContext(`globalThis.view=proxyRefs({${Object.keys(bindings).map(name=>`${name}:typeof ${name}==='undefined'?{name:'${name}'}:${name}`).join(',')}})`,h.ctx)
 const nodes=[];function walk(n){if(!n||typeof n!=='object')return;if(Array.isArray(n)){n.forEach(walk);return}nodes.push(n);if(Array.isArray(n.children))n.children.forEach(walk);else if(typeof n.children?.default==='function')walk(n.children.default())}walk(vm.runInContext('rendered({},[],{},view)',h.ctx));return nodes
}
function renderedButtons(h) { return renderedNodes(h).filter(node=>node.type==='button') }
test('CR02-07 compiled row click freezes merchant/step/action before delayed confirm; STEP_CHANGED never reports OPEN success',async()=>{
 const h=harness();await h.p.loadList();h.p.rows.value=[detail(5)]
 const button=renderedButtons(h).find(node=>String(node.children).includes('确认部署'))
 assert(button);const pending=button.props.onClick();assert.match(h.asks[0].options.title,/原商户.*第 5 步/)
 h.p.rows.value[0].merchantId='12';h.p.rows.value[0].name='替换商户';h.p.rows.value[0].currentStep=6
 h.asks[0].resolve(true);await tick();const request=h.requests.at(-1);assert.equal(request.path,'/onboarding/11/advance');assert.equal(request.body.expectedStep,5);assert.equal(request.body.action,'CONFIRM_DEPLOY')
 request.resolve(result(request.body,'STEP_CHANGED',6));await tick();latestReads(h);await pending
 assert.equal(h.messages.length,0);assert.match(h.p.advanceMessage.value,/重新明确确认/);assert.equal(h.p.pendingAdvances.value.length,0);assert.equal(h.applied.at(-1).currentStep,6)
 const next=h.p.doAdvance(detail(6));h.asks.at(-1).resolve(true);await tick();const second=h.requests.at(-1);assert.equal(second.body.action,'OPEN');assert.notEqual(second.body.requestId,request.body.requestId)
 second.resolve(result(second.body,'SUCCEEDED',6));await tick();latestReads(h);await next;assert.match(h.messages.at(-1),/开通配置已完成/);assert.doesNotMatch(h.messages.at(-1),/在营|可营业/)
})
test('CR02-07 unknown INIT persists original command, cold restore queries, explicit retry keeps key and action despite current step6',async()=>{
 const h=harness(),pending=h.p.doAdvance(detail(4));h.asks[0].resolve(true);await tick();const request=h.requests[0];request.reject(Error('response lost'));await pending
 assert.equal(h.p.pendingAdvances.value.length,1);const saved=h.p.pendingAdvances.value[0];assert.equal(saved.action,'INITIALIZE');assert(!JSON.stringify([...h.store.data.values()]).includes('session-A'))
 const reload=harness(h.store),restore=reload.p.restoreAdvances();await tick();assert.equal(reload.requests[0].path,'/onboarding/11/advance-result');assert.equal(reload.requests[0].options.params.requestId,saved.requestId);reload.requests[0].resolve({state:'NOT_FOUND',result:null});await restore;assert.equal(reload.requests.filter(r=>r.method==='POST').length,0)
 const retry=reload.p.recoverAdvance(reload.p.pendingAdvances.value[0],true);reload.requests.at(-1).resolve({state:'NOT_FOUND',result:null});await tick();assert.match(reload.asks[0].options.title,/原操作.*第 4 步/);reload.asks[0].resolve(true);await tick();const retried=reload.requests.at(-1);assert.deepEqual(retried.body,request.body)
 retried.resolve(result(retried.body,'SUCCEEDED',6));await tick();latestReads(reload);await retry;assert.equal(reload.p.pendingAdvances.value.length,0);assert.match(reload.messages[0],/原第 4 步/)
})
test('CR02-07 restored successful receipt consumes original result and reads latest detail without POST',async()=>{
 const store=storage(),intent=intents.makeAdvanceIntent('21',detail(4));intents.saveAdvanceIntent(intent,store)
 const h=harness(store),pending=h.p.restoreAdvances();h.requests[0].resolve({state:'SUCCEEDED',result:result(intents.advanceBody(intent),'SUCCEEDED',5)});await tick();latestReads(h,6);await pending;assert.equal(h.requests.filter(r=>r.method==='POST').length,0);assert.equal(h.applied.at(-1).currentStep,6);assert.equal(store.length,0)
})
test('CR02-07 actual mounted callback restores committed OPEN when the queue is empty',async()=>{
 const store=storage(),intent=intents.makeAdvanceIntent('21',detail(6));intents.saveAdvanceIntent(intent,store)
 const h=harness(store);h.mount();await tick()
 assert.deepEqual(plain(h.p.rows.value),[])
 assert.equal(h.requests[0].path,'/onboarding/11/advance-result')
 assert.equal(h.requests[0].options.params.requestId,intent.requestId)
 assert.equal(h.requests.filter(request=>request.method==='POST').length,0)
 h.requests[0].resolve({state:'SUCCEEDED',result:result(intents.advanceBody(intent),'SUCCEEDED',6)});await tick()
 assert.equal(h.requests[1].path,'/onboarding/11')
 h.requests[1].resolve(detail(6));await tick()
 assert.equal(h.store.length,0);assert.equal(h.p.pendingAdvances.value.length,0)
 assert.match(h.p.advanceMessage.value,/开通配置已完成/)
 assert.equal(h.applied.at(-1).merchantId,'11');assert.equal(h.applied.at(-1).currentStep,6)
 assert.equal(h.requests.filter(request=>request.method==='POST').length,0)
})
test('CR02-07 mounted recovery keeps unknown original command and ignores it after actor changes',async()=>{
 const store=storage(),intent=intents.makeAdvanceIntent('21',detail(6));intents.saveAdvanceIntent(intent,store)
 const h=harness(store);h.mount();await tick()
 assert.equal(h.requests[0].path,'/onboarding/11/advance-result')
 h.auth.userId='22';h.auth.sessionVersion++;await tick()
 h.requests[0].resolve({state:'NOT_FOUND',result:null});await tick()
 assert.equal(h.requests.length,1);assert.equal(h.requests.filter(request=>request.method==='POST').length,0)
 assert.equal(intents.readAdvanceIntents('21',store)[0].requestId,intent.requestId)
 assert.deepEqual(intents.readAdvanceIntents('22',store),[])
 assert.equal(h.p.pendingAdvances.value.length,0);assert.equal(h.applied.length,0);assert.equal(h.messages.length,0)
})
test('CR02-07 TC-CR02-07-MOUNT-NOTFOUND retains same-actor intent and visible reconciliation after mounted lookup',async()=>{
 const store=storage(),intent=intents.makeAdvanceIntent('21',detail(6));intents.saveAdvanceIntent(intent,store)
 const h=harness(store);h.mount();await tick()
 assert.equal(h.auth.userId,'21')
 assert.equal(h.listRequests.length,1);assert.equal(h.listRequests[0].path,'/onboarding/list')
 assert.equal(h.requests.length,1);assert.equal(h.requests[0].path,'/onboarding/11/advance-result')
 assert.equal(h.requests[0].options.params.requestId,intent.requestId)
 h.requests[0].resolve({state:'NOT_FOUND',result:null});await tick()
 assert.equal(h.auth.userId,'21')
 assert.deepEqual(intents.readAdvanceIntents('21',store).map(row=>row.requestId),[intent.requestId])
 assert.deepEqual(h.p.pendingAdvances.value.map(row=>row.requestId),[intent.requestId])
 assert.match(h.p.advanceMessage.value,/尚未查到原操作的已提交回执/)
 assert.match(h.p.advanceMessage.value,/继续核对/)
 const visible=renderedNodes(h)
 assert(visible.some(node=>String(node.children).includes('原商户 · 原第 6 步 · 结果待核对')))
 assert(visible.some(node=>node.type==='button'&&String(node.children).includes('核对原操作')))
 assert.equal(h.requests.filter(request=>request.method==='POST').length,0)
 assert.equal(h.requests.length,1)
})
test('CR02-07 cancel, concurrent click, storage failure, malformed step and read-only actor do not submit',async()=>{
 const h=harness(),p=h.p.doAdvance(detail(4));await h.p.doAdvance(detail(6));assert.equal(h.asks.length,1);h.asks[0].resolve(false);await p;assert.equal(h.requests.length,0)
 const s=harness();s.store.setItem=()=>{throw Error('quota')};const q=s.p.doAdvance(detail(4));s.asks[0].resolve(true);await q;assert.equal(s.requests.length,0);assert.match(s.p.advanceMessage.value,/未保存，未提交/)
 const m=harness();await m.p.doAdvance({merchantId:'11',name:'bad'});assert.equal(m.asks.length,0);assert.equal(m.requests.length,0)
 m.auth.can=()=>false;await m.p.doAdvance(detail(4));assert.equal(m.asks.length,0)
 assert.throws(()=>intents.advanceBody(undefined));assert.throws(()=>intents.advanceBody({requestId:crypto.randomUUID()}));assert.throws(()=>intents.advanceBody({requestId:crypto.randomUUID(),expectedStep:5,action:'OPEN'}))
})
test('CR02-07 session change or unmount during confirm sends nothing; during POST consumes no old reply',async()=>{
 for(const mode of ['unmount','session','token'])for(const phase of ['confirm','post']) {
  const h=harness(),p=h.p.doAdvance(detail(4));if(phase==='post'){h.asks[0].resolve(true);await tick()}
  if(mode==='unmount')h.leave();if(mode==='session'){h.auth.sessionVersion++;h.auth.userId='22'}if(mode==='token')h.token('session-B')
  if(phase==='confirm')h.asks[0].resolve(true);else h.requests[0].resolve(result(h.requests[0].body))
  await p;assert.equal(h.messages.length,0);assert.equal(h.applied.length,0);assert.equal(h.requests.length,phase==='post'?1:0)
  if(phase==='post'){assert.equal(intents.readAdvanceIntents('21',h.store).length,1);assert.equal(intents.readAdvanceIntents('22',h.store).length,0)}
 }
})
test('CR02-07 mismatched result or forbidden query retains fixed intent without success or retry write',async()=>{
 const h=harness(),p=h.p.doAdvance(detail(4));h.asks[0].resolve(true);await tick();const r=h.requests[0];r.resolve({...result(r.body),requestId:crypto.randomUUID()});await p;assert.equal(h.messages.length,0);assert.equal(h.p.pendingAdvances.value.length,1)
 const q=h.p.recoverAdvance(h.p.pendingAdvances.value[0],true);h.requests.at(-1).reject(Object.assign(Error('permission denied'),{code:2003}));await q;assert.equal(h.requests.filter(r=>r.method==='POST').length,1);assert.equal(h.p.pendingAdvances.value.length,1)
})
test('CR02-07 old list error callback is suppressed after session changes; current failure remains visible',async()=>{
 const h=harness(),calls=[];h.ctx.httpGet=(path,options)=>new Promise((resolve,reject)=>calls.push({path,options,resolve,reject}))
 const old=h.p.loadList();h.auth.sessionVersion++;calls[0].options.onErrorToast('old session');calls[0].reject(Error('old'));await old;assert.deepEqual(h.errors,[])
 const current=h.p.loadList();calls[1].options.onErrorToast('current failure');calls[1].reject(Error('current'));await current;assert.deepEqual(h.errors,['current failure'])
})
function drawer() {
 const props=Vue.reactive({row:detail(4),advancing:false}),auth=Vue.reactive({sessionVersion:1,can:()=>true}),requests=[],unmounted=[],emits=[];let token='A'
 const ctx=vm.createContext({...Vue,defineProps:()=>props,defineEmits:()=>((...args)=>emits.push(args)),defineExpose(){},onBeforeUnmount:fn=>unmounted.push(fn),useAuthStore:()=>auth,getToken:()=>token,getOnboardingDetail:id=>new Promise((resolve,reject)=>requests.push({id,resolve,reject}))})
 vm.runInContext(strip(parse(read('src/pages/onboarding/DetailDrawer.vue')).descriptor.scriptSetup.content)+'\nglobalThis.p={detail,loading,loadError,load,applyDetail,onAdvance};',ctx)
 return {p:ctx.p,props,auth,requests,emits,leave:()=>unmounted.forEach(fn=>fn()),token:value=>token=value}
}
test('CR02-07 drawer rejects old merchant/session/unmounted responses; applied fresh result invalidates older read',async()=>{
 for(const mode of ['merchant','session','token','unmount','apply']) {
  const h=drawer(),first=h.requests[0]
  if(mode==='merchant'){h.props.row=detail(6,'12');await tick();h.requests.at(-1).resolve(detail(6,'12'))}
  if(mode==='session'){h.auth.sessionVersion++;await tick();h.requests.at(-1).resolve(detail(6))}
  if(mode==='token')h.token('B');if(mode==='unmount')h.leave();if(mode==='apply')h.p.applyDetail(detail(6))
  first.resolve(detail(4));await tick();assert.notEqual(h.p.detail.value?.currentStep,4)
  if(mode==='merchant'){h.p.onAdvance();assert.equal(h.emits[0][1].merchantId,'12')}
 }
})
