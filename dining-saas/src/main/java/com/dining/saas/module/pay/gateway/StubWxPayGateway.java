package com.dining.saas.module.pay.gateway;

import com.dining.saas.module.pay.crypto.WxPayRequestSigner;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

/**
 * 测试用的假网关（{@code dining.pay.gateway=stub} 时启用）。
 *
 * <p><b>为什么要有它</b>：「保存配置 → 自动验证 → 写入平台证书」这条链路
 * 如果只能靠真调微信来测，那就永远没人测 —— 而它偏偏是开通流程里最容易出错的一步。
 *
 * <p>它不会"一律成功"：私钥解析不了、APIv3 密钥为空、商户号是约定的失败号，
 * 都会按真实微信那样抛 {@code WxPayException}，这样失败分支也能被覆盖。
 */
@Slf4j
public class StubWxPayGateway implements WxPayGateway {

    /** 约定的失败商户号，用于测试错误分支（如 AppID 与商户号未关联） */
    public static final String FAIL_MCH_ID = "1900000000";

    @Override
    public List<PlatformCertItem> fetchPlatformCerts(String mchId, String serialNo,
                                                     String privateKeyPem, String apiV3Key) {
        try {
            WxPayRequestSigner.loadPrivateKey(privateKeyPem);
        } catch (Exception e) {
            throw new WxPayException("SIGN_ERROR", "商户私钥无效：" + e.getMessage());
        }
        if (apiV3Key == null || apiV3Key.isBlank()) {
            throw new WxPayException("PARAM_ERROR", "APIv3 密钥不能为空");
        }
        if (FAIL_MCH_ID.equals(mchId)) {
            throw new WxPayException("APPID_MCHID_NOT_MATCH", "AppID 与商户号未关联");
        }

        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            KeyPair kp = gen.generateKeyPair();
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                    .encodeToString(kp.getPublic().getEncoded())
                    + "\n-----END PUBLIC KEY-----";

            log.info("stub gateway: issued cert for mchId={}, serial={}", mchId, serialNo);
            return List.of(new PlatformCertItem(serialNo, pem,
                    LocalDateTime.now(), LocalDateTime.now().plusYears(5)));
        } catch (Exception e) {
            throw new WxPayException("SYSTEM_ERROR", e.getMessage());
        }
    }

    @Override
    public String jsapiPrepay(String mchId, String serialNo, String privateKeyPem, JsapiOrder order) {
        try {
            WxPayRequestSigner.loadPrivateKey(privateKeyPem);
        } catch (Exception e) {
            throw new WxPayException("SIGN_ERROR", "商户私钥无效：" + e.getMessage());
        }
        if (FAIL_MCH_ID.equals(mchId)) {
            throw new WxPayException("APPID_MCHID_NOT_MATCH", "AppID 与商户号未关联");
        }
        if (order == null || order.outTradeNo() == null || order.amount() <= 0
                || order.openid() == null) {
            throw new WxPayException("PARAM_ERROR", "下单参数不完整");
        }
        if (order.notifyUrl() == null || !order.notifyUrl().contains("/pay/notify/")) {
            // 这条很重要：notify_url 不带随机 token，回调就认不出商户（8.4.3）
            throw new WxPayException("PARAM_ERROR", "notify_url 必须带 /pay/notify/{token}");
        }
        log.info("stub prepay: mchId={}, outTradeNo={}, amount={}",
                mchId, order.outTradeNo(), order.amount());
        return "wx" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 28);
    }

    @Override
    public RefundChannelResult refund(String mchId, String serialNo, String privateKeyPem, RefundApply apply) {
        try {
            WxPayRequestSigner.loadPrivateKey(privateKeyPem);
        } catch (Exception e) {
            throw new WxPayException("SIGN_ERROR", "商户私钥无效：" + e.getMessage());
        }
        if (FAIL_MCH_ID.equals(mchId)) {
            throw new WxPayException("APPID_MCHID_NOT_MATCH", "AppID 与商户号未关联");
        }
        if (apply == null || apply.refund() <= 0 || apply.paymentNo() == null) {
            throw new WxPayException("PARAM_ERROR", "退款参数不完整");
        }
        // 真实微信会校验：退款金额不能超过实付、total 必须等于原单金额
        if (apply.refund() > apply.total()) {
            throw new WxPayException("PARAM_ERROR", "退款金额不能超过原单金额");
        }
        log.info("stub refund: mchId={}, outRefundNo={}, refund={}",
                mchId, apply.outRefundNo(), apply.refund());
        String k = mchId + ":" + apply.outRefundNo();
        RefundChannelResult result = refunds.computeIfAbsent(k, ignored -> new RefundChannelResult(
                apply.outRefundNo(), "RF" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0,28),
                apply.paymentNo(), apply.originalTransactionId(), mchId, apply.refund(), apply.total(), "CNY",
                "PROCESSING", null, RefundChannelResult.Source.APPLY));
        return result;
    }
    private final java.util.Map<String, RefundChannelResult> refunds = new java.util.concurrent.ConcurrentHashMap<>();
    @Override
    public RefundChannelResult queryRefund(String mchId, String serial, String key, String no) {
        RefundChannelResult r = refunds.get(mchId + ":" + no);
        if (r == null) throw new WxPayException("RESOURCE_NOT_EXISTS", "原退款单尚未受理");
        // Stub acceptance stays processing until a controlled trusted callback/test result confirms it.
        return new RefundChannelResult(r.outRefundNo(), r.refundId(), r.paymentNo(), r.transactionId(), r.mchId(),
                r.refundAmount(), r.totalAmount(), r.currency(), r.channelStatus(), r.successTime(), RefundChannelResult.Source.QUERY);
    }
}
