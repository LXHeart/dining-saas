package com.dining.saas.module.member.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 商户端会员列表（MB01）的分页查询。
 *
 * <p>四类资产（储值本金 / 赠送金 / 积分 / 成长值）来自四张账户表，
 * 用 LEFT JOIN 拼成一行返回 —— 账户不存在按 0 展示（首次消费 / 充值前没有记录是常态）。
 * 各表在 ON 条件里显式对齐 merchant_id（租户条件仍由拦截器注入，双保险）。
 *
 * <p>基础查询不连接资产账户；仅已授权资产分支连接。手机号只对当前页脱敏，不支持电话检索。
 */
@Mapper
public interface AdminMemberStatsMapper {

    /** MB01 列表行（服务层再做掩码与等级名关联） */
    @Data
    class MemberRow {
        private Long id;
        private String nickname;
        private byte[] phoneEnc;
        private String avatarUrl;
        private Integer status;
        private LocalDateTime createdAt;
        private Integer growthLevel;
        private Long growthTotal;
        private Long pointBalance;
        private Long storedBalance;
        private Long giftBalance;
        private Long pointAccountId;
        private Long storedAccountId;
        private Long growthAccountId;
    }

    /**
     * 分页查会员。筛选与排序全部动态：keyword（昵称模糊 / 手机号精确命中 id 列表）、
     * level（member_growth.level 权威值）、status、积分 / 储值余额区间。
     */
    @Select("""
            <script>
            SELECT m.id, m.nickname, m.phone_enc AS phoneEnc, m.avatar_url AS avatarUrl,
                   m.status AS status, m.created_at AS createdAt,
                   <choose><when test="withAssets">
                   g.id AS growthAccountId, p.id AS pointAccountId, s.id AS storedAccountId,
                   g.level AS growthLevel, g.growth_total AS growthTotal,
                   CASE WHEN p.id IS NULL THEN 0 ELSE p.balance END AS pointBalance,
                   CASE WHEN s.id IS NULL THEN 0 ELSE s.balance END AS storedBalance,
                   CASE WHEN s.id IS NULL THEN 0 ELSE s.gift_balance END AS giftBalance
                   </when><otherwise>
                   NULL AS growthLevel, NULL AS growthTotal, NULL AS pointBalance,
                   NULL AS storedBalance, NULL AS giftBalance
                   </otherwise></choose>
              FROM member m
              <if test="withAssets">
              LEFT JOIN member_growth g ON g.member_id = m.id AND g.merchant_id = m.merchant_id
              LEFT JOIN point_account p ON p.member_id = m.id AND p.merchant_id = m.merchant_id
              LEFT JOIN stored_account s ON s.member_id = m.id AND s.merchant_id = m.merchant_id
              </if>
             WHERE 1 = 1
               <if test="keyword != null and keyword != ''">
                 AND m.nickname LIKE CONCAT('%', #{keyword}, '%')
               </if>
               <if test="level != null"> AND g.level = #{level}</if>
               <if test="status != null"> AND m.status = #{status}</if>
               <if test="pointMin != null"> AND IFNULL(p.balance, 0) &gt;= #{pointMin}</if>
               <if test="pointMax != null"> AND IFNULL(p.balance, 0) &lt;= #{pointMax}</if>
               <if test="storedMin != null"> AND IFNULL(s.balance, 0) &gt;= #{storedMin}</if>
               <if test="storedMax != null"> AND IFNULL(s.balance, 0) &lt;= #{storedMax}</if>
             ORDER BY
               <choose>
                 <when test="orderBy == 'storedBalance'">IFNULL(s.balance, 0) DESC, m.id DESC</when>
                 <when test="orderBy == 'pointBalance'">IFNULL(p.balance, 0) DESC, m.id DESC</when>
                 <otherwise>m.created_at DESC, m.id DESC</otherwise>
               </choose>
             LIMIT #{offset}, #{size}
            </script>
            """)
    List<MemberRow> listMembers(@Param("keyword") String keyword,
                                @Param("withAssets") boolean withAssets,
                                @Param("level") Integer level,
                                @Param("status") Integer status,
                                @Param("pointMin") Long pointMin,
                                @Param("pointMax") Long pointMax,
                                @Param("storedMin") Long storedMin,
                                @Param("storedMax") Long storedMax,
                                @Param("orderBy") String orderBy,
                                @Param("offset") long offset,
                                @Param("size") int size);

    /** 与 listMembers 同口径的计数（不含排序与分页） */
    @Select("""
            <script>
            SELECT COUNT(*)
              FROM member m
              <if test="withAssets">
              LEFT JOIN member_growth g ON g.member_id = m.id AND g.merchant_id = m.merchant_id
              LEFT JOIN point_account p ON p.member_id = m.id AND p.merchant_id = m.merchant_id
              LEFT JOIN stored_account s ON s.member_id = m.id AND s.merchant_id = m.merchant_id
              </if>
             WHERE 1 = 1
               <if test="keyword != null and keyword != ''">
                 AND m.nickname LIKE CONCAT('%', #{keyword}, '%')
               </if>
               <if test="level != null"> AND g.level = #{level}</if>
               <if test="status != null"> AND m.status = #{status}</if>
               <if test="pointMin != null"> AND IFNULL(p.balance, 0) &gt;= #{pointMin}</if>
               <if test="pointMax != null"> AND IFNULL(p.balance, 0) &lt;= #{pointMax}</if>
               <if test="storedMin != null"> AND IFNULL(s.balance, 0) &gt;= #{storedMin}</if>
               <if test="storedMax != null"> AND IFNULL(s.balance, 0) &lt;= #{storedMax}</if>
            </script>
            """)
    long countMembers(@Param("keyword") String keyword,
                      @Param("withAssets") boolean withAssets,
                      @Param("level") Integer level,
                      @Param("status") Integer status,
                      @Param("pointMin") Long pointMin,
                      @Param("pointMax") Long pointMax,
                      @Param("storedMin") Long storedMin,
                      @Param("storedMax") Long storedMax);

}
