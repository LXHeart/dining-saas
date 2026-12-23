package com.dining.saas.module.stored.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 储值充值单（{@code stored_recharge_order}）。
 *
 * <p><b>本金与赠送金在这里落快照</b>，回调入账只认快照：
 * 档位是商户调得最多的配置之一（P14 随时可改），
 * 如果回调时再回去查档位表，"充 300 送 50"可能已经变成"充 300 送 10"——
 * 顾客付了 300，赠送金凭空少 40，这种账没法对。
 *
 * <p>{@code rechargeNo} 同时作为 {@code payment_order.order_no} 落支付单（前缀 {@code RC}），
 * 微信回调靠它认出"这是充值不是点餐"。
 *
 * <p>{@code refundedAmount} 记该充值单累计已退本金：
 * 储值退款按 FIFO 对原充值单部分退款（架构设计 4.5），
 * 剩余可退额 = {@code rechargeAmount - refundedAmount}。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("stored_recharge_order")
public class StoredRechargeOrder extends BaseEntity {

    /** 充值单号（对外；payment_order.order_no 存的就是它） */
    private String rechargeNo;

    private Long memberId;

    /** 档位 ID（快照来源） */
    private Long planId;

    /** 档位名快照（档位可被改，入账以快照为准） */
    private String planName;

    /** 本金（分），即微信支付金额 */
    private Long rechargeAmount;

    /** 赠送金（分，到账但不参与支付金额；不退不折现） */
    private Long giftAmount;

    /** 我方支付单号（payment_order.payment_no） */
    private String paymentNo;

    /** 微信支付订单号，回调后回填 */
    private String wxTransactionId;

    /** 0 待支付 1 已入账 2 已关闭 */
    private Integer status;

    /** 支付超时（复用 payment_order 15 分钟机制） */
    private LocalDateTime expireAt;

    /** 入账时间（= 支付成功时间，退款时限从这起算） */
    private LocalDateTime paidAt;

    /** 该充值单累计已退本金（分）；剩余可退额 = rechargeAmount - refundedAmount */
    private Long refundedAmount;
}
