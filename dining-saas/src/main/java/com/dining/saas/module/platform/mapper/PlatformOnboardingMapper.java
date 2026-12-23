package com.dining.saas.module.platform.mapper;

import com.dining.saas.module.merchant.entity.Merchant;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** Platform-only bounded queue. Invoke under PlatformOnboardingService's @SkipTenant boundary. */
@Mapper
public interface PlatformOnboardingMapper {
    // Character.isWhitespace (String.isBlank) ranges, sent as a bound regex to avoid SQL escaping differences.
    String NON_BLANK_PATTERN = "[^\\x{0009}-\\x{000D}\\x{001C}-\\x{0020}\\x{1680}"
            + "\\x{2000}-\\x{2006}\\x{2008}-\\x{200A}\\x{2028}\\x{2029}\\x{205F}\\x{3000}]";

    String QUEUE = """
            FROM merchant m
            LEFT JOIN merchant_miniapp mini ON mini.merchant_id = m.id
                 AND mini.id = (SELECT MAX(latest.id) FROM merchant_miniapp latest WHERE latest.merchant_id = m.id)
            WHERE m.status = 2
            <if test="step != null">
              AND CASE
                WHEN NOT EXISTS (SELECT 1 FROM merchant_pay_config pay WHERE pay.merchant_id = m.id
                                  AND pay.channel = 'wechat' AND pay.status = 1) THEN 2
                WHEN mini.auth_status IS NULL OR mini.auth_status != 1 THEN 3
                WHEN NOT EXISTS (SELECT 1 FROM member_level_config level_config WHERE level_config.merchant_id = m.id) THEN 4
                WHEN mini.deployed_version IS NULL OR NOT (mini.deployed_version REGEXP #{nonBlankPattern}) THEN 5
                ELSE 6 END = #{step}
            </if>
            """;

    @Select("<script>SELECT COUNT(*) " + QUEUE + "</script>")
    long count(@Param("step") Integer step, @Param("nonBlankPattern") String nonBlankPattern);

    @Select("<script>SELECT m.* " + QUEUE + " ORDER BY m.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Merchant> page(@Param("step") Integer step, @Param("offset") long offset,
                        @Param("size") long size, @Param("nonBlankPattern") String nonBlankPattern);

    @Select("""
            <script>SELECT DISTINCT merchant_id FROM merchant_pay_config
            WHERE channel = 'wechat' AND status = 1 AND merchant_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<Long> paidConfigurationIds(@Param("ids") List<Long> ids);


    String UNIFIED_QUEUE = """
      FROM merchant m WHERE m.status=2
      <if test="step != null">AND CASE
        WHEN NOT EXISTS(SELECT 1 FROM merchant_pay_onboarding o JOIN partner_pay_route r ON r.id=o.active_route_id AND r.merchant_id=o.merchant_id
          WHERE o.merchant_id=m.id AND o.applyment_state='APPLYMENT_STATE_FINISHED' AND o.product_ready=1
          AND r.sp_mchid=#{sp} AND r.appid=#{appid}
          <choose><when test="subs != null and !subs.isEmpty()">AND r.sub_mchid IN <foreach collection="subs" item="sub" open="(" separator="," close=")">#{sub}</foreach></when><otherwise>AND 1=0</otherwise></choose>) THEN 2
        WHEN #{appReady}=false THEN 3
        WHEN NOT EXISTS(SELECT 1 FROM member_level_config l WHERE l.merchant_id=m.id) THEN 4
        WHEN #{released}=false THEN 5 ELSE 6 END = #{step}</if>
      """;
    @Select("<script>SELECT COUNT(*) "+UNIFIED_QUEUE+"</script>")
    long unifiedCount(@Param("step") Integer step,@Param("appReady") boolean appReady,@Param("released") boolean released,@Param("subs") java.util.Set<String> subs,@Param("sp") String sp,@Param("appid") String appid);
    @Select("<script>SELECT m.* "+UNIFIED_QUEUE+" ORDER BY m.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Merchant> unifiedPage(@Param("step") Integer step,@Param("offset") long offset,@Param("size") long size,@Param("appReady") boolean appReady,@Param("released") boolean released,@Param("subs") java.util.Set<String> subs,@Param("sp") String sp,@Param("appid") String appid);

    @Data
    class MiniFacts {
        private Long merchantId;
        private Integer authStatus;
        private String deployedVersion;
    }

    @Select("""
            <script>SELECT mini.merchant_id, mini.auth_status, mini.deployed_version FROM merchant_miniapp mini
            WHERE mini.merchant_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            AND mini.id = (SELECT MAX(latest.id) FROM merchant_miniapp latest WHERE latest.merchant_id = mini.merchant_id)
            </script>
            """)
    List<MiniFacts> latestMiniapps(@Param("ids") List<Long> ids);

    @Select("""
            <script>SELECT DISTINCT merchant_id FROM member_level_config WHERE merchant_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<Long> initializedIds(@Param("ids") List<Long> ids);
}
