import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'

const source = fs.readFileSync(new URL('../src/api/index.js', import.meta.url), 'utf8').replace(/^import .*$/gm, '')
  .replaceAll('import.meta.env', '({ VITE_USE_MOCK: "false", VITE_API_BASE: "" })').replace(/\bexport (?=(const|function|class)\b)/g, '')
  .replace(/^export default api\s*$/gm, '') + '\nglobalThis.sut = { api, setToken };'
const setup = fs.readFileSync(new URL('../src/pages/pay/PayConfigPage.vue', import.meta.url), 'utf8').match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
function harness() {
  const requests = [], storage = new Map(), recovery = new Map(), success = []
  const perm = { user: { id: '11', merchantId: '22' }, can: () => true }
  let key = 0
  const store = map => ({ getItem: k => map.get(k) ?? null, setItem: (k,v) => map.set(k,v), removeItem: k => map.delete(k) })
  const ctx = { URLSearchParams, AbortController, Date, console, setTimeout: () => 1, clearTimeout() {},
    localStorage: store(storage), sessionStorage: store(recovery), operationKey: prefix => `${prefix}-${++key}`,
    window: { location: { pathname: '/pay-config', href: '' } },
    fetch: (url, options) => new Promise((resolve,reject) => requests.push({ url, options, reject,
      reply: data => resolve({ status: 200, json: async () => ({ code: 0, data }) }),
      refuse: code => resolve({ status: code === 2003 ? 403 : 200, json: async () => ({ code, msg: `error ${code}` }) }),
    })),
    ref: value => ({ value }), computed: fn => ({ get value() { return fn() } }), onMounted() {}, onBeforeUnmount() {}, watch() {},
    usePermissionStore: () => perm, useUiStore: () => ({ form: 'desktop' }), useToastStore: () => ({ success: text => success.push(text) }),
  }
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport }));vm.runInContext(source,ctx)
  vm.runInContext(`{ ${setup}\nglobalThis.page={load,submit,doSave,verify,query,resume,form,config,operation,pending,allowed,error,notice,loading,saving,resumePassword,confirmOpen}; }`,ctx)
  ctx.sut.setToken('A');return { ...ctx.sut, page: ctx.page, requests, recovery, success, perm }
}
const active = (v=1,operation=null) => ({ mchIdMasked: '19******00',appid:'wxApp',certSerialNo:'SERIAL',apiV3KeySet:true,privateKeySet:true,status:1,version:v,activeVersion:v,validationSource:'STUB',operation })
const op = (state,extras={}) => ({ requestId:'pay-1',operation:'SAVE',state,expectedVersion:1,targetVersion:2,attempt:1,canResume:state==='UNKNOWN',...extras })
const fill = h => Object.assign(h.page.form.value,{mchId:'1900008100',appid:'wxApp',apiV3Key:'0123456789abcdef0123456789abcdef',certSerial:'SERIAL',privateKeyPem:'private-pem-input',confirmPassword:'password-input'})
async function loaded(){const h=harness(),p=h.page.load();h.requests[0].reply(active());await p;return h}
let count=0;const pass=name=>{count++;console.log(`PASS ${name}`)}
{
 const h=await loaded();assert.equal(h.page.config.value.mchIdMasked,'19******00');assert.equal(h.page.form.value.mchId,'');assert.equal(h.page.form.value.apiV3Key,'');assert.equal(h.page.form.value.privateKeyPem,'');pass('configured flags and masks never become editable secrets')
}
{
 const h=await loaded();fill(h);const p=h.page.doSave();const req=h.requests.at(-1),body=JSON.parse(req.options.body)
 assert.equal(req.options.method,'PUT');assert.equal(body.requestId,'pay-1');assert.equal(body.expectedVersion,1);assert.equal(body.certSerialNo,'SERIAL');assert.equal(body.mchId,'1900008100')
 assert.equal(h.page.form.value.apiV3Key,'');assert.equal(h.page.form.value.privateKeyPem,'');assert.equal(h.page.form.value.confirmPassword,'')
 const stored=[...h.recovery.values()].join('');for(const secret of ['private-pem-input','password-input','0123456789abcdef0123456789abcdef','1900008100'])assert(!stored.includes(secret))
 req.reply({...active(1,op('FAILED')),version:2});await p;assert.equal(h.success.length,0);assert.equal(h.page.operation.value.state,'FAILED');assert.equal(h.page.pending.value,null);assert.equal(h.page.config.value.activeVersion,1);pass('real save body, secret clearing, safe recovery metadata and failed state')
}
{
 const h=await loaded();fill(h);const p=h.page.doSave();h.requests.at(-1).reply(active(2,op('SUCCEEDED')));await p;assert.equal(h.success.length,1);assert.equal(h.recovery.size,0);pass('only confirmed successful receipt produces success feedback')
}
{
 const h=await loaded();fill(h);const p=h.page.doSave();h.requests.at(-1).reject(new Error('network timeout'));await p;assert.equal(h.page.operation.value.state,'UNKNOWN');assert.equal(h.page.operation.value.canResume,false)
 const q=h.page.query();const req=h.requests.at(-1);assert(req.url.endsWith('/requests/pay-1?operation=SAVE'));assert.equal(req.options.method,'GET');req.reply(active(2,op('SUCCEEDED')));await q;assert.equal(h.page.pending.value,null);assert.equal(h.requests.filter(r=>r.options.method==='PUT').length,1);pass('lost response queries original request without saving again')
}
{
 const h=await loaded();fill(h);const p=h.page.doSave();h.requests.at(-1).reply({...active(1,op('UNKNOWN')),version:2});await p
 const before=h.requests.length;await h.page.doSave();assert.equal(h.requests.length,before)
 h.page.resumePassword.value='password-again';const resumed=h.page.resume();const req=h.requests.at(-1);assert(req.url.endsWith('/requests/pay-1/resume'));const body=JSON.parse(req.options.body)
 assert.deepEqual(body,{operation:'SAVE',confirmPassword:'password-again'});assert.equal(h.page.resumePassword.value,'');req.reply(active(2,op('SUCCEEDED',{attempt:2})));await resumed;pass('unknown operation blocks new save and resumes the same server candidate')
}
{
 const h=await loaded();fill(h);const p=h.page.doSave();h.setToken('B');h.perm.user={id:'33',merchantId:'22'};h.requests.at(-1).reply(active(2,op('SUCCEEDED')));await p;assert.equal(h.page.config.value.activeVersion,1);assert.equal(h.success.length,0);pass('old identity result cannot apply or toast after account change')
}
{
 const h=await loaded();fill(h);const p=h.page.doSave();h.requests.at(-1).refuse(2003);await p;assert.equal(h.page.allowed.value,false);assert.equal(h.page.config.value,null);assert.equal(h.page.form.value.privateKeyPem,'');assert.equal(h.success.length,0);pass('authorization loss clears sensitive UI and disables mutations')
}
{
 const h=await loaded();const p=h.page.verify();const req=h.requests.at(-1);assert(req.url.endsWith('/config/verify'));assert.deepEqual(JSON.parse(req.options.body),{requestId:'pay-1',expectedVersion:1});req.reply(active(2,op('SUCCEEDED',{operation:'VERIFY'})));await p;pass('verify button calls actual versioned verification endpoint')
}
{
 const h=harness();h.recovery.set('dining_pay_request:22:11',JSON.stringify({requestId:'prior',operation:'SAVE',expectedVersion:0}));const p=h.page.load();h.requests[0].reply(active(1));
 for(let i=0;i<10&&h.requests.length<2;i++)await Promise.resolve();assert(h.requests[1].url.includes('/requests/prior?operation=SAVE'));h.requests[1].reply(active(1,op('SUCCEEDED',{requestId:'prior'})));await p;assert.equal(h.page.pending.value,null);assert.equal(h.recovery.size,0);pass('page reload restores nonsecret request identity and queries its durable receipt')
}
{
 const h=await loaded();fill(h);const p=h.page.doSave();h.requests.at(-1).refuse(3014);
 for(let i=0;i<20&&h.requests.length<3;i++)await Promise.resolve();assert.equal(h.requests.at(-1).options.method,'GET');h.requests.at(-1).reply(active(4));await p
 assert.equal(h.page.config.value.version,4);assert.equal(h.requests.filter(r=>r.options.method==='PUT').length,1);assert.equal(h.page.form.value.apiV3Key,'');pass('version conflict reloads state but never automatically resubmits')
}
console.log(`${count} payment action regressions passed`)
