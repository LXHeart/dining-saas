import test from 'node:test'
import assert from 'node:assert/strict'
import vm from 'node:vm'
import * as Vue from 'vue'
import { createPinia, setActivePinia, defineStore } from 'pinia'
import * as mock from '../src/mock/index.js'
import { apiHarness, harness, strip, read, tick } from './qa-admin-r1-harness.mjs'
function requestHarness() {
  const timers = new Map(), cleared = []
  const h = apiHarness({ setTimeout: (fn, ms) => { const id = Symbol(); timers.set(id, {fn, ms}); return id }, clearTimeout: id => { cleared.push(id); timers.delete(id) } })
  vm.runInContext('globalThis.requestUnderTest=request;', h.ctx)
  return { ...h, timers, cleared, request: h.ctx.requestUnderTest }
}
test('OPT06 actual request defaults to bounded timeout and cleans it on success', async () => {
  const h = requestHarness(), p = h.api.account.roles()
  assert.equal([...h.timers.values()][0].ms, 15000); assert.ok(h.requests[0].options.signal)
  h.requests[0].reply([{id:'1',name:'角色'}]); assert.equal((await p)[0].id, '1'); assert.equal(h.timers.size, 0)
})
test('OPT06 explicit timeout override and explicit zero are preserved', async () => {
  const h = requestHarness(), p = h.request('/read', {timeoutMs:32})
  assert.equal([...h.timers.values()][0].ms,32); h.requests[0].reply({}); await p
  const q = h.request('/long', {timeoutMs:0}); assert.equal(h.timers.size,0); assert.equal(h.requests[1].options.signal,undefined); h.requests[1].reply({}); await q
})
test('OPT06 timeout POST stays unknown, returns Chinese guidance and never retries', async () => {
  const h = requestHarness(), p = h.request('/write', {method:'POST',body:{requestId:'original'}})
  const rejected = assert.rejects(p, e => e.transportReason === 'TIMEOUT' && e.resultUnknown && /超时.*查询原记录.*勿重复提交/.test(e.message))
  const request = h.requests[0]; request.options.signal.addEventListener('abort', () => request.reject(Object.assign(Error('aborted'),{name:'AbortError'})))
  ;[...h.timers.values()][0].fn(); await rejected; await tick(); assert.equal(h.requests.length,1); assert.equal(h.timers.size,0)
})
test('OPT06 network and externally aborted reads have understandable feedback', async () => {
  for (const [failure,kind,text] of [[TypeError('Failed to fetch'),'NETWORK',/网络连接异常/],[Object.assign(Error('abort'),{name:'AbortError'}),'ABORTED',/请求已中止/]]) {
    const h = requestHarness(), p=h.request('/read'); h.requests[0].reject(failure)
    await assert.rejects(p,e=>e.transportReason===kind && !e.resultUnknown && text.test(e.message)); assert.equal(h.timers.size,0)
  }
})
test('OPT06 abort while reading response body is not swallowed as malformed JSON', async () => {
  const h = requestHarness(); h.ctx.fetch = async () => ({status:200,json:async()=>{throw Object.assign(Error('body aborted'),{name:'AbortError'})}})
  await assert.rejects(h.request('/write',{method:'POST'}),e=>e.transportReason==='ABORTED' && e.resultUnknown); assert.equal(h.timers.size,0)
})
test('OPT06 identity change still takes precedence over stale transport failure', async () => {
  const h=requestHarness(),p=h.request('/read'); h.setToken('other'); h.requests[0].reject(TypeError('offline'))
  await assert.rejects(p,e=>e.code===4090); assert.equal(h.timers.size,0)
})
test('OPT06 nonempty Mock roles, member mapping and report filters use real consumer shapes', async () => {
  const h=harness({mock:{...mock,delay:async()=>{}},Intl})
  vm.runInContext(strip(read('src/api/index.js')).replace('VITE_USE_MOCK:"false"','VITE_USE_MOCK:"true"')+'\nglobalThis.mockApi=api;',h.ctx)
  const api=h.ctx.mockApi
  const pinia=createPinia(); setActivePinia(pinia)
  Object.assign(h.ctx,{defineStore})
  vm.runInContext(strip(read('src/stores/shopContext.js'))+'\nglobalThis.mockShops=useShopContextStore();',h.ctx)
  await tick(); await Vue.nextTick()
  assert.equal(h.ctx.mockShops.optionsState,'READY')
  assert.equal(h.ctx.mockShops.choose({mode:'SHOP',shopId:mock.shop.id}),true)
  assert.ok((await api.account.roles()).some(role=>role.roleCode==='cashier' && role.id && role.name))
  const members=await api.account.memberList('',{page:1,pageSize:2})
  assert.equal(members.total,3); assert.equal(members.records.length,2); assert.equal(members.records[0].stored,'¥50.00'); assert.equal(members.records[1].point,0)
  const found=await api.account.memberList('小林'); assert.equal(found.records[0].id,'1001'); assert.equal(found.total,1)
  const restricted=await api.account.memberList('',{page:2,pageSize:2}); assert.equal(restricted.records[0].stored,'权限受限')
  assert.equal((await api.account.memberList('no-match')).total,0)
  const day=new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai'}).format(new Date())
  const report=await api.report.member({dateStart:day,dateEnd:day,orderBy:'orderCount',page:1,pageSize:1})
  assert.equal(report.total,2); assert.equal(report.records[0].memberId,'1002'); assert.equal(report.records[0].totalPayAmount,6000)
  assert.equal((await api.report.member({dateStart:'2000-01-01',dateEnd:'2000-01-02'})).total,0)
  const again=await api.account.memberList('小林'); again.records[0].nickname='changed'; assert.equal((await api.account.memberList('小林')).records[0].nickname,'演示会员小林')
})
