package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.RefundOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 退款单。 */
@Mapper
public interface RefundOrderMapper extends BaseMapper<RefundOrder> {

    @Select("SELECT * FROM refund_order WHERE refund_no = #{refundNo}")
    RefundOrder findByRefundNo(@Param("refundNo") String refundNo);

    @Select("SELECT * FROM refund_order WHERE merchant_id=#{merchantId} "
            + "AND operation_namespace=#{namespace} AND idempotency_key_hash=#{keyHash}")
    RefundOrder findBinding(@Param("merchantId") Long merchantId, @Param("namespace") String namespace,
                            @Param("keyHash") String keyHash);

    @Select("SELECT * FROM refund_order WHERE refund_no=#{refundNo} FOR UPDATE")
    RefundOrder lockByRefundNo(@Param("refundNo") String refundNo);

    @Update("""
            UPDATE refund_order SET execution_phase='HANDOVER_PENDING', started_at=NOW(3)
             WHERE refund_no=#{refundNo} AND status=0 AND execution_phase='PREPARED'
               AND plan_version=#{version} AND cash_amount>0
            """)
    int startPlan(@Param("refundNo") String refundNo, @Param("version") int version);

    @Update("""
            UPDATE refund_order SET execution_phase='CONFIRMED', confirmed_cash_amount=#{cash},
                confirmed_by=#{actorId}, confirmed_at=NOW(3)
             WHERE refund_no=#{refundNo} AND status=0 AND plan_version=#{version}
               AND cash_amount=#{cash}
               AND ((cash_amount>0 AND execution_phase='HANDOVER_PENDING')
                 OR (cash_amount=0 AND execution_phase='PREPARED'))
            """)
    int confirmPlan(@Param("refundNo") String refundNo, @Param("version") int version,
                    @Param("cash") long cash, @Param("actorId") Long actorId);

    @Update("""
            UPDATE refund_order SET execution_phase='CANCELLED', status=2, fail_reason='操作者取消未交付计划'
             WHERE refund_no=#{refundNo} AND status=0 AND plan_version=#{version}
               AND (execution_phase='PREPARED'
                 OR (execution_phase='HANDOVER_PENDING' AND #{notDelivered}=TRUE))
            """)
    int cancelPlan(@Param("refundNo") String refundNo, @Param("version") int version,
                   @Param("notDelivered") boolean notDelivered);

    /** 该订单累计已退（分），用于判断是不是已经全额退完 */
    @Select("""
            SELECT IFNULL(SUM(refund_amount), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 1
            """)
    long sumRefunded(@Param("orderNo") String orderNo);

    /**
     * 含处理中的累计已退（分，R03）：处理中（status=0）的单子已预占退款额度，
     * 不计入会让并发第二笔退款超退。失败（2）不占额度。
     */
    @Select("""
            SELECT IFNULL(SUM(refund_amount), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status IN (0, 1)
            """)
    long sumRefundedIncludingPending(@Param("orderNo") String orderNo);

    /** 处理中单的微信渠道预占（分，R03 分摊上限用） */
    @Select("""
            SELECT IFNULL(SUM(wxpay_amount), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 0
            """)
    long pendingWxpay(@Param("orderNo") String orderNo);

    /** 处理中单的储值本金预占（分） */
    @Select("""
            SELECT IFNULL(SUM(stored_principal_amount), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 0
            """)
    long pendingPrincipal(@Param("orderNo") String orderNo);

    /** 处理中单的赠送金预占（分） */
    @Select("""
            SELECT IFNULL(SUM(stored_gift_amount), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 0
            """)
    long pendingGift(@Param("orderNo") String orderNo);

    /** 处理中单的积分渠道预占（分） */
    @Select("""
            SELECT IFNULL(SUM(point_amount), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 0
            """)
    long pendingPoint(@Param("orderNo") String orderNo);

    @Select("SELECT IFNULL(SUM(cash_amount), 0) FROM refund_order WHERE order_no = #{orderNo} AND status = 0")
    long pendingCash(@Param("orderNo") String orderNo);

    @Select("SELECT IFNULL(SUM(cash_amount), 0) FROM refund_order WHERE order_no = #{orderNo} AND status = 1")
    long sumCashRefunded(@Param("orderNo") String orderNo);

    /** 处理中的卡壳退款单（外部已受理但本地未完成动账），退款重试任务用（R04） */
    @Select("""
            SELECT * FROM refund_order
             WHERE status = 0 AND created_at < #{before}
               AND (execution_phase='CONFIRMED' OR (execution_phase='LEGACY' AND cash_amount=0 AND wxpay_amount>0))
             ORDER BY id LIMIT 50
            """)
    List<RefundOrder> findStuckBefore(@Param("before") LocalDateTime before);

    @Select("""
            SELECT MAX(id) FROM refund_order WHERE status=0 AND created_at < #{before}
             AND (execution_phase='CONFIRMED' OR (execution_phase='LEGACY' AND cash_amount=0 AND wxpay_amount>0))
            """)
    Long stuckUpperId(@Param("before") LocalDateTime before);

    @Select("""
            SELECT * FROM refund_order WHERE status=0 AND created_at < #{before}
             AND id > #{afterId} AND id <= #{upperId}
             AND (execution_phase='CONFIRMED' OR (execution_phase='LEGACY' AND cash_amount=0 AND wxpay_amount>0))
             ORDER BY id ASC LIMIT 50
            """)
    List<RefundOrder> findStuckPage(@Param("before") LocalDateTime before,
                                  @Param("afterId") long afterId, @Param("upperId") long upperId);

    /** 该订单累计已回补积分数（成功单）—— 累计差额法防取整残留（R13） */
    @Select("""
            SELECT IFNULL(SUM(point_back), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 1
            """)
    long sumPointBack(@Param("orderNo") String orderNo);

    /** 该订单累计已收回的消费获得积分（成功单）—— REC-01 累计差额法 */
    @Select("""
            SELECT IFNULL(SUM(point_earn_back), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 1
            """)
    long sumPointEarnBack(@Param("orderNo") String orderNo);

    /**
     * 该订单累计已退到微信的金额（仅成功单，CR23-005）—— 积分回收的赚取基数。
     * 处理中（0）的钱还没真退出去，计入会让并发的另一笔退款提前多收积分，
     * 而那笔处理中退款失败时没有任何路径把多收的还回来。
     */
    @Select("""
            SELECT IFNULL(SUM(wxpay_amount), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 1
            """)
    long sumWxpayRefunded(@Param("orderNo") String orderNo);

    /** 该订单累计已冲回成长值（成功单）—— 累计差额法防取整残留（R13） */
    @Select("""
            SELECT IFNULL(SUM(growth_back), 0) FROM refund_order
             WHERE order_no = #{orderNo} AND status = 1
            """)
    int sumGrowthBack(@Param("orderNo") String orderNo);

    /**
     * 外部受理成功凭证落库（R04 阶段 2）：独立于完成闸门提交，
     * 进程在后续本地动账前崩溃也能凭它 + 同一 refundNo 找回原申请。
     */
    @Update("""
            UPDATE refund_order
               SET wx_refund_id = #{wxRefundId}
             WHERE refund_no = #{refundNo} AND wx_refund_id IS NULL
            """)
    int acceptExternal(@Param("refundNo") String refundNo,
                       @Param("wxRefundId") String wxRefundId);

    /** Trusted success + local asset updates share one transaction. Acceptance IDs do not open this gate. */
    @Update("""
            UPDATE refund_order
               SET status = 1, execution_phase='COMPLETED', wx_refund_id = COALESCE(#{wxRefundId}, wx_refund_id),
                   refunded_at = #{businessAt}, channel_result_json=COALESCE(#{localEvidence},channel_result_json)
             WHERE refund_no = #{refundNo} AND status = 0 AND #{businessAt} IS NOT NULL
               AND (execution_phase='CONFIRMED' OR (execution_phase='LEGACY' AND cash_amount=0 AND wxpay_amount>0))
               AND (wxpay_amount = 0 OR (channel_status='SUCCESS' AND channel_confirmed_at IS NOT NULL AND channel_result_json IS NOT NULL))
            """)
    int markSucceeded(@Param("refundNo") String refundNo,
                      @Param("wxRefundId") String wxRefundId, @Param("businessAt") LocalDateTime businessAt,
                      @Param("localEvidence") String localEvidence);

    /**
     * 退款失败（本地<b>已</b>动账，status=1）：1 → 2 + 冲正。
     * 冲正幂等的唯一闸门：只有第一个到达的失败通知能翻转状态。
     */
    @Update("""
            UPDATE refund_order
               SET status = 2, execution_phase='FAILED', fail_reason = #{failReason}
             WHERE refund_no = #{refundNo} AND status = 1 AND cash_amount=0 AND 1=0
            """)
    int markFailedFromAccepted(@Param("refundNo") String refundNo,
                               @Param("failReason") String failReason);

    /**
     * 退款失败（本地<b>尚未</b>动账，status=0）：0 → 2，无需冲正。
     * 与 {@link #markFailedFromAccepted} 按前置状态精确分流，
     * 消除「读到 0、判定无需冲正的瞬间被并发受理完成」的竞态。
     */
    @Update("""
            UPDATE refund_order
               SET status = 2, execution_phase='FAILED', fail_reason = #{failReason}
             WHERE refund_no = #{refundNo} AND status = 0 AND cash_amount=0
               AND execution_phase IN ('CONFIRMED','LEGACY')
            """)
    int markFailedFromProcessing(@Param("refundNo") String refundNo,
                                 @Param("failReason") String failReason);

    @Update("UPDATE refund_order SET channel_status='SEND_UNKNOWN' WHERE refund_no=#{no} AND status=0 AND channel_status IS NULL AND wx_refund_id IS NULL")
    int claimInitialSend(@Param("no") String no);
    @Update("UPDATE refund_order SET fail_reason=#{reason} WHERE refund_no=#{no}")
    int recordChannelProblem(@Param("no") String no, @Param("reason") String reason);
    @Update("UPDATE refund_order SET channel_status=#{state}, channel_result_json=#{evidence}, wx_refund_id=#{wxId}, channel_confirmed_at=#{at} WHERE refund_no=#{no} AND status=0")
    int recordObservation(@Param("no") String no, @Param("state") String state, @Param("evidence") String evidence,
                          @Param("wxId") String wxId, @Param("at") LocalDateTime at);
    @Select("SELECT COALESCE(SUM(point_earn_due),0) FROM refund_order WHERE order_no=#{no} AND status=1")
    long sumPointEarnDue(@Param("no") String no);
    @Select("SELECT COUNT(*) FROM refund_order WHERE order_no=#{no} AND status=1 AND refund_no!=#{current} AND point_earn_due IS NULL")
    long countUnknownRewardDue(@Param("no") String no, @Param("current") String current);
    @Update("UPDATE refund_order SET channel_result_json=#{evidence}, fail_reason='HISTORICAL_LEDGER_REVIEW:SUCCESS' WHERE refund_no=#{no} AND status=1 AND channel_confirmed_at IS NULL")
    int recordHistoricalObservation(@Param("no") String no, @Param("evidence") String evidence);
}
