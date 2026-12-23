const phases = { PREPARED: '计划已准备，尚未交付', HANDOVER_PENDING: '现金交付待核对', CONFIRMED: '退款处理中，正在核对渠道结果', CANCELLED: '退款计划已取消', FAILED: '退款已终止', LEGACY_REVIEW: '历史退款待核对' }
const channels = { PROCESSING: '渠道处理中', SUCCESS: '渠道已确认成功', CLOSED: '渠道已关闭', ABNORMAL: '渠道退款异常，需原商户处理并继续查询' }
const points = { NOT_REQUIRED: '无需回收赠积分', COMPLETED: '赠积分回收已完成', SHORTFALL: '赠积分已按可用余额回收，剩余短收不追扣', PENDING_REVIEW: '历史赠积分回收待核对', WAIVED_LEGACY: '历史规则无法核实，赠积分回收已豁免' }
export function refundState(plan) {
  const recorded = plan?.status === 1 && plan?.executionPhase === 'COMPLETED'
  const legacy = !!plan && (plan.channelStatus === 'LEGACY_UNVERIFIED' || (recorded && plan.wxpayAmount !== 0 && !plan.channelStatus))
  const confirmed = recorded && !legacy && !!plan.result && !!plan.refundedAt
    && (plan.wxpayAmount === 0 || plan.channelStatus === 'SUCCESS')
  return {
    recorded, confirmed, needsReview: legacy || (recorded && !confirmed),
    title: legacy ? '历史渠道待核实（保留原账务记录）' : recorded ? (confirmed ? '退款已完成' : '已记录退款完成，历史渠道待核实')
      : plan?.channelStatus === 'ABNORMAL' ? channels.ABNORMAL
        : plan?.status === 2 ? (phases[plan.executionPhase] || '退款已终止')
          : phases[plan?.executionPhase] || '退款结果待核对',
    channel: legacy ? '缺少可信渠道证据，请核对原退款单；不会重新申请退款' : channels[plan?.channelStatus] || (recorded && !confirmed ? '历史渠道结果待核实' : plan?.wxpayAmount > 0 ? '渠道结果尚未确认' : ''),
    points: points[plan?.pointRecoveryState] || (recorded ? '历史赠积分回收记录未提供' : ''),
  }
}

// Stored refunds use their own parent/segment DTO, not the order plan's phase/result.
export function storedRefundState(value) {
  const segments = value?.segments
  const recorded = value?.state === 'COMPLETED' && value?.status === 1
  const missing = !!value && (value.channelStatus === 'LEGACY_UNVERIFIED'
    || (segments || []).some(part => part.status == null || part.channelStatus === 'LEGACY_UNVERIFIED'
      || (part.status === 1 && part.channelStatus !== 'SUCCESS'))
    || (recorded && (value.channelStatus !== 'SUCCESS' || !segments?.length)))
  const confirmed = recorded && !missing && segments.every(part => part.status === 1 && part.channelStatus === 'SUCCESS')
  const failed = value?.state === 'FAILED' && value?.status === 2
  return {
    recorded, confirmed, needsReview: missing || (recorded && !confirmed), terminal: confirmed || (failed && !missing),
    title: missing ? '历史渠道待核实，保留原账务记录；请查询原请求核对，不会重新申请退款'
      : confirmed ? '储值退款已完成，全部分段已确认成功'
        : value?.channelStatus === 'ABNORMAL' && value?.status === 0 ? '渠道退款异常，需原商户处理；请继续查询原请求，不要重复受理'
          : failed ? '退款失败，已终止；请核对各分段真实结果；已成功分段不会重复退款'
            : recorded ? '已记录退款完成，分段结果待核对；请查询原请求'
              : value ? '退款处理中，请继续查询原请求核对各分段结果' : '结果尚未确认，请查询原请求',
  }
}
export function storedRefundSegmentText(segment) {
  if (segment.status == null || segment.channelStatus === 'LEGACY_UNVERIFIED'
    || (segment.status === 1 && segment.channelStatus !== 'SUCCESS')) return '历史证据缺失'
  if (segment.status === 1) return '已成功'
  if (segment.status === 2) return '已终止'
  if (segment.status === 0) return segment.channelStatus === 'ABNORMAL' ? '渠道异常，需处理' : '处理中'
  return '结果待核对'
}
