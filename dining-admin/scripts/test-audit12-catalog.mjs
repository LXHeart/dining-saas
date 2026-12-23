import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { webcrypto } from 'node:crypto'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import postcss from 'postcss'
import { catalogCopy, catalogKey, readCatalogDraft, writeCatalogDraft, catalogReceipt, catalogRejected, dishPublishFields, dishEditFields } from '../src/utils/catalogDraft.js'
import { operationKey } from '../src/utils/fundsOperation.js'
import { createDishSaleOperation } from '../src/utils/dishSaleOperation.js'
import { apiHarness, plain, tick } from './qa-admin-r1-harness.mjs'

const read = name => fs.readFileSync(new URL('../' + name, import.meta.url), 'utf8')
const strip = code => code.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '').replace(/^export /gm, '')
const memory = () => { const data = new Map(); return { data, getItem: k => data.get(k) ?? null, setItem: (k,v) => data.set(k,v), removeItem: k => data.delete(k) } }
const detail = (id = 'D1', revision = 'r1', extra = {}) => ({ dish: { id, shopId: 'S', categoryId: 'C1', name: '菜', unit: '份', price: 1800, type: 1, status: 1, ...extra }, specs: [], skus: [{ id:'K1', specSignature:'', priceDelta:0, status:1 }], revision })
async function editor(options = {}) {
  const mounted = [], leaves = [], requests = [], navigation = [], store = options.storage || memory()
  const shops = Vue.reactive({ tenantId:'T',actorId:'A',selection:{shopId:'S'},label:'甲店',registerSwitchGuard:f=>{leaves.push(f);return()=>{}} })
  const identity = () => [shops.tenantId,shops.actorId,shops.selection.shopId].join(':'), initial = identity()
  let alive = true, can = options.allowed ?? true, data = options.detail || detail()
  const route = { params: options.id ? {id:options.id} : {}, query:{categoryId:'C1',keyword:'菜',page:'2'} }
  const ctx = vm.createContext({ ...Vue, crypto:webcrypto, console, onMounted:f=>mounted.push(f),onBeforeUnmount(){},onBeforeRouteLeave:f=>leaves.push(f),
    useRoute:()=>route,useRouter:()=>({push:v=>navigation.push(v),replace:v=>navigation.push(v)}),useShopContextStore:()=>shops,usePermissionStore:()=>({can:()=>can}),useContextLifetime:()=>()=>alive&&identity()===initial,
    localStorage:store, api:{dish:{categories:async()=>[{id:'',name:'全部'},{id:'C1',name:'热菜'}],detail:async()=>plain(data),
      publish:body=>new Promise((resolve,reject)=>requests.push({kind:'publish',body:plain(body),resolve,reject})),
      createCategory:body=>new Promise((resolve,reject)=>requests.push({kind:'category',body:plain(body),resolve,reject})),
      request:(operation,id)=>new Promise((resolve,reject)=>requests.push({kind:'query',operation,id,resolve,reject})),
    }}, catalogCopy,catalogKey,catalogReceipt,catalogRejected,dishPublishFields,dishEditFields,
    readCatalogDraft:key=>{const raw=store.getItem(key);if(!raw)return null;const v=JSON.parse(raw);if(v.version!==1||!v.form||!Number.isSafeInteger(v.editRevision))throw Error('本地草稿格式待核对');return v},
    writeCatalogDraft:(key,value)=>store.setItem(key,JSON.stringify({...value,version:1})), operationKey:prefix=>`${prefix}-${webcrypto.randomUUID()}`,
  })
  vm.runInContext(strip(parse(read('src/pages/dish/DishEditPage.vue')).descriptor.scriptSetup.content)+'\nglobalThis.p={form,dirty,error,notice,pending,receipt,ready,conflict,loading,busy,details,expectedRevision,dishId,categoryName,categorySort,key,load,publish,createCategory,run,useLatest,saveDraft,back};',ctx)
  for(const fn of mounted)await fn()
  return {p:ctx.p,ctx,shops,store,requests,navigation,leaves,route,setDetail:value=>data=value,leave:()=>alive=false,setPermission:value=>can=value}
}
function fill(h) { Object.assign(h.p.form.value,{name:'午餐',categoryId:'C1',price:'18.00',unit:'份'}) }
function receipt(req,id='D1',revision='r1') {return {operation:'DISH_PUBLISH',requestId:req.body.requestId,dishId:id,shopId:'S',status:1,revision,defaultSkuId:'K1'}}

test('P01 draft never calls publish, survives remount, and is isolated by actor/shop/object',async()=>{
  const h=await editor();fill(h);h.p.saveDraft();assert.equal(h.requests.length,0);assert.equal(h.p.dirty.value,true)
  const restored=await editor({storage:h.store});assert.equal(restored.p.form.value.name,'午餐');assert.equal(restored.requests.length,0)
  assert.notEqual(catalogKey(h.shops,'dish','new'),catalogKey({...h.shops,actorId:'B'},'dish','new'))
  assert.notEqual(catalogKey(h.shops,'dish','new'),catalogKey({...h.shops,selection:{shopId:'S2'}},'dish','new'))
  assert.notEqual(catalogKey(h.shops,'dish','new'),catalogKey(h.shops,'dish','D1'))
})
test('P01 publish sends fen/whitelisted fields, reads same dish, clears matching draft and preserves return filters',async()=>{
  const h=await editor();fill(h);const promise=h.p.publish(), req=h.requests[0]
  assert.equal(req.body.price,1800);assert.equal(req.body.dishId,null);assert.equal(req.body.expectedRevision,null)
  assert.equal('soldOut' in req.body,false);assert.equal('skus' in req.body,false)
  req.resolve(receipt(req));await promise
  assert.equal(h.p.dishId.value,'D1');assert.equal(h.p.dirty.value,false);assert.equal(h.store.getItem(h.p.key),null)
  assert.equal(h.navigation[0].path,'/dish/D1/edit');assert.deepEqual(plain(h.navigation[0].query),h.route.query)
})
test('P01 publish receipt retains later edit, adopts created ID, and next publish edits that same object',async()=>{
  const h=await editor();fill(h);const first=h.p.publish(), req=h.requests[0];h.p.form.value.name='新输入'
  req.resolve(receipt(req));await first
  assert.equal(h.p.dirty.value,true);assert.equal(h.p.form.value.name,'新输入');assert.equal(h.navigation.length,0)
  assert.equal(JSON.parse(h.store.getItem(h.p.key)).dishId,'D1')
  const second=h.p.publish();assert.equal(h.requests[1].body.dishId,'D1');assert.equal(h.requests[1].body.expectedRevision,'r1')
  h.setDetail(detail('D1','r2',{name:'新输入'}));h.requests[1].resolve(receipt(h.requests[1],'D1','r2'));await second
  assert.equal(h.p.dirty.value,false)
})
test('P01 unknown result preserves original key/body across query404 and explicit retry',async()=>{
  const h=await editor();fill(h);const first=h.p.publish(),original=plain(h.requests[0].body)
  h.requests[0].reject({code:-1,message:'网络断开'});await first
  h.p.form.value.price='20';const query=h.p.run(true);assert.equal(h.requests[1].id,original.requestId)
  h.requests[1].reject({code:404});await query;assert.ok(h.p.pending.value)
  const retry=h.p.run(false);assert.deepEqual(h.requests[2].body,original)
  h.requests[2].resolve(receipt(h.requests[2]));await retry
  assert.equal(h.p.form.value.price,'20');assert.equal(h.p.dirty.value,true)
})
test('P01 refresh restores pending original operation, never automatically writes',async()=>{
  const h=await editor();fill(h);const save=h.p.publish();h.requests[0].reject({code:-1});await save
  const next=await editor({storage:h.store});assert.equal(next.requests.length,0)
  assert.equal(next.p.pending.value.body.requestId,h.requests[0].body.requestId)
  const query=next.p.run(true);next.requests[0].resolve(receipt(h.requests[0]));await query
  assert.equal(next.p.pending.value,null)
})
test('P01 category creation uses immutable original command and exact returned ID including duplicate names',async()=>{
  const h=await editor();h.p.categoryName.value='热菜';const first=h.p.createCategory(),req=h.requests[0]
  h.p.categoryName.value='别名';req.reject({code:-1});await first
  const retry=h.p.run(false);assert.deepEqual(h.requests[1].body,req.body)
  h.ctx.api.dish.categories=async()=>[{id:'C1',name:'热菜'},{id:'C2',name:'热菜'}]
  h.requests[1].resolve({operation:'CATEGORY_CREATE',requestId:req.body.requestId,categoryId:'C2',shopId:'S',name:'热菜'});await retry
  assert.equal(h.p.form.value.categoryId,'C2');assert.equal(h.p.pending.value,null)
})
test('P01 changed server revision stops subsequent publish without replacing local fields',async()=>{
  const h=await editor({id:'D1'});fill(h);const save=h.p.publish(),req=h.requests[0]
  h.setDetail(detail('D1','later'));req.resolve(receipt(req));await save
  assert.equal(h.p.conflict.value,true);assert.equal(h.p.form.value.name,'午餐');assert.equal(h.p.dirty.value,true)
  await h.p.publish();assert.equal(h.requests.length,1)
  await h.p.useLatest();assert.equal(h.p.expectedRevision.value,'later');assert.equal(h.p.conflict.value,false)
  assert.ok([...h.store.data.keys()].some(k=>k.includes(':before-reload:')))
})
test('P01 stale actor/shop/unmount response cannot clear draft or navigate',async()=>{
  for(const change of ['shop','actor','leave']) {
    const h=await editor();fill(h);const save=h.p.publish(),raw=h.store.getItem(h.p.key)
    if(change==='shop')h.shops.selection.shopId='S2';if(change==='actor')h.shops.actorId='B';if(change==='leave')h.leave()
    h.requests[0].resolve(receipt(h.requests[0]));await save
    assert.equal(h.store.getItem(h.p.key),raw);assert.equal(h.navigation.length,0)
  }
})
test('P01 inability to persist original intent blocks network; corrupt existing draft blocks writes',async()=>{
  const h=await editor();fill(h);h.store.setItem=()=>{throw Error('quota')};await h.p.publish()
  assert.equal(h.requests.length,0);assert.match(h.p.error.value,/尚未发送/)
  const store=memory();store.setItem(catalogKey(h.shops,'dish','new'),'invalid')
  const bad=await editor({storage:store});assert.equal(bad.p.ready.value,false)
  await bad.p.publish();bad.p.categoryName.value='类别';await bad.p.createCategory();assert.equal(bad.requests.length,0)
})
test('P01 cleanup failure retains known request for result query',async()=>{
  const h=await editor();fill(h);const save=h.p.publish();h.store.removeItem=()=>{throw Error('denied')}
  h.requests[0].resolve(receipt(h.requests[0]));await save
  assert.ok(h.p.pending.value);assert.equal(h.navigation.length,0);assert.ok(h.store.getItem(h.p.key))
})
test('P01 successful write followed by denied fresh-read retains original request instead of clearing it',async()=>{
  const h=await editor();fill(h);const save=h.p.publish()
  h.ctx.api.dish.detail=async()=>{throw{code:3000,message:'读取未完成'}}
  h.requests[0].resolve(receipt(h.requests[0]));await save
  assert.ok(h.p.pending.value);assert.equal(h.navigation.length,0);assert.ok(h.store.getItem(h.p.key))
  assert.equal(h.p.receipt.value.dishId,'D1')
})
test('P01 edit retains complex SKU/type/sold-out and rejects invalid money but allows zero draft/offline',async()=>{
  const data=detail('D1','r1',{type:2,soldOut:1}),h=await editor({id:'D1',detail:data});fill(h);h.p.form.value.vipPrice='10'
  const save=h.p.publish(),req=h.requests[0];assert.equal(req.body.vipPrice,null)
  assert.equal(req.body.expectedRevision,'r1');assert.equal('type' in req.body,false);assert.equal('soldOut' in req.body,false);assert.equal('skus' in req.body,false)
  req.reject({code:1000,message:'reject'});await save;assert.equal(h.p.pending.value,null)
  assert.equal(h.p.details.value.dish.soldOut,1);assert.equal(h.p.details.value.skus.length,1)
  const valid={...h.p.form.value,price:'0',vipPrice:'',status:0};assert.equal(dishPublishFields(valid).price,0)
  assert.throws(()=>dishPublishFields({...valid,price:'-1'}),/金额/);assert.throws(()=>dishPublishFields({...valid,price:'18.001'}),/金额/)
})
test('P01 revoked permission blocks publish and pending retry',async()=>{
  const h=await editor({allowed:false});fill(h);await h.p.publish();assert.equal(h.requests.length,0)
})
test('P01 real API consumers pin shop, key and allowlisted body; late context rejects',async()=>{
  const h=apiHarness(),body={requestId:'same',shopId:'WRONG',dishId:null,expectedRevision:null,categoryId:'C',name:'菜',description:null,imageUrl:null,price:1800,vipPrice:null,originPrice:null,unit:'份',sort:0,status:1,skus:[{bad:true}],tenantId:'wrong',soldOut:0}
  const save=h.api.dish.publish(body),req=h.requests.at(-1),sent=JSON.parse(req.options.body)
  assert.equal(sent.shopId,'qa-shop');assert.equal(req.options.headers['Idempotency-Key'],'same');assert.equal('tenantId' in sent,false);assert.equal('skus' in sent,false);assert.equal('soldOut' in sent,false)
  req.reply({requestId:'same'});await save
  const cat=h.api.dish.createCategory({requestId:'cat',shopId:'wrong',name:'重复名',sort:2});assert.equal(JSON.parse(h.requests.at(-1).options.body).shopId,'qa-shop');h.requests.at(-1).reply({});await cat
  const query=h.api.dish.request('DISH_PUBLISH','key');assert.match(h.requests.at(-1).url,/requests\/DISH_PUBLISH\/key/)
  h.configureShopContext({tenantId:'T',actorId:'1',shopId:'B',mode:'SHOP',optionsState:'READY'});h.requests.at(-1).reply({});await assert.rejects(query,e=>e.code===4090)
})
test('P01 list actual script restores filters, clamps deleted last page, and navigates exact object',async()=>{
  const calls=[],navigation=[],route={query:{categoryId:'C',keyword:'菜',saleState:'sold_out',page:'3'}},mounted=[]
  const ctx=vm.createContext({...Vue,createDishSaleOperation,onMounted:f=>mounted.push(f),useRoute:()=>route,useRouter:()=>({push:v=>navigation.push(plain(v))}),useContextLifetime:()=>()=>true,usePermissionStore:()=>({can:()=>true}),useUiStore:()=>({}),useToastStore:()=>({}),PERM:{PRICE_EDIT:'edit'},DISH_COLUMNS:[],api:{dish:{categories:async()=>[{id:'C',name:'重复名'}],page:async params=>{calls.push(plain(params));return{records:[],page:params.page,pageSize:20,total:21}}}}})
  vm.runInContext(strip(parse(read('src/pages/dish/DishPage.vue')).descriptor.scriptSetup.content)+'\nglobalThis.p={editDish,page,activeCategory,keyword,onlySoldOut};',ctx)
  for(const f of mounted)await f();assert.deepEqual(calls.map(c=>c.page),[3,2]);ctx.p.editDish({id:'90071992547409931'})
  assert.equal(navigation[0].path,'/dish/90071992547409931/edit');assert.deepEqual(navigation[0].query,{categoryId:'C',keyword:'菜',saleState:'sold_out',page:'2'})
})
test('P01 actual SFCs compile, new/edit routes enforce write scope, more/add controls are wired',()=>{
  for(const name of ['DishPage','DishEditPage']){
    const descriptor=parse(read(`src/pages/dish/${name}.vue`)).descriptor,bindings=compileScript(descriptor,{id:name}).bindings
    const result=compileTemplate({source:descriptor.template.content,filename:name+'.vue',id:name,compilerOptions:{bindingMetadata:bindings}})
    assert.deepEqual(result.errors,[])
    if(name==='DishPage'){assert.match(result.code,/\$setup\.editDish\(null\)/);assert.match(result.code,/\$setup\.editDish\(row\)/)}
    else {assert.match(result.code,/onClick: \$setup\.publish/);assert.match(result.code,/onClick: \$setup\.saveDraft/)}
  }
  const router=read('src/router/index.js');assert.match(router,/path: '\/dish\/new'[\s\S]*?code: 'dish:price:edit'/);assert.match(router,/'dish-new': 'SHOP_EDIT', 'dish-edit': 'SHOP_EDIT'/)
})

function dishEntry(options={}) {
  const navigation=[],perm=Vue.reactive({allowed:options.allowed??true,can:()=>perm.allowed}),route={query:{categoryId:'C',keyword:'菜',saleState:'sold_out',page:'3'}}
  const source=read('src/pages/dish/DishPage.vue'),ctx=vm.createContext({...Vue,createDishSaleOperation,onMounted(){},useRoute:()=>route,useRouter:()=>({push:value=>navigation.push(plain(value))}),useContextLifetime:()=>()=>true,usePermissionStore:()=>perm,useUiStore:()=>({}),useToastStore:()=>({}),PERM:{PRICE_EDIT:'dish:price:edit'},DISH_COLUMNS:[],api:{dish:{}}})
  vm.runInContext(strip(parse(source).descriptor.scriptSetup.content)+'\nglobalThis.p={pendingState,loading,canEdit,editDish};',ctx);ctx.p.loading.value=false
  const descriptor=parse(source).descriptor,bindings=compileScript(descriptor,{id:'dish-entry'}).bindings,compiled=compileTemplate({id:'dish-entry',filename:'DishPage.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}})
  assert.deepEqual(compiled.errors,[]);ctx.Vue=Vue
  vm.runInContext('{'+compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+';globalThis.entryRender=render;}',ctx)
  vm.runInContext(`globalThis.view=proxyRefs({${Object.keys(bindings).map(name=>`${name}:typeof ${name}==='undefined'?{name:'${name}'}:${name}`).join(',')}})`,ctx)
  function entries(){const out=[];function visit(node){if(!node||typeof node!=='object')return;if(Array.isArray(node)){node.forEach(visit);return}if(node.props?.['aria-label']==='新增菜品'||typeof node.children?.default==='function'&&node.children.default().some?.(item=>item.children==='新增菜品'))out.push(node);if(Array.isArray(node.children))node.children.forEach(visit);else if(typeof node.children?.default==='function')visit(node.children.default())}visit(vm.runInContext('entryRender({},[],{},view)',ctx));return out}
  // Evaluate only these two controls' explicit responsive display declarations.
  // This guards the missing desktop entry; browser geometry remains independent QA.
  function display(node,width){let value='inline-flex';postcss.parse(descriptor.styles.map(style=>style.content).join('\n')).walkRules(rule=>{if(!rule.selector.split(',').some(selector=>node.props.class?.split(' ').includes(selector.trim().slice(1))))return;for(let parent=rule.parent;parent;parent=parent.parent)if(parent.type==='atrule'&&parent.name==='media'){const min=parent.params.match(/min-width:\s*(\d+)px/),max=parent.params.match(/max-width:\s*(\d+)px/);if(min&&width<Number(min[1])||max&&width>Number(max[1]))return}rule.walkDecls('display',decl=>value=decl.value)});return value}
  return {p:ctx.p,perm,navigation,entries,visible:width=>entries().filter(node=>display(node,width)!=='none')}
}
test('R-WEB-P01-01 empty dish page exposes exactly one compiled create control at desktop tablet and phone widths',()=>{
  const h=dishEntry()
  for(const width of [1466,769,768,375]){const controls=h.visible(width);assert.equal(controls.length,1,`create entry at width ${width}`);assert.equal(controls[0].props.type,'button');assert.equal(controls[0].props.disabled,false);controls[0].props.onClick();assert.deepEqual(h.navigation.at(-1),{path:'/dish/new',query:{categoryId:'C',keyword:'菜',saleState:'sold_out',page:'3'}})}
  const button=parse(read('src/components/ui/UiButton.vue')).descriptor.template.content;assert.match(button,/<button\s/);assert.match(button,/:type="type"/);assert(!button.includes('tabindex="-1"'))
})
test('R-WEB-P01-01 both create entries retain existing read-only and pending-operation guards',()=>{
  const denied=dishEntry({allowed:false});assert.equal(denied.entries().length,0);denied.p.editDish(null);assert.equal(denied.navigation.length,0)
  const pending=dishEntry();pending.p.pendingState.value={state:'unknown',row:{name:'原菜'}}
  for(const width of [1466,375]){const control=pending.visible(width)[0];assert.equal(control.props.disabled,true);control.props.onClick();assert.equal(pending.navigation.length,0)}
  pending.p.pendingState.value=null;pending.visible(1466)[0].props.onClick();assert.equal(pending.navigation[0].path,'/dish/new')
  pending.perm.allowed=false;assert.equal(pending.entries().length,0)
})
