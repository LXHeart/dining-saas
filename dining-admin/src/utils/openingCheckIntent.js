import { validateOpeningProfile } from './openingProfileIntent.js'
import { tradingText } from './shopCalendarIntent.js'
export const checkCodes=['SERVICE','SHOP','MENU','STAFF','TABLE_CONFIG','PAYMENT_CONFIG','FULFILLMENT_SELECTION','OWNER','APP_SUBJECT','APP_CATEGORY_TRADE','APP_PRIVACY_LOGIN','APP_AUTH_RELEASE','PAYMENT_REAL','SCAN_REAL','FULFILLMENT_REAL']
export const sourceDomains=['SHOP.CALENDAR','SHOP.FULFILLMENT','SHOP.MATERIAL','SHOP.MENU','SHOP.OWNER','SHOP.SHOP','SHOP.TABLE','TENANT.APP','TENANT.PAYMENT','TENANT.SERVICE','TENANT.STAFF']
export const checkDependencies={SERVICE:['TENANT.SERVICE'],SHOP:['SHOP.CALENDAR','SHOP.SHOP','TENANT.SERVICE'],MENU:['SHOP.MENU'],STAFF:['TENANT.STAFF'],TABLE_CONFIG:['SHOP.TABLE'],PAYMENT_CONFIG:['TENANT.PAYMENT'],FULFILLMENT_SELECTION:['SHOP.FULFILLMENT'],OWNER:['SHOP.OWNER','TENANT.STAFF'],APP_SUBJECT:['SHOP.MATERIAL','TENANT.APP'],APP_CATEGORY_TRADE:['SHOP.MATERIAL','TENANT.APP'],APP_PRIVACY_LOGIN:['SHOP.MATERIAL','TENANT.APP'],APP_AUTH_RELEASE:['SHOP.MATERIAL','TENANT.APP'],PAYMENT_REAL:['SHOP.MATERIAL','TENANT.APP','TENANT.PAYMENT'],SCAN_REAL:['SHOP.MATERIAL','SHOP.TABLE','TENANT.APP'],FULFILLMENT_REAL:['SHOP.FULFILLMENT','SHOP.MATERIAL','SHOP.MENU']}
export const externalCheckCodes=checkCodes.slice(8)
export const checkTitles=['服务与权益','门店资料与营业日历','菜单结构','人员与门店授权','桌台与入口配置','支付配置','演练出餐路径','开业负责人','小程序主体认证','类目与交易规范','隐私与登录','授权与发布','真实收退款','真机扫码落店','实际出餐链路']
const required=checkCodes.filter(c=>!['PAYMENT_CONFIG',...externalCheckCodes].includes(c))
const decimal=(v,positive=false)=>typeof v==='string'&&/^(0|[1-9]\d{0,18})$/.test(v)&&(!positive||v!=='0')&&BigInt(v)<=9223372036854775807n
const version=v=>decimal(v)&&BigInt(v)<9223372036854775807n
const fields=(v,keys)=>v&&typeof v==='object'&&!Array.isArray(v)&&Object.keys(v).length===keys.length&&keys.every(k=>Object.hasOwn(v,k))
const fail=()=>{throw new Error('检查或材料记录需要重新核对，请保留原申请')}
const same=(a,b)=>JSON.stringify(sorted(a))===JSON.stringify(sorted(b))
const copy=v=>JSON.parse(JSON.stringify(v))
const time=v=>Number.isSafeInteger(v)&&v>=0
// Java String.trim removes only U+0000..U+0020; keep the same canonical text across clients.
export const openingTrim=v=>v.replace(/^[\x00-\x20]+|[\x00-\x20]+$/g,'')
const text=(v,max,nullable=false)=>nullable&&v===null||typeof v==='string'&&v===openingTrim(v)&&v.length>0&&v.length<=max
function sorted(v){if(Array.isArray(v))return v.map(sorted);if(v&&typeof v==='object')return Object.fromEntries(Object.keys(v).sort().map(k=>[k,sorted(v[k])]));return v}
export async function openingHash(v){if(!globalThis.crypto?.subtle)throw new Error('当前连接无法核验检查记录，请在安全连接中重试');return [...new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(JSON.stringify(sorted(v)))))].map(n=>n.toString(16).padStart(2,'0')).join('')}
export function validateSources(values,domains,tenant,shop){
 if(!Array.isArray(values)||values.length!==domains.length)fail()
 for(let i=0;i<values.length;i++){const s=values[i];if(!fields(s,['scopeType','scopeId','domain','revision','coverage'])||`${s.scopeType}.${s.domain}`!==domains[i]||!decimal(s.scopeId,true)||s.scopeId!==(s.scopeType==='TENANT'?tenant:shop)||s.coverage!=='INCOMPLETE'||s.revision!==null&&(!decimal(s.revision,true)||!version(s.revision)))fail()}
 return values
}
const factKeys={SERVICE:['serviceState','allowed','reason'],SHOP:['lifecycle','profileComplete','calendarStatus'],MENU:['eligibleSkuCount','invalidConfigurationCount','availabilityScope'],STAFF:['activeScopedCount'],TABLE_CONFIG:['enabledCount','invalidCount','scanVerified'],PAYMENT_CONFIG:['configured','validationSource','activeVersion','localStatus'],FULFILLMENT_SELECTION:['mode','scope'],OWNER:['assigned','activeInScope']}
export function validateEvaluation(e,code,tenant,shop,at,saved=false){
 if(!fields(e,['result','sourceState','evidenceLevel','reasonCodes','evaluatedAt','validUntil','sourceVersions','facts','material'])||!['PASS','FAIL','UNKNOWN'].includes(e.result)||e.evaluatedAt!==at||!time(at)||e.validUntil!==null&&(!time(e.validUntil)||e.validUntil<=at)||!['AVAILABLE','MISSING_CONFIGURATION','INVALID_CONFIGURATION','UNVERIFIED_EXTERNAL','WRITER_UNCOVERED','MATERIAL_RECORDED'].includes(e.sourceState)||!['LOCAL_FACT','MATERIAL_ONLY','NONE'].includes(e.evidenceLevel)||!Array.isArray(e.reasonCodes)||new Set(e.reasonCodes).size!==e.reasonCodes.length||e.reasonCodes.some(c=>!reasonCodes.has(c)))fail()
 validateSources(e.sourceVersions,checkDependencies[code],tenant,shop)
 if(saved&&(e.result!=='UNKNOWN'||e.sourceState!=='WRITER_UNCOVERED'||!e.reasonCodes.includes('WRITER_UNCOVERED'))||externalCheckCodes.includes(code)&&e.result!=='UNKNOWN')fail()
 if(!Array.isArray(e.facts)||!same(e.facts.map(f=>f.key),factKeys[code]||['evidenceAvailable'])||e.facts.some(f=>!fields(f,['key','value'])||!(f.value===null||typeof f.value==='boolean'||typeof f.value==='string'||Number.isSafeInteger(f.value)&&f.value>=0)))fail()
 if(e.material!==null){if(!externalCheckCodes.includes(code)||!fields(e.material,['id','status','createdAt'])||!decimal(e.material.id,true)||e.material.status!=='PENDING'||!time(e.material.createdAt)||e.material.createdAt>at||e.evidenceLevel!=='MATERIAL_ONLY'||!e.reasonCodes.includes('MATERIAL_PENDING'))fail()}else if(e.evidenceLevel==='MATERIAL_ONLY')fail()
 return e
}
const reasonCodes=new Set(['WRITER_UNCOVERED','MATERIAL_PENDING','SHOP_PROFILE_INCOMPLETE','SHOP_CALENDAR_UNCONFIGURED','SHOP_CALENDAR_INVALID','SHOP_ARCHIVED','SHOP_UNVERIFIED','MENU_EMPTY','MENU_INVALID_CONFIGURATION','MENU_NO_ENABLED_SKU','SKU_SOURCE_UNVERIFIED','SPEC_SKU_MAPPING_UNVERIFIED','STAFF_MISSING','STAFF_ROLE_UNCONFIGURED','STAFF_AUTHORIZATION_UNVERIFIED','TABLE_MISSING','TABLE_INVALID_CONFIGURATION','PAYMENT_UNCONFIGURED','PAYMENT_NOT_ACTIVE','PAYMENT_METADATA_INVALID','PAYMENT_CONFIGURATION_ERROR','PAYMENT_FIELDS_MISSING','PAYMENT_VERIFICATION_REQUIRED','FULFILLMENT_SIMULATOR_NOT_AVAILABLE','OWNER_INVALID','FULFILLMENT_NOT_SELECTED','OWNER_UNASSIGNED','EXTERNAL_EVIDENCE_NOT_VERIFIED','CONFIGURATION_READ_LIMIT','NOT_STARTED','RESTRICTED_NEW','ENDED','DISABLED','UNAVAILABLE','UNCONFIGURED','MERCHANT_UNAVAILABLE','SHOP_UNAVAILABLE','SOURCE_CONFLICT','CAPABILITY_DISABLED','SHOP_CONTEXT_REQUIRED'])
export function validateB1bView(v,shop,tenant){
 if(!fields(v,['contractVersion','shopId','evaluatedAt','zone','profile','sourceVersions','items','latestRunId','localReadiness','realReadiness','supportedOperations','requiredForRehearsal','canStartRehearsal','startBlockedReasons','trading'])||v.contractVersion!==1||!decimal(shop,true)||v.shopId!==shop||!time(v.evaluatedAt)||v.zone!=='Asia/Shanghai'||v.localReadiness!=='UNKNOWN'||v.realReadiness!=='NOT_VERIFIED'||v.canStartRehearsal!==false||!same(v.supportedOperations,['READ','PROFILE_SAVE','CHECK_RUN','MATERIAL_ADD'])||!same(v.requiredForRehearsal,required)||tradingText(v.trading,shop)==='接单状态待核对'||v.trading.evaluatedAt!==v.evaluatedAt)fail()
 tenant??=v.sourceVersions?.find(s=>s.scopeType==='TENANT')?.scopeId;if(!decimal(tenant,true))fail();validateSources(v.sourceVersions,sourceDomains,tenant,shop);validateOpeningProfile(v.profile)
 const hasRun=v.latestRunId!==null;if(hasRun&&!decimal(v.latestRunId,true)||!same(v.startBlockedReasons,hasRun?['REHEARSAL_NOT_IMPLEMENTED']:['CHECK_NOT_SAVED'])||!Array.isArray(v.items)||v.items.length!==15)fail()
 for(let n=0;n<15;n++){const i=v.items[n],r=i.repair;if(!fields(i,['code','title','requiredForRehearsal','live','last','effectiveResult','effectiveState','invalidationReasons','repair'])||i.code!==checkCodes[n]||typeof i.title!=='string'||!i.title||i.requiredForRehearsal!==required.includes(i.code)||i.effectiveResult!=='UNKNOWN'||i.effectiveState!==(hasRun?'STALE':'UNCHECKED')||!fields(r,['routeKey','shopId','enabled','disabledReason'])||r.shopId!==shop||typeof r.enabled!=='boolean'||!['SHOP','SERVICE','MENU','STAFF','TABLE','PAYMENT','APP','OPENING',null].includes(r.routeKey)||r.enabled&&r.disabledReason!==null||!r.enabled&&!['TARGET_PERMISSION_REQUIRED','TARGET_NOT_IMPLEMENTED'].includes(r.disabledReason)||r.enabled&&r.routeKey==='OPENING'&&!['OWNER','FULFILLMENT_SELECTION'].includes(i.code))fail()
  validateEvaluation(i.live,i.code,tenant,shop,v.evaluatedAt);if(i.live.sourceVersions.some(s=>!v.sourceVersions.some(t=>same(s,t))))fail()
  if(!hasRun){if(i.last!==null||!same(i.invalidationReasons,['CHECK_NOT_SAVED']))fail();continue}
  const last=i.last;if(!fields(last,['runId','checkerVersion','checkedAt','original'])||last.runId!==v.latestRunId||last.checkerVersion!=='opening-local-v1'||!time(last.checkedAt))fail();validateEvaluation(last.original,i.code,tenant,shop,last.checkedAt,true)
  const reasons=['WRITER_UNCOVERED'];if(!same(last.original.sourceVersions,i.live.sourceVersions))reasons.push('SOURCE_CHANGED');if(last.original.validUntil!==null&&v.evaluatedAt>=last.original.validUntil)reasons.push('TIME_BOUNDARY_REACHED');if(!same(i.invalidationReasons,reasons))fail()
 }
 return v
}
export function checkBody(operation,b,tenant,shop){
 const check=operation==='CHECK_RUN';if(!check&&operation!=='MATERIAL_ADD')fail()
 if(!fields(b,check?['contractVersion','requestId','reason','expectedProfileVersion','expectedSourceVersions']:['contractVersion','requestId','reason','checkCode','reference','note','expectedSourceVersions'])||b.contractVersion!==1||typeof b.requestId!=='string'||!/^[A-Za-z0-9_-]{1,64}$/.test(b.requestId)||!text(b.reason,500)||check&&!version(b.expectedProfileVersion)||!check&&(!externalCheckCodes.includes(b.checkCode)||!text(b.reference,1000)||!text(b.note,1000,true)))fail()
 validateSources(b.expectedSourceVersions,check?sourceDomains:checkDependencies[b.checkCode],tenant,shop);return b
}
export function validateMaterial(m,tenant,shop){if(!fields(m,['id','shopId','checkCode','reference','note','status','actorId','createdAt','sourceVersions'])||!decimal(m.id,true)||m.shopId!==shop||!externalCheckCodes.includes(m.checkCode)||!text(m.reference,1000)||!text(m.note,1000,true)||m.status!=='PENDING'||!decimal(m.actorId,true)||!time(m.createdAt))fail();validateSources(m.sourceVersions,checkDependencies[m.checkCode],tenant,shop);if(m.sourceVersions.find(s=>s.domain==='MATERIAL')?.revision===null)fail();return m}
export async function validateRun(run,tenant,shop){
 if(!fields(run,['id','shopId','checkerVersion','profileVersion','actorId','checkedAt','sourceVersions','items','resultHash'])||!decimal(run.id,true)||run.shopId!==shop||run.checkerVersion!=='opening-local-v1'||!version(run.profileVersion)||!decimal(run.actorId,true)||!time(run.checkedAt)||!Array.isArray(run.items)||run.items.length!==15||!/^[a-f0-9]{64}$/.test(run.resultHash))fail()
 validateSources(run.sourceVersions,sourceDomains,tenant,shop)
 for(let n=0;n<15;n++){const i=run.items[n];if(!fields(i,['code','evaluation'])||i.code!==checkCodes[n])fail();validateEvaluation(i.evaluation,i.code,tenant,shop,run.checkedAt,true);if(i.evaluation.sourceVersions.some(s=>!run.sourceVersions.some(t=>same(t,s))))fail()}
 const data=copy(run);delete data.resultHash;if(await openingHash(data)!==run.resultHash)fail();return run
}
export async function validateCheckReceipt(e,r,tenant,actor){
 const b=checkBody(e.operation,e.body,tenant,e.target)
 if(!fields(r,['contractVersion','operation','requestId','shopId','resourceId','resourceVersion','result','completedAt','replayed'])||r.contractVersion!==1||r.operation!==e.operation||r.requestId!==b.requestId||r.shopId!==e.target||!decimal(r.resourceId,true)||r.resourceVersion!=='1'||!time(r.completedAt)||typeof r.replayed!=='boolean'||r.result?.id!==r.resourceId||r.result?.actorId!==actor)fail()
 if(e.operation==='CHECK_RUN'){await validateRun(r.result,tenant,e.target);if(r.result.checkedAt!==r.completedAt||r.result.profileVersion!==b.expectedProfileVersion||!same(r.result.sourceVersions,b.expectedSourceVersions))fail()}
 else{const m=validateMaterial(r.result,tenant,e.target);const expected=b.expectedSourceVersions.map(s=>s.domain==='MATERIAL'?{...s,revision:String(BigInt(s.revision??'0')+1n)}:s);if(m.createdAt!==r.completedAt||m.checkCode!==b.checkCode||m.reference!==b.reference||m.note!==b.note||!same(expected,m.sourceVersions))fail()}
 return r
}
export function createOpeningCheckJournal(storage,{environment,tenantId,actorId}){
 if(!environment||!decimal(tenantId,true)||!decimal(actorId,true))fail();const scope=JSON.stringify([environment,tenantId,actorId]),prefix=`opening-check:v1:${encodeURIComponent(scope)}:`
 const key=e=>prefix+e.target+':'+e.operation+':'+e.body.requestId
 const validate=e=>{if(!fields(e,['version','scope','operation','target','body'])||e.version!==1||e.scope!==scope||!decimal(e.target,true))fail();checkBody(e.operation,e.body,tenantId,e.target);return e}
 const exact=e=>{validate(e);if(storage.getItem(key(e))!==JSON.stringify(e))fail()}
 const all=()=>{const result=[];for(let i=0;i<storage.length;i++){const k=storage.key(i);if(!k?.startsWith(prefix)||k.startsWith(prefix+'draft:'))continue;let e;try{e=validate(JSON.parse(storage.getItem(k)))}catch{fail()}if(key(e)!==k)fail();result.push(e)}return result}
 const remove=e=>{exact(e);storage.removeItem(key(e));if(storage.getItem(key(e))!==null)fail()}
 const draftKey=shop=>prefix+'draft:'+shop
 const draftValid=d=>{if(!fields(d,['target','reason','materialCode','reference','note','materialReason'])||!decimal(d.target,true)||typeof d.reason!=='string'||d.reason.length>500||!externalCheckCodes.includes(d.materialCode)||typeof d.reference!=='string'||d.reference.length>1000||typeof d.note!=='string'||d.note.length>1000||typeof d.materialReason!=='string'||d.materialReason.length>500)fail();return d}
 return {all,exact,belongs:k=>k?.startsWith(prefix),retain(e){validate(e);if(storage.getItem(key(e))===null)storage.setItem(key(e),JSON.stringify(e));exact(e)},
 save(target,operation,body){if(all().some(e=>e.target===target))throw new Error('本店还有检查或材料原申请待核对');const e=validate({version:1,scope,target,operation,body:copy(body)});if(storage.getItem(key(e))!==null)fail();storage.setItem(key(e),JSON.stringify(e));exact(e);return e},
 async complete(e,r,current=()=>true){await validateCheckReceipt(e,r,tenantId,actorId);if(!current())return false;remove(e);return true},
 discardRejected(e,code,r){if(![1000,1001,3013,3014].includes(code)||!fields(r,['contractVersion','operation','requestId','state','receipt'])||r.contractVersion!==1||r.operation!==e.operation||r.requestId!==e.body.requestId||r.state!=='NOT_FOUND'||r.receipt!==null)fail();remove(e)},
 readDraft(target){const raw=storage.getItem(draftKey(target));if(raw===null)return null;try{const d=draftValid(JSON.parse(raw));if(d.target!==target)fail();return d}catch{fail()}},
 writeDraft(d){draftValid(d);const raw=JSON.stringify(d);storage.setItem(draftKey(d.target),raw);if(storage.getItem(draftKey(d.target))!==raw)fail()},
 }
}
export const checkFailure=e=>({1000:'请核对填写内容',1001:'请补齐必填内容',2003:'当前账号无本店权限，原申请已保留',3013:'检查服务或原记录暂不可用，请保留原申请',3014:'检查依据已变化，请查询原结果后刷新并重新确认'})[e?.code]||(['AbortError','TimeoutError'].includes(e?.name)?'等待响应超时，原申请已保留，请查询原结果':'暂时无法确认结果，请查询原申请')
export const invalidationText=reason=>({WRITER_UNCOVERED:'部分配置变更尚不能完整跟踪，本次记录暂不能确认有效。',SOURCE_CHANGED:'相关配置或材料已变化，请重新检查。',TIME_BOUNDARY_REACHED:'已到有效期边界，请重新检查。',CHECKER_CHANGED:'检查规则已更新，请重新检查。'})[reason]||'请重新核对当前状态。'
