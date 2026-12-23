import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { webcrypto } from 'node:crypto'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import { catalogCopy, catalogKey, catalogReceipt, catalogRejected, homePublishFields, shanghaiInput } from '../src/utils/catalogDraft.js'
import { money } from '../src/utils/format.js'
import { apiHarness, plain } from './qa-admin-r1-harness.mjs'

const read = name => fs.readFileSync(new URL('../' + name, import.meta.url), 'utf8')
const strip = code => code.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '').replace(/^export /gm, '')
const memory = () => { const data = new Map(); return { data, getItem:k=>data.get(k)??null,setItem:(k,v)=>data.set(k,v),removeItem:k=>data.delete(k) } }
const revision = number => String(number).repeat(64)
const dish = (id='101',extra={}) => ({id,shopId:'S',type:1,status:1,name:`菜${id}`,price:1800,vipPrice:null,imageUrl:'https://images.invalid/dish.jpg',soldOut:0,monthlySales:3,...extra})
const item = (id='101',extra={}) => ({itemId:`I${id}`,refType:1,refId:id,sort:0,available:true,reason:null,dish:{type:1,name:`菜${id}`,imageUrl:'https://images.invalid/dish.jpg',price:1800,vipPrice:null,soldOut:false,monthlySales:3},coupon:null,...extra})
const content = (id='501',rev=revision(1),items=[item()]) => ({block:{id,shopId:'S',type:3,title:'今日推荐',sort:0,status:1,startAt:null,endAt:null},items,revision:rev})
const previewResult = (body,invalid=[]) => ({renderModel:{block:{blockId:body.blockId,type:3,title:body.title,sort:body.sort,config:{}},items:body.items.filter(x=>!invalid.includes(x.dishId)).map(x=>item(x.dishId))},invalidRefs:invalid.map(refId=>({refId,reason:'下架'})),serverTime:'2026-12-01T12:00:00+08:00'})
async function editor(options={}) {
  const mounted=[],requests=[],navigation=[],store=options.storage||memory(),initialId=options.id||null
  const shops=Vue.reactive({tenantId:'T',actorId:'A',selection:{shopId:'S'},label:'甲店'}),who=()=>[shops.tenantId,shops.actorId,shops.selection.shopId].join(':'),identity=who()
  let alive=true,can=options.allowed??true,data=options.content||content(),detail=dish()
  const ctx=vm.createContext({...Vue,onMounted:f=>mounted.push(f),defineProps:()=>({blockId:initialId}),defineExpose(){},useShopContextStore:()=>shops,usePermissionStore:()=>({can:()=>can}),useContextLifetime:()=>()=>alive&&who()===identity,useRouter:()=>({replace:p=>navigation.push(p),push:p=>navigation.push(p)}),localStorage:store,money,
    catalogCopy,catalogKey,catalogReceipt,catalogRejected,homePublishFields,shanghaiInput,operationKey:prefix=>`${prefix}-${webcrypto.randomUUID()}`,
    readCatalogDraft:key=>{const raw=store.getItem(key);if(!raw)return null;const value=JSON.parse(raw);if(value.version!==1||!value.form||!Number.isSafeInteger(value.editRevision))throw Error('invalid draft');return value},
    writeCatalogDraft:(key,value)=>store.setItem(key,JSON.stringify({...value,version:1})),
    api:{homeBlock:{content:async()=>plain(data),preview:body=>new Promise((resolve,reject)=>requests.push({kind:'preview',body:plain(body),resolve,reject})),publish:body=>new Promise((resolve,reject)=>requests.push({kind:'publish',body:plain(body),resolve,reject})),request:id=>new Promise((resolve,reject)=>requests.push({kind:'query',id,resolve,reject}))},dish:{page:async()=>({records:[{id:'101',name:'菜101',price:18,status:'on_sale'}],total:1,page:1,pageSize:20}),detail:async()=>({dish:plain(detail)})}},
  })
  const source=read('src/pages/homeBlock/HomeBlockContentEditor.vue')
  vm.runInContext(strip(parse(source).descriptor.scriptSetup.content)+'\nglobalThis.p={form,key,blockId,ready,dirty,pending,busy,error,notice,conflict,expectedRevision,preview,previewError,previewBusy,loading,candidates,candidateError,candidatePage,keyword,lastReceipt,saveDraft,addDish,move,remove,previewDraft,publish,run,useLatest,load,loadCandidates,canLeave};',ctx)
  for(const fn of mounted)await fn()
  return{p:ctx.p,ctx,source,shops,store,requests,navigation,leave:()=>alive=false,setPermission:v=>can=v,setContent:v=>data=v,setDish:v=>detail=v}
}
async function prepare(h,invalid=[]) {
  const promise=h.p.previewDraft(),request=h.requests.at(-1)
  assert.equal(request.kind,'preview');request.resolve(previewResult(request.body,invalid));await promise
}
function receipt(request,id='501',rev=revision(1)) {return{requestId:request.body.requestId,operation:'HOME_PUBLISH',blockId:id,shopId:'S',revision:rev,status:request.body.status,online:request.body.status===1,publishedAt:'2026-12-01T12:00:00+08:00'}}
function fill(h) {h.p.form.value.title='午市精选';h.p.form.value.items=[item()]}

test('P03 empty draft, selected dishes and sorting never write online; same identity restores exact order',async()=>{
  const h=await editor();fill(h);h.setDish(dish('102'));await h.p.addDish({id:'102'});h.p.move(1,-1);h.p.saveDraft()
  assert.equal(h.requests.length,0);assert.equal(h.p.dirty.value,true)
  const next=await editor({storage:h.store});assert.deepEqual(plain(next.p.form.value.items.map(i=>i.refId)),['102','101']);assert.equal(next.requests.length,0)
  assert.notEqual(catalogKey(h.shops,'home-content','new'),catalogKey({...h.shops,actorId:'B'},'home-content','new'))
})
test('P03 selection rejects other shop, combo and offline; sold-out valid item remains explicit',async()=>{
  const h=await editor()
  for(const patch of [{shopId:'other'},{type:2},{status:0}]) {h.setDish(dish('102',patch));await h.p.addDish({id:'102'});assert.equal(h.p.form.value.items.length,0)}
  h.setDish(dish('102',{soldOut:1}));await h.p.addDish({id:'102'});assert.equal(h.p.form.value.items[0].dish.soldOut,true)
  await h.p.addDish({id:'102'});assert.equal(h.p.form.value.items.length,1)
})
test('P03 preview uses exact current ordered refs and never calls save/publish; edit invalidates old preview',async()=>{
  const h=await editor();fill(h);const promise=h.p.previewDraft(),req=h.requests[0]
  assert.deepEqual(req.body.items,[{dishId:'101'}]);assert.equal('requestId'in req.body,false)
  h.p.form.value.title='后来修改';req.resolve(previewResult(req.body));await promise
  assert.equal(h.p.preview.value,null);await h.p.publish();assert.equal(h.requests.length,1)
  await prepare(h);assert.equal(h.p.preview.value.renderModel.block.title,'后来修改');assert.equal(h.requests.filter(r=>r.kind==='publish').length,0)
})
test('P03 invalid references stay visible and removable, valid preview required for publish',async()=>{
  const h=await editor({id:'501',content:content('501',revision(1),[item('101',{available:false,reason:'已下架',dish:null}),item('102')])})
  assert.equal(h.p.form.value.items[0].available,false);await prepare(h,['101']);await h.p.publish();assert.equal(h.requests.filter(r=>r.kind==='publish').length,0)
  h.p.remove(0);assert.equal(h.p.form.value.items[0].refId,'102');assert.equal(h.p.preview.value,null)
  await prepare(h);const save=h.p.publish(),req=h.requests.at(-1);h.setContent(content('501',revision(2),[item('102')]));req.resolve(receipt(req,'501',revision(2)));await save
  assert.equal(h.p.pending.value,null);assert.equal(h.p.dirty.value,false)
})
test('P03 new publish makes one command, reads exact block and navigates to returned object',async()=>{
  const h=await editor();fill(h);await prepare(h);const save=h.p.publish(),req=h.requests.at(-1)
  assert.equal(req.body.blockId,null);assert.equal(req.body.expectedRevision,null);assert.equal(h.p.canLeave(),false)
  req.resolve(receipt(req));await save;assert.equal(h.p.dirty.value,false);assert.equal(h.store.getItem(h.p.key),null);assert.deepEqual(h.navigation,['/home-block/501/edit'])
})
test('P03 later title/enable/order input survives earlier publish, same block adopted for second request',async()=>{
  const h=await editor();fill(h);h.p.form.value.items.push(item('102'));await prepare(h);const save=h.p.publish(),req=h.requests.at(-1)
  h.p.form.value.title='新标题';h.p.form.value.status=0;h.p.move(1,-1)
  req.resolve(receipt(req));await save;assert.equal(h.p.dirty.value,true);assert.equal(h.p.blockId.value,'501');assert.equal(h.navigation.length,0)
  assert.equal(h.p.form.value.title,'新标题');assert.deepEqual(req.body.items,[{dishId:'101'},{dishId:'102'}]);assert.deepEqual(plain(h.p.form.value.items.map(i=>i.refId)),['102','101'])
  await prepare(h);const second=h.p.publish(),req2=h.requests.at(-1);assert.equal(req2.body.blockId,'501');assert.equal(req2.body.expectedRevision,revision(1));assert.equal(req2.body.status,0)
  h.setContent(content('501',revision(2),[item('102'),item('101')]));req2.resolve(receipt(req2,'501',revision(2)));await second;assert.equal(h.p.dirty.value,false)
})
test('P03 network unknown then404 preserves original body/key and query-only remount',async()=>{
  const h=await editor();fill(h);await prepare(h);const save=h.p.publish(),req=h.requests.at(-1);req.reject({code:-1});await save
  const next=await editor({storage:h.store});assert.equal(next.requests.length,0);assert.equal(next.p.pending.value.body.requestId,req.body.requestId)
  const query=next.p.run(true),qr=next.requests.at(-1);qr.reject({code:404});await query;assert.ok(next.p.pending.value)
  next.p.form.value.title='不同草稿';const retry=next.p.run(false),rr=next.requests.at(-1);assert.deepEqual(rr.body,req.body)
  rr.resolve(receipt(rr));await retry;assert.equal(next.p.form.value.title,'不同草稿');assert.equal(next.p.dirty.value,true)
})
test('P03 version rejection preserves local input, requires explicit current content reload',async()=>{
  const h=await editor({id:'501'});h.p.form.value.title='修改';await prepare(h);const save=h.p.publish(),req=h.requests.at(-1)
  req.reject({code:3000,message:'CATALOG_VERSION_CONFLICT'});await save;assert.equal(h.p.conflict.value,true);assert.equal(h.p.pending.value,null)
  await h.p.publish();assert.equal(h.requests.at(-1),req)
  h.setContent(content('501',revision(2)));await h.p.useLatest();assert.equal(h.p.expectedRevision.value,revision(2));assert.equal(h.p.conflict.value,false)
  assert.ok([...h.store.data.keys()].some(k=>k.includes(':before-reload:')))
})
test('P03 lost fresh-read after confirmed write never discards original request',async()=>{
  const h=await editor();fill(h);await prepare(h);const save=h.p.publish(),req=h.requests.at(-1)
  h.ctx.api.homeBlock.content=async()=>{throw{code:3000,message:'读取失败'}};req.resolve(receipt(req));await save
  assert.ok(h.p.pending.value);assert.equal(h.p.lastReceipt.value.blockId,'501');assert.equal(h.navigation.length,0)
})
test('P03 storage failure blocks new command and leaving; cleanup failure keeps original operation',async()=>{
  const h=await editor();fill(h);await prepare(h);h.store.setItem=()=>{throw Error('quota')};await h.p.publish()
  assert.equal(h.requests.length,1);assert.equal(h.p.canLeave(),false);assert.match(h.p.error.value,/草稿保存失败/)
  const c=await editor();fill(c);await prepare(c);const save=c.p.publish(),req=c.requests.at(-1);c.store.removeItem=()=>{throw Error('denied')};req.resolve(receipt(req));await save
  assert.ok(c.p.pending.value);assert.equal(c.navigation.length,0);assert.ok(c.store.getItem(c.p.key))
})
test('P03 actor/shop/unmount late publish cannot clear draft, notice or navigate',async()=>{
  for(const kind of ['actor','shop','unmount']){
    const h=await editor();fill(h);await prepare(h);const save=h.p.publish(),req=h.requests.at(-1),raw=h.store.getItem(h.p.key)
    if(kind==='actor')h.shops.actorId='B';if(kind==='shop')h.shops.selection.shopId='S2';if(kind==='unmount')h.leave()
    req.resolve(receipt(req));await save;assert.equal(h.store.getItem(h.p.key),raw);assert.equal(h.navigation.length,0);assert.equal(h.p.notice.value,'')
  }
})
test('P03 failed or mismatched preview cannot unlock publish; stale candidate page cannot replace current search',async()=>{
  const h=await editor();fill(h);const first=h.p.previewDraft();h.requests.at(-1).reject(Error('预览失败'));await first;assert.equal(h.p.preview.value,null)
  const second=h.p.previewDraft(),req=h.requests.at(-1),wrong=previewResult(req.body);wrong.renderModel.items[0].refId='999';req.resolve(wrong);await second;assert.equal(h.p.preview.value,null)
  const calls=[];h.ctx.api.dish.page=params=>new Promise(resolve=>calls.push({params,resolve}));const a=h.p.loadCandidates(1),b=h.p.loadCandidates(2)
  calls[1].resolve({records:[{id:'202'}],total:21});await b;calls[0].resolve({records:[{id:'201'}],total:21});await a
  assert.equal(h.p.candidates.value[0].id,'202');assert.equal(h.p.candidatePage.value,2)
})
test('P03 time roundtrip preserves milliseconds and explicit Shanghai offset; invalid values refused',()=>{
  const form={title:'块',sort:0,status:1,startAt:'2026-12-01T10:30:40.123',endAt:'2026-12-01T11:30:40.124',items:[item()]}
  const data=homePublishFields(form);assert.equal(data.startAt,'2026-12-01T10:30:40.123+08:00')
  assert.equal(shanghaiInput('2026-12-01T02:30:40.123Z'),form.startAt);assert.equal(shanghaiInput('2026-12-01T10:30:40.123'),form.startAt)
  assert.throws(()=>homePublishFields({...form,endAt:form.startAt}),/晚于/);assert.throws(()=>homePublishFields({...form,startAt:'2026-02-30T10:00'}),/不合法/)
  assert.equal(homePublishFields({...form,startAt:'',endAt:''}).startAt,null)
})
test('P03 actual API consumers use fixed routes, current shop, narrow refs and key',async()=>{
  const h=apiHarness(),body={blockId:null,title:'块',sort:0,status:1,startAt:null,endAt:null,items:[{dishId:'101',refType:2,snapshot:'bad'}],shopId:'other',tenantId:'wrong',configJson:'bad'}
  const pre=h.api.homeBlock.preview(body),req=h.requests.at(-1),sent=JSON.parse(req.options.body)
  assert.match(req.url,/\/admin\/home\/block\/preview$/);assert.equal(sent.shopId,'qa-shop');assert.deepEqual(sent.items,[{dishId:'101'}]);assert.equal('tenantId'in sent,false);assert.equal('configJson'in sent,false);assert.equal(req.options.headers['Idempotency-Key'],undefined);req.reply({});await pre
  const pub=h.api.homeBlock.publish({...body,requestId:'key',expectedRevision:null}),pr=h.requests.at(-1);assert.equal(pr.options.headers['Idempotency-Key'],'key');pr.reply({});await pub
  const query=h.api.homeBlock.request('original');assert.match(h.requests.at(-1).url,/\/admin\/home\/requests\/original$/);h.requests.at(-1).reply({});await query
})
test('P03 compiled component binds image/name/price preview and real page loads this editor',()=>{
  for(const name of ['HomeBlockContentEditor','HomeBlockPage','HomeBlockEditPage']){
    const descriptor=parse(read(`src/pages/homeBlock/${name}.vue`)).descriptor,bindings=compileScript(descriptor,{id:name}).bindings
    const result=compileTemplate({id:name,filename:name+'.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}});assert.deepEqual(result.errors,[])
    if(name==='HomeBlockContentEditor'){assert.match(result.code,/onClick: \$setup\.previewDraft/);assert.match(result.code,/onClick: \$setup\.publish/);assert.match(result.code,/item\.dish\.name/);assert.match(result.code,/item\.dish\.price \/ 100/)}
    if(name==='HomeBlockEditPage')assert.match(result.code,/\$setup\["HomeBlockContentEditor"\]/)
  }
})
test('P03 mobile edit uses actual router and type3 desktop opens content; unsaved list stays put',async()=>{
  const navigations=[],mounted=[],ctx=vm.createContext({...Vue,onMounted:f=>mounted.push(f),onBeforeUnmount(){},onBeforeRouteLeave(){},useRouter:()=>({push:p=>navigations.push(p)}),useUiStore:()=>({form:'mobile'}),useToastStore:()=>({success(){}}),useContextLifetime:()=>()=>true,useShopContextStore:()=>({tenantId:'T',actorId:'A',selection:{shopId:'S'},registerSwitchGuard:()=>()=>{}}),localStorage:memory(),window:{matchMedia:()=>({matches:false,addEventListener(){}})},api:{homeBlock:{list:async()=>[{id:'501',type:'菜品推荐',name:'推荐',enabled:true,seq:0}]}}})
  vm.runInContext(strip(read('src/utils/homeBlockRevision.js')),ctx)
  vm.runInContext(strip(parse(read('src/pages/homeBlock/HomeBlockPage.vue')).descriptor.scriptSetup.content)+'\nglobalThis.p={edit,createRecommendation,dirty,error,blocks,ui};',ctx)
  for(const fn of mounted)await fn();ctx.p.edit(ctx.p.blocks.value[0]);assert.deepEqual(navigations,['/home-block/501/edit'])
  ctx.p.ui.form='desktop';ctx.p.edit(ctx.p.blocks.value[0]);assert.equal(navigations.length,2)
  ctx.p.dirty.value=true;ctx.p.edit(ctx.p.blocks.value[0]);ctx.p.createRecommendation();assert.equal(navigations.length,2);assert.match(ctx.p.error.value,/先保存/)
})

function nodes(h) {
  const descriptor=parse(h.source).descriptor,bindings=compileScript(descriptor,{id:'p03-events'}).bindings
  const compiled=compileTemplate({id:'p03-events',filename:'HomeBlockContentEditor.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}})
  h.ctx.Vue=Vue
  vm.runInContext('{'+compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+'\nglobalThis.compiledRender=render;}',h.ctx)
  vm.runInContext(`globalThis.view=proxyRefs({${Object.keys(bindings).map(name=>`${name}:typeof ${name}==='undefined'?{name:'${name}'}:${name}`).join(',')}})`,h.ctx)
  const out=[]
  function visit(node){if(!node||typeof node!=='object')return;if(Array.isArray(node)){node.forEach(visit);return}out.push(node);if(Array.isArray(node.children))node.children.forEach(visit);else if(typeof node.children?.default==='function')visit(node.children.default())}
  visit(vm.runInContext('compiledRender({},[],props,view)',h.ctx));return out
}
const invoke=(handler,value)=>{for(const fn of Array.isArray(handler)?handler:[handler])fn(value)}
test('P03 compiled title/switch/reorder/preview/publish events consume real script state',async()=>{
  const h=await editor();fill(h);h.p.form.value.items.push(item('102'))
  let rendered=nodes(h)
  invoke(rendered.find(n=>n.props?.label==='区块标题').props['onUpdate:modelValue'],'事件标题')
  invoke(rendered.find(n=>n.props?.label==='发布后启用').props['onUpdate:modelValue'],false)
  invoke(rendered.find(n=>n.props?.['aria-label']==='菜102 上移').props.onClick)
  assert.equal(h.p.form.value.title,'事件标题');assert.equal(h.p.form.value.status,0);assert.equal(h.p.form.value.items[0].refId,'102')
  const pre=rendered.find(n=>n.props?.onClick===h.p.previewDraft).props.onClick();h.requests.at(-1).resolve(previewResult(h.requests.at(-1).body));await pre
  const previewMarkup=nodes(h);assert.ok(previewMarkup.some(n=>n.type==='img'&&n.props.alt==='菜101'))
  const save=previewMarkup.find(n=>n.props?.onClick===h.p.publish).props.onClick(),req=h.requests.at(-1)
  assert.equal(req.body.status,0);assert.deepEqual(req.body.items,[{dishId:'102'},{dishId:'101'}]);req.resolve(receipt(req));await save
})
test('P03 parent chooses new/type3 content editor and rejects legacy save for it; old types stay legacy',async()=>{
  for(const kind of ['new','recommend','banner']){
    const mounted=[],route={name:kind==='new'?'home-block-new':'home-block-edit',params:kind==='new'?{}:{id:'501'}},calls=[],store=memory()
    const ctx=vm.createContext({...Vue,onMounted:f=>mounted.push(f),onBeforeUnmount(){},onBeforeRouteLeave(){},useRoute:()=>route,useRouter:()=>({back(){}}),useToastStore:()=>({success(){}}),useContextLifetime:()=>()=>true,useShopContextStore:()=>({tenantId:'T',actorId:'A',selection:{shopId:'S'},registerSwitchGuard:()=>()=>{}}),localStorage:store,api:{homeBlock:{list:async()=>{calls.push('list');return[{id:'501',name:'块',type:kind==='recommend'?'菜品推荐':'banner'}]},save:async()=>calls.push('save')}}})
    vm.runInContext(strip(read('src/utils/homeBlockRevision.js')),ctx)
    vm.runInContext(strip(parse(read('src/pages/homeBlock/HomeBlockEditPage.vue')).descriptor.scriptSetup.content)+'\nglobalThis.p={contentMode,save};',ctx)
    for(const f of mounted)await f();assert.equal(ctx.p.contentMode.value,kind!=='banner')
    if(kind==='new')assert.equal(calls.length,0)
    await ctx.p.save();assert.equal(calls.includes('save'),kind==='banner')
  }
})
test('P03 corrupted saved body and revoked permission cannot issue publication',async()=>{
  const h=await editor();fill(h);h.p.saveDraft();const saved=JSON.parse(h.store.getItem(h.p.key));saved.pending={operation:'WRONG',body:{requestId:'x'},editRevision:0};h.store.setItem(h.p.key,JSON.stringify(saved))
  const bad=await editor({storage:h.store});assert.equal(bad.p.ready.value,false);await bad.p.publish();assert.equal(bad.requests.length,0)
  const denied=await editor({allowed:false});fill(denied);await denied.p.previewDraft();await denied.p.publish();assert.equal(denied.requests.length,0)
})
test('P03 preview started during create cannot carry over after server assigns block identity',async()=>{
  const h=await editor();fill(h);await prepare(h);const saving=h.p.publish(),publishRequest=h.requests.at(-1)
  h.p.form.value.title='后续草稿';const checking=h.p.previewDraft(),previewRequest=h.requests.at(-1)
  publishRequest.resolve(receipt(publishRequest));await saving
  previewRequest.resolve(previewResult(previewRequest.body));await checking
  assert.equal(h.p.blockId.value,'501');assert.equal(h.p.preview.value,null);assert.equal(h.p.dirty.value,true)
  await h.p.publish();assert.equal(h.requests.filter(x=>x.kind==='publish').length,1)
})
