import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
import test from 'node:test'
const root=new URL('../',import.meta.url)
const apiSource=fs.readFileSync(new URL('src/api/index.js',root),'utf8').replace(/^import .*$/gm,'').replaceAll('import.meta.env','({VITE_USE_MOCK:"false",VITE_API_BASE:""})').replace(/\bexport (?=(const|function|class)\b)/g,'').replace(/^export default api\s*$/gm,'')+'\nglobalThis.sut={api,setToken,captureIdentity};'
const setup=fs.readFileSync(new URL('src/pages/service/ServicePage.vue',root),'utf8').match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'')
function harness(){const storage=new Map(),requests=[],destroy=[];const perm={can:()=>true};const ctx={URLSearchParams,AbortController,setTimeout,clearTimeout,Date,Intl,localStorage:{getItem:k=>storage.get(k)||'',setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)},window:{location:{pathname:'/service'}},ref:value=>({value}),onMounted(){},onBeforeUnmount:fn=>destroy.push(fn),usePermissionStore:()=>perm,fetch:(url,options)=>new Promise((resolve,reject)=>requests.push({url,options,reject,reply:(data,code=0)=>resolve({status:200,json:async()=>({code,msg:code?'denied':'ok',data})})}))};vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }));vm.runInContext(apiSource,ctx);ctx.sut.setToken('A');vm.runInContext(`{${setup}\nglobalThis.page={load,view,error,loading,time,reasonText,quotaDetails};}`,ctx);return{...ctx.sut,page:ctx.page,requests,destroy,perm}}
test('tenant service GET has no shop selector or client tenant and retains raw ids',async()=>{const h=harness(),p=h.page.load();assert.equal(h.requests[0].url,'/admin/service/entitlements');assert.equal(h.requests[0].options.method,'GET');assert.equal(h.requests[0].options.body,undefined);h.requests[0].reply({serviceState:'ACTIVE',subscriptionNo:'999999999999999999',entitlementVersion:'9007199254740999'});await p;assert.equal(h.page.view.value.entitlementVersion,'9007199254740999')})
test('same-token new login clears prior contract and rejects the previous request',async()=>{const h=harness(),p=h.page.load();h.setToken('A');h.requests[0].reply({serviceState:'ACTIVE'});await p;assert.equal(h.page.view.value,null);assert.match(h.page.error.value,/身份已变化/)})
test('latest refresh wins; unmounted page cannot apply success',async()=>{const h=harness(),a=h.page.load(),b=h.page.load();h.requests[1].reply({serviceState:'UNCONFIGURED'});await b;h.requests[0].reply({serviceState:'ACTIVE'});await a;assert.equal(h.page.view.value.serviceState,'UNCONFIGURED');const c=h.page.load();h.destroy.forEach(fn=>fn());h.requests[2].reply({serviceState:'ACTIVE'});await c;assert.equal(h.page.view.value,null)})
test('legal unconfigured is distinct from revoked permission and server failure',async()=>{for(const code of [0,2003,5000]){const h=harness(),p=h.page.load();h.requests[0].reply({serviceState:'UNCONFIGURED'},code);await p;if(!code){assert.equal(h.page.error.value,'');assert.equal(h.page.view.value.serviceState,'UNCONFIGURED')}else{assert.equal(h.page.view.value,null);assert.ok(h.page.error.value)}}})
test('missing action permission issues no contract request',async()=>{const h=harness();h.perm.can=()=>false;await h.page.load();assert.equal(h.requests.length,0);assert.match(h.page.error.value,/无权/)})
test('table open service rejection retains table, people and sheet without false navigation',async()=>{
 const source=fs.readFileSync(new URL('src/pages/table/TablePage.vue',root),'utf8')
 const method=source.slice(source.indexOf('async function confirmOpen()'),source.indexOf('async function clearTable()'))
 // Include the actual idempotency helper introduced with TABLE-01; otherwise the API is never reached.
 const helper=source.slice(source.indexOf('const openIdemKey = ref('),source.indexOf('/* Sheet 关闭'))
 for(const code of [3011,3013,3019]){
  let calls=0
  const table={id:'T',status:'idle'},state={ref:value=>({value}),operationKey:()=> 'table-open-test',selected:{value:table},openPax:{value:6},openBusy:{value:false},openError:{value:''},openSheet:{value:true},active:()=>true,
   api:{table:{open:async body=>{calls++;assert.deepEqual(JSON.parse(JSON.stringify(body)),{id:'T',pax:6,idemKey:'table-open-test'});throw {code,message:'service denied'}}}},
   toast:{success:()=>assert.fail('false success')},router:{push:()=>assert.fail('false navigation')}}
  const ctx=vm.createContext(state)
  vm.runInContext(helper+'\n'+method+'\nglobalThis.run=confirmOpen;',ctx)
  await ctx.run()
  assert.equal(table.status,'idle');assert.equal(state.openPax.value,6);assert.equal(state.openSheet.value,true)
  assert.match(state.openError.value,/denied/);assert.equal(calls,1)
 }
})

test('network failure has actionable Chinese feedback and no false unconfigured state',async()=>{
 const h=harness(),p=h.page.load()
 assert.equal(h.requests.length,1,'network-failure case must reach the actual request')
 assert.equal(h.requests[0].url,'/admin/service/entitlements')
 assert.equal(h.requests[0].options.method,'GET')
 h.requests[0].reject(new TypeError('Failed to fetch'))
 await p
 assert.equal(h.requests.length,1,'failed read must not silently resend')
 assert.equal(h.page.loading.value,false)
 assert.equal(h.page.view.value,null,'failed read must not fabricate an UNCONFIGURED contract')
 assert.match(h.page.error.value,/(?:读取|加载|连接|网络).*(?:失败|异常)/,'feedback explains the failure in Chinese')
 assert.match(h.page.error.value,/(?:刷新|重试|重新读取)/,'feedback gives a recovery action')
 assert.doesNotMatch(h.page.error.value,/Failed to fetch|TypeError|UNCONFIGURED|未配置/)
})

test('quota null remains unknown and server over-limit is never recomputed',()=>{const h=harness();assert.match(h.page.quotaDetails({limit:3,used:8,overLimit:null,countingPolicy:null}),/超限量：未知/);assert.match(h.page.quotaDetails({limit:3,used:8,overLimit:2,countingPolicy:'OPENED_NOT_ARCHIVED'}),/超限量：2；计数口径：已开通且未归档门店/)})
