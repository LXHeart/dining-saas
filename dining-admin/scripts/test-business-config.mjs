import fs from 'node:fs'
import vm from 'node:vm'
import test from 'node:test'
import assert from 'node:assert/strict'
import http from 'node:http'
import { once } from 'node:events'
import * as Vue from 'vue'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as configuration from '../src/utils/configurationIntent.js'
import { apiHarness, storage, plain } from './qa-admin-r1-harness.mjs'

const tick = async () => { await Vue.nextTick(); await new Promise(resolve => setImmediate(resolve)); await Vue.nextTick() }
const scope = () => ({ environment: 'http://local.test/', tenantId: '1', actorId: '2', shopId: '3', shopName: 'A 店', epoch: 1 })
const detail = () => ({ dish: { id: '40', merchantId: '1', shopId: '3' }, skus: [{ id: '51', merchantId: '1', dishId: '40', specSignature: '大份', status: 1 }, { id: '52', merchantId: '1', dishId: '40', specSignature: '小份', status: 1 }] })
const stock = (skuId = '51', totalQty = null, version = null, soldQty = 0, stockDate = '2026-12-04') => ({ skuId, stockDate, totalQty, soldQty, version })
const table = (tableId = '60', tableNo = 'A01') => ({ tableId, shopId: '3', areaId: null, tableNo, seats: 4, status: 0 })
const area = () => ({ id: '70', merchantId: '1', shopId: '3', name: '大厅' })

test('configuration route uses the real app shop gate and only configuration permission', () => {
  const source = fs.readFileSync(new URL('../src/router/index.js', import.meta.url), 'utf8')
    .split('const router = createRouter(')[0].replace(/^import .*$/gm, '').replaceAll('import.meta.env', '({DEV:false})')
  const ctx = vm.createContext({ USE_MOCK: false })
  vm.runInContext(source + '\nglobalThis.routesForCheck=routes;', ctx)
  const route = ctx.routesForCheck.find(row => row.path === '/table-config')
  assert.equal(route.meta.shopContext, 'SHOP')
  assert.equal(route.meta.code, 'account:manage')
})

function harness(t, type, { storage: saved = storage(), write = true, realApi } = {}) {
  const file = type === 'stock' ? 'dish/SkuStockPanel.vue' : 'table/TableConfigPage.vue'
  const source = fs.readFileSync(new URL('../src/pages/' + file, import.meta.url), 'utf8')
    .replace('defineExpose({ open })', '')
    .replace('</script>', 'defineExpose({ ' + (type === 'stock' ? 'open,close,refresh,save,selectSku,selectDate,total,pending,current,visible,canSave,acknowledge' : 'load,save,edit,newArea,cancel,form,mode,pending,rows,areaFilter,keyword,acknowledge,message,formError,loaded,loading') + ' })\n</script>')
  const compiled = compileScript(parse(source).descriptor, { id: 'biz-config-' + type, inlineTemplate: true }).content
    .replace(/import\s*{([^}]+)}\s*from\s*['"]vue['"]/g, (_, names) => `const {${names.replace(/\bas\b/g, ':')}} = Vue`)
    .replace(/^import .*$/gm, '').replace('export default', 'globalThis.Component =')
  const requests = [], context = scope(), shops = Vue.reactive({ epoch: 1, identityVersion: 1 }), listeners = new Set()
  const permission = Vue.reactive({ write, can(code) { return code !== 'dish:price:edit' || this.write } })
  const call = (name, ...args) => new Promise((resolve, reject) => requests.push({ name, args, resolve, reject }))
  const button = { props: ['disabled', 'loading'], emits: ['click'], setup: (p, { slots, emit }) => () => Vue.h('button', { disabled: p.disabled || p.loading, onClick: () => { if (!p.disabled && !p.loading) emit('click') } }, slots.default?.()) }
  const input = { props: ['modelValue', 'label', 'disabled'], emits: ['update:modelValue'], setup: (p, { emit }) => () => Vue.h('input', { value: p.modelValue, 'aria-label': p.label, disabled: p.disabled, onInput: e => emit('update:modelValue', e.target.value) }) }
  const select = { props: ['modelValue', 'label', 'options', 'disabled'], emits: ['update:modelValue'], setup: (p, { emit }) => () => Vue.h('select', { value: p.modelValue, 'aria-label': p.label, disabled: p.disabled, onChange: e => emit('update:modelValue', e.target.value) }, p.options.map(o => Vue.h('option', { value: o.value }, o.label))) }
  const ctx = vm.createContext({ Vue, ...configuration, UiButton: button, UiInput: input, UiSelect: select,
    UiDrawer: { props: ['modelValue'], setup: (p, { slots }) => () => p.modelValue ? Vue.h('section', { role: 'dialog' }, [slots.default?.(), slots.footer?.()]) : null },
    configurationJournal: (s, d, target) => configuration.configurationJournal(s, d, target, saved),
    usePermissionStore: () => permission, useShopContextStore: () => shops, API_BASE: '/', URL, window: { location: { origin: 'http://local.test' } },
    requireShopContext: () => ({ ...context }), isCurrentContext: value => value.epoch === context.epoch,
    onIdentityChange: f => { listeners.add(f); return () => listeners.delete(f) },
    api: realApi || { dish: { detail: id => call('detail', id) }, skuStock: { view: (...args) => call('stock-read', ...args), set: (...args) => call('stock-write', ...args) },
      tableConfig: { list: () => call('tables'), areas: () => call('areas'), createArea: name => call('area-create', name), create: body => call('table-create', body), update: (...args) => call('table-update', ...args) } } })
  vm.runInContext(compiled, ctx)
  const make = (type, text = '') => ({ type, text, props: {}, children: [], parent: null })
  const renderer = Vue.createRenderer({ createElement: make, createText: s => make('#text', s), createComment: s => make('#comment', s), setText: (n, s) => n.text = s,
    setElementText: (n, s) => { n.text = s; n.children = [] }, patchProp: (n, k, old, value) => n.props[k] = value, parentNode: n => n.parent,
    nextSibling: n => n.parent?.children[n.parent.children.indexOf(n) + 1] ?? null,
    insert(n, p, a) { if (n.parent) n.parent.children.splice(n.parent.children.indexOf(n), 1); const i = a ? p.children.indexOf(a) : -1; i < 0 ? p.children.push(n) : p.children.splice(i, 0, n); n.parent = p },
    remove(n) { if (n.parent) n.parent.children.splice(n.parent.children.indexOf(n), 1); n.parent = null } })
  const root = make('root'); let page
  const app = renderer.createApp({ setup: () => () => Vue.h(ctx.Component, { ref: v => page = v }) }); app.mount(root); t.after(() => app.unmount())
  const nodes = (pred, n = root) => [...(pred(n) ? [n] : []), ...n.children.flatMap(c => nodes(pred, c))]
  const text = n => n.text + n.children.map(text).join('')
  const last = name => requests.filter(r => r.name === name).at(-1)
  return { get page() { return page }, requests, context, shops, permission, storage: saved, last, nodes, text,
    click(label) { const node = nodes(n => n.type === 'button' && text(n) === label)[0]; assert(node, label); node.props.onClick(); return tick() },
    input(label, value) { const node = nodes(n => n.type === 'input' && n.props['aria-label'] === label)[0]; assert(node, label); node.props.onInput({ target: { value } }); return tick() },
    select(label, value) { const node = nodes(n => n.type === 'select' && n.props['aria-label'] === label)[0]; assert(node, label); node.props.onChange({ target: { value } }); return tick() },
    async open() { const action = page.open({ id: '40', name: '牛肉面' }); last('detail').resolve(detail()); await tick(); last('stock-read').resolve(stock()); await action; await tick() },
    async tables(rows = [table()], groups = [area()]) { last('tables').resolve(rows); last('areas').resolve(groups); await tick() },
    switchShop() { context.epoch++; context.shopId = '4'; shops.epoch++ },
  }
}

const waitUntil = async check => { for (let n=0;n<300;n++) { if(check()) return; await new Promise(resolve=>setTimeout(resolve,5)) } assert.fail('timed out waiting for configuration consumer') }
async function configHttp(t, id, failList=false) {
  const state={id,failList,created:false,calls:[],tables:[]}
  const app=http.createServer(async(req,res)=>{
    let raw='';for await (const chunk of req) raw+=chunk
    const path=new URL(req.url,'http://localhost').pathname,body=raw?JSON.parse(raw):null
    state.calls.push({path,method:req.method,body})
    let data
    if(req.method==='POST' && path==='/admin/table-area') {state.created=true;data=state.id}
    else if(req.method==='POST' && path==='/admin/table') {state.tables.push({...table('61',body.tableNo),areaId:body.areaId});data={tableId:'61',tableNo:body.tableNo}}
    else if(req.method==='PUT' && path==='/admin/table/61') {state.tables[0]={...state.tables[0],...body};data=null}
    else if(path==='/admin/table/config/list') data=state.tables
    else if(path==='/admin/table-area/list') data=state.created?[{...area(),id:String(state.id),name:'大区域'}]:[]
    else {res.writeHead(404);res.end();return}
    if(req.method==='GET' && state.created && state.failList) {res.writeHead(503);res.end(JSON.stringify({code:5000,msg:'controlled list failed'}));return}
    res.setHeader('Content-Type','application/json');res.end(JSON.stringify({code:0,data}))
  });app.listen(0,'127.0.0.1');await once(app,'listening')
  t.after(()=>new Promise(resolve=>{app.closeAllConnections();app.close(resolve)}))
  const origin=`http://127.0.0.1:${app.address().port}`
  const a=apiHarness({...configuration,URL,fetch:(url,options)=>fetch(new URL(url,origin),options)})
  a.configureShopContext({tenantId:'1',actorId:'2',shopId:'3',mode:'SHOP',optionsState:'READY'})
  return {state,a,h:harness(t,'table',{realApi:a.api})}
}

test('ARCH-ID real HTTP adapter and page preserve safe legacy and precise int64 area IDs through selection create and edit',async t=>{
 for(const id of [70,'9007199254740993','9223372036854775807']) {
  const {state,h}=await configHttp(t,id);await waitUntil(()=>h.page.loaded)
  await h.click('新建区域');await h.input('区域名称','大区域');await h.click('保存配置')
  await waitUntil(()=>state.created && !h.page.loading && (h.page.message || h.page.formError))
  assert.equal(h.page.pending,null,`confirmed area ${id} releases the original journal`)
  assert.equal(h.page.mode,'')
  await h.click('新建桌台');await h.input('桌号','B01');await h.select('所属区域',String(id));await h.click('保存配置')
  await waitUntil(()=>h.page.rows.length===1 && !h.page.loading)
  assert.equal(state.calls.find(c=>c.path==='/admin/table' && c.method==='POST').body.areaId,String(id))
  h.page.edit(h.page.rows[0]);await tick();await h.input('座位数','6');await h.click('保存配置')
  await waitUntil(()=>state.calls.some(c=>c.method==='PUT') && !h.page.loading && !h.page.mode)
  assert.equal(state.calls.find(c=>c.method==='PUT').body.areaId,String(id))
 }
})

test('ARCH-ID confirmed creation remains success if subsequent list read fails, then manual refresh never repeats POST',async t=>{
 const {state,h}=await configHttp(t,'9007199254740993',true);await waitUntil(()=>h.page.loaded)
 await h.click('新建区域');await h.input('区域名称','大区域');await h.click('保存配置')
 await waitUntil(()=>state.created && !h.page.loading && h.page.message)
 assert.equal(h.page.pending,null);assert.equal(h.page.mode,'')
 assert.match(h.page.message,/区域创建已成功.*列表读取失败.*刷新/)
 state.failList=false;await h.page.load();assert.equal(h.page.loaded,true)
 assert.equal(state.calls.filter(c=>c.method==='POST').length,1)
})

test('ARCH-ID unsafe number response stays unknown in the actual page and never auto-replays',async t=>{
 const {state,h}=await configHttp(t,9007199254740992);await waitUntil(()=>h.page.loaded)
 await h.click('新建区域');await h.input('区域名称','大区域');await h.click('保存配置')
 await waitUntil(()=>state.created && !h.page.loading && h.page.formError)
 assert(h.page.pending);assert.equal(h.page.mode,'AREA');await h.click('保存配置');await h.page.load()
 assert.equal(state.calls.filter(c=>c.method==='POST').length,1)
})

test('ARCH-ID adapter rejects malformed and unsafe scalars without Number coercion',async()=>{
 for(const value of [0,-1,1.5,9007199254740992,null,{},[],true,'0','01','-1',' 1','1 ','1e3','1.0','9223372036854775808']) {
  const h=apiHarness({...configuration});h.configureShopContext({tenantId:'1',actorId:'2',shopId:'3',mode:'SHOP',optionsState:'READY'})
  const result=h.api.tableConfig.createArea('区域');h.requests[0].reply(value)
  await assert.rejects(result,/区域.*核对/,String(value))
 }
})

test('ARCH-ID confirmed write with local cleanup failure remains confirmed and cannot repeat',async t=>{
 const saved=storage(),h=harness(t,'table',{storage:saved});await h.tables()
 await h.click('新建区域');await h.input('区域名称','新区域');await h.click('保存配置')
 saved.removeItem=()=>{throw new Error('storage denied')}
 h.last('area-create').resolve('9007199254740993');await tick();await h.tables()
 assert.equal(h.page.pending,null);assert.equal(h.page.mode,'');assert.match(h.page.message,/创建已成功/)
 await h.click('新建区域');assert.equal(h.page.mode,'');assert.equal(h.requests.filter(r=>r.name==='area-create').length,1)
})

test('ARCH-ID late confirmed success clears only original shop journal without new-shop feedback',async t=>{
 const saved=storage(),h=harness(t,'table',{storage:saved});await h.tables()
 await h.click('新建区域');await h.input('区域名称','原店区域');await h.click('保存配置')
 const old=h.last('area-create'),oldScope=scope();assert(configuration.configurationJournal(oldScope,'table-config','',saved).read())
 h.switchShop();await h.tables([],[]);old.resolve('9007199254740993');await tick()
 assert.equal(configuration.configurationJournal(oldScope,'table-config','',saved).read(),null)
 assert.equal(h.page.message,'');assert.equal(h.page.pending,null);assert.equal(h.page.rows.length,0)
})

test('stock view distinguishes absent, zero, and consumed counts; malformed object and mismatched targets reject', () => {
  assert.equal(configuration.stockView(stock(), '51').totalQty, null)
  assert.equal(configuration.stockView(stock('51', 0, 2, 3), '51').totalQty, 0)
  for (const value of [stock('52'), { ...stock(), totalQty: 0 }, { ...stock(), soldQty: -1 }, { ...stock(), stockDate: '2026-12-05' }]) assert.throws(() => configuration.stockView(value, '51', '2026-12-04'))
})

test('stock actual drawer reads default server day and submits valid zero with observed version', async t => {
  const h = harness(t, 'stock'); await h.open()
  assert.equal(h.last('stock-read').args[1], '')
  await h.input('设置配额（份）', '0'); await h.click('保存配额')
  assert.deepEqual(plain(h.last('stock-write').args), ['51', '2026-12-04', { totalQty: 0, version: null }])
  h.last('stock-write').resolve(stock('51', 0, 0)); await tick(); h.last('stock-read').resolve(stock('51', 0, 0)); await tick()
  assert.equal(h.page.current.totalQty, 0); assert.equal(h.page.pending, null)
  assert.equal(h.requests.filter(r => r.name === 'stock-write').length, 1)
})

test('stock failed optimistic version preserves input, refreshes version and needs another explicit action', async t => {
  const h = harness(t, 'stock'); await h.open(); await h.input('设置配额（份）', '20'); await h.click('保存配额')
  h.last('stock-write').reject(Object.assign(new Error('限量数据已过期'), { code: 3000 })); await tick()
  h.last('stock-read').resolve(stock('51', 30, 4, 7)); await tick()
  assert.equal(h.page.total, '20'); assert.equal(h.page.current.version, 4)
  assert.equal(h.requests.filter(r => r.name === 'stock-write').length, 1)
  await h.click('保存配额'); assert.equal(h.last('stock-write').args[2].version, 4)
  h.last('stock-write').resolve(stock('51', 20, 5, 7)); await tick(); h.last('stock-read').resolve(stock('51', 20, 5, 7)); await tick()
})

test('stock unknown outcome and reload preserve original intent; only read until explicit acknowledgement', async t => {
  const saved = storage(), h = harness(t, 'stock', { storage: saved }); await h.open(); await h.input('设置配额（份）', '8'); await h.click('保存配额')
  h.last('stock-write').reject(new Error('response lost')); await tick(); h.last('stock-read').resolve(stock('51', 8, 1)); await tick()
  assert(h.page.pending); assert.equal(h.page.canSave, false); await h.click('保存配额')
  assert.equal(h.requests.filter(r => r.name === 'stock-write').length, 1)
  const reloaded = harness(t, 'stock', { storage: saved }); await reloaded.open(); assert(reloaded.page.pending); assert.equal(reloaded.page.total, '8')
  await reloaded.click('已核对，准备新修改'); assert.equal(reloaded.page.pending, null); assert.equal(reloaded.requests.filter(r => r.name === 'stock-write').length, 0)
})

test('stock view-only role has no save action and late date/shop responses cannot replace current target', async t => {
  const h = harness(t, 'stock', { write: false }); await h.open()
  assert.equal(h.nodes(n => n.type === 'button' && h.text(n) === '保存配额').length, 0)
  h.page.selectDate('2026-12-05'); const first = h.last('stock-read')
  h.page.selectDate('2026-12-06'); const second = h.last('stock-read')
  second.resolve(stock('51', 5, 2, 0, '2026-12-06')); await tick(); first.resolve(stock('51', 9, 2, 0, '2026-12-05')); await tick()
  assert.equal(h.page.current.stockDate, '2026-12-06')
  h.page.refresh(); const late = h.last('stock-read'); h.switchShop(); late.resolve(stock('51', 99, 2, 0, '2026-12-06')); await tick()
  assert.equal(h.page.visible, false); assert.equal(h.page.current, null)
})

test('stock storage failure prevents write and keeps draft', async t => {
  const saved = storage(), h = harness(t, 'stock', { storage: saved }); await h.open(); await h.input('设置配额（份）', '9')
  saved.setItem = () => { throw new Error('quota') }; await h.click('保存配额')
  assert.equal(h.page.total, '9'); assert.equal(h.requests.filter(r => r.name === 'stock-write').length, 0)
})

test('stock rejected request with failed journal cleanup remains blocked and still reads current record', async t => {
  const saved = storage(), h = harness(t, 'stock', { storage: saved }); await h.open(); await h.input('设置配额（份）', '9'); await h.click('保存配额')
  saved.removeItem = () => { throw new Error('storage denied') }
  h.last('stock-write').reject(Object.assign(new Error('限量已变化'), { code: 3000 })); await tick()
  h.last('stock-read').resolve(stock('51', 15, 4, 2)); await tick()
  assert(h.page.pending); assert.equal(h.page.canSave, false); assert.equal(h.page.current.version, 4)
  await h.click('已核对，准备新修改'); assert(h.page.pending); assert.equal(h.requests.filter(r => r.name === 'stock-write').length, 1)
})

test('table configuration real editor creates a normalized table and reads it back without any operations endpoint', async t => {
  const h = harness(t, 'table'); await h.tables([])
  await h.click('新建桌台'); await h.input('桌号', ' A02 '); await h.input('座位数', '6'); await h.click('保存配置')
  assert.deepEqual(plain(h.last('table-create').args[0]), { kind: 'CREATE', targetId: null, tableNo: 'A02', seats: 6, areaId: null })
  h.last('table-create').resolve({ tableId: '61', tableNo: 'A02' }); await tick(); await h.tables([{ ...table('61', 'A02'), seats: 6 }])
  assert.equal(h.page.mode, ''); assert.equal(h.page.rows[0].tableNo, 'A02'); assert.equal(h.page.pending, null)
})

test('table validation and field error preserve draft; cancel preserves source filter', async t => {
  const h = harness(t, 'table'); await h.tables(); h.page.keyword = 'A'; await h.click('新建桌台')
  await h.input('桌号', '  '); await h.click('保存配置'); assert.equal(h.last('table-create'), undefined)
  await h.input('桌号', 'A01'); await h.click('保存配置'); h.last('table-create').reject(Object.assign(new Error('桌号已存在'), { code: 3000 })); await tick(); await h.tables()
  assert.equal(h.page.form.tableNo, 'A01'); assert.equal(h.page.mode, 'CREATE'); await h.click('取消'); assert.equal(h.page.keyword, 'A')
})

test('table unknown creation cannot auto replay or call same-number observation original success', async t => {
  const saved = storage(), h = harness(t, 'table', { storage: saved }); await h.tables([]); await h.click('新建桌台'); await h.input('桌号', 'A03'); await h.click('保存配置')
  h.last('table-create').reject(new Error('response lost')); await tick(); await h.tables([table('63', 'A03')]); assert(h.page.pending)
  assert.equal(h.requests.filter(r => r.name === 'table-create').length, 1); await h.click('保存配置'); assert.equal(h.requests.filter(r => r.name === 'table-create').length, 1)
  const reloaded = harness(t, 'table', { storage: saved }); await reloaded.tables([table('63', 'A03')]); assert(reloaded.page.pending); assert.equal(reloaded.page.form.tableNo, 'A03')
  const displayed = reloaded.text(reloaded.nodes(n => n.props.role === 'status')[0]); assert.match(displayed, /不能确认原请求结果/)
  await reloaded.click('已核对，准备新修改'); assert.equal(reloaded.last('table-create'), undefined)
})

test('table rejected request with failed journal cleanup keeps input and cannot replay', async t => {
  const saved = storage(), h = harness(t, 'table', { storage: saved }); await h.tables(); await h.click('新建桌台'); await h.input('桌号', 'A01'); await h.click('保存配置')
  saved.removeItem = () => { throw new Error('storage denied') }
  h.last('table-create').reject(Object.assign(new Error('桌号已存在'), { code: 3000 })); await tick(); await h.tables()
  assert(h.page.pending); assert.equal(h.page.form.tableNo, 'A01'); await h.click('保存配置')
  assert.equal(h.requests.filter(r => r.name === 'table-create').length, 1)
})

test('table editor builds area and edits the same table without replacing shop or offering deletion', async t => {
  const h = harness(t, 'table'); await h.tables(); await h.click('新建区域'); await h.input('区域名称', '包间'); await h.click('保存配置')
  h.last('area-create').resolve('71'); await tick(); await h.tables([table()], [area(), { ...area(), id: '71', name: '包间' }])
  await h.click('编辑'); await h.input('桌号', 'A02'); await h.click('保存配置')
  assert.equal(h.last('table-update').args[0], '60'); assert.equal(h.last('table-update').args[1].tableNo, 'A02')
  h.last('table-update').resolve(null); await tick(); await h.tables([table('60', 'A02')]); assert.equal(h.page.rows[0].tableId, '60')
  assert.equal(h.nodes(n => n.type === 'button' && /删除|停用|启用/.test(h.text(n))).length, 0)
})

test('table late list response after shop change cannot populate new shop', async t => {
  const h = harness(t, 'table'), oldTables = h.last('tables'), oldAreas = h.last('areas'); h.switchShop()
  oldTables.resolve([table()]); oldAreas.resolve([area()]); await tick(); assert.equal(h.page.rows.length, 0)
  h.last('tables').resolve([{ ...table('64', 'B01'), shopId: '4' }]); h.last('areas').resolve([]); await tick(); assert.equal(h.page.rows[0].tableNo, 'B01')
})

test('production config adapters send whitelisted original targets and discard create QR token', async () => {
  const h = apiHarness(); h.configureShopContext({ ...scope(), mode: 'SHOP', optionsState: 'READY' })
  const list = h.api.tableConfig.list(); assert.equal(h.requests[0].url, '/admin/table/config/list?shopId=3'); h.requests[0].reply([table()]); await list
  const create = h.api.tableConfig.create({ tableNo: 'A01', seats: 4, areaId: null, shopId: 'FOREIGN', qrToken: 'INJECT' })
  assert.deepEqual(JSON.parse(h.requests[1].options.body), { shopId: '3', tableNo: 'A01', seats: 4, areaId: null }); h.requests[1].reply({ tableId: '60', tableNo: 'A01', qrToken: 'SECRET' }); assert.deepEqual(plain(await create), { tableId: '60', tableNo: 'A01' })
  const get = h.api.skuStock.view('51'); assert.equal(h.requests[2].url, '/admin/sku/51/stock'); h.requests[2].reply(stock()); await get
  const put = h.api.skuStock.set('51', '2026-12-04', { totalQty: 0, version: 4, soldQty: 0 }); assert.equal(h.requests[3].url, '/admin/sku/51/stock?stockDate=2026-12-04'); assert.deepEqual(JSON.parse(h.requests[3].options.body), { totalQty: 0, version: 4 }); h.requests[3].reply(stock('51', 0, 5)); await put
})

test('configuration data and journals keep object scope and never expose extra table fields', () => {
  const s = scope(), saved = storage(), journal = configuration.configurationJournal(s, 'table-config', '', saved)
  journal.save({ kind: 'CREATE', tableNo: 'A01' })
  assert.throws(() => configuration.configurationJournal(s, 'table-config', '', saved).save({ kind: 'CREATE', tableNo: 'A02' }), /原配置请求/)
  assert.equal(journal.read().body.tableNo, 'A01')
  assert.equal(configuration.configurationJournal({ ...s, shopId: '4' }, 'table-config', '', saved).read(), null)
  assert.equal(configuration.configurationJournal({ ...s, actorId: '9' }, 'table-config', '', saved).read(), null)
  assert(!('qrToken' in configuration.tableConfigurationRows([{ ...table(), qrToken: 'secret' }], s)[0]))
  assert.throws(() => configuration.tableConfigurationRows([{ ...table(), shopId: '4' }], s))
  assert.throws(() => configuration.stockSkus({ ...detail(), skus: [{ ...detail().skus[0], dishId: '41' }] }, s, '40'))
})
