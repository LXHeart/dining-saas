package com.dining.saas.module.pay.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 微信支付回调日志。
 *
 * <p><b>这是全库唯一允许 {@code merchant_id} 为 NULL 的表。</b>
 * 原因很实在：回调解密失败时根本不知道是哪个商户，
 * 而那一刻的原始报文是排查的唯一线索 —— 丢了就只能让商户自己回忆。
 *
 * <p>只增不改（除了回填解密结果），保留 180 天。
 */
@Data
@TableName("wxpay_notify_log")
public class WxpayNotifyLog {

    @TableId
    private Long id;

    /** 解密成功回填；失败时为空 */
    private Long merchantId;

    private String notifyToken;

    /** 1支付回调 2退款回调 */
    private Integer notifyType;

    private String eventType;
    private String resourceId;

    /** 原始报文（幂等与排查用） */
    private String rawBody;

    /** 1解密成功 0解密失败 */
    private Integer decryptStatus;

    /** 0未处理 1已处理 2处理失败 3重复忽略 */
    private Integer processStatus;

    private String errorMsg;
    private LocalDateTime receivedAt;
    private String bizOrderNo;
    private String paymentNo;
    private String wxTransactionId;
    private Long verifiedAmount;
    private String exceptionCode;
}
