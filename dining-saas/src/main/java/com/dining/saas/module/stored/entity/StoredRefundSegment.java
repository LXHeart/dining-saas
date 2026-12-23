package com.dining.saas.module.stored.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 储值退款 FIFO 拆段（{@code stored_refund_segment}）。
 *
 * <p>受理事务里与退款单一起定型：每段对应一笔原充值单的原路部分退款，
 * {@code seq} 与微信 {@code out_refund_no} 的 {@code -N} 后缀一一对应。
 * 卡壳重试按它知道该对哪笔充值单重发；失败冲正按它回退充值单可退额。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("stored_refund_segment")
public class StoredRefundSegment extends BaseEntity {

    /** 所属储值退款单号（stored_refund_order.refund_no） */
    private String refundNo;

    /** 会员（冗余，按会员统计处理中预占用） */
    private Long memberId;

    /** 段序（1 起，对应 out_refund_no 的 -N 后缀） */
    private Integer seq;

    /** 本段对应的原充值单号（FIFO 顺序） */
    private String rechargeNo;

    /** 本段退款本金（分） */
    private Long amount;

    /** 微信退款单号（受理凭证；未受理为 NULL） */
    private String wxRefundId;
    private String channelStatus;
    private String channelResultJson;
    private java.time.LocalDateTime channelConfirmedAt;
    /** 0 pending, 1 financially confirmed, 2 closed; null denotes legacy evidence. */
    private Integer status;
}
