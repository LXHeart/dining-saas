package com.dining.saas.module.report.mapper;

import lombok.Data;
import com.dining.saas.security.ReportScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 商户端报表（R01–R04）的聚合查询，全部只读。
 *
 * <p>统一餐品口径（与平台经营统计同源；T13 渠道收退另保留真实资金事实）：
 * <ul>
 *   <li><b>净营业额</b>：窗口内支付单的 {@code pay_amount} 合计
 *       <b>− 窗口内已确认支付餐单的成功退款合计</b>
 *       （原单 {@code paid_at} 非空，原支付可在窗口外；退款按 {@code refunded_at} 发生日归属，
 *       CR23-007：普通部分和全额退款均从净额里扣掉；
 *       跨日规则随之明确 —— 昨天的单今天退款，扣的是<b>今天</b>的净额）；
 *       总额不再按订单状态剔除 —— 全退单「+支付 −退款」自然归零；
 *       取消未付单的迟到支付补偿没有餐品收入，不扣餐品净额，渠道收退仍保留原事实；
 *       只把 status IN (1,2,3,5) 用于<b>订单数</b>（有效单计数，不数已取消/全退）；</li>
 *   <li>R01 / R04 按 {@code paid_at}（钱实际收到的那天）；R02 / R03 按下单时间
 *       {@code created_at}（与契约的「时间口径为下单时间」一致）；</li>
 *   <li>菜品销量只取<b>普通行 + 套餐父行</b>（计价行），子行金额为 0 不计，避免双计。</li>
 * </ul>
 *
 * <p>每个订单/退款分支显式绑定服务端范围，聚合、计数、分页前过滤；
 * ALL 仍核对真实同主体门店，NONE 不产生无条件查询。
 */
@Mapper
public interface AdminReportMapper {

    /* ==================== R01 经营概览 ==================== */

    /** 某日订单合计（餐品净口径：只扣除曾确认支付的原餐单在窗口内发生的成功退款） */
    @Data
    class DayStat {
        private Long orderCount;
        private Long payAmount;
    }

    @Select("""
            <script>
            SELECT COUNT(CASE WHEN o.status IN (1, 2, 3, 5) THEN 1 END) AS orderCount,
                   IFNULL(SUM(pay_amount), 0) - IFNULL((
                           SELECT SUM(r.refund_amount)
                             FROM refund_order r
                             JOIN `order` ro ON r.order_no = ro.order_no
                                  AND r.merchant_id = ro.merchant_id
                            WHERE r.status = 1
                              AND ro.paid_at IS NOT NULL
                              AND r.merchant_id = #{reportScope.merchantId}
                              AND ro.merchant_id = #{reportScope.merchantId}
                              AND r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
                              """ + ReportSql.RO + """
                       ), 0) AS payAmount
              FROM `order` o
             WHERE paid_at &gt;= #{from} AND paid_at &lt; #{to}
               AND o.merchant_id = #{reportScope.merchantId}
               """ + ReportSql.O + """
                        </script>
            """)
    DayStat dayOrderStat(@Param("from") LocalDateTime from,
                         @Param("to") LocalDateTime to,
                         @Param("reportScope") ReportScope reportScope);

    /** 某日新增会员数 */
    @Select("""
            SELECT COUNT(*) FROM member
             WHERE created_at >= #{from} AND created_at < #{to}
            """)
    long newMemberCount(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** 趋势行（gross：尚未扣退款，服务层用 {@link #refundTrendRows} 按退款发生日合并） */
    @Data
    class TrendRow {
        private String date;
        private Long payAmount;
        private Long orderCount;
    }

    @Select("""
            <script>
            SELECT DATE_FORMAT(paid_at, '%Y-%m-%d') AS date,
                   IFNULL(SUM(pay_amount), 0) AS payAmount,
                   COUNT(CASE WHEN o.status IN (1, 2, 3, 5) THEN 1 END) AS orderCount
              FROM `order` o
             WHERE paid_at &gt;= #{from} AND paid_at &lt; #{to}
               """ + ReportSql.O + """
             GROUP BY DATE_FORMAT(paid_at, '%Y-%m-%d')
                        </script>
            """)
    List<TrendRow> trendRows(@Param("from") LocalDateTime from,
                             @Param("to") LocalDateTime to,
                             @Param("reportScope") ReportScope reportScope);

    /** 餐品趋势的退款扣减（原单曾确认支付，按 refunded_at 发生日归属） */
    @Data
    class RefundTrendRow {
        private String date;
        private Long refundAmount;
    }

    @Select("""
            <script>
            SELECT DATE_FORMAT(r.refunded_at, '%Y-%m-%d') AS date,
                   IFNULL(SUM(r.refund_amount), 0) AS refundAmount
              FROM refund_order r
              JOIN `order` o ON r.order_no = o.order_no AND r.merchant_id = o.merchant_id
             WHERE r.status = 1
               AND o.paid_at IS NOT NULL
               AND r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
               """ + ReportSql.O + """
             GROUP BY DATE_FORMAT(r.refunded_at, '%Y-%m-%d')
                        </script>
            """)
    List<RefundTrendRow> refundTrendRows(@Param("from") LocalDateTime from,
                                         @Param("to") LocalDateTime to,
                                         @Param("reportScope") ReportScope reportScope);

    /* ==================== R01 TOP5 / R03 菜品排行 ==================== */

    @Data
    class DishRankRow {
        private Long dishId;
        private String dishName;
        private Long qty;
        private Long payableAmount;
    }

    /**
     * 菜品聚合：普通行 + 套餐父行（parent_item_id IS NULL），按 (dish_id, 快照名) 分组
     * —— 改名后新名与旧名分列。net=true 为净销量（qty − refund_qty）。
     * R01 / R03 共用；时间口径 = 订单下单时间。
     */
    @Select("""
            <script>
            SELECT oi.dish_id AS dishId,
                   oi.dish_name_snapshot AS dishName,
                   SUM(<choose>
                         <when test="net">oi.qty - IFNULL(oi.refund_qty, 0)</when>
                         <otherwise>oi.qty</otherwise>
                       </choose>) AS qty,
                   IFNULL(SUM(oi.payable_amount), 0) AS payableAmount
              FROM order_item oi
              JOIN `order` o ON oi.order_id = o.id AND oi.merchant_id = o.merchant_id
             WHERE oi.parent_item_id IS NULL
               AND o.status IN (1, 2, 3, 5)
               AND o.created_at &gt;= #{from} AND o.created_at &lt; #{to}
               """ + ReportSql.O + """
             GROUP BY oi.dish_id, oi.dish_name_snapshot
             ORDER BY qty DESC
             LIMIT #{limit}
            </script>
            """)
    List<DishRankRow> dishRank(@Param("from") LocalDateTime from,
                               @Param("to") LocalDateTime to,
                               @Param("reportScope") ReportScope reportScope,
                               @Param("net") boolean net,
                               @Param("limit") int limit);

    /* ==================== R02 订单报表 ==================== */

    /** 订单报表行 */
    @Data
    class OrderReportRow {
        private String orderNo;
        private LocalDateTime createdAt;
        private Long shopId;
        private Integer status;
        private Long originAmount;
        private Long discountAmount;
        private Long pointAmount;
        private Long storedPrincipalAmount;
        private Long storedGiftAmount;
        private Long wxpayAmount;
        private Long cashAmount;
        private Long payAmount;
        private Long memberId;
        private String remark;
    }

    /** 订单报表（分页与导出共用；缺省状态集 = 全部但不含待支付 / 已取消） */
    @Select("""
            <script>
            SELECT order_no AS orderNo, created_at AS createdAt, shop_id AS shopId,
                   status AS status, origin_amount AS originAmount,
                   discount_amount AS discountAmount, point_amount AS pointAmount,
                   stored_principal_amount AS storedPrincipalAmount,
                   stored_gift_amount AS storedGiftAmount,
                   wxpay_amount AS wxpayAmount, cash_amount AS cashAmount, pay_amount AS payAmount,
                   member_id AS memberId, remark AS remark
              FROM `order` o
             WHERE created_at &gt;= #{from} AND created_at &lt; #{to}
               """ + ReportSql.O + """
               <choose>
                 <when test="status != null"> AND status = #{status}</when>
                 <otherwise> AND status IN (1, 2, 3, 5, 6)</otherwise>
               </choose>
               <if test="orderNo != null and orderNo != ''"> AND order_no = #{orderNo}</if>
             ORDER BY created_at DESC, id DESC
             LIMIT #{offset}, #{size}
            </script>
            """)
    List<OrderReportRow> orderReport(@Param("from") LocalDateTime from,
                                     @Param("to") LocalDateTime to,
                                     @Param("reportScope") ReportScope reportScope,
                                     @Param("status") Integer status,
                                     @Param("orderNo") String orderNo,
                                     @Param("offset") long offset,
                                     @Param("size") int size);

    @Select("""
            <script>
            SELECT COUNT(*)
              FROM `order` o
             WHERE created_at &gt;= #{from} AND created_at &lt; #{to}
               """ + ReportSql.O + """
               <choose>
                 <when test="status != null"> AND status = #{status}</when>
                 <otherwise> AND status IN (1, 2, 3, 5, 6)</otherwise>
               </choose>
               <if test="orderNo != null and orderNo != ''"> AND order_no = #{orderNo}</if>
            </script>
            """)
    long orderReportCount(@Param("from") LocalDateTime from,
                          @Param("to") LocalDateTime to,
                          @Param("reportScope") ReportScope reportScope,
                          @Param("status") Integer status,
                          @Param("orderNo") String orderNo);

    /* ==================== R04 会员消费报表 ==================== */

    /** 会员消费聚合行（昵称 / 手机号 / 等级由服务层按 id 补齐） */
    @Data
    class MemberConsumeRow {
        private Long memberId;
        private Long orderCount;
        private Long totalPayAmount;
        private Long totalWxpayAmount;
        private Long totalCashAmount;
        private LocalDateTime lastConsumedAt;
    }

    /**
     * 会员消费聚合行（昵称 / 手机号 / 等级由服务层按 id 补齐）。
     * 净口径（CR23-007）：实付合计减去已确认支付餐单的窗口内<b>成功退款</b>（按 refunded_at 归属，
     * 含窗口外支付的单在窗口内发生的退款）—— 订单行与退款行 UNION 后按会员汇总，
     * 退款行不会因为原单不在统计窗而丢失；取消未付单的迟到补偿不扣会员餐品消费。
     * 只列出统计期内有有效订单的会员（{@code HAVING orderCount > 0}，
     * 与 {@link #memberConsumeCount} 同集）—— 消费榜不收纯负额行。
     */
    @Select("""
            <script>
            SELECT t.memberId AS memberId,
                   COUNT(CASE WHEN t.isOrder = 1 THEN 1 END) AS orderCount,
                   IFNULL(SUM(t.pay), 0) AS totalPayAmount,
                   IFNULL(SUM(t.wx), 0) AS totalWxpayAmount,
                   IFNULL(SUM(t.cash), 0) AS totalCashAmount,
                   MAX(t.paidAt) AS lastConsumedAt
              FROM (
                    SELECT o.member_id AS memberId, CASE WHEN o.status=6 THEN 0 ELSE 1 END AS isOrder, o.pay_amount AS pay,
                           o.wxpay_amount AS wx, o.cash_amount AS cash, o.paid_at AS paidAt
                      FROM `order` o
                     WHERE o.member_id IS NOT NULL
            """ + ReportSql.O + """
                       AND o.status IN (1, 2, 3, 5, 6)
                       AND o.paid_at &gt;= #{from} AND o.paid_at &lt; #{to}
                    UNION ALL
                    SELECT o.member_id, 0, -IFNULL(r.refund_amount, 0),
                           -IFNULL(r.wxpay_amount, 0), -IFNULL(r.cash_amount, 0), NULL
                      FROM refund_order r
                      JOIN `order` o ON r.order_no = o.order_no
                           AND r.merchant_id = o.merchant_id
                     WHERE r.status = 1
                       AND o.paid_at IS NOT NULL
                       AND o.member_id IS NOT NULL
            """ + ReportSql.O + """
                       AND r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
                   ) t
     GROUP BY t.memberId
             HAVING COUNT(CASE WHEN t.isOrder = 1 THEN 1 END) &gt; 0
             ORDER BY
               <choose>
                 <when test="orderBy == 'orderCount'">orderCount DESC</when>
                 <when test="orderBy == 'lastConsumedAt'">lastConsumedAt DESC</when>
                 <otherwise>totalPayAmount DESC</otherwise>
               </choose>
             , memberId ASC
             LIMIT #{offset}, #{size}
            </script>
            """)
    List<MemberConsumeRow> memberConsume(@Param("from") LocalDateTime from,
                                         @Param("to") LocalDateTime to,
                                         @Param("reportScope") ReportScope reportScope,
                                         @Param("orderBy") String orderBy,
                                         @Param("offset") long offset,
                                         @Param("size") int size);

    @Select("""
            <script>
            SELECT COUNT(DISTINCT o.member_id)
              FROM `order` o
             WHERE o.member_id IS NOT NULL
            """ + ReportSql.O + """
               AND o.status IN (1, 2, 3, 5)
               AND o.paid_at &gt;= #{from} AND o.paid_at &lt; #{to}
                        </script>
            """)
    long memberConsumeCount(@Param("from") LocalDateTime from,
                            @Param("to") LocalDateTime to, @Param("reportScope") ReportScope reportScope);
}
