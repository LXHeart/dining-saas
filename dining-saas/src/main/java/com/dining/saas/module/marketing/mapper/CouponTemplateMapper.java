package com.dining.saas.module.marketing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 券模板。<b>发放计数只能走 {@link #issueStock}，不允许裸 UPDATE issued_quantity</b> ——
 * 那是防超发的唯一闸门。
 */
@Mapper
public interface CouponTemplateMapper extends BaseMapper<CouponTemplate> {

    /**
     * 行锁取模板。领券 / 批量发放前先锁住模板行，把"查限领数 → 查已领数 → 加库存"串行化，
     * 否则两个并发请求都能通过 count 校验，限领就形同虚设。
     * <p>必须在事务内调用。
     */
    @Select("SELECT * FROM coupon_template WHERE id = #{id} FOR UPDATE")
    CouponTemplate lockById(@Param("id") Long id);

    /**
     * Clear only fields made irrelevant by a confirmed rule-type change. MyBatis-Plus
     * updateById skips null values under the default NOT_NULL strategy, so nullable
     * business terms need an explicit scoped UPDATE to persist their removal.
     */
    @Update("""
            UPDATE coupon_template
               SET scope_ids_json = CASE WHEN #{scopeType} IS NULL OR #{scopeType} = 1 OR #{clearScopeIds} = 1 THEN NULL ELSE scope_ids_json END,
                   max_discount = CASE WHEN #{type} IS NULL OR #{type} <> 1 THEN NULL ELSE max_discount END,
                   valid_days = CASE WHEN #{validType} IS NULL OR #{validType} = 1 THEN NULL ELSE valid_days END,
                   start_at = CASE WHEN #{validType} IS NULL OR #{validType} = 2 THEN NULL ELSE start_at END,
                   end_at = CASE WHEN #{validType} IS NULL OR #{validType} = 2 THEN NULL ELSE end_at END
             WHERE id = #{id}
               AND merchant_id = #{merchantId}
               AND issued_quantity = 0
            """)
    int clearUnusedTerms(@Param("id") Long id,
                         @Param("merchantId") Long merchantId,
                         @Param("scopeType") Integer scopeType,
                         @Param("type") Integer type,
                         @Param("validType") Integer validType,
                         @Param("clearScopeIds") boolean clearScopeIds);

    /**
     * 原子加发放量（C 端领取 qty=1 / 商户批量发放 qty=n）。
     * <p>带 {@code status=1} 与总量条件，返回 0 就是发完了 ——
     * 与调用方的校验相比，这条 UPDATE 才是防超发的最后一道防线（行锁天然互斥并发）。
     */
    @Update("""
            UPDATE coupon_template
               SET issued_quantity = issued_quantity + #{qty}
             WHERE id = #{id}
               AND status = 1
               AND (total_quantity = 0 OR issued_quantity + #{qty} <= total_quantity)
            """)
    int issueStock(@Param("id") Long id, @Param("qty") int qty);
}
