import fs from 'node:fs'
import vm from 'node:vm'
import test from 'node:test'
import assert from 'node:assert/strict'
import * as Vue from 'vue'
import { ref, computed, watch, reactive, nextTick } from 'vue'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import * as opening from '../src/utils/shopOpening.js'
import { tradingText } from '../src/utils/shopCalendarIntent.js'
const at=1794189600000
const source=fs.readFileSync(new URL('../src/pages/shop/ShopOpeningPage.vue',import.meta.url),'utf8')
function fixture(shop='1001') {
  const versions=[{scopeType:'SHOP',scopeId:shop,domain:'SHOP',revision:null,coverage:'INCOMPLETE'}]
  return {contractVersion:1,shopId:shop,evaluatedAt:at,zone:'Asia/Shanghai',profile:{version:'0',openingOwnerId:null,openingOwnerName:null,ownerState:'UNASSIGNED',fulfillmentMode:null,updatedAt:null},sourceVersions:versions,
    items:opening.openingCodes.map((code,i)=>({code,title:code,requiredForRehearsal:i<5,live:{result:'UNKNOWN',sourceState:'WRITER_UNCOVERED',evidenceLevel:'NONE',reasonCodes:['EXTERNAL_EVIDENCE_NOT_VERIFIED'],evaluatedAt:at,validUntil:null,sourceVersions:versions,facts:[],material:null},last:null,effectiveResult:'UNKNOWN',effectiveState:'UNCHECKED',invalidationReasons:['CHECK_NOT_SAVED'],repair:{routeKey:i===1?'SHOP':'OPENING',shopId:shop,enabled:i===1,disabledReason:i===1?null:'TARGET_NOT_IMPLEMENTED'}})),latestRunId:null,localReadiness:'UNKNOWN',realReadiness:'NOT_VERIFIED',supportedOperations:['READ'],requiredForRehearsal:opening.openingCodes.slice(0,5),canStartRehearsal:false,startBlockedReasons:['CHECK_NOT_SAVED'],
    trading:{tradingContractVersion:1,shopId:shop,lifecycle:'OPENED',businessStatus:1,calendarVersion:'1',calendarStatus:'ACTIVE',scheduleState:'CLOSED',scheduleDate:null,windowStart:null,windowEnd:null,businessDate:null,businessDayStatus:'UNCONFIGURED',zone:'Asia/Shanghai',evaluatedAt:at,nextBoundaryAt:null,canAcceptNewOrder:false,statusReason:'SHOP_CALENDAR_CLOSED'}}
}
function harness() {
  const route=reactive({params:{id:'1001'}}),shops=reactive({epoch:1,options:[{id:'1001',name:'目标店'}]}),requests=[],timers=[],unmount=[],listeners=new Map(),identities=[],stops=[],navigations=[]
  let identity=1,elapsed=0
  const document={visibilityState:'visible',addEventListener:(k,v)=>listeners.set(k,v),removeEventListener:k=>listeners.delete(k)}
  const ctx={...opening,performance:{now:()=>elapsed},ref,computed,watch:(...args)=>stops.push(watch(...args)),useRoute:()=>route,useRouter:()=>({push:async value=>navigations.push(value)}),useShopContextStore:()=>shops,usePermissionStore:()=>({user:{merchantId:'9'},can:()=>true}),
    api:{shopOpening:{get:id=>new Promise((resolve,reject)=>requests.push({id,resolve,reject}))}},captureIdentity:()=>identity,isCurrentIdentity:v=>v===identity,onIdentityChange:fn=>{identities.push(fn);return()=>{}},
    onMounted:fn=>ctx.mount=fn,onBeforeUnmount:fn=>unmount.push(fn),document,window:{addEventListener:(k,v)=>listeners.set(k,v),removeEventListener:k=>listeners.delete(k)},tradingText,
    setTimeout:(fn,ms)=>{let t={fn,ms};timers.push(t);return t},clearTimeout:t=>t.cancelled=true}
  vm.createContext(ctx);vm.runInContext(source.match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'')+'\nglobalThis.page={load,repair,view,error,loading,visibility,offline};',ctx)
  return {advance:ms=>elapsed+=ms,page:ctx.page,route,shops,requests,timers,listeners,document,navigations,mount:()=>ctx.mount(),changeIdentity:()=>{identity++;identities.forEach(f=>f())},destroy:()=>{unmount.forEach(f=>f());stops.forEach(f=>f())}}
}
async function load(h,shop='1001'){const p=h.page.load();h.requests.at(-1).resolve(fixture(shop));await p}
test('B0 validation accepts complete unknown qualification and rejects promotion, wrong shop, mixed times and duplicates',()=>{
  assert.equal(opening.validateOpening(fixture(),'1001').shopId,'1001')
  for(const change of [v=>v.shopId='1002',v=>v.localReadiness='PASS',v=>v.canStartRehearsal=true,v=>v.items[0].effectiveState='CURRENT',v=>v.items[0].live.evaluatedAt++,v=>v.items[0].last={},v=>v.items[1].code=v.items[0].code,v=>v.trading.evaluatedAt++,v=>v.sourceVersions[0].revision='1',v=>v.items[0].repair.shopId='1002']){const v=fixture();change(v);assert.throws(()=>opening.validateOpening(v,'1001'))}
  for(const id of ['0','01','-1','9223372036854775808',1001])assert.equal(opening.openingId(id),false)
})
test('actual component discards old green before loading, after transport failure and after identity change',async()=>{
 const h=harness();await load(h);assert.equal(h.page.view.value.shopId,'1001');const pending=h.page.load();assert.equal(h.page.view.value,null);h.requests.at(-1).reject(new Error('offline'));await pending;assert.match(h.page.error.value,/失效/);assert.equal(h.page.view.value,null)
 const late=h.page.load();h.changeIdentity();h.requests.at(-1).resolve(fixture());await late;assert.equal(h.page.view.value,null);h.destroy()
})
test('actual component rejects out-of-order and wrong-shop responses',async()=>{
 const h=harness(),old=h.page.load(),first=h.requests.at(-1),newer=h.page.load();h.requests.at(-1).resolve(fixture());await newer;first.resolve(fixture('1002'));await old;assert.equal(h.page.view.value.shopId,'1001');
 h.route.params.id='1002';await nextTick();assert.equal(h.page.view.value,null);h.requests.at(-1).resolve(fixture('1001'));await new Promise(r=>setImmediate(r));assert.equal(h.page.view.value,null);assert.match(h.page.error.value,/失效/);h.destroy()
})
test('shop epoch changes invalidate state and abandon the previous response',async()=>{
 const h=harness(),p=h.page.load(),old=h.requests.at(-1);h.shops.epoch++;await nextTick();old.resolve(fixture());await p;assert.equal(h.page.view.value,null);h.requests.at(-1).resolve(fixture());await new Promise(r=>setImmediate(r));assert.equal(h.page.view.value.shopId,'1001');h.destroy()
})
test('known boundary, 60 seconds, hidden return and offline force a fresh read',async()=>{
 const h=harness();await load(h);assert.equal(h.timers.at(-1).ms,60000);let v=fixture();v.items[0].live.validUntil=at+1200;assert.equal(opening.openingDelay(v),1200)
 h.document.visibilityState='hidden';h.page.visibility();assert.equal(h.page.view.value,null);assert.equal(h.timers.at(-1).cancelled,true)
 h.document.visibilityState='visible';h.page.visibility();assert.equal(h.requests.length,2);h.requests.at(-1).resolve(fixture());await new Promise(r=>setImmediate(r));h.page.offline();assert.equal(h.page.view.value,null);assert.match(h.page.error.value,/断开/);h.destroy()
})
test('repair does a fresh permission read and preserves explicit target without changing global selection',async()=>{
 const h=harness();await load(h);const p=h.page.repair(h.page.view.value.items[1]);assert.equal(h.requests.at(-1).id,'1001');h.requests.at(-1).resolve(fixture());await p;assert.equal(h.navigations[0].path,'/shop');assert.equal(h.navigations[0].query.openingShop,'1001');assert.equal(h.shops.epoch,1);h.destroy()
})
test('revoked and late identity repair cannot navigate',async()=>{
 for(const revoke of [true,false]){const h=harness();await load(h);const p=h.page.repair(h.page.view.value.items[1]),v=fixture();if(revoke){v.items[1].repair.enabled=false;v.items[1].repair.disabledReason='TARGET_PERMISSION_REQUIRED'}else h.changeIdentity();h.requests.at(-1).resolve(v);await p;assert.equal(h.navigations.length,0);h.destroy()}
})
test('actual templates compile and show separate local and real states with capability-gated check panel',()=>{
 for(const file of ['../src/pages/shop/ShopOpeningPage.vue','../src/components/OpeningOrigin.vue']){const {descriptor}=parse(fs.readFileSync(new URL(file,import.meta.url),'utf8'));const js=compileScript(descriptor,{id:file});const result=compileTemplate({id:file,filename:file,source:descriptor.template.content,compilerOptions:{bindingMetadata:js.bindings}});assert.deepEqual(result.errors,[])}
 assert.match(source,/真实开业前置：尚未验证/);assert.match(source,/<OpeningCheckPanel/);assert.match(source,/真实链路验证/);assert.doesNotMatch(source,/<button[^>]*>[^<]*(开始演练|保存检查)/)
})

test('a response arriving after its boundary is never displayed as current',async()=>{
 const h=harness(),p=h.page.load(),v=fixture();v.items[0].live.validUntil=at+1000;h.advance(2000);h.requests.at(-1).resolve(v);await p;assert.equal(h.page.view.value,null);assert.match(h.page.error.value,/失效/);h.destroy()
})
test('request elapsed time is deducted from the 60 second freshness budget',async()=>{
 const h=harness(),p=h.page.load();h.advance(2000);h.requests.at(-1).resolve(fixture());await p;assert.equal(h.timers.at(-1).ms,58000);h.destroy()
})
test('actual mobile account matrix click preserves opening source',()=>{
 const file='../src/pages/account/AccountDetailPage.vue',src=fs.readFileSync(new URL(file,import.meta.url),'utf8'),calls=[]
 const {descriptor}=parse(src),compiled=compileTemplate({id:'account-detail',filename:file,source:descriptor.template.content})
 const importless=compiled.code.replace(/^import .*$/gm,'').replace('export function render','function render')
 const node=(tag,props,children)=>({tag,props,children})
 const context={_resolveComponent:v=>v,_createElementVNode:node,_createElementBlock:node,_createVNode:node,_createBlock:node,_resolveDynamicComponent:v=>v,_openBlock:()=>{},_withCtx:v=>v,_createTextVNode:v=>v,_createCommentVNode:v=>v,_toDisplayString:String}
 vm.createContext(context);vm.runInContext(importless+';globalThis.renderFn=render;',context)
 const result=context.renderFn({candidates:{state:{value:{phase:'idle'}},continueLoad(){},cancel(){}},route:{query:{openingShop:'1001'}},router:{push:value=>calls.push(value)},USE_MOCK:false,ui:{form:'mobile'},account:{id:'8'},groups:[],roles:[],error:'',onSave(){},panelRef:null},[])
 function visit(n){if(!n||typeof n!=='object')return;if(n.props?.class==='ad__matrix')n.props.onClick();if(Array.isArray(n.children))n.children.forEach(visit);else if(n.children?.default)n.children.default().forEach(visit)}visit(result)
 assert.equal(calls.length,1);assert.equal(calls[0].query?.openingShop,'1001');assert.equal(calls[0].path,'/account/matrix')
})

function b1aFixture(){const v=fixture();v.supportedOperations=['READ','PROFILE_SAVE'];v.profile={version:'1',openingOwnerId:'12',openingOwnerName:'负责人',ownerState:'ACTIVE',fulfillmentMode:'KDS',updatedAt:at};for(const a of [v.sourceVersions,...v.items.map(i=>i.live.sourceVersions)])a[0].revision='1';return v}
test('B1a profile support accepts current profile and keeps all effective checks unknown',()=>{
 const v=b1aFixture();assert.equal(opening.validateOpening(v,'1001').profile.version,'1');for(const change of [v=>v.items[0].effectiveResult='PASS',v=>v.items[0].effectiveState='CURRENT',v=>v.sourceVersions[0].coverage='COMPLETE',v=>v.supportedOperations.push('CHECK_RUN'),v=>v.profile.ownerState='INVALID']){const v=b1aFixture();change(v);assert.throws(()=>opening.validateOpening(v,'1001'))}
})
test('B1a rejects mismatched item source revision against top-level snapshot',()=>{const v=b1aFixture();v.items[0].live.sourceVersions=[{...v.sourceVersions[0],revision:'2'}];assert.throws(()=>opening.validateOpening(v,'1001'))})
test('only owner and fulfillment can expose the profile editor repair target',()=>{const v=b1aFixture();v.items[0].repair={routeKey:'OPENING',shopId:'1001',enabled:true,disabledReason:null};assert.throws(()=>opening.validateOpening(v,'1001'))})


test('rendered qualification explains save capability for B0, B1a, B1b and existing history',()=>{
 const template=source.match(/<section class="qualification">[\s\S]*?<\/section>/)[0]
 const compiled=compileTemplate({id:'qualification',filename:'ShopOpeningPage.vue',source:template})
 assert.deepEqual(compiled.errors,[])
 const code=compiled.code.replace(/import\s*{([^}]+)}\s*from\s*['"]vue['"]/g,(_,names)=>`const {${names.replace(/\bas\b/g,':')}} = Vue`).replace('export function render','function render')
 const ctx={Vue};vm.createContext(ctx);vm.runInContext(code+';globalThis.renderFn=render;',ctx)
 function text(n){if(n==null)return '';if(typeof n==='string')return n;return Array.isArray(n.children)?n.children.map(text).join(''):text(n.children)}
 const unavailable=text(ctx.renderFn({view:null},[]));assert.match(unavailable,/当前配置暂不可读/);assert.doesNotMatch(unavailable,/保存入口尚未开放/);
 for(const ops of [['READ'],['READ','PROFILE_SAVE']]){const rendered=text(ctx.renderFn({view:{latestRunId:null,supportedOperations:ops}},[]));assert.match(rendered,/保存入口尚未开放/);assert.doesNotMatch(rendered,/可在下方保存/)}
 const current=text(ctx.renderFn({view:{latestRunId:null,supportedOperations:['READ','PROFILE_SAVE','CHECK_RUN','MATERIAL_ADD']}},[]));assert.match(current,/可在下方保存检查记录/)
 const history=text(ctx.renderFn({view:{latestRunId:'1',supportedOperations:['READ','PROFILE_SAVE','CHECK_RUN','MATERIAL_ADD']}},[]));assert.match(history,/逐项核对当前有效性/)
})
