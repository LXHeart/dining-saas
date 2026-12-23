package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.OrderPayment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 订单支付明细。 */
@Mapper
public interface OrderPaymentMapper extends BaseMapper<OrderPayment> {

    /**
     * 原子累加渠道已退额（R03/R13）：读后写在并发退款下会相互覆盖，
     * 自增语义保证守恒；状态按剩余可退重算（3=全额已退 2=部分已退）。
     */
    @Update("""
            UPDATE order_payment
               SET status = IF(amount - refunded_amount - #{back} <= 0, 3, 2),
                   refunded_amount = refunded_amount + #{back}
             WHERE id = #{id}
               AND #{back} > 0 AND refunded_amount + #{back} <= amount
            """)
    int addRefunded(@Param("id") Long id, @Param("back") long back);

    /**
     * 退款失败冲正：按本笔退款分摊回退渠道已退额，减到 0 为止，状态重算。
     */
    @Update("""
            UPDATE order_payment
               SET status = IF(amount - GREATEST(refunded_amount - #{back}, 0) <= 0, 3, 2),
                   refunded_amount = GREATEST(refunded_amount - #{back}, 0)
             WHERE id = #{id}
            """)
    int rollbackRefunded(@Param("id") Long id, @Param("back") long back);

    /**
     * 取消订单同步渠道行（CR25-006）：整单作废，渠道行回到「待支付」并清掉支付时间。
     *
     * <p>取消只针对待支付单，此时渠道行本就不该是已付 —— 这里同时修复历史上
     * 建单即把储值 / 积分渠道写成已付的行，让日结 / 交接班（status>=1 + paid_at）
     * 不再把没成交的钱算成收入。幂等：重复执行结果不变。
     */
    @Update("""
            UPDATE order_payment
               SET status = 0,
                   paid_at = NULL
             WHERE order_id = #{orderId}
            """)
    int resetToUnpaid(@Param("orderId") Long orderId);
}
