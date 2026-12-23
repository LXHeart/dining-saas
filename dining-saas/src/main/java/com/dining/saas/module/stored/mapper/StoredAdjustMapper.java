package com.dining.saas.module.stored.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 人工调储值（MB05）的账户原子更新。
 *
 * <p>为什么不复用 {@code StoredAccountMapper} 的既有方法：那些方法各有明确的
 * 记账科目语义（充值 / 退款 / 冻结……），人工调整是独立科目（{@code stored_flow.biz_type=6}），
 * 账户侧的 UPDATE 也单独成对，避免「往充值入账的 SQL 里塞一个负数」这类语义混用。
 *
 * <p>调减的余额条件写在 WHERE 里（{@code balance + delta >= 0}）——
 * 与 {@code StoredAccountMapper} 一致：让数据库保证不超扣，
 * 影响行数为 0 即余额不足（3006），并发下不会扣成负数。
 *
 * <p>WHERE 同时带冻结谓词（{@code frozen_* = 0}）：服务层的先查后更新
 * （校验冻结 → UPDATE）存在竞态窗口，校验和写入之间可能恰好有组合支付
 * 冻结进来 —— 谓词下推到 UPDATE 本身，冻结未结清时必然 0 行。
 */
@Mapper
public interface StoredAdjustMapper {

    /** 调本金（正 = 补录充值，负 = 冲正多充）。@return 0 表示调减超余额 */
    @Update("""
            UPDATE stored_account
               SET balance = balance + #{delta},
                   version = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND balance + #{delta} >= 0
               AND frozen_principal = 0
            """)
    int adjustPrincipal(@Param("merchantId") Long merchantId,
                        @Param("memberId") Long memberId,
                        @Param("delta") long delta);

    /** 调赠送金（同上，作用在赠送金轨道）。@return 0 表示调减超余额 */
    @Update("""
            UPDATE stored_account
               SET gift_balance = gift_balance + #{delta},
                   version       = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
               AND gift_balance + #{delta} >= 0
               AND frozen_gift = 0
            """)
    int adjustGift(@Param("merchantId") Long merchantId,
                   @Param("memberId") Long memberId,
                   @Param("delta") long delta);
}
