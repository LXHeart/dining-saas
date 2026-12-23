package com.dining.saas.module.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 微信支付「平台证书」（{@code wxpay_platform_cert}）—— 回调验签用的公钥。
 *
 * <p>注意与<b>商户 API 证书</b>区分：
 * <ul>
 *   <li>商户 API 证书（私钥）：我们拿去<b>签名</b>请求；</li>
 *   <li>平台证书（公钥）：我们拿去<b>验签</b>回调。</li>
 * </ul>
 * 两者都会轮换，平台证书由商户私钥调用微信接口下载，到期前 30 天要告警。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wxpay_platform_cert")
public class WxpayPlatformCert extends BaseEntity {

    private String serialNo;
    private String certPem;
    private LocalDateTime effectiveAt;
    private LocalDateTime expireAt;
    /** 1启用 0已轮换 */
    private Integer status;
}
