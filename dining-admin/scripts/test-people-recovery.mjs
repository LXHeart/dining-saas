import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
const path=new URL('../src/pages/table/TablePage.vue',import.meta.url),src=fs.readFileSync(path,'utf8')
const source=src.slice(src.indexOf('function paxStorageKey()'),src.indexOf('/* 目标选择模式'))+'\n'+src.slice(src.indexOf('function openPaxEdit()'),src.indexOf('/**\n * ★ R4：'))+'\nglobalThis.sut={openPaxEdit,confirmPax,recoverPax,keepPaxIntent,getIntent:()=>paxIntent};'
function harness(api,storage=new Map()) {
 const table={id:'T1',no:'A01',status:'dining',sessionNo:'S1',pax:2,peopleVersion:0},messages=[]
 const context={active:()=>true,api:{table:api},atob,ref:value=>({value}),getToken:()=>`x.${Buffer.from(JSON.stringify({mid:1,tt:'ADMIN',sub:2})).toString('base64')}.x`,sessionStorage:{getItem:k=>storage.get(k),setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)},selected:{value:table},tables:{value:[table]},paxValue:{value:3},paxSheetOpen:{value:true},paxSaving:{value:false},toast:{success:m=>messages.push(['success',m]),error:m=>messages.push(['error',m]),info:m=>messages.push(['info',m])}}
 vm.createContext(context);vm.runInContext(source,context,{filename:path.pathname});return {...context,...context.sut,table,messages,storage}
}
let passed=0
async function check(name,fn){await fn();passed++;console.log(`PASS ${name}`)}
await check('historical receipt reloads latest count instead of showing the original number',async()=>{
 const h=harness({updatePax:async()=>({sessionNo:'S1',peopleCount:3,peopleVersion:1,sessionActive:true}),list:async()=>[{id:'T1',sessionNo:'S1',pax:5,peopleVersion:2}]})
 await h.confirmPax();assert.equal(h.table.pax,5);assert.equal(h.table.peopleVersion,2);assert.equal(h.getIntent(),null)
})
await check('lost response survives component recreation and cannot silently use a new count',async()=>{
 let count=0;const api={updatePax:async()=>{count++;throw {code:-1}}};const h=harness(api)
 await h.confirmPax();const key=h.getIntent().requestId
 const restored=harness(api,h.storage);restored.openPaxEdit();assert.equal(restored.paxValue.value,3);restored.paxValue.value=4
 await restored.confirmPax();assert.equal(count,1);assert.equal(restored.getIntent().requestId,key)
})
await check('ended original session remains recoverable after a different table is selected',async()=>{
 let captured;const h=harness({updatePax:async p=>{captured=p;return {sessionNo:'S1',sessionActive:false}},list:async()=>[{id:'T1',sessionNo:'S2',status:'dining',pax:8,peopleVersion:0}]})
 h.keepPaxIntent({id:'T1',sessionNo:'S1',pax:3,expectedVersion:0,requestId:'original'})
 h.selected.value={id:'T2',sessionNo:'S9',status:'dining'};await h.recoverPax()
 assert.equal(captured.requestId,'original');assert.equal(h.tables.value[0].pax,8);assert.equal(h.getIntent(),null)
})
await check('failed current-state refresh retains original request without a success toast',async()=>{
 const h=harness({updatePax:async()=>({sessionNo:'S1',peopleCount:3,peopleVersion:1}),list:async()=>{throw {code:-1}}})
 await h.confirmPax();assert.ok(h.getIntent());assert.equal(h.table.pax,2);assert.equal(h.messages.filter(m=>m[0]==='success').length,0)
})
console.log(`${passed} admin people recovery regressions passed; actual Vue actions, not GUI evidence`)
