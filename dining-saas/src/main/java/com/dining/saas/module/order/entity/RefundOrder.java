package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 退款单（{@code refund_order}）。
 *
 * <p><b>钱从商户自己的商户号出，平台不垫资</b>（路径 A）。
 * 四个金额字段是分摊后的结果 —— 组合支付退款只能按
 * {@code order_payment} 的渠道占比拆，凭感觉分一定分错。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("refund_order")
public class RefundOrder extends BaseEntity {

    private String orderNo;

    /** 我方退款单号（对外） */
    private String refundNo;

    private String paymentNo;
    private String wxRefundId;

    /** 退款总额（分） */
    private Long refundAmount;

    /** 其中退到微信（分） */
    private Long wxpayAmount;

    /** 其中人工确认已退现金（分） */
    private Long cashAmount;

    /** 其中退到储值本金（分） */
    private Long storedPrincipalAmount;

    /** 其中退到赠送金（分，通常 = 0） */
    private Long storedGiftAmount;

    /** 其中退积分 */
    private Long pointAmount;

    /** 实际回补积分数（累计差额法防取整残留，R13） */
    private Long pointBack;

    /** 实际收回的消费获得积分（REC-01：按赚取基数退款比例；余额不足按余额封顶记短收） */
    private Long pointEarnBack;

    /** 实际冲回成长值（累计差额法防取整残留，R13） */
    private Integer growthBack;

    private String reason;

    /** 0处理中 1成功 2失败 */
    private Integer status;

    /** admin_user.id */
    private Long operatorId;
    private String failReason;

    private LocalDateTime refundedAt;

    private String operationNamespace;
    private String idempotencyKeyHash;
    private String actorType;
    private Long actorId;
    private String requestHash;
    /** Canonical client intent and separately resolved immutable line/kitchen snapshot. */
    private String requestSnapshot;
    private Integer planVersion;
    private String executionPhase;
    private LocalDateTime startedAt;
    private Long confirmedCashAmount;
    private Long confirmedBy;
    private LocalDateTime confirmedAt;
    private String completionResult;
    private Long sourceKitchenItemId;
    private String channelStatus;
    private String channelResultJson;
    private java.time.LocalDateTime channelConfirmedAt;
    private Long pointEarnDue;
    private String pointRecoveryState;
    private String pointRecoveryJson;
}
