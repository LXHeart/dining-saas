package com.dining.saas.module.report.mapper;

import lombok.Data;
import com.dining.saas.security.ReportScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 日结报表（T13）的聚合查询。
 *
 * <p>口径三条（与 T12 交接班同源，两份报表必须能互相对上）：
 * <ol>
 *   <li>订单：按 {@code paid_at} 落在营业日内统计（未支付/已取消的单 paid_at 为空，天然排除）；</li>
 *   <li>渠道：{@code order_payment} status>=1 按 {@code paid_at} 统计，且订单未取消
 *       （<b>有效成交口径</b>，CR25-006：储值/积分渠道建单时只是冻结/预占，支付完成才置已付、
 *       写支付时间；取消把渠道行撤回待支付。报表再加一道 {@code o.status <> 4}，
 *       历史脏行也不会被算成收入）；</li>
 *   <li>退款：{@code refund_order} status=1 按 {@code refunded_at} 统计。</li>
 * </ol>
 *
 * <p>每个汇总与异常分支显式绑定服务端范围，ALL 仍核对真实同主体门店。
 */
@Mapper
public interface DailySettleMapper {

    /** 订单合计行 */
    @Data
    class OrderStat {
        private Long orderCount;
        private Long originAmount;
        private Long discountAmount;
        private Long payAmount;
    }

    /** 退款合计行 */
    @Data
    class RefundStat {
        private Long refundCount;
        private Long refundAmount;
    }

    @Select("""
            <script>
            SELECT COUNT(*) AS orderCount,
                   IFNULL(SUM(origin_amount), 0) AS originAmount,
                   IFNULL(SUM(discount_amount), 0) AS discountAmount,
                   IFNULL(SUM(pay_amount), 0) AS payAmount
              FROM `order` o
             WHERE paid_at &gt;= #{from} AND paid_at &lt; #{to}
               """ + ReportSql.O + """
                        </script>
            """)
    OrderStat orderStat(@Param("from") LocalDateTime from,
                        @Param("to") LocalDateTime to,
                        @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT op.pay_channel AS channel, IFNULL(SUM(op.amount), 0) AS total
              FROM order_payment op
              JOIN `order` o ON op.order_id = o.id AND op.merchant_id = o.merchant_id
             WHERE op.paid_at &gt;= #{from} AND op.paid_at &lt; #{to}
               AND op.status &gt;= 1
               AND o.status &lt;&gt; 4
               """ + ReportSql.O + """
             GROUP BY op.pay_channel
                        </script>
            """)
    List<ShiftMapper.ChannelSum> channelStat(@Param("from") LocalDateTime from,
                                             @Param("to") LocalDateTime to,
                                             @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT COUNT(*) AS refundCount,
                   IFNULL(SUM(r.refund_amount), 0) AS refundAmount
              FROM refund_order r
              JOIN `order` o ON r.order_no = o.order_no AND r.merchant_id = o.merchant_id
             WHERE r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
               AND r.status = 1
               """ + ReportSql.O + """
                        </script>
            """)
    RefundStat refundStat(@Param("from") LocalDateTime from,
                          @Param("to") LocalDateTime to,
                          @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT CONCAT(o.order_no, ':订单渠道不守恒或未知渠道')
              FROM `order` o
             WHERE o.paid_at &gt;= #{from} AND o.paid_at &lt; #{to}
               AND o.status IN (1,2,3,5,6)
               """ + ReportSql.O + """
               AND (o.pay_amount &lt;&gt; o.wxpay_amount + o.cash_amount + o.stored_principal_amount
                        + o.stored_gift_amount + o.point_amount
                    OR o.pay_amount &lt;&gt; (SELECT IFNULL(SUM(p.amount),0) FROM order_payment p
                        WHERE p.order_id=o.id AND p.merchant_id=o.merchant_id AND p.status &gt;= 1)
                    OR EXISTS (SELECT 1 FROM order_payment p WHERE p.order_id=o.id
                        AND p.merchant_id=o.merchant_id
                        AND (p.pay_channel NOT IN (1,2,3,4,5) OR p.amount &lt; 0)))
                        </script>
            """)
    List<String> paymentProblems(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                 @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT CONCAT(r.order_no, '/', r.refund_no, ':退款处理中或分摊不守恒')
              FROM refund_order r JOIN `order` o
                ON o.merchant_id=r.merchant_id AND o.order_no=r.order_no
             WHERE r.created_at &lt; #{to}
               AND (r.created_at &gt;= #{from} OR r.refunded_at &gt;= #{from} OR r.status=0)
               """ + ReportSql.O + """
               AND (r.status=0 OR r.refund_amount &lt;&gt; r.wxpay_amount+r.cash_amount
                    +r.stored_principal_amount+r.stored_gift_amount+r.point_amount)
                        </script>
            """)
    List<String> refundProblems(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT CONCAT(o.order_no, ':渠道', p.pay_channel, '超退或预占超额')
              FROM `order` o JOIN order_payment p ON p.order_id=o.id AND p.merchant_id=o.merchant_id
             WHERE 1=1
            """ + ReportSql.O + """
               AND ((o.paid_at &gt;= #{from} AND o.paid_at &lt; #{to}) OR EXISTS
                    (SELECT 1 FROM refund_order r WHERE r.merchant_id=o.merchant_id AND r.order_no=o.order_no
                     AND r.created_at &lt; #{to} AND (r.created_at &gt;= #{from} OR r.refunded_at &gt;= #{from} OR r.status=0)))
               AND (p.refunded_amount &lt; 0 OR p.refunded_amount &gt; p.amount OR p.amount &lt;
                    (SELECT IFNULL(SUM(CASE p.pay_channel
                        WHEN 1 THEN r.wxpay_amount WHEN 2 THEN r.stored_principal_amount
                        WHEN 3 THEN r.stored_gift_amount WHEN 4 THEN r.point_amount
                        WHEN 5 THEN r.cash_amount ELSE 0 END),0)
                       FROM refund_order r WHERE r.merchant_id=o.merchant_id AND r.order_no=o.order_no
                         AND r.status IN (0,1)))
                        </script>
            """)
    List<String> overRefundProblems(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                    @Param("reportScope") ReportScope reportScope);
}
