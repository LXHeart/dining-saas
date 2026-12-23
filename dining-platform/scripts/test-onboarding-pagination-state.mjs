import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { compile, computed, createSSRApp, proxyRefs, reactive, ref, watch } from 'vue'
import { renderToString } from '@vue/server-renderer'

const source = fs.readFileSync(process.env.ONBOARDING_SOURCE_PATH || new URL('../src/pages/onboarding/index.vue', import.meta.url), 'utf8')
const script = source.match(/<script setup>([\s\S]*?)<\/script>/)[1]
  .replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '')
const footer = source.match(/<nav\b[^>]*aria-label="开通队列分页"[\s\S]*?<\/nav>/)[0]
const render = compile(footer)
const tick = async () => { for (let i = 0; i < 15; i++) await Promise.resolve() }
const result = (total, page = 1) => ({ records: total ? [{ merchantId: 'current' }] : [], total, page, pageSize: 20 })

function harness() {
  const requests = []
  const context = {
    ref, computed, watch, onMounted() {}, onBeforeUnmount() {}, getToken: () => 'test-session',
    useRoute: () => ({ query: {} }),
    useAuthStore: () => reactive({ sessionVersion: 1, can: () => true }),
    useConfirmStore: () => ({}), useToastStore: () => ({}),
    listOnboarding: params => new Promise((resolve, reject) => requests.push({ params, resolve, reject })),
  }
  vm.createContext(context)
  vm.runInContext(script + '\nglobalThis.sut={loadList,page,pageSize,total,rows,stepFilter,listError,listLoading};', context)
  return {
    ...context.sut, requests,
    html: () => renderToString(createSSRApp({ setup: () => proxyRefs(context.sut), render })),
  }
}

function assertUnavailable(html, message) {
  assert.match(html, message)
  assert.doesNotMatch(html, /当前筛选共|第 \d+ \/ \d+ 页/)
  const buttons = html.match(/<button\b[^>]*>/g)
  assert.equal(buttons.length, 2)
  for (const button of buttons) assert.match(button, /\bdisabled(?:\s|=|>)/)
}

test('A05 current filter hides old pagination while loading and failed, then retry shows the new total', async () => {
  const h = harness()
  h.stepFilter.value = 3
  await tick()
  h.requests[0].resolve(result(1))
  await tick()
  assert.match(await h.html(), /当前筛选共 1 家/)

  h.stepFilter.value = 0
  await tick()
  assert.equal(h.requests[1].params.step, 0)
  assertUnavailable(await h.html(), /当前筛选加载中/)
  h.requests[1].reject(Error('HTTP 500'))
  await tick()
  assertUnavailable(await h.html(), /当前筛选加载失败，数量暂不可用/)

  const retry = h.loadList({ type: 'click' })
  assert.equal(h.requests[2].params.step, 0)
  assert.equal(h.requests[2].params.page, 1)
  h.requests[2].resolve(result(21))
  await retry
  const html = await h.html()
  assert.match(html, /当前筛选共 21 家 · 第 1 \/ 2 页/)
  assert.equal((html.match(/<button\b[^>]*\bdisabled/g) || []).length, 1)
})

test('A05 failed next page retries that page, while a successful empty filter still displays a known zero', async () => {
  const h = harness()
  let pending = h.loadList()
  h.requests[0].resolve(result(21))
  await pending
  pending = h.loadList(2)
  h.requests[1].reject(Error('HTTP 500'))
  await pending
  assertUnavailable(await h.html(), /数量暂不可用/)
  pending = h.loadList()
  assert.equal(h.requests[2].params.page, 2)
  h.requests[2].resolve(result(21, 2))
  await pending
  assert.match(await h.html(), /第 2 \/ 2 页/)

  h.stepFilter.value = 6
  await tick()
  h.requests[3].resolve(result(0))
  await tick()
  assert.match(await h.html(), /当前筛选共 0 家 · 第 1 \/ 1 页/)
})

test('A05 a late success from the old filter cannot replace the current error footer', async () => {
  const h = harness()
  const old = h.loadList()
  h.stepFilter.value = 3
  await tick()
  h.requests[1].reject(Error('HTTP 500'))
  await tick()
  h.requests[0].resolve(result(21))
  await old
  assert.equal(h.rows.value.length, 0)
  assertUnavailable(await h.html(), /数量暂不可用/)
})
