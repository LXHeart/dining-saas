package com.dining.saas.module.pay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.pay.entity.WxpayNotifyLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 回调日志。<b>只增不改</b>，除了回填解密/处理结果 ——
 * 那两列是排查时唯一能定位到商户的线索。
 */
@Mapper
public interface WxpayNotifyLogMapper extends BaseMapper<WxpayNotifyLog> {

    /** Explicit tenant predicates are required: this callback source also contains unbound rows. */
    @org.apache.ibatis.annotations.Select("SELECT MIN(received_at) FROM wxpay_notify_log WHERE merchant_id=#{merchantId}")
    java.time.LocalDateTime firstReceivedAt(@Param("merchantId") Long merchantId);

    @org.apache.ibatis.annotations.Select("""
        SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=#{merchantId} AND process_status=2
          AND received_at >= #{from} AND received_at < #{to}
        """)
    long countFailedWindow(@Param("merchantId") Long merchantId,
                          @Param("from") java.time.LocalDateTime from,@Param("to") java.time.LocalDateTime to);

    @org.apache.ibatis.annotations.Select("SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=#{merchantId} AND process_status=2")
    long countUnresolved(@Param("merchantId") Long merchantId);

    @org.apache.ibatis.annotations.Select("""
        <script>
        SELECT id,received_at FROM wxpay_notify_log
         WHERE merchant_id=#{merchantId} AND process_status=2 AND received_at &lt; #{to}
         <if test="from != null">AND received_at &gt;= #{from}</if>
         <if test="afterTime != null">
           AND (received_at &gt; #{afterTime} OR (received_at=#{afterTime} AND id &gt; #{afterId}))
         </if>
         ORDER BY received_at,id LIMIT 200
        </script>
        """)
    java.util.List<WxpayNotifyLog> failedPage(@Param("merchantId") Long merchantId,
        @Param("from") java.time.LocalDateTime from,@Param("to") java.time.LocalDateTime to,
        @Param("afterTime") java.time.LocalDateTime afterTime,@Param("afterId") Long afterId);

    @org.apache.ibatis.annotations.Select("SELECT * FROM wxpay_notify_log WHERE id=#{id} FOR UPDATE")
    WxpayNotifyLog lockById(@Param("id") Long id);

    @Update("UPDATE wxpay_notify_log SET merchant_id=#{merchantId}, process_status=2,error_msg=#{errorMsg} WHERE id=#{id} AND biz_order_no IS NULL AND payment_no IS NULL")
    int failUnbound(@Param("id") Long id,@Param("merchantId") Long merchantId,@Param("errorMsg") String errorMsg);

    @Update("""
            UPDATE wxpay_notify_log SET biz_order_no=#{bizOrderNo},payment_no=#{paymentNo},
                wx_transaction_id=#{transactionId},verified_amount=#{amount},exception_code='LATE_PAYMENT_CONFLICT',
                process_status=2,error_msg='真实付款与订单收款状态冲突，请按原支付单人工核账'
             WHERE id=#{id} AND merchant_id=#{merchantId} AND decrypt_status=1
            """)
    int markLatePaymentConflict(@Param("id") Long id, @Param("merchantId") Long merchantId,
                           @Param("bizOrderNo") String bizOrderNo, @Param("paymentNo") String paymentNo,
                           @Param("transactionId") String transactionId, @Param("amount") long amount);

    @Update("""
            UPDATE wxpay_notify_log SET biz_order_no=#{bizOrderNo},payment_no=#{paymentNo},
                wx_transaction_id=#{transactionId},verified_amount=#{amount},
                exception_code=COALESCE(exception_code,#{exceptionCode})
             WHERE id=#{id} AND merchant_id=#{merchantId} AND decrypt_status=1
            """)
    int fillTrustedPayment(@Param("id") Long id, @Param("merchantId") Long merchantId,
                           @Param("bizOrderNo") String bizOrderNo, @Param("paymentNo") String paymentNo,
                           @Param("transactionId") String transactionId, @Param("amount") long amount,
                           @Param("exceptionCode") String exceptionCode);

    @Update("""
            UPDATE wxpay_notify_log
               SET merchant_id = #{merchantId}, event_type = #{eventType},
                   resource_id = #{resourceId}, decrypt_status = #{decryptStatus},
                   process_status = CASE WHEN exception_code IS NULL THEN #{processStatus} ELSE 2 END,
                   error_msg = CASE WHEN exception_code IS NULL THEN #{errorMsg} ELSE error_msg END
             WHERE id = #{id}
            """)
    int fillResult(@Param("id") Long id,
                   @Param("merchantId") Long merchantId,
                   @Param("eventType") String eventType,
                   @Param("resourceId") String resourceId,
                   @Param("decryptStatus") int decryptStatus,
                   @Param("processStatus") int processStatus,
                   @Param("errorMsg") String errorMsg);
}
