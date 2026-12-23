import { createCouponApi } from '../src/api/coupon.js'
import { createCouponTransport } from '../src/api/coupon-transport.js'
import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'

// Execute the actual API and Vue handlers; replace only browser/framework IO.
// This is developer regression coverage, not a browser or independent QA run.
const apiPath = new URL('../src/api/index.js', import.meta.url)
const apiSource = fs.readFileSync(apiPath, 'utf8')
  .replace(/^import .*$/gm, '')
  .replaceAll('import.meta.env', '({ VITE_USE_MOCK: "false", VITE_API_BASE: "" })')
  .replace(/\bexport (?=(const|function|class)\b)/g, '')
  .replace(/^export default api\s*$/gm, '')
  + '\nglobalThis.sut = { api, setToken, getToken };'

function harness(component) {
  const storage = new Map(), requests = [], navigation = []
  const perm = { resets: 0, resetLogin() { this.resets++ } }
  const context = {
    URLSearchParams, AbortController, setTimeout, clearTimeout,
    localStorage: {
      getItem: k => storage.get(k) ?? null,
      setItem: (k, v) => storage.set(k, String(v)),
      removeItem: k => storage.delete(k),
    },
    window: { location: { pathname: '/dashboard', href: '' } },
    fetch: (url, options) => new Promise((resolve, reject) => requests.push({
      url, options, reject,
      resolve: (status = 200) => resolve({ status, json: async () => ({ code: status === 401 ? 2001 : 0, data: {} }) }),
    })),
    ref: value => ({ value }), onMounted() {}, onBeforeUnmount() {},
    usePermissionStore: () => perm,
    useToastStore: () => ({ info() {} }),
    useRouter: () => ({ replace: path => navigation.push(path) }),
  }
  vm.createContext(Object.assign(context, { createCouponApi, createCouponTransport }))
  vm.runInContext(apiSource, context, { filename: apiPath.pathname })
  const script = fs.readFileSync(new URL(component, import.meta.url), 'utf8')
    .match(/<script setup>([\s\S]*?)<\/script>/)[1]
    .replace(/^import .*$/gm, '')
  vm.runInContext(`{ ${script}\nglobalThis.logoutHandler = logout; }`, context, { filename: component })
  return { ...context.sut, logout: context.logoutHandler, requests, navigation, perm, window: context.window }
}

let count = 0
for (const component of ['../src/components/ui/AvatarMenu.vue', '../src/pages/noAccess/NoAccessPage.vue']) {
  for (const outcome of ['success', 'network-error', 'unauthorized']) {
    for (const replacement of [null, 'new-account', 'same-token-new-session']) {
      const h = harness(component)
      h.setToken('A')
      const pending = h.logout()
      assert.equal(h.requests[0].options.headers.Authorization, 'Bearer A')
      if (replacement) h.setToken(replacement === 'new-account' ? 'B' : 'A')
      if (outcome === 'network-error') h.requests[0].reject(new Error('offline'))
      else h.requests[0].resolve(outcome === 'unauthorized' ? 401 : 200)
      await pending
      if (replacement) {
        assert.equal(h.getToken(), replacement === 'new-account' ? 'B' : 'A')
        assert.equal(h.perm.resets, 0, 'late logout must not reset the replacement account')
        assert.equal(h.navigation.length, 0, 'late logout must not route the replacement account away')
        assert.equal(h.window.location.href, '')
      } else {
        assert.equal(h.getToken(), '')
        if (outcome === 'unauthorized') assert.equal(h.window.location.href, '/login')
        else {
          assert.equal(h.perm.resets, 1)
          assert.deepEqual(h.navigation, ['/login'])
        }
      }
      console.log(`PASS ${component} ${outcome} ${replacement ?? 'original-session'}`)
      count++
    }
  }
}
console.log(`${count} logout regressions passed`)
