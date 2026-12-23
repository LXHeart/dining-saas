package com.dining.saas.module.report.mapper;

/** Compile-time fragments for fixed order aliases; never accepts request SQL or alias text. */
public final class ReportSql {
    private ReportSql() {}
    public static final String O = """
            AND o.merchant_id = #{reportScope.merchantId}
            AND EXISTS (SELECT 1 FROM shop report_shop WHERE report_shop.id = o.shop_id
                        AND report_shop.merchant_id = o.merchant_id)
            <choose>
              <when test="reportScope.all"></when>
              <when test="reportScope.none"> AND 1=0 </when>
              <otherwise>
                AND o.shop_id IN
                <foreach collection="reportScope.shopIds" item="scopeShop" open="(" separator="," close=")">#{scopeShop}</foreach>
              </otherwise>
            </choose>
            """;
    public static final String RO = """
            AND ro.merchant_id = #{reportScope.merchantId}
            AND EXISTS (SELECT 1 FROM shop report_shop WHERE report_shop.id = ro.shop_id
                        AND report_shop.merchant_id = ro.merchant_id)
            <choose>
              <when test="reportScope.all"></when>
              <when test="reportScope.none"> AND 1=0 </when>
              <otherwise>
                AND ro.shop_id IN
                <foreach collection="reportScope.shopIds" item="scopeShop" open="(" separator="," close=")">#{scopeShop}</foreach>
              </otherwise>
            </choose>
            """;
}
