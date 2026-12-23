import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { parse, compileTemplate, compileScript } from '@vue/compiler-sfc'

const read = path => fs.readFileSync(new URL('../' + path, import.meta.url), 'utf8')
const plain = value => JSON.parse(JSON.stringify(value))
const strip = text => text.replace(/^import .*$/gm, '').replace(/^export /gm, '')
function storage() {
  const data = new Map()
  return { data, getItem: key => data.get(key) ?? null, setItem: (key, value) => data.set(key, value), removeItem: key => data.delete(key) }
}
async function page(kind, options = {}) {
  const file = `src/pages/homeBlock/${kind === 'desktop' ? 'HomeBlockPage' : 'HomeBlockEditPage'}.vue`
  const source = read(file), mounted = [], unmounted = [], guards = [], notices = [], requests = []
  const route = Vue.reactive({ params: { id: 'B1' } }), shops = Vue.reactive({ tenantId: 'T', actorId: 'A', selection: { shopId: 'S' } })
  const store = options.storage || storage(), identity = JSON.stringify(shops)
  let alive = true, backs = 0
  const ctx = vm.createContext({ ...Vue, onMounted: fn => mounted.push(fn), onBeforeUnmount: fn => unmounted.push(fn),
    onBeforeRouteLeave: fn => guards.push(fn), useRoute: () => route, useRouter: () => ({ back: () => backs++ }),
    useUiStore: () => ({ form: kind === 'desktop' ? 'desktop' : 'mobile' }),
    useToastStore: () => ({ success: text => notices.push(text) }),
    useShopContextStore: () => Object.assign(shops, { registerSwitchGuard: fn => { guards.push(fn); return () => {} } }),
    useContextLifetime: () => () => alive && identity === JSON.stringify({ tenantId: shops.tenantId, actorId: shops.actorId, selection: shops.selection }),
    localStorage: store, window: { matchMedia: () => ({ matches: false, addEventListener() {}, removeEventListener() {} }) },
    api: { homeBlock: {
      list: async () => plain(options.rows || [{ id: 'B1', name: '首块', type: 'banner', enabled: true, seq: 1 }, { id: 'B2', name: '次块', type: 'banner', enabled: true, seq: 2 }]),
      save: payload => new Promise((resolve, reject) => requests.push({ payload, sent: plain(payload), resolve, reject })),
    } },
  })
  const helperPath = new URL('../src/utils/homeBlockRevision.js', import.meta.url)
  if (fs.existsSync(helperPath)) vm.runInContext(strip(fs.readFileSync(helperPath, 'utf8')), ctx)
  const expose = kind === 'desktop' ? 'blocks,dirty,saving,error,saveOrder,toggleEnabled,move,draftKey' : 'block,saving,error,save,draftKey'
  const optional = 'checkSaved,checking,unresolved'.split(',').map(name => `${name}: typeof ${name} === 'undefined' ? null : ${name}`).join(',')
  vm.runInContext(strip(parse(source).descriptor.scriptSetup.content) + `\nglobalThis.page = {${expose},${optional}, markEdited: typeof markEdited === 'function' ? markEdited : null, dirtyState: typeof dirty === 'undefined' ? null : dirty};`, ctx)
  for (const fn of mounted) await fn()
  const p = ctx.page
  return { p, ctx, source, store, route, shops, guards, notices, requests, backs: () => backs, unmount: () => { alive = false; unmounted.forEach(fn => fn()) },
    row: () => kind === 'desktop' ? p.blocks.value[0] : p.block.value,
    editName(value) { this.row().name = value; if (p.markEdited) p.markEdited(); else if (p.dirty) p.dirty.value = true },
    save: () => kind === 'desktop' ? p.saveOrder() : p.save(),
  }
}

for (const kind of ['desktop', 'mobile']) {
  test(`F04 ${kind}: normal save clears only its frozen payload`, async () => {
    const h = await page(kind)
    assert.equal(h.store.data.size, 0, 'server hydration is not a dirty user edit')
    h.editName('已改标题'); const save = h.save()
    assert.equal(Object.isFrozen(h.requests[0].payload), true)
    assert.equal(Object.isFrozen(h.requests[0].payload.blocks[0]), true)
    assert.ok(h.guards.every(guard => guard() === false), 'in-flight save blocks leave and shop switch')
    h.requests[0].resolve({ ok: true }); await save
    assert.equal(h.p.dirtyState.value, false); assert.equal(h.store.data.size, 0)
    assert.equal(h.backs(), kind === 'mobile' ? 1 : 0)
    h.unmount()
  })
  test(`F04 ${kind}: new enable edit stays dirty without mutating API payload`, async () => {
    const h = await page(kind); h.editName('提交标题'); const save = h.save()
    if (kind === 'desktop') h.p.toggleEnabled(h.row(), false)
    else { h.row().enabled = false; h.p.markEdited() }
    assert.equal(h.requests[0].payload.blocks[0].enabled, true)
    h.requests[0].resolve({ ok: true }); await save
    assert.equal(h.row().enabled, false); assert.equal(h.p.dirtyState.value, true)
    assert.ok(h.store.getItem(h.p.draftKey)); assert.equal(h.backs(), 0)
    h.unmount()
  })
  test(`F04 ${kind}: request failure preserves draft and never reports success`, async () => {
    const h = await page(kind); h.editName('不能丢'); const save = h.save()
    h.requests[0].reject(new Error('网络中断')); await save
    assert.equal(h.p.dirtyState.value, true); assert.ok(h.store.getItem(h.p.draftKey))
    assert.equal(h.notices.length, 0); assert.equal(h.backs(), 0); assert.equal(h.p.unresolved.value, true)
    assert.match(h.p.error.value, /核对/); h.unmount()
  })
  for (const change of ['shop', 'actor', 'unmount', 'object']) {
    test(`F04 ${kind}: delayed receipt after ${change} cannot clear or navigate`, async () => {
      const h = await page(kind); h.editName('原上下文'); const save = h.save()
      if (change === 'shop') h.shops.selection.shopId = 'S2'
      if (change === 'actor') h.shops.actorId = 'A2'
      if (change === 'unmount') h.unmount()
      if (change === 'object') { h.row().id = 'other'; if (kind === 'mobile') h.route.params.id = 'other' }
      const persisted = h.store.getItem(h.p.draftKey)
      h.requests[0].resolve({ ok: true }); await save
      assert.equal(h.p.dirtyState.value, true); assert.equal(h.store.getItem(h.p.draftKey), persisted)
      assert.equal(h.notices.length, 0); assert.equal(h.backs(), 0)
      h.unmount()
    })
  }
  test(`F04 ${kind}: persisted new input restores dirty and a second explicit save clears it`, async () => {
    const first = await page(kind); first.editName('重新进入后恢复'); first.unmount()
    const h = await page(kind, { storage: first.store })
    assert.equal(h.row().name, '重新进入后恢复'); assert.equal(h.p.dirtyState.value, true)
    const save = h.save(); h.requests[0].resolve({ ok: true }); await save
    assert.equal(h.p.dirtyState.value, false); assert.equal(h.store.data.size, 0); h.unmount()
  })
  test(`F04 ${kind}: storage write failure keeps dirty, warns, and prevents leaving`, async () => {
    const store = storage(), h = await page(kind, { storage: store })
    store.setItem = () => { throw new Error('quota') }
    h.editName('尚在内存')
    assert.equal(h.p.dirtyState.value, true); assert.match(h.p.error.value, /草稿保存失败/)
    assert.ok(h.guards.every(guard => guard() === false)); h.unmount()
  })
  test(`F04 ${kind}: storage removal failure keeps page and recoverable draft`, async () => {
    const store = storage(), h = await page(kind, { storage: store }); h.editName('待清理')
    store.removeItem = () => { throw new Error('denied') }
    const save = h.save(); h.requests[0].resolve({ ok: true }); await save
    assert.equal(h.p.dirtyState.value, true); assert.ok(store.getItem(h.p.draftKey))
    assert.equal(h.backs(), 0); assert.match(h.p.error.value, /服务器已保存.*清理失败/); h.unmount()
  })
  test(`F04 ${kind}: unknown result queries original fields and preserves newer input`, async () => {
    const h = await page(kind); h.editName('已发出'); const save = h.save()
    h.editName('较新本地输入'); h.requests[0].reject(new Error('timeout')); await save
    h.ctx.api.homeBlock.list = async () => plain(h.requests[0].sent.blocks)
    await h.p.checkSaved()
    assert.equal(h.row().name, '较新本地输入'); assert.equal(h.p.dirtyState.value, true)
    assert.equal(h.backs(), 0); assert.equal(h.p.unresolved.value, false)
    assert.match(h.notices.at(-1), /仍有新修改/); h.unmount()
  })
  test(`F04 ${kind}: query mismatch cannot report all submitted blocks saved`, async () => {
    const h = await page(kind); h.editName('提交'); const save = h.save()
    h.requests[0].reject(new Error('timeout')); await save
    await h.p.checkSaved()
    assert.equal(h.p.dirtyState.value, true); assert.equal(h.notices.length, 0)
    assert.equal(h.backs(), 0); assert.match(h.p.error.value, /不一致/); h.unmount()
  })
}

test('F04 desktop: reordering while saving is a new revision and does not mutate submitted order', async () => {
  const h = await page('desktop'); h.editName('提交'); const save = h.save()
  h.p.move(0, 1)
  assert.deepEqual(plain(h.requests[0].payload.blocks.map(block => block.id)), ['B1', 'B2'])
  assert.deepEqual(plain(h.requests[0].payload.blocks.map(block => block.seq)), [1, 2])
  h.requests[0].resolve({ ok: true }); await save
  assert.equal(h.p.blocks.value[0].id, 'B2'); assert.equal(h.p.dirtyState.value, true)
  assert.ok(h.store.getItem(h.p.draftKey)); h.unmount()
})

test('F04 both actual templates bind all user edits to the revision functions', () => {
  for (const name of ['HomeBlockPage', 'HomeBlockEditPage']) {
    const descriptor = parse(read(`src/pages/homeBlock/${name}.vue`)).descriptor
    const script = compileScript(descriptor, { id: 'audit-f04' })
    const result = compileTemplate({ id: 'audit-f04', source: descriptor.template.content, filename: name + '.vue', compilerOptions: { bindingMetadata: script.bindings } })
    assert.deepEqual(result.errors, [])
    if (name === 'HomeBlockPage') {
      assert.match(result.code, /onInput: \$setup\.markEdited/)
      assert.match(result.code, /\$setup\.toggleEnabled\(b, \$event\)/)
      assert.match(result.code, /\$setup\.move\(i, -1\)/)
      assert.match(result.code, /\$setup\.move\(i, 1\)/)
    } else {
      assert.match(result.code, /"onUpdate:modelValue": \[[\s\S]*?block\.name[\s\S]*?\$setup\.markEdited/)
      assert.match(result.code, /"onUpdate:modelValue": \[[\s\S]*?block\.enabled[\s\S]*?\$setup\.markEdited/)
    }
    assert.match(result.code, /onClick: \$setup\.checkSaved/)
  }
})

function compiledNodes(h) {
  const descriptor = parse(h.source).descriptor, bindings = compileScript(descriptor, { id: 'event-f04' }).bindings
  const result = compileTemplate({ id: 'event-f04', source: descriptor.template.content, filename: 'F04.vue', compilerOptions: { bindingMetadata: bindings } })
  assert.deepEqual(result.errors, [])
  h.ctx.Vue = Vue
  vm.runInContext('{'+result.code.replace(/import \{([\s\S]*?)\} from "vue"/g, (_, names) => `const {${names.replaceAll(' as ', ': ')}}=Vue`).replace('export function render', 'function render')+';globalThis.render=render;}', h.ctx)
  vm.runInContext(`globalThis.view = proxyRefs({${Object.keys(bindings).map(name => `${name}: typeof ${name} === 'undefined' ? {name: '${name}'} : ${name}`).join(',')}})`, h.ctx)
  const nodes = []
  function visit(node) {
    if (!node || typeof node !== 'object') return
    if (Array.isArray(node)) { node.forEach(visit); return }
    nodes.push(node)
    if (Array.isArray(node.children)) node.children.forEach(visit)
    else if (typeof node.children?.default === 'function') visit(node.children.default())
  }
  visit(vm.runInContext('render({}, [], {}, view)', h.ctx))
  return nodes
}
function emit(handler, value) { for (const fn of Array.isArray(handler) ? handler : [handler]) fn(value) }
for (const kind of ['desktop', 'mobile']) {
  test(`F04 ${kind}: compiled parent input and switch events reach actual revision handling`, async () => {
    const h = await page(kind), nodes = compiledNodes(h)
    const title = nodes.find(node => kind === 'desktop' ? node.type === 'input' && node.props?.class === 'hb__input' && node.props?.onInput : node.props?.label === '区块标题')
    assert.ok(title)
    emit(title.props['onUpdate:modelValue'], '第一次实际事件')
    if (title.props.onInput) emit(title.props.onInput)
    assert.equal(h.p.dirtyState.value, true)
    const save = h.save()
    const toggle = nodes.find(node => node.type?.name === 'UiSwitch')
    assert.ok(toggle); emit(toggle.props['onUpdate:modelValue'], false)
    h.requests[0].resolve({ ok: true }); await save
    assert.equal(h.requests[0].sent.blocks[0].enabled, true)
    assert.equal(h.row().enabled, false); assert.equal(h.p.dirtyState.value, true)
    assert.equal(h.backs(), 0); h.unmount()
  })
}

for (const kind of ['desktop', 'mobile']) {
  test(`F04 ${kind}: delayed success retains later title and a recoverable draft`, async () => {
    const h = await page(kind)
    h.editName('本次提交'); const pending = h.save()
    h.editName('保存中的新输入')
    assert.equal(h.requests[0].sent.blocks[0].name, '本次提交')
    h.requests[0].resolve({ ok: true }); await pending
    assert.equal(h.row().name, '保存中的新输入')
    assert.ok(h.store.getItem(h.p.draftKey), 'newer draft must remain persisted')
    assert.equal(h.backs(), 0, 'must not navigate away from newer edits')
    assert.equal(h.p.dirtyState?.value, true)
    assert.match(h.notices.at(-1), /仍有.*修改|仍有.*保存/)
    if (kind === 'desktop') {
      const status = compiledNodes(h).find(node => node.props?.role === 'status')
      assert.match(status?.children, /已保存提交版本，当前仍有未保存修改/)
    }
    const retry = h.save(); assert.equal(h.requests[1].sent.blocks[0].name, '保存中的新输入')
    h.requests[1].resolve({ ok: true }); await retry
    assert.equal(h.store.getItem(h.p.draftKey), null)
    assert.equal(h.p.dirtyState.value, false)
    assert.equal(h.backs(), kind === 'mobile' ? 1 : 0)
    h.unmount()
  })
}

const visibleSaveStatus = h => compiledNodes(h).find(node=>node.props?.class==='hbe__save-status')?.children
test('AD015 F04 actual mobile template persistently distinguishes server saved dirty saving newer saved and restored draft',async()=>{
  const h=await page('mobile');assert.match(visibleSaveStatus(h),/服务器已保存/)
  const title=compiledNodes(h).find(node=>node.props?.label==='区块标题');emit(title.props['onUpdate:modelValue'],'r1');assert.match(visibleSaveStatus(h),/未保存修改/)
  const saving=h.save();assert.match(visibleSaveStatus(h),/正在保存提交版本/);emit(title.props['onUpdate:modelValue'],'r2');h.requests[0].resolve({ok:true});await saving
  assert.equal(h.row().name,'r2');assert.equal(h.backs(),0);assert.match(visibleSaveStatus(h),/已保存提交版本，当前仍有未保存修改/);assert.equal(compiledNodes(h).find(node=>node.props?.class==='hbe__save-status').props.role,'status')
  const restored=await page('mobile',{storage:h.store});assert.equal(restored.row().name,'r2');assert.match(visibleSaveStatus(restored),/未保存修改/)
  const second=restored.save();restored.requests[0].resolve({ok:true});await second;assert.equal(restored.p.dirtyState.value,false);assert.match(visibleSaveStatus(restored),/当前修改已保存/);assert.equal(restored.backs(),1);h.unmount();restored.unmount()
})
test('AD015 F04 actual mobile failed save shows unknown state and cannot claim current edits saved',async()=>{
  const h=await page('mobile');h.editName('待保存');const sending=h.save();h.requests[0].reject(Error('lost'));await sending
  assert.match(visibleSaveStatus(h),/保存结果待核对/);assert.equal(h.p.dirtyState.value,true);assert.equal(h.backs(),0);assert.equal(h.store.data.size,1);h.unmount()
})
