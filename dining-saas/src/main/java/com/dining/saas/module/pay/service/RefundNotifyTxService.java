package com.dining.saas.module.pay.service;

import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.gateway.RefundChannelResult;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.module.stored.mapper.StoredRefundSegmentMapper;
import com.dining.saas.module.stored.service.StoredValueService;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.Set;

/** Verified notifications use the exact same financial transaction as an authenticated query. */
@Service
@RequiredArgsConstructor
public class RefundNotifyTxService {
    private final RefundOrderMapper refundOrderMapper;
    private final StoredRefundSegmentMapper storedRefundSegmentMapper;
    private final RefundService refundService;
    private final StoredValueService storedValueService;

    public NotifyGateway.ProcessResult driveTerminalState(String outRefundNo, JsonNode plain, String eventType) {
        String status = plain.path("refund_status").asText("");
        if (!Set.of("SUCCESS", "CLOSED", "ABNORMAL").contains(status)
                || !("REFUND." + status).equals(eventType)
                || !outRefundNo.equals(plain.path("out_refund_no").asText()))
            return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "退款事件、状态或完整单号不匹配");
        var observation = RefundChannelResult.parse(plain, plain.path("mchid").asText(null), RefundChannelResult.Source.NOTIFY);
        // Exact order lookup comes first. Never strip a suffix before determining the actual entity.
        if (refundOrderMapper.findByRefundNo(outRefundNo) != null)
            return refundService.observeChannel(outRefundNo, observation);
        int dash = outRefundNo.lastIndexOf('-');
        if (dash > 0) {
            try {
                String parent = outRefundNo.substring(0, dash);
                int seq = Integer.parseInt(outRefundNo.substring(dash + 1));
                if (seq > 0 && outRefundNo.equals(parent + "-" + seq)
                        && storedRefundSegmentMapper.findByRefundNoAndSeq(parent, seq) != null)
                    return storedValueService.observeSegment(parent, seq, observation);
            } catch (NumberFormatException ignored) { }
        }
        return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "退款单不存在: " + outRefundNo);
    }
}
