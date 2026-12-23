export const ASSET_KINDS = Object.freeze({ POINT: '积分', GROWTH: '成长值', PRINCIPAL: '储值本金', GIFT: '赠送金' })

export function assetValue(value, kind, signed = false) {
  if (!Number.isSafeInteger(value)) return '不可用'
  const unit = kind === 'POINT' ? '积分' : kind === 'GROWTH' ? '成长值' : null
  const prefix = signed && value > 0 ? '+' : ''
  return unit ? `${prefix}${value} ${unit}` : `${prefix}¥${fenText(value)}`
}

export function fenText(value) {
  if (!Number.isSafeInteger(value)) return ''
  const amount = BigInt(value), absolute = amount < 0n ? -amount : amount
  return `${amount < 0n ? '-' : ''}${absolute / 100n}.${String(absolute % 100n).padStart(2, '0')}`
}

export function flowPage(value, query) {
  if (!value || value.page !== query.page || value.pageSize !== 20 || !Number.isSafeInteger(value.total) || value.total < 0
    || typeof value.snapshotMaxId !== 'string' || !/^\d+$/.test(value.snapshotMaxId) || typeof value.hasMore !== 'boolean' || !Array.isArray(value.records)
    || value.records.length > 20 || query.snapshotMaxId && value.snapshotMaxId !== query.snapshotMaxId
    || value.records.some(row => row.kind !== query.kind || !/^[1-9]\d*$/.test(row.flowId))
    || value.hasMore && (!value.records.length || value.nextCursor !== value.records.at(-1).flowId)) {
    throw new Error('流水分页响应不一致，请重试原页')
  }
  return value
}

export const ADJUSTMENT_STATUS = Object.freeze({ PENDING_REVIEW: '待异人复核（余额未变）', EXECUTING: '已批准，系统执行中（结果待核）', SUCCEEDED: '已执行成功', REJECTED: '已拒绝（未执行）', CANCELLED: '已取消（未执行）', FAILED: '执行失败', RECHECK_REQUIRED: '需要重新核对并复核' })
export function sourceFields(source) {
  const detail = source?.detail
  if (!source?.canOpen || !detail) return []
  if (source.type === 'STORED_REFUND') return storedRefundView(source).fields
  const status = source.type === 'ORDER' ? { 0: '待支付', 1: '已支付', 2: '制作中', 3: '已完成', 4: '已取消', 5: '退款中', 6: '已退款' }
    : source.type === 'REFUND' ? { 0: '退款处理中', 1: '退款成功', 2: '退款失败' }
    : source.type === 'RECHARGE' ? { 0: '待支付', 1: '已入账', 2: '已关闭' } : ADJUSTMENT_STATUS
  const common = [['status', '状态'], ['createdAt', '创建时间']]
  const definitions = {
    ORDER: [['orderNo', '订单号'], ['shopId', '原门店编号'], ...common, ['originAmount', '原价金额', 'money'], ['discountAmount', '优惠金额', 'money'], ['payAmount', '应付金额', 'money'], ['paidAt', '支付时间'], ['completedAt', '完成时间']],
    REFUND: [['refundNo', '退款单号'], ['orderNo', '原订单号'], ['shopId', '原门店编号'], ...common, ['refundAmount', '退款金额', 'money'], ['wxpayAmount', '微信退款', 'money'], ['cashAmount', '现金退款', 'money'], ['storedPrincipalAmount', '退回本金', 'money'], ['storedGiftAmount', '退回赠金', 'money'], ['pointBack', '回补积分', 'POINT'], ['growthBack', '冲回成长值', 'GROWTH'], ['reason', '退款原因'], ['refundedAt', '退款时间']],
    RECHARGE: [['rechargeNo', '充值单号'], ['planName', '充值档位'], ...common, ['rechargeAmount', '充值本金', 'money'], ['giftAmount', '赠送金', 'money'], ['refundedAmount', '已退本金', 'money'], ['paidAt', '入账时间']],
    ASSET_ADJUSTMENT: [['applicationNo', '申请号'], ['kind', '资产'], ...common, ['delta', '调整数量', 'asset'], ['before', '调整前', 'asset'], ['after', '调整后', 'asset'], ['reason', '原因'], ['applicantId', '申请账号'], ['reviewerId', '复核账号'], ['revision', '修订版本'], ['approvedAt', '批准时间'], ['executedAt', '执行时间']],
  }
  return (definitions[source.type] || []).map(([key, label, format]) => {
    const value = detail[key]
    const text = key === 'status' ? status[value] || '状态待核对' : key === 'kind' ? ASSET_KINDS[value] || '资产待核对'
      : format ? assetValue(value, format === 'money' ? 'PRINCIPAL' : format === 'asset' ? detail.kind : format, key === 'delta')
      : value == null || value === '' ? '未提供' : String(value)
    return { key, label, text }
  })
}

// This explicit source is read-only. Keep only the IF12 safe projection; never
// turn it into an order/refund navigation target or expose internal DTO fields.
export function storedRefundSource(source, row) {
  if (!source.detail) return { type: 'STORED_REFUND', canOpen: true, businessNo: source.businessNo, orderNo: null, reason: source.reason, detail: null }
  const detail = source.detail
  if (row.kind !== 'PRINCIPAL' || source.orderNo !== null || detail.unit !== 'FEN' || typeof detail.refundNo !== 'string'
    || detail.refundNo !== source.businessNo || detail.flow?.flowId !== row.flowId || !Array.isArray(detail.segments)) throw Error('储值退款来源与当前流水不一致，请重试来源')
  const pick = (value, keys) => Object.fromEntries(keys.map(key => [key, value?.[key] ?? null]))
  return { type: 'STORED_REFUND', canOpen: true, businessNo: source.businessNo, orderNo: null, reason: source.reason,
    detail: { ...pick(detail, ['unit','refundNo','refundAmount','status','createdAt','refundedAt','integrity']),
      flow: pick(detail.flow, ['flowId','amount','beforeBalance','afterBalance','occurredAt','effect','segmentSeq']),
      segments: detail.segments.map(item => pick(item, ['seq','rechargeNo','amount','status','channelStatus','channelConfirmedAt'])).sort((a, b) => a.seq - b.seq) } }
}
export function storedRefundView(source) {
  const detail = source?.canOpen && source.type === 'STORED_REFUND' && source.detail
  if (!detail) return null
  const text = value => value == null || value === '' ? '未提供' : String(value)
  const flow = detail.flow || {}, segments = detail.segments || []
  const complete = detail.integrity === 'COMPLETE' && Number.isSafeInteger(detail.refundAmount) && detail.refundAmount > 0 && segments.length > 0
    && segments.every(segment => Number.isSafeInteger(segment.seq) && segment.seq > 0 && typeof segment.rechargeNo === 'string' && segment.rechargeNo
      && Number.isSafeInteger(segment.amount) && segment.amount > 0)
    && new Set(segments.map(segment => segment.seq)).size === segments.length
    && segments.reduce((sum, segment) => sum + BigInt(segment.amount), 0n) === BigInt(detail.refundAmount)
  const validFlow = [flow.amount, flow.beforeBalance, flow.afterBalance].every(Number.isSafeInteger)
    && flow.beforeBalance >= 0 && flow.afterBalance >= 0 && BigInt(flow.afterBalance) - BigInt(flow.beforeBalance) === BigInt(flow.amount)
  const restored = flow.effect === 'CLOSED_RESTORE' && validFlow && flow.amount > 0
    && segments.some(segment => segment.seq === flow.segmentSeq && segment.status === 2 && segment.amount === flow.amount)
  const debited = flow.effect === 'REFUND_DEBIT' && validFlow && flow.amount < 0 && flow.amount === -detail.refundAmount && flow.segmentSeq === null
  const effect = restored ? `该退款分段关闭，本金已恢复到账户（第 ${flow.segmentSeq} 段）` : debited ? '原储值退款受理时扣减本金，不代表渠道退款已到账' : '本条流水与退款分段关系待核'
  const field = (key, label, value) => ({ key, label, text: value })
  return {
    fields: [field('refundNo','原储值退款号',text(detail.refundNo)), field('status','原退款状态',({ 0: '退款处理中', 1: complete ? '退款已完成' : '原单标记已完成，分段仍待核对', 2: '部分或全部分段已关闭，请核对分段' })[detail.status] || '状态待核对'),
      field('refundAmount','申请退款本金',assetValue(detail.refundAmount,'PRINCIPAL')),field('createdAt','申请时间',text(detail.createdAt)),field('refundedAt','退款时间',text(detail.refundedAt)),
      field('effect','本条流水含义',effect),field('flowId','流水编号',text(flow.flowId)),field('amount','本条本金变动',assetValue(flow.amount,'PRINCIPAL',true)),
      field('beforeBalance','变动前本金',assetValue(flow.beforeBalance,'PRINCIPAL')),field('afterBalance','变动后本金',assetValue(flow.afterBalance,'PRINCIPAL')),field('occurredAt','流水时间',text(flow.occurredAt))],
    warning: !complete || !restored && !debited ? source.reason || '来源或流水关系尚未完整核对，请核对原退款和全部分段' : '',
    segments: segments.map((segment, index) => ({ key: `${segment.seq}:${index}`, seq: Number.isSafeInteger(segment.seq) ? segment.seq : '待核', rechargeNo: text(segment.rechargeNo), amount: assetValue(segment.amount,'PRINCIPAL'),
      status: ({ 0: '待处理', 1: '已确认退款', 2: '已关闭' })[segment.status] || '历史记录待核', channelStatus: ({ PROCESSING: '处理中', SUCCESS: '成功', CLOSED: '关闭', ABNORMAL: '异常' })[segment.channelStatus] || '未核实', channelConfirmedAt: text(segment.channelConfirmedAt) })) }
}
