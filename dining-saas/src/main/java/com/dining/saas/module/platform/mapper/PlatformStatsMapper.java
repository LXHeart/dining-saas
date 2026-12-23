package com.dining.saas.module.platform.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 平台看板与单商户经营数据的聚合查询（PB04 / PM09），全部只读。
 *
 * <p>口径与商户端报表（{@code AdminReportMapper}）完全同源：
 * <b>净营业额 = 窗口内支付收入 − 窗口内已确认支付餐单的成功退款</b>，支付按 {@code paid_at}、
 * 退款按 {@code refunded_at} 归属，原支付可在窗口外，保留全退订单的原支付事实。
 * 取消未付单的迟到支付补偿没有餐品收入，不扣餐品净额；渠道收退仍保留原事实。
 * 有效订单数才按状态过滤。
 *
 * <p>⚠️ 本 Mapper 的 SQL 查的是<b>全部商户</b>的表（order / member / admin_user / shop），
 * 这些表不在租户白名单里。<b>只能在 platform 包 @SkipTenant 方法内调用</b>，
 * 商户侧调用会被租户拦截器自动加上 merchant_id 条件，结果反而是对的；
 * 但平台层忘记标 @SkipTenant 会直接抛「租户上下文缺失」—— 宁可炸，不能静默全表。
 */
@Mapper
public interface PlatformStatsMapper {

    /** GMV / 订单数（净口径）。merchantId 为 null 时统计全平台 */
    @Data
    class GmvRow {
        private Long orderCount;
        private Long gmv;
    }

    @Select("""
            <script>
            SELECT COUNT(CASE WHEN o.status IN (1, 2, 3, 5) THEN 1 END) AS orderCount,
                   IFNULL(SUM(o.pay_amount), 0) - IFNULL((
                       SELECT SUM(r.refund_amount)
                         FROM refund_order r
                         JOIN `order` ro ON r.order_no = ro.order_no
                              AND r.merchant_id = ro.merchant_id
                        WHERE r.status = 1
                          AND ro.paid_at IS NOT NULL
                          AND r.refunded_at &gt;= #{from} AND r.refunded_at &lt; #{to}
                          AND EXISTS (SELECT 1 FROM shop rs WHERE rs.id = ro.shop_id
                                      AND rs.merchant_id = ro.merchant_id)
                          <if test="merchantId != null">AND r.merchant_id = #{merchantId}</if>
                   ), 0) AS gmv
              FROM `order` o
             WHERE o.paid_at &gt;= #{from} AND o.paid_at &lt; #{to}
               AND EXISTS (SELECT 1 FROM shop ps WHERE ps.id = o.shop_id
                           AND ps.merchant_id = o.merchant_id)
               <if test="merchantId != null">AND o.merchant_id = #{merchantId}</if>
            </script>
            """)
    GmvRow gmvBetween(@Param("from") LocalDateTime from,
                      @Param("to") LocalDateTime to,
                      @Param("merchantId") Long merchantId);

    /** 会员总数。merchantId 为 null 时统计全平台 */
    @Select("""
            <script>
            SELECT COUNT(*) FROM member
             WHERE created_at &lt; #{to}
               <if test="merchantId != null">AND merchant_id = #{merchantId}</if>
            </script>
            """)
    long memberCount(@Param("to") LocalDateTime to,
                     @Param("merchantId") Long merchantId);

    /** 近 N 天新增会员数 */
    @Select("""
            <script>
            SELECT COUNT(*) FROM member
             WHERE created_at &gt;= #{from} AND created_at &lt; #{to}
               <if test="merchantId != null">AND merchant_id = #{merchantId}</if>
            </script>
            """)
    long newMemberCount(@Param("from") LocalDateTime from,
                        @Param("to") LocalDateTime to,
                        @Param("merchantId") Long merchantId);

    /** 版本分布（在营商户按套餐分组）。在营 = status 1正常 / 3欠费停用（都是有效客户） */
    @Data
    class PlanRow {
        private String planCode;
        private String name;
        private Long merchantCount;
    }

    @Select("""
            SELECT m.plan_code AS planCode, IFNULL(p.name, m.plan_code) AS name,
                   COUNT(*) AS merchantCount
              FROM merchant m
              LEFT JOIN saas_package p ON p.package_code = m.plan_code
             WHERE m.status IN (1, 3)
             GROUP BY m.plan_code, p.name
            """)
    List<PlanRow> planDistribution();

    /** ARR：在营商户当前套餐的年费总额（分）。签约制 SaaS 的收入天花板指标 */
    @Select("""
            SELECT IFNULL(SUM(p.price_amount), 0)
              FROM merchant m
              JOIN saas_package p ON p.package_code = m.plan_code
             WHERE m.status = 1
            """)
    long arrAmount();

    /** 商户各状态数量。status: 1正常 0停用 2待开通 3欠费停用 */
    @Data
    class MerchantStatusRow {
        private Integer status;
        private Long cnt;
    }

    @Select("SELECT status, COUNT(*) AS cnt FROM merchant GROUP BY status")
    List<MerchantStatusRow> merchantCountByStatus();

    /** 单商户门店数 / 子账号数（PM09 详情） */
    @Select("SELECT COUNT(*) FROM shop WHERE merchant_id = #{merchantId}")
    long shopCountOf(@Param("merchantId") Long merchantId);

    @Select("SELECT COUNT(*) FROM admin_user WHERE merchant_id = #{merchantId}")
    long staffCountOf(@Param("merchantId") Long merchantId);
}
