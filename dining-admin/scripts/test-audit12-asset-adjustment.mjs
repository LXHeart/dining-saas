import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { webcrypto } from 'node:crypto'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import * as helpers from '../src/utils/assetAdjustment.js'
import * as exceptionHelpers from '../src/pages/exceptions/model.js'
import { assetValue, ADJUSTMENT_STATUS } from '../src/utils/memberAsset.js'
import { apiHarness, plain, storage, tick } from './qa-admin-r1-harness.mjs'
const read = file => fs.readFileSync(new URL('../'+file,import.meta.url),'utf8')
const strip = source => source.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm,'')
const policy = (extra={}) => ({enabled:true,revision:1,applicants:['11'],reviewers:['22'],limits:{POINT:{increase:10000,decrease:10000},PRINCIPAL:{increase:100000,decrease:100000},GIFT:{increase:100000,decrease:100000}},gaps:[],...extra})
const result = (extra={}) => ({applicationNo:'AA1',memberId:'55',applicantId:'11',reviewerId:null,kind:'POINT',delta:100,status:'PENDING_REVIEW',version:0,revision:1,policyRevision:1,reason:'调整原因',relatedBizNo:'biz-1',evidenceRefs:['内部凭证'],before:null,after:null,flowId:null,events:[],...extra})
const snapshot=(content,extra={})=>({memberId:'55',snapshotToken:'a'.repeat(64),policyRevision:1,accountState:'PRESENT',version:1,status:1,balances:{[content.kind]:1000},frozen:{principal:0,gift:0},before:1000,after:1000+content.delta,eligibility:{eligible:true,reasons:[]},gaps:[],relatedApplications:[],...extra})
async function editor(options={}) {
 const calls=[],navigation=[],unmounted=[],store=options.storage||storage(),route=Vue.reactive({params:options.no?{no:options.no}:{id:'55'},query:options.query||{}}),shops=Vue.reactive({selection:{shopId:'S'}}),perm=Vue.reactive({user:{id:options.actor||'11',merchantId:'T'},shopScope:{mode:options.scope||'ALL'},grants:options.grants||['member:asset:view','member:asset:adjust','member:asset:review','stored:refund','account:manage','exception:view'],can(code){return this.grants.includes(code)}})
 let data=options.detail||result(),currentPolicy=options.policy||policy(),auto=true,alive=true
 const method=(action,...args)=>new Promise((resolve,reject)=>calls.push({action,args:plain(args),resolve,reject}))
 const ctx=vm.createContext({...Vue,...helpers,assetValue,ADJUSTMENT_STATUS,getToken:()=> 'token',sessionStorage:store,operationKey:prefix=>`${prefix}-${webcrypto.randomUUID()}`,usePermissionStore:()=>perm,useShopContextStore:()=>shops,useRoute:()=>route,useRouter:()=>({replace:value=>navigation.push(value),push:value=>navigation.push(value)}),onBeforeRouteLeave(){},onMounted(){},onBeforeUnmount:fn=>unmounted.push(fn),api:{exceptions:{detail:no=>method('case',no)},account:{assetPolicy:async()=>plain(currentPolicy),assetAdjustment:no=>auto?Promise.resolve(plain(data)):method('get',no),assetAdjustmentPreview:(id,body)=>method('preview',id,body),createAssetAdjustment:(id,body)=>method('create',id,body),assetAdjustmentRequest:key=>method('request',key),assetAdjustmentAction:(no,action,body)=>method(action,no,body)}}})
 const source=read('src/pages/member/AssetAdjustmentPage.vue')
 vm.runInContext(strip(parse(source).descriptor.scriptSetup.content)+'\nglobalThis.p={form,detail,policy,preview,confirmed,ready,loading,busy,previewBusy,error,notice,pending,lastResult,actionReason,applicant,policyApplicant,owner,reviewer,editMode,canCancel,canReview,canResume,canRetry,exceptionBack,returning,load,previewDraft,submit,act,run,refreshDetail,backToList,saveDraft,canLeave};',ctx)
 await ctx.p.load();auto=false
 return {p:ctx.p,ctx,source,calls,navigation,store,route,shops,perm,leave:()=>unmounted.forEach(fn=>fn()),setDetail:value=>{data=value},setPolicy:value=>{currentPolicy=value},auto:value=>{auto=value}}
}
function fill(h,kind='POINT'){Object.assign(h.p.form.value,{kind,amount:kind==='POINT'?'100':'1.25',direction:'increase',reason:'调整原因',relatedBizNo:'biz-1',evidenceText:'内部凭证'})}
async function preview(h,extra={}){const p=h.p.previewDraft(),call=h.calls.at(-1);assert.equal(call.action,'preview');call.resolve(snapshot(call.args[1],extra));await p;return call}
function receipt(h,call,extra={}) {const body=call.args.at(-1),action=call.action;return result({kind:body.kind||h.p.detail.value?.kind||'POINT',delta:body.delta??100,...extra,events:[{actorId:h.perm.user.id,action:action==='create'?'SUBMIT':action.toUpperCase(),requestId:body.requestId||`${action}-v${body.expectedVersion}`,applicationRevision:1,afterStatus:extra.status||'PENDING_REVIEW'}]})}
async function start(h){fill(h);await preview(h);h.p.confirmed.value=true;const promise=h.p.submit();return {promise,call:h.calls.at(-1)}}
test('P06 exact count and money conversion including safe integer edge; unsupported/zero/fraction/evidence rejected',()=>{
 assert.equal(helpers.adjustmentAmount('1.25','PRINCIPAL'),125);assert.equal(helpers.adjustmentAmount('90071992547409.91','GIFT'),Number.MAX_SAFE_INTEGER);assert.equal(assetValue(Number.MAX_SAFE_INTEGER,'GIFT'),'¥90071992547409.91')
 for(const [amount,kind] of [['1.1','POINT'],['0','GIFT'],['1.234','PRINCIPAL'],['90071992547409.92','GIFT'],['1','GROWTH']]) assert.throws(()=>helpers.adjustmentAmount(amount,kind))
 const form={...helpers.emptyAdjustment(),amount:'1.01',kind:'GIFT',direction:'decrease',reason:'补正',relatedBizNo:'same',evidenceText:'内部1'};assert.equal(helpers.adjustmentContent(form).delta,-101);assert.throws(()=>helpers.adjustmentContent({...form,evidenceText:'https://bad'}));assert.throws(()=>helpers.adjustmentContent({...form,relatedBizNo:''}))
})
test('P06 preview is read only, edits invalidate late snapshot; explicit confirmation required to create',async()=>{
 const h=await editor();fill(h);const p=h.p.previewDraft(),call=h.calls.at(-1);h.p.form.value.amount='200';call.resolve(snapshot(call.args[1]));await p;assert.equal(h.p.preview.value,null);await preview(h);await h.p.submit();assert.equal(h.calls.filter(x=>x.action==='create').length,0);h.p.confirmed.value=true;const save=h.p.submit(),create=h.calls.at(-1);assert.equal(create.action,'create');assert.equal(create.args[1].delta,200);assert.ok([...h.store.data.values()].some(v=>v.includes(create.args[1].requestId)));create.resolve(receipt(h,create,{delta:200}));await save;assert.equal(h.p.pending.value,null);assert.match(h.p.notice.value,/余额未变/);assert.equal(h.navigation[0].path,'/member/asset-adjustments/AA1')
})
test('P06 unknown response and404 preserve exact original key/body through remount; later draft survives recovered create',async()=>{
 const h=await editor(),{promise,call}=await start(h);call.reject(Error('lost'));await promise;h.p.form.value.reason='后来修改';const next=await editor({storage:h.store});assert.ok(next.p.pending.value);assert.equal(next.calls.length,0)
 const q=next.p.run(true);next.calls.at(-1).reject({code:404});await q;assert.ok(next.p.pending.value);assert.match(next.p.error.value,/不能认定未受理/)
 const retry=next.p.run(false),resend=next.calls.at(-1);assert.deepEqual(resend.args,call.args);resend.resolve(receipt(next,resend));await retry;assert.equal(next.p.form.value.reason,'后来修改');assert.equal(next.navigation.length,0);assert.equal(next.p.pending.value,null)
})
test('P06 storage failure blocks new request; acknowledged write with cleanup failure retains original request',async()=>{
 const h=await editor();fill(h);await preview(h);h.p.confirmed.value=true;h.store.setItem=()=>{throw Error('quota')};await h.p.submit();assert.equal(h.calls.filter(c=>c.action==='create').length,0)
 const c=await editor(),{promise,call}=await start(c);c.store.setItem=()=>{throw Error('quota')};call.resolve(receipt(c,call));await promise;assert.ok(c.p.pending.value);assert.equal(c.navigation.length,0)
})
test('P06 identical source/content can be a second explicit intent after first receipt, with a fresh key',async()=>{
 const h=await editor(),first=await start(h);first.call.resolve(receipt(h,first.call));await first.promise;await preview(h);h.p.confirmed.value=true;const second=h.p.submit(),call=h.calls.at(-1);assert.notEqual(call.args[1].requestId,first.call.args[1].requestId);assert.equal(call.args[1].relatedBizNo,first.call.args[1].relatedBizNo);call.resolve(receipt(h,call,{applicationNo:'AA2'}));await second;assert.equal(h.p.lastResult.value.applicationNo,'AA2')
})
test('P06 same applicant cannot review; distinct current reviewer approval EXECUTING is not success',async()=>{
 const self=await editor({no:'AA1',policy:policy({reviewers:['11','22']})});self.p.actionReason.value='本人不能审批';await self.p.act('review','APPROVE');assert.equal(self.calls.length,0)
 const h=await editor({no:'AA1',actor:'22'});assert.equal(h.p.canReview.value,true);h.p.actionReason.value='核验通过';const p=h.p.act('review','APPROVE'),call=h.calls.at(-1);assert.equal(call.args.at(-1).expectedVersion,0);assert.equal(call.args.at(-1).decision,'APPROVE');call.resolve(receipt(h,call,{status:'EXECUTING',version:1,reviewerId:'22'}));await p;assert.equal(h.p.pending.value,null);assert.match(helpers.adjustmentStatus(h.p.detail.value),/执行中/);assert.equal(h.p.canResume.value,'22')
 const query=h.p.refreshDetail();h.calls.at(-1).resolve(result({status:'SUCCEEDED',version:2,reviewerId:'22',before:1000,after:1100,flowId:'F1',executedAt:'2026-12-01T12:00:00+08:00'}));await query;assert.equal(helpers.adjustmentStatus(h.p.detail.value),'已执行成功')
})
test('P06 rejection/cancel never display balance success; only evidence-complete SUCCEEDED earns success title',async()=>{
 const h=await editor({no:'AA1',actor:'22'});h.p.actionReason.value='证据不足';const p=h.p.act('review','REJECT'),call=h.calls.at(-1);call.resolve(receipt(h,call,{status:'REJECTED',version:1}));await p;assert.match(helpers.adjustmentStatus(h.p.detail.value),/拒绝/);assert.equal(h.p.detail.value.flowId,null);assert.match(helpers.adjustmentStatus(result({status:'SUCCEEDED'})),/证据不完整/)
})
test('P06 query old action with unchanged version keeps intent; competing version supersedes without false success',async()=>{
 const h=await editor({no:'AA1',actor:'22'});h.p.actionReason.value='通过';const p=h.p.act('review','APPROVE');h.calls.at(-1).reject(Error('lost'));await p
 const q=h.p.run(true);h.calls.at(-1).resolve(result());await q;assert.ok(h.p.pending.value)
 const q2=h.p.run(true);h.calls.at(-1).resolve(result({status:'CANCELLED',version:1}));await q2;assert.equal(h.p.pending.value,null);assert.match(h.p.notice.value,/其他操作推进/);assert.match(helpers.adjustmentStatus(h.p.detail.value),/取消/)
})
test('P06 revise keeps original application kind/source and uses expectedVersion without a new requestId',async()=>{
 const h=await editor({no:'AA1',detail:result({status:'RECHECK_REQUIRED',version:4})});h.p.form.value.amount='50';await preview(h);h.p.confirmed.value=true;const p=h.p.submit(),call=h.calls.at(-1);assert.equal(call.action,'revise');assert.equal(call.args[0],'AA1');assert.equal(call.args.at(-1).expectedVersion,4);assert.equal(call.args.at(-1).requestId,undefined);assert.equal(call.args.at(-1).relatedBizNo,'biz-1');call.resolve(receipt(h,call,{version:5,revision:2,delta:50}));await p;assert.equal(h.p.detail.value.revision,2)
})
test('P06 cancel/resume preserve stable original version on unknown retry and never manufacture action request IDs',async()=>{
 for(const [action,actor,status] of [['cancel','11','PENDING_REVIEW'],['resume','22','FAILED']]){const h=await editor({no:'AA1',actor,detail:result({status,version:3,reviewerId:status==='FAILED'?'22':null})});const p=h.p.act(action),call=h.calls.at(-1);assert.deepEqual(call.args.at(-1),{expectedVersion:3,reason:''});call.reject(Error('lost'));await p;h.p.actionReason.value='later';const retry=h.p.run(false),again=h.calls.at(-1);assert.deepEqual(again.args,call.args);again.resolve(receipt(h,again,{status:action==='cancel'?'CANCELLED':'EXECUTING',version:4,reviewerId:'22'}));await retry;assert.equal(h.p.pending.value,null)}
})
test('P06 late create after actor/shop/unmount cannot clear original draft or navigate',async()=>{
 for(const mode of ['actor','shop','unmount']){const h=await editor(),{promise,call}=await start(h),key=[...h.store.data.keys()][0],raw=h.store.getItem(key);if(mode==='actor'){h.perm.user.id='33';h.auto(true)}if(mode==='shop')h.shops.selection.shopId='S2';if(mode==='unmount')h.leave();await Vue.nextTick();call.resolve(receipt(h,call));await promise;assert.equal(h.store.getItem(key),raw);assert.equal(h.navigation.length,0)}
})
test('P06 SET scope, missing stored permission, unconfigured policy and ineligible snapshot block create',async()=>{
 const set=await editor({scope:'SET'});assert.equal(set.p.ready.value,false)
 const h=await editor({grants:['member:asset:view','member:asset:adjust']});fill(h,'GIFT');await h.p.previewDraft();assert.equal(h.calls.length,0)
 const missing=await editor({policy:policy({enabled:false})});fill(missing);await preview(missing,{eligibility:{eligible:false,reasons:['CAPABILITY_NOT_CONFIGURED']}});missing.p.confirmed.value=true;await missing.p.submit();assert.equal(missing.calls.length,1)
})
test('P06 known snapshot rejection preserves draft and archives exact rejected intent before permitting new preview',async()=>{
 const h=await editor(),{promise,call}=await start(h);call.reject({code:3000,message:'SNAPSHOT_CHANGED：请重新预览'});await promise;assert.equal(h.p.pending.value,null);assert.equal(h.p.preview.value,null);assert.equal(h.p.form.value.amount,'100');assert.ok([...h.store.data.keys()].some(k=>k.includes(':rejected:')))
})
test('P06 original asset flow return preserves member list query and stored flow cursor context',async()=>{
 const h=await editor({no:'AA1',query:{assetMember:'55',assetListPage:'3',assetListKeyword:'林'}});h.p.backToList();assert.deepEqual(plain(h.navigation[0]),{path:'/member/55/assets',query:{listPage:'3',listKeyword:'林'}})
})
test('P06 actual adapters enforce payload and same request header; cancel/resume omit unsupported fields',async()=>{
 const h=apiHarness(),body={kind:'GIFT',delta:-125,reason:'调整',relatedBizNo:'B',evidenceRefs:[],requestId:'K',snapshotToken:'a'.repeat(64),policyRevision:1,confirm:true,expectedVersion:4,applicantId:'fake',shopId:'fake'}
 const pre=h.api.account.assetAdjustmentPreview('55',body),p=h.requests.at(-1);assert.deepEqual(JSON.parse(p.options.body),{kind:'GIFT',delta:-125,reason:'调整',relatedBizNo:'B',evidenceRefs:[]});p.reply({});await pre
 const create=h.api.account.createAssetAdjustment('55',body),c=h.requests.at(-1);assert.equal(c.options.headers['Idempotency-Key'],'K');assert.equal(JSON.parse(c.options.body).expectedVersion,undefined);assert(!c.url.includes('shopId'));c.reply({});await create
 for(const action of ['review','cancel','resume','revise']){const pending=h.api.account.assetAdjustmentAction('AA1',action,{...body,decision:'APPROVE'}),r=h.requests.at(-1),sent=JSON.parse(r.options.body);assert.equal(sent.applicantId,undefined);if(action==='cancel'||action==='resume')assert.deepEqual(sent,{expectedVersion:4,reason:'调整'});if(action==='review')assert.equal(r.options.headers['Idempotency-Key'],'K');if(action==='revise'){assert.equal(sent.requestId,undefined);assert.equal(sent.expectedVersion,4)}r.reply({});await pending}
 const q=h.api.account.assetAdjustmentRequest('K');assert.match(h.requests.at(-1).url,/asset-adjustment-requests\/K$/);h.requests.at(-1).reply({});await q
})
test('P06 policy missing limits stay null, zero is explicit zero, actor IDs stay strings',()=>{
 const f=helpers.policyForm(policy({limits:{POINT:{increase:0,decrease:null}}})),body=helpers.policyBody(f,1);assert.equal(body.limits.POINT.increase,0);assert.equal(body.limits.POINT.decrease,null);assert.equal(body.limits.GIFT.increase,null);assert.deepEqual(body.applicants,['11']);assert.throws(()=>helpers.policyBody({...f,applicants:'11,11'},1));assert.throws(()=>helpers.policyBody({...f,reviewers:'x'},1))
})
async function policyEditor(options={}){
 const store=options.storage||storage(),calls=[],navigation=[],perm=Vue.reactive({user:{id:'11',merchantId:'T'},shopScope:{mode:'ALL'},can:()=>true}),shops=Vue.reactive({selection:{shopId:'S'}});let auto=true,currentPolicy=options.policy||policy()
 const ctx=vm.createContext({...Vue,...helpers,sessionStorage:store,getToken:()=> 'token',useRouter:()=>({push:p=>navigation.push(p)}),usePermissionStore:()=>perm,useShopContextStore:()=>shops,onBeforeRouteLeave(){},onBeforeUnmount(){},onMounted(){},api:{account:{assetPolicy:()=>auto?Promise.resolve(plain(currentPolicy)):new Promise((resolve,reject)=>calls.push({action:'get',resolve,reject})),saveAssetPolicy:body=>new Promise((resolve,reject)=>calls.push({action:'save',body:plain(body),resolve,reject}))}}})
 const source=read('src/pages/member/AssetAdjustmentPolicyPage.vue');vm.runInContext(strip(parse(source).descriptor.scriptSetup.content)+'\nglobalThis.p={currentPolicy,form,pending,revision,ready,busy,error,notice,confirmed,conflict,load,save,run,useCurrent,canEdit};',ctx);await ctx.p.load();auto=false
 return {p:ctx.p,ctx,source,store,calls,perm,shops}
}
test('P06 unknown policy save is queried by current revision and retains exact body on retry',async()=>{
 const h=await policyEditor();h.p.form.value.limits.GIFT.increase='500.00';h.p.confirmed.value=true;const save=h.p.save(),call=h.calls.at(-1);call.reject(Error('lost'));await save;assert.ok(h.p.pending.value)
 const query=h.p.run(true);h.calls.at(-1).resolve(policy());await query;assert.ok(h.p.pending.value)
 const retry=h.p.run(false),again=h.calls.at(-1);assert.deepEqual(again.body,call.body);const saved={...call.body,revision:2};delete saved.expectedRevision;again.resolve(saved);await retry;assert.equal(h.p.pending.value,null);assert.equal(h.p.revision.value,2)
})
test('P06 old policy save acknowledgment preserves later edits and conflict reload archives prior record',async()=>{
 const h=await policyEditor();h.p.confirmed.value=true;const save=h.p.save(),call=h.calls.at(-1);h.p.form.value.applicants='11,33';const saved={...call.body,revision:2};delete saved.expectedRevision;call.resolve(saved);await save;assert.equal(h.p.form.value.applicants,'11,33');assert.equal(h.p.revision.value,2)
 const reload=h.p.useCurrent();h.calls.at(-1).resolve(policy({revision:3}));await reload;assert.ok([...h.store.data.keys()].some(k=>k.includes('before-reload')));assert.equal(h.p.revision.value,3);assert.equal(h.p.form.value.applicants,'11')
})
test('P06 source scripts and all three templates compile with real actions and original version recovery controls',()=>{
 for(const name of ['AssetAdjustmentPage','AssetAdjustmentListPage','AssetAdjustmentPolicyPage']){const descriptor=parse(read(`src/pages/member/${name}.vue`)).descriptor,bindings=compileScript(descriptor,{id:name}).bindings,compiled=compileTemplate({id:name,filename:name+'.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}});assert.deepEqual(compiled.errors,[]);if(name==='AssetAdjustmentPage'){assert.match(compiled.code,/\$setup\.submit/);assert.match(compiled.code,/\$setup\.act\('review', 'APPROVE'\)/);assert.match(compiled.code,/\$setup\.run\(true\)/)}if(name==='AssetAdjustmentPolicyPage')assert.match(compiled.code,/\$setup\.save/)}
})
function nodes(h) {
 const descriptor=parse(h.source).descriptor,bindings=compileScript(descriptor,{id:'p06-events'}).bindings,compiled=compileTemplate({id:'p06-events',filename:'page.vue',source:descriptor.template.content,compilerOptions:{bindingMetadata:bindings}})
 h.ctx.Vue=Vue;vm.runInContext('{'+compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+';globalThis.compiledRender=render;}',h.ctx)
 vm.runInContext(`globalThis.view=proxyRefs({${Object.keys(bindings).map(name=>`${name}:typeof ${name}==='undefined'?{name:'${name}'}:${name}`).join(',')}})`,h.ctx)
 const out=[];function visit(n){if(!n||typeof n!=='object')return;if(Array.isArray(n)){n.forEach(visit);return}out.push(n);if(Array.isArray(n.children))n.children.forEach(visit);else if(typeof n.children?.default==='function')visit(n.children.default())}visit(vm.runInContext('compiledRender({},[],{},view)',h.ctx));return out
}
test('P06 compiled create fields, preview, confirmation and submit events use the real page state',async()=>{
 const h=await editor();fill(h,'PRINCIPAL');let rendered=nodes(h),input=rendered.find(n=>n.type==='input'&&n.props?.inputmode==='decimal');input.props['onUpdate:modelValue']('12.34');const p=rendered.find(n=>n.type==='form').props.onSubmit({preventDefault(){}}),call=h.calls.at(-1);assert.equal(call.args[1].delta,1234);call.resolve(snapshot(call.args[1]));await p
 rendered=nodes(h);rendered.find(n=>n.type==='input'&&n.props?.type==='checkbox').props['onUpdate:modelValue'](true);const save=nodes(h).find(n=>n.props?.onClick===h.p.submit).props.onClick(),request=h.calls.at(-1);assert.equal(request.args[1].kind,'PRINCIPAL');assert.equal(request.args[1].delta,1234);request.resolve(receipt(h,request,{kind:'PRINCIPAL',delta:1234}));await save;assert.match(h.p.notice.value,/待异人复核/)
})
test('P06 compiled review approve and reject actions use distinct current reviewer and entered reason',async()=>{
 for(const decision of ['APPROVE','REJECT']){const h=await editor({no:'AA1',actor:'22'});const markup=nodes(h),area=markup.find(n=>n.type==='textarea');area.props['onUpdate:modelValue']('真实事件意见');const target=nodes(h).find(n=>typeof n.children?.default==='function'&&n.children.default().some?.(c=>c.children===(decision==='APPROVE'?'批准本版并由系统执行':'拒绝申请')));const p=target.props.onClick(),call=h.calls.at(-1);assert.equal(call.args.at(-1).decision,decision);assert.equal(call.args.at(-1).reason,'真实事件意见');call.resolve(receipt(h,call,{status:decision==='APPROVE'?'EXECUTING':'REJECTED',reviewerId:'22',version:1}));await p}
})
test('P06 principal and gift adjustment creation keep distinct asset and exact signed fen',async()=>{
 for(const kind of ['PRINCIPAL','GIFT']){const h=await editor();fill(h,kind);h.p.form.value.direction='decrease';await preview(h);h.p.confirmed.value=true;const p=h.p.submit(),call=h.calls.at(-1);assert.equal(call.args[1].kind,kind);assert.equal(call.args[1].delta,-125);call.resolve(receipt(h,call,{kind,delta:-125}));await p;assert.equal(h.p.lastResult.value.kind,kind)}
})
test('P06 malformed success missing action event never clears durable original request',async()=>{
 const h=await editor(),{promise,call}=await start(h);call.resolve(result());await promise;assert.ok(h.p.pending.value);assert.match(h.p.error.value,/匹配记录/)
})
test('P06 preview ineligible freeze and account change remain visible; later reason invalidates confirmation',async()=>{
 const h=await editor();fill(h,'GIFT');await preview(h,{eligibility:{eligible:false,reasons:['ACCOUNT_FROZEN','SNAPSHOT_CHANGED']},frozen:{principal:10,gift:20}});h.p.confirmed.value=true;await h.p.submit();assert.equal(h.calls.length,1);assert.equal(h.p.preview.value.frozen.gift,20);h.p.form.value.reason='new';assert.equal(h.p.preview.value,null);assert.equal(h.p.confirmed.value,false)
})
test('P06 policy reload cannot discard original write while its expected version can still apply',async()=>{
 const h=await policyEditor();h.p.confirmed.value=true;const p=h.p.save();h.calls.at(-1).reject(Error('lost'));await p;const original=plain(h.p.pending.value),reload=h.p.useCurrent();h.calls.at(-1).resolve(policy());await reload;assert.deepEqual(plain(h.p.pending.value),original);assert.match(h.p.notice.value,/仍可能在途/)
})
test('P06 list restores query/page, repeats exact failed page and returns valid page after terminal removal',async()=>{
 const calls=[],navigation=[],route={query:{page:'3',kind:'GIFT',status:'PENDING_REVIEW',memberId:'55'}},perm=Vue.reactive({user:{merchantId:'T',id:'22'},shopScope:{mode:'ALL'},can:()=>true}),mounted=[]
 const ctx=vm.createContext({...Vue,ADJUSTABLE:helpers.ADJUSTABLE,ADJUSTMENT_STATUS,assetValue,adjustmentStatus:helpers.adjustmentStatus,useRoute:()=>route,useRouter:()=>({replace:p=>navigation.push(p),push:p=>navigation.push(p)}),usePermissionStore:()=>perm,getToken:()=> 'token',onMounted:f=>mounted.push(f),onBeforeUnmount(){},api:{account:{assetAdjustments:query=>new Promise((resolve,reject)=>calls.push({query:plain(query),resolve,reject}))}}})
 vm.runInContext(strip(parse(read('src/pages/member/AssetAdjustmentListPage.vue')).descriptor.scriptSetup.content)+'\nglobalThis.p={rows,page,error,loading,filter,load,retryLoad,detail};',ctx)
 const p=mounted[0]();assert.equal(calls[0].query.page,3);calls[0].resolve({page:3,pageSize:20,total:41,records:[result({kind:'GIFT'})]});await p
 const failed=ctx.p.load(2);calls.at(-1).reject(Error('lost'));await failed;assert.equal(ctx.p.page.value,3);const retry=ctx.p.retryLoad();assert.equal(calls.at(-1).query.page,2);calls.at(-1).resolve({page:2,pageSize:20,total:41,records:[result({kind:'GIFT'})]});await retry;ctx.p.detail(ctx.p.rows.value[0]);assert.equal(JSON.parse(navigation.at(-1).query.list).page,'2');assert.equal(JSON.parse(navigation.at(-1).query.list).kind,'GIFT')
 const empty=ctx.p.load(3);calls.at(-1).resolve({page:3,pageSize:20,total:20,records:[]});await tick();assert.equal(calls.at(-1).query.page,1);calls.at(-1).resolve({page:1,pageSize:20,total:20,records:[result()]});await empty;assert.equal(ctx.p.page.value,1)
})
test('P06 unsafe/missing preview values cannot authorize creation or overwrite existing large policy limits',async()=>{
 const h=await editor();fill(h);await preview(h,{after:null});h.p.confirmed.value=true;await h.p.submit();assert.equal(h.calls.length,1);assert.equal(h.p.preview.value.eligibility.eligible,false);assert.throws(()=>helpers.policyForm(policy({limits:{POINT:{increase:Number.MAX_SAFE_INTEGER+1}}})),/不能覆盖/)
})
test('P06 policy gaps identify asset and adjustment direction in readable Chinese',()=>{assert.equal(helpers.adjustmentGap('LIMIT_MISSING_PRINCIPAL_DECREASE'),'未配置储值本金扣减限额');assert.equal(helpers.adjustmentGap('LIMIT_MISSING_GIFT_INCREASE'),'未配置赠送金增加限额')})

const renderedButton = (h,text) => nodes(h).find(n=>typeof n.children?.default==='function'&&n.children.default().some?.(c=>c.children===text))
async function revise(h) { await preview(h);h.p.confirmed.value=true;const promise=h.p.submit();return {promise,call:h.calls.at(-1)} }
test('AD010 actual ApiError deterministic revise rejection recovers same application and new snapshot for all three assets',async()=>{
 const transport=apiHarness({fetch:async()=>({status:200,ok:true,json:async()=>({code:3000,msg:'SNAPSHOT_CHANGED：请重新预览'})})})
 const rejection=await transport.api.account.assetAdjustmentAction('AA1','revise',{kind:'POINT'}).catch(error=>error)
 assert.equal(rejection.constructor.name,'ApiError');assert.equal(rejection.code,3000)
 for(const kind of ['POINT','PRINCIPAL','GIFT']){
  const original=result({kind,status:'RECHECK_REQUIRED',version:4}),h=await editor({no:'AA1',detail:original}),{promise,call}=await revise(h)
  call.reject(rejection);await tick();assert.equal(h.calls.at(-1).action,'get');assert.equal(h.calls.at(-1).args[0],'AA1');assert.equal(h.p.canRetry.value,false)
  h.calls.at(-1).resolve(original);await promise;assert.equal(h.p.pending.value,null);assert.equal(h.p.preview.value,null);assert.equal(h.p.confirmed.value,false);assert.match(h.p.notice.value,/明确拒绝/)
  const previewing=nodes(h).find(n=>n.type==='form').props.onSubmit({preventDefault(){}}),pre=h.calls.at(-1);pre.resolve(snapshot(pre.args[1],{snapshotToken:'b'.repeat(64)}));await previewing
  nodes(h).find(n=>n.type==='input'&&n.props?.type==='checkbox').props['onUpdate:modelValue'](true)
  const sending=nodes(h).find(n=>n.props?.onClick===h.p.submit).props.onClick(),again=h.calls.at(-1)
  assert.equal(again.action,'revise');assert.equal(again.args[0],'AA1');assert.equal(again.args[1].expectedVersion,4);assert.equal(again.args[1].snapshotToken,'b'.repeat(64));assert.equal(again.args[1].requestId,undefined)
  again.resolve(receipt(h,again,{kind,version:5,revision:2}));await sending;assert.equal(h.p.pending.value,null);assert.equal(h.p.detail.value.applicationNo,'AA1');assert.equal(h.calls.filter(c=>c.action==='create').length,0)
 }
})
test('AD010 rejected revise proof survives failed read and remount, then original query permits cancellation',async()=>{
 const original=result({kind:'GIFT',status:'RECHECK_REQUIRED',version:7}),h=await editor({no:'AA1',detail:original}),{promise,call}=await revise(h)
 call.reject({code:3000,message:'ACCOUNT_FROZEN,LEDGER_MISMATCH'});await tick();h.calls.at(-1).reject({code:404});await promise
 assert.ok(h.p.pending.value.rejection);assert.match(h.p.error.value,/不能认定未受理/)
 const next=await editor({no:'AA1',detail:original,storage:h.store});assert.ok(next.p.pending.value.rejection);assert.equal(next.p.canRetry.value,false)
 const query=renderedButton(next,'查询原请求').props.onClick();next.calls.at(-1).resolve(original);await query;assert.equal(next.p.pending.value,null)
 const cancel=renderedButton(next,'取消原申请').props.onClick(),c=next.calls.at(-1);assert.equal(c.action,'cancel');assert.equal(c.args[0],'AA1');assert.equal(c.args[1].expectedVersion,7);c.resolve(receipt(next,c,{kind:'GIFT',status:'CANCELLED',version:8}));await cancel
 assert.equal(next.p.detail.value.status,'CANCELLED');assert.equal(next.calls.some(c=>c.action==='create'),false)
})
test('AD010 unknown3000 substring404 network stay pending; successful lost response needs original matching event',async()=>{
 for(const error of [{code:3000,message:'SNAPSHOT_CHANGED_UNKNOWN'},{code:3000,message:'server failed after SNAPSHOT_CHANGED'},{code:3000,message:'LIMIT_EXCEEDED,UNKNOWN'},{code:404,message:'not found'},Error('lost')]){
  const original=result({status:'RECHECK_REQUIRED',version:4}),h=await editor({no:'AA1',detail:original}),{promise,call}=await revise(h)
  call.reject(error);await promise;assert.ok(h.p.pending.value);assert.equal(h.p.pending.value.rejection,undefined);assert.equal(h.calls.length,2)
  const query=h.p.refreshDetail();h.calls.at(-1).resolve(original);await query;assert.ok(h.p.pending.value)
  const recovered=h.p.run(true);h.calls.at(-1).resolve(receipt(h,call,{version:5,revision:2}));await recovered;assert.equal(h.p.pending.value,null);assert.match(h.p.notice.value,/已有记录/);assert.equal(h.calls.filter(c=>c.action==='revise').length,1)
 }
})
test('AD010 rejection recovery refuses mismatched object and never clears original on archive storage failure or late identity',async()=>{
 const original=result({status:'RECHECK_REQUIRED',version:4}),h=await editor({no:'AA1',detail:original}),{promise,call}=await revise(h)
 const set=h.store.setItem;h.store.setItem=(key,value)=>{if(key.includes(':rejected:'))throw Error('storage blocked');set(key,value)}
 call.reject({code:3000,message:'SNAPSHOT_CHANGED：请重新预览'});await tick();h.calls.at(-1).resolve(original);await promise;assert.ok(h.p.pending.value);assert.match(h.p.error.value,/留档失败/)
 h.store.setItem=set;const mismatch=h.p.run(true);h.calls.at(-1).resolve({...original,applicationNo:'AA2'});await mismatch;assert.ok(h.p.pending.value)
 const late=h.p.run(true),read=h.calls.at(-1),saved=JSON.stringify([...h.store.data]);h.auto(true);h.perm.user.id='33';await Vue.nextTick();read.resolve(original);await late;assert.equal(JSON.stringify([...h.store.data]),saved);assert.equal(h.p.pending.value,null);assert.equal(h.navigation.length,0)
})
test('AD010 failed rejection-proof storage preserves original intent; exact policy rejection is recognized but version conflict is unknown',async()=>{
 const h=await editor({no:'AA1',detail:result({status:'RECHECK_REQUIRED',version:4})}),{promise,call}=await revise(h),raw=JSON.stringify([...h.store.data])
 h.store.setItem=()=>{throw Error('write blocked')};call.reject({code:3000,message:'SNAPSHOT_CHANGED：请重新预览'});await promise;assert.ok(h.p.pending.value);assert.equal(h.p.pending.value.rejection,undefined);assert.equal(JSON.stringify([...h.store.data]),raw);assert.equal(h.calls.length,2);assert.match(h.p.error.value,/留档失败/)
 assert.equal(helpers.adjustmentNoWriteRejection({code:3000,message:'CAPABILITY_NOT_CONFIGURED：政策数据待核'}),true);assert.equal(helpers.adjustmentNoWriteRejection({code:3000,message:'APPLICATION_VERSION_CONFLICT'}),false)
})
test('AD012 reviewer without stored permission still reads three kinds; compiled funds actions remain kind-gated',async()=>{
 for(const kind of ['POINT','PRINCIPAL','GIFT'])for(const status of ['PENDING_REVIEW','FAILED']){
  const h=await editor({no:'AA1',actor:'22',grants:['member:asset:view','member:asset:review'],detail:result({kind,status,reviewerId:status==='FAILED'?'22':null,events:[{action:'SUBMIT',actorId:'11',applicationRevision:1}]})})
  assert.equal(h.p.ready.value,true);assert.equal(h.p.detail.value.kind,kind);const rendered=nodes(h);assert(rendered.some(n=>n.children==='AA1'));assert(rendered.some(n=>n.children==='SUBMIT'))
  assert.equal(!!renderedButton(h,'批准本版并由系统执行'),kind==='POINT'&&status==='PENDING_REVIEW');assert.equal(!!renderedButton(h,'沿原申请恢复执行'),kind==='POINT'&&status==='FAILED')
  if(kind!=='POINT'){h.p.actionReason.value='review';await h.p.act(status==='FAILED'?'resume':'review','APPROVE');assert.equal(h.calls.length,0)}
 }
 for(const kind of ['PRINCIPAL','GIFT']){
  const h=await editor({no:'AA1',grants:['member:asset:view','member:asset:adjust'],detail:result({kind,status:'RECHECK_REQUIRED'})});assert.equal(h.p.ready.value,true);h.p.form.value.kind='POINT'
  assert.equal(renderedButton(h,'取消原申请'),undefined);assert.equal(h.p.applicant.value,false);await h.p.act('cancel');await h.p.previewDraft();assert.equal(h.calls.length,0)
 }
})
test('AD012 saved monetary intent remains queryable but retry is disabled without current stored permission',async()=>{
 const h=await editor({no:'AA1',detail:result({kind:'PRINCIPAL',status:'RECHECK_REQUIRED',version:2})}),{promise,call}=await revise(h);call.reject(Error('lost'));await promise
 const next=await editor({no:'AA1',storage:h.store,detail:result({kind:'PRINCIPAL',status:'RECHECK_REQUIRED',version:2}),grants:['member:asset:view','member:asset:adjust']})
 assert.equal(next.p.ready.value,true);assert.equal(renderedButton(next,'按原内容重试').props.disabled,true);await next.p.run(false);assert.equal(next.calls.length,0)
 const query=renderedButton(next,'查询原请求').props.onClick();next.calls.at(-1).resolve(receipt(h,call,{kind:'PRINCIPAL',version:3,revision:2}));await query;assert.equal(next.p.pending.value,null)
})
function originalAdjustmentLink(fullPath){
 const navigation=[],source=read('src/pages/exceptions/OriginalPlan.vue'),props={caseNo:'EC123',source:{sourceType:'ASSET_ADJUSTMENT',sourceId:'91',sourceVersion:'4',allowedActions:[{action:'OPEN_ORIGINAL_ADJUSTMENT',method:'GET',businessNo:'AA1',path:'/admin/member/asset-adjustments/AA1'}]}}
 const ctx=vm.createContext({...Vue,...exceptionHelpers,sessionStorage:storage(),defineProps:()=>props,defineEmits:()=>()=>{},useRoute:()=>({fullPath}),useRouter:()=>({push:p=>navigation.push(p)}),useExceptionContext:()=>({api:{},can:()=>false,snapshot:()=> 'T:11',identity:()=> 'T:11'}),onBeforeUnmount(){}})
 vm.runInContext(strip(parse(source).descriptor.scriptSetup.content),ctx);const h={source,ctx};const button=nodes(h).find(n=>typeof n.children?.default==='function'&&n.children.default().some?.(c=>typeof c.children==='string'&&c.children.includes('查看原资产调整')));assert.ok(button);button.props.onClick();return navigation[0]
}
const caseResponse=()=>({caseNo:'EC123',source:{sourceType:'ASSET_ADJUSTMENT',businessNo:'AA1',merchantId:'T',caseNo:'EC123'}})
test('P02 real OriginalPlan compiled link -> P06 compiled return rechecks same case and preserves nested filters',async()=>{
 const daily='/report/daily-check/99?page=2&shopId=5&returnTo='+encodeURIComponent('/report/daily-check?dateStart=2026-11-01&dateEnd=2026-12-01&page=3')
 for(const back of ['/exceptions?status=WAITING_VERIFICATION&page=3','/exception-inbox?readState=UNREAD&page=2',daily]){
  const fullPath='/exceptions/EC123?returnTo='+encodeURIComponent(back),link=originalAdjustmentLink(fullPath),h=await editor({no:'AA1',query:link.query})
  assert.equal(link.path,'/member/asset-adjustments/AA1');const returning=renderedButton(h,'返回异常工单').props.onClick(),call=h.calls.at(-1);assert.equal(call.action,'case');assert.equal(call.args[0],'EC123');assert.equal(h.navigation.length,0)
  call.resolve(caseResponse());await returning;assert.equal(h.navigation[0],fullPath);assert.equal(h.calls.length,1)
 }
})
test('P02 invalid external route nested redirect missing scope and changed identity never return into unverified case',async()=>{
 for(const bad of ['https://example.com','//example.com','/member/1','/exceptions/EC123/other','/exceptions/EC123?returnTo='+encodeURIComponent('//evil'),'/exceptions/EC123?redirect=/member/1','/exceptions/EC123?returnTo='+encodeURIComponent('/exceptions?returnTo=https://evil')]){
  const h=await editor({no:'AA1',query:{exceptionReturn:bad,list:JSON.stringify({kind:'GIFT',page:'2'})}});assert.equal(renderedButton(h,'返回异常工单'),undefined);await h.p.backToList();assert.deepEqual(plain(h.navigation[0]),{path:'/member/asset-adjustments',query:{kind:'GIFT',page:'2'}});assert.equal(h.calls.length,0)
 }
 const target='/exceptions/EC123?returnTo='+encodeURIComponent('/exceptions?page=3')
 const denied=await editor({no:'AA1',query:{exceptionReturn:target},grants:['member:asset:view','member:asset:review']});await denied.p.backToList();assert.equal(denied.calls.length,0);assert.equal(denied.navigation[0].path,'/member/asset-adjustments')
 const wrong=await editor({no:'AA1',query:{exceptionReturn:target}}),returning=wrong.p.backToList();wrong.calls.at(-1).resolve({...caseResponse(),source:{...caseResponse().source,businessNo:'AA2'}});await returning;assert.equal(wrong.navigation.length,0);assert.match(wrong.p.error.value,/关联未核对/)
 const h=await editor({no:'AA1',query:{exceptionReturn:target}}),late=h.p.backToList(),call=h.calls.at(-1);h.auto(true);h.perm.user.id='33';await Vue.nextTick();call.resolve(caseResponse());await late;assert.equal(h.navigation.length,0);assert.equal(h.p.exceptionBack.value,null);await h.p.backToList();assert.equal(h.navigation[0].path,'/member/asset-adjustments')
})
