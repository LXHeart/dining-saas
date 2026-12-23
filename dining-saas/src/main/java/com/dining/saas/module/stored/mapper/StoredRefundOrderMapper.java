package com.dining.saas.module.stored.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.stored.entity.StoredRefundOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 储值余额退款单。 */
@Mapper
public interface StoredRefundOrderMapper extends BaseMapper<StoredRefundOrder> {

    @Select("SELECT * FROM stored_refund_order WHERE refund_no = #{refundNo}")
    StoredRefundOrder findByRefundNo(@Param("refundNo") String refundNo);

    /** 该会员累计已成功退出的本金（分），用于与 balance / total_recharge 对账 */
    @Select("""
            SELECT IFNULL(SUM(refund_amount), 0) FROM stored_refund_order
             WHERE member_id = #{memberId} AND status = 1
            """)
    long sumRefunded(@Param("memberId") Long memberId);

    /**
     * 完成事务（阶段 B）：0→1 完成闸门 + 受理凭证串一起落库。
     * 条件 {@code status = 0} 即幂等闸门，语义与 {@code refund_order.markSucceeded} 一致；
     * 受理侧 / 回调 / 卡壳重试三方共用，回写充值单账本只发生一次。
     */
    @Update("""
            UPDATE stored_refund_order
               SET status = 1, wx_refund_ids = #{wxRefundIds}, refunded_at = #{businessAt}
             WHERE refund_no = #{refundNo} AND status = 0 AND #{businessAt} IS NOT NULL
            """)
    int complete(@Param("refundNo") String refundNo,
                 @Param("wxRefundIds") String wxRefundIds, @Param("businessAt") java.time.LocalDateTime businessAt);

    /** 卡壳补跑（R04 同款）：处理中超过 {@code before} 的单子 */
    @Select("""
            SELECT * FROM stored_refund_order
             WHERE status = 0 AND created_at < #{before}
             ORDER BY created_at ASC LIMIT 100
            """)
    java.util.List<StoredRefundOrder> findStuckBefore(@Param("before") java.time.LocalDateTime before);

    @Select("SELECT MAX(id) FROM stored_refund_order WHERE status=0 AND created_at < #{before}")
    Long stuckUpperId(@Param("before") java.time.LocalDateTime before);

    @Select("""
            SELECT * FROM stored_refund_order WHERE status=0 AND created_at < #{before}
             AND id > #{afterId} AND id <= #{upperId} ORDER BY id ASC LIMIT 100
            """)
    java.util.List<StoredRefundOrder> findStuckPage(@Param("before") java.time.LocalDateTime before,
                                                 @Param("afterId") long afterId, @Param("upperId") long upperId);

    /**
     * 退款回调失败终态（N02）：<b>处理中 → 失败</b>（0 → 2）。
     * 与 {@link #markFailedFromAccepted} 按前置状态精确分流 —— 冲正方要靠
     * 「翻转前是 0 还是 1」判断各段账本有没有入过账（CR23-004）：
     * 入账只发生在完成事务（0→1），先 0 后 2 说明从未入账，充值单账本一个数不能动。
     * 两个 CAS 也消除了「读到 0 的瞬间被并发完成翻成 1」的竞态。
     */
    @Update("""
            UPDATE stored_refund_order
               SET status = 2, fail_reason = #{failReason}
             WHERE refund_no = #{refundNo} AND status = 0
            """)
    int markFailedFromProcessing(@Param("refundNo") String refundNo,
                                 @Param("failReason") String failReason);

    /** Retained compatibility method; successful financial facts must never be reversed by a late event. */
    @Update("""
            UPDATE stored_refund_order
               SET status = 2, fail_reason = #{failReason}
             WHERE refund_no = #{refundNo} AND status = 1 AND 1=0
            """)
    int markFailedFromAccepted(@Param("refundNo") String refundNo,
                               @Param("failReason") String failReason);

    @Select("SELECT * FROM stored_refund_order WHERE refund_no=#{no} FOR UPDATE")
    StoredRefundOrder lockByRefundNo(@Param("no") String no);
    @Update("UPDATE stored_refund_order SET fail_reason=#{reason} WHERE refund_no=#{no}")
    int recordConflict(@Param("no") String no, @Param("reason") String reason);
}
