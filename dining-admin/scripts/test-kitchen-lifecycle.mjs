import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { ref, computed } from 'vue'
import { createKitchenQueue, kitchenCommand } from '../src/utils/kitchenQueue.js'
let passed=0,failed=0
const tick=async()=>{for(let i=0;i<30;i++)await Promise.resolve()}
async function test(name,run){try{await run();passed++;console.log('PASS '+name)}catch(e){failed++;console.error('FAIL '+name+'\n'+e.stack)}}
const context={tenantId:'1',actorId:'2',shopId:'3'}
await test('stop while lease renewal waits prevents original POST after leaving same shop',async()=>{
 let claim=0,releaseClaim,sent=0;const row={...kitchenCommand(context,{id:'4',shopId:'3'},'ACCEPT_TICKET',null,()=> 'lease-race'),state:'QUEUED',attempts:0,seq:1}
 const storage={list:async()=>[row],claim:async()=>{if(++claim===2)return new Promise(done=>releaseClaim=done);return true},update:async()=>{},release:async()=>{}}
 const q=createKitchenQueue({context,storage,active:()=>true,connected:()=>true,api:{snapshot:async()=>({ticket:{id:'4',shopId:'3',status:0},items:[]}),execute:async()=>{sent++}}})
 const drain=q.drain();await tick();assert.equal(typeof releaseClaim,'function');q.stop();releaseClaim(true);await drain;assert.equal(sent,0)
})
function boardHarness(saved=null){
 let active=true,readCurrent,readChanged,compCalls=0
 const api={kitchen:{orders:()=>new Promise(done=>readCurrent=done),compensate:()=>{compCalls++;return new Promise(done=>readChanged=done)}}}
 const sandbox={ref,computed,api,API_BASE:'',URL,URLSearchParams,crypto:{randomUUID:()=> 'uuid'},window:{location:{origin:'http://local'}},requireShopContext:()=>context,isCurrentContext:()=>active,kitchenScope:()=> '1:2:3',kitchenCard:(ticket,items)=>({...ticket,serverStatus:ticket.status,items}),createKitchenStorage:()=>({board:async()=>saved,saveBoard:async()=>{}}),createKitchenQueue:()=>({load:async()=>[],drain:async()=>{},stop(){}}),createKitchenConnection:()=>({start(){},isOpen:()=>false,stop(){}}),setInterval:()=>1,clearInterval(){}}
 vm.createContext(sandbox)
 const source=fs.readFileSync(new URL('../src/composables/useKitchenBoard.js',import.meta.url),'utf8').replace(/^import.*$/gm,'').replace('export function','function')
 vm.runInContext(source+'\nglobalThis.board=useKitchenBoard({active:()=>true,onNotice(){},onRevoked(){}})',sandbox)
 return {board:sandbox.board,get compCalls(){return compCalls},current:rows=>readCurrent(rows),changed:rows=>readChanged(rows),stop:()=>{active=false}}
}
await test('K06 is read after K01 and newer terminal cannot be overwritten by old active row',async()=>{
 const h=boardHarness(),p=h.board.initialize();await tick();const startedEarly=h.compCalls>0
 h.current([{id:'4',status:'cooking',serverStatus:1,items:[]}]);await tick();h.changed([{id:'4',status:'canceled',serverStatus:3,items:[]}]);await p
 assert.equal(h.board.orders.value[0].status,'canceled');assert.equal(startedEarly,false)
})
await test('later compensation can restore a ticket after refund cancellation is reversed',async()=>{
 const h=boardHarness({orders:[{id:'4',status:'canceled',serverStatus:3,items:[]}],fetchedAt:1}),p=h.board.initialize();await tick();assert.equal(h.board.orders.value[0].status,'canceled');h.current([]);await tick();h.changed([{id:'4',status:'cooking',serverStatus:1,items:[]}]);await p;assert.equal(h.board.orders.value[0].status,'cooking')
})
await test('global queue retry rejection after leaving does not toast into replacement page',async()=>{
 const source=fs.readFileSync(new URL('../src/pages/kitchen/KitchenPage.vue',import.meta.url),'utf8')
 const expression=source.match(/@click="([^"]+)">核对并重试/)[1]
 let alive=true,reject,toasts=0
 const sandbox={board:{retry:()=>new Promise((_,bad)=>reject=bad)},command:{commandId:'original'},toast:{error:()=>toasts++},pageActive:()=>alive}
 vm.createContext(sandbox)
 const start=source.indexOf('async function retryCommand(')
 if(start>=0) vm.runInContext(source.slice(start,source.indexOf('\nfunction accept(',start)),sandbox)
 const p=vm.runInContext(expression,sandbox);alive=false;reject(new Error('late'));await p;assert.equal(toasts,0)
})
console.log(`${passed} passed; ${failed} failed (production lifecycle with controlled boundaries)`);process.exitCode=failed?1:0
