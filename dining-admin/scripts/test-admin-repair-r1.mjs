import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import * as Vue from 'vue'
import { parse, compileTemplate } from '@vue/compiler-sfc'
import { renderToString } from '@vue/server-renderer'
import { readPage, collectPages } from '../src/utils/pagination.js'
import { refundState, storedRefundState, storedRefundSegmentText } from '../src/utils/refundState.js'
import { createDishSaleOperation } from '../src/utils/dishSaleOperation.js'

const read = file => fs.readFileSync(new URL('../' + file, import.meta.url), 'utf8')
const strip = source => source.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '')
  .replaceAll('import.meta.env', '({VITE_USE_MOCK:"false",VITE_API_BASE:""})').replace(/\bexport (?=(?:const|function|class|async function)\b)/g, '').replace(/^export default .*$/gm, '')
const script = file => strip(parse(read(file)).descriptor.scriptSetup.content)
const tick = async () => { for (let i = 0; i < 35; i++) await Promise.resolve() }
const page = (records, total = records.length, number = 1, pageSize = 100) => ({ records, total, page: number, pageSize })
const storage = () => { const data = new Map(); return { data, getItem: key => data.get(key) ?? null, setItem: (key, value) => data.set(key, value), removeItem: key => data.delete(key) } }
function harness(extra = {}) {
  const requests = [], mounted = [], unmount = []
  const context = vm.createContext({ ...Vue, createCouponApi, createCouponTransport, readPage, collectPages, refundState, storedRefundState, storedRefundSegmentText, createDishSaleOperation,
    URLSearchParams, AbortController, Date, console, setTimeout, clearTimeout, localStorage: storage(), sessionStorage: storage(),
    onMounted: fn => mounted.push(fn), onBeforeUnmount: fn => unmount.push(fn),
    window: { location: { pathname: '/dish', href: '' } },
    fetch: (url, options) => new Promise((resolve, reject) => requests.push({ url, options, reject, reply: data => resolve({ status: 200, ok: true, json: async () => ({ code: 0, data }) }) })), ...extra })
  vm.runInContext(strip(read('src/composables/useCandidateLoad.js')), context)
  return { context, requests, mounted, unmount, load(file, expose) { vm.runInContext(`{${script(file)}\nglobalThis.page = {${expose}}}`, context); return context.page } }
}
function apiHarness() {
  const h = harness()
  vm.runInContext(strip(read('src/api/index.js')) + '\nglobalThis.sut={api,setToken,configureShopContext}', h.context)
  h.context.sut.setToken('A'); h.context.sut.configureShopContext({ tenantId: 'T', actorId: '1', shopId: 'S', mode: 'SHOP', optionsState: 'READY' })
  return { ...h, ...h.context.sut }
}
const cats = [{ id: '90071992547409931', name: '热菜' }, { id: '90071992547409932', name: '热菜' }, { id: 'C-all', name: '全部' }]
test('AD002 exact category IDs survive duplicate names, a real 全部, clearing and later pages', async () => {
  const h = apiHarness()
  for (const id of [cats[1].id, 'C-all', '']) {
    const pending = h.api.dish.page({ categoryId: id, page: 3, pageSize: 20, keyword: '晚', saleState: 'sold_out' })
    const categories = h.api.dish.categories()
    h.requests.at(-1).reply(cats); await tick()
    const request = h.requests.at(-1), url = new URL(request.url, 'http://local')
    assert.equal(url.searchParams.get('categoryId'), id || null); assert.equal(url.searchParams.get('page'), '3')
    assert.equal(url.searchParams.get('keyword'), '晚'); assert.equal(url.searchParams.get('saleState'), 'sold_out')
    request.reply(page([{ id: 'D41', categoryId: id || cats[0].id, name: '晚菜', soldOut: 1, status: 1 }], 41, 3, 20))
    const result = await pending
    assert.equal(result.total, 41); assert.equal(result.records[0].categoryId, id || cats[0].id)
    assert.deepEqual(JSON.parse(JSON.stringify(await categories)), [{ id: '', name: '全部' }, ...cats])
  }
})
test('AD002 removed category and stale shop cannot issue a filtered list request', async () => {
  const h = apiHarness(), missing = h.api.dish.page({ categoryId: 'gone' })
  h.requests[0].reply(cats); await assert.rejects(missing, /分类已变化/); assert.equal(h.requests.length, 1)
  const old = h.api.dish.page({ categoryId: cats[1].id })
  h.configureShopContext({ tenantId: 'T', actorId: '1', shopId: 'B', mode: 'SHOP', optionsState: 'READY' })
  h.requests[1].reply(cats); await assert.rejects(old, error => error.code === 4090); assert.equal(h.requests.length, 2)
})
test('AD002 real DishPage watch sends the selected ID and clears back to page 1', async () => {
  const calls = [], h = harness({ useRoute: () => ({ query: {} }), useRouter: () => ({ push() {} }), usePermissionStore: () => ({ can: () => false }), useUiStore: () => ({}), useToastStore: () => ({}),
    useContextLifetime: () => () => true, PERM: { PRICE_EDIT: 'price' }, DISH_COLUMNS: [], api: { dish: {
      page: async params => { calls.push(params); return page([{ id: 'D' }], 41, params.page, 20) }, categories: async () => [{ id: '', name: '全部' }, ...cats],
    } } })
  const p = h.load('src/pages/dish/DishPage.vue', 'load,activeCategory,clearFilters,total,page,columns')
  p.activeCategory.value = cats[1].id; await Vue.nextTick(); await tick()
  assert.equal(calls.at(-1).categoryId, cats[1].id)
  await p.load(3); assert.equal(calls.at(-1).page, 3); assert.equal(p.total.value, 41)
  p.clearFilters(); await Vue.nextTick(); await tick()
  assert.equal(calls.at(-1).categoryId, ''); assert.equal(calls.at(-1).page, 1)
})
const success = { status: 1, executionPhase: 'COMPLETED', result: { refundNo: 'R' }, refundedAt: '2026-11-29T09:00:00', wxpayAmount: 100, channelStatus: 'SUCCESS' }
test('AD003 order legacy/missing evidence overrides old result and date; credible and local successes remain complete', () => {
  for (const channelStatus of ['LEGACY_UNVERIFIED', null, undefined]) {
    const state = refundState({ ...success, channelStatus })
    assert.equal(state.recorded, true); assert.equal(state.confirmed, false); assert.equal(state.needsReview, true); assert.match(state.title, /历史渠道待核实/)
  }
  assert.equal(refundState(success).confirmed, true)
  assert.equal(refundState({ ...success, wxpayAmount: 0, channelStatus: null }).confirmed, true)
  assert.match(refundState({ status: 0, executionPhase: 'CONFIRMED', channelStatus: 'ABNORMAL' }).title, /异常/)
  assert.match(refundState({ status: 0, executionPhase: 'CONFIRMED', channelStatus: 'PROCESSING' }).title, /处理中/)
})
test('AD003 stored parent and segments distinguish missing, processing, partial failure and confirmed success', () => {
  const done = { state: 'COMPLETED', status: 1, channelStatus: 'SUCCESS', segments: [{ seq: 1, status: 1, channelStatus: 'SUCCESS' }] }
  assert.equal(storedRefundState(done).terminal, true)
  for (const value of [{ ...done, channelStatus: 'LEGACY_UNVERIFIED' }, { ...done, segments: [{ status: null }] }, { ...done, segments: [] }, { state: 'COMPLETED', status: 1 }]) {
    assert.equal(storedRefundState(value).terminal, false); assert.match(storedRefundState(value).title, /历史渠道待核实/)
  }
  assert.equal(storedRefundSegmentText({ status: null }), '历史证据缺失')
  assert.equal(storedRefundSegmentText({ status: 0, channelStatus: 'ABNORMAL' }), '渠道异常，需处理')
  assert.equal(storedRefundSegmentText({ status: 0 }), '处理中')
  assert.equal(storedRefundSegmentText({ status: 1, channelStatus: 'SUCCESS' }), '已成功')
  assert.equal(storedRefundState({ status: 2, state: 'FAILED', channelStatus: 'CLOSED', segments: [...done.segments, { status: 2, channelStatus: 'CLOSED' }] }).terminal, true)
})
test('AD003 MemberPage retains historical request through query and restore, never replays; confirmed result clears only after query', async () => {
  let writes = 0, queries = 0, result = { status: 1, state: 'COMPLETED', channelStatus: 'LEGACY_UNVERIFIED', segments: [{ seq: 1, status: null }] }
  const h = harness({ useRoute: () => ({ query: {} }), useRouter: () => ({ replace: async () => {}, push: async () => {} }), getToken: () => 'A', usePermissionStore: () => ({ user: { id: '1', merchantId: 'T' }, can: () => true, shopScope: { mode: 'ALL' } }),
    api: { account: { memberList: async () => page([], 0), memberStoredRefund: async () => { writes++; return { data: result } }, memberStoredRefundResult: async () => { queries++; return result } } } })
  const intent = { requestId: 'original', memberId: 'M', refundAmount: 100, reason: '旧请求' }
  h.context.sessionStorage.setItem('dining_member_refund:T:1', JSON.stringify(intent))
  const p = h.load('src/pages/member/MemberPage.vue', 'restore,queryRefund,submitRefund,pending,outcome,resultText,unresolved')
  await p.restore(); assert.equal(queries, 1); assert.equal(p.unresolved.value, true); assert.match(p.resultText.value, /历史渠道待核实/)
  assert.equal(JSON.parse(h.context.sessionStorage.getItem('dining_member_refund:T:1')).queryOnly, true)
  assert.equal(JSON.parse(h.context.sessionStorage.getItem('dining_member_refund:T:1')).requestId, intent.requestId)
  await p.submitRefund(true); assert.equal(writes, 0)
  p.outcome.value = null
  h.context.api.account.memberStoredRefundResult = async () => { throw { code: 404 } }
  await p.restore(); await p.submitRefund(true); assert.equal(writes, 0); assert.equal(p.pending.value.queryOnly, true)
  h.context.api.account.memberStoredRefundResult = async () => { queries++; return result }
  result = { ...result, channelStatus: 'SUCCESS', segments: [{ seq: 1, status: 1, channelStatus: 'SUCCESS' }] }
  await p.queryRefund(); assert.equal(queries, 2); assert.equal(writes, 0); assert.equal(p.pending.value, null)
  assert.equal(h.context.sessionStorage.getItem('dining_member_refund:T:1'), null)
})
test('AD003 order finish and next actions cannot discard a legacy original operation', async () => {
  let clears = 0, writes = 0
  const h = harness({ useRoute: () => ({ params: { id: 'T1' }, query: {} }), useRouter: () => ({ replace() {} }),
    usePermissionStore: () => ({ user: { id: '1', merchantId: 'T' }, can: () => true }), useToastStore: () => ({}),
    useContextLifetime: () => () => true, useShopContextStore: () => ({ registerSwitchGuard: () => () => {} }), PERM: {},
    clearOperation: () => clears++, saveOperation() {}, api: { refund: { prepare: () => writes++ } } })
  const p = h.load('src/pages/table/RefundPage.vue', 'operation,finish,nextRefund,objectVerified,phaseVerified')
  p.operation.value = { plan: { ...success, channelStatus: 'LEGACY_UNVERIFIED' }, index: 0, requests: [{}, {}], completed: [] }
  p.objectVerified.value = true; p.phaseVerified.value = true
  await p.finish(); await p.nextRefund(); assert.equal(clears, 0); assert.equal(writes, 0); assert.equal(p.operation.value.index, 0)
})
test('AD009 batch boundary pauses requests, resumes later pages and preserves actual total beyond original ceiling', async () => {
  const calls = [], decisions = []
  const promise = collectPages(async ({ page: number, pageSize }) => { calls.push(number); return page([{ id: String(number) }], 3, number, pageSize) },
    { maxPages: 1, onContinue: progress => new Promise(resolve => decisions.push({ progress, resolve })) })
  await tick(); assert.deepEqual(calls, [1]); assert.equal(decisions[0].progress.total, 3)
  decisions[0].resolve(true); await tick(); assert.deepEqual(calls, [1, 2]); decisions[1].resolve(true)
  assert.deepEqual((await promise).map(row => row.id), ['1', '2', '3'])
  let cancelSeen
  await assert.rejects(collectPages(async () => page([{ id: '1' }], 10001), { maxPages: 1, onContinue: progress => { cancelSeen = progress; return false } }), /取消/)
  assert.equal(cancelSeen.total, 10001)
})
test('AD009 malformed/duplicate/changing pages stay errors; cancellation and changed identity stop before next request', async () => {
  await assert.rejects(collectPages(async ({ page: p }) => page([{ id: 'same' }], 2, p)), /列表已变化/)
  await assert.rejects(collectPages(async () => page([], 2)), /未完整/)
  await assert.rejects(collectPages(async ({ page: p }) => page([{ id: String(p) }], p + 1, p)), /列表已变化/)
  let calls = 0, active = true
  await assert.rejects(collectPages(async ({ page: p }) => { calls++; return page([{ id: String(p) }], 2, p) },
    { maxPages: 1, checkActive: () => { if (!active) throw Error('old identity') }, onContinue: () => { active = false; return true } }), /old identity/)
  assert.equal(calls, 1)
})
test('AD009 production continuation controller cancels without partial commit, restarts and selects final candidate', async () => {
  const h = harness(); let calls = [], result = null
  const controller = vm.runInContext('useCandidateLoad(() => true)', h.context)
  const task = async options => { result = await collectPages(async ({ page: p }) => { calls.push(p); return page([{ id: 'D' + p }], 3, p) }, { ...options, maxPages: 1 }) }
  let run = controller.run(task); await tick(); assert.equal(controller.state.value.phase, 'waiting'); assert.equal(result, null)
  controller.cancel(); await run; assert.equal(controller.state.value.phase, 'cancelled'); assert.equal(result, null); assert.deepEqual(calls, [1])
  run = controller.continueLoad(); await tick(); controller.continueLoad(); await tick(); controller.continueLoad(); await run
  assert.equal(controller.state.value.phase, 'done'); assert.deepEqual(calls, [1, 1, 2, 3]); assert.equal(result.find(row => row.id === 'D3').id, 'D3')
})
test('AD009 api price/menu consumers accept continuation and account find reaches its later target', async () => {
  for (const reader of ['price', 'menu', 'account']) {
    const h = apiHarness(), options = { maxPages: 1, onContinue: async () => true }
    const action = reader === 'price' ? h.api.price.list(options) : reader === 'menu' ? h.api.menu.dishes(options) : h.api.account.find('D2', options)
    if (reader !== 'account') { h.requests.find(r => r.url.includes('category')).reply(cats) }
    await tick(); h.requests.find(r => /\/list\?/.test(r.url) && !r.url.includes('category')).reply(page([{ id: 'D1', categoryId: cats[0].id, name: 'one', status: 1 }], 2, 1))
    await tick(); const second = h.requests.at(-1); assert.equal(new URL(second.url, 'http://local').searchParams.get('page'), '2')
    second.reply(page([{ id: 'D2', categoryId: cats[1].id, name: 'two', status: 1 }], 2, 2))
    const result = await action
    assert.equal(reader === 'account' ? result.id : result[1].id, 'D2')
    if (reader !== 'account') assert.equal(result[1].categoryId, cats[1].id)
  }
})
test('AD009 actual PricePage continues, searches and operates on a later candidate without submitting a price draft', async () => {
  const writes = [], calls = []; let priceSubmits = 0
  const h = harness({ useContextLifetime: () => () => true, useShopContextStore: () => ({ tenantId: 'T', actorId: '1', selection: { shopId: 'S' }, registerSwitchGuard: () => () => {} }),
    usePermissionStore: () => ({ can: () => true }), useToastStore: () => ({ success() {}, error() {}, info() {} }), useBatchStore: () => ({ enter() {} }), PERM: { PRICE_EDIT: 'price' },
    api: { price: { list: options => collectPages(async ({ page: p }) => { calls.push(p); return page([{ id: 'D' + p, name: '菜' + p, categoryId: String(p), category: '同名', price: 10, status: 'on_sale' }], 3, p) }, { ...options, maxPages: 1 }), submit: async () => { priceSubmits++ } },
      dish: { update: async (id, body) => { writes.push({ id, body }); return { id, status: body.status } } } } })
  const p = h.load('src/pages/price/PricePage.vue', 'candidates,dishes,rows,keyword,category,draft,toggleSoldOut')
  const action = h.mounted.at(-1)(); await tick(); assert.equal(p.dishes.value.length, 0); assert.deepEqual(calls, [1])
  p.candidates.continueLoad(); await tick(); p.candidates.continueLoad(); await action
  p.keyword.value = '菜3'; assert.equal(p.rows.value.length, 1); assert.equal(p.rows.value[0].id, 'D3')
  p.draft.value = { D3: '99.00' }; await p.toggleSoldOut(p.rows.value[0], true)
  assert.equal(writes.length, 1); assert.equal(writes[0].id, 'D3'); assert.equal(priceSubmits, 0); assert.equal(p.draft.value.D3, '99.00')
})
test('AD009 actual MoreSheet badge reads server sold-out total and ignores late results after a context switch', async () => {
  const params = []; let request, current = true
  const h = harness({ defineProps: () => Vue.reactive({ modelValue: false, badges: {} }), defineEmits: () => () => {},
    usePermissionStore: () => ({ more: [], can: permission => permission === 'price' }), useRoute: () => ({ path: '/dish' }), PERM: { PRICE_EDIT: 'price', KDS: 'kds' },
    captureContext: () => ({}), isCurrentContext: () => current, api: { dish: { page: input => { params.push(input); return new Promise(resolve => { request = resolve }) } } } })
  const p = h.load('src/layouts/partials/MoreSheet.vue', 'props,fetched')
  p.props.modelValue = true; await Vue.nextTick(); request(page([], 12001, 1, 1)); await tick()
  assert.equal(params[0].saleState, 'sold_out'); assert.equal(params[0].pageSize, 1); assert.equal(p.fetched.value.price, 12001)
  p.props.modelValue = false; await Vue.nextTick(); p.props.modelValue = true; await Vue.nextTick(); current = false; request(page([], 77, 1, 1)); await tick()
  assert.equal(p.fetched.value.price, undefined)
})
test('AD009 cancellation during a request queues a fresh retry and never commits the old partial result', async () => {
  const h = harness(), replies = [], commits = []
  const controller = vm.runInContext('useCandidateLoad(() => true)', h.context)
  const task = async options => { const rows = await collectPages(() => new Promise(resolve => replies.push(resolve)), options); commits.push(rows[0].id) }
  const action = controller.run(task); controller.cancel(); controller.continueLoad()
  assert.equal(replies.length, 1); replies[0](page([{ id: 'old' }], 1)); await tick()
  assert.equal(replies.length, 2); assert.deepEqual(commits, [])
  replies[1](page([{ id: 'new' }], 1)); await action; assert.deepEqual(commits, ['new']); assert.equal(controller.state.value.phase, 'done')
})
async function render(file, state) {
  const compiled = compileTemplate({ source: parse(read(file)).descriptor.template.content, filename: file, id: 'repair-r1' })
  assert.deepEqual(compiled.errors, [])
  const ctx = vm.createContext({ Vue })
  vm.runInContext(compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g, (_, names) => `const {${names.replaceAll(' as ', ': ')}}=Vue`).replace('export function render', 'function render') + '\nglobalThis.render=render', ctx)
  const component = { components: { UiButton: { template: '<button><slot /></button>' } }, setup: () => state, render: ctx.render }
  return renderToString(Vue.createSSRApp(component))
}
test('AD009 actual continuation template exposes continue/cancel and never labels partial results complete', async () => {
  for (const phase of ['waiting', 'loading', 'cancelled', 'error']) {
    const html = await render('src/components/ui/CandidateLoadStatus.vue', { state: { phase, loaded: 1, total: 3, error: 'offline' } })
    assert(!html.includes('加载完成'))
    if (phase === 'waiting') assert(html.includes('继续加载') && html.includes('取消加载'))
    if (phase === 'cancelled' || phase === 'error') assert(html.includes('重新加载') && html.includes('尚未完整'))
  }
})
