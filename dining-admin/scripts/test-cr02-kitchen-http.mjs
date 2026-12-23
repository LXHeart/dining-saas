import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import http from 'node:http'
import { once } from 'node:events'
import { randomUUID } from 'node:crypto'
import { apiHarness, strip } from './qa-admin-r1-harness.mjs'
import { createKitchenQueue, kitchenCommand, kitchenScope } from '../src/utils/kitchenQueue.js'

// Actual board -> actual queue -> actual API -> loopback HTTP. Only persistence,
// socket events and the server business boundary are controlled here (no DB/GUI).
function persistence() {
  const rows = new Map(), leases = new Map(), published = []
  return { rows, published,
    async list(scope) { return [...rows.values()].filter(row => row.scope === scope && row.state !== 'RESOLVED').map(row => structuredClone(row)) },
    async enqueue(scope, entries) { for (const entry of entries) if (![...rows.values()].some(row => row.scope === scope && row.targetKey === entry.targetKey && row.state !== 'RESOLVED')) rows.set(entry.commandId, {...structuredClone(entry), scope, state: 'QUEUED', attempts: 0}) },
    async claim(scope, owner) { if (leases.has(scope) && leases.get(scope) !== owner) return false; leases.set(scope, owner); return true },
    async release(scope, owner) { if (leases.get(scope) === owner) leases.delete(scope) },
    async update(scope, owner, id, patch) { assert.equal(leases.get(scope), owner); assert.equal(rows.get(id).scope, scope); rows.set(id, {...rows.get(id), ...structuredClone(patch)}) },
    async board() { return null }, async saveBoard(scope, orders) { published.push(structuredClone(orders)) },
  }
}
async function server(t) {
  const ticket = {id:'41', shopId:'3', orderId:'91', status:0, tableNoSnapshot:'A01', createdAt:'2026-12-02T12:00:00'}, items = [{id:'51', kitchenOrderId:'41', dishName:'米饭', qty:1, status:0}]
  const calls = [], state = {ticket, items, calls, fail:false, losePost:false, failReadback:false, snapshotFailures:0, gate:null}
  const app = http.createServer(async (req, res) => {
    const path = new URL(req.url, 'http://localhost').pathname
    calls.push({method:req.method,path,authorization:req.headers.authorization})
    if (state.gate && path === '/admin/kitchen/order/41') await state.gate
    if (state.compensateGate && path === '/admin/kitchen/compensate') await state.compensateGate
    if (path === '/admin/kitchen/order/41' && state.snapshotFailures > 0) { state.snapshotFailures--; res.writeHead(503); res.end(JSON.stringify({code:5000,msg:'readback unavailable'})); return }
    if (state.fail || state.failLists && ['/admin/kitchen/orders','/admin/kitchen/compensate'].includes(path)) { res.writeHead(503); res.end(JSON.stringify({code:5000,msg:'controlled HTTP unavailable'})); return }
    let data
    const tickets=[ticket,...(state.moreTickets||[])],target=tickets.find(t=>path.startsWith(`/admin/kitchen/order/${t.id}`))
    if (req.method === 'POST') { assert.equal(path, `/admin/kitchen/order/${target.id}/accept`); target.status=1; data={id:target.id}; if(state.failReadback)state.snapshotFailures=3; if (state.losePost) { state.losePost=false; req.socket.destroy(); return } }
    else if (path.endsWith('/items')) data=target.id==='41'?items:state.moreItems[target.id]
    else if (path.endsWith('/orders')) data=tickets
    else if (path.endsWith('/compensate')) data=[]
    else if (target) data={ticket:target,items:target.id==='41'?items:state.moreItems[target.id]}
    else { res.writeHead(404); res.end(); return }
    const bytes = JSON.stringify({code:0,data})
    if (state.holdResponse) await state.holdResponse({path,method:req.method,bytes})
    res.setHeader('Content-Type','application/json'); res.end(bytes)
  })
  app.listen(0,'127.0.0.1'); await once(app,'listening')
  t.after(() => new Promise(resolve => { app.closeAllConnections(); app.close(resolve) }))
  state.origin=`http://127.0.0.1:${app.address().port}`
  return state
}
function board(t, server, store=persistence()) {
  const timers = new Map(), notices = [], commands = []; let timerId=0, socket, socketOpen=false, engine
  const h=apiHarness({URL,URLSearchParams,crypto:{randomUUID},window:{location:{origin:server.origin,pathname:'/kitchen'}},fetch:(url,options)=>fetch(new URL(url,server.origin),options),
    createKitchenStorage:()=>store,kitchenScope,kitchenCommand,
    createKitchenQueue:options=>engine=createKitchenQueue({...options,api:{...options.api,execute:command=>{commands.push(structuredClone(command));return options.api.execute(command)}}}),
    createKitchenConnection:options=>{socket=options;return {start(){options.onState('offline')},isOpen:()=>socketOpen,stop(){socketOpen=false}}},
    setInterval:(fn,ms)=>{timers.set(++timerId,{fn,ms});return timerId},clearInterval:id=>timers.delete(id)})
  h.configureShopContext({tenantId:'1',actorId:'2',shopId:'3',mode:'SHOP',optionsState:'READY'})
  h.ctx.notices=notices
  const source=fs.readFileSync(process.env.KITCHEN_BOARD_SOURCE_PATH || new URL('../src/composables/useKitchenBoard.js',import.meta.url),'utf8')
  vm.runInContext(strip(source)+'\nglobalThis.board=useKitchenBoard({active:()=>true,onNotice:message=>notices.push(message),onRevoked(){}})',h.ctx)
  t.after(()=>h.ctx.board.stop())
  return {...h,board:h.ctx.board,engine,store,commands,notices,timers,recover:async()=>{socketOpen=true;await socket.synchronize()},pulse:()=>[...timers.values()].filter(timer=>timer.ms===30000).forEach(timer=>timer.fn())}
}
const postCount=s=>s.calls.filter(call=>call.method==='POST').length
const waitUntil=async condition=>{for(let i=0;i<300;i++){if(condition())return;await new Promise(resolve=>setTimeout(resolve,5))}assert.fail('timed out waiting for production queue')}

test('ARCH-KDS-reverse captured old snapshot cannot regress a newer done list',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize()
 let release,captured
 const gate=new Promise(resolve=>release=resolve);t.after(release)
 s.holdResponse=async response=>{if(response.path==='/admin/kitchen/order/41' && JSON.parse(response.bytes).data.ticket.status===1 && !captured){captured=response.bytes;await gate}}
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}])
 await waitUntil(()=>captured)
 assert.equal(JSON.parse(captured).data.ticket.status,1)
 s.ticket.status=2
 const refresh=h.board.refresh()
 await waitUntil(()=>h.board.orders.value[0]?.serverStatus===2)
 const published=h.store.published.length
 release();await refresh
 await waitUntil(()=>h.notices.length===1)
 assert.equal(postCount(s),1)
 assert.equal([...h.store.rows.values()][0].state,'RESOLVED')
 assert.equal(h.board.orders.value[0].serverStatus,2,'late captured cooking snapshot must not replace done')
 assert(h.store.published.slice(published).every(rows=>rows[0].serverStatus===2))
})

test('ARCH-KDS legitimate canceled to cooking restoration remains visible after a delayed canceled confirmation',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize();s.ticket.status=3
 let release,captured;const gate=new Promise(resolve=>release=resolve);t.after(release)
 s.holdResponse=async response=>{if(response.path==='/admin/kitchen/order/41' && !captured){captured=response.bytes;await gate}}
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>captured)
 assert.equal(JSON.parse(captured).data.ticket.status,3)
 s.ticket.status=1
 const refresh=h.board.refresh();await waitUntil(()=>h.board.orders.value[0].serverStatus===1)
 release();await refresh;await waitUntil(()=>h.notices.length===1)
 assert.equal(h.board.orders.value[0].serverStatus,1);assert.equal(postCount(s),0)
})

test('ARCH-KDS same timestamp detail changes survive a delayed snapshot and two ticket interleaving',async t=>{
 const s=await server(t);s.ticket.updatedAt='2026-12-04T12:00:00.123'
 s.moreTickets=[{...s.ticket,id:'42',orderId:'92',tableNoSnapshot:'A02'}]
 s.moreItems={'42':[{...s.items[0],id:'52',kitchenOrderId:'42'}]}
 const h=board(t,s);await h.board.initialize()
 let release,captured;const gate=new Promise(resolve=>release=resolve);t.after(release)
 s.holdResponse=async response=>{if(response.path==='/admin/kitchen/order/41' && JSON.parse(response.bytes).data.ticket.status===1 && !captured){captured=response.bytes;await gate}}
 await h.board.enqueueActions(h.board.orders.value.find(r=>r.id==='41'),[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>captured)
 await h.board.enqueueActions(h.board.orders.value.find(r=>r.id==='42'),[{action:'ACCEPT_TICKET'}])
 s.ticket.customerRemark='新增少盐';s.items[0].specSnapshotJson='[{"group":"规格","value":"新大份"}]';s.items[0].qty=2
 s.moreTickets[0].status=1;s.moreItems['42'][0].dishName='第二票新菜'
 const refresh=h.board.refresh();await waitUntil(()=>h.board.orders.value.find(r=>r.id==='41').remark==='新增少盐')
 assert.equal(h.board.orders.value[0].updatedAt,JSON.parse(captured).data.ticket.updatedAt)
 release();await refresh;await waitUntil(()=>h.notices.length===2)
 const first=h.board.orders.value.find(r=>r.id==='41'),second=h.board.orders.value.find(r=>r.id==='42')
 assert.equal(first.serverStatus,1);assert.equal(first.remark,'新增少盐');assert.equal(first.items[0].spec,'规格：新大份');assert.equal(first.items[0].qty,2)
 assert.equal(second.serverStatus,1);assert.equal(second.items[0].name,'第二票新菜')
 assert.equal(postCount(s),1);assert([...h.store.rows.values()].every(c=>c.state==='RESOLVED'))
})

test('ARCH-KDS failed confirmation display refresh stays resolved with old lastSync and no repeated POST',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize();const lastSync=h.board.lastSync.value
 let release,captured;const gate=new Promise(resolve=>release=resolve);t.after(release)
 s.holdResponse=async response=>{if(response.path==='/admin/kitchen/order/41' && JSON.parse(response.bytes).data.ticket.status===1 && !captured){captured=response.bytes;await gate}}
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>captured)
 s.failLists=true;release();await waitUntil(()=>h.notices.length===1 && h.board.queue.value.length===0)
 assert.equal([...h.store.rows.values()][0].state,'RESOLVED');assert.match(h.board.error.value,/原操作已确认.*待同步/)
 assert.equal(h.board.lastSync.value,lastSync);assert.equal(h.board.orders.value[0].serverStatus,0)
 s.failLists=false;await h.board.refresh();assert.equal(h.board.orders.value[0].serverStatus,1);assert.equal(postCount(s),1)
})

test('ARCH-KDS queue awaits display callback and thrown callback cannot reclassify or replay resolved command',async()=>{
 const context={tenantId:'1',actorId:'2',shopId:'3'},store=persistence(),ticket={id:'41',shopId:'3',status:0};let writes=0,entered=false,finished=false,release
 const gate=new Promise(resolve=>release=resolve)
 const queue=createKitchenQueue({context,storage:store,active:()=>true,api:{snapshot:async()=>({ticket:{...ticket},items:[]}),execute:async()=>{writes++;ticket.status=1}},
  onResolved:async()=>{entered=true;await gate;throw new Error('controlled presentation failure')}})
 await queue.enqueue([kitchenCommand(context,ticket,'ACCEPT_TICKET')])
 const draining=queue.drain();draining.then(()=>finished=true,()=>finished=true)
 await waitUntil(()=>entered);assert.equal(finished,false);assert.equal([...store.rows.values()][0].state,'RESOLVED')
 release();await assert.rejects(draining,/controlled presentation failure/)
 assert.equal([...store.rows.values()][0].state,'RESOLVED');await queue.drain();assert.equal(writes,1);queue.stop()
})

test('ARCH-KDS late captured confirmation after shop or login change never publishes or notices',async t=>{
 for(const mode of ['shop','login']) {
  const s=await server(t),h=board(t,s);await h.board.initialize();let release,captured;const gate=new Promise(resolve=>release=resolve);t.after(release)
  s.holdResponse=async response=>{if(response.path==='/admin/kitchen/order/41' && JSON.parse(response.bytes).data.ticket.status===1 && !captured){captured=response.bytes;await gate}}
  await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>captured)
  const previous=h.store.published.length
  if(mode==='shop')h.configureShopContext({tenantId:'1',actorId:'2',shopId:'4',mode:'SHOP',optionsState:'READY'});else h.setToken('replacement')
  release();await h.engine.drain()
  assert.equal(h.store.published.length,previous);assert.equal(h.notices.length,0);assert.equal(postCount(s),1)
 }
})

test('ARCH-KDS delayed offline initialization cannot replace an already published online board',async t=>{
 const s=await server(t),store=persistence();s.ticket.status=2
 let release,entered=false;const gate=new Promise(resolve=>release=resolve);t.after(release)
 store.board=async()=>{entered=true;await gate;return {orders:[{id:'41',serverStatus:0,status:'pending',items:[]}],fetchedAt:1}}
 const h=board(t,s,store),initializing=h.board.initialize();await waitUntil(()=>entered)
 await h.board.refresh();assert.equal(h.board.orders.value[0].serverStatus,2)
 const seen=[];const stop=h.ctx.watch(h.board.orders,rows=>seen.push(rows[0]?.serverStatus),{flush:'sync'})
 release();await initializing;stop()
 assert(seen.every(status=>status===2));assert.equal(h.board.orders.value[0].serverStatus,2)
})

test('BIZ-KDS-RACE old board list cannot replace a newly confirmed original-ticket snapshot',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize()
 let releaseSnapshot,releaseBoard
 s.gate=new Promise(resolve=>releaseSnapshot=resolve)
 s.compensateGate=new Promise(resolve=>releaseBoard=resolve)
 t.after(()=>{releaseSnapshot();releaseBoard()})
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}])
 await waitUntil(()=>s.calls.some(call=>call.path==='/admin/kitchen/order/41'))
 const before=s.calls.length,refresh=h.board.refresh()
 await waitUntil(()=>s.calls.slice(before).some(call=>call.path==='/admin/kitchen/compensate'))
 releaseSnapshot();s.gate=null
 await waitUntil(()=>[...h.store.rows.values()][0]?.state==='RESOLVED')
 releaseBoard();s.compensateGate=null
 await refresh
 assert.equal(postCount(s),1)
 assert.equal([...h.store.rows.values()][0].state,'RESOLVED')
 assert.equal(h.board.orders.value[0].serverStatus,1,'late list must not revive pending state')
})

test('CR02-08 WS unavailable: original command reaches actual HTTP and confirmed snapshot; recovery does not resend',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize();assert.equal(h.board.offline.value,true)
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await h.board.refresh()
 assert.equal(postCount(s),1);assert.equal(h.commands.length,1);assert.equal(h.commands[0].commandId,[...h.store.rows.keys()][0]);assert.equal(h.store.rows.get(h.commands[0].commandId).state,'RESOLVED');assert.equal(h.board.queue.value.length,0);assert.equal(h.board.orders.value[0].serverStatus,1);assert.equal(h.notices.length,1)
 assert(s.calls.every(call=>call.authorization==='Bearer qa-token'));await h.recover();await h.board.refresh();assert.equal(postCount(s),1)
})
test('CR02-08 HTTP unavailable retains original command and bounded failures, then explicit retry rechecks and resolves',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize();s.fail=true
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>[...h.store.rows.values()][0]?.state==='FAILED')
 const original=[...h.store.rows.values()][0];assert.equal(original.attempts,3);assert.equal(postCount(s),0);assert.equal(h.notices.length,0);assert.match(original.lastError,/HTTP unavailable/)
 const count=s.calls.length;h.pulse();await waitUntil(()=>s.calls.length>count);assert.equal(postCount(s),0)
 s.fail=false;await h.board.retry(original.commandId);assert.equal(postCount(s),1);assert.equal(h.commands[0].commandId,original.commandId);assert.equal(h.store.rows.get(original.commandId).state,'RESOLVED')
})
test('CR02-08 committed HTTP response lost: GET reconciles original command without replay POST',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize();s.losePost=true
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await h.board.refresh();assert.equal(postCount(s),1);assert.equal(h.board.queue.value.length,0);assert.equal(h.notices.length,1)
})
test('CR02-08 POST accepted but fresh reads unavailable preserves uncertainty; recovery GET resolves without second POST',async t=>{
 const s=await server(t),h=board(t,s);await h.board.initialize();s.failReadback=true
 await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>[...h.store.rows.values()][0]?.state==='FAILED')
 const original=[...h.store.rows.values()][0];assert.equal(postCount(s),1);assert.equal(h.notices.length,0);assert.match(original.lastError,/readback unavailable/)
 await h.board.retry(original.commandId);assert.equal(postCount(s),1);assert.equal(h.notices.length,1);assert.equal(h.store.rows.get(original.commandId).state,'RESOLVED')
})
test('CR02-08 stop, shop change and login change during snapshot suppress original POST and late notices',async t=>{
 for(const mode of ['stop','shop','login']) {
  const s=await server(t),h=board(t,s);await h.board.initialize();let release;s.gate=new Promise(resolve=>release=resolve)
  const before=s.calls.length;await h.board.enqueueActions(h.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>s.calls.slice(before).some(call=>call.path==='/admin/kitchen/order/41'))
  if(mode==='stop')h.board.stop();if(mode==='shop')h.configureShopContext({tenantId:'1',actorId:'2',shopId:'4',mode:'SHOP',optionsState:'READY'});if(mode==='login')h.setToken('replacement')
  release();s.gate=null;await new Promise(resolve=>setTimeout(resolve,25));assert.equal(postCount(s),0);assert.equal(h.notices.length,0);assert.equal([...h.store.rows.values()][0].state,'QUEUED')
  if(mode==='stop')assert.equal(h.timers.size,0)
 }
})
test('CR02-08 two board instances share scope lease and only one original command submits',async t=>{
 const s=await server(t),store=persistence(),a=board(t,s,store),b=board(t,s,store);await Promise.all([a.board.initialize(),b.board.initialize()])
 let release;s.gate=new Promise(resolve=>release=resolve)
 await a.board.enqueueActions(a.board.orders.value[0],[{action:'ACCEPT_TICKET'}]);await waitUntil(()=>s.calls.some(call=>call.path==='/admin/kitchen/order/41'))
 const other=b.board.refresh();release();s.gate=null;await other;await a.board.refresh();await b.board.refresh();assert.equal(postCount(s),1);assert.equal(store.rows.size,1);assert.equal([...store.rows.values()][0].state,'RESOLVED')
})
