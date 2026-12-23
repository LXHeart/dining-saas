package com.dining.saas;

import com.dining.saas.module.pay.gateway.RefundChannelResult;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDateTime;
import java.util.Map;

/** Controlled authenticated-channel boundary for service/SQL tests, not a real provider callback. */
final class FixtureRefunds {
    static final LocalDateTime SUCCESS_TIME = LocalDateTime.of(2026,11,29,9,0);
    private FixtureRefunds() {}

    static RefundChannelResult order(JdbcTemplate jdbc, String no, String status) {
        return observation(no, jdbc.queryForMap("SELECT r.wx_refund_id, r.wxpay_amount AS refund_amount, "
                + "p.payment_no, p.wx_transaction_id, p.mch_id, p.amount AS total_amount "
                + "FROM refund_order r JOIN payment_order p ON p.merchant_id=r.merchant_id AND p.payment_no=r.payment_no "
                + "WHERE r.refund_no=?", no), status);
    }

    static RefundChannelResult segment(JdbcTemplate jdbc, String no, int seq, String status) {
        return observation(no + "-" + seq, jdbc.queryForMap("SELECT s.wx_refund_id, s.amount AS refund_amount, "
                + "p.payment_no, p.wx_transaction_id, p.mch_id, p.amount AS total_amount "
                + "FROM stored_refund_segment s JOIN payment_order p ON p.merchant_id=s.merchant_id AND p.order_no=s.recharge_no "
                + "WHERE s.refund_no=? AND s.seq=?", no, seq), status);
    }

    /** Full verified-notification plaintext. Caller chooses signed HTTP or direct transaction boundary. */
    static com.fasterxml.jackson.databind.node.ObjectNode notification(RefundChannelResult result) {
        var plain = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        plain.put("mchid", result.mchId());
        plain.put("out_trade_no", result.paymentNo());
        plain.put("transaction_id", result.transactionId());
        plain.put("out_refund_no", result.outRefundNo());
        plain.put("refund_id", result.refundId());
        plain.put("refund_status", result.channelStatus());
        if (result.successTime() != null) plain.put("success_time", result.successTime().atOffset(java.time.ZoneOffset.ofHours(8)).toString());
        // Official notify amount has no currency; the verified domestic CNY payment supplies it.
        plain.putObject("amount").put("total", result.totalAmount()).put("refund", result.refundAmount());
        return plain;
    }

    private static RefundChannelResult observation(String no, Map<String,Object> row, String status) {
        Object accepted = row.get("wx_refund_id");
        return new RefundChannelResult(no, accepted == null ? "controlled-" + no : accepted.toString(),
                (String) row.get("payment_no"), (String) row.get("wx_transaction_id"), (String) row.get("mch_id"),
                ((Number) row.get("refund_amount")).longValue(), ((Number) row.get("total_amount")).longValue(),
                "CNY", status, "SUCCESS".equals(status) ? SUCCESS_TIME : null,
                RefundChannelResult.Source.QUERY);
    }
}
