import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { parse, compileTemplate, compileScript } from '@vue/compiler-sfc'
import * as model from '../src/pages/exceptions/model.js'
import { refundState } from '../src/utils/refundState.js'
import { apiHarness } from './qa-admin-r1-harness.mjs'
const read = file => fs.readFileSync(new URL('../' + file, import.meta.url), 'utf8')
const fixtures = JSON.parse(read('scripts/fixtures/exception-consumer.json'))
const clone = model.clone, plain = clone
const platform = false
const tick = async () => { for (let i=0;i<30;i++) await Promise.resolve() }
const deferred = () => { let resolve,reject; const promise = new Promise((a,b) => {resolve=a;reject=b}); return {resolve,reject,promise} }
const storage = () => { const data=new Map(); return {data,getItem:k=>data.get(k)||null,setItem:(k,v)=>data.set(k,v),removeItem:k=>data.delete(k)} }
const strip = code => code.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm,'').replace(/^import\s+['"][^'"]+['"];?\s*$/gm,'')
function harness(file, names, custom={}) {
  const removed=[],mounted=[],writes=[],route=Vue.reactive({params:{caseNo:'EC1'},query:{},path:'/exceptions/EC1',fullPath:'/exceptions/EC1',meta:{exceptionMode:'cases'}})
  const identity=Vue.reactive({id:'1',revision:1,view:true,handle:true,assign:true,refund:!platform})
  const api={detail:async()=>caseValue(), action:async()=>caseValue(), list:async p=>({page:p.page,total:0,records:[]}),inbox:async p=>({page:p.page,total:0,records:[]}),...custom.api}
  const context={platform,actorType:platform?'PLATFORM':'ADMIN',actorId:()=>identity.id,identity:()=>`${platform?'PLATFORM':'ADMIN'}:${identity.id}`,can:k=>identity[k]!==false,snapshot:()=>JSON.stringify(identity),selectedShop:()=>undefined,shops:{options:[{id:'5',name:'shop'}]},api}
  Object.assign(route, custom.route || {})
  const ctx={...Vue,...model,console,crypto:{randomUUID:()=>`request-${writes.length}`},useRoute:()=>route,useRouter:()=>({push:v=>writes.push(['route',v]),replace:async v=>{route.query=v.query;route.path=v.path;writes.push(['replace',v])}}),useExceptionContext:()=>context,onMounted:fn=>mounted.push(fn),onBeforeUnmount:fn=>removed.push(fn),sessionStorage:storage(),defineProps:()=>custom.props,defineEmits:()=>()=>writes.push(['emit']),...custom.context}
  vm.createContext(ctx);vm.runInContext(read('src/pages/exceptions/model.js').replace(/export (?=(?:const|function))/g,''),ctx);vm.runInContext(strip(parse(read(`src/pages/exceptions/${file}`)).descriptor.scriptSetup.content)+`\nglobalThis.sut={${names}};`,ctx)
  return {...ctx.sut,ctx,identity,context,api,route,writes,removed,mounted}
}
function caseValue(extra={}) { return {caseNo:'EC1',version:1,status:'OPEN',episode:1,ownerActorId:null,ownerActorType:null,source:{sourceType:'REFUND_PLAN',sourceId:'10',allowedActions:[]},timeline:[],canClose:false,...extra} }
function event(intent,type=platform?'PLATFORM':'ADMIN') { return {actorType:type,actorId:'1',action:intent.action.toUpperCase(),content:{command:clone(intent.body)}} }

test('IF14 real backend consumer shapes keep original facts and actor namespaces',()=>{
  for(const value of [fixtures.adminCase,fixtures.platformCase]) assert.equal(model.checkedCase(value,value.caseNo),value)
  assert.deepEqual(fixtures.platformCase.source.allowedActions,[])
  assert.equal(model.owned({ownerActorType:'ADMIN',ownerActorId:'1'},'PLATFORM','1'),false)
  assert.equal(model.fen(500),'¥5.00');assert.equal(model.count(500),'500 个');assert.equal(model.count(null),'未提供')
  assert.equal(model.fen('9007199254740999'),'¥90071992547409.99')
  assert.equal(model.label('SHORTFALL'),'已完成，获赠积分依法短收')
  assert.equal(model.returnPath('//evil.example'),'/exceptions');assert.equal(model.returnPath('/exceptions?status=OPEN&page=2'),'/exceptions?status=OPEN&page=2')
})
test('IF14 case action requires actual owner type and current permission; close also needs server evidence',()=>{
  const context={actorType:'PLATFORM',actorId:()=> '1',can:()=>true}
  assert.equal(model.allowed(caseValue({status:'CLAIMED',ownerActorId:'1',ownerActorType:'ADMIN',canClose:true}),'close',context),false)
  assert.equal(model.allowed(caseValue({status:'CLAIMED',ownerActorId:'1',ownerActorType:'PLATFORM',canClose:false}),'close',context),false)
  assert.equal(model.allowed(caseValue(),'claim',{...context,can:()=>false}),false)
})
test('IF14 actual page persists before write, unknown action reads original then replays exact key/body',async()=>{
  const calls=[],h=harness('ExceptionCasePage.vue','load,prepare,submit,runPending,detail,pending,review,error,busy',{api:{detail:async()=>{calls.push(['get']);return caseValue()},action:async(no,action,body)=>{calls.push(['post',no,action,clone(body)]);if(calls.filter(x=>x[0]==='post').length===1)throw Error('timeout');return caseValue({version:2,status:'CLAIMED',timeline:[event({action,body})]})}}})
  await h.load();await h.prepare('claim');await h.submit();assert.ok(h.pending.value);const original=clone(h.pending.value.body)
  await h.runPending(true);assert.equal(h.pending.value,null)
  assert.deepEqual(calls.map(x=>x[0]),['get','post','get','post']);assert.deepEqual(calls[1][3],original);assert.deepEqual(calls[3][3],original)
})
test('IF14 already observed original action is queried without reposting',async()=>{
  let posts=0;const h=harness('ExceptionCasePage.vue','load,prepare,submit,runPending,pending,detail',{api:{action:async()=>{posts++;throw Error('offline')}}})
  await h.load();await h.prepare('claim');await h.submit();const intent=clone(h.pending.value)
  h.api.detail=async()=>caseValue({version:2,status:'CLAIMED',timeline:[event(intent)]});await h.runPending(true)
  assert.equal(posts,1);assert.equal(h.pending.value,null)
})
test('IF14 failed persistence blocks the actual command consumer',async()=>{
  let posts=0;const h=harness('ExceptionCasePage.vue','load,prepare,submit,pending,error',{api:{action:async()=>{posts++}},context:{sessionStorage:{getItem:()=>null,setItem:()=>{throw Error('quota')},removeItem(){}}}})
  await h.load();await h.prepare('claim');await h.submit();assert.equal(posts,0);assert.match(h.error.value,/quota/)
})
test('IF14 actual page drops old identity result and suppresses writes after revocation',async()=>{
  const d=deferred();let calls=0;const h=harness('ExceptionCasePage.vue','load,prepare,submit,detail,review',{api:{detail:()=>++calls===1?Promise.resolve(caseValue()):d.promise,action:async()=>{throw Error('must not write')}}})
  await h.load();await h.prepare('claim');h.identity.handle=false;await h.submit();assert.equal(h.review.value,null)
  const loading=h.load();h.identity.view=false;d.resolve(caseValue({caseNo:'EC1',version:9}));await loading;assert.equal(h.detail.value,null)
})
test('IF14 same-page list races keep newest request and failed pagination keeps prior result',async()=>{
  const requests=[],h=harness('ExceptionListPage.vue','load,rows,page,error,filters',{api:{list:p=>{const d=deferred();requests.push({p,...d});return d.promise}}})
  const a=h.load({page:1,pageSize:20,status:'OPEN'}),b=h.load({page:2,pageSize:20,status:'RESOLVED'})
  requests[1].resolve({page:2,total:45,records:[{caseNo:'new'}]});await b;requests[0].resolve({page:1,total:1,records:[{caseNo:'old'}]});await a;assert.equal(h.rows.value[0].caseNo,'new')
  const failed=h.load({page:3,pageSize:20});requests[2].reject(Error('offline'));await failed;assert.equal(h.page.value,2);assert.equal(h.rows.value[0].caseNo,'new')
  const retry=h.load();assert.equal(requests[3].p.page,3);requests[3].resolve({page:3,total:45,records:[]});await retry
})
test('IF15 read is own notification only and never dispatches claim; external and unknown retry are blocked',async()=>{
  const calls=[],h=harness('ExceptionListPage.vue','noticeAction',{api:{read:async no=>{calls.push(['read',no]);return {noticeNo:no}},retry:async no=>{calls.push(['retry',no]);return {noticeNo:no}}}})
  h.route.meta.exceptionMode='inbox';await tick();await h.noticeAction({noticeNo:'EN1',caseNo:'EC1',channel:'IN_APP',deliveryState:'DELIVERED'},'read')
  await h.noticeAction({noticeNo:'EN2',channel:'SMS',deliveryState:'FAILED'},'retry');await h.noticeAction({noticeNo:'EN3',channel:'IN_APP',deliveryState:'UNKNOWN'},'retry')
  assert.deepEqual(calls,[['read','EN1']])
})
test('IF14 real templates compile and expose actual action handlers with scoped source display',()=>{
  for(const file of ['ExceptionCasePage.vue','ExceptionListPage.vue']) {
    const descriptor=parse(read(`src/pages/exceptions/${file}`)).descriptor
    const compiled=compileTemplate({source:descriptor.template.content,filename:file,id:file})
    assert.deepEqual(compiled.errors,[]);assert.match(compiled.code,/onClick/)
  }
  const text=read('src/pages/exceptions/ExceptionCasePage.vue');assert.match(text,/@click="prepare\('claim'\)"/);assert.match(text,/@click="submit"/);assert.match(text,/@click="runPending\(true\)"/)
})

test('IF14 ADMIN adapter preserves COUNT origin and sends only fixed original plan operations',async()=>{
  const h=apiHarness(),p=h.api.dashboard.issues();await tick();h.requests[0].reply([{id:'44',checkType:4,checkDate:'2026-12-01',diffAmount:25,windowFrom:'a',windowTo:'b'}]);const [value]=await p
  assert.equal(value.id,'44');assert.equal(value.checkType,4);assert.equal(value.windowFrom,'a');assert.equal(value.unit,'COUNT');assert.equal(value.text.includes('¥'),false)
  const call=h.api.exceptions.originalPlanAction('R1','refresh',{bad:true});await tick();assert.equal(h.requests[1].url,'/admin/refund/R1/refresh');assert.equal(h.requests[1].options.body,undefined);h.requests[1].reply({});await call
  assert.throws(()=>h.api.exceptions.originalPlanAction('R1','prepare',{}),/仅可恢复/)
})
test('IF14 ADMIN SET daily check is independent of overview and maintains actual source ids',async()=>{
  const calls=[],h=harness('DailyCheckPage.vue','load,result,open',{api:{daily:async p=>{calls.push(p);return {page:1,total:1,records:[{id:'99',checkType:4,authorizedFailedCount:25,unit:'COUNT'}]}}}})
  h.context.selectedShop=()=> '5';await h.load();assert.equal(calls[0].shopId,'5');h.open(h.result.value.records[0]);assert.equal(h.writes.at(-1)[1].path,'/report/daily-check/99')
  const source=read('src/pages/dashboard/DashboardPage.vue');assert.ok(source.indexOf('aria-label="对账入口"')<source.indexOf('v-if="error"'))
})
test('IF14 ADMIN source API omits empty dates and serializes only original create request',async()=>{
  const h=apiHarness(),query=h.api.exceptions.daily({page:1,pageSize:20,dateStart:'',dateEnd:undefined,shopId:'5'});await tick()
  assert.equal(h.requests[0].url,'/admin/report/daily-check?page=1&pageSize=20&shopId=5');h.requests[0].reply({page:1,total:0,records:[]});await query
  const create=h.api.exceptions.create('REFUND_PLAN','10',{requestId:'stable-source-key'});await tick();assert.deepEqual(JSON.parse(h.requests[1].options.body),{requestId:'stable-source-key'});h.requests[1].reply({caseNo:'EC1'});await create
})
test('IF14 source consumer recovers same canonical case after lost create without second create',async()=>{
  let source={sourceType:'REFUND_PLAN',sourceId:'10',allowedActions:[],caseNo:null},posts=0
  const h=harness('ExceptionSourcePage.vue','load,create,pending,source',{route:{params:{sourceType:'REFUND_PLAN',sourceId:'10'},query:{returnTo:'/report/daily-check/55?page=2&shopId=5'},fullPath:'/exception-sources/REFUND_PLAN/10'},api:{source:async()=>clone(source),create:async()=>{posts++;source.caseNo='EC1';throw Error('lost response')}}})
  await h.load();await h.create();assert.ok(h.pending.value);await h.create();assert.equal(posts,1);assert.equal(h.pending.value,null);assert.equal(h.writes.at(-1)[1].query.returnTo,'/report/daily-check/55?page=2&shopId=5')
})
test('IF14 inline original plan refuses changed cash/version after summary and drops identity-late GET',async()=>{
  const s=source();let version=1,writes=0
  const h=harness('OriginalPlan.vue','prepare,execute,review,cashConfirmed,error',{props:Vue.reactive({source:s,caseNo:'EC1'}),api:{source:async()=>clone(s),originalPlan:async()=>({...clone(s.originalPlan),planVersion:version}),originalPlanAction:async()=>{writes++}}})
  await h.prepare('confirm');h.cashConfirmed.value=true;version=2;await h.execute(false);assert.equal(writes,0);assert.match(h.error.value,/版本/)
})
function source() {return {sourceType:'REFUND_PLAN',sourceId:'10',sourceVersion:'v1',businessNo:'R1',allowedActions:[{action:'OPEN_ORIGINAL_REFUND',method:'GET',path:'/admin/refund/R1',businessNo:'R1',tableId:null,planVersion:1,presentation:'INLINE_ORIGINAL_PLAN',uiPath:null}],originalPlan:{refundNo:'R1',orderNo:'O1',tableId:null,planVersion:1,executionPhase:'HANDOVER_PENDING',status:0,refundAmount:500,wxpayAmount:0,storedPrincipalAmount:0,storedGiftAmount:0,pointAmount:0,cashAmount:500,confirmedCashAmount:null,confirmedAt:null,pointEarnDue:null,pointEarnBack:null,allowedOperations:['GET','CONFIRM']}}}
test('IF14 inline original plan requires fresh reads and independent cash confirmation before POST',async()=>{
  const s=source(),calls=[],props=Vue.reactive({source:s,caseNo:'EC1'})
  const h=harness('OriginalPlan.vue','prepare,execute,review,cashConfirmed,pending,plan',{props,api:{source:async()=>{calls.push('source');return clone(s)},originalPlan:async()=>{calls.push('get');return clone(s.originalPlan)},originalPlanAction:async(no,action,body)=>{calls.push(['post',no,action,clone(body)]);return {...clone(s.originalPlan),executionPhase:'COMPLETED',confirmedAt:'2026-12-01T16:00:00',confirmedCashAmount:500}}}})
  await h.prepare('confirm');await h.execute(false);assert.equal(calls.filter(x=>Array.isArray(x)).length,0)
  h.cashConfirmed.value=true;await h.execute(false);assert.deepEqual(calls,['source','get','source','get',['post','R1','confirm',{planVersion:1,confirmedCashAmount:500,cashRefundConfirmed:true}]]);assert.equal(h.pending.value,null)
})
test('IF14 original plan timeout is recovered by original confirmation facts without duplicate POST',async()=>{
  const s=source();let posts=0,completed=false;const h=harness('OriginalPlan.vue','prepare,execute,read,cashConfirmed,pending',{props:Vue.reactive({source:s,caseNo:'EC1'}),api:{source:async()=>clone(s),originalPlan:async()=>({...clone(s.originalPlan),...(completed?{executionPhase:'COMPLETED',confirmedAt:'2026-12-01T16:00:00',confirmedCashAmount:500}:{})}),originalPlanAction:async()=>{posts++;throw Error('timeout')}}})
  await h.prepare('confirm');h.cashConfirmed.value=true;await h.execute(false);assert.ok(h.pending.value);completed=true;await h.read();assert.equal(h.pending.value,null);assert.equal(posts,1)
})

test('IF15 policy validates distinct actors, explicit Shanghai windows and integer escalation; no default all staff',()=>{
  const form=model.policyForm();assert.equal(form.primaryActorId,'');assert.deepEqual(form.dutyWindows,[])
  form.primaryActorId='1';form.backupActorId='1';assert.throws(()=>model.policyBody(form,0),/不同/)
  form.backupActorId='2';form.dutyWindows=[{weekday:1,start:'22:00',end:'02:00'}];assert.throws(()=>model.policyBody(form,0),/跨午夜/)
  form.dutyWindows=[{weekday:1,start:'22:00',end:'24:00'}];form.unclaimedEscalationMinutes='1.5';assert.throws(()=>model.policyBody(form,0),/分钟/)
  form.unclaimedEscalationMinutes='60';form.channels=['SMS','IN_APP'];const body=model.policyBody(form,3);assert.equal(body.expectedRevision,3);assert.deepEqual(body.channels,['IN_APP','SMS']);assert.equal(body.dutyWindows[0].end,'24:00')
})
function policyValue(extra={}) {return {type:platform?'REFUND_REVIEW':'KDS_DELIVERY',shopId:platform?null:'5',revision:0,enabled:false,dutyWindows:[],channels:[],configGaps:['NOT_CONFIGURED'],onDuty:false,...extra}}
const policyRoute=()=>({query:{shopId:platform?undefined:'5'},path:'/exception-notification-policy',fullPath:'/exception-notification-policy'})
test('IF15 actual policy page saves strict DTO after fresh version and retains user input on cancel',async()=>{
  let value=policyValue();const writes=[]
  const h=harness('ExceptionPolicyPage.vue','load,form,prepare,review,submit,pending,currentPolicy',{route:policyRoute(),api:{policy:async()=>clone(value),savePolicy:async(type,shop,body)=>{writes.push(clone(body));value={...value,...body,revision:body.expectedRevision+1};delete value.expectedRevision;return clone(value)}}})
  await h.load();h.form.value.primaryActorId='1';h.form.value.backupActorId='2';h.form.value.channels=['IN_APP'];h.form.value.dutyWindows=[{weekday:1,start:'00:00',end:'24:00'}];h.form.value.unclaimedEscalationMinutes='60';h.form.value.severityThreshold='CRITICAL';h.prepare()
  h.review.value=null;assert.equal(h.form.value.primaryActorId,'1');h.prepare();await h.submit(false)
  assert.equal(writes.length,1);assert.deepEqual(Object.keys(writes[0]).sort(),['expectedRevision','enabled','primaryActorId','backupActorId','dutyWindows','unclaimedEscalationMinutes','severityThreshold','channels'].sort());assert.equal(h.pending.value,null);assert.equal(h.currentPolicy.value.revision,1)
})
test('IF15 unknown policy save re-reads exact original type and recognizes matching contents without another PUT',async()=>{
  let value=policyValue(),writes=0
  const h=harness('ExceptionPolicyPage.vue','load,form,prepare,submit,pending',{route:policyRoute(),api:{policy:async()=>clone(value),savePolicy:async(type,shop,body)=>{writes++;value={...value,...body,revision:body.expectedRevision+1};delete value.expectedRevision;throw Error('timeout')}}})
  await h.load();h.form.value.primaryActorId='1';h.form.value.backupActorId='2';h.prepare();await h.submit();assert.ok(h.pending.value);await h.submit(true);assert.equal(h.pending.value,null);assert.equal(writes,1)
})
test('IF15 concurrent policy change preserves draft and prevents stale overwrite; revoked config blocks submit',async()=>{
  let value=policyValue(),writes=0
  const h=harness('ExceptionPolicyPage.vue','load,form,prepare,submit,review,conflict,error',{route:policyRoute(),api:{policy:async()=>clone(value),savePolicy:async()=>{writes++}}})
  await h.load();h.form.value.primaryActorId='1';h.prepare();value=policyValue({revision:1,primaryActorId:'3'});await h.submit();assert.equal(writes,0);assert.equal(h.form.value.primaryActorId,'1');assert.equal(h.conflict.value,true)
  h.identity.policy=false;await h.submit();assert.equal(writes,0)
})
test('IF15 unknown notice retry queries original case notice and never retries UNKNOWN or delivered intent',async()=>{
  let notice={noticeNo:'EN1',caseNo:'EC1',channel:'IN_APP',deliveryState:'FAILED',attemptCount:1},posts=0
  const h=harness('ExceptionListPage.vue','noticeAction,pendingNotice,error',{route:{meta:{exceptionMode:'inbox'}},api:{detail:async()=>caseValue({notices:[clone(notice)]}),retry:async()=>{posts++;throw Error('timeout')}}})
  await h.noticeAction(notice,'retry');assert.ok(h.pendingNotice.value);const intent=clone(h.pendingNotice.value)
  notice.deliveryState='UNKNOWN';await h.noticeAction(intent,'retry',true);assert.equal(posts,1);assert.ok(h.pendingNotice.value)
  notice.deliveryState='DELIVERED';await h.noticeAction(intent,'retry',true);assert.equal(posts,1);assert.equal(h.pendingNotice.value,null)
})
test('IF14 close/release/assign actual consumers enforce current owner, carry reasons and preserve original request after conflict read failure',async()=>{
  const writes=[];let detail=caseValue({status:'CLAIMED',ownerActorType:platform?'PLATFORM':'ADMIN',ownerActorId:'1',canClose:true})
  const h=harness('ExceptionCasePage.vue','load,prepare,submit,reason,targetType,targetId,pending,error',{api:{detail:async()=>clone(detail),action:async(no,action,body)=>{writes.push({action,body:clone(body)});detail={...detail,version:detail.version+1,timeline:[...detail.timeline,event({action,body})]};return clone(detail)}}})
  await h.load();h.reason.value='已核对完整原回执';await h.prepare('close');await h.submit();assert.equal(writes[0].body.conclusion,'已核对完整原回执')
  h.reason.value='交接原店责任';h.targetType.value=platform?'ADMIN':'PLATFORM';h.targetId.value='8';await h.prepare('assign');await h.submit();assert.equal(writes[1].body.targetActorId,'8');assert.equal(writes[1].body.targetActorType,platform?'ADMIN':'PLATFORM')
  h.reason.value='释放交接';await h.prepare('release');h.api.action=async()=>{throw {code:3014,message:'conflict'}};h.api.detail=async()=>{throw Error('read offline')};await h.submit();assert.ok(h.pending.value);assert.match(h.error.value,/read offline/)
})
test('IF14 compiled real case template invokes claim and confirmation handlers, then renders recovery action',async()=>{
  const h=harness('ExceptionCasePage.vue','load,prepare,submit,runPending,detail,pending,review,reason,targetType,targetId,context,no,back,can,loading,busy,error,message,reviewPanel,noticePending,retryNotice',{api:{action:async()=>{throw Error('offline')}}})
  await h.load()
  const descriptor=parse(read('src/pages/exceptions/ExceptionCasePage.vue')).descriptor,compiled=compileTemplate({source:descriptor.template.content,filename:'ExceptionCasePage.vue',id:'case'})
  assert.deepEqual(compiled.errors,[])
  const ctx={...h.ctx};for(const line of compiled.code.matchAll(/import \{([^}]+)\} from "vue"/g))for(const entry of line[1].split(',')){const [name,alias]=entry.trim().split(/\s+as\s+/);ctx[alias||name]=Vue[name]}
  ctx._resolveComponent=name=>name;ctx._resolveDirective=()=>({})
  vm.createContext(ctx);vm.runInContext(compiled.code.replace(/^import.*$/gm,'').replace('export function render','function render')+'\nglobalThis.render=render;',ctx)
  const instance=Vue.proxyRefs({...h.ctx.sut,...model,JSON})
  const nodes=()=>{const out=[];function walk(node){if(!node||typeof node!=='object')return;out.push(node);if(Array.isArray(node.children))node.children.forEach(walk);else if(node.children?.default)node.children.default().forEach(walk)}walk(ctx.render(instance,[]));return out}
  const claim=nodes().find(node=>typeof node.props?.onClick==='function'&&String(node.props.onClick).includes("prepare('claim')"));assert.ok(claim);await claim.props.onClick();assert.ok(h.review.value)
  const confirm=nodes().find(node=>node.props?.onClick===h.submit || typeof node.props?.onClick==='function' && String(node.props.onClick).includes('_ctx.submit'));assert.ok(confirm);await confirm.props.onClick();assert.ok(h.pending.value)
  const recovery=nodes().find(node=>typeof node.props?.onClick==='function'&&String(node.props.onClick).includes('runPending(true)'));assert.ok(recovery)
})
test('IF15 policy-config actor retries only original failed IN_APP notice from fresh case; permission revoke blocks',async()=>{
  const notice={caseNo:'EC1',noticeNo:'EN1',channel:'IN_APP',deliveryState:'FAILED',attemptCount:1},writes=[]
  const h=harness('ExceptionCasePage.vue','load,retryNotice,noticePending',{api:{detail:async()=>caseValue({notices:[clone(notice)]}),retry:async no=>{writes.push(no);notice.deliveryState='QUEUED';throw Error('lost')}}})
  await h.load();await h.retryNotice(notice);assert.ok(h.noticePending.value);await h.retryNotice(h.noticePending.value,true);assert.deepEqual(writes,['EN1']);assert.equal(h.noticePending.value,null)
  h.identity.policy=false;await h.retryNotice({...notice,deliveryState:'FAILED'});assert.equal(writes.length,1)
})

function repairNodes(h, file) {
  const descriptor=parse(read(`src/pages/exceptions/${file}`)).descriptor,bindings=compileScript(descriptor,{id:'ex-repair'}).bindings,compiled=compileTemplate({source:descriptor.template.content,filename:file,id:'ex-repair',compilerOptions:{bindingMetadata:bindings}})
  assert.deepEqual(compiled.errors,[]);h.ctx.Vue=Vue
  vm.runInContext('{'+compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+';globalThis.repairRender=render;}',h.ctx)
  vm.runInContext(`globalThis.repairView=proxyRefs({${Object.keys(bindings).map(name=>`${name}:typeof ${name}==='undefined'?{name:'${name}'}:${name}`).join(',')}})`,h.ctx)
  const out=[];function visit(n){if(!n||typeof n!=='object')return;if(Array.isArray(n)){n.forEach(visit);return}out.push(n);if(Array.isArray(n.children))n.children.forEach(visit);else if(typeof n.children?.default==='function')visit(n.children.default())}visit(vm.runInContext('repairRender({},[],{},repairView)',h.ctx));return out
}
const repairText = (h,file) => repairNodes(h,file).filter(n=>typeof n.children==='string').map(n=>n.children).join('\n')
const repairButton = (h,file,text) => repairNodes(h,file).find(n=>typeof n.props?.onClick==='function'&&(n.children===text||typeof n.children?.default==='function'&&n.children.default().some?.(c=>c.children===text)))
test('AD025 first chain actual case and inbox page2 total20 reload page1 with identical filters; total21 keeps page2 and zero clamps',async()=>{
  for(const mode of ['cases','inbox'])for(const total of [21,20,0]){
    const calls=[],query=mode==='cases'?{shopId:'5',dateStart:'2026-11-01',dateEnd:'2026-12-01',status:'OPEN',page:'2'}:{readState:'UNREAD',page:'2'}
    const api=async params=>{calls.push(clone(params));return {page:params.page,total,records:params.page===2&&total<=20?[]:total?[{caseNo:'EC21'}]:[]}}
    const h=harness('ExceptionListPage.vue','load,rows,page,total,error,pageNotice',{route:{query,meta:{exceptionMode:mode},path:mode==='cases'?'/exceptions':'/exception-inbox'},api:{list:api,inbox:api}})
    await h.load();assert.deepEqual(calls.map(c=>c.page),total===21?[2]:[2,1]);assert.equal(h.page.value,total===21?2:1);assert.equal(h.route.query.page,total===21?'2':'1')
    if(calls.length===2)assert.deepEqual({...calls[0],page:1},calls[1]);for(const [key,value] of Object.entries(query))if(key!=='page')assert.equal(h.route.query[key],value)
    assert.match(repairText(h,'ExceptionListPage.vue'),total===21?/第 2 页/:/已返回第 1 页/)
  }
})
test('AD029 first chain actual resolved case template no longer asks to finish original business; owner and gaps remain distinct',async()=>{
  const h=harness('ExceptionCasePage.vue','load,detail',{api:{detail:async()=>caseValue({status:'RESOLVED',canClose:false})}});await h.load()
  let visible=repairText(h,'ExceptionCasePage.vue');assert.match(visible,/此工单已核证关闭/);assert(!visible.includes('完成原业务后再次核证'))
  h.detail.value=caseValue({status:'CLAIMED',ownerActorType:platform?'PLATFORM':'ADMIN',ownerActorId:'2'});assert.match(repairText(h,'ExceptionCasePage.vue'),/其他人员负责/)
  h.detail.value=caseValue({status:'WAITING_VERIFICATION',ownerActorType:platform?'PLATFORM':'ADMIN',ownerActorId:'1',source:{sourceType:'REFUND_PLAN',sourceId:'10',allowedActions:[],unknownFacts:['MISSING_PROOF']}});visible=repairText(h,'ExceptionCasePage.vue');assert.match(visible,/原来源仍有待核事实/);assert.match(visible,/MISSING_PROOF/)
})

test('AD025 failed clamped page keeps old visible result and original filters; explicit retry only reads corrected page',async()=>{
  const calls=[],h=harness('ExceptionListPage.vue','load,rows,page,total,error,pageNotice',{route:{query:{status:'OPEN',shopId:'5',page:'2'}},api:{list:async p=>{calls.push(clone(p));return {page:p.page,total:21,records:[{caseNo:'EC21'}]}}}})
  await h.load();h.api.list=async p=>{calls.push(clone(p));if(p.page===1)throw Error('clamped read offline');return{page:2,total:20,records:[]}}
  await h.load();assert.equal(h.page.value,2);assert.equal(h.total.value,21);assert.equal(h.rows.value[0].caseNo,'EC21');assert.equal(h.route.query.page,'2');assert.equal(h.route.query.status,'OPEN');assert.match(h.error.value,/clamped read offline/)
  h.api.list=async p=>{calls.push(clone(p));return {page:p.page,total:20,records:[{caseNo:'EC1'}]}};await h.load();assert.equal(calls.at(-1).page,1);assert.equal(calls.at(-1).status,'OPEN');assert.equal(calls.at(-1).shopId,'5');assert.equal(h.page.value,1);assert.equal(h.rows.value[0].caseNo,'EC1')
})
test('AD025 actual inbox read handler shrinks UNREAD page without claiming case',async()=>{
  let read=false;const calls=[],h=harness('ExceptionListPage.vue','load,rows,page,noticeAction',{route:{query:{readState:'UNREAD',page:'2'},meta:{exceptionMode:'inbox'},path:'/exception-inbox'},api:{inbox:async p=>{calls.push(clone(p));return {page:p.page,total:read?20:21,records:p.page===2&&read?[]:[{noticeNo:'EN21',caseNo:'EC21',channel:'IN_APP',deliveryState:'DELIVERED',readAt:null}]}},read:async no=>{assert.equal(no,'EN21');read=true;return{noticeNo:no}},action:async()=>{throw Error('must not claim')}}})
  await h.load();await repairButton(h,'ExceptionListPage.vue','标记本人已读').props.onClick();assert.deepEqual(calls.map(c=>c.page),[2,2,1]);assert(calls.every(c=>c.readState==='UNREAD'));assert.equal(h.page.value,1)
})
test('AD030 source-resolved notice text uses attemptCount and never offers retry; real FAILED stays fresh-GET gated',async()=>{
  const sourceResolved={caseNo:'EC1',channel:'IN_APP',deliveryState:'FAILED',lastErrorCode:'SOURCE_RESOLVED',readAt:null}
  const cancelled={...sourceResolved,noticeNo:'EN0',attemptCount:0},attempted={...sourceResolved,noticeNo:'EN1',attemptCount:2}
  const unknown=[{...sourceResolved,noticeNo:'EN2'},{...sourceResolved,noticeNo:'EN3',attemptCount:null},
    {...sourceResolved,noticeNo:'EN6',attemptCount:-1},{...sourceResolved,noticeNo:'EN7',attemptCount:1.5},
    {...sourceResolved,noticeNo:'EN8',attemptCount:'2'},{...sourceResolved,noticeNo:'EN9',attemptCount:Number.MAX_SAFE_INTEGER+1}]
  const sent={caseNo:'EC1',noticeNo:'EN4',channel:'IN_APP',deliveryState:'DELIVERED',lastErrorCode:null,attemptCount:1,readAt:'2026-12-01T12:00:00+08:00'}
  const failed={caseNo:'EC1',noticeNo:'EN5',channel:'IN_APP',deliveryState:'FAILED',lastErrorCode:'TEMPORARY_FAILURE',attemptCount:1,readAt:null,currentRecipient:true},writes=[]
  assert.equal(model.cancelledNotice(cancelled),true);assert.match(model.noticeDeliveryText(cancelled),/来源已解决，通知未发送，已取消/);assert.doesNotMatch(model.noticeDeliveryText(cancelled),/工单已解决/)
  assert.equal(model.cancelledNotice(attempted),false);assert.equal(model.terminalNotice(attempted),true);assert.match(model.noticeDeliveryText(attempted),/已有 2 次投递尝试/);assert.match(model.noticeDeliveryText(attempted),/后续投递已停止/)
  for(const item of unknown){assert.equal(model.cancelledNotice(item),false);assert.match(model.noticeDeliveryText(item),item.attemptCount==null?/尝试次数缺失.*待核/:/尝试次数无效.*待核/);assert.equal(model.retryableNotice(item,'OPEN'),false)}
  assert.equal(model.noticeDeliveryText(sent),'已入站内箱');assert.equal(model.retryableNotice(sent,'OPEN'),false)
  assert.equal(model.retryableNotice(failed,'OPEN'),true);assert.equal(model.retryableNotice(failed,'RESOLVED'),false)
  assert.equal(model.retryableNotice({...cancelled,attemptCount:0},'OPEN'),false)
  assert.equal(model.terminalNotice({...failedSourceResolvedForTest(),attemptCount:null}),true)
  let fresh=caseValue({status:'OPEN',notices:[cancelled,attempted,sent]})
  const h=harness('ExceptionCasePage.vue','load,detail,retryNotice,noticePending',{api:{detail:async()=>clone(fresh),retry:async no=>{writes.push(no);return{noticeNo:no}}}});await h.load()
  let text=repairText(h,'ExceptionCasePage.vue');assert.match(text,/待认领/);assert.match(text,/来源已解决，通知未发送，已取消/);assert.doesNotMatch(text,/工单已解决，通知未发送/);assert.match(text,/已有 2 次投递尝试/);assert.match(text,/已入站内箱/);assert.match(text,/已读/);assert.equal(repairButton(h,'ExceptionCasePage.vue','核对并重试原站内通知'),undefined)
  for(const item of [cancelled,attempted,...unknown]) await h.retryNotice(item)
  assert.deepEqual(writes,[])
  const staleFailed={...failed,noticeNo:attempted.noticeNo}
  let detailReads=0;fresh=caseValue({status:'OPEN',notices:[attempted]})
  const openCase=harness('ExceptionCasePage.vue','load,retryNotice,noticePending',{api:{detail:async()=>{detailReads++;return clone(fresh)},retry:async no=>{writes.push(no);return{noticeNo:no}}}});await openCase.load()
  assert.equal(repairButton(openCase,'ExceptionCasePage.vue','核对并重试原站内通知'),undefined)
  const caseReads=detailReads;await openCase.retryNotice(staleFailed);assert.equal(detailReads,caseReads+1);assert.deepEqual(writes,[])
  detailReads=0;fresh=caseValue({status:'OPEN',notices:[failed]})
  const retryCase=harness('ExceptionCasePage.vue','load,retryNotice,noticePending',{api:{detail:async()=>{detailReads++;return clone(fresh)},retry:async no=>{writes.push(no);return{noticeNo:no}}}});await retryCase.load()
  const caseRetryButton=repairButton(retryCase,'ExceptionCasePage.vue','核对并重试原站内通知');assert.ok(caseRetryButton)
  const readsBeforeCaseRetry=detailReads;await caseRetryButton.props.onClick();assert.equal(detailReads-readsBeforeCaseRetry,2);assert.deepEqual(writes,['EN5'])
  const handlerOnlyCase=harness('ExceptionCasePage.vue','load,retryNotice,detail',{api:{detail:async()=>caseValue({status:'OPEN',notices:[failed]}),retry:async no=>{writes.push(no);return{noticeNo:no}}}});handlerOnlyCase.context.can=k=>k==='view'||k==='handle';await handlerOnlyCase.load()
  const handlerButton=repairButton(handlerOnlyCase,'ExceptionCasePage.vue','核对并重试原站内通知');assert.ok(handlerButton);await handlerButton.props.onClick();assert.equal(writes.at(-1),'EN5')
  handlerOnlyCase.context.can=k=>k==='view';assert.equal(repairButton(handlerOnlyCase,'ExceptionCasePage.vue','核对并重试原站内通知'),undefined);const deniedWrites=writes.length;await handlerOnlyCase.retryNotice(failed);assert.equal(writes.length,deniedWrites)
  const nonRecipientCase=harness('ExceptionCasePage.vue','load,retryNotice,detail',{api:{detail:async()=>caseValue({status:'OPEN',notices:[{...failed,currentRecipient:false}]}),retry:async no=>{writes.push(no);return{noticeNo:no}}}});nonRecipientCase.context.can=k=>k==='view'||k==='handle';await nonRecipientCase.load()
  assert.equal(repairButton(nonRecipientCase,'ExceptionCasePage.vue','核对并重试原站内通知'),undefined);await nonRecipientCase.retryNotice(failed);assert.equal(writes.length,deniedWrites)
  const configOnlyCase=harness('ExceptionCasePage.vue','load,retryNotice,detail',{api:{detail:async()=>caseValue({status:'OPEN',notices:[failed]}),retry:async no=>{writes.push(no);return{noticeNo:no}}}});configOnlyCase.context.can=k=>k==='view'||k==='policy';await configOnlyCase.load()
  const configButton=repairButton(configOnlyCase,'ExceptionCasePage.vue','核对并重试原站内通知');assert.ok(configButton);await configButton.props.onClick();assert.equal(writes.at(-1),'EN5')
  detailReads=0;fresh=caseValue({status:'OPEN',notices:[attempted]})
  const inbox=harness('ExceptionListPage.vue','load,rows,noticeAction,pendingNotice',{route:{query:{page:'1'},meta:{exceptionMode:'inbox'}},api:{inbox:async p=>({page:p.page,total:1,records:[attempted]}),detail:async()=>{detailReads++;return clone(fresh)},retry:async no=>{writes.push(no);return{noticeNo:no}}}});await inbox.load()
  text=repairText(inbox,'ExceptionListPage.vue');assert.match(text,/来源已解决，已有 2 次投递尝试/);assert.equal(repairButton(inbox,'ExceptionListPage.vue','重试原站内通知'),undefined)
  const inboxReads=detailReads;await inbox.noticeAction(staleFailed,'retry');assert.equal(detailReads,inboxReads+1);assert.equal(writes.length,3)
  detailReads=0
  const retryInbox=harness('ExceptionListPage.vue','load,rows,noticeAction,pendingNotice',{route:{query:{page:'1'},meta:{exceptionMode:'inbox'}},api:{inbox:async p=>({page:p.page,total:1,records:[failed]}),detail:async()=>{detailReads++;return caseValue({status:'OPEN',notices:[failed]})},retry:async no=>{writes.push(no);return{noticeNo:no}}}});await retryInbox.load()
  assert.ok(repairButton(retryInbox,'ExceptionListPage.vue','重试原站内通知'))
  const readsBeforeInboxRetry=detailReads;await repairButton(retryInbox,'ExceptionListPage.vue','重试原站内通知').props.onClick();assert.equal(detailReads-readsBeforeInboxRetry,1);assert.equal(writes.length,4)

  const missingCount={...failed,noticeNo:'EN10'};delete missingCount.attemptCount
  const invalidFailed=[missingCount, {...failed,noticeNo:'EN11',attemptCount:null},
    {...failed,noticeNo:'EN12',attemptCount:-1}, {...failed,noticeNo:'EN13',attemptCount:1.5},
    {...failed,noticeNo:'EN14',attemptCount:'1'}, {...failed,noticeNo:'EN15',attemptCount:Number.MAX_SAFE_INTEGER+1}]
  for(const item of invalidFailed) assert.equal(model.retryableNotice(item,'OPEN'),false)
  assert.equal(model.retryableNotice({...failed,attemptCount:0},'OPEN'),true)

  let invalidCaseDetailReads=0,invalidCaseWrites=0,invalidCaseFresh=invalidFailed[0]
  const invalidCase=harness('ExceptionCasePage.vue','load,retryNotice,detail',{api:{detail:async()=>{invalidCaseDetailReads++;return caseValue({status:'OPEN',notices:[invalidCaseFresh]})},retry:async()=>{invalidCaseWrites++}}})
  await invalidCase.load()
  for(const item of invalidFailed){
    invalidCaseFresh=item
    invalidCase.detail.value=caseValue({status:'OPEN',notices:[item]})
    assert.equal(repairButton(invalidCase,'ExceptionCasePage.vue','核对并重试原站内通知'),undefined)
    const before=invalidCaseDetailReads
    await invalidCase.retryNotice({...failed,noticeNo:item.noticeNo})
    assert.equal(invalidCaseDetailReads,before+1)
  }
  assert.equal(invalidCaseWrites,0)

  let invalidInboxDetailReads=0,invalidInboxWrites=0,invalidInboxFresh=invalidFailed[0]
  const invalidInbox=harness('ExceptionListPage.vue','load,rows,noticeAction',{route:{query:{page:'1'},meta:{exceptionMode:'inbox'}},api:{inbox:async p=>({page:p.page,total:invalidFailed.length,records:invalidFailed}),detail:async()=>{invalidInboxDetailReads++;return caseValue({status:'OPEN',notices:[invalidInboxFresh]})},retry:async()=>{invalidInboxWrites++}}})
  await invalidInbox.load()
  assert.equal(repairButton(invalidInbox,'ExceptionListPage.vue','重试原站内通知'),undefined)
  for(const item of invalidFailed){
    invalidInboxFresh=item
    const before=invalidInboxDetailReads
    await invalidInbox.noticeAction({...failed,noticeNo:item.noticeNo},'retry')
    assert.equal(invalidInboxDetailReads,before+1)
  }
  assert.equal(invalidInboxWrites,0)
})

function failedSourceResolvedForTest(){return{deliveryState:'FAILED',lastErrorCode:'SOURCE_RESOLVED'}}

test('AD030 terminal recovery clears the original intent for every attemptCount shape on case and inbox pages',async()=>{
  const original={caseNo:'EC1',noticeNo:'EN21',channel:'IN_APP',deliveryState:'FAILED',lastErrorCode:'TEMPORARY_FAILURE',attemptCount:1,currentRecipient:true},other={...original,noticeNo:'EN22'}
  const terminalCases=[
    {name:'zero',attemptCount:0},
    {name:'positive',attemptCount:2},
    {name:'missing'},
    {name:'null',attemptCount:null},
    {name:'negative',attemptCount:-1},
    {name:'fraction',attemptCount:1.5},
    {name:'string',attemptCount:'2'},
    {name:'unsafe',attemptCount:Number.MAX_SAFE_INTEGER+1},
  ]
  const writes=[];let currentCase=caseValue({status:'OPEN',notices:[original,other]})
  const page=harness('ExceptionCasePage.vue','load,retryNotice,noticePending,message',{api:{detail:async()=>clone(currentCase),retry:async no=>{writes.push(no);if(no!=='EN22')throw Error('timeout');return{noticeNo:no}}}});await page.load()
  for(let index=0;index<terminalCases.length;index++){
    const spec=terminalCases[index],noticeNo=`EN21-${index}`,candidate={...original,noticeNo}
    currentCase=caseValue({status:'OPEN',notices:[candidate,other]})
    const caseIntentKey='exception-config-notice:v1:ADMIN:1:EC1'
    await page.retryNotice(candidate);assert.equal(page.noticePending.value.noticeNo,noticeNo,`${spec.name}: original case intent saved after timeout`)
    assert.equal(JSON.parse(page.ctx.sessionStorage.getItem(caseIntentKey)).noticeNo,noticeNo,`${spec.name}: original case intent persisted`)
    const terminal={...candidate,deliveryState:'FAILED',lastErrorCode:'SOURCE_RESOLVED'}
    if(Object.hasOwn(spec,'attemptCount')) terminal.attemptCount=spec.attemptCount
    else delete terminal.attemptCount
    currentCase=caseValue({status:'OPEN',episode:2,notices:[terminal,other]})
    const postsBeforeRecovery=writes.length
    await page.retryNotice(candidate,true)
    assert.equal(page.noticePending.value,null,`${spec.name}: case intent cleared after fresh GET`)
    assert.equal(page.ctx.sessionStorage.getItem(caseIntentKey),null,`${spec.name}: persisted case intent removed`)
    assert.equal(writes.length,postsBeforeRecovery,`${spec.name}: terminal case recovery sends no POST`)
    if(spec.name==='zero') assert.match(page.message.value,/未发送，已取消/)
    if(spec.name==='positive') assert.match(page.message.value,/已有 2 次投递尝试.*后续投递已停止/)
    if(spec.name==='missing'||spec.name==='null') assert.match(page.message.value,/次数缺失，通知状态待核/)
    if(['negative','fraction','string','unsafe'].includes(spec.name)) assert.match(page.message.value,/次数无效，通知状态待核/)
  }
  currentCase=caseValue({status:'OPEN',episode:2,notices:[{...other,attemptCount:1}]})
  await page.retryNotice(other);assert.equal(page.noticePending.value,null);assert.deepEqual(writes,terminalCases.map((_,i)=>`EN21-${i}`).concat('EN22'))

  const inboxWrites=[];let inboxState=clone(original),inboxCase=caseValue({status:'OPEN',notices:[inboxState,other]})
  const inbox=harness('ExceptionListPage.vue','noticeAction,pendingNotice,message',{route:{meta:{exceptionMode:'inbox'}},api:{detail:async()=>clone(inboxCase),retry:async no=>{inboxWrites.push(no);if(no!=='EN22')throw Error('timeout');return{noticeNo:no}},inbox:async p=>({page:p.page,total:1,records:[other]})}})
  for(let index=0;index<terminalCases.length;index++){
    const spec=terminalCases[index],noticeNo=`EN31-${index}`,candidate={...original,noticeNo}
    const inboxIntentKey='exception-notice:v1:ADMIN:1'
    inboxState=candidate;inboxCase=caseValue({status:'OPEN',notices:[inboxState,other]})
    await inbox.noticeAction(candidate,'retry');assert.equal(inbox.pendingNotice.value.noticeNo,noticeNo,`${spec.name}: original inbox intent saved after timeout`)
    assert.equal(JSON.parse(inbox.ctx.sessionStorage.getItem(inboxIntentKey)).noticeNo,noticeNo,`${spec.name}: original inbox intent persisted`)
    const terminal={...candidate,deliveryState:'FAILED',lastErrorCode:'SOURCE_RESOLVED'}
    if(Object.hasOwn(spec,'attemptCount')) terminal.attemptCount=spec.attemptCount
    else delete terminal.attemptCount
    inboxState=terminal;inboxCase=caseValue({status:'OPEN',episode:2,notices:[inboxState,other]})
    const postsBeforeRecovery=inboxWrites.length
    await inbox.noticeAction(inbox.pendingNotice.value,'retry',true)
    assert.equal(inbox.pendingNotice.value,null,`${spec.name}: inbox intent cleared after fresh GET`)
    assert.equal(inbox.ctx.sessionStorage.getItem(inboxIntentKey),null,`${spec.name}: persisted inbox intent removed`)
    assert.equal(inboxWrites.length,postsBeforeRecovery,`${spec.name}: terminal inbox recovery sends no POST`)
    if(spec.name==='zero') assert.match(inbox.message.value,/未发送，已取消/)
    if(spec.name==='positive') assert.match(inbox.message.value,/已有 2 次投递尝试.*后续投递已停止/)
    if(spec.name==='missing'||spec.name==='null') assert.match(inbox.message.value,/次数缺失，通知状态待核/)
    if(['negative','fraction','string','unsafe'].includes(spec.name)) assert.match(inbox.message.value,/次数无效，通知状态待核/)
  }
  inboxState=other;inboxCase=caseValue({status:'OPEN',episode:2,notices:[other]})
  await inbox.noticeAction(other,'retry');assert.equal(inbox.pendingNotice.value,null);assert.deepEqual(inboxWrites,terminalCases.map((_,i)=>`EN31-${i}`).concat('EN22'))
})

test('AD025 daily totals and source records clamp while preserving shop dates and nested return query',async()=>{
  for(const checkId of [undefined,'99'])for(const total of [21,20,0]){
    const calls=[],query={page:'2',shopId:'5',dateStart:'2026-11-01',dateEnd:'2026-12-01',returnTo:'/report/daily-check?page=3'},read=async p=>{calls.push(clone(p));return{page:p.page,total,records:total&&p.page===1||total===21?[{id:'99',sourceType:'REFUND_PLAN',sourceId:'10'}]:[]}}
    const h=harness('DailyCheckPage.vue','load,result,page,pageNotice,error',{route:{params:{checkId},query,path:checkId?'/report/daily-check/99':'/report/daily-check'},api:{daily:read,sources:async(id,p)=>{assert.equal(id,'99');return read(p)}}});await h.load();assert.deepEqual(calls.map(p=>p.page),total===21?[2]:[2,1]);assert.equal(h.page.value,total===21?2:1);assert.equal(h.route.query.returnTo,query.returnTo);assert(calls.every(p=>p.shopId==='5'&&p.dateStart===query.dateStart&&p.dateEnd===query.dateEnd))
  }
})

function refundPage(query, phase='COMPLETED') {
  const route=Vue.reactive({params:{id:'88'},query:clone(query)}),calls=[],writes=[]
  const ctx=vm.createContext({...Vue,URLSearchParams,refundState,money:value=>String(value),moneyToFen:value=>Number(value)*100,useRoute:()=>route,useRouter:()=>({replace:async value=>{writes.push(clone(value));route.query=value.query},push:value=>writes.push(value)}),usePermissionStore:()=>({user:{id:'1',merchantId:'T'},can:()=>true}),useToastStore:()=>({}),useContextLifetime:()=>()=>true,useShopContextStore:()=>({label:'原店'}),onMounted(){},PERM:{REFUND:'refund',PRICE_EDIT:'edit'},clearOperation:key=>calls.push(['clear',key]),saveOperation(){},api:{order:{bill:async()=>calls.push(['bill']),lines:async()=>[]},refund:{context:async()=>({reasons:[]}),plans:async()=>({records:[],total:0}),preview:async()=>({amount:0,cap:0,allocation:[],lines:[]})}}})
  vm.runInContext(strip(parse(read('src/pages/table/RefundPage.vue')).descriptor.scriptSetup.content)+'\nglobalThis.sut={finish,operation,loading,exceptionReturn};',ctx)
  ctx.sut.loading.value=false;ctx.sut.operation.value={requests:[],index:0,completed:[],plan:{refundNo:'R1',orderNo:'O1',tableId:'88',executionPhase:phase,status:phase==='COMPLETED'?1:2,wxpayAmount:0,storedPrincipalAmount:0,storedGiftAmount:0,pointAmount:0,cashAmount:500,refundAmount:500,result:{success:true},refundedAt:'2026-12-01T12:00+08:00'}}
  return {...ctx.sut,ctx,route,calls,writes}
}
test('AD027 actual original table entry -> completed refund finish -> same case fresh read retains nested return filters',async()=>{
  const back='/report/daily-check/99?page=2&shopId=5&returnTo='+encodeURIComponent('/report/daily-check?dateStart=2026-11-01&dateEnd=2026-12-01&page=3'),fullPath='/exceptions/EC1?returnTo='+encodeURIComponent(back)
  const original={...source(),allowedActions:[{action:'OPEN_ORIGINAL_REFUND',method:'GET',businessNo:'R1',path:'/admin/refund/R1',tableId:'88',presentation:'TABLE_REFUND_PAGE',uiPath:'/table/88/refund?refundNo=R1'}]}
  const entry=harness('OriginalPlan.vue','tableEntry',{props:{source:original,caseNo:'EC1'},route:{fullPath}});await repairButton(entry,'OriginalPlan.vue','打开原桌台退款计划').props.onClick();const target=entry.writes.at(-1)[1]
  assert.equal(target.path,'/table/88/refund');assert.equal(target.query.refundNo,'R1');const h=refundPage(target.query)
  await repairButton(h,'../table/RefundPage.vue','返回退款明细').props.onClick();assert.deepEqual(clone(h.route.query),{exceptionReturn:fullPath});assert.equal(h.operation.value,null)
  const link=repairNodes(h,'../table/RefundPage.vue').find(n=>n.props?.to===fullPath);assert.ok(link);assert.equal(h.calls.filter(c=>c[0]==='clear').length,1)
  const reads=[],c=harness('ExceptionCasePage.vue','load,back',{route:{params:{caseNo:'EC1'},query:{returnTo:back}},api:{detail:async no=>{reads.push(no);return caseValue()}}});await c.load();assert.deepEqual(reads,['EC1']);assert.equal(c.back.value,back)
})
test('AD027 cancelled failed ordinary and invalid-origin refund finish preserve only safe case return and never create refund',async()=>{
  const target='/exceptions/EC1?returnTo='+encodeURIComponent('/exceptions?status=OPEN&page=2')
  for(const phase of ['COMPLETED','CANCELLED','FAILED'])for(const value of [target,undefined,'https://evil','/exceptions/EC1?returnTo='+encodeURIComponent('//evil')]){
    const h=refundPage({refundNo:'R1',...(value?{exceptionReturn:value}:{})},phase);await h.finish();assert.deepEqual(clone(h.route.query),value===target?{exceptionReturn:target}:{});assert.equal(h.operation.value,null);assert.equal(h.calls.filter(c=>c[0]==='clear').length,1)
  }
})
