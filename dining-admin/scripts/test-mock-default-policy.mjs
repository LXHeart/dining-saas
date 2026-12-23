import fs from 'node:fs'
import vm from 'node:vm'
import test from 'node:test'
import assert from 'node:assert/strict'

const source = fs.readFileSync(new URL('../src/api/index.js', import.meta.url), 'utf8')
const declaration = source.match(/^export const USE_MOCK = (.+)$/m)?.[1]
assert.ok(declaration, 'the API adapter must declare USE_MOCK')

function useMock(value) {
  const env = value === undefined ? {} : { VITE_USE_MOCK: value }
  const expression = declaration.replaceAll('import.meta.env', 'env')
  const context = vm.createContext({ env })
  vm.runInContext(`globalThis.USE_MOCK = ${expression}`, context)
  return context.USE_MOCK
}

test('missing VITE_USE_MOCK selects the real API', () => {
  assert.equal(useMock(undefined), false)
})

test('VITE_USE_MOCK=false selects the real API', () => {
  assert.equal(useMock('false'), false)
})

test('only VITE_USE_MOCK=true opts into Mock', () => {
  assert.equal(useMock('true'), true)
  assert.equal(useMock('1'), false)
  assert.equal(useMock(''), false)
})
