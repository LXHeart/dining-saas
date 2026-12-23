package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 订单优惠明细（{@code order_discount}）。
 *
 * <p><b>逐项记录优惠来源，这是退款能算对的唯一依据。</b>
 * 只记一个总折扣额的话，部分退款时根本算不出该退多少。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("order_discount")
public class OrderDiscount extends BaseEntity {

    private Long orderId;
    /** NULL = 整单级优惠 */
    private Long orderItemId;

    /** 1会员价 2优惠券 3付费卡权益 4人工改价 */
    private Integer sourceType;
    private Long sourceId;
    private String sourceName;
    private Long discountAmount;
}
