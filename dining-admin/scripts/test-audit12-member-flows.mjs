import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import { ASSET_KINDS, assetValue, flowPage, sourceFields, storedRefundSource, storedRefundView } from '../src/utils/memberAsset.js'
import { apiHarness, plain, storage, tick } from './qa-admin-r1-harness.mjs'
const read = path => fs.readFileSync(new URL('../' + path, import.meta.url), 'utf8')
const strip = text => text.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '')
const flow = (id,kind='POINT') => ({flowId:String(id),kind,amount:1,beforeBalance:10,afterBalance:11,occurredAt:'2026-12-01T12:00:00+08:00',source:{canOpen:true,type:'ORDER',orderNo:'real-order'}})
const batch = (page=1,kind='POINT',snapshot='45') => ({page,pageSize:20,total:45,snapshotMaxId:snapshot,nextCursor:String(page===1?26:page===2?6:1),hasMore:page<3,records:Array.from({length:page===3?5:20},(_,i)=>flow(45-(page-1)*20-i,kind))})
function harness(options={}) {
 const mounted=[],unmounted=[],calls=[],navigation=[],store=options.storage||storage(),route=Vue.reactive({params:{id:'55'},query:{listPage:'3',listKeyword:'林'}}),perm=Vue.reactive({user:{id:'11',merchantId:'22'},shopScope:{mode:'ALL'},granted:true,grants:options.grants||null,can(code){return this.granted && (!this.grants || this.grants.includes(code))}})
 let token='token'
 const ctx=vm.createContext({...Vue,ASSET_KINDS,assetValue,flowPage,sourceFields,storedRefundSource,storedRefundView,sessionStorage:store,getToken:()=>token,useRoute:()=>route,useRouter:()=>({push:value=>navigation.push(value)}),usePermissionStore:()=>perm,onMounted:fn=>mounted.push(fn),onBeforeUnmount:fn=>unmounted.push(fn),api:{account:{memberAssetFlows:(id,query)=>new Promise((resolve,reject)=>calls.push({type:'page',id,query:plain(query),resolve,reject})),memberAssetSource:(id,kind,flowId)=>new Promise((resolve,reject)=>calls.push({type:'source',id,kind,flowId,resolve,reject}))}}})
 const source=read('src/pages/member/MemberAssetPage.vue')
 vm.runInContext(strip(parse(source).descriptor.scriptSetup.content)+'\nglobalThis.p={kind,dateStart,dateEnd,rows,page,total,hasMore,snapshot,cursors,loading,error,storageError,source,sourceOpen,sourceError,sourceBusy,applied,retry,load,applyFilters,retryLoad,restore,openSource,closeSource,backToMembers,openAdjustment,canOpenAdjustment,storedRefund};',ctx)
 return {p:ctx.p,ctx,source,route,perm,calls,store,navigation,mounted,leave:()=>unmounted.forEach(fn=>fn()),token:value=>token=value}
}
async function loaded(h=harness()){const promise=h.p.restore();h.calls.at(-1).resolve(batch());await promise;return h}
async function next(h,page){const pending=h.p.load(page);h.calls.at(-1).resolve(batch(page,h.p.kind.value));await pending}
test('P05 true 20/20/5 pages keep snapshot and server cursor; backward traversal uses cached cursor',async()=>{
 const h=await loaded();assert.equal(h.p.rows.value.length,20);await next(h,2);assert.equal(h.calls[1].query.snapshotMaxId,'45');assert.equal(h.calls[1].query.cursorBeforeId,'26');assert.equal(h.p.rows.value[0].flowId,'25');await next(h,3);assert.equal(h.calls[2].query.cursorBeforeId,'6');assert.equal(h.p.rows.value.length,5);assert.equal(h.p.hasMore.value,false);await next(h,2);assert.equal(h.calls[3].query.cursorBeforeId,'26')
})
test('P05 repeated next is single flight; failed next retains rows/page and exact query for retry',async()=>{
 const h=await loaded(),p=h.p.load(2);await h.p.load(2);assert.equal(h.calls.length,2);h.calls[1].reject(Error('network'));await p;assert.equal(h.p.page.value,1);assert.equal(h.p.rows.value[0].flowId,'45');const retry=h.p.retryLoad();assert.deepEqual(h.calls[2].query,h.calls[1].query);h.calls[2].resolve(batch(2));await retry;assert.equal(h.p.page.value,2)
})
test('P05 filter switch starts new snapshot and rejects old page result',async()=>{
 const h=await loaded(),old=h.p.load(2);h.p.kind.value='GIFT';h.p.dateStart.value='2026-11-01';h.p.dateEnd.value='2026-12-01';const fresh=h.p.applyFilters();assert.equal(h.calls.at(-1).query.snapshotMaxId,undefined);assert.equal(h.calls.at(-1).query.dateEnd,'2026-12-01');h.calls.at(-1).resolve({...batch(1,'GIFT','90'),total:20,hasMore:false});await fresh;h.calls[1].resolve(batch(2));await old;assert.equal(h.p.applied.value.kind,'GIFT');assert.equal(h.p.snapshot.value,'90');assert.equal(h.p.page.value,1)
})
test('P05 dates must be paired and ascending; invalid filter leaves known page untouched',async()=>{
 const h=await loaded();h.p.dateStart.value='2026-12-01';await h.p.applyFilters();assert.equal(h.calls.length,1);assert.equal(h.p.rows.value.length,20);h.p.dateEnd.value='2026-11-01';await h.p.applyFilters();assert.equal(h.calls.length,1)
})
test('P05 page21 authorized source comes from fresh endpoint; close rereads same page and filter',async()=>{
 const h=await loaded();await next(h,2);const opening=h.p.openSource(h.p.rows.value[0]);assert.equal(h.calls.at(-1).flowId,'25');h.calls.at(-1).resolve({type:'ORDER',businessNo:'real-order',orderNo:'real-order',canOpen:true,detail:{orderNo:'real-order',status:1,payAmount:1900}});await opening;assert.equal(h.p.source.value.detail.payAmount,1900);const close=h.p.closeSource();assert.equal(h.calls.at(-1).query.cursorBeforeId,'26');assert.equal(h.calls.at(-1).query.snapshotMaxId,'45');h.calls.at(-1).resolve(batch(2));await close;assert.equal(h.p.page.value,2)
})
test('P05 source rejection removes identifiers and uses reason, never guesses order routing',async()=>{
 const h=await loaded(),opening=h.p.openSource({...flow(45),bizNo:'ORDER-fake'});h.calls.at(-1).resolve({type:'ORDER',businessNo:'leaky',orderNo:'leaky',canOpen:false,reason:'无原门店权限',detail:{payAmount:1}});await opening;assert.deepEqual(plain(h.p.source.value),{type:'NONE',canOpen:false,reason:'无原门店权限'});assert.equal(h.navigation.length,0)
})
test('P05 closed source late result cannot reopen sensitive detail',async()=>{
 const h=await loaded(),opening=h.p.openSource(flow(45)),sourceCall=h.calls.at(-1),closing=h.p.closeSource();sourceCall.resolve({canOpen:true,type:'ORDER',detail:{payAmount:1}});await opening;h.calls.at(-1).resolve(batch());await closing;assert.equal(h.p.source.value,null);assert.equal(h.p.sourceOpen.value,false)
})
test('P05 restore keeps walked cursor and list search/page while rereading network',async()=>{
 const h=await loaded();await next(h,2);await next(h,3);h.p.backToMembers();assert.deepEqual(plain(h.navigation[0]),{path:'/member',query:{page:'3',keyword:'林'}});const restored=harness({storage:h.store}),p=restored.p.restore();assert.equal(restored.calls[0].query.page,3);assert.equal(restored.calls[0].query.cursorBeforeId,'6');restored.calls[0].resolve(batch(3));await p;assert.equal(restored.p.rows.value.length,5)
})
test('P05 permission revocation hides rows and sources; late responses cannot restore them',async()=>{
 const h=await loaded(),p=h.p.openSource(flow(45));h.perm.granted=false;await Vue.nextTick();h.calls.at(-1).resolve({canOpen:true,type:'ORDER',detail:{payAmount:1}});await p;assert.equal(h.p.rows.value.length,0);assert.equal(h.p.source.value,null);assert.match(h.p.error.value,/权限/)
})
test('P05 member switch and unmount reject stale page responses',async()=>{
 for(const mode of ['member','unmount','token']){const h=await loaded(),p=h.p.load(2);if(mode==='member'){h.route.params.id='56';await Vue.nextTick()}if(mode==='unmount')h.leave();if(mode==='token')h.token('other');h.calls[1].resolve(batch(2));await p;assert.notEqual(h.p.page.value,2);if(mode==='member'){assert.equal(h.calls.at(-1).id,'56');h.calls.at(-1).resolve(batch());await tick()}}
})
test('P05 count and money never coerce null/unsafe values to zero; source statuses stay separate',()=>{
 assert.equal(assetValue(null,'POINT'),'不可用');assert.equal(assetValue(Number.MAX_SAFE_INTEGER+1,'GIFT'),'不可用');assert.equal(assetValue(0,'GROWTH'),'0 成长值');assert.equal(assetValue(-102,'GIFT',true),'¥-1.02');assert.equal(assetValue(102,'POINT',true),'+102 积分');
 const f=(type,detail)=>sourceFields({type,canOpen:true,detail});assert.equal(f('ORDER',{status:1}).find(x=>x.key==='status').text,'已支付');assert.equal(f('REFUND',{status:1}).find(x=>x.key==='status').text,'退款成功');assert.equal(f('RECHARGE',{status:1}).find(x=>x.key==='status').text,'已入账');assert.equal(f('REFUND',{pointBack:100}).find(x=>x.key==='pointBack').text,'100 积分');assert.equal(f('RECHARGE',{}).find(x=>x.key==='giftAmount').text,'不可用')
})
test('P05 malformed cursor and changed snapshot rejected before replacing visible page',()=>{
 assert.throws(()=>flowPage({...batch(2),snapshotMaxId:'46'},{page:2,kind:'POINT',snapshotMaxId:'45'}));assert.throws(()=>flowPage({...batch(),nextCursor:'bad'},{page:1,kind:'POINT'}));assert.throws(()=>flowPage({...batch(),snapshotMaxId:45},{page:1,kind:'POINT'}))
})
test('P05 actual API sends only tenant shared flow filters and preserves string IDs without current shop',async()=>{
 const h=apiHarness(),p=h.api.account.memberAssetFlows('9007199254740993',{kind:'GIFT',page:2,pageSize:20,dateStart:'2026-11-01',dateEnd:'2026-12-01',snapshotMaxId:'9007199254740992',cursorBeforeId:'9007199254740991',shopId:'wrong',memberId:'other'}),req=h.requests[0];assert.match(req.url,/member\/9007199254740993\/asset-flows/);assert(!req.url.includes('shopId'));assert(!req.url.includes('memberId='));h.configureShopContext({tenantId:'qa-tenant',actorId:'qa-actor',shopId:'another',mode:'SHOP',optionsState:'READY'});req.reply(batch(2,'GIFT'));await p;const source=h.api.account.memberAssetSource('55','GROWTH','123');assert.match(h.requests.at(-1).url,/55\/asset-flows\/GROWTH\/123\/source$/);h.requests.at(-1).reply({canOpen:false});await source
})
test('P05 compiled controls wire real filter, page, source and return handlers',()=>{
 const h=harness(),descriptor=parse(h.source).descriptor,bindings=compileScript(descriptor,{id:'p05'}).bindings,compiled=compileTemplate({id:'p05',filename:'MemberAssetPage.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}});assert.deepEqual(compiled.errors,[]);assert.match(compiled.code,/\$setup\.applyFilters/);assert.match(compiled.code,/\$setup\.load\(\$setup\.page \+ 1\)/);assert.match(compiled.code,/\$setup\.openSource\(row\)/);assert.match(compiled.code,/\$setup\.sourceFields\(\$setup\.source\)/);assert.match(compiled.code,/\$setup\.closeSource/)
})
test('P05 compiled form submit and next button execute current query and rows, not test-only handlers',async()=>{
 const h=await loaded(),descriptor=parse(h.source).descriptor,bindings=compileScript(descriptor,{id:'p05-events'}).bindings,compiled=compileTemplate({id:'p05-events',filename:'MemberAssetPage.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}})
 h.ctx.Vue=Vue
 vm.runInContext('{'+compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+';globalThis.rendered=render;}',h.ctx)
 vm.runInContext(`globalThis.view=proxyRefs({${Object.keys(bindings).map(name=>`${name}:typeof ${name}==='undefined'?{name:'${name}'}:${name}`).join(',')}})`,h.ctx)
 function nodes(){const out=[];function visit(n){if(!n||typeof n!=='object')return;if(Array.isArray(n)){n.forEach(visit);return}out.push(n);if(Array.isArray(n.children))n.children.forEach(visit);else if(typeof n.children?.default==='function')visit(n.children.default())}visit(vm.runInContext('rendered({},[],{},view)',h.ctx));return out}
 const nextNode=nodes().find(n=>typeof n.children?.default==='function'&&n.children.default().some?.(c=>c.children==='下一页'))
 assert.equal(nextNode.props.disabled,false);const p=nextNode.props.onClick();h.calls.at(-1).resolve(batch(2));await p;assert.equal(h.p.page.value,2)
 const select=nodes().find(n=>n.type==='select');select.props['onUpdate:modelValue']('GROWTH');const submit=nodes().find(n=>n.type==='form').props.onSubmit({preventDefault(){}});assert.equal(h.calls.at(-1).query.kind,'GROWTH');assert.equal(h.calls.at(-1).query.snapshotMaxId,undefined);h.calls.at(-1).resolve(batch(1,'GROWTH'));await submit;assert.equal(h.p.kind.value,'GROWTH')
})

function sourceNodes(h) {
 const descriptor=parse(h.source).descriptor,bindings=compileScript(descriptor,{id:'stored-refund'}).bindings,compiled=compileTemplate({id:'stored-refund',filename:'MemberAssetPage.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}})
 assert.deepEqual(compiled.errors,[]);h.ctx.Vue=Vue
 vm.runInContext('{'+compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+';globalThis.sourceRender=render;}',h.ctx)
 vm.runInContext(`globalThis.sourceView=proxyRefs({${Object.keys(bindings).map(name=>`${name}:typeof ${name}==='undefined'?{name:'${name}'}:${name}`).join(',')}})`,h.ctx)
 const out=[];function visit(n){if(!n||typeof n!=='object')return;if(Array.isArray(n)){n.forEach(visit);return}out.push(n);if(Array.isArray(n.children))n.children.forEach(visit);else if(typeof n.children?.default==='function')visit(n.children.default())}visit(vm.runInContext('sourceRender({},[],{},sourceView)',h.ctx));return out
}
const sourceText = h => sourceNodes(h).filter(n=>typeof n.children==='string').map(n=>n.children).join('\n')
const sourceButton = (h,text) => sourceNodes(h).find(n=>typeof n.children?.default==='function'&&n.children.default().some?.(c=>c.children===text))
const actualStoredChain = JSON.parse(fs.readFileSync(new URL('./fixtures/member-stored-refund-v1/source-first-chain.json',import.meta.url),'utf8'))
test('AD011 real producer response -> actual source helper -> compiled source handler and all segment rows',async()=>{
 const h=await loaded(),dto=actualStoredChain.adminSource
 h.p.rows.value=[{...flow(dto.detail.flow.flowId,'PRINCIPAL'),...dto.detail.flow,kind:'PRINCIPAL'}]
 const opening=sourceButton(h,'查看来源').props.onClick(),request=h.calls.at(-1)
 assert.equal(request.kind,'PRINCIPAL');assert.equal(request.flowId,dto.detail.flow.flowId);request.resolve(dto);await opening
 assert.equal(h.p.source.value.orderNo,null);assert.equal(h.p.storedRefund.value.segments.length,2)
 const visible=sourceText(h);for(const text of [dto.businessNo,'部分或全部分段已关闭','该退款分段关闭，本金已恢复到账户','+¥2.00','MR12RC897118672761','MR12RC897118672766','已确认退款','已关闭'])assert(visible.includes(text),text)
 assert.equal(h.navigation.length,0);assert.equal(sourceButton(h,'查看申请与复核记录'),undefined)
 const debit=actualStoredChain.debitSource,p=h.p.openSource({...flow(debit.detail.flow.flowId,'PRINCIPAL'),...debit.detail.flow,kind:'PRINCIPAL'});h.calls.at(-1).resolve(debit);await p
 assert.match(sourceText(h),/受理时扣减本金，不代表渠道退款已到账/);assert.match(sourceText(h),/¥-3.00/)
})
test('AD011 all101 safe segments render in sequence; unknown/null never implies zero or completion and internal fields stay absent',async()=>{
 const h=await loaded(),dto=plain(actualStoredChain.adminSource)
 dto.detail.segments=Array.from({length:101},(_,i)=>({seq:101-i,rechargeNo:`RC${101-i}`,amount:1,status:i===0?null:0,channelStatus:i===0?null:'PROCESSING',channelConfirmedAt:null,paymentNo:'SECRET-payment'}));dto.detail.refundAmount=101;dto.detail.integrity='UNVERIFIED';dto.detail.refundAmount=null;dto.detail.flow.effect='UNVERIFIED';dto.detail.flow.segmentSeq=null;dto.reason='退款分段关联或金额不完整，来源待核';dto.detail.wxRefundId='SECRET-refund';dto.detail.operatorId='SECRET-operator'
 const p=h.p.openSource({...flow(dto.detail.flow.flowId,'PRINCIPAL')});h.calls.at(-1).resolve(dto);await p
 assert.equal(h.p.storedRefund.value.segments.length,101);assert.equal(h.p.storedRefund.value.segments[0].seq,1);assert.equal(h.p.storedRefund.value.segments[100].seq,101)
 const markup=sourceText(h);assert(markup.includes('RC101'));assert(markup.includes('RC1'));assert(markup.includes('历史记录待核'));assert(markup.includes('不可用'));assert(markup.includes(dto.reason));assert(!markup.includes('SECRET'));assert(!JSON.stringify(h.p.source.value).includes('SECRET'));assert.equal(h.navigation.length,0)
})
test('AD011 missing detail and malformed source expose real retry button; denied source preserves visible flow amount',async()=>{
 const dto=actualStoredChain.adminSource,h=await loaded(),row={...flow(dto.detail.flow.flowId,'PRINCIPAL'),amount:200,beforeBalance:0,afterBalance:200};h.p.rows.value=[row]
 const p=h.p.openSource(row);h.calls.at(-1).resolve({...dto,detail:null});await p;assert.match(sourceText(h),/明细暂不可用/)
 const retry=sourceButton(h,'重试来源').props.onClick();h.calls.at(-1).resolve({...dto,orderNo:'WRONG-order'});await retry;assert.match(h.p.sourceError.value,/不一致/);assert.equal(h.p.source.value,null)
 const denied=sourceButton(h,'重试来源').props.onClick();h.calls.at(-1).resolve({...dto,canOpen:false,reason:'当前来源入口不可打开：缺少 stored:refund'});await denied
 assert.match(sourceText(h),/当前来源入口不可打开/);assert.match(sourceText(h),/\+¥2\.00/);assert.equal(h.p.source.value.detail,undefined);assert.equal(h.navigation.length,0)
})
test('AD011 source response cannot revive after member kind identity change; AD012 no stored source cannot bypass via application link',async()=>{
 for(const mode of ['member','kind','identity']){
  const h=await loaded(),dto=actualStoredChain.adminSource,p=h.p.openSource(flow(dto.detail.flow.flowId,'PRINCIPAL')),call=h.calls.at(-1)
  if(mode==='member')h.route.params.id='56';if(mode==='kind'){h.p.kind.value='GIFT';h.p.applyFilters()}if(mode==='identity')h.perm.user.id='33';await Vue.nextTick();call.resolve(dto);await p;assert.equal(h.p.source.value,null)
 }
 const h=await loaded(harness({grants:['member:asset:view','member:asset:review']})),p=h.p.openSource(flow('45','PRINCIPAL'))
 h.calls.at(-1).resolve({type:'ASSET_ADJUSTMENT',canOpen:false,reason:'当前来源入口不可打开',detail:{applicationNo:'AA1',kind:'PRINCIPAL'}});await p
 assert.equal(sourceButton(h,'查看申请与复核记录'),undefined);h.p.openAdjustment();assert.equal(h.navigation.length,0);assert.match(sourceText(h),/当前来源入口不可打开/)
 // Even a stale success cannot turn the source-specific monetary condition into a route bypass.
 const stale=h.p.openSource(flow('45','PRINCIPAL'));h.calls.at(-1).resolve({type:'ASSET_ADJUSTMENT',canOpen:true,detail:{applicationNo:'AA1',kind:'PRINCIPAL',applicantId:'11'}});await stale;assert.equal(sourceButton(h,'查看申请与复核记录'),undefined);assert.equal(h.p.source.value.detail,undefined);h.p.openAdjustment();assert.equal(h.navigation.length,0)
 const deniedStored=h.p.openSource(flow(actualStoredChain.adminSource.detail.flow.flowId,'PRINCIPAL'));h.calls.at(-1).resolve(actualStoredChain.adminSource);await deniedStored;assert.equal(h.p.source.value.canOpen,false);assert.equal(h.p.source.value.detail,undefined)
})
test('AD011 integrity and effect mismatch stay unverified; valid POINT and stored adjustment source routes keep original object',async()=>{
 const dto=plain(actualStoredChain.adminSource);dto.detail.status=1;dto.detail.integrity='UNVERIFIED';dto.detail.flow.amount=null
 const summary=storedRefundView(dto);assert.match(summary.fields.find(field=>field.key==='status').text,/待核对/);assert.match(summary.fields.find(field=>field.key==='effect').text,/待核/);assert.equal(summary.fields.find(field=>field.key==='amount').text,'不可用');assert.ok(summary.warning)
 for(const kind of ['POINT','PRINCIPAL','GIFT']){const h=await loaded(),p=h.p.openSource(flow('45',kind));h.calls.at(-1).resolve({type:'ASSET_ADJUSTMENT',canOpen:true,detail:{applicationNo:'AA1',kind,applicantId:'11'}});await p;sourceButton(h,'查看申请与复核记录').props.onClick();assert.equal(h.navigation[0].path,'/member/asset-adjustments/AA1');assert.equal(h.navigation[0].query.assetMember,'55')}
})
