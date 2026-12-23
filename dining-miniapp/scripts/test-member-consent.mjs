import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
const path=new URL('../src/pages/member/index.vue',import.meta.url)
const source=fs.readFileSync(path,'utf8').match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','globalThis.component =')
function harness(api={}) {
  const storage=new Map(),messages=[],calls=[]
  const store={identity:{customerId:'A',identityType:'GUEST',membershipAvailable:true,consentVersion:'v1',consentText:'Fixture only',consentHash:'hash1'},isGuest:true,load:async()=>{calls.push('load')}}
  const context={api,AssetResource:{},FEATURES:{order:true},fmtFen:v=>v,openPrivacyContract(){},mapStores:()=>({}),useMemberStore(){},uni:{getStorageSync:k=>storage.get(k),setStorageSync:(k,v)=>storage.set(k,v),removeStorageSync:k=>storage.delete(k),showToast:v=>messages.push(v.title)}}
  vm.createContext(context);vm.runInContext(source,context,{filename:fileURLToPath(path)})
  const component=context.component,page={...component.data(),memberStore:store}
  for(const [key,fn] of Object.entries(component.methods))page[key]=fn.bind(page)
  for(const [key,fn] of Object.entries(component.computed))Object.defineProperty(page,key,{get:fn.bind(page)})
  return {page,store,storage,messages,calls}
}
let passed=0
async function check(name,fn){await fn();passed++;console.log(`PASS ${name}`)}
await check('no accepted consent or disabled policy cannot call join',async()=>{
 let calls=0;const {page,store}=harness({joinMember:async()=>{calls++}})
 await page.onPhone({detail:{code:'code'}});assert.equal(calls,0)
 page.onConsent({detail:{value:['agree']}});store.identity.membershipAvailable=false
 await page.onPhone({detail:{code:'code'}});assert.equal(calls,0)
})
await check('same version changed text invalidates prior acceptance',async()=>{
 const {page,store}=harness();page.onConsent({detail:{value:['agree']}});assert.equal(page.phoneAuthReady,true)
 store.identity.consentHash='different';assert.equal(page.phoneAuthReady,false)
})
await check('declined phone authorization creates no receipt',async()=>{
 const {page,storage}=harness();page.onConsent({detail:{value:['agree']}});await page.onPhone({detail:{}})
 assert.equal(page.joinPending,null);assert.equal(storage.size,0)
})
await check('explicit acceptance forwards version and hash and clears successful receipt',async()=>{
 let args;const {page,storage,calls}=harness({joinMember:async(...values)=>{args=values;return {identityType:'MEMBER'}}})
 page.onConsent({detail:{value:['agree']}});await page.onPhone({detail:{code:'code'}})
 assert.equal(args[0],'code');assert.equal(args[1],'v1');assert.equal(args[2],'hash1');assert.ok(args[3].startsWith('join_'))
 assert.equal(storage.size,0);assert.equal(calls.length,1)
})
await check('lost join response persists receipt ID only; recovery never resends phone code',async()=>{
 let joins=0,queries=0;const {page,storage}=harness({joinMember:async()=>{joins++;throw {code:-1}},getJoinRequest:async()=>{queries++;return {status:'SUCCEEDED'}}})
 page.onConsent({detail:{value:['agree']}});await page.onPhone({detail:{code:'one-use-secret'}})
 assert.ok(page.joinPending.requestId);assert.ok(!JSON.stringify([...storage.values()]).includes('one-use-secret'))
 await page.checkJoin();assert.equal(joins,1);assert.equal(queries,1);assert.equal(page.joinPending,null)
})
await check('VERIFIED resumes the stored material once without phone authorization',async()=>{
 let resumes=0;const {page}=harness({getJoinRequest:async()=>({status:'VERIFIED'}),resumeJoin:async()=>{resumes++}})
 page.keepJoin({requestId:'r',createdAt:Date.now()});await page.checkJoin();assert.equal(resumes,1);assert.equal(page.joinPending,null)
})
await check('UNKNOWN requires fresh explicit consent and authorization',async()=>{
 const {page}=harness({getJoinRequest:async()=>({status:'UNKNOWN'})});page.onConsent({detail:{value:['agree']}})
 page.keepJoin({requestId:'r',createdAt:Date.now()});await page.checkJoin();assert.equal(page.phoneAuthReady,false);assert.equal(page.joinPending,null)
})
await check('decline and unavailable phone capability have distinct fallback messages',async()=>{
 const {page,storage,messages}=harness();page.onConsent({detail:{value:['agree']}})
 await page.onPhone({detail:{errMsg:'getPhoneNumber:fail user deny'}})
 assert.match(messages.at(-1),/已取消授权/)
 await page.onPhone({detail:{errMsg:'getPhoneNumber:fail no permission'}})
 assert.match(messages.at(-1),/暂不可用/);assert.equal(storage.size,0)
})
console.log(`${passed} membership consent regressions passed; actual Vue handlers, not native phone authorization`)
