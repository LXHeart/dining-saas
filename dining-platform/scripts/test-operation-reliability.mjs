import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { ref, reactive, computed, watch, proxyRefs } from 'vue'
const read = path => fs.readFileSync(new URL('../' + path, import.meta.url), 'utf8')
const strip = source => source.replace(/^import\s[\s\S]*?\sfrom\s+['"][^'"]+['"];?\s*$/gm, '').replaceAll('import.meta.env', '({})')
const script = path => strip(read(path).match(/<script setup>([\s\S]*?)<\/script>/)[1])
const tick = async () => { for (let i = 0; i < 15; i++) await Promise.resolve() }
const deferred = () => { let resolve, reject; const promise = new Promise((a,b) => { resolve=a; reject=b }); return {promise,resolve,reject} }
function detailHarness() {
  const route = reactive({ params: { id: 'A' } }), auth = reactive({ sessionVersion: 1, loggedIn: true, can: () => true })
  const requests = [], writes = [], messages = [], removed = [], confirmation = []
  const ctx = { ref, computed, watch, onMounted() {}, onBeforeUnmount: fn => removed.push(fn),
    useRoute: () => route, useRouter: () => ({ replace: x => writes.push(['route',x]), push() {} }), useAuthStore: () => auth,
    useToastStore: () => Object.fromEntries(['error','info','success'].map(key => [key, text => messages.push([key,text])])),
    useConfirmStore: () => ({ ask: () => {const d=deferred(); confirmation.push(d);return d.promise}, settle: value => confirmation.at(-1)?.resolve(value) }),
    getToken: () => 'token', fetchMerchant: id => { const d=deferred();requests.push({id,...d});return d.promise },
    fetchMerchantStats: async id => ({ id }), fetchPlans: async () => [], fetchRecentLogs: async () => [],
    editMerchant: async (id,body) => writes.push(['edit',id,body]), disableMerchant: async id => writes.push(['disable',id]), enableMerchant: async id => writes.push(['enable',id]),
    impersonateMerchant: id => {const d=deferred();writes.push(['impersonate',id,d]);return d.promise},
    parseLogJson: () => null, statusMeta: () => ({}), planName: () => '', localStorage: {setItem: (...args) => writes.push(['storage',...args])}, window:{open:()=>writes.push(['open'])},
  }
  vm.createContext(ctx)
  vm.runInContext(script('src/pages/merchants/detail.vue') + '\nglobalThis.sut={load,merchant,stats,loading,loadError,openEdit,editOpen,editForm,submitEdit,askDisable,disReason,submitDisable,askEnable,askImpersonate,impOpen};',ctx)
  return { ...ctx.sut, route, auth, requests, writes, messages, removed, confirmation }
}
const merchant = id => ({id,name:id,status:1})
async function loaded() {const h=detailHarness(),p=h.load();h.requests[0].resolve(merchant('A'));await p;return h}

test('R06 late A success cannot overwrite B or change the edit target', async () => {
  const h=detailHarness(), a=h.load();h.route.params.id='B';h.requests[1].resolve(merchant('B'));await tick();h.requests[0].resolve(merchant('A'));await a
  assert.equal(h.merchant.value.id,'B');assert.equal(h.stats.value.id,'B');assert.equal(h.loading.value,false)
  h.openEdit();h.editForm.value.name='B updated';const save=h.submitEdit();await tick()
  assert.equal(h.writes[0][1],'B');h.requests.at(-1).resolve(merchant('B'));await save
})
test('R06 late A rejection cannot fail a successful B page', async () => {
  const h=detailHarness(),a=h.load();h.route.params.id='B';h.requests[1].resolve(merchant('B'));await tick();h.requests[0].reject(Error('A offline'));await a
  assert.equal(h.merchant.value.id,'B');assert.equal(h.loadError.value,false);assert.equal(h.loading.value,false)
})
test('R06 navigation cancels edit and pending disable confirmation before any write', async () => {
  const h=await loaded();h.openEdit();h.askDisable();h.disReason.value='reason';const action=h.submitDisable();await tick();h.route.params.id='B';await action
  assert.equal(h.editOpen.value,false);assert.equal(h.writes.length,0);await h.submitEdit();assert.equal(h.writes.length,0)
})
test('R06 identity switch and unmount invalidate pending enable confirmation', async () => {
  for(const mode of ['identity','unmount']) {const h=await loaded(),action=h.askEnable();if(mode==='identity')h.auth.sessionVersion++;else h.removed.forEach(fn=>fn());await action;assert.equal(h.writes.length,0)}
})
test('OPT03 navigation closes support-unavailable explanation without credential requests', async () => {
  const h=await loaded();h.askImpersonate();assert.equal(h.impOpen.value,true)
  h.route.params.id='B';await tick();assert.equal(h.impOpen.value,false);assert.equal(h.writes.length,0)
})
function authHarness() {
  let token='A', username='staff';const calls=[]
  const ctx={ref,computed,defineStore:(_,setup)=>()=>proxyRefs(setup()),getToken:()=>token,getStoredUsername:()=>username,setToken:value=>{token=value},setStoredUsername:value=>{username=value},MENU:[{code:'merchant:view',path:'/merchants'}],
    authApi:{me:()=>{const d=deferred();calls.push(['me',d]);return d.promise},login:()=>{const d=deferred();calls.push(['login',d]);return d.promise},logout:()=>{token=''}}}
  vm.createContext(ctx);vm.runInContext(strip(read('src/stores/auth.js')).replace('export const ','const ')+'\nglobalThis.sut=useAuthStore();',ctx)
  return {store:ctx.sut,calls,token:()=>token,setToken:value=>{token=value}}
}
const me = {userId:'1',permissions:['merchant:view'],superAdmin:false}
test('R11 restores share only in-flight work and retry after network failure', async () => {
  const h=authHarness(),p=h.store.ensureRestored(),same=h.store.ensureRestored();assert.equal(p,same);assert.equal(h.calls.length,1)
  h.calls[0][1].reject({code:-1});assert.equal(await p,false);assert.equal(h.store.restoreState,'error')
  const retry=h.store.ensureRestored();h.calls[1][1].resolve(me);assert.equal(await retry,true);assert.equal(h.store.home,'/merchants')
  await h.store.ensureRestored();assert.equal(h.calls.length,2)
})
test('R11 confirmed zero permissions, forbidden response and expired session remain distinct', async () => {
  for(const mode of ['empty','forbidden','expired']) {const h=authHarness(),p=h.store.ensureRestored();if(mode==='empty')h.calls[0][1].resolve({...me,permissions:[]});else {if(mode==='expired')h.setToken('');h.calls[0][1].reject({code:mode==='forbidden'?2003:2001})}await p;assert.equal(h.store.restoreState,mode==='empty'?'ready':mode==='forbidden'?'forbidden':'idle');assert.equal(h.store.loggedIn,mode!=='expired')}
})
test('R11 logout/new login rejects old me and old login results', async () => {
  const h=authHarness(),p=h.store.ensureRestored();h.store.logout();const login=h.store.login('new','password');h.calls[1][1].resolve({...me,userId:'2',token:'B'});await login;h.calls[0][1].resolve(me);await p
  assert.equal(h.store.userId,'2');assert.equal(h.token(),'B')
  const old=h.store.login('old','password');h.store.logout();h.calls.at(-1)[1].resolve({...me,token:'C'});assert.equal(await old,null);assert.equal(h.token(),'');assert.equal(h.store.loggedIn,false)
})
test('R11 HTTP response from an older token cannot clear the new session on 401', async () => {
  const pending=deferred(),tokens=new Map([['dining_platform_token','A']]);const notices=[]
  const ctx={URLSearchParams,localStorage:{getItem:k=>tokens.get(k),setItem:(k,v)=>tokens.set(k,v),removeItem:k=>tokens.delete(k)},fetch:()=>pending.promise,window:{location:{pathname:'/merchants',search:'',href:''}}}
  vm.createContext(ctx);vm.runInContext(read('src/api/client.js').replace(/export (?=(?:class|const|function)\b)/g,'').replace(/^export default .*$/gm,'')+'\nglobalThis.sut={httpGet,setToken,__bindToast};',ctx)
  ctx.sut.__bindToast(text=>notices.push(text));const p=ctx.sut.httpGet('/me');ctx.sut.setToken('B');pending.resolve({status:401});await assert.rejects(p,e=>e.code===4090)
  assert.equal(tokens.get('dining_platform_token'),'B');assert.equal(notices.length,0);assert.equal(ctx.window.location.href,'')
})
test('A05 onboarding adapter sends the requested page and step', async () => {
  const calls=[],ctx={httpGet:async(...args)=>{calls.push(args);return {records:[],total:45,page:3,pageSize:20}},httpPost(){}}
  vm.createContext(ctx);vm.runInContext(strip(read('src/pages/onboarding/api.js')).replaceAll('export function','function')+'\nglobalThis.sut=listOnboarding;',ctx)
  const result=await ctx.sut({page:3,pageSize:20,step:4});assert.equal(result.total,45);assert.deepEqual(JSON.parse(JSON.stringify(calls[0][1].params)),{page:3,pageSize:20,step:4})
})

test('OPT03 support entry explains closed status without requesting or storing credentials',async()=>{
  const h=await loaded();h.askImpersonate();assert.equal(h.impOpen.value,true)
  assert.equal(h.writes.length,0);assert.equal(h.confirmation.length,0)
  const source=read('src/pages/merchants/detail.vue')
  assert.match(source,/平台支持会话尚未启用/);assert.doesNotMatch(source,/impersonateMerchant|localStorage\.setItem|window\.open/)
})
test('A05 queue page filters before paging, retries the same failed page and drops late identity results',async()=>{
  const requests=[],auth=reactive({sessionVersion:1,can:()=>true}),removed=[]
  const ctx={ref,computed,watch,onMounted(){},onBeforeUnmount:fn=>removed.push(fn),getToken:()=> 'test-session',useRoute:()=>({query:{}}),useAuthStore:()=>auth,useConfirmStore:()=>({}),useToastStore:()=>({}),listOnboarding:params=>{const d=deferred();requests.push({params,...d});return d.promise},window:{removeEventListener(){}}}
  vm.createContext(ctx);vm.runInContext(script('src/pages/onboarding/index.vue')+'\nglobalThis.sut={loadList,page,total,rows,stepFilter,listError};',ctx)
  const p=ctx.sut;let action=p.loadList(1);requests[0].resolve({records:[{merchantId:'1'}],total:45,page:1,pageSize:20});await action;assert.equal(p.total.value,45)
  action=p.loadList(2);requests[1].reject(Error('offline'));await action;assert.equal(p.page.value,1)
  action=p.loadList();assert.equal(requests[2].params.page,2);requests[2].resolve({records:[{merchantId:'21'}],total:45,page:2,pageSize:20});await action
  p.stepFilter.value=4;await tick();assert.equal(requests[3].params.step,4);assert.equal(requests[3].params.page,1)
  auth.sessionVersion++;requests[3].resolve({records:[{merchantId:'old'}],total:1,page:1,pageSize:20});await tick();assert.equal(p.rows.value.length,0)
})
test('R11 route guard sends network failure to retry state and confirmed denial to permissions',async()=>{
  let guard;const auth={restoreState:'error',home:'/no-permission',ensureRestored:async()=>false,can:()=>false},ctx={getToken:()=> 'A',useAuthStore:()=>auth,createWebHistory:()=>({}),createRouter:()=>({beforeEach:fn=>{guard=fn},afterEach(){}}),dashboardRoutes:[],merchantsRoutes:[],onboardingRoutes:[],plansRoutes:[],billsRoutes:[],logsRoutes:[],exceptionRoutes:[]}
  vm.createContext(ctx);vm.runInContext(strip(read('src/router/index.js')).replace('export default router',''),ctx)
  const to={path:'/merchants',fullPath:'/merchants',meta:{code:'merchant:view'}}
  assert.equal((await guard(to)).name,'session-unavailable');auth.restoreState='forbidden';assert.equal((await guard(to)).name,'no-permission')
})
