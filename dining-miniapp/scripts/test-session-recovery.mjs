import { entryFixture } from './support/unified-entry.mjs'
import fs from 'node:fs'
import vm from 'node:vm'
import {shopSales,shopSalesMessage,shopSalesRefreshDelay} from '../src/common/shop-sales.mjs'
import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'

// Execute real Pinia actions. Only API transport, Pinia wiring and uni storage are replaced.
const path = new URL('../src/store/shop.js', import.meta.url)
const source = fs.readFileSync(path, 'utf8').replace(/^import .*$/gm, '').replace('export const useShopStore', 'const useShopStore') + '\nglobalThis.factory = useShopStore;'
function harness(api = {}, storage = new Map()) {
  const context = { ...entryFixture(), DEFAULT_SHOP_ID: '1001', shopSales,shopSalesMessage,shopSalesRefreshDelay,setTimeout:()=>null,clearTimeout(){},onMiniIdentityChange:()=>()=>{},captureMiniIdentity:()=>({epoch:1}),isCurrentMiniIdentity:()=>true,api, useCartStore: () => ({ clear() {} }), uni: {
    getStorageSync: k => storage.get(k), setStorageSync: (k,v) => storage.set(k, structuredClone(v)), removeStorageSync: k => storage.delete(k),
  }, defineStore: (_, spec) => () => { const store = spec.state(); for (const [name, fn] of Object.entries(spec.actions)) if (typeof fn === 'function') store[name] = fn.bind(store); return store } }
  vm.createContext(context); vm.runInContext(source, context, { filename: fileURLToPath(path) })
  const store = context.factory(); if (!store.sessionNo) Object.assign(store, { sessionNo: 'S1', shopId: 'A', tableNo: 'T1', peopleCount: 2, peopleVersion: 0 })
  return { store, storage, context }
}
let passed=0
async function check(name, fn) { await fn(); passed++; console.log(`PASS ${name}`) }
await check('timeout survives reload; changed input does not create a new intent', async () => {
  let calls=0, key
  const api={ updateSessionPeople: async (_,n,v,id)=>{calls++;key=id;throw {code:-1}}, getPeopleRequest: async()=>{throw {code:3000}}, getSession: async()=>({status:1,peopleCount:2,peopleVersion:0}) }
  const {store,storage}=harness(api); await assert.rejects(store.savePeople(3)); assert.equal(store.peopleSynced,false)
  const restored=harness(api,storage).store; assert.equal(restored.peopleIntent.requestId,key)
  await restored.refreshSession(); assert.equal(restored.peopleSynced,false)
  await assert.rejects(restored.savePeople(4)); assert.equal(calls,1)
})
await check('lost response receipt resolves but latest server count wins', async () => {
  const api={ updateSessionPeople: async()=>{throw {code:-1}}, getPeopleRequest: async()=>({peopleCount:3,peopleVersion:1}), getSession: async()=>({status:1,peopleCount:5,peopleVersion:2}) }
  const {store}=harness(api); await assert.rejects(store.savePeople(3)); await store.refreshSession()
  assert.equal(store.peopleCount,5); assert.equal(store.peopleVersion,2); assert.equal(store.peopleIntent,null); assert.equal(store.peopleSynced,true)
})
await check('replayed historical success does not become the current count', async () => {
  const {store}=harness({ updateSessionPeople:async()=>({peopleCount:3,peopleVersion:1,sessionActive:true}), getSession:async()=>({status:1,peopleCount:5,peopleVersion:2}) })
  assert.equal(await store.savePeople(3),'ok'); assert.equal(store.peopleCount,5); assert.equal(store.peopleVersion,2)
})
await check('version conflict refreshes current value and requires a new confirmation', async () => {
  let calls=0
  const {store}=harness({updateSessionPeople:async()=>{calls++;throw {code:3014}},getSession:async()=>({status:1,peopleCount:7,peopleVersion:3})})
  await assert.rejects(store.savePeople(3),e=>e.code===3014); assert.equal(calls,1); assert.equal(store.peopleCount,7); assert.equal(store.peopleIntent,null)
})
await check('closed session never rebinds or creates a new dining session', async () => {
  let binds=0
  const {store}=harness({updateSessionPeople:async()=>{throw {code:3015}},bindTable:async()=>{binds++}})
  await assert.rejects(store.savePeople(3)); assert.equal(store.sessionNo,''); assert.equal(binds,0)
})
await check('late save cannot overwrite a newly scanned session', async () => {
  let done
  const {store}=harness({updateSessionPeople:()=>new Promise(r=>{done=r})})
  const pending=store.savePeople(3); Object.assign(store,{sessionNo:'S2',peopleCount:8,peopleVersion:4,peopleIntent:null})
  done({peopleCount:3,peopleVersion:1}); assert.equal(await pending,'stale'); assert.equal(store.peopleCount,8)
})
await check('new session with unset count discards old unresolved state', async () => {
  const {store}=harness({bindTable:async()=>({sessionNo:'S2',shopId:'A',tableNo:'T2',peopleCount:null,peopleVersion:0})})
  Object.assign(store,{peopleSynced:false,peopleIntent:{requestId:'old'},peopleCount:9})
  await store.bindTable('qr2'); assert.equal(store.peopleCount,null); assert.equal(store.peopleIntent,null); assert.equal(store.peopleSynced,true)
})
await check('fractional and out of range counts never reach the backend', async () => {
  let calls=0;const {store}=harness({updateSessionPeople:async()=>{calls++}})
  for(const value of [0,100,2.5,'bad']) await assert.rejects(store.savePeople(value))
  assert.equal(calls,0)
})
console.log(`${passed} session recovery regressions passed; developer action-level tests, not GUI evidence`)

await check('commercial service refusals preserve the original people request', async () => {
 for(const code of [3011,3013,3019]){const {store}=harness({updateSessionPeople:async()=>{throw {code}}});await assert.rejects(store.savePeople(3));assert.equal(store.peopleIntent.peopleCount,3);assert.equal(store.peopleSynced,false)}
})
await check('identity change after receipt await prevents next session read and mutation',async()=>{
 let resolveReceipt,current=true,reads=0
 const h=harness({getPeopleRequest:()=>new Promise(r=>resolveReceipt=r),getSession:async()=>{reads++;return{status:1,peopleCount:9}}})
 h.context.isCurrentMiniIdentity=()=>current
 h.store.peopleIntent={requestId:'original',peopleCount:3}
 const p=h.store.refreshSession();current=false;resolveReceipt({peopleCount:3});await p
 assert.equal(reads,0);assert.equal(h.store.peopleIntent.requestId,'original');assert.equal(h.store.peopleCount,2)
})
console.log(`${passed} session recovery regressions passed`)
