const kinds = ['POINT', 'GROWTH', 'PRINCIPAL', 'GIFT']
const sources = ['ORDER', 'REFUND', 'RECHARGE', 'ASSET_ADJUSTMENT', 'STORED_REFUND', 'NONE']
const id = value => typeof value === 'string' && /^\d+$/.test(value)
const invalid = () => new Error('流水响应不完整，请重试')
const nullableFen = value => value === null || Number.isSafeInteger(value)
const nullableTime = value => value === null || typeof value === 'string' && value.endsWith('+08:00') && Number.isFinite(Date.parse(value))
function mapStoredRefundDetail(value, businessNo) {
  const flow = value?.flow
  if (!value || value.unit !== 'FEN' || value.refundNo !== businessNo
    || !nullableFen(value.refundAmount) || value.refundAmount !== null && value.refundAmount <= 0
    || ![0, 1, 2].includes(value.status) || !nullableTime(value.createdAt) || !nullableTime(value.refundedAt)
    || !['COMPLETE', 'UNVERIFIED'].includes(value.integrity) || !Array.isArray(value.segments)
    || !flow || !id(flow.flowId) || ![flow.amount, flow.beforeBalance, flow.afterBalance].every(nullableFen)
    || !nullableTime(flow.occurredAt) || !['REFUND_DEBIT', 'CLOSED_RESTORE', 'UNVERIFIED'].includes(flow.effect)
    || !(flow.segmentSeq === null || Number.isSafeInteger(flow.segmentSeq) && flow.segmentSeq > 0)) throw invalid()
  const segments = value.segments.map(segment => {
    if (!segment || !Number.isSafeInteger(segment.seq) || segment.seq < 1
      || typeof segment.rechargeNo !== 'string' || !segment.rechargeNo
      || !nullableFen(segment.amount) || segment.amount !== null && segment.amount <= 0
      || ![0, 1, 2, null].includes(segment.status)
      || !['PROCESSING', 'SUCCESS', 'CLOSED', 'ABNORMAL', null].includes(segment.channelStatus)
      || !nullableTime(segment.channelConfirmedAt)) throw invalid()
    return { seq: segment.seq, rechargeNo: segment.rechargeNo, amount: segment.amount, status: segment.status,
      channelStatus: segment.channelStatus, channelConfirmedAt: segment.channelConfirmedAt }
  }).sort((a, b) => a.seq - b.seq)
  const total = segments.reduce((sum, segment) => sum + segment.amount, 0)
  if (value.integrity === 'COMPLETE' && (!segments.length || value.refundAmount === null
    || segments.some(segment => segment.amount === null) || new Set(segments.map(segment => segment.seq)).size !== segments.length
    || !Number.isSafeInteger(total) || total !== value.refundAmount)) throw invalid()
  if (flow.effect === 'REFUND_DEBIT' && (value.refundAmount === null || flow.amount !== -value.refundAmount || flow.segmentSeq !== null)
    || flow.effect === 'CLOSED_RESTORE' && (flow.amount === null || flow.amount <= 0 || segments.filter(segment =>
      segment.seq === flow.segmentSeq && segment.status === 2 && segment.amount === flow.amount).length !== 1)
    || flow.effect === 'UNVERIFIED' && flow.segmentSeq !== null) throw invalid()
  return { unit: 'FEN', refundNo: value.refundNo, refundAmount: value.refundAmount, status: value.status,
    createdAt: value.createdAt, refundedAt: value.refundedAt, integrity: value.integrity, segments,
    flow: { flowId: flow.flowId, amount: flow.amount, beforeBalance: flow.beforeBalance, afterBalance: flow.afterBalance,
      occurredAt: flow.occurredAt, effect: flow.effect, segmentSeq: flow.segmentSeq } }
}
export function mapAssetFlowSource(value, { includeDetail = true } = {}) {
  if (!value || !sources.includes(value.type) || typeof value.canOpen !== 'boolean'
    || value.businessNo != null && typeof value.businessNo !== 'string'
    || value.orderNo != null && typeof value.orderNo !== 'string') throw invalid()
  if (value.canOpen && (['ORDER', 'REFUND'].includes(value.type) ? !value.orderNo : !value.businessNo)) throw invalid()
  if (value.type === 'STORED_REFUND') {
    if (value.orderNo != null) throw invalid()
    return { type: value.type, businessNo: value.canOpen ? value.businessNo : null, canOpen: value.canOpen,
      reason: typeof value.reason === 'string' ? value.reason : '', orderNo: null,
      detail: value.canOpen && includeDetail ? mapStoredRefundDetail(value.detail, value.businessNo) : null }
  }
  return { type: value.type, businessNo: value.businessNo || '', canOpen: value.canOpen,
    reason: typeof value.reason === 'string' ? value.reason : '', orderNo: value.orderNo || '', detail: null }
}
export function mapAssetFlowPage(value, kind) {
  if (!kinds.includes(kind) || !value || !Number.isSafeInteger(value.page) || value.page < 1
    || !Number.isSafeInteger(value.pageSize) || value.pageSize < 1 || value.pageSize > 100
    || !Number.isSafeInteger(value.total) || value.total < 0 || !id(value.snapshotMaxId)
    || value.nextCursor != null && !id(value.nextCursor) || typeof value.hasMore !== 'boolean'
    || !Array.isArray(value.records) || value.records.length > value.pageSize) throw invalid()
  const records = value.records.map(row => {
    if (!row || !id(row.flowId) || row.kind !== kind || row.unit !== (['PRINCIPAL','GIFT'].includes(kind) ? 'FEN' : kind)
      || ![row.amount,row.beforeBalance,row.afterBalance].every(Number.isSafeInteger)
      || typeof row.occurredAt !== 'string' || !Number.isFinite(Date.parse(row.occurredAt))) throw invalid()
    return { flowId:row.flowId,kind:row.kind,bizType:row.bizType,bizNo:row.bizNo || '',occurredAt:row.occurredAt,
      amount:row.amount,beforeBalance:row.beforeBalance,afterBalance:row.afterBalance,unit:row.unit,
      remark:typeof row.remark === 'string' ? row.remark : '',source:mapAssetFlowSource(row.source, { includeDetail: false }) }
  })
  if (value.hasMore && (!records.length || !value.nextCursor) || records.length && value.nextCursor !== records[records.length - 1].flowId) throw invalid()
  return {page:value.page,pageSize:value.pageSize,total:value.total,snapshotMaxId:value.snapshotMaxId,
    nextCursor:value.nextCursor,hasMore:value.hasMore,records}
}
export function createAssetFlowState(kind) {
  return {kind,records:[],page:0,total:null,snapshotMaxId:null,nextCursor:null,hasMore:true,
    status:'IDLE',error:'',totalChanged:false,sequence:0,pending:null,context:'',failedRequest:null}
}
export function invalidateAssetFlow(state, clear = false) {
  const sequence = state.sequence + 1
  if (clear) Object.assign(state,createAssetFlowState(state.kind))
  state.sequence=sequence;state.pending=null
  if (state.status === 'LOADING') state.status=state.page ? 'SUCCESS' : 'IDLE'
}
export async function loadAssetFlowPage(state, {read, context, current = () => true, refresh = false, filters = {}}) {
  const scope = context()
  if (state.context !== scope) { invalidateAssetFlow(state,true);state.context=scope }
  if (state.pending && !refresh) return state.pending
  if (!refresh && !state.failedRequest && state.page > 0 && !state.hasMore) return
  const request = refresh ? {kind:state.kind,page:1,pageSize:20,...filters} : state.failedRequest || {
    kind:state.kind,page:state.page+1,pageSize:20,...filters,
    ...(state.page ? {snapshotMaxId:state.snapshotMaxId,cursorBeforeId:state.nextCursor} : {}) }
  const sequence=++state.sequence
  const live=()=>current()&&sequence===state.sequence&&scope===context()
  state.status='LOADING';state.error=''
  state.pending=(async()=>{
    try {
      const page=mapAssetFlowPage(await read(request),state.kind)
      if(!live())return
      if(page.page!==request.page||page.pageSize!==request.pageSize||request.page>1&&page.snapshotMaxId!==request.snapshotMaxId
        ||page.hasMore&&page.nextCursor===request.cursorBeforeId)throw invalid()
      const previousTotal=state.total
      const rows=request.page===1?[]:state.records
      const known=new Set(rows.map(r=>r.flowId))
      state.records=rows.concat(page.records.filter(row=>{if(known.has(row.flowId))return false;known.add(row.flowId);return true}))
      state.page=page.page;state.total=page.total;state.snapshotMaxId=page.snapshotMaxId;state.nextCursor=page.nextCursor;state.hasMore=page.hasMore
      state.totalChanged=previousTotal!=null&&previousTotal!==page.total;state.status='SUCCESS';state.failedRequest=null
    } catch(error) {
      if(live()){state.status='ERROR';state.error=error?.msg||error?.message||'流水读取失败，请重试';state.failedRequest=request}
    } finally {if(sequence===state.sequence)state.pending=null}
  })()
  return state.pending
}
export function flowValue(amount,unit,signed=false) {
  const prefix=signed&&amount>0?'+':''
  return unit==='FEN'?`${prefix}${amount<0?'-':''}¥${(Math.abs(amount)/100).toFixed(2)}`:`${prefix}${amount} ${unit==='POINT'?'积分':'成长值'}`
}
export function flowTime(value) {
  const time=Date.parse(value)
  return Number.isFinite(time)?new Date(time+8*3600000).toISOString().replace('T',' ').slice(0,19):'时间待核对'
}
export function assetSourceDestination(source) {
  if(!source.canOpen)return ''
  if(['ORDER','REFUND'].includes(source.type))return '/pages/order/index?orderNo='+encodeURIComponent(source.orderNo)
  if(source.type==='RECHARGE')return '/pages/stored/index?rechargeNo='+encodeURIComponent(source.businessNo)
  return ''
}
