import test from 'node:test'
import assert from 'node:assert/strict'
import { createCheckoutRecovery } from '../src/common/order-checkout-recovery.mjs'
import { sameCheckoutSelection } from '../src/common/order-quote.mjs'

// Synthetic contract envelopes, in-memory storage, no backend/native execution.
const clone = value => structuredClone(value)
const scope = '["synthetic","app","CUSTOMER","101"]'
const request = { sessionNo: 'S-A', items: [{ dishId: '101', skuId: null, specIds: [], qty: 1 }], couponNo: '', usePoint: 0, useStored: false, quoteProof: 'opaque-original-proof' }
const original = () => ({ schemaVersion: 1, scope, requestId: 'K', request: clone(request), orderNo: null, draftVersion: 3 })
const binding = { checkoutKey: 'Knew', context: '["1001","S-A"]', identityType: 'GUEST', identityVersion: 1 }
const rejection = record => ({ code: 3014, data: { kind: 'ORDER_QUOTE_REJECTED', version: 1, terminal: true, outcome: 'NOT_ACCEPTED', requestId: record.requestId, quoteProof: record.request.quoteProof ?? null, reason: record.request.quoteProof ? 'QUOTE_CHANGED' : 'QUOTE_REQUIRED', affected: [] } })
function harness(record = original()) {
  let stored = clone(record), current = true, fault = '', readFault = false
  const creates = [], queries = []
  const api = { response: () => { throw { code: -1 } }, bind: () => true }
  const storage = {
    get() { if (readFault) { readFault = false; throw Error('synthetic readback failure') } return clone(stored) },
    set(key, value) {
      if (fault === 'throw') throw Error('synthetic write failure')
      if (fault === 'ignore') return
      stored = clone(value)
      if (fault === 'readback') readFault = true
    }
  }
  const recovery = () => createCheckoutRecovery({ scope, storage, isCurrent: () => current,
    bindDraft: record => api.bind(record),
    create: async (body, key) => { creates.push({ body: clone(body), key, durable: clone(stored) }); return api.response(body, key) },
    query: async orderNo => { queries.push(orderNo); return { orderNo, status: 2 } } })
  return { api, creates, queries, recovery, stored: () => clone(stored), fault: value => { fault = value }, stale: () => { current = false }, overwrite: value => { stored = clone(value) } }
}
for (const [name, mutate] of Object.entries({
  ordinary3014: error => ({ code: 3014, msg: '报价变了' }),
  benefits3016: error => ({ ...error, code: 3016 }), auth401: error => ({ ...error, code: 401 }), auth2001: error => ({ ...error, code: 2001 }),
  system5000: error => ({ ...error, code: 5000 }), network: error => ({ ...error, code: -1 }),
  wrongKind: error => ({ ...error, data: { ...error.data, kind: 'OTHER' } }), wrongVersion: error => ({ ...error, data: { ...error.data, version: 2 } }),
  weakTerminal: error => ({ ...error, data: { ...error.data, terminal: false } }), wrongOutcome: error => ({ ...error, data: { ...error.data, outcome: 'UNKNOWN' } }),
  wrongKey: error => ({ ...error, data: { ...error.data, requestId: 'K2' } }), wrongProof: error => ({ ...error, data: { ...error.data, quoteProof: 'other-proof' } }),
  missingProof: error => ({ ...error, data: { ...error.data, quoteProof: undefined } }), badReason: error => ({ ...error, data: { ...error.data, reason: 'INVALID_MAC' } }),
  badAffected: error => ({ ...error, data: { ...error.data, affected: null } })
})) test('O06 ' + name + ' preserves unknown key/body with no rejection', async () => {
  const record = original(), h = harness(record), r = h.recovery()
  h.api.response = () => { throw mutate(rejection(record)) }
  await assert.rejects(r.resume()); assert.deepEqual(h.stored(), record); assert.deepEqual(r.pending(), record)
  assert.equal(h.creates.length, 1); assert.deepEqual(h.creates[0].body, request)
})
for (const fault of ['throw', 'ignore', 'readback']) test('O06 terminal receipt persistence failure ' + fault + ' never starts replacement', async () => {
  const record = original(), h = harness(record), r = h.recovery()
  h.api.response = () => { throw rejection(record) }; h.fault(fault)
  await assert.rejects(r.resume())
  assert.deepEqual(r.pending(), record); assert.equal(h.creates.length, 1)
  await assert.rejects(r.startReplacement(r.pending(), { ...request, quoteProof: 'new-proof' }, 'K2', 3))
  assert.equal(h.creates.length, 1)
  assert.ok(h.stored().requestId === 'K' && !h.stored().orderNo)
})
for (const fault of ['throw', 'ignore', 'readback', 'none']) test('O06 replacement atomicity under ' + fault + ': durable original or K2, send only after readback', async () => {
  const record = original(); record.rejection = rejection(record).data
  const h = harness(record), r = h.recovery(), replacement = { ...request, quoteProof: 'new-proof' }
  h.fault(fault)
  await assert.rejects(r.startReplacement(record, replacement, 'K2', 3, { synthetic: true }, binding))
  const stored = h.stored()
  if (fault === 'throw' || fault === 'ignore') assert.deepEqual(stored, record)
  else { assert.equal(stored.requestId, 'K2'); assert.deepEqual(stored.request, replacement); assert.equal(stored.rejection, undefined) }
  assert.equal(h.creates.length, fault === 'none' ? 1 : 0)
  if (h.creates.length) assert.deepEqual(h.creates[0].durable, stored)
  h.fault(''); const fresh = h.recovery()
  if (stored.rejection) { await fresh.resume(); assert.equal(h.creates.length, 0) }
  else {
    await assert.rejects(fresh.resume()); assert.equal(h.creates.at(-1).key, 'K2'); assert.deepEqual(h.creates.at(-1).body, replacement)
  }
})
test('O06 rejected readback survives isolated restart; old request is never replayed or cleared as successful', async () => {
  const record = original(), h = harness(record), first = h.recovery()
  h.api.response = () => { throw rejection(record) }; await assert.rejects(first.resume())
  const fresh = h.recovery(); assert.equal(fresh.pending().rejection.terminal, true)
  await fresh.resume(); await fresh.read(); assert.equal(h.creates.length, 1); assert.equal(h.queries.length, 0)
  assert.throws(() => fresh.finish(undefined)); assert.throws(() => fresh.finish('invented-order'))
  assert.deepEqual(h.stored().request, request)
})
test('O06 known order only queries; never becomes rejected or eligible for replacement', async () => {
  const record = { ...original(), orderNo: 'O-1' }, h = harness(record), r = h.recovery()
  h.api.response = () => { throw rejection(record) }
  await r.resume(); assert.deepEqual(h.queries, ['O-1']); assert.equal(h.creates.length, 0)
  await assert.rejects(r.startReplacement(record, request, 'K2', 3)); assert.deepEqual(h.stored(), record)
})
for (const change of ['subject', 'different-body-same-key', 'known-order', 'new-key']) test('O06 late terminal receipt after ' + change + ' cannot overwrite durable state', async () => {
  const record = original(), h = harness(record), r = h.recovery(); let fail
  h.api.response = () => new Promise((resolve, reject) => { fail = reject })
  const operation = r.resume()
  if (change === 'subject') h.stale()
  if (change === 'different-body-same-key') h.overwrite({ ...record, request: { ...request, remark: 'edited' } })
  if (change === 'known-order') h.overwrite({ ...record, orderNo: 'O-1' })
  if (change === 'new-key') h.overwrite({ ...record, requestId: 'K2' })
  const retained = h.stored(); fail(rejection(record)); await assert.rejects(operation)
  assert.deepEqual(h.stored(), retained)
})
test('O06 legacy selection equality excludes new proof and quote metadata but retains meaningful edits', () => {
  const withMetadata = { ...request, quoteProof: 'new-proof', quoteSnapshot: { ignored: true }, remark: 'less spicy' }
  assert.equal(sameCheckoutSelection(request, withMetadata), true)
  assert.equal(sameCheckoutSelection(request, { ...withMetadata, usePoint: 1 }), false)
  assert.equal(sameCheckoutSelection(request, { ...withMetadata, items: [{ ...request.items[0], qty: 2 }] }), false)
})

for (const result of [false, undefined, Promise.resolve(true)]) test('R002 binding must acknowledge synchronously: ' + String(result), async () => {
  const record = original(); record.rejection = rejection(record).data
  const h = harness(record), r = h.recovery()
  h.api.bind = () => result
  await assert.rejects(r.startReplacement(record, request, 'K2', 3, null, binding), /尚未绑定/)
  assert.equal(h.creates.length, 0); assert.equal(h.stored().requestId, 'K2'); assert.equal(h.stored().draftBinding.bound, false)
  await assert.rejects(h.recovery().resume(), /尚未绑定/); assert.equal(h.creates.length, 0)
  h.api.bind = () => true
  await assert.rejects(h.recovery().resume())
  assert.equal(h.creates.length, 1); assert.equal(h.creates[0].key, 'K2'); assert.equal(h.creates[0].durable.draftBinding.bound, true)
})
