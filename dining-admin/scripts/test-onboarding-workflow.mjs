import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { computed, ref } from 'vue'
const source = fs.readFileSync(new URL('../src/pages/pay/PayOnboardingPage.vue', import.meta.url), 'utf8').match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '')
const draft = extra => ({ state: 'DRAFT', version: 1, configured: true, businessCode: 'sp-one', miniProgramPicsRequired: true, form: {}, feedback: [], ...extra })
function harness(overrides = {}) {
  let alive = true, consent = false, leave
  const calls = [], readers = [], unmount = []
  const api = { read: async () => { calls.push('read'); return draft() }, save: async body => { calls.push(['save', body]); return draft({ version: 2, form: body.form }) }, refresh: async () => { calls.push('refresh'); return draft() }, upload: async () => { calls.push('upload'); return { mediaId: 'media-new' } }, submit: async () => { calls.push('submit'); return draft({state:'QUERY_REQUIRED'}) }, ...overrides }
  const ctx = { computed, ref, structuredClone, Set, QRCode: {toDataURL:async()=> 'data:image/png,test'}, api: { payOnboarding: api }, captureIdentity: () => ({}), isCurrentIdentity: () => alive,
    onMounted() {}, onBeforeUnmount: fn => unmount.push(fn), onBeforeRouteLeave: fn => { leave = fn },
    window: { confirm: () => consent, addEventListener() {}, removeEventListener() {} }, FileReader: class { readAsDataURL() { readers.push(this) } },
  }
  vm.createContext(ctx); vm.runInContext(source + '\nglobalThis.sut={record,form,dirty,busy,error,notice,screenshotPending,canQuery,apply,save,submit,reload,refresh,upload,uploadBeneficiary}', ctx)
  return { ...ctx.sut, calls, readers, consent(value) {consent=value}, invalidate() {alive=false}, leave:()=>leave(), unmount:()=>unmount.forEach(fn=>fn()) }
}
test('draft saves without screenshots and explains screenshot pending separately', async () => {
  const h=harness(); await h.apply(draft()); h.form.value.merchantName='my draft'; h.dirty.value=true
  await h.save(); assert.equal(h.record.value.version,2); assert.equal(h.form.value.merchantName,'my draft'); assert.equal(h.dirty.value,false)
  assert.equal(h.screenshotPending.value,true); assert.equal(h.canQuery.value,false)
})
test('dirty query and declined reload preserve edits without issuing requests', async () => {
  const h=harness(); await h.apply(draft()); h.form.value.merchantName='unsaved'; h.dirty.value=true
  await h.refresh(); await h.reload(); assert.equal(h.calls.length,0);assert.equal(h.form.value.merchantName,'unsaved');assert.equal(h.leave(),false)
  h.consent(true);await h.reload();assert.deepEqual(h.calls,['read']);assert.equal(h.dirty.value,false)
})
test('failed save retains full form and dirty state', async () => {
  const h=harness({save:async()=>{throw Error('version changed')}});await h.apply(draft());h.form.value.contactName='unsaved';h.dirty.value=true
  await h.save();assert.equal(h.form.value.contactName,'unsaved');assert.equal(h.dirty.value,true);assert.equal(h.busy.value,false);assert.match(h.error.value,/version changed/)
})
test('sixth upload is rejected without removing first image or external call', async () => {
  const h=harness();await h.apply(draft({form:{miniProgramPics:['1','2','3','4','5']}}))
  await h.upload({target:{files:[{size:20,type:'image/png'}],value:'file'}},'miniProgramPics')
  assert.deepEqual(h.form.value.miniProgramPics,['1','2','3','4','5']);assert.equal(h.calls.length,0);assert.equal(h.readers.length,0)
})
test('identity change while reading a file prevents sending it under the next account', async () => {
  const h=harness();await h.apply(draft());const pending=h.upload({target:{files:[{size:20,type:'image/png'}],value:'file'}},'licenseCopy')
  h.invalidate();h.readers[0].result='data:image/png;base64,iVBORw0KGgo=';h.readers[0].onload();await pending
  assert.equal(h.calls.length,0)
})
test('uncertain submit reconciles original state and prevents immediate duplicate submit UI', async () => {
  const h=harness({submit:async()=>{throw Error('unknown outcome')},read:async()=>draft({state:'QUERY_REQUIRED',version:3,form:{miniProgramPics:['a']}})})
  await h.apply(draft({form:{miniProgramPics:['a']}}));await h.submit()
  assert.equal(h.record.value.state,'QUERY_REQUIRED');assert.equal(h.record.value.version,3);assert.equal(h.canQuery.value,true);assert.match(h.error.value,/unknown outcome/)
})
test('verified live scene allows optional screenshots, saved platform screenshot unblocks requirement', async () => {
  const h=harness();await h.apply(draft({miniProgramPicsRequired:false}));assert.equal(h.screenshotPending.value,false)
  await h.apply(draft({form:{miniProgramPics:['platform-page']}}));assert.equal(h.screenshotPending.value,false)
})
