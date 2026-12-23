package com.dining.saas.module.marketing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.marketing.entity.PaidCardOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 购卡订单。状态迁移全部带前置状态条件（幂等）。
 */
@Mapper
public interface PaidCardOrderMapper extends BaseMapper<PaidCardOrder> {

    @Select("SELECT * FROM paid_card_order WHERE order_no = #{orderNo}")
    PaidCardOrder findByOrderNo(@Param("orderNo") String orderNo);

    /**
     * 惰性关闭：超过支付窗口仍未支付的购卡单置 status=2（不开卡）。
     * <p>与 {@code payment_order.expire_at} 的 15 分钟窗口一致，
     * 在 C 端触达（buy / mine）时顺带执行。
     */
    @Update("""
            UPDATE paid_card_order
               SET status = 2
             WHERE member_id = #{memberId} AND status = 0
               AND created_at < NOW(3) - INTERVAL 15 MINUTE
            """)
    int closeExpiredPending(@Param("memberId") Long memberId);

    /**
     * 支付成功置已支付（0→1）。带 status=0 条件：回调重推不会重复开卡。
     */
    @Update("""
            UPDATE paid_card_order
               SET status = 1, paid_at = NOW(3)
             WHERE order_no = #{orderNo} AND status = 0
            """)
    int markPaid(@Param("orderNo") String orderNo);
}
