const decimal = (v, positive = false) => typeof v === 'string' && /^(0|[1-9]\d{0,18})$/.test(v) && (!positive || v !== '0') && (positive ? BigInt(v) <= 9223372036854775807n : BigInt(v) < 9223372036854775807n)
const keyValid = v => typeof v === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(v)
const fields = (v, keys) => v && typeof v === 'object' && !Array.isArray(v) && Object.keys(v).length === keys.length && keys.every(k => Object.hasOwn(v, k))
const fail = () => { throw new Error('开业资料原申请无法核对，请保留记录并联系负责人') }
export function validateOpeningProfile(p) {
  if (!fields(p,['version','openingOwnerId','openingOwnerName','ownerState','fulfillmentMode','updatedAt']) || !decimal(p.version)
    || p.openingOwnerId !== null && !decimal(p.openingOwnerId,true) || ![null,'KDS','PRINT'].includes(p.fulfillmentMode)
    || !['UNASSIGNED','ACTIVE','INVALID'].includes(p.ownerState) || p.openingOwnerName !== null && (typeof p.openingOwnerName !== 'string' || !p.openingOwnerName.trim())) fail()
  if (p.version === '0') { if (p.openingOwnerId !== null || p.openingOwnerName !== null || p.ownerState !== 'UNASSIGNED' || p.fulfillmentMode !== null || p.updatedAt !== null) fail() }
  else if (!Number.isSafeInteger(p.updatedAt) || p.updatedAt < 0 || (p.openingOwnerId === null) !== (p.ownerState === 'UNASSIGNED') || p.ownerState !== 'ACTIVE' && p.openingOwnerName !== null) fail()
  return p
}
export function profileBody(body) {
  if (!fields(body,['contractVersion','requestId','reason','expectedProfileVersion','openingOwnerId','fulfillmentMode']) || body.contractVersion !== 1 || !keyValid(body.requestId)
    || typeof body.reason !== 'string' || body.reason !== body.reason.trim() || !body.reason || body.reason.length > 500 || !decimal(body.expectedProfileVersion)
    || body.openingOwnerId !== null && !decimal(body.openingOwnerId,true) || ![null,'KDS','PRINT'].includes(body.fulfillmentMode)) fail()
  return body
}
export function validateProfileReceipt(entry, receipt) {
  const b=profileBody(entry.body)
  if (!fields(receipt,['contractVersion','operation','requestId','shopId','resourceId','resourceVersion','result','completedAt','replayed']) || receipt.contractVersion !== 1 || receipt.operation !== 'PROFILE_SAVE'
    || receipt.requestId !== b.requestId || receipt.shopId !== entry.target || !decimal(receipt.resourceId,true) || !decimal(receipt.resourceVersion,true)
    || BigInt(receipt.resourceVersion) !== BigInt(b.expectedProfileVersion)+1n || !Number.isSafeInteger(receipt.completedAt) || receipt.completedAt < 0 || typeof receipt.replayed !== 'boolean') fail()
  const p=validateOpeningProfile(receipt.result)
  if (p.version !== receipt.resourceVersion || p.openingOwnerId !== b.openingOwnerId || p.fulfillmentMode !== b.fulfillmentMode || p.openingOwnerName !== null || p.updatedAt !== receipt.completedAt
    || p.ownerState !== (b.openingOwnerId === null ? 'UNASSIGNED':'ACTIVE')) fail()
  return receipt
}
export function createOpeningProfileJournal(storage,{environment,tenantId,actorId}) {
  if (!environment || !decimal(tenantId,true) || !decimal(actorId,true)) fail()
  const scope=JSON.stringify([environment,tenantId,actorId]),prefix=`opening-profile:v1:${encodeURIComponent(scope)}:`
  const key=e=>prefix+e.target+':'+e.body.requestId
  function validate(e) { if (!fields(e,['version','scope','operation','target','body']) || e.version!==1 || e.scope!==scope || e.operation!=='PROFILE_SAVE' || !decimal(e.target,true)) fail(); profileBody(e.body); return e }
  function all() { const result=[];for(let i=0;i<storage.length;i++){const k=storage.key(i);if(!k?.startsWith(prefix)||k.startsWith(prefix+'draft:'))continue;let e;try{e=validate(JSON.parse(storage.getItem(k)))}catch{fail()}if(key(e)!==k)fail();result.push(e)}return result }
  function exact(e) {validate(e);if(storage.getItem(key(e))!==JSON.stringify(e))fail()}
  function remove(e){exact(e);storage.removeItem(key(e));if(storage.getItem(key(e))!==null)fail()}
  const draftKey=target=>prefix+'draft:'+target
  function draftValid(d,target) {if(!fields(d,['target','expectedProfileVersion','openingOwnerId','fulfillmentMode','reason']) || d.target!==target || !decimal(target,true) || !decimal(d.expectedProfileVersion) || d.openingOwnerId!==null&&!decimal(d.openingOwnerId,true) || ![null,'KDS','PRINT'].includes(d.fulfillmentMode) || typeof d.reason!=='string' || d.reason.length>500)fail();return d}
  return {
    retain(e){validate(e);if(storage.getItem(key(e))===null)storage.setItem(key(e),JSON.stringify(e));exact(e)},
    all:()=>all().filter(e=>e),exact,belongs:name=>name?.startsWith(prefix),
    save(target,body){if(all().some(e=>e.target===target))throw new Error('本店还有原申请待核对');const e=validate({version:1,scope,operation:'PROFILE_SAVE',target,body:JSON.parse(JSON.stringify(profileBody(body)))});if(storage.getItem(key(e))!==null)fail();storage.setItem(key(e),JSON.stringify(e));exact(e);return e},
    complete(e,r){validateProfileReceipt(e,r);remove(e)},
    discardRejected(e,code,r){if(![1000,1001,3013,3014].includes(code) || r?.contractVersion!==1 || r.operation!=='PROFILE_SAVE' || r.requestId!==e.body.requestId || r.state!=='NOT_FOUND' || r.receipt!==null)fail();remove(e)},
    readDraft(target){const raw=storage.getItem(draftKey(target));if(raw===null)return null;try{return draftValid(JSON.parse(raw),target)}catch{fail()}},
    writeDraft(d){draftValid(d,d.target);const raw=JSON.stringify(d);storage.setItem(draftKey(d.target),raw);if(storage.getItem(draftKey(d.target))!==raw)fail()},
    clearDraft(d){draftValid(d,d.target);if(storage.getItem(draftKey(d.target))!==JSON.stringify(d))fail();storage.removeItem(draftKey(d.target))},
  }
}
export const profileFailure=e=>({1000:'请核对资料内容和当前可选负责人',1001:'请明确填写负责人及出餐路径，未设置可选择清空',2003:'当前账号没有本店管理权限，原申请已保留',3013:'开业资料服务或原记录暂不可用，请保留原申请',3014:'资料版本或原申请已变化，请核对结果后重新确认'})[e?.code] || (['AbortError','TimeoutError'].includes(e?.name)?'等待响应超时，原申请已保留，请查询原结果':'暂时无法确认保存结果，请查询原申请')
