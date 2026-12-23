package com.dining.saas.module.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 支付单（{@code payment_order}）—— 按<b>商户自己的商户号</b>发起。
 *
 * <p>{@code mch_id} / {@code appid} 在这里冗余一份，是为了溯源：
 * 三个月后有人问"这笔钱进了谁家商户号"，不用去翻当时的配置快照。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("payment_order")
public class PaymentOrder extends BaseEntity {

    /** Immutable route: null on pre-migration rows means DIRECT. */
    private String paymentMode;
    private Long providerRouteId;
    private String spMchId;

    /** 业务订单号 order.order_no */
    private String orderNo;

    /** 我方支付单号（对外） */
    private String paymentNo;

    /** 实际收款的商户号 */
    private String mchId;

    /** 发起支付的小程序 appid */
    private String appid;

    /** 微信支付订单号，回调后回填 */
    private String wxTransactionId;

    /** 应付（分）—— 只含微信那一段，储值部分不在这里 */
    private Long amount;

    /** 0待支付 1已支付 2已关闭 3退款中 4已退款 */
    private Integer status;

    /** 1 JSAPI */
    private Integer payType;

    /** 组合支付的储值冻结 15 分钟超时（方案 5.3.3） */
    private LocalDateTime expireAt;
    private LocalDateTime notifyAt;
}
