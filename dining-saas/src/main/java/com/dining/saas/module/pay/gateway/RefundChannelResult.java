package com.dining.saas.module.pay.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Set;

/** An authenticated channel observation. APPLY never proves financial completion. */
public record RefundChannelResult(String outRefundNo, String refundId, String paymentNo,
        String transactionId, String mchId, Long refundAmount, Long totalAmount, String currency,
        String channelStatus, LocalDateTime successTime, Source source) {
    public enum Source { APPLY, QUERY, NOTIFY }
    /** Flat v2 evidence; arrival/completion times never substitute for the channel business time. */
    public String evidenceJson(com.fasterxml.jackson.databind.ObjectMapper mapper, LocalDateTime observedAt) {
        com.fasterxml.jackson.databind.node.ObjectNode json = mapper.valueToTree(this);
        json.put("evidenceVersion", 2);
        json.put("observedAt", observedAt.toString());
        if (successTime != null) json.put("successTime", successTime.toString());
        if (confirmedSuccess()) json.put("localCompletedAt", observedAt.toString());
        return json.toString();
    }
    public boolean confirmedSuccess() {
        return source != Source.APPLY && "SUCCESS".equals(channelStatus);
    }
    public void requireMatch(String no, String payment, String transaction, String merchant, long amount, long total) {
        if (source == null || !Set.of("PROCESSING", "SUCCESS", "CLOSED", "ABNORMAL").contains(channelStatus == null ? "" : channelStatus)
                || !Objects.equals(outRefundNo, no) || !Objects.equals(paymentNo, payment)
                || !Objects.equals(transactionId, transaction) || !Objects.equals(mchId, merchant)
                || refundId == null || refundId.isBlank() || transactionId == null || transactionId.isBlank()
                || !Objects.equals(refundAmount, amount) || !Objects.equals(totalAmount, total)
                || !"CNY".equals(currency) || amount <= 0 || total < amount
                || (confirmedSuccess() && successTime == null)) {
            throw new WxPayGateway.WxPayException("UNTRUSTED_REFUND", "退款渠道身份、金额或状态不匹配，待核对");
        }
    }
    public static RefundChannelResult parse(JsonNode n, String authenticatedMerchant, Source source) {
        String returnedMerchant = text(n, "mchid");
        // The signed query/apply API authenticates the request merchant; notify carries mchid explicitly.
        if (source == Source.NOTIFY && returnedMerchant == null)
            throw new WxPayGateway.WxPayException("UNTRUSTED_REFUND", "退款通知缺少商户号");
        if (returnedMerchant != null && !returnedMerchant.equals(authenticatedMerchant))
            throw new WxPayGateway.WxPayException("UNTRUSTED_REFUND", "退款商户号不匹配");
        JsonNode a = n.path("amount");
        LocalDateTime success = null;
        String t = text(n, "success_time");
        if (t != null) {
            try { success = OffsetDateTime.parse(t).atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDateTime(); }
            catch (RuntimeException e) { throw new WxPayGateway.WxPayException("PARSE_ERROR", "退款成功时间无效"); }
        }
        return new RefundChannelResult(text(n,"out_refund_no"), text(n,"refund_id"), text(n,"out_trade_no"),
                text(n,"transaction_id"), authenticatedMerchant, integer(a,"refund"), integer(a,"total"), source == Source.NOTIFY && text(a,"currency") == null ? "CNY" : text(a,"currency"),
                text(n, source == Source.NOTIFY ? "refund_status" : "status"), success, source);
    }
    private static Long integer(JsonNode n, String k) {
        JsonNode v=n.get(k); return v != null && v.isIntegralNumber() && v.canConvertToLong() ? v.longValue() : null;
    }
    private static String text(JsonNode n, String k) {
        JsonNode v=n.get(k); return v != null && v.isTextual() && !v.textValue().isBlank() ? v.textValue() : null;
    }
}
