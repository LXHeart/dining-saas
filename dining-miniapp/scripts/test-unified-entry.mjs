import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as entry from '../src/common/shop-entry.mjs'
const { parseEntry, selectEntry, currentEntry, entrySnapshot, isCurrentEntry } = entry
let passed=0
async function test(name,fn){await fn();passed++;console.log(`PASS ${name}`)}
await test('missing launch context does not select a shop',()=>{selectEntry('');assert.equal(currentEntry(),'');assert.equal(parseEntry({shopId:'1001',merchantId:'2'}),'')})
await test('only documented entry parameters are interpreted',()=>{
 assert.equal(parseEntry({scene:'aaaaaaaaaaaaaaaa'}),'aaaaaaaaaaaaaaaa')
 assert.equal(parseEntry({path:'pages/home/index?entryToken=s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}),'s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa')
 assert.equal(parseEntry({scene:'merchantId=2'}),'')
 assert.equal(parseEntry({scene:'%ZZ'}),'')
 assert.equal(parseEntry({path:'?qrToken=aaaaaaaaaaaaaaaa&entryToken=s_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbb'}),'')
})
await test('switch and reentry invalidate late observations even for same token',()=>{selectEntry('aaaaaaaaaaaaaaaa');const old=entrySnapshot();selectEntry('bbbbbbbbbbbbbbbb');assert.equal(isCurrentEntry(old),false);selectEntry(old.token);assert.equal(isCurrentEntry(old),false)})
function harness(){
 const storage=new Map(),requests=[],logins=[]
 const c={...entry,BASE_URL:'http://fixture',APP_ID:'wx0123456789abcdef',TIMEOUT:1000,uni:{getStorageSync:k=>storage.get(k),setStorageSync:(k,v)=>storage.set(k,v),removeStorageSync:k=>storage.delete(k),login:args=>logins.push(args),request:args=>requests.push(args),showToast:()=>{}}}
 vm.createContext(c)
 const code=fs.readFileSync(new URL('../src/api/http.js',import.meta.url),'utf8').replace(/^import .*$/gm,'').replace(/export /g,'')
 vm.runInContext(code,c)
 return {c,requests,logins,storage}
}
await test('silent login cannot use an old token without a current entry',async()=>{
 selectEntry('');const {c,logins}=harness();await assert.rejects(c.rawLogin(),e=>e.code===2001);assert.equal(logins.length,0)
})
await test('late login response from shop A cannot overwrite B identity',async()=>{
 selectEntry('aaaaaaaaaaaaaaaa');const {c,requests,logins}=harness();const pending=c.rawLogin();logins[0].success({code:'code-a'});assert.equal(requests[0].data.entryToken,'aaaaaaaaaaaaaaaa')
 selectEntry('bbbbbbbbbbbbbbbb');c.setToken('identity-b');requests[0].success({data:{code:0,data:{token:'identity-a'}}})
 await assert.rejects(pending,e=>e.code===4090);assert.equal(c.getToken(),'identity-b')
})
await test('entry changed before wx.login callback makes no stale request',async()=>{
 selectEntry('aaaaaaaaaaaaaaaa');const {c,requests,logins}=harness();const pending=c.rawLogin();selectEntry('bbbbbbbbbbbbbbbb');logins[0].success({code:'old'});await assert.rejects(pending,e=>e.code===4090);assert.equal(requests.length,0)
})

await test('recent and desktop reentry clear the previous shop; return keeps the visit',()=>{
 const source=fs.readFileSync(new URL('../src/App.vue',import.meta.url),'utf8').match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','globalThis.app =')
 const nav=[],tokens=[],shops=[],ctx={...entry,setToken:v=>tokens.push(v),useShopStore:()=>({showApp(){},switchShop:v=>shops.push(v)}),uni:{reLaunch:v=>nav.push(v.url)}}
 vm.createContext(ctx);vm.runInContext(source,ctx)
 selectEntry('s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa');ctx.app.onShow({scene:1038,query:{}});assert.equal(nav.length,0);assert.ok(currentEntry())
 ctx.app.onShow({scene:1089,query:{entryToken:currentEntry()}});assert.equal(currentEntry(),'');assert.equal(nav.at(-1),'/pages/home/index');assert.equal(tokens.at(-1),'');assert.equal(shops.at(-1),'')
})
await test('shop sharing includes its entry while table entry is never shared',()=>{
 selectEntry('s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa');assert.equal(entry.shareEntryPath(),'/pages/home/index?entryToken=s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa')
 selectEntry('aaaaaaaaaaaaaaaa');assert.equal(entry.shareEntryPath(),'/pages/home/index')
})

console.log(`${passed} unified entry regressions passed`)
