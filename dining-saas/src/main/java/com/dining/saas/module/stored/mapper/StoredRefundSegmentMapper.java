package com.dining.saas.module.stored.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.stored.entity.StoredRefundSegment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 储值退款 FIFO 拆段。
 *
 * <p>三段式受理的段级账本：受理时定型（哪笔充值单退多少），受理凭证逐段落库，
 * 卡壳重试与失败冲正都按段精确对账。
 */
@Mapper
public interface StoredRefundSegmentMapper extends BaseMapper<StoredRefundSegment> {

    @Select("""
            SELECT * FROM stored_refund_segment
             WHERE refund_no = #{refundNo}
             ORDER BY seq ASC
            """)
    List<StoredRefundSegment> listByRefundNo(@Param("refundNo") String refundNo);

    @Select("""
            SELECT * FROM stored_refund_segment
             WHERE refund_no = #{refundNo} AND seq = #{seq}
            """)
    StoredRefundSegment findByRefundNoAndSeq(@Param("refundNo") String refundNo,
                                             @Param("seq") int seq);

    /**
     * 落受理凭证。只在有凭证时写入一次（{@code IS NULL} 条件），
     * 重试 / 回调补凭证重复执行不影响行数语义。
     */
    @Update("""
            UPDATE stored_refund_segment
               SET wx_refund_id = #{wxRefundId}
             WHERE refund_no = #{refundNo} AND seq = #{seq} AND wx_refund_id IS NULL
            """)
    int recordWxRefundId(@Param("refundNo") String refundNo, @Param("seq") int seq,
                         @Param("wxRefundId") String wxRefundId);

    /**
     * 处理中（status=0）退款单的段预占用：受理事务先扣本金，充值单账本要等
     * 完成事务才回写 —— 不把这段预占计入 FIFO 可退额，两笔并发退款会对同一笔
     * 充值单合计退超（微信侧按原支付单限额会直接拒绝第二段，单据永久卡死）。
     *
     * @return rechargeNo → 预占金额（分）
     */
    @Select("""
            SELECT s.recharge_no AS rechargeNo, SUM(s.amount) AS occupied
              FROM stored_refund_segment s
              JOIN stored_refund_order o
                ON o.merchant_id = s.merchant_id AND o.refund_no = s.refund_no
             WHERE s.merchant_id = #{merchantId}
               AND s.member_id = #{memberId}
               AND o.status = 0 AND (s.status=0 OR s.status IS NULL)
             GROUP BY s.recharge_no
            """)
    List<Map<String, Object>> pendingOccupation(@Param("merchantId") Long merchantId,
                                                @Param("memberId") Long memberId);

    @Select("SELECT * FROM stored_refund_segment WHERE refund_no=#{no} AND seq=#{seq} FOR UPDATE")
    StoredRefundSegment lockSegment(@Param("no") String no, @Param("seq") int seq);
    @Update("UPDATE stored_refund_segment SET channel_status='SEND_UNKNOWN' WHERE refund_no=#{no} AND seq=#{seq} AND (status=0 OR status IS NULL) AND channel_status IS NULL AND wx_refund_id IS NULL")
    int claimInitialSend(@Param("no") String no, @Param("seq") int seq);
    @Update("UPDATE stored_refund_segment SET status=#{status}, channel_status=#{channel}, channel_result_json=#{json}, wx_refund_id=#{wx}, channel_confirmed_at=#{at} WHERE refund_no=#{no} AND seq=#{seq} AND (status=0 OR status IS NULL)")
    int recordObservation(@Param("no") String no, @Param("seq") int seq, @Param("status") int status,
        @Param("channel") String channel, @Param("json") String json, @Param("wx") String wx,
        @Param("at") java.time.LocalDateTime at);
}
