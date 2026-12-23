import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
// Exercise the public API adapters from production source, with controlled IO/timers.
const apiPath = new URL('../src/api/index.js', import.meta.url)
const source = fs.readFileSync(apiPath, 'utf8').replace(/^import .*$/gm, '')
  .replaceAll('import.meta.env', '({ VITE_USE_MOCK: "false", VITE_API_BASE: "" })')
  .replace(/\bexport (?=(const|function|class)\b)/g, '').replace(/^export default api\s*$/gm, '')
  + '\nglobalThis.sut = { api, setToken, resetShopCache };'
function harness() {
  const storage = new Map(), requests = [], timers = []
  const context = { URLSearchParams, AbortController,
    setTimeout: callback => { timers.push(callback); return timers.length - 1 }, clearTimeout() {},
    localStorage: { getItem: k => storage.get(k), setItem: (k,v) => storage.set(k,v), removeItem: k => storage.delete(k) },
    window: { location: { pathname: '/table', href: '' } },
    fetch: (url, options) => new Promise((resolve,reject) => requests.push({ url, options, reject,
      resolve: amount => resolve({ status: 200, json: async () => ({ code: 0,
        data: { payableAmount: amount, lines: [{ itemId:1, dishName: `bill-${amount}`, unitPrice:amount, qty:1 }] } }) }) })),
  }
  vm.createContext(Object.assign(context, { createCouponApi, createCouponTransport }));vm.runInContext(source,context)
  return { ...context.sut, requests, timers }
}
let count = 0
for (const change of ['different-account', 'same-token-new-login', 'scope-reset']) {
  const h=harness();h.setToken('A')
  const first=h.api.order.bill(1);h.requests[0].resolve(100);assert.equal((await first).payable,1)
  assert.equal((await h.api.order.lines(1))[0].name,'bill-100');assert.equal(h.requests.length,1)
  if(change==='scope-reset')h.resetShopCache();else h.setToken(change==='different-account'?'B':'A')
  const next=h.api.order.bill(1);assert.equal(h.requests.length,2)
  h.requests[1].resolve(200);assert.equal((await next).payable,2)
  // An already queued timer from A must not delete B's entry.
  h.timers[0]();assert.equal((await h.api.order.bill(1)).payable,2);assert.equal(h.requests.length,2)
  console.log(`PASS cached bill isolation + stale timer: ${change}`);count++
}
for(const outcome of ['success','failure']) {
  const h=harness();h.setToken('A');const old=h.api.order.bill(1)
  const rejection=assert.rejects(old)
  h.setToken('B');const fresh=h.api.order.bill(1);h.requests[1].resolve(200);await fresh
  if(outcome==='success')h.requests[0].resolve(100);else h.requests[0].reject(new Error('offline'))
  await rejection;h.timers[0]();assert.equal((await h.api.order.bill(1)).payable,2);assert.equal(h.requests.length,2)
  console.log(`PASS late old ${outcome} cannot replace or clear new bill`);count++
}
{
  const h=harness();h.setToken('A');const first=h.api.order.bill(1);h.requests[0].resolve(100);await first
  const hit=h.api.order.bill(1);h.setToken('B');await assert.rejects(hit, e=>e.code===4090)
  console.log('PASS resolved cache hit is fenced before consumer');count++
}
{
  const h=harness();h.setToken('A');const first=h.api.order.bill(1);h.requests[0].resolve(100);await first
  const fresh=h.api.order.bill(1,true);h.requests[1].resolve(300);await fresh
  h.timers[0]();assert.equal((await h.api.order.bill(1)).payable,3);assert.equal(h.requests.length,2)
  console.log('PASS same-session forced refresh owns its timer');count++
}
console.log(`${count} bill session regressions passed`)
