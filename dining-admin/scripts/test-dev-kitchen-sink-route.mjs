import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import test from 'node:test'
import { createMemoryHistory, createRouter } from 'vue-router'

const source = fs.readFileSync(new URL('../src/router/index.js', import.meta.url), 'utf8')

function loadRouter({ dev }) {
  const transformed = source
    .replace(/^import .* from ['"].*['"]\s*$/gm, '')
    .replaceAll('import.meta.env.DEV', String(dev))
    .replaceAll('createWebHistory()', 'createMemoryHistory()')
    .replace(/\(\) => import\('@\/pages\/[^']+'\)/g, '() => Promise.resolve({})')
    .replace('export default router', 'globalThis.testRouter = router')

  const permission = { home: '/dashboard', can: () => true, ensureRestored: async () => {} }
  const context = {
    createRouter,
    createMemoryHistory,
    usePermissionStore: () => permission,
    useToastStore: () => ({ error() {} }),
    USE_MOCK: true,
    getToken: () => null,
    canAccess: () => true,
    console,
  }
  vm.runInNewContext(transformed, context, { filename: 'dining-admin/src/router/index.js' })
  return context.testRouter
}

test('kitchen-sink route exists and renders in Vite dev mode', async () => {
  const router = loadRouter({ dev: true })
  assert.equal(router.resolve('/dev/kitchen-sink').name, 'kitchen-sink')

  await router.push('/dev/kitchen-sink')
  assert.equal(router.currentRoute.value.name, 'kitchen-sink')
  assert.equal(router.currentRoute.value.path, '/dev/kitchen-sink')
})

test('kitchen-sink route is absent from production routing and falls back home', async () => {
  const router = loadRouter({ dev: false })
  assert.notEqual(router.resolve('/dev/kitchen-sink').name, 'kitchen-sink')

  await router.push('/dev/kitchen-sink')
  assert.equal(router.currentRoute.value.path, '/dashboard')
  assert.notEqual(router.currentRoute.value.name, 'kitchen-sink')
})
