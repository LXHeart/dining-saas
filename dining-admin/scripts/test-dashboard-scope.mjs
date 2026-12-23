import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'

// Runs the production request adapter and Dashboard setup; IO/framework hooks only are replaced.
// This is developer regression coverage, not independent QA or browser evidence.
const source = fs.readFileSync(new URL('../src/api/index.js', import.meta.url), 'utf8')
  .replace(/^import .*$/gm, '')
  .replaceAll('import.meta.env', '({ VITE_USE_MOCK: "false", VITE_API_BASE: "" })')
  .replace(/\bexport (?=(const|function|class)\b)/g, '')
  .replace(/^export default api\s*$/gm, '')
  + '\nglobalThis.sut = { api, setToken, resetShopCache, configureShopContext };'
const setup = fs.readFileSync(new URL('../src/pages/dashboard/DashboardPage.vue', import.meta.url), 'utf8')
  .match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
function harness({ mode = 'SET', report = false } = {}) {
  const requests = [], storage = new Map(), timers = new Map()
  let timerId = 0
  class ChinaClock extends Date { static now() { return Date.parse('2026-11-08T23:30:00Z') } }
  const perm = { shopScope: { mode }, can: code => code !== 'report:view' || report }
  const ctx = { URLSearchParams, AbortController, Date: ChinaClock,
    setTimeout: f => { timers.set(++timerId, f); return timerId }, clearTimeout: id => timers.delete(id),
    localStorage: { getItem: k => storage.get(k) ?? null, setItem: (k,v) => storage.set(k,v), removeItem: k => storage.delete(k) },
    window: { location: { pathname: '/dashboard', href: '' } },
    fetch: (url, options) => new Promise((resolve, reject) => requests.push({ url, options, reject,
      reply: data => resolve({ status: 200, json: async () => ({ code: 0, data }) }),
      refuse: code => resolve({ status: 200, json: async () => ({ code, msg: 'denied' }) }),
    })),
    ref: value => ({ value }), computed: fn => ({ get value() { return fn() } }),
    onMounted() {}, onBeforeUnmount() {}, watch() {},
    useShopContextStore: () => ({selection:{mode:'ALL_AUTHORIZED'},label:'全部授权门店'}), usePermissionStore: () => perm, useToastStore: () => ({ info() {} }), useBreakpoint: () => ({ form: { value: 'desktop' } }),
    PERM: { MEMBER: 'member:view', RECONCILE: 'report:view' },
  }
  vm.createContext(Object.assign(ctx, { createCouponApi, createCouponTransport })); vm.runInContext(source, ctx)
  vm.runInContext(`{ ${setup}\nglobalThis.page = { load, range, loading, error, overview, trend, issues, issuesMessage }; }`, ctx)
  const rawSetToken=ctx.sut.setToken
  ctx.sut.setToken=token=>{rawSetToken(token);ctx.sut.configureShopContext({tenantId:'1',actorId:token,mode:'ALL_AUTHORIZED',optionsState:'READY'})}
  ctx.sut.setToken('A')
  return { ...ctx.sut, page: ctx.page, requests, perm }
}
const data = (amount = 900, members = null) => ({ cards: { payAmount: amount, orderCount: 1, avgOrderAmount: amount, newMemberCount: members },
  trend: [{ date: '2026-11-09', payAmount: amount }], top5Dishes: [], restrictedMetrics: members === null ? ['NEW_MEMBER_COUNT'] : [] })
let count = 0
function pass(name) { count++; console.log(`PASS ${name}`) }
for (const role of [{ mode: 'SET', report: false }, { mode: 'SET', report: true }, { mode: 'ALL', report: false }]) {
  const h = harness(role), p = h.page.load()
  assert.equal(h.requests.length, 1, 'authorized overview must not depend on whole-tenant reconciliation')
  h.requests[0].reply(data()); await p
  assert.equal(h.page.error.value, ''); assert.equal(h.page.overview.value.revenue, 9)
  assert.equal(h.page.overview.value.newMembers, null); assert.equal(h.page.overview.value.revenueDelta, null)
  assert.equal(h.page.issuesMessage.value, '当前范围不可查看主体对账')
  pass(`overview independent of check ${JSON.stringify(role)}`)
}
{
  const h = harness({ mode: 'ALL', report: true }), p = h.page.load()
  h.requests.find(r => r.url.includes('/check')).refuse(2003)
  h.requests.find(r => r.url.includes('/overview')).reply(data(1234, 0)); await p
  assert.equal(h.page.error.value, ''); assert.equal(h.page.overview.value.newMembers, 0)
  assert.equal(h.page.issuesMessage.value, '当前范围不可查看主体对账'); pass('check rejection preserves valid overview and true zero')
}
{
  const h = harness(), old = h.page.load(); h.page.range.value = '7d'; const latest = h.page.load()
  assert.equal(h.requests.length, 2)
  const first = new URL(h.requests[0].url, 'http://local'), second = new URL(h.requests[1].url, 'http://local')
  assert.equal(first.searchParams.get('date'), '2026-11-09', 'China day must not follow UTC/browser date')
  assert.equal(first.searchParams.get('rangeDays'), '1'); assert.equal(second.searchParams.get('rangeDays'), '7')
  assert.equal(second.searchParams.get('trendDays'), '7')
  h.requests[1].reply(data(7000)); await latest; h.requests[0].reply(data(1000)); await old
  assert.equal(h.page.overview.value.revenue, 70); assert.equal(h.page.loading.value, false)
  pass('date/window request and late old range cannot overwrite latest data')
}
{
  const h = harness(); h.page.range.value = 'yesterday'; const p = h.page.load()
  assert.equal(new URL(h.requests[0].url, 'http://local').searchParams.get('date'), '2026-11-08')
  h.requests[0].reply(data()); await p; h.page.range.value = '7d'; const failed = h.page.load()
  h.requests[1].reject(new Error('offline')); await failed
  assert.equal(h.page.overview.value, null); assert.match(h.page.error.value, /加载失败/)
  assert.equal(h.page.trend.value.length, 0); pass('new range failure never relabels stale values as current')
}
{
  const h = harness(); const first = h.api.dashboard.overview(); h.requests[0].reply(data()); await first
  const cached = h.api.dashboard.overview(); h.setToken('B')
  await assert.rejects(cached, e => e.code === 4090); pass('cached overview consumer rechecks identity after microtask')
}
{
  const h = harness(), old = h.api.dashboard.overview(); h.setToken('B'); const fresh = h.api.dashboard.overview()
  h.requests[1].reply(data(2000)); await fresh; h.requests[0].reply(data(1000))
  await assert.rejects(old); const again = await h.api.dashboard.overview()
  assert.equal(again.revenue, 20); assert.equal(h.requests.length, 2); pass('late old identity response cannot invalidate replacement cache')
}
{
  const h = harness()
  h.configureShopContext({tenantId:'1',actorId:'A',mode:'SHOP',shopId:'101',optionsState:'READY'})
  const pending = h.api.table.settlement()
  assert.equal(h.requests.length, 1)
  assert.equal(new URL(h.requests[0].url, 'http://local').searchParams.get('shopId'), '101')
  h.requests[0].reply({ date: '2026-11-09', shopId: '101', restrictedMetrics: ['TENANT_DAILY_CHECK'], checkResult: 'OK', payAmount: 100, refundAmount: 10, netAmount: 90 })
  const summary = await pending
  assert.equal(summary.restrictedMetrics[0], 'TENANT_DAILY_CHECK')
  assert.equal(summary.checkResult, 'OK'); pass('daily settle preserves restricted whole-tenant metric alongside local OK')
}
console.log(`${count} dashboard regressions passed`)
