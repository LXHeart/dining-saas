package com.dining.saas.module.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** Legacy direct configuration or an internal projection of an immutable service-provider route. */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("merchant_pay_config")
public class MerchantPayConfig extends BaseEntity {

    @com.baomidou.mybatisplus.annotation.TableField(exist=false)
    private String paymentMode;
    @com.baomidou.mybatisplus.annotation.TableField(exist=false)
    private String spMchId;
    @com.baomidou.mybatisplus.annotation.TableField(exist=false)
    private Long providerRouteId;
    @com.baomidou.mybatisplus.annotation.TableField(exist=false)
    private String wechatPublicKey;
    @com.baomidou.mybatisplus.annotation.TableField(exist=false)
    private String wechatSerial;
    public boolean partner(){return "PARTNER".equals(paymentMode);}

    /** 支付渠道，目前固定 wechat */
    private String channel;

    /** 商户自己的小程序 appid */
    private String appid;

    /** 商户自己的商户号 */
    private String mchId;

    /** APIv3 密钥（AES-GCM 密文） */
    private byte[] apiV3KeyEnc;

    /** 商户 API 证书私钥（AES-GCM 密文，绝不落盘明文） */
    private byte[] privateKeyEnc;

    private String certSerialNo;
    private LocalDateTime certExpireAt;

    /**
     * 回调路径里的随机串。<b>不能用自增 merchant_id</b> ——
     * 那等于把"我是第几个商户"写进公网 URL，还能被枚举。
     */
    private String notifyToken;

    /** 0未验证 1已验证 2异常 */
    private Integer status;
    private LocalDateTime verifiedAt;
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private String failReason;
    private Long version;
    private Long activeVersion;
    private Long latestRequestId;
    private String validationSource;
}
