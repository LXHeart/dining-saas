<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { api, API_BASE, captureIdentity, isCurrentIdentity, onIdentityChange } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { createOpeningProfileJournal, profileFailure, validateOpeningProfile } from '@/utils/openingProfileIntent.js'
const props=defineProps({target:{type:String,required:true},view:{type:Object,default:null}})
const emit=defineEmits(['saved'])
const perm=usePermissionStore()
const draft=ref(null),pending=ref([]),error=ref(''),storageError=ref(''),busy=ref(false),message=ref('')
const owners=ref([]),ownerPage=ref(1),ownerTotal=ref(0),keyword=ref(''),ownersLoading=ref(false),ownerError=ref('')
let journal=null,alive=true,initialized=false,sequence=0,ownerSequence=0
const identityValid=ref(true)
const supported=computed(()=>props.view?.supportedOperations?.includes('PROFILE_SAVE')===true)
const enabled=computed(()=>identityValid.value && supported.value && perm.can('account:manage') && !storageError.value)
const staleDraft=computed(()=>draft.value && props.view?.profile && draft.value.expectedProfileVersion!==props.view.profile.version)
const blocked=computed(()=>!enabled.value || busy.value || pending.value.length>0 || !draft.value)
const hasSelected=computed(()=>owners.value.some(o=>o.id===draft.value?.openingOwnerId))
function scope(){return {environment:new URL(API_BASE || '/',window.location.origin).href,tenantId:String(perm.user.merchantId),actorId:String(perm.user.id)}}
function fromProfile(p){validateOpeningProfile(p);return {target:props.target,expectedProfileVersion:p.version,openingOwnerId:p.openingOwnerId,fulfillmentMode:p.fulfillmentMode,reason:''}}
function syncPending(){const before=new Map(pending.value.map(p=>[p.entry.body.requestId,p]));pending.value=journal.all().filter(e=>e.target===props.target).map(entry=>before.get(entry.body.requestId)||{entry,state:'WAITING',rejection:null,result:null,message:''})}
function initialize(){
  if(!identityValid.value)return
  try {journal=createOpeningProfileJournal(localStorage,scope());syncPending();const restored=journal.readDraft(props.target);if(restored){draft.value=restored;initialized=true}else if(props.view){draft.value=fromProfile(props.view.profile);initialized=true}storageError.value=''}
  catch(e){journal=null;storageError.value=e.message||'无法可靠保存草稿，暂不能提交'}
}
watch(()=>props.view,v=>{
  if(!identityValid.value)return
  ownerSequence++;owners.value=[];ownersLoading.value=false
  if(!v)return
  if(!initialized)initialize()
  if(v.supportedOperations.includes('PROFILE_SAVE') && !busy.value)loadOwners(ownerPage.value)
}, {flush:'post'})
watch(draft,value=>{if(!value||!journal||!initialized||!identityValid.value)return;try{journal.writeDraft(value)}catch(e){storageError.value=e.message||'草稿保存失败，暂不能提交'}},{deep:true})
function currentAction(){const who=captureIdentity(),shop=props.target,own=++sequence;return ()=>alive&&identityValid.value&&isCurrentIdentity(who)&&own===sequence&&props.target===shop}
async function loadOwners(page=1){
  if(!enabled.value||busy.value)return
  const who=captureIdentity(),shop=props.target,own=++ownerSequence,query=keyword.value.trim()
  ownersLoading.value=true;ownerError.value=''
  try {const v=await api.shopOpening.owners(shop,{page,pageSize:20,keyword:query});if(!alive||!identityValid.value||!isCurrentIdentity(who)||own!==ownerSequence||props.target!==shop||!enabled.value)return
    if(v?.page!==page||v.pageSize!==20||!Number.isSafeInteger(v.total)||v.total<0||!Array.isArray(v.records)||v.records.length>20||v.records.some(r=>typeof r.id!=='string'||!/^[1-9]\d*$/.test(r.id)||typeof r.displayName!=='string'||!r.displayName.trim()||Object.keys(r).length!==2)||new Set(v.records.map(r=>r.id)).size!==v.records.length)throw new Error('负责人列表需要重新核对')
    owners.value=v.records;ownerPage.value=page;ownerTotal.value=v.total
  }catch(e){if(alive&&identityValid.value&&isCurrentIdentity(who)&&own===ownerSequence){owners.value=[];ownerError.value=e.message||'负责人列表读取失败'}}
  finally{if(alive&&own===ownerSequence)ownersLoading.value=false}
}
function useLatestVersion(){if(blocked.value||!props.view)return;draft.value={...draft.value,expectedProfileVersion:props.view.profile.version};message.value='已保留填写内容，并采用当前资料版本；请核对后保存。'}
async function finish(item,receipt,current){
  if(!current())return
  journal.complete(item.entry,receipt);pending.value=pending.value.filter(p=>p.entry.body.requestId!==item.entry.body.requestId)
  const d=draft.value,b=item.entry.body
  if(d && d.expectedProfileVersion===b.expectedProfileVersion && d.openingOwnerId===b.openingOwnerId && d.fulfillmentMode===b.fulfillmentMode && d.reason.trim()===b.reason){
    const stored=journal.readDraft(props.target);if(stored && JSON.stringify(stored)===JSON.stringify(d))journal.clearDraft(stored)
    initialized=false;draft.value=null
  }
  message.value=`资料已保存（版本 ${receipt.resourceVersion}）。当前负责人资格与检查有效性将重新读取。`;emit('saved',receipt)
}
async function query(item){
  if(busy.value||!journal||!enabled.value)return
  const current=currentAction();busy.value=true;item.state='CHECKING';item.message=''
  try {journal.exact(item.entry);const r=await api.shopOpening.result(item.entry.target,item.entry.body.requestId);if(!current())return
    if(r?.contractVersion!==1||r.operation!=='PROFILE_SAVE'||r.requestId!==item.entry.body.requestId||!['SUCCEEDED','NOT_FOUND'].includes(r.state)||r.state==='NOT_FOUND'&&r.receipt!==null)throw new Error('原申请结果不完整')
    item.result=r;if(r.state==='SUCCEEDED')await finish(item,r.receipt,current);else {item.state='NOT_FOUND';item.message='暂未查到成功回执，原请求仍可能在处理。可明确继续原请求，内容和申请标识保持不变。'}
  }catch(e){if(current()){item.state='UNKNOWN';item.message=profileFailure(e)}}finally{if(current())busy.value=false}
}
async function send(item){
  if(busy.value||!journal||!enabled.value)return
  const current=currentAction();busy.value=true;item.state='SENDING';item.message='';item.rejection=null;item.result=null
  try {journal.exact(item.entry);await finish(item,await api.shopOpening.saveProfile(item.entry),current)}
  catch(e){if(current()){item.state='UNKNOWN';item.rejection=[1000,1001,3013,3014].includes(e?.code)?e.code:null;item.message=profileFailure(e)}}finally{if(current())busy.value=false}
}
async function submit(){
  if(blocked.value||staleDraft.value)return
  error.value='';message.value=''
  try {if(!draft.value.reason.trim())throw new Error('请填写保存原因');if(!crypto.randomUUID)throw new Error('当前浏览器无法创建可靠申请标识')
    const body={contractVersion:1,requestId:crypto.randomUUID(),reason:draft.value.reason.trim(),expectedProfileVersion:draft.value.expectedProfileVersion,openingOwnerId:draft.value.openingOwnerId,fulfillmentMode:draft.value.fulfillmentMode}
    const entry=journal.save(props.target,body),item={entry,state:'WAITING',rejection:null,result:null,message:''};pending.value.push(item);await send(item)
  }catch(e){error.value=e.message||'原申请未能可靠保存，请检查本地存储'}
}
function discardRejected(item){
  if(busy.value||!journal||!enabled.value)return
  try{journal.discardRejected(item.entry,item.rejection,item.result);pending.value=pending.value.filter(p=>p!==item);message.value='已核对本次明确拒绝。草稿保留，请刷新当前资料并重新确认。';emit('saved')}catch(e){error.value=e.message}
}
function storageChanged(event){
  if(!identityValid.value || !journal || !(event.key===null || journal.belongs(event.key)))return
  sequence++;ownerSequence++;busy.value=false;ownersLoading.value=false
  try {
    // A missing local key does not prove that an in-flight save failed or succeeded.
    // Keep its original bytes so the next action can query the original receipt.
    for(const item of pending.value)journal.retain(item.entry)
    pending.value=[];initialize()
    message.value='检测到另一页面更新了本账号的草稿或申请，请重新核对原结果。'
  }catch(e){storageError.value=e.message||'本地记录已变化，请保留此页的原申请'}
}
const unsubscribe=onIdentityChange(()=>{sequence++;ownerSequence++;identityValid.value=false;journal=null;draft.value=null;pending.value=[];owners.value=[];ownersLoading.value=false;busy.value=false})
onMounted(()=>{initialize();if(supported.value)loadOwners();window.addEventListener('storage',storageChanged)})
onBeforeUnmount(()=>{alive=false;sequence++;ownerSequence++;unsubscribe();window.removeEventListener('storage',storageChanged)})
</script>

<template>
  <section v-if="supported || pending.length || storageError" id="opening-profile-editor" class="profile-section">
    <h2>开业资料草稿</h2><p>指定本店负责人和计划采用的出餐路径。保存资料后仍需完成检查与真实链路验证。</p>
    <p v-if="storageError" role="alert" class="error">{{ storageError }}</p>
    <p v-if="!supported" role="status">当前资料保存暂不可用，原申请会保留，请恢复服务后继续核对。</p>
    <p v-if="message" role="status" class="message">{{ message }}</p><p v-if="error" role="alert" class="error">{{ error }}</p>
    <article v-for="item in pending" :key="item.entry.body.requestId" class="pending">
      <strong>本店有一份保存结果待核对</strong><p>{{ item.message || '先查询原结果，不会自动再次保存。' }}</p>
      <div class="actions"><button type="button" :disabled="busy || !enabled" @click="query(item)">查询原结果</button><button v-if="item.state==='NOT_FOUND'" type="button" :disabled="busy || !enabled" @click="send(item)">按原内容继续原请求</button><button v-if="item.rejection && item.result?.state==='NOT_FOUND'" type="button" :disabled="busy || !enabled" @click="discardRejected(item)">已明确拒绝，保留草稿重新填写</button></div>
    </article>
    <form v-if="draft" @submit.prevent="submit">
      <fieldset :disabled="blocked"><legend>本店资料 · 当前草稿版本 {{ draft.expectedProfileVersion }}</legend>
        <label for="opening-owner-search">查找本店负责人</label><div class="search"><input id="opening-owner-search" v-model="keyword" maxlength="80" placeholder="按显示名称查找"><button type="button" :disabled="ownersLoading" @click="loadOwners(1)">查找</button></div>
        <p v-if="ownerError" role="alert" class="error">{{ ownerError }}</p>
        <label for="opening-owner">负责人</label><select id="opening-owner" v-model="draft.openingOwnerId"><option :value="null">未指定（清空负责人）</option><option v-if="draft.openingOwnerId && !hasSelected" :value="draft.openingOwnerId">当前记录 #{{ draft.openingOwnerId }} · 请核对资格</option><option v-for="owner in owners" :key="owner.id" :value="owner.id">{{ owner.displayName }}</option></select>
        <div class="actions pagination"><button type="button" :disabled="ownerPage<=1 || ownersLoading" @click="loadOwners(ownerPage-1)">上一页</button><span>第 {{ ownerPage }} 页 · {{ ownerTotal }} 人</span><button type="button" :disabled="ownerPage*20>=ownerTotal || ownersLoading" @click="loadOwners(ownerPage+1)">下一页</button></div>
        <label for="opening-fulfillment">计划出餐路径</label><select id="opening-fulfillment" v-model="draft.fulfillmentMode"><option :value="null">未选择（清空路径）</option><option value="KDS">后厨屏 KDS</option><option value="PRINT">打印出餐</option></select><p>此处记录计划选择，尚不证明设备可用或演练已通过。</p>
        <label for="opening-reason">保存原因</label><textarea id="opening-reason" v-model="draft.reason" maxlength="500" rows="2" required placeholder="填写此次设置或调整原因"></textarea>
        <p v-if="staleDraft" class="warning">当前资料已有更新，填写内容仍保留。核对后可采用最新版本，再明确保存。</p>
        <div class="actions"><button v-if="staleDraft" type="button" @click="useLatestVersion">核对后采用最新版本，保留草稿</button><button class="primary" type="submit" :disabled="staleDraft || !draft.reason.trim()">{{ busy ? '正在核对…' : '保存资料草稿' }}</button></div>
      </fieldset>
    </form>
  </section>
</template>
<style scoped>
.profile-section{margin:24px 0;padding:20px;border:1px solid var(--border);border-radius:12px;background:var(--card-bg);color:var(--n-800)}h2{font-size:16px;margin:0 0 8px}p{font-size:13px;line-height:1.6;color:var(--n-700);overflow-wrap:anywhere}fieldset{border:0;padding:16px 0 0;margin:0;min-width:0}legend{font-size:13px;color:var(--n-700)}label{display:block;margin:16px 0 8px;font-size:14px}input,select,textarea{box-sizing:border-box;width:100%;min-height:44px;border:1px solid var(--border);border-radius:8px;padding:10px;background:var(--card-bg);color:var(--n-800);font:inherit}button{border:1px solid var(--border);background:var(--card-bg);color:var(--n-800);border-radius:999px;padding:10px 16px;min-height:44px;font:inherit;font-size:13px;cursor:pointer}button:disabled{opacity:.55;cursor:default}.actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-top:14px}.primary{background:var(--brand-600);border-color:var(--brand-600);color:white}.search{display:flex;gap:10px}.search input{min-width:0}.search button{flex:none}.pagination{font-size:12px}.error{color:#a8231b}.pending,.warning{padding:14px;background:#fff4e0;border:1px solid #e9d0a4;border-radius:8px}.message{color:#0b7440}button:focus-visible,input:focus-visible,select:focus-visible,textarea:focus-visible{outline:2px solid var(--brand-600);outline-offset:2px}@media(max-width:700px){.profile-section{padding:16px}button,input,select{min-height:48px}}
</style>
