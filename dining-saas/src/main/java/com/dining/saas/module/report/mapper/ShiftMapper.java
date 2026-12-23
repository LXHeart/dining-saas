package com.dining.saas.module.report.mapper;

import lombok.Data;
import com.dining.saas.security.ReportScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 交接班（T12）的收款 / 退款汇总。
 *
 * <p>口径与日结（T13）同源：收款按 {@code order_payment}（status>=1，
 * 即已支付/部分退款/已退款 —— 收过的钱都算收款）且订单未取消（{@code o.status <> 4}，
 * 有效成交口径，CR25-006），退款按 {@code refund_order}
 * status=1。<b>收退款都算，净收款才不虚高</b>。
 *
 * <p>汇总维度支持可选收银员 / 门店切口径（与日结同源可互验）：
 * <ul>
 *   <li>{@code operator}：收款侧按订单 {@code created_by}（开单收款的操作员，
 *       顾客自助单 created_by=NULL 不属于任何收银员的班）；退款侧按
 *       {@code refund_order.operator_id}（发起退款的员工）；</li>
 *   <li>{@code shopId}：按订单 {@code shop_id} 过滤（收退款两侧都 JOIN `order` 取）。</li>
 * </ul>
 * 两个参数传 NULL 即不过滤（全店 / 全员口径，供对账互验）。
 *
 * <p>SQL 显式绑定主体与门店范围；子表与原订单同时核对主体。
 */
@Mapper
public interface ShiftMapper {

    /** 渠道合计行 */
    @Data
    class ChannelSum {
        /** 1微信 2储值本金 3储值赠送金 4积分 */
        private Integer channel;
        private Long total;
    }

    @Select("""
            <script>
            SELECT p.pay_channel AS channel, IFNULL(SUM(p.amount), 0) AS total
              FROM order_payment p
              JOIN `order` o ON o.id = p.order_id AND p.merchant_id = o.merchant_id
             WHERE p.paid_at &gt;= #{from} AND p.paid_at &lt; #{to}
               AND p.status &gt;= 1
               AND o.status &lt;&gt; 4
               """ + ReportSql.O + """
               AND (#{operator} IS NULL OR COALESCE(
                    (SELECT a.user_id FROM admin_operation_log a
                      WHERE a.merchant_id=o.merchant_id AND a.target_id=o.id
                        AND a.module='order' AND a.action='staff_settle' AND a.target_type='order'
                      ORDER BY a.id DESC LIMIT 1), o.created_by) = #{operator})
             GROUP BY p.pay_channel
                        </script>
            """)
    List<ChannelSum> incomeByChannel(@Param("from") LocalDateTime from,
                                     @Param("to") LocalDateTime to,
                                     @Param("operator") Long operator,
                                     @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT COUNT(DISTINCT p.order_id)
              FROM order_payment p
              JOIN `order` o ON o.id = p.order_id AND p.merchant_id = o.merchant_id
             WHERE p.paid_at &gt;= #{from} AND p.paid_at &lt; #{to}
               AND p.status &gt;= 1
               AND o.status &lt;&gt; 4
               """ + ReportSql.O + """
               AND (#{operator} IS NULL OR COALESCE(
                    (SELECT a.user_id FROM admin_operation_log a
                      WHERE a.merchant_id=o.merchant_id AND a.target_id=o.id
                        AND a.module='order' AND a.action='staff_settle' AND a.target_type='order'
                      ORDER BY a.id DESC LIMIT 1), o.created_by) = #{operator})
                        </script>
            """)
    long countPaidOrders(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                         @Param("operator") Long operator, @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT COUNT(*)
              FROM refund_order r
              JOIN `order` o ON o.merchant_id = r.merchant_id AND o.order_no = r.order_no
             WHERE r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
               AND r.status = 1
               """ + ReportSql.O + """
               AND (#{operator} IS NULL OR r.operator_id = #{operator})
                        </script>
            """)
    long countRefunds(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                      @Param("operator") Long operator, @Param("reportScope") ReportScope reportScope);

    @Select("""
            <script>
            SELECT IFNULL(SUM(r.refund_amount), 0)
              FROM refund_order r
              JOIN `order` o ON o.merchant_id = r.merchant_id AND o.order_no = r.order_no
             WHERE r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
               AND r.status = 1
               """ + ReportSql.O + """
               AND (#{operator} IS NULL OR r.operator_id = #{operator})
                        </script>
            """)
    long sumRefunds(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                    @Param("operator") Long operator, @Param("reportScope") ReportScope reportScope);
    @Data
    class RefundChannelSum {
        private Long wxpay;
        private Long storedPrincipal;
        private Long storedGift;
        private Long point;
        private Long cash;
    }

    @Select("""
            <script>
            SELECT IFNULL(SUM(r.wxpay_amount), 0) AS wxpay,
                   IFNULL(SUM(r.stored_principal_amount), 0) AS storedPrincipal,
                   IFNULL(SUM(r.stored_gift_amount), 0) AS storedGift,
                   IFNULL(SUM(r.point_amount), 0) AS point,
                   IFNULL(SUM(r.cash_amount), 0) AS cash
              FROM refund_order r
              JOIN `order` o ON o.merchant_id = r.merchant_id AND o.order_no = r.order_no
             WHERE r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
               AND r.status = 1
               """ + ReportSql.O + """
               AND (#{operator} IS NULL OR r.operator_id = #{operator})
                        </script>
            """)
    RefundChannelSum refundByChannel(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                     @Param("operator") Long operator, @Param("reportScope") ReportScope reportScope);

}
