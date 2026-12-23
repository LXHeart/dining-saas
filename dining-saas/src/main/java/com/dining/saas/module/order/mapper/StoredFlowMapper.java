package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.StoredFlow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 储值流水。只增不改 —— 没有 update 方法，这是刻意的。
 */
@Mapper
public interface StoredFlowMapper extends BaseMapper<StoredFlow> {

    /** 按幂等键查（冲正前的第二道判重，最终防线仍是 {@code uk_idempotent} 唯一索引） */
    @Select("SELECT * FROM stored_flow WHERE idempotent_key = #{key}")
    StoredFlow findByIdempotentKey(@Param("key") String key);

    /**
     * 日结对账：某个账户某类资金的流水合计，应当等于余额。
     *
     * <p>定时任务要<b>按商户逐个跑</b>（{@code TenantContext.runPerTenant}），
     * 逐商户跑比全表跑更容易定位是哪家对不上。
     */
    @Select("""
            SELECT IFNULL(SUM(amount), 0)
              FROM stored_flow
             WHERE merchant_id  = #{merchantId}
               AND member_id    = #{memberId}
               AND account_type = #{accountType}
            """)
    long sumAmount(@Param("merchantId") Long merchantId,
                   @Param("memberId") Long memberId,
                   @Param("accountType") int accountType);
}
