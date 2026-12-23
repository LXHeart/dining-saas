import assert from 'node:assert/strict'
import { createKitchenQueue, kitchenCommand, kitchenOutcome, kitchenScope } from '../src/utils/kitchenQueue.js'
import { createKitchenConnection } from '../src/utils/kitchenConnection.js'
import { createKitchenStorage } from '../src/utils/kitchenStorage.js'
const context={tenantId:'10',actorId:'101',shopId:'90071992547409931'}
const ticket={id:'90071992547409941',shopId:context.shopId,serverStatus:0}
const itemIds=['90071992547409951','90071992547409952']
let serial=0,count=0
const command=(action,itemId)=>kitchenCommand(context,ticket,action,itemId,()=>`original-${++serial}`)
const clone=x=>structuredClone(x)
function persistence(){
 const rows=new Map(),leases=new Map();let writes=0
 return {rows,leases,get writes(){return writes},
  async list(scope){return [...rows.values()].filter(x=>x.scope===scope&&x.state!=='RESOLVED').sort((a,b)=>a.seq-b.seq).map(clone)},
  async enqueue(scope,entries){writes++;let seq=Math.max(0,...[...rows.values()].map(x=>x.seq));for(const entry of entries){if([...rows.values()].some(x=>x.scope===scope&&x.targetKey===entry.targetKey&&x.state!=='RESOLVED'))continue;rows.set(entry.commandId,{...clone(entry),scope,seq:++seq,state:'QUEUED',attempts:0})}},
  async claim(scope,owner){if(leases.has(scope)&&leases.get(scope)!==owner)return false;leases.set(scope,owner);return true},
  async release(scope,owner){if(leases.get(scope)===owner)leases.delete(scope)},
  async update(scope,owner,id,patch){assert.equal(leases.get(scope),owner);const row=rows.get(id);assert.equal(row.scope,scope);rows.set(id,{...row,...clone(patch)})},
 }
}
function setup(storage=persistence(),overrides={}){
 const server={ticket:{id:ticket.id,shopId:context.shopId,status:0},items:itemIds.map(id=>({id,kitchenOrderId:ticket.id,status:0}))}
 const sent=[],reads=[],resolved=[];let alive=true,online=true
 const api={snapshot:async id=>{reads.push(id);if(!online)throw new Error('HTTP unavailable');return clone(server)},execute:async c=>{sent.push(clone(c));if(c.action==='ACCEPT_TICKET')server.ticket.status=1;else if(c.action==='FINISH_ITEM')server.items.find(x=>x.id===c.itemId).status=2;else{assert(server.items.every(x=>x.status===2));server.ticket.status=2}}}
 Object.assign(api,overrides)
 const queue=createKitchenQueue({context,storage,api,active:()=>alive,connected:()=>online,onResolved:(...args)=>resolved.push(args),owner:`owner-${++serial}`})
 return {queue,server,api,sent,reads,resolved,storage,unmount:()=>{alive=false},offline:()=>{online=false},online:()=>{online=true}}
}
async function test(name,fn){await fn();count++;console.log('PASS '+name)}
const tick=async()=>{for(let i=0;i<25;i++)await Promise.resolve()}
await test('FIFO persists accept and both distinct item IDs before finish; same item deduplicates',async()=>{
 const h=setup();const entries=[command('ACCEPT_TICKET'),command('FINISH_ITEM',itemIds[0]),command('FINISH_ITEM',itemIds[1]),command('FINISH_TICKET')]
 await h.queue.enqueue(entries);await h.queue.enqueue([command('FINISH_ITEM',itemIds[0])]);await h.queue.drain()
 assert.deepEqual(h.sent.map(x=>[x.action,x.itemId]),entries.map(x=>[x.action,x.itemId]));assert.equal((await h.queue.load()).length,0);assert.equal(h.server.ticket.status,2);assert.equal(h.reads.length,8)
})
await test('POST response lost after server commit resolves by GET without a second write',async()=>{
 const h=setup(),send=h.api.execute;h.api.execute=async c=>{await send(c);throw new Error('lost response')}
 const entry=command('ACCEPT_TICKET');await h.queue.enqueue([entry]);await h.queue.drain();assert.equal(h.sent.length,1);assert.equal(h.resolved.length,1);assert.equal(h.storage.rows.get(entry.commandId).state,'RESOLVED')
})
await test('three unresolved attempts retain original command and block dependent finish',async()=>{
 const h=setup();h.api.execute=async c=>{h.sent.push(clone(c));throw new Error('offline')};const first=command('ACCEPT_TICKET'),last=command('FINISH_TICKET')
 await h.queue.enqueue([first,last]);await h.queue.drain();assert.equal(h.sent.length,3);assert(h.sent.every(x=>x.commandId===first.commandId));const rows=await h.queue.load();assert.equal(rows[0].state,'FAILED');assert.equal(rows[1].state,'QUEUED');assert.equal(rows[0].path,first.path)
})
await test('terminal state by another terminal drops old intent without POST',async()=>{
 for(const status of [2,3]){const h=setup();h.server.ticket.status=status;await h.queue.enqueue([command('ACCEPT_TICKET')]);await h.queue.drain();assert.equal(h.sent.length,0);assert.equal(h.resolved.length,1)}
})
await test('failed or forbidden snapshot never implies completed and preserves references',async()=>{
 const h=setup(undefined,{snapshot:async()=>{throw Object.assign(new Error('forbidden'),{code:2003})}});const entry=command('FINISH_ITEM',itemIds[0]);await h.queue.enqueue([entry]);await h.queue.drain();const rows=await h.queue.load();assert.equal(rows[0].state,'BLOCKED_AUTH');assert.equal(rows[0].commandId,entry.commandId);assert.equal(h.sent.length,0)
})
await test('in-flight response after page removal cannot resolve or notify; next instance queries original',async()=>{
 const h=setup();let resolve;h.api.execute=()=>new Promise(done=>resolve=done);const entry=command('ACCEPT_TICKET');await h.queue.enqueue([entry]);const pending=h.queue.drain();await tick();assert.equal(typeof resolve,'function');h.unmount();resolve();await pending;assert.equal(h.resolved.length,0);assert.equal(h.storage.rows.get(entry.commandId).state,'SENDING')
 const resumed=setup(h.storage);resumed.server.ticket.status=1;await resumed.queue.drain();assert.equal(resumed.sent.length,0);assert.equal(resumed.storage.rows.get(entry.commandId).state,'RESOLVED')
})
await test('offline reload retains ordering; other scope cannot consume original commands',async()=>{
 const h=setup();h.offline();const entry=command('ACCEPT_TICKET');await h.queue.enqueue([entry]);await h.queue.drain();assert.equal(h.sent.length,0);assert.equal((await h.storage.list('10:102:'+context.shopId)).length,0);const next=setup(h.storage);await next.queue.retry(entry.commandId);await next.queue.drain();assert.equal(next.sent[0].commandId,entry.commandId)
})
await test('second tab lease cannot start a concurrent drain',async()=>{
 const h=setup();await h.queue.enqueue([command('ACCEPT_TICKET')]);await h.storage.claim(kitchenScope(context),'other-tab');await h.queue.drain();assert.equal(h.sent.length,0);await h.storage.release(kitchenScope(context),'other-tab');await h.queue.drain();assert.equal(h.sent.length,1)
})
await test('storage failure never persists intent or starts POST',async()=>{
 const h=setup();h.storage.enqueue=async()=>{throw new Error('quota')};await assert.rejects(h.queue.enqueue([command('ACCEPT_TICKET')]),/quota/);assert.equal(h.sent.length,0);assert.equal((await h.queue.load()).length,0)
 await assert.rejects(createKitchenStorage(null).list('scope'),/无法保存/)
})
await test('tampered original path and wrong shop snapshot cannot run',async()=>{
 const h=setup();const entry=command('ACCEPT_TICKET');entry.path='/admin/order/settle';await assert.rejects(h.queue.enqueue([entry]),/格式待核对/)
 assert.throws(()=>kitchenOutcome(command('FINISH_ITEM',itemIds[0]),{ticket:{id:ticket.id,shopId:'other',status:0},items:[]}),/不一致/);assert.equal(h.sent.length,0)
})
await test('manual retry rechecks original blocked command before sending',async()=>{
 const h=setup();const original=h.api.snapshot;h.api.snapshot=async()=>{throw Object.assign(new Error('revoked'),{code:2003})};const entry=command('ACCEPT_TICKET');await h.queue.enqueue([entry]);await h.queue.drain();h.api.snapshot=original;await h.queue.retry(entry.commandId);await h.queue.drain();assert.equal(h.sent.length,1);assert.equal(h.sent[0].commandId,entry.commandId)
})
function wire(){
 const intervals=new Map(),timeouts=new Map(),sockets=[],listeners=new Map();let id=0,alive=true,syncs=0,revoked=0,online=true;const states=[],protocol=[]
 const events={addEventListener:(type,fn)=>listeners.set(type,fn),removeEventListener:(type,fn)=>{if(listeners.get(type)===fn)listeners.delete(type)}}
 const timers={setInterval:fn=>{intervals.set(++id,fn);return id},clearInterval:id=>intervals.delete(id),setTimeout:fn=>{timeouts.set(++id,fn);return id},clearTimeout:id=>timeouts.delete(id)}
 class Socket{constructor(url){this.url=url;this.readyState=0;this.sent=[];sockets.push(this)}open(){this.readyState=1;this.onopen()}send(s){this.sent.push(s)}message(data){this.onmessage({data:JSON.stringify(data)})}close(code=1006){this.readyState=3;this.onclose?.({code})}}
 const connection=createKitchenConnection({url:()=> 'ws://local/ws/kitchen',context,active:()=>alive,synchronize:async()=>{syncs++},onState:s=>states.push(s),onProtocolError:s=>protocol.push(s),onRevoked:()=>revoked++,Socket,timers,events,online:()=>online})
 return {connection,sockets,states,protocol,listeners,network:(value,emit=true)=>{online=value;if(emit)listeners.get(value?'online':'offline')?.()},get syncs(){return syncs},get revoked(){return revoked},intervals,timeouts,unmount:()=>{alive=false},pulse:()=>[...intervals.values()].forEach(fn=>fn()),reconnect:()=>{const copy=[...timeouts.values()];timeouts.clear();copy.forEach(fn=>fn())}}
}
await test('browser offline closes push; HTTP failure retains bounded original command and online reconnects',async()=>{
 const h=wire();h.connection.start();const s=h.sockets[0];s.open();await tick();assert(h.connection.isOpen())
 h.network(false,false);assert.equal(h.connection.isOpen(),false)
 const q=setup();const entry=command('ACCEPT_TICKET');q.offline();await q.queue.enqueue([entry]);await q.queue.drain();assert.equal(q.storage.rows.get(entry.commandId).attempts,3);assert.equal(q.sent.length,0)
 h.network(false);assert.equal(s.readyState,3);assert.equal(h.states.at(-1),'offline');assert.equal(h.timeouts.size,0)
 h.network(true);assert.equal(h.sockets.length,2);h.sockets[1].open();await tick();assert(h.connection.isOpen())
 h.connection.stop();assert.equal(h.listeners.size,0);h.network(true);assert.equal(h.sockets.length,2)
})
await test('starting offline avoids socket handshake until browser online',async()=>{
 const h=wire();h.network(false);h.connection.start();assert.equal(h.sockets.length,0);assert.equal(h.states.at(-1),'offline');h.network(true);assert.equal(h.sockets.length,1);h.connection.stop()
})
await test('real connection adapter sends ping and matches explicit shop string on notifications',async()=>{
 const h=wire();h.connection.start();const s=h.sockets[0];s.open();await tick();assert.equal(h.syncs,1);assert.equal(JSON.parse(s.sent[0]).type,'ping');s.message({type:'kds.push',merchantId:'10',shopId:'other'});await tick();assert.equal(h.syncs,1);s.message({type:'kds.push',merchantId:'10',shopId:context.shopId});await tick();assert.equal(h.syncs,2);h.connection.stop()
})
await test('two missing heartbeat responses close and schedule bounded reconnect',async()=>{
 const h=wire();h.connection.start();h.sockets[0].open();h.pulse();assert.equal(h.sockets[0].readyState,1);h.pulse();assert.equal(h.sockets[0].readyState,3);assert.equal(h.timeouts.size,1);h.reconnect();assert.equal(h.sockets.length,2);h.connection.stop();assert.equal(h.timeouts.size,0);assert.equal(h.intervals.size,0)
})
await test('pong resets heartbeat loss count',async()=>{
 const h=wire();h.connection.start();const s=h.sockets[0];s.open();h.pulse();s.message({type:'pong'});h.pulse();assert.equal(s.readyState,1);h.connection.stop()
})
await test('1008 clears retry and requires authorization recheck',async()=>{
 const h=wire();h.connection.start();h.sockets[0].open();h.sockets[0].close(1008);assert.equal(h.revoked,1);assert.equal(h.timeouts.size,0);h.connection.start();assert.equal(h.sockets.length,1)
})
await test('old socket events and late open after context removal cannot publish',async()=>{
 const h=wire();h.connection.start();const old=h.sockets[0];old.open();await tick();old.close();h.reconnect();const current=h.sockets[1];current.open();await tick();const before=h.syncs;old.message({type:'kds.push',merchantId:'10',shopId:context.shopId});assert.equal(h.syncs,before);h.unmount();current.message({type:'kds.push',merchantId:'10',shopId:context.shopId});assert.equal(h.syncs,before);h.connection.stop()
})
await test('missing event scope triggers safe HTTP refresh without applying event state',async()=>{
 const h=wire();h.connection.start();const s=h.sockets[0];s.open();await tick();s.message({type:'kds.status',status:2});await tick();assert.equal(h.protocol.length,1);assert.equal(h.syncs,2);h.connection.stop()
})
console.log(`${count} kitchen runtime regressions passed (controlled network/storage boundaries; browser IndexedDB still requires GUI evidence)`)
