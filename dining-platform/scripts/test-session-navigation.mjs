import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { ref, computed } from 'vue'
import { createPinia, setActivePinia, defineStore } from 'pinia'
import { createRouter, createMemoryHistory } from 'vue-router'

const read = path => fs.readFileSync(new URL('../' + path, import.meta.url), 'utf8')
const strip = source => source.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '')
const superUser = { userId: 1, superAdmin: true, permissions: [] }
function harness({ token = 'existing-session', me = superUser, restore } = {}) {
  setActivePinia(createPinia())
  const ctx = { ref, computed, defineStore, createRouter, createWebHistory: createMemoryHistory,
    getToken: () => token, setToken: value => { token = value }, getStoredUsername: () => 'test', setStoredUsername() {},
    authApi: { me: restore || (async () => me), login: async () => ({ ...me, token: 'new-session' }), logout() { token = '' } },
    MENU: [{ code: 'merchant:view', path: '/dashboard' }, { code: 'bill:view', path: '/bills' }],
    dashboardRoutes: [{ path: '/dashboard', name: 'dashboard', component: {}, meta: { code: 'merchant:view' } }],
    billsRoutes: [{ path: '/bills', name: 'bills', component: {}, meta: { code: 'bill:view' } }],
    merchantsRoutes: [], onboardingRoutes: [], plansRoutes: [], logsRoutes: [], exceptionRoutes: [], document: { title: '' },
  }
  vm.createContext(ctx)
  if (fs.existsSync(new URL('../src/router/returnPath.js', import.meta.url))) {
    vm.runInContext(read('src/router/returnPath.js').replaceAll('export function', 'function'), ctx)
  }
  vm.runInContext(strip(read('src/stores/auth.js')).replace('export const ', 'const ') + '\nglobalThis.auth=useAuthStore()', ctx)
  vm.runInContext(strip(read('src/router/index.js')).replace(/\(\) => import\([^)]*\)/g, '({})').replace('export default router', 'globalThis.router=router'), ctx)
  return { auth: ctx.auth, router: ctx.router, async login() {
    await ctx.auth.login('test', 'test-only')
    ctx.route = ctx.router.currentRoute.value
    const statements = read('src/pages/login/index.vue').match(/    const redirect =[^\n]+\n    (?:await )?router\.replace\([^\n]+/)[0]
    vm.runInContext(statements.replace(/(?:await )?router\.replace\(/, 'globalThis.navigation=router.replace('), ctx)
    await ctx.navigation
  } }
}

for (const path of ['/', '/old-bookmark']) {
  test(`cold super session ${path} restores before choosing home`, async () => {
    const h = harness(); await h.router.push(path)
    assert.equal(h.auth.isSuper, true); assert.equal(h.router.currentRoute.value.path, '/dashboard')
  })
  test(`fresh visit ${path} then login reaches allowed home`, async () => {
    const h = harness({ token: '' }); await h.router.push(path); await h.login()
    assert.equal(h.router.currentRoute.value.path, '/dashboard')
  })
}
test('normal login preserves a permitted deep link and query', async () => {
  const h = harness({ token: '' }); await h.router.push('/bills?month=2026-12'); await h.login()
  assert.equal(h.router.currentRoute.value.fullPath, '/bills?month=2026-12')
})
for (const destination of ['/no-permission', '/session-unavailable', '/login?redirect=/bills', '//outside.invalid', '/\\outside.invalid']) {
  test(`login does not return to error/login/unsafe destination ${destination}`, async () => {
    const h = harness({ token: '' }); await h.router.push({ path: '/login', query: { redirect: destination } }); await h.login()
    assert.equal(h.router.currentRoute.value.path, '/dashboard')
  })
}
test('limited account gets first permitted menu, and denied deep link remains denied', async () => {
  const h = harness({ me: { userId: 2, permissions: ['bill:view'], superAdmin: false } })
  await h.router.push('/'); assert.equal(h.router.currentRoute.value.path, '/bills')
  await h.router.push('/dashboard'); assert.equal(h.router.currentRoute.value.path, '/no-permission')
  assert.equal(h.router.currentRoute.value.query.from, '/dashboard')
})
test('confirmed zero-permission account stays on denial without loop', async () => {
  const h = harness({ me: { userId: 3, permissions: [], superAdmin: false } })
  await h.router.push('/'); assert.equal(h.router.currentRoute.value.path, '/no-permission')
})
test('stale denial URL recovers for a permitted account', async () => {
  const h = harness(); await h.router.push('/no-permission?from=/bills')
  assert.equal(h.router.currentRoute.value.path, '/bills')
})
test('cold restore failure exposes retry and preserves intended destination', async () => {
  let failed = true
  const h = harness({ restore: async () => { if (failed) throw Error('offline'); return superUser } })
  await h.router.push('/'); assert.equal(h.router.currentRoute.value.path, '/session-unavailable')
  assert.equal(h.router.currentRoute.value.query.from, '/')
  failed = false; assert.equal(await h.auth.ensureRestored(), true)
  await h.router.push('/'); assert.equal(h.router.currentRoute.value.path, '/dashboard')
})
