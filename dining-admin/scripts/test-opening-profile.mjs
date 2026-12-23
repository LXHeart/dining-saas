import fs from 'node:fs'
import vm from 'node:vm'
import test from 'node:test'
import assert from 'node:assert/strict'
import * as Vue from 'vue'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as intent from '../src/utils/openingProfileIntent.js'
import * as opening from '../src/utils/shopOpening.js'
globalThis.Document=class {};globalThis.ShadowRoot=class {}
const plain=v=>JSON.parse(JSON.stringify(v)), tick=async()=>{await Vue.nextTick();await new Promise(r=>setImmediate(r));await Vue.nextTick()}
const scope={environment:'http://local.test/',tenantId:'9',actorId:'11'}
function storage(){const m=new Map();return {get length(){return m.size},key:i=>[...m.keys()][i]??null,getItem:k=>m.get(k)??null,setItem:(k,v)=>m.set(k,String(v)),removeItem:k=>m.delete(k),clear:()=>m.clear(),dump:()=>Object.fromEntries(m)}}
const profile=(version='0',owner=null)=>({version,openingOwnerId:owner,openingOwnerName:owner?'负责人':null,ownerState:owner?'ACTIVE':'UNASSIGNED',fulfillmentMode:version==='0'?null:'KDS',updatedAt:version==='0'?null:1000})
const body=(key='key-1',version='0')=>({contractVersion:1,requestId:key,reason:'核对负责人',expectedProfileVersion:version,openingOwnerId:'12',fulfillmentMode:'KDS'})
const receipt=(entry)=>({contractVersion:1,operation:'PROFILE_SAVE',requestId:entry.body.requestId,shopId:entry.target,resourceId:'19',resourceVersion:String(BigInt(entry.body.expectedProfileVersion)+1n),result:{version:String(BigInt(entry.body.expectedProfileVersion)+1n),openingOwnerId:entry.body.openingOwnerId,openingOwnerName:null,ownerState:entry.body.openingOwnerId?'ACTIVE':'UNASSIGNED',fulfillmentMode:entry.body.fulfillmentMode,updatedAt:1000},completedAt:1000,replayed:false})
const result=(entry,state='NOT_FOUND')=>({contractVersion:1,operation:'PROFILE_SAVE',requestId:entry.body.requestId,state,receipt:state==='SUCCEEDED'?receipt(entry):null})
const source=fs.readFileSync(new URL('../src/pages/shop/OpeningProfileEditor.vue',import.meta.url),'utf8')
const descriptor=parse(source.replace('</script>',"\ndefineExpose({draft,pending,error,storageError,busy,message,owners,ownersLoading,ownerError,enabled,staleDraft,submit,query,send,discardRejected,loadOwners,useLatestVersion,storageChanged})\n</script>")).descriptor
let compiled=compileScript(descriptor,{id:'profile-test',inlineTemplate:true}).content
compiled=compiled.replace(/import\s*{([^}]+)}\s*from\s*['"]vue['"]/g,(_,names)=>`const {${names.replace(/\bas\b/g,':')}} = Vue`).replace(/^import .*$/gm,'').replace('export default','globalThis.Component =')
function harness(t,{disk=storage(),target='1001',initial=profile(),capability=true}={}){
 const requests=[],events=[],listeners=new Map(),identities=[],perm=Vue.reactive({user:{merchantId:'9',id:'11'},allowed:true,can(){return this.allowed}})
 const props=Vue.reactive({target,view:{profile:initial,supportedOperations:capability?['READ','PROFILE_SAVE']:['READ']}})
 let identity=1,uuid=0
 const call=(type,args)=>new Promise((resolve,reject)=>requests.push({type,args,resolve,reject}))
 const ctx={Vue,...Vue,...intent,URL,API_BASE:'/',api:{shopOpening:{owners:(...a)=>call('owners',a),result:(...a)=>call('result',a),saveProfile:(...a)=>call('save',plain(a))}},usePermissionStore:()=>perm,captureIdentity:()=>identity,isCurrentIdentity:i=>i===identity,onIdentityChange:f=>{identities.push(f);return()=>{}},localStorage:disk,window:{location:{origin:'http://local.test'},addEventListener:(k,f)=>listeners.set(k,f),removeEventListener:k=>listeners.delete(k)},crypto:{randomUUID:()=>`request-${++uuid}`}}
 vm.createContext(ctx);vm.runInContext(compiled,ctx)
 const make=(type,text='')=>({type,text,props:{},children:[],parent:null,value:'',defaultValue:'',events:new Map(),get options(){return this.children.filter(c=>c.type==='option')},getRootNode:()=>({}),addEventListener(k,f){this.events.set(k,f)},removeEventListener(k){this.events.delete(k)},dispatchEvent(e){this.events.get(e.type)?.({...e,target:this})}})
 const renderer=Vue.createRenderer({createElement:make,createText:text=>make('#text',text),createComment:text=>make('#comment',text),setText:(n,s)=>n.text=s,setElementText:(n,s)=>{n.text=s;n.children=[]},patchProp:(n,k,o,v)=>{n.props[k]=v;if(k==='value'){n.value=v;n._value=v}},parentNode:n=>n.parent,nextSibling:n=>n.parent?.children[n.parent.children.indexOf(n)+1]??null,insert:(n,p,anchor)=>{if(n.parent){const ix=n.parent.children.indexOf(n);if(ix>=0)n.parent.children.splice(ix,1)}const i=anchor?p.children.indexOf(anchor):-1;if(i<0)p.children.push(n);else p.children.splice(i,0,n);n.parent=p},remove:n=>{if(n.parent){n.parent.children.splice(n.parent.children.indexOf(n),1);n.parent=null}}})
 const root=make('root');let exposed
 const app=renderer.createApp({setup:()=>()=>Vue.h(ctx.Component,{...props,ref:v=>exposed=v,onSaved:v=>events.push(v)})});app.mount(root)
 const nodes=(predicate,node=root)=>[...(predicate(node)?[node]:[]),...node.children.flatMap(c=>nodes(predicate,c))]
 t.after(()=>app.unmount())
 return {get page(){return exposed},props,perm,disk,requests,events,nodes,changeIdentity:()=>{identity++;identities.forEach(f=>f())},storageEvent:key=>listeners.get('storage')?.({key}),journal:()=>intent.createOpeningProfileJournal(disk,scope)}
}
async function fill(h){await tick();const ownerRequest=request(h,'owners');ownerRequest?.resolve({page:1,pageSize:20,total:1,records:[{id:'12',displayName:'负责人'}]});await tick();for(const [id,value] of [['opening-owner','12'],['opening-fulfillment','KDS']]){const n=h.nodes(n=>n.props.id===id)[0];n.options.forEach(o=>o.selected=o._value===value);n.dispatchEvent({type:'change'})}const reason=h.nodes(n=>n.props.id==='opening-reason')[0];reason.value='核对负责人';reason.dispatchEvent({type:'input'});await tick()}
function request(h,type){return h.requests.filter(r=>r.type===type).at(-1)}

test('journal isolates environment, tenant, actor and shop; draft is not a pending request',()=>{
 const d=storage(),j=intent.createOpeningProfileJournal(d,scope);j.writeDraft({target:'1001',expectedProfileVersion:'0',openingOwnerId:null,fulfillmentMode:null,reason:'草稿'});j.save('1001',body());assert.equal(j.all().length,1)
 for(const s of [{...scope,actorId:'22'},{...scope,tenantId:'22'},{...scope,environment:'http://other/'}])assert.deepEqual(intent.createOpeningProfileJournal(d,s).all(),[])
 j.save('1002',body());assert.equal(j.all().length,2);assert.throws(()=>j.save('1001',body('new-key')))
})
test('strict nullable fields, ID limits, reasons and version overflow are rejected before persistence',()=>{
 for(const mutate of [b=>delete b.openingOwnerId,b=>delete b.fulfillmentMode,b=>b.extra=1,b=>b.openingOwnerId=12,b=>b.openingOwnerId='9223372036854775808',b=>b.expectedProfileVersion='9223372036854775807',b=>b.reason=' ',b=>b.reason=' a',b=>b.requestId='../x']){const b=body();mutate(b);assert.throws(()=>intent.profileBody(b))}
 const b=body();b.openingOwnerId='9223372036854775807';assert.equal(intent.profileBody(b),b)
})
test('original receipt must bind target, key, version, fields, timestamp and never a historical name',()=>{
 const j=intent.createOpeningProfileJournal(storage(),scope),e=j.save('1001',body())
 for(const mutate of [r=>r.shopId='1002',r=>r.requestId='other',r=>r.resourceVersion='2',r=>r.result.openingOwnerId='13',r=>r.result.fulfillmentMode='PRINT',r=>r.result.openingOwnerName='泄漏历史姓名',r=>r.result.ownerState='INVALID',r=>r.result.updatedAt++]){const r=receipt(e);mutate(r);assert.throws(()=>j.complete(e,r));assert.equal(j.all().length,1)}
 j.complete(e,receipt(e));assert.equal(j.all().length,0)
})
test('unknown or NOT_FOUND alone cannot discard; explicit rejection plus matching NOT_FOUND can',()=>{
 const j=intent.createOpeningProfileJournal(storage(),scope),e=j.save('1001',body())
 for(const c of [null,2003,5000])assert.throws(()=>j.discardRejected(e,c,result(e)))
 assert.throws(()=>j.discardRejected(e,3014,{...result(e),requestId:'other'}));assert.equal(j.all().length,1)
 j.discardRejected(e,3014,result(e));assert.equal(j.all().length,0)
})
test('corrupt pending data and changed entries fail closed without being deleted',()=>{
 const d=storage(),j=intent.createOpeningProfileJournal(d,scope),e=j.save('1001',body()),k=d.key(0);d.setItem(k,'broken');assert.throws(()=>j.all());assert.throws(()=>j.complete(e,receipt(e)));assert.equal(d.getItem(k),'broken')
})
test('actual form submission persists original body before transport and finishes through bound submit handler',async t=>{
 const h=harness(t);await fill(h);const form=h.nodes(n=>n.type==='form')[0];form.props.onSubmit({preventDefault(){}});await tick()
 const r=request(h,'save');assert.ok(r);assert.deepEqual(plain(h.journal().all()[0]),r.args[0]);assert.equal(h.nodes(n=>n.type==='fieldset')[0].props.disabled,true)
 r.resolve(receipt(r.args[0]));await tick();assert.equal(h.journal().all().length,0);assert.equal(h.events.length,1);assert.equal(h.page.draft,null)
 h.props.view={profile:profile('1','12'),supportedOperations:['READ','PROFILE_SAVE']};await tick();assert.equal(h.page.draft.expectedProfileVersion,'1');assert.equal(h.page.draft.reason,'')
})
test('timeout restores original request after remount, queries only, then explicit continuation retains every field',async t=>{
 const disk=storage(),h=harness(t,{disk});await fill(h);const p=h.page.submit(),r=request(h,'save');r.reject(Object.assign(new Error('timeout'),{name:'TimeoutError'}));await p;await tick();assert.equal(h.page.pending.length,1)
 const restored=harness(t,{disk});assert.equal(restored.requests.some(r=>r.type==='save'),false);const q=restored.page.query(restored.page.pending[0]);const qr=request(restored,'result');assert.deepEqual(qr.args,['1001','request-1']);qr.resolve(result(r.args[0]));await q;await tick()
 const button=restored.nodes(n=>n.type==='button'&&n.text==='按原内容继续原请求')[0];assert.ok(button);button.props.onClick();await tick();const replay=request(restored,'save');assert.deepEqual(replay.args,r.args);replay.resolve(receipt(replay.args[0]));await tick();assert.equal(restored.journal().all().length,0)
})
test('cold recovery of committed receipt sends no new write and refreshes current qualification separately',async t=>{
 const disk=storage(),j=intent.createOpeningProfileJournal(disk,scope),e=j.save('1001',body()),h=harness(t,{disk});const p=h.page.query(h.page.pending[0]);request(h,'result').resolve(result(e,'SUCCEEDED'));await p;await tick();assert.equal(h.requests.filter(r=>r.type==='save').length,0);assert.equal(h.events.length,1);assert.equal(h.journal().all().length,0)
})
test('version conflict preserves draft; clearing original requires result query before explicit adopt-current',async t=>{
 const h=harness(t);await fill(h);const p=h.page.submit(),r=request(h,'save');r.reject(Object.assign(new Error('conflict'),{code:3014}));await p;h.props.view={profile:profile('2','13'),supportedOperations:['READ','PROFILE_SAVE']};await tick()
 assert.equal(h.page.staleDraft,true);h.page.discardRejected(h.page.pending[0]);assert.equal(h.page.pending.length,1)
 const q=h.page.query(h.page.pending[0]);request(h,'result').resolve(result(r.args[0]));await q;h.page.discardRejected(h.page.pending[0]);await tick();assert.equal(h.page.pending.length,0);assert.equal(h.page.draft.openingOwnerId,'12');h.page.useLatestVersion();assert.equal(h.page.draft.expectedProfileVersion,'2');assert.equal(h.requests.filter(r=>r.type==='save').length,1)
})
test('unsaved and pending drafts survive refresh invalidation and disabled capability without auto-submit',async t=>{
 const h=harness(t);await fill(h);h.props.view=null;await tick();assert.equal(h.page.draft.reason,'核对负责人');h.props.view={profile:profile(),supportedOperations:['READ']};await tick();assert.equal(h.page.enabled,false);await h.page.submit();assert.equal(request(h,'save'),undefined)
 const e=h.journal().save('1001',body());h.storageEvent(h.disk.key(h.disk.length-1));await tick();assert.equal(h.page.pending.length,1);assert.equal(h.page.pending[0].entry.body.requestId,e.body.requestId)
})
test('identity changes discard late save UI effects but preserve original durable request',async t=>{
 const h=harness(t);await fill(h);const p=h.page.submit(),r=request(h,'save');h.changeIdentity();r.resolve(receipt(r.args[0]));await p;await tick();assert.equal(h.events.length,0);assert.equal(h.journal().all().length,1);assert.equal(h.page.draft,null);assert.equal(h.page.enabled,false)
})
test('read revocation and malformed owner responses fail without granting target choices',async t=>{
 const h=harness(t),r=request(h,'owners');r.resolve({page:1,pageSize:20,total:1,records:[{id:'12',displayName:'甲',phone:'secret'}]});await tick();assert.equal(h.page.owners.length,0);assert.match(h.page.ownerError,/核对/)
 h.perm.allowed=false;await tick();await h.page.loadOwners();assert.equal(h.requests.filter(r=>r.type==='owners').length,1);assert.equal(h.page.enabled,false)
})
test('out-of-order owner search ignores stale results',async t=>{
 const h=harness(t),old=request(h,'owners'),p=h.page.loadOwners(2),fresh=request(h,'owners');fresh.resolve({page:2,pageSize:20,total:21,records:[{id:'13',displayName:'乙'}]});await p;old.resolve({page:1,pageSize:20,total:1,records:[{id:'12',displayName:'甲'}]});await tick();assert.equal(h.page.owners[0].id,'13')
})
test('storage clear preserves the in-flight original key and requires fresh query before completion',async t=>{
 const h=harness(t);await fill(h);const p=h.page.submit(),r=request(h,'save');h.disk.clear();h.storageEvent(null);await tick();assert.equal(h.page.busy,false);assert.equal(h.page.pending.length,1);assert.equal(h.journal().all()[0].body.requestId,r.args[0].body.requestId);r.resolve(receipt(r.args[0]));await p;assert.equal(h.events.length,0)
})
test('cross-tab draft update during save is preserved and original completion can be queried',async t=>{
 const h=harness(t);await fill(h);const p=h.page.submit(),r=request(h,'save'),j=h.journal();j.writeDraft({...plain(h.page.draft),reason:'另一页内容'});h.storageEvent(Object.keys(h.disk.dump()).find(k=>k.includes(':draft:')));await tick();r.resolve(receipt(r.args[0]));await p;assert.equal(h.events.length,0);assert.equal(h.page.draft.reason,'另一页内容');assert.equal(j.all().length,1)
 const q=h.page.query(h.page.pending[0]);request(h,'result').resolve(result(r.args[0],'SUCCEEDED'));await q;assert.equal(j.readDraft('1001').reason,'另一页内容')
})
test('storage write failure prevents transport and shows actionable message',async t=>{
 const disk=storage(),h=harness(t,{disk});await fill(h);disk.setItem=()=>{throw new Error('storage quota')};await h.page.submit();assert.equal(request(h,'save'),undefined);assert.match(h.page.error,/storage quota/)
})
test('parent keys editor by explicit target and keeps instance outside transient read block',()=>{
 const s=fs.readFileSync(new URL('../src/pages/shop/ShopOpeningPage.vue',import.meta.url),'utf8');assert.match(s,/<\/template>\s*<OpeningCheckPanel[^>]+\/>\s*<OpeningProfileEditor :key="target" :target="target" :view="view" @saved="load"/)
})

test('permission revoked while owner search is in flight discards the returned choices',async t=>{
 const h=harness(t),r=request(h,'owners');h.perm.allowed=false;await tick();r.resolve({page:1,pageSize:20,total:1,records:[{id:'12',displayName:'甲'}]});await tick();assert.equal(h.page.owners.length,0)
})
test('fresh invalid owner qualification replaces cached choices while preserving typed draft',async t=>{
 const h=harness(t);await fill(h);assert.equal(h.page.owners[0].id,'12');h.props.view={profile:{...profile('1','12'),ownerState:'INVALID',openingOwnerName:null},supportedOperations:['READ','PROFILE_SAVE']};await tick();assert.equal(h.page.owners.some(o=>o.id==='12'),false);assert.equal(h.page.draft.reason,'核对负责人');const r=request(h,'owners');r.resolve({page:1,pageSize:20,total:1,records:[{id:'13',displayName:'新负责人'}]});await tick();assert.equal(h.page.owners[0].id,'13');assert.equal(h.page.draft.openingOwnerId,'12')
})
