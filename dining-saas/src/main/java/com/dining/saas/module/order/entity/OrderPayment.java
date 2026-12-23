package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 订单支付明细（{@code order_payment}）—— 按渠道拆分。
 *
 * <p><b>组合支付退款只能靠这张表算比例。</b>
 * 顾客用「储值 30 + 微信 85」付了 115，退一道 30 元的菜时，
 * 该退多少储值、多少微信，必须按这里的比例分摊，凭感觉分一定会分错。
 *
 * <p>尾差用「应退总额 − 已退合计」兜底，别让分币对不上。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("order_payment")
public class OrderPayment extends BaseEntity {

    private Long orderId;

    /** 1微信支付 2储值本金 3储值赠送金 4积分 */
    private Integer payChannel;

    /** 本渠道金额（分） */
    private Long amount;

    /** 本渠道已退（分） */
    private Long refundedAmount;

    /** 0待支付 1已支付 2部分退款 3已退款 */
    private Integer status;

    /** 渠道交易号（微信 transaction_id） */
    private String tradeNo;

    private LocalDateTime paidAt;
}
