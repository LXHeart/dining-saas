// IF-CR02-05: one immutable command, persisted without credentials per actor/merchant.
export const ADVANCE_ACTIONS = Object.freeze({4:'INITIALIZE',5:'CONFIRM_DEPLOY',6:'OPEN'})
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const identifier = value => typeof value === 'string' && /^\d+$/.test(value)
const prefix = actorId => `dining-platform:onboarding:v1:${actorId}:`
const key = intent => `${prefix(intent.actorId)}${intent.merchantId}`
export function advanceBody(intent) {
  if (!intent || typeof intent.requestId !== 'string' || !UUID.test(intent.requestId) || !Number.isInteger(intent.expectedStep) || !ADVANCE_ACTIONS[intent.expectedStep] || ADVANCE_ACTIONS[intent.expectedStep] !== intent.action) throw new Error('开通操作意图不完整，请重新读取详情后确认')
  return {requestId:intent.requestId,expectedStep:intent.expectedStep,action:intent.action}
}
export function makeAdvanceIntent(actorId, target, uuid = () => crypto.randomUUID()) {
  const intent = {version:1,actorId:String(actorId ?? ''),merchantId:String(target?.merchantId ?? ''),name:String(target?.name || ''),expectedStep:target?.currentStep,action:ADVANCE_ACTIONS[target?.currentStep],requestId:uuid()}
  return Object.freeze(validateIntent(intent, intent.actorId))
}
function validateIntent(intent, actorId) {
  if (intent?.version !== 1 || !identifier(intent.actorId) || intent.actorId !== actorId || !identifier(intent.merchantId) || typeof intent.name !== 'string') throw new Error('原开通操作记录无法核对，请联系管理员')
  advanceBody(intent)
  return intent
}
export function readAdvanceIntents(actorId, storage = localStorage) {
  actorId=String(actorId ?? '')
  if (!identifier(actorId)) return []
  const result=[]
  for(let i=0;i<storage.length;i++) {
    const name=storage.key(i)
    if(!name?.startsWith(prefix(actorId))) continue
    const intent=validateIntent(JSON.parse(storage.getItem(name)),actorId)
    if(name!==key(intent)) throw new Error('原开通操作与保存对象不一致')
    result.push(Object.freeze(intent))
  }
  return result
}
export function saveAdvanceIntent(intent, storage = localStorage) {
  validateIntent(intent,intent.actorId)
  const previous=storage.getItem(key(intent))
  if(previous) {
    const saved=validateIntent(JSON.parse(previous),intent.actorId)
    if(JSON.stringify(advanceBody(saved))!==JSON.stringify(advanceBody(intent))) throw new Error('该商户已有待核对的原操作，请先恢复')
  }
  storage.setItem(key(intent),JSON.stringify(intent))
}
export function clearAdvanceIntent(intent, storage = localStorage) {
  const saved=storage.getItem(key(intent))
  if(saved && JSON.parse(saved).requestId===intent.requestId) storage.removeItem(key(intent))
}
export function validateAdvanceResult(intent,result) {
  if(!result || result.requestId!==intent.requestId || result.expectedStep!==intent.expectedStep || result.action!==intent.action || !['SUCCEEDED','STEP_CHANGED','NOT_READY'].includes(result.outcome) || String(result.detail?.merchantId)!==intent.merchantId || !Number.isInteger(result.detail?.currentStep)) throw new Error('原开通操作的结果尚未核对，请保留原请求继续查询')
  return result
}
