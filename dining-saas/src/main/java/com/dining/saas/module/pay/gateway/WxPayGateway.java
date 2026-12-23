package com.dining.saas.module.pay.gateway;

import java.time.LocalDateTime;

/**
 * 微信支付网关。
 *
 * <p>抽成接口有两个原因：
 * <ol>
 *   <li><b>路径 A 下每个商户一套密钥</b>，不能像官方 SDK 那样用单例 Config，
 *       所以"用谁的密钥发请求"必须是显式入参；</li>
 *   <li><b>验证配置必须能脱离真实网络被测试</b> ——
 *       "保存配置后自动验证"这条链路如果只能靠真调微信来测，那就永远没人测。</li>
 * </ol>
 */
public interface WxPayGateway {

    /** 平台证书条目（已从微信的加密字段里解出 PEM） */
    record PlatformCertItem(String serialNo,
                            String pem,
                            LocalDateTime effectiveAt,
                            LocalDateTime expireAt) {
    }

    /** 微信返回的错误 */
    class WxPayException extends RuntimeException {
        private final String code;
        private final Integer httpStatus;
        private final boolean responseVerified;
        private final RefundChannelResult.Source operation;
        private final String requestMerchant;
        private final String requestRefundNo;

        public WxPayException(String code, String message) {
            this(code, message, null, false, null, null, null);
        }

        // Only gateway adapters in this package may attach authenticated response facts.
        WxPayException(String code, String message, Integer httpStatus, boolean responseVerified,
                       RefundChannelResult.Source operation, String requestMerchant, String requestRefundNo) {
            super(message);
            this.code = code;
            this.httpStatus = httpStatus;
            this.responseVerified = responseVerified;
            this.operation = operation;
            this.requestMerchant = requestMerchant;
            this.requestRefundNo = requestRefundNo;
        }

        public Integer getHttpStatus() { return httpStatus; }
        public boolean isResponseVerified() { return responseVerified; }
        public RefundChannelResult.Source getOperation() { return operation; }
        public boolean confirmedNotFound(String merchant, String refundNo) {
            return responseVerified && Integer.valueOf(404).equals(httpStatus)
                    && operation == RefundChannelResult.Source.QUERY && "RESOURCE_NOT_EXISTS".equals(code)
                    && merchant != null && refundNo != null
                    && merchant.equals(requestMerchant) && refundNo.equals(requestRefundNo);
        }

        /** 微信的错误码，如 APPID_MCHID_NOT_MATCH、SIGN_ERROR */
        public String getCode() {
            return code;
        }

        /**
         * 结果<b>不确定</b>：请求可能已被微信受理，只是响应丢了 / 读不出来
         * （网络超时、报文解析失败、200 缺关键字段、渠道侧系统错误）。
         *
         * <p>调用方对这类错误<b>绝不能按失败终态处理</b> —— 否则渠道已退款、
         * 本地却标失败并回滚资产，账就单边了（CR23-002）。正确动作是保持单据
         * 处理中，靠同单号幂等重发或回调对账补终态。确定拒绝（带明确错误码的
         * 4xx / 参数错）才允许置失败。
         */
        public boolean isUncertain() {
            if (code == null) {
                return true;   // 连错误码都没有 = 响应不可信
            }
            return switch (code) {
                case "NETWORK_ERROR", "PARSE_ERROR", "NO_REFUND_ID", "NO_PREPAY_ID",
                        "SYSTEM_ERROR", "SYSTEMERROR", "UNTRUSTED_REFUND", "SIGNATURE_ERROR" -> true;
                default -> code.startsWith("HTTP_5");
            };
        }
    }

    /**
     * 拉取平台证书。
     *
     * <p><b>这个调用同时承担两件事</b>：
     * <ol>
     *   <li><b>验证配置是否有效</b> —— 能成功返回，说明商户号、证书序列号、私钥三者匹配；
     *       失败时微信会给出明确错误码（如 {@code APPID_MCHID_NOT_MATCH}），直接回显给商户；</li>
     *   <li><b>拿到回调验签用的平台证书</b> —— 这是 {@code wxpay_platform_cert} 的唯一数据来源。</li>
     * </ol>
     * 所以它不是一个"顺便"的接口，而是开通流程里不可跳过的一步。
     */
    java.util.List<PlatformCertItem> fetchPlatformCerts(String mchId,
                                                        String serialNo,
                                                        String privateKeyPem,
                                                        String apiV3Key);

    /** JSAPI 下单请求（金额单位：分） */
    record JsapiOrder(String appid,
                      String description,
                      String outTradeNo,
                      String notifyUrl,
                      long amount,
                      String openid,
                      java.time.LocalDateTime expireAt) {
    }

    /**
     * JSAPI 下单，返回 {@code prepay_id}。
     *
     * <p><b>{@code notify_url} 必须带该商户自己的随机 token</b>（方案 8.4.3）——
     * 否则回调进来时认不出是哪个商户，解密都做不了。
     *
     * <p>{@code out_trade_no} 用<b>支付单号 {@code payment_no}</b> 而不是订单号：
     * 同一订单可能多次发起支付（第一次超时了再来一次），用订单号会导致第二次下单失败
     * （微信侧商户订单号重复）。
     */
    String jsapiPrepay(String mchId,
                       String serialNo,
                       String privateKeyPem,
                       JsapiOrder order);

    /** 退款请求（金额单位：分） */
    record RefundApply(String paymentNo,
                       String outRefundNo,
                       String reason,
                       String notifyUrl,
                       /** 原订单总金额（分） */
                       long total,
                       /** 本次退款金额（分） */
                       long refund, String originalTransactionId) {
        public RefundApply(String paymentNo, String outRefundNo, String reason, String notifyUrl, long total, long refund) {
            this(paymentNo, outRefundNo, reason, notifyUrl, total, refund, null);
        }
    }

    /**
     * 申请退款，返回微信退款单号。
     *
     * <p>路径 A 下<b>钱从商户自己的商户号出，平台不垫资</b>。
     * {@code total} 必须是原支付单的金额 —— 传错微信会直接拒绝。
     */
    RefundChannelResult refund(String mchId,
                  String serialNo,
                  String privateKeyPem,
                  RefundApply apply);
    RefundChannelResult queryRefund(String mchId, String serialNo, String privateKeyPem, String outRefundNo);
    default String partnerPrepay(com.dining.saas.module.pay.entity.MerchantPayConfig config,JsapiOrder order){throw new WxPayException("PARTNER_UNAVAILABLE","服务商支付通道尚未启用");}
    default RefundChannelResult partnerRefund(com.dining.saas.module.pay.entity.MerchantPayConfig config,RefundApply apply){throw new WxPayException("PARTNER_UNAVAILABLE","服务商退款通道尚未启用");}
    default RefundChannelResult partnerQueryRefund(com.dining.saas.module.pay.entity.MerchantPayConfig config,String no){throw new WxPayException("PARTNER_UNAVAILABLE","服务商退款查询尚未启用");}
}
