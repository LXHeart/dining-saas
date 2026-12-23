/** One durable intent per verified subject. Login/payment credentials stay out;
 * the opaque quote proof is part of the original request and must survive replay. */
export function checkoutScope(environment, appId, identity) {
  if (!identity || !['GUEST','MEMBER'].includes(identity.identityType) || !(identity.customerId || identity.memberId)) return null
  return JSON.stringify([environment,appId,identity.customerId?'CUSTOMER':'MEMBER',identity.customerId||identity.memberId])
}
const clone = value => JSON.parse(JSON.stringify(value))
const equal = (a, b) => JSON.stringify(a) === JSON.stringify(b)
export function isTerminalQuoteRejection(error, record) {
  const data = error?.data
  return !!record && !record.orderNo && error?.code === 3014 && data?.kind === 'ORDER_QUOTE_REJECTED'
    && data.version === 1 && data.terminal === true && data.outcome === 'NOT_ACCEPTED'
    && data.requestId === record.requestId && data.quoteProof === (record.request.quoteProof ?? null)
    && ['QUOTE_CHANGED', 'QUOTE_CONTEXT_CHANGED', 'QUOTE_UNAVAILABLE', 'QUOTE_REQUIRED'].includes(data.reason)
    && (data.reason === 'QUOTE_REQUIRED' ? record.request.quoteProof == null : typeof record.request.quoteProof === 'string' && record.request.quoteProof.length > 0)
    && Array.isArray(data.affected) && data.affected.every(item => ['DISH', 'SKU', 'SPEC', 'COUPON'].includes(item?.type) && typeof item.id === 'string' && item.id.length > 0)
}
export function createCheckoutRecovery({scope,storage,create,query,isCurrent,bindDraft}) {
  const key=`dining.checkout.v1.${scope}`
  let pending=clone(storage.get(key) || null),busy=false
  if(pending && (pending.schemaVersion!==1 || pending.scope!==scope || !pending.requestId || !pending.request || !Array.isArray(pending.request.items)
    || (pending.rejection && !isTerminalQuoteRejection({ code: 3014, data: pending.rejection }, pending))))throw new Error('原点单记录需核对，请保留记录并联系店员')
  const ensure=()=>{if(!isCurrent())throw new Error('身份已变化，请重新确认原订单')}
  const matches = expected => {
    ensure()
    if (!equal(pending, expected) || !equal(storage.get(key) || null, expected)) throw new Error('原点单申请已变化，请重新读取')
  }
  const save=(value, expected=pending)=>{
    matches(expected)
    storage.set(key,clone(value))
    if(!equal(storage.get(key) || null,value))throw new Error('原点单申请未能保存，请恢复本机存储后再试')
    pending=clone(value)
  }
  async function readOriginal(){
    const captured=clone(pending);matches(captured)
    const orderNo=captured.orderNo,order=await query(orderNo);matches(captured)
    if(!order || order.orderNo!==orderNo)throw new Error('原订单回执不匹配，请保留申请并联系店员')
    return order
  }
  async function guarded(work){ensure();if(busy)return null;busy=true;try{return await work()}finally{busy=false}}
  function bindReplacement() {
    const captured = clone(pending); matches(captured)
    if (!captured.draftBinding || captured.draftBinding.bound === true) return
    if (bindDraft?.(clone(captured)) !== true) throw new Error('已确认草稿尚未绑定，原申请已保留，请重新核对')
    matches(captured)
    save({ ...captured, draftBinding: { ...captured.draftBinding, bound: true } }, captured)
  }
  async function send(){
    bindReplacement()
    const captured=clone(pending);matches(captured)
    if(captured.rejection || captured.orderNo)throw new Error('原申请已有终局结果，请重新读取')
    let result
    try { result = await create(clone(captured.request), captured.requestId) }
    catch(error) {
      matches(captured)
      // Only the committed, typed receipt closes every execution of this key.
      if(isTerminalQuoteRejection(error,captured))save({...captured,rejection:clone(error.data)},captured)
      throw error
    }
    matches(captured)
    if(!result?.orderNo)throw new Error('下单结果尚未确认，请保留原申请核对')
    save({...captured,orderNo:result.orderNo},captured);return result
  }
  const intent = (request,requestId,draftVersion,quoteSnapshot) => ({schemaVersion:1,scope,requestId,request:clone(request),orderNo:null,
    ...(draftVersion!==undefined?{draftVersion}:{}),...(quoteSnapshot?{quoteSnapshot:clone(quoteSnapshot)}:{})})
  return {
    pending:()=>clone(pending),
    start: (request, requestId, draftVersion, quoteSnapshot) => guarded(async () => {
      if (pending || storage.get(key)) throw new Error('请先核对原点单申请')
      save(intent(request,requestId,draftVersion,quoteSnapshot));return send()
    }),
    startReplacement: (original,request,requestId,draftVersion,quoteSnapshot,draftBinding) => guarded(async()=>{
      matches(original)
      if(!original?.rejection || !isTerminalQuoteRejection({code:3014,data:original.rejection},original)
        || !requestId || requestId===original.requestId || request.sessionNo!==original.request.sessionNo
        || !draftBinding?.checkoutKey || !draftBinding.context || !['MEMBER','GUEST'].includes(draftBinding.identityType)
        || !Number.isSafeInteger(draftBinding.identityVersion) || !Number.isSafeInteger(draftVersion))throw new Error('原拒绝申请或替代报价不匹配，请重新核对')
      save({ ...intent(request,requestId,draftVersion,quoteSnapshot), draftBinding: { ...clone(draftBinding), bound: false } },original)
      return send()
    }),
    resume:()=>guarded(async()=>{if(!pending)return null;matches(pending);if(pending.rejection)return null;if(!pending.orderNo)await send();return readOriginal()}),
    read:()=>guarded(async()=>{if(!pending?.orderNo)return null;return readOriginal()}),
    finish:orderNo=>{ensure();if(!orderNo || pending?.rejection || pending?.orderNo!==orderNo)throw new Error('原订单不匹配');save(null)}
  }
}
