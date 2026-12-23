import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import { storedRefundState, storedRefundSegmentText } from '../src/utils/refundState.js'
import { readPage, collectPages } from '../src/utils/pagination.js'
import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
const apiSource=fs.readFileSync(new URL('../src/api/index.js',import.meta.url),'utf8').replace(/^import .*$/gm,'').replaceAll('import.meta.env','({VITE_USE_MOCK:"false",VITE_API_BASE:""})').replace(/\bexport (?=(const|function|class)\b)/g,'').replace(/^export default api\s*$/gm,'')+'\nglobalThis.sut={api,setToken};'
const pageSource=fs.readFileSync(new URL('../src/pages/member/MemberPage.vue',import.meta.url),'utf8').match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'')
function harness(){
 const requests=[],tokens=new Map(),recovery=new Map();let key=0
 const perm={user:{id:'11',merchantId:'22'},shopScope:{mode:'ALL'},can:()=>true}
 const storage=m=>({getItem:k=>m.get(k)??null,setItem:(k,v)=>m.set(k,v),removeItem:k=>m.delete(k)})
 const context={URLSearchParams,AbortController,Date,console,setTimeout:()=>1,clearTimeout(){},localStorage:storage(tokens),sessionStorage:storage(recovery),
  operationKey:p=>`${p}-${++key}`,moneyToFen:v=>{if(!/^\d+(\.\d{1,2})?$/.test(v))throw Error('invalid');return Math.round(Number(v)*100)},
  window:{location:{pathname:'/member',href:''}},
  ref:v=>({value:v}),computed:f=>({get value(){return f()}}),onMounted(){},onBeforeUnmount(){},watch(){},usePermissionStore:()=>perm,useRoute:()=>({query:{}}),useRouter:()=>({replace:async()=>{},push:async()=>{}}),
  fetch:(url,options)=>new Promise((resolve,reject)=>requests.push({url,options,reject,reply:data=>resolve({status:200,json:async()=>({code:0,data})}),refuse:(code,msg)=>resolve({status:code===2003?403:200,json:async()=>({code,msg:msg||`error${code}`})})})),
 }
 Object.assign(context, { readPage, collectPages, storedRefundState, storedRefundSegmentText }); vm.createContext(Object.assign(context, { createCouponApi, createCouponTransport }));vm.runInContext(apiSource,context);vm.runInContext(`{${pageSource}\nglobalThis.page={load,restore,openRefund,submitRefund,queryRefund,rows,keyword,refundTarget,refundAmount,refundReason,confirming,submitting,pending,outcome,canRefund,resultText,segmentText,error,refundError,unresolved};}`,context)
 context.sut.setToken('A');return {...context.sut,page:context.page,requests,recovery,perm}
}
const record=(extra={})=>({id:'55',nickname:'Alpha',phoneMasked:null,phoneState:'UNBOUND',assetAccess:'ALLOWED',assetStates:{point:'PRESENT',stored:'PRESENT',growth:'ABSENT'},pointBalance:0,storedBalance:10000,giftBalance:50,level:null,levelName:null,status:1,createdAt:1794091200000,...extra})
const list=(r=record())=>({records:[r],total:1,page:1,pageSize:50})
const result=state=>({refundNo:'SR-original',refundAmount:1000,status:state==='PROCESSING'?0:state==='COMPLETED'?1:2,state,createdAt:1794091200000,channelStatus:state==='COMPLETED'?'SUCCESS':state==='FAILED'?'CLOSED':'PROCESSING',segments:[{seq:1,amount:1000,status:state==='COMPLETED'?1:state==='FAILED'?2:0,channelStatus:state==='COMPLETED'?'SUCCESS':state==='FAILED'?'CLOSED':'PROCESSING'}]})
const tick=async()=>{for(let i=0;i<12;i++)await Promise.resolve()}
async function loaded(){const h=harness(),p=h.page.load();h.requests[0].reply(list());await p;return h}
function fill(h){h.page.openRefund(h.page.rows.value[0]);h.page.refundAmount.value='10.00';h.page.refundReason.value='原原因';h.page.confirming.value=true}
async function finishWithReload(h,p,state){h.requests.at(-1).reply(result(state));await tick();assert(h.requests.at(-1).url.includes('/member/list'));h.requests.at(-1).reply(list(record({storedBalance:9000})));await p}
let count=0;const pass=n=>{count++;console.log('PASS '+n)}
{
 const h=harness(),p=h.page.load();h.requests[0].reply(list(record({assetAccess:'RESTRICTED',pointBalance:null,storedBalance:null,giftBalance:null,phoneState:'UNAVAILABLE'})));await p
 const row=h.page.rows.value[0];assert.equal(row.point,'权限受限');assert.equal(row.storedFen,null);assert.equal(row.stored,'权限受限');assert.equal(row.levelName,'权限受限');assert.equal(row.phone,'暂不可用');h.page.openRefund(row);assert.equal(h.page.refundTarget.value,null);pass('restricted and unavailable values never become zero or unbound')
}
{
 const h=await loaded();assert.equal(h.page.rows.value[0].point,0);assert.equal(h.page.rows.value[0].levelName,'尚无等级');assert.equal(h.page.rows.value[0].phone,'未绑定');pass('known zero and missing level retain distinct meaning')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();const req=h.requests.at(-1);assert.equal(req.options.headers['Idempotency-Key'],'sr-1');assert.deepEqual(JSON.parse(req.options.body),{refundAmount:1000,reason:'原原因'});assert(h.recovery.size===1);assert(![...h.recovery.values()].join('').includes('Alpha'))
 req.reject(Error('lost'));await p;assert.equal(h.page.unresolved.value,true);assert.equal(h.page.submitting.value,false)
 h.page.refundAmount.value='99';h.page.refundReason.value='changed';const countBefore=h.requests.length;await h.page.submitRefund();assert.equal(h.requests.length,countBefore)
 const unknownQuery=h.page.queryRefund();h.requests.at(-1).refuse(404);await unknownQuery
 const retry=h.page.submitRefund(true);assert.equal(h.requests.at(-1).options.headers['Idempotency-Key'],'sr-1');assert.deepEqual(JSON.parse(h.requests.at(-1).options.body),{refundAmount:1000,reason:'原原因'});await finishWithReload(h,retry,'PROCESSING')
 const noPost=h.requests.length;await h.page.submitRefund(true);assert.equal(h.requests.length,noPost,'PROCESSING only queries; system owns retry');h.page.outcome.value=null
 await h.page.submitRefund(true);assert.equal(h.requests.length,noPost,'known request remains query-only after local outcome is lost')
 const q=h.page.queryRefund();assert(h.requests.at(-1).url.endsWith('/stored-refund/result?requestId=sr-1'));await finishWithReload(h,q,'COMPLETED')
 assert.equal(h.page.pending.value,null);assert.equal(h.recovery.size,0);assert(h.page.resultText.value.includes('全部分段已确认成功'));assert.equal(h.page.rows.value[0].storedFen,9000);pass('lost result preserves exact original key and body and queries before explicit continue')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();await finishWithReload(h,p,'FAILED');assert.equal(h.page.outcome.value.state,'FAILED');assert(h.page.resultText.value.includes('失败'));assert.equal(h.page.pending.value,null);pass('failed terminal is visible without success feedback')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();h.requests.at(-1).reject(Error('lost'));await p;const q=h.page.queryRefund();h.requests.at(-1).refuse(404);await q;assert(h.page.pending.value);assert(h.page.unresolved.value);assert(h.page.refundError.value.includes('不能据此判断未受理'));pass('missing receipt does not clear original intent or create a new key')
}
{
 const h=harness();h.recovery.set('dining_member_refund:22:11',JSON.stringify({requestId:'old-key',memberId:'55',refundAmount:1000,reason:'same'}));const p=h.page.restore();h.requests[0].reply(list());await tick();assert(h.requests.at(-1).url.endsWith('requestId=old-key'));await finishWithReload(h,p,'COMPLETED');assert.equal(h.requests.filter(r=>r.options.method==='POST').length,0);pass('reload restores identity-scoped original intent and only queries')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();h.setToken('B');h.perm.user={id:'33',merchantId:'22'};h.requests.at(-1).reply(result('COMPLETED'));await p;assert.equal(h.page.outcome.value,null);assert.equal(h.requests.filter(r=>r.url.includes('/member/list')).length,1);pass('old account result cannot update page or clear another identity recovery')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();h.requests.at(-1).refuse(2003);await p;assert.equal(h.page.canRefund.value,false);assert.equal(h.page.rows.value.length,0);assert.equal(h.page.refundTarget.value,null);assert.equal(h.page.pending.value,null);assert.equal(h.recovery.size,1);pass('revocation clears visible sensitive data and preserves original recovery for later authorization')
}
{
 const h=await loaded();h.perm.shopScope.mode='SET';assert.equal(h.page.canRefund.value,false);h.perm.shopScope.mode='ALL';h.perm.can=c=>c!=='member:asset:view';assert.equal(h.page.canRefund.value,false);pass('refund requires independent asset action and ALL in UI')
}
{
 const h=await loaded();h.page.keyword.value='first';const a=h.page.load();h.page.keyword.value='second';const b=h.page.load();h.requests.at(-1).reply(list(record({nickname:'Second'})));await b;h.requests.at(-2).reply(list(record({nickname:'First'})));await a;assert.equal(h.page.rows.value[0].nickname,'Second');pass('out of order searches cannot overwrite current member list')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();const r=h.requests.at(-1);const l=h.page.load();h.requests.at(-1).reply(list());await l;r.reply(result('PROCESSING'));await tick();h.requests.at(-1).reply(list(record({storedBalance:9000})));await p;assert.equal(h.page.submitting.value,false);assert.equal(h.page.outcome.value.state,'PROCESSING');pass('parallel list refresh does not strand refund submission state')
}
{
 const h=harness(),p=h.api.account.logs();h.requests[0].reply({records:[{id:'1',userId:'2',module:'member',action:'adjust_stored',targetType:'member',targetId:'55',createdAt:1794091200000}]});const rows=await p;assert.equal(rows[0].action,'会员 / 调整储值');assert.equal(rows[0].target,'会员 #55');assert.equal(rows[0].result,'record');assert.equal(rows[0].diff,undefined);assert.equal(rows[0].ip,undefined);assert.equal(rows[0].requestId,undefined);pass('audit adapter neither fabricates success nor returns raw fields')
}
{
 const h=await loaded();h.page.openRefund(h.page.rows.value[0]);h.page.refundAmount.value='10.00';const before=h.requests.length;await h.page.submitRefund();assert.equal(h.requests.length,before);pass('new refund cannot submit before explicit confirmation')
}
{
 const h=await loaded();h.page.keyword.value='13800001234';const p=h.page.load();h.requests.at(-1).refuse(2003,'PHONE_SEARCH_UNAVAILABLE：仅支持昵称');await p;assert(h.page.canRefund.value);h.page.keyword.value='Alpha';const q=h.page.load();h.requests.at(-1).reply(list());await q;assert.equal(h.page.rows.value.length,1);pass('unsupported phone search does not revoke valid refund access')
}
{
 const h=harness(),p=h.page.load();h.requests[0].reply(list(record({level:null,levelName:null,assetStates:{growth:'UNAVAILABLE'}})));await p;assert.equal(h.page.rows.value[0].levelName,'不可用');pass('unavailable growth level cannot masquerade as uncreated level')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();h.requests.at(-1).reply({...result('PROCESSING'),channelStatus:'ABNORMAL',segments:[{seq:1,amount:500,status:1,channelStatus:'SUCCESS'},{seq:2,amount:500,status:0,channelStatus:'ABNORMAL'}]});await tick();h.requests.at(-1).reply(list());await p
 assert(h.page.pending.value);assert(h.page.unresolved.value);assert(h.page.resultText.value.includes('需原商户处理'));assert.equal(h.page.segmentText(h.page.outcome.value.segments[0]),'已成功');assert.equal(h.page.segmentText(h.page.outcome.value.segments[1]),'渠道异常，需处理');pass('ABNORMAL parent preserves original intent and displays successful and pending segments separately')
}
{
 const h=await loaded();fill(h);const p=h.page.submitRefund();h.requests.at(-1).reply({...result('PROCESSING'),state:'COMPLETED'});await tick();h.requests.at(-1).reply(list());await p
 assert(h.page.pending.value);assert(h.page.unresolved.value);assert(!h.page.resultText.value.includes('全部分段已确认成功'));pass('COMPLETED text alone without successful numeric status cannot finish a refund')
}
console.log(`${count} member action regressions passed`)
