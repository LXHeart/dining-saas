package com.dining.saas.module.pay.service;

import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.entity.WxpayPlatformCert;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.mapper.WxpayPlatformCertMapper;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 微信支付回调（接口清单 N01）。
 *
 * <p><b>路径 A 下这是全系统安全级别最高的接口</b>：它没有登录态，
 * 任何人只要知道 URL 就能发请求，所以每一步都得自己证明"我是微信、我是这个商户"。
 *
 * <p>处理顺序（顺序不能改）：
 * <pre>
 *   ① 落原始报文（解密失败时这是唯一线索）
 *   ② 按 notify_token 认出商户（破解 8.4.3 的死锁）
 *   ③ 验签       —— 证明"这是微信发的"
 *   ④ 解密       —— 拿到 resource 明文
 *   ⑤ mchid 交叉校验 —— 证明"这是发给这个商户的"（★最容易被漏掉的一步）
 *   ⑥ 金额校验   —— 证明"金额没被篡改"
 *   ⑦ 幂等       —— 微信会重推，不能重复发货
 *   ⑧ 业务处理   —— 按业务单号前缀分发：订单销账（O）/ 储值入账（RC）/ 付费卡开卡（PC）
 * </pre>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WxpayNotifyService {

    private final NotifyGateway gateway;
    private final WxpayPlatformCertMapper certMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final OrderService orderService;
    private final PayConfirmTxService payConfirmTxService;
    private final DiningPaymentNoticeTx diningNotices;
    private final com.dining.saas.module.stored.service.StoredValueService storedValueService;
    private final com.dining.saas.module.marketing.service.PaidCardService paidCardService;
    private final SecretCipher secretCipher;
    private final PaymentCallbackCredentials callbackCredentials;
    private final ObjectMapper objectMapper;

    /** 回调请求头（微信 v3 验签要素） */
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
        // ① 先落日志：这一步失败就等于回调凭空消失
        Long logId;
        try {
            logId = gateway.logReceived(notifyToken, rawBody, 1);
        } catch (Exception e) {
            log.error("notify log insert failed, token={}", notifyToken, e);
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
            // token 不对：要么是配置已删，要么是有人在扫接口 —— 两种都要报警
            log.warn("unknown notify_token, token={}, ip-hint={}", notifyToken, headers.serial());
            gateway.fillResult(logId, null, null, null, 0, NotifyGateway.P_FAIL, "notify_token 不存在");
            return new Ack(404, "FAIL", "notify_token 不存在");
        }

        try {
            // ② 之后的所有操作都必须带租户上下文
            return TenantContext.supplyWithTenant(cfg.getMerchantId(),
                    () -> process(cfg, logId, headers, rawBody));
        } catch (Exception e) {
            log.error("notify process failed, logId={}, merchantId={}", logId, cfg.getMerchantId(), e);
            gateway.failUnbound(logId,cfg.getMerchantId(),truncate(e.getMessage()));
            return Ack.fail("处理失败");
        } finally {
            TenantContext.clear();
        }
    }

    private Ack process(MerchantPayConfig cfg, Long logId, NotifyHeaders h, String rawBody) {
        Long merchantId = cfg.getMerchantId();

        /* ③ 验签 —— 证明这是微信发的 */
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
            log.warn("signature verify failed, merchantId={}", merchantId);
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
            if(cfg.partner())plain=callbackCredentials.canonical(cfg,plain,true);
        } catch (Exception e) {
            log.error("decrypt failed, merchantId={}", merchantId, e);
            gateway.fillResult(logId, merchantId, null, null, 0, NotifyGateway.P_FAIL,
                    "解密失败: " + truncate(e.getMessage()));
            return Ack.fail("解密失败");
        }

        String eventType = root.path("event_type").asText(null);
        String resourceId = root.path("id").asText(null);
        gateway.fillResult(logId, merchantId, eventType, resourceId, 1, NotifyGateway.P_TODO, null);

        /* ⑤ mchid 交叉校验 —— ★ 最容易被漏掉的一步 */
        String mchid = plain.path("mchid").asText();
        if (!cfg.getMchId().equals(mchid)) {
            // 能走到这里说明验签过了（是微信发的），但解密出来的商户号不是我们的
            // 只有一种可能：notify_url 配串了，或某商户填了别人的商户号 —— 必须拦下
            log.error("★ mchid mismatch: merchantId={}, config={}, notify={}",
                    merchantId, cfg.getMchId(), mchid);
            gateway.fillResult(logId, merchantId, eventType, resourceId, 1, NotifyGateway.P_FAIL,
                    "mchid 不匹配: 配置=" + cfg.getMchId() + " 回调=" + mchid);
            return new Ack(403, "FAIL", "mchid 不匹配");
        }

        if (!"TRANSACTION.SUCCESS".equals(eventType)) {
            gateway.fillResult(logId, merchantId, eventType, resourceId, 1,
                    NotifyGateway.P_DUP, "非支付成功事件，忽略");
            return Ack.ok();
        }

        /* ⑥⑦ 金额校验 + 幂等 + ⑧ 业务 */
        String outTradeNo = plain.path("out_trade_no").asText();
        String transactionId = plain.path("transaction_id").asText();
        long total = plain.path("amount").path("total").asLong();

        PaymentOrder po = paymentOrderMapper.findByOrderNo(outTradeNo);
        if (po == null) {
            // 真实微信回调回传的 out_trade_no 是我们下单时传的支付单号
            // （out_trade_no 用支付单号不用订单号，见 PaymentService）——
            // 两个口径都找一遍，兼容订单号与支付单号两种来源
            po = paymentOrderMapper.findByPaymentNo(outTradeNo);
        }
        if (po == null) {
            log.error("payment order not found, merchantId={}, orderNo={}", merchantId, outTradeNo);
            gateway.fillResult(logId, merchantId, eventType, resourceId, 1, NotifyGateway.P_FAIL,
                    "支付单不存在: " + outTradeNo);
            return Ack.ok();   // 返回成功：单子都不存在，让微信一直重推没有意义
        }

        try{PaymentRouting.requireMatch(po,cfg);}catch(RuntimeException invalid){return new Ack(403,"FAIL","原支付通道不匹配");}
        if (transactionId == null || transactionId.isBlank() || total <= 0
                || !java.util.Objects.equals(po.getMerchantId(), merchantId)
                || !java.util.Objects.equals(po.getMchId(), mchid)
                || !java.util.Objects.equals(po.getAppid(), plain.path("appid").asText())) {
            gateway.fillResult(logId,merchantId,eventType,resourceId,1,NotifyGateway.P_FAIL,"原支付意图与回调主体不符");
            return Ack.ok();
        }
        if (po.getAmount() == null || po.getAmount().longValue() != total) {
            // 金额对不上 = 报文被改过，或下单与回调不在同一版本 —— 绝不确认收款
            log.error("★ amount mismatch, orderNo={}, expect={}, notify={}",
                    outTradeNo, po.getAmount(), total);
            gateway.fillResult(logId, merchantId, eventType, resourceId, 1, NotifyGateway.P_FAIL,
                    "金额不符: 应付=" + po.getAmount() + " 回调=" + total);
            return Ack.ok();
        }

        boolean dining=!po.getOrderNo().startsWith(com.dining.saas.module.stored.service.StoredValueService.RECHARGE_NO_PREFIX)
                &&!po.getOrderNo().startsWith(com.dining.saas.module.marketing.service.PaidCardService.ORDER_NO_PREFIX);
        if(dining)diningNotices.bind(po,transactionId,total,logId);
        else gateway.fillTrustedPayment(logId,merchantId,po.getOrderNo(),po.getPaymentNo(),transactionId,total,null);

        // R02：支付单置 1 与业务确认（订单销账 / 储值入账 / 购卡开卡）在同一个事务里。
        // 中间崩溃整体回滚，微信重推即重试 —— 不再存在「钱已收、单未确认」的窗口，
        // 也不存在「置 1 后重推被判重复、业务永远补不上」的卡壳路径。
        // 迟到支付撞已取消订单：确认服务预占补偿退款单，退款重试任务原路退回。
        PayConfirmTxService.Outcome outcome;
        try {
            outcome = dining?diningNotices.confirm(po,transactionId,logId,eventType,resourceId):payConfirmTxService.confirmPaidInTx(po, transactionId, logId);
        } catch (Exception e) {
            log.error("payment confirm failed (will re-drive by wx retry): orderNo={}",
                    outTradeNo, e);
            if(dining)diningNotices.failed(po,transactionId,logId,eventType,resourceId,"业务确认失败: "+truncate(e.getMessage()));
            else gateway.fillResult(logId, merchantId, eventType, resourceId, 1,
                    NotifyGateway.P_FAIL, "业务确认失败: " + truncate(e.getMessage()));
            // 返回非 2xx 让微信重推 —— 重推会重新走完整事务，这是刻意的恢复路径
            return Ack.fail("业务确认失败");
        }
        if(dining)return Ack.ok(); // The result and its business outcome committed under the same order parent lock.
        switch (outcome) {
            case CLOSED_NEED_MANUAL -> {
                gateway.fillTrustedPayment(logId,merchantId,po.getOrderNo(),po.getPaymentNo(),transactionId,total,
                        "LATE_PAYMENT_CONFLICT");
                gateway.fillResult(logId, merchantId, eventType, resourceId, 1,
                        NotifyGateway.P_FAIL,
                        "支付单已被关闭（店员结账），微信侧收款需人工对账: " + outTradeNo);
                return Ack.ok();
            }
            case REFUND_LATE_PAYMENT -> {
                gateway.fillResult(logId, merchantId, eventType, resourceId, 1,
                        NotifyGateway.P_DONE,
                        "订单已取消，迟到支付已生成自动退款单: " + outTradeNo);
                return Ack.ok();
            }
            default -> {
                // CONFIRMED / DUPLICATE 都算处理完成
            }
        }
        if (outcome == PayConfirmTxService.Outcome.DUPLICATE) {
            // 重推：业务已确认过，幂等跳过 —— 标「重复忽略」而不是再次「已处理」
            gateway.fillResult(logId, merchantId, eventType, resourceId, 1,
                    NotifyGateway.P_DUP, "重复通知，已忽略（支付已确认）");
            return Ack.ok();
        }
        gateway.fillResult(logId, merchantId, eventType, resourceId, 1, NotifyGateway.P_DONE, null);
        log.info("payment confirmed: merchantId={}, orderNo={}, tx={}, amount={}",
                merchantId, outTradeNo, transactionId, total);
        return Ack.ok();
    }

    private String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() > 400 ? s.substring(0, 400) : s;
    }
}
