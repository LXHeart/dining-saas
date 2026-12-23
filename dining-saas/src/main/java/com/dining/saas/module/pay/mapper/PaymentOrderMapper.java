package com.dining.saas.module.pay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.pay.entity.PaymentOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 支付单。 */
@Mapper
public interface PaymentOrderMapper extends BaseMapper<PaymentOrder> {

    @Select("SELECT * FROM payment_order WHERE order_no = #{orderNo}")
    PaymentOrder findByOrderNo(@Param("orderNo") String orderNo);

    /**
     * 按支付单号查。微信回调回传的 {@code out_trade_no} 是我们下单时传的
     * {@code payment_no}（见 PaymentService：out_trade_no 用支付单号不用订单号），
     * 所以回调要先按订单号、再按支付单号两个口径找支付单。
     */
    @Select("SELECT * FROM payment_order WHERE payment_no = #{paymentNo}")
    PaymentOrder findByPaymentNo(@Param("paymentNo") String paymentNo);

    @Select("SELECT * FROM payment_order WHERE payment_no=#{paymentNo} FOR UPDATE")
    PaymentOrder lockByPaymentNo(@Param("paymentNo") String paymentNo);

    /** Preserve the real transaction on a closed intent without turning it into an ordinary paid order. */
    @Update("""
            UPDATE payment_order SET wx_transaction_id=COALESCE(wx_transaction_id,#{transactionId}), notify_at=NOW(3)
             WHERE payment_no=#{paymentNo}
            """)
    int recordObservedPayment(@Param("paymentNo") String paymentNo, @Param("transactionId") String transactionId);

    /**
     * 标记已支付。带 status 条件是为了<b>幂等</b>：
     * 微信回调会重推，第二次进来影响行数为 0，不会重复记。
     */
    @Update("""
            UPDATE payment_order
               SET status = 1, wx_transaction_id = #{transactionId}, notify_at = NOW(3)
             WHERE order_no = #{orderNo} AND status = 0
            """)
    int markPaid(@Param("orderNo") String orderNo, @Param("transactionId") String transactionId);

    /**
     * 按支付单号标记已支付（回调链路用，{@code uk_payment_no} 唯一索引兜底幂等）。
     */
    @Update("""
            UPDATE payment_order
               SET status = 1, wx_transaction_id = #{transactionId}, notify_at = NOW(3)
             WHERE payment_no = #{paymentNo} AND status = 0
            """)
    int markPaidByPaymentNo(@Param("paymentNo") String paymentNo,
                            @Param("transactionId") String transactionId);
}
