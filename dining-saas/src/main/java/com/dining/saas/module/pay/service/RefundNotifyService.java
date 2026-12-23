package com.dining.saas.module.pay.service;

import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.WxpayPlatformCert;
import com.dining.saas.module.pay.mapper.WxpayPlatformCertMapper;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Refund callbacks: durable receive log, tenant/config route, signature and payload verification,
 * then the common order/segment financial transaction. ABNORMAL retains occupation; only CLOSED
 * terminates an uncompleted refund. Unknown events and contradictory terminal observations fail
 * visibly without reversing successful assets. Transaction exceptions cause a retryable ACK.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundNotifyService {
    @org.springframework.beans.factory.annotation.Autowired private com.dining.saas.module.pay.mapper.PaymentOrderMapper originalPayments;

    private final NotifyGateway gateway;
    private final WxpayPlatformCertMapper certMapper;
    private final SecretCipher secretCipher;
    private final PaymentCallbackCredentials callbackCredentials;
    private final ObjectMapper objectMapper;
    private final RefundNotifyTxService txService;

    /** 与 {@link WxpayNotifyService.NotifyHeaders} 同构，独立声明避免两个回调互相耦合 */
    public record NotifyHeaders(String serial, String signature, String timestamp, String nonce) {
    }

    /** 给微信的应答。非 2xx 会让微信重推 */
    public record Ack(int httpStatus, String code, String message) {
        public static Ack ok() {
            return new Ack(200, "SUCCESS", "成功");
        }

        public static Ack fail(String msg) {
            return new Ack(500, "FAIL", msg);
        }
    }

    public Ack handle(String notifyToken, NotifyHeaders headers, String rawBody) {
        // ① 先落日志（notify_type=2 标记这是退款回调）：这一步失败等于回调凭空消失
        Long logId;
        try {
            logId = gateway.logReceived(notifyToken, rawBody, 2);
        } catch (Exception e) {
            log.error("refund notify log insert failed, token={}", notifyToken, e);
            return Ack.fail("日志落库失败");
        }

        MerchantPayConfig cfg;
        try {
            cfg = gateway.findConfig(notifyToken);
        } catch (Exception e) {
            log.error("find pay config failed, token={}", notifyToken, e);
            return Ack.fail("配置查询失败");
        }
        if (cfg == null) {
            log.warn("unknown notify_token, token={}", notifyToken);
            gateway.fillResult(logId, null, null, null, 0, NotifyGateway.P_FAIL, "notify_token 不存在");
            return new Ack(404, "FAIL", "notify_token 不存在");
        }

        try {
            return TenantContext.supplyWithTenant(cfg.getMerchantId(),
                    () -> process(cfg, logId, headers, rawBody));
        } catch (Exception e) {
            log.error("refund notify process failed, logId={}, merchantId={}",
                    logId, cfg.getMerchantId(), e);
            gateway.fillResult(logId, cfg.getMerchantId(), null, null, 0,
                    NotifyGateway.P_FAIL, truncate(e.getMessage()));
            return Ack.fail("处理失败");
        } finally {
            TenantContext.clear();
        }
    }

    private Ack process(MerchantPayConfig cfg, Long logId, NotifyHeaders h, String rawBody) {
        Long merchantId = cfg.getMerchantId();

        /* ③ 验签 —— 没有登录态的接口，验签是唯一凭证 */
        if (h == null || h.serial() == null || h.signature() == null || h.nonce() == null || h.timestamp() == null)
            return Ack.fail("退款通知缺少签名字段");
        try {
            long signed = Long.parseLong(h.timestamp()), now = java.time.Instant.now().getEpochSecond();
            if (signed < now - 300 || signed > now + 300) return Ack.fail("退款通知签名已过期");
        } catch (NumberFormatException invalid) { return Ack.fail("退款通知时间戳无效"); }
        if(cfg.partner()){
            try{com.dining.saas.module.pay.gateway.PartnerWxPayClient.verify(cfg,h.serial(),h.timestamp(),h.nonce(),h.signature(),rawBody);}
            catch(RuntimeException invalid){return new Ack(401,"FAIL","验签失败");}
        }else{
        WxpayPlatformCert cert = certMapper.findBySerial(h.serial());
        if (cert == null || !callbackCredentials.validAt(cert, h.timestamp())) {
            log.error("platform cert missing, merchantId={}, serial={}", merchantId, h.serial());
            gateway.fillResult(logId, merchantId, null, null, 0, NotifyGateway.P_FAIL,
                    "平台证书未配置或已轮换: " + h.serial());
            return Ack.fail("平台证书未配置");
        }
        if (!WxPayV3Crypto.verifyRsa(WxPayV3Crypto.parsePem(cert.getCertPem()),
                h.signature(), h.timestamp(), h.nonce(), rawBody)) {
            log.warn("refund notify signature verify failed, merchantId={}", merchantId);
            gateway.fillResult(logId, merchantId, null, null, 0, NotifyGateway.P_FAIL, "验签失败");
            return new Ack(401, "FAIL", "验签失败");
        }

        }

        /* ④ 解密 */
        JsonNode root;
        JsonNode plain;
        try {
            root = objectMapper.readTree(rawBody);
            JsonNode resource = root.path("resource");
            plain = objectMapper.readTree(callbackCredentials.decrypt(cfg,
                    resource.path("associated_data").asText(null),
                    resource.path("nonce").asText(),
                    resource.path("ciphertext").asText()));
            if(cfg.partner())plain=callbackCredentials.canonical(cfg,plain,false);
        } catch (Exception e) {
            log.error("refund notify decrypt failed, merchantId={}", merchantId, e);
            gateway.fillResult(logId, merchantId, null, null, 0, NotifyGateway.P_FAIL,
                    "解密失败: " + truncate(e.getMessage()));
            return Ack.fail("解密失败");
        }

        String eventType = root.path("event_type").asText(null);
        String resourceId = root.path("id").asText(null);
        gateway.fillResult(logId, merchantId, eventType, resourceId, 1, NotifyGateway.P_TODO, null);

        /* ⑤ mchid 交叉校验 —— 只认「发给这个商户号」的退款 */
        String mchid = plain.path("mchid").asText();
        if (!cfg.getMchId().equals(mchid)) {
            log.error("★ refund notify mchid mismatch: merchantId={}, config={}, notify={}",
                    merchantId, cfg.getMchId(), mchid);
            gateway.fillResult(logId, merchantId, eventType, resourceId, 1, NotifyGateway.P_FAIL,
                    "mchid 不匹配: 配置=" + cfg.getMchId() + " 回调=" + mchid);
            return new Ack(403, "FAIL", "mchid 不匹配");
        }

        /* Preserve the exact external number. Only a verified segment mapping may split its suffix. */
        String outRefundNo = plain.path("out_refund_no").asText("");
        String refundNo = outRefundNo;
        if (refundNo.isEmpty()) {
            gateway.fillResult(logId, merchantId, eventType, resourceId, 1,
                    NotifyGateway.P_FAIL, "缺少 out_refund_no");
            return Ack.fail("报文缺少退款单号");
        }

        if(originalPayments!=null){
            var original=originalPayments.findByPaymentNo(plain.path("out_trade_no").asText(""));
            try{if(original==null)throw new IllegalArgumentException();PaymentRouting.requireMatch(original,cfg);}
            catch(RuntimeException mismatch){gateway.fillResult(logId,merchantId,eventType,resourceId,1,NotifyGateway.P_FAIL,"原退款支付通道不匹配");return new Ack(403,"FAIL","原退款支付通道不匹配");}
        }

        /* ⑦ 终态状态机（事务） */
        NotifyGateway.ProcessResult r = txService.driveTerminalState(refundNo, plain, eventType);
        gateway.fillResult(logId, merchantId, eventType, resourceId, 1,
                r.processStatus(), r.errorMsg());

        if (NotifyGateway.P_FAIL == r.processStatus()) return Ack.fail("退款结果尚未核验或需核账");
        return Ack.ok();
    }

    private String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() > 400 ? s.substring(0, 400) : s;
    }
}
