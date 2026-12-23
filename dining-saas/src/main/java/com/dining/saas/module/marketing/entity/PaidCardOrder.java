package com.dining.saas.module.marketing.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 付费卡购买订单（{@code paid_card_order}，接口清单 M35）。
 *
 * <p>状态机：{@code 0 待支付 → 1 已支付（开卡）/ 2 已关闭（超时未付）/ 3 已退款}。
 * 开卡时机 = 支付成功回调之后，不是下单时 —— 与"发积分在支付成功之后"同一条纪律。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("paid_card_order")
public class PaidCardOrder extends BaseEntity {

    private Long memberId;

    private Long productId;

    private String orderNo;

    /** 实付（分）= 下单时产品售价 */
    private Long payAmount;

    /** 0 待支付 1 已支付 2 已关闭 3 已退款 */
    private Integer status;

    private LocalDateTime paidAt;
}
