// Independent QA: real source/scripts, controlled transport and lifecycle boundaries.
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { collectPages, readPage } from '../src/utils/pagination.js'
import { refundState, storedRefundState, storedRefundSegmentText } from '../src/utils/refundState.js'
import { createDishSaleOperation } from '../src/utils/dishSaleOperation.js'
import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
export const read = file => fs.readFileSync(new URL('../' + file, import.meta.url), 'utf8')
export const strip = code => code.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '')
  .replaceAll('import.meta.env', '({VITE_USE_MOCK:"false",VITE_API_BASE:""})')
  .replace(/\bexport (?=(?:const|function|class|async function)\b)/g, '').replace(/^export default .*$/gm, '')
export const plain = value => JSON.parse(JSON.stringify(value))
export const tick = async () => { for (let n = 0; n < 40; n++) await Promise.resolve() }
export const page = (records, total, number = 1, size = 100) => ({ records, total, page: number, pageSize: size })
export function storage() { const data = new Map(); return { data, getItem: k => data.get(k) ?? null, setItem: (k,v) => data.set(k,v), removeItem: k => data.delete(k) } }
export function harness(extra = {}) {
  const mounted = [], unmounted = [], requests = []
  const ctx = vm.createContext({ ...Vue, readPage, collectPages, refundState, storedRefundState, storedRefundSegmentText, createDishSaleOperation, createCouponApi, createCouponTransport,
    URLSearchParams, AbortController, setTimeout, clearTimeout, Date, console,
    onMounted: fn => mounted.push(fn), onBeforeUnmount: fn => unmounted.push(fn),
    localStorage: storage(), sessionStorage: storage(), window: { location: { pathname: '/dish', href: '' } },
    fetch: (url, options) => new Promise((resolve, reject) => requests.push({url, options, reject,
      reply: data => resolve({status:200,ok:true,json:async()=>({code:0,data})})})), ...extra })
  vm.runInContext(strip(read('src/composables/useCandidateLoad.js')) + '\nglobalThis.makeCandidateLoad=useCandidateLoad;', ctx)
  return { ctx, mounted, unmounted, requests, load(file, names) {
    const code = read(file).match(/<script setup>([\s\S]*?)<\/script>/)[1]
    vm.runInContext(`(() => {${strip(code)}\nglobalThis.pageUnderTest={${names}}})()`, ctx)
    return ctx.pageUnderTest
  } }
}
export function apiHarness(extra = {}) {
  const h = harness(extra)
  vm.runInContext(strip(read('src/api/index.js')) + '\nglobalThis.apiUnderTest={api,setToken,configureShopContext};', h.ctx)
  h.ctx.apiUnderTest.setToken('qa-token')
  h.ctx.apiUnderTest.configureShopContext({tenantId:'qa-tenant',actorId:'qa-actor',shopId:'qa-shop',mode:'SHOP',optionsState:'READY'})
  return {...h,...h.ctx.apiUnderTest}
}
