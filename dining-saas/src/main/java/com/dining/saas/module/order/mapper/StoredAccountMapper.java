package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.StoredAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 储值账户。
 *
 * <p>三个账户操作都写成<b>带余额条件的原子 UPDATE</b>：
 * 先 SELECT 再 UPDATE 的做法在并发下会超扣，而"余额不足"是资损级的 bug。
 * 用 {@code WHERE balance >= ?} 让数据库来保证不超扣，影响行数为 0 即代表余额不足。
 */
@Mapper
public interface StoredAccountMapper extends BaseMapper<StoredAccount> {

    /**
     * 行锁取账户（储值退款受理事务用）：串行化同会员的并发退款 ——
     * 余额校验、FIFO 拆段、扣本金必须在锁内一气呵成，否则两笔并发退款
     * 会对同一笔充值单合计退超（微信按原支付单限额拒第二段，单据永久卡死）。
     */
    @Select("""
            SELECT * FROM stored_account
             WHERE merchant_id = #{merchantId} AND member_id = #{memberId}
               FOR UPDATE
            """)
    StoredAccount lockByMember(@Param("merchantId") Long merchantId,
                               @Param("memberId") Long memberId);

    /**
     * 冻结：余额 → 冻结额。
     * 组合支付必须先冻结再收款，不能先收款再扣储值（方案 5.3.3）。
     *
     * @return 影响行数；0 表示余额不足
     */
    @Update("""
            UPDATE stored_account
               SET balance          = balance          - #{principal},
                   frozen_principal = frozen_principal + #{principal},
                   gift_balance     = gift_balance     - #{gift},
                   frozen_gift      = frozen_gift      + #{gift},
                   version          = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND status = 1 AND #{principal} >= 0 AND #{gift} >= 0
               AND (#{principal} = 0 OR balance >= #{principal})
               AND (#{gift} = 0 OR gift_balance >= #{gift})
            """)
    int freeze(@Param("merchantId") Long merchantId,
               @Param("memberId") Long memberId,
               @Param("principal") long principal,
               @Param("gift") long gift);

    /**
     * 正式扣减：冻结额清零（钱已经从余额里转到冻结额了，这里只是销账）。
     *
     * @return 影响行数；0 表示冻结额不足（异常状态，应当告警）
     */
    @Update("""
            UPDATE stored_account
               SET frozen_principal = frozen_principal - #{principal},
                   frozen_gift      = frozen_gift      - #{gift},
                   version          = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND frozen_principal >= #{principal}
               AND frozen_gift      >= #{gift}
            """)
    int confirm(@Param("merchantId") Long merchantId,
                @Param("memberId") Long memberId,
                @Param("principal") long principal,
                @Param("gift") long gift);

    /**
     * 解冻：冻结额 → 余额。用于取消订单、支付超时、支付失败。
     *
     * @return 影响行数；0 表示冻结额不足（异常状态）
     */
    @Update("""
            UPDATE stored_account
               SET balance          = balance          + #{principal},
                   frozen_principal = frozen_principal - #{principal},
                   gift_balance     = gift_balance     + #{gift},
                   frozen_gift      = frozen_gift      - #{gift},
                   version          = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND frozen_principal >= #{principal}
               AND frozen_gift      >= #{gift}
            """)
    int unfreeze(@Param("merchantId") Long merchantId,
                 @Param("memberId") Long memberId,
                 @Param("principal") long principal,
                 @Param("gift") long gift);

    /**
     * 退款退回：余额直接加回（退款不经过冻结额）。
     *
     * <p>与 {@link #unfreeze} 的区别：解冻是"撤销未完成的消费"，
     * 退款是"已完成消费的钱退回来"。两者都加余额，但记账科目不同 ——
     * 流水里一个是 5（解冻）、一个是 3（退款），日结对账要能分开看。
     */
    @Update("""
            UPDATE stored_account
               SET balance      = balance      + #{principal},
                   gift_balance = gift_balance + #{gift},
                   version      = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
            """)
    int refundBack(@Param("merchantId") Long merchantId,
                   @Param("memberId") Long memberId,
                   @Param("principal") long principal,
                   @Param("gift") long gift);

    /**
     * 充值入账：本金 / 赠送金分别累加，{@code total_recharge} 只加本金（不含赠送金）。
     *
     * <p>在微信支付回调成功之后调用（M25 入账时机），同一事务里补写两条
     * {@code stored_flow}（本金一条、赠送金一条），日结对账铁律
     * {@code SUM(stored_flow) == balance} 靠"同事务双写"保证。
     */
    @Update("""
            UPDATE stored_account
               SET balance        = balance        + #{principal},
                   gift_balance   = gift_balance   + #{gift},
                   total_recharge = total_recharge + #{principal},
                   version        = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
            """)
    int credit(@Param("merchantId") Long merchantId,
               @Param("memberId") Long memberId,
               @Param("principal") long principal,
               @Param("gift") long gift);

    /**
     * 储值余额退款：从本金里扣（赠送金不退）。
     * 带余额条件防超扣 —— 影响行数为 0 即余额不足，退款必须拒绝。
     */
    @Update("""
            UPDATE stored_account
               SET balance = balance - #{amount},
                   version = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND balance    >= #{amount}
            """)
    int deductForRefund(@Param("merchantId") Long merchantId,
                        @Param("memberId") Long memberId,
                        @Param("amount") long amount);

    /**
     * 退款失败冲正：把已退回的储值扣回来（N02 失败通知，方向与 {@link #refundBack} 相反）。
     *
     * <p><b>刻意不带余额条件</b>：退款到账后用户可能已经把钱花掉，
     * 此时扣不扣都不能让状态机卡住（卡住 = 微信永远重推 + 账实永不相符）。
     * 允许扣成负数 —— 负余额即「会员欠款」，下次充值先冲抵；
     * 只要同一事务里配上等额负流水，日结恒等式 {@code SUM(flow) == balance} 仍然成立。
     */
    @Update("""
            UPDATE stored_account
               SET balance      = balance      - #{principal},
                   gift_balance = gift_balance - #{gift},
                   version      = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
            """)
    int rollbackRefundBack(@Param("merchantId") Long merchantId,
                           @Param("memberId") Long memberId,
                           @Param("principal") long principal,
                           @Param("gift") long gift);
}
