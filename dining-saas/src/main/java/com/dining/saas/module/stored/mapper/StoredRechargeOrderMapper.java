package com.dining.saas.module.stored.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.stored.entity.StoredRechargeOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 储值充值单。
 *
 * <p>充值单本身有状态机（待支付 → 已入账 / 已关闭），与「只增不改」的流水不同，
 * 所以这里提供 update；资金的不可篡改由 {@code stored_flow} 承担。
 */
@Mapper
public interface StoredRechargeOrderMapper extends BaseMapper<StoredRechargeOrder> {

    @Select("SELECT * FROM stored_recharge_order WHERE recharge_no = #{rechargeNo}")
    StoredRechargeOrder findByRechargeNo(@Param("rechargeNo") String rechargeNo);

    /**
     * 回调入账：带 status 条件是为了幂等 ——
     * 回调重推 / 人工重放第二次进来影响行数为 0，不会重复置已入账。
     */
    @Update("""
            UPDATE stored_recharge_order
               SET status = 1, paid_at = NOW(3), wx_transaction_id = #{wxTransactionId}
             WHERE recharge_no = #{rechargeNo} AND status = 0
            """)
    int markCredited(@Param("rechargeNo") String rechargeNo,
                     @Param("wxTransactionId") String wxTransactionId);

    /**
     * 累加该充值单已退本金（FIFO 拆段退款用）。
     * 带 status=1 条件：只有已入账的单子才存在"可退额"。
     */
    @Update("""
            UPDATE stored_recharge_order
               SET refunded_amount = refunded_amount + #{amount}
             WHERE recharge_no = #{rechargeNo} AND status = 1
               AND #{amount}>0 AND refunded_amount + #{amount} <= recharge_amount
            """)
    int addRefunded(@Param("rechargeNo") String rechargeNo, @Param("amount") long amount);

    /**
     * 失败冲正：按段快照精确回退该充值单已退本金（RISK-B）。
     * 不回退 = 该段的可退额被永久低估，会员这笔钱再也退不出来。
     * {@code GREATEST(..., 0)}：段账本缺失的旧数据 / 未走完成事务就冲正时
     * 可能本来就没加过，地板 0 防负数。
     */
    @Update("""
            UPDATE stored_recharge_order
               SET refunded_amount = GREATEST(refunded_amount - #{amount}, 0)
             WHERE recharge_no = #{rechargeNo} AND status = 1
            """)
    int rollbackRefunded(@Param("rechargeNo") String rechargeNo, @Param("amount") long amount);
}
