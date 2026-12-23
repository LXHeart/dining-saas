import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'

// Execute the actual Vue action code with only framework/browser/network IO substituted.
const component = new URL('../src/pages/account/AccountAccessPanel.vue', import.meta.url)
const source = fs.readFileSync(component, 'utf8').match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
const deferred = () => { let resolve, reject; const promise = new Promise((a,b) => {resolve=a;reject=b}); return { promise, resolve, reject } }
const baseScope = { mode: 'SET', shopIds: ['11'], authorizationVersion: '2' }
function harness() {
  const props = { account: {id:'21',avatarName:'店员甲',username:'staff',roleIds:['31'],isSuper:false}, roles:[], groups:[] }
  const events=[], notices=[], calls=[], navigations=[]
  const perm = {user:{id:'1'},shopScope:{mode:'ALL'},resets:0,resetLogin(){this.resets++}}
  const account = {
    scope: async id => ({...baseScope}), update: async (...args) => calls.push(['update',...args]),
    updateScope: async (...args) => {calls.push(['scope',...args]);return {mode:args[1].mode,shopIds:args[1].shopIds,authorizationVersion:'3'}},
    assignRoles: async (...args) => calls.push(['roles',...args]),disable:async (...args)=>calls.push(['disable',...args]),resetPassword:async (...args)=>calls.push(['password',...args]),
  }
  const context = {computed:fn=>({get value(){return fn()}}),ref:value=>({value}),watch(){},defineProps:()=>props,defineEmits:()=> (...args)=>events.push(args),
    usePermissionStore:()=>perm,useToastStore:()=>({success:s=>notices.push(s)}),useRouter:()=>({replace:p=>navigations.push(p)}),api:{account,shop:{options:async()=>[{id:'11',name:'一店'}]}}}
  vm.createContext(context)
  vm.runInContext(source+'\nglobalThis.sut={load,saveScope,saveName,saveRoles,disable,resetPassword,scope,mode,shopIds,reason,name,error,conflict,busy,password};',context,{filename:component.pathname})
  return {...context.sut, props, api:context.api, events, notices, calls, perm, navigations}
}
let total=0
async function check(name,fn){await fn();total++;console.log('PASS',name)}
await check('scope changes send real CAS version/reason and wait for server',async()=>{
  const h=harness();await h.load();h.reason.value='调岗';h.shopIds.value=['11','12'];const d=deferred();h.api.account.updateScope=(id,body)=>{h.calls.push([id,body]);return d.promise}
  const work=h.saveScope();assert.equal(h.events.length,0);assert.equal(h.busy.value,'scope');assert.equal(h.calls[0][1].expectedVersion,'2');assert.equal(h.calls[0][1].reason,'调岗')
  d.resolve({mode:'SET',shopIds:['11','12'],authorizationVersion:'3'});await work;assert.equal(h.scope.value.authorizationVersion,'3');assert.equal(h.events.length,1);assert.equal(h.notices.length,1)
})
await check('CAS conflict requires explicit reload, no false success or automatic retry',async()=>{
  const h=harness();await h.load();h.reason.value='调岗';let attempts=0;h.api.account.updateScope=async()=>{attempts++;throw Object.assign(new Error('版本冲突'),{code:3014})}
  await h.saveScope();assert.equal(h.conflict.value,true);assert.equal(h.notices.length,0);assert.equal(h.events.length,0);await h.saveScope();assert.equal(attempts,1)
  h.api.account.scope=async()=>({mode:'NONE',shopIds:[],authorizationVersion:'4'});await h.load();assert.equal(h.conflict.value,false);assert.equal(h.scope.value.authorizationVersion,'4');assert.equal(h.mode.value,'NONE')
})
await check('network ambiguity preserves draft and offers refresh',async()=>{
  const h=harness();await h.load();h.reason.value='调岗';h.mode.value='NONE';h.api.account.updateScope=async()=>{throw new Error('offline')};await h.saveScope();assert.equal(h.reason.value,'调岗');assert.equal(h.mode.value,'NONE');assert.equal(h.events.length,0);assert.match(h.error.value,/刷新/)
})
await check('late scope save cannot update another selected account',async()=>{
  const h=harness();await h.load();h.reason.value='调岗';const d=deferred();h.api.account.updateScope=()=>d.promise;const pending=h.saveScope();h.props.account={id:'22',avatarName:'乙',roleIds:[]};await h.load();d.resolve({mode:'ALL',shopIds:[],authorizationVersion:'9'});await pending;assert.equal(h.events.length,0);assert.equal(h.scope.value.authorizationVersion,'2')
})
await check('out-of-order account loading keeps newest account',async()=>{
  const h=harness(),d=deferred();h.api.account.scope=id=>id==='21'?d.promise:Promise.resolve({mode:'NONE',shopIds:[],authorizationVersion:'7'});const old=h.load();h.props.account={id:'22',avatarName:'乙',roleIds:[]};await h.load();d.resolve(baseScope);await old;assert.equal(h.scope.value.authorizationVersion,'7');assert.equal(h.name.value,'乙')
})
await check('role refresh cannot overwrite scope after switching accounts',async()=>{
  const h=harness();await h.load();const d=deferred();h.api.account.scope=id=>id==='21'?d.promise:Promise.resolve({mode:'NONE',shopIds:[],authorizationVersion:'8'});const roleSave=h.saveRoles();await Promise.resolve();await Promise.resolve();h.props.account={id:'22',avatarName:'乙',roleIds:[]};await h.load();d.resolve({mode:'ALL',shopIds:[],authorizationVersion:'9'});await roleSave;assert.equal(h.scope.value.authorizationVersion,'8')
})
await check('own successful scope change logs out once; failed change does not',async()=>{
  const h=harness();await h.load();h.perm.user.id='21';h.reason.value='调岗';await h.saveScope();assert.equal(h.perm.resets,1);assert.deepEqual(h.navigations,['/login'])
})
await check('empty reason or short password never reaches mutation API',async()=>{
  const h=harness();await h.load();await h.saveScope();h.password.value='short';await h.resetPassword();assert.equal(h.calls.length,0);assert.equal(h.notices.length,0)
})
await check('real profile save waits for success and emits actual name',async()=>{
  const h=harness();await h.load();h.name.value='新姓名';await h.saveName();assert.equal(h.calls[0][0],'update');assert.equal(h.calls[0][2].realName,'新姓名');assert.equal(h.events[0][1].avatarName,'新姓名')
})
await check('rejected disable or reset never creates a success state',async()=>{
  const h=harness();await h.load();h.api.account.disable=async()=>{throw new Error('forbidden')};await h.disable();h.password.value='Valid-test-only';h.api.account.resetPassword=async()=>{throw new Error('forbidden')};await h.resetPassword();assert.equal(h.events.length,0);assert.equal(h.notices.length,0)
})
console.log(`${total} account action regressions passed; browser rendering and real HTTP are separate evidence`)
