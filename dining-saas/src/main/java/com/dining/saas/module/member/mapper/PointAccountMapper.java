package com.dining.saas.module.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.member.entity.PointAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 积分账户。
 *
 * <p>两个账户操作都写成<b>带余额条件的原子 UPDATE</b>，理由与 {@code stored_account} 一样：
 * 先 SELECT 再 UPDATE 在并发下会超扣，而积分是商户负债，超扣就是资损。
 */
@Mapper
public interface PointAccountMapper extends BaseMapper<PointAccount> {

    @Select("SELECT * FROM point_account WHERE member_id = #{memberId}")
    PointAccount findByMember(@Param("memberId") Long memberId);

    /**
     * 抵现扣减。
     *
     * @return 影响行数；0 表示积分不足
     */
    @Update("""
            UPDATE point_account
               SET balance    = balance    - #{amount},
                   total_used = total_used + #{amount},
                   version    = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND balance    >= #{amount}
               AND #{amount} > 0
            """)
    int deduct(@Param("merchantId") Long merchantId,
               @Param("memberId") Long memberId,
               @Param("amount") long amount);

    /**
     * 退款冲正 / 取消退回。
     *
     * <p>与 {@link #deduct} 的区别不只是方向：冲正<b>不回退</b> {@code total_used} ——
     * 那一项是"累计使用过多少"，是统计口径，退款不该改写历史。
     */
    @Update("""
            UPDATE point_account
               SET balance = balance + #{amount},
                   version = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND #{amount} > 0
            """)
    int addBack(@Param("merchantId") Long merchantId,
                @Param("memberId") Long memberId,
                @Param("amount") long amount);

    /** 消费获得积分 */
    @Update("""
            UPDATE point_account
               SET balance    = balance    + #{amount},
                   total_earn = total_earn + #{amount},
                   version    = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND #{amount} > 0
            """)
    int earn(@Param("merchantId") Long merchantId,
             @Param("memberId") Long memberId,
             @Param("amount") long amount);
}
