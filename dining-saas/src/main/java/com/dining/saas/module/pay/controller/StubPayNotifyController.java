package com.dining.saas.module.pay.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.MerchantPayConfigMapper;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * stub 网关的支付确认通道（R3，仅 {@code dining.pay.gateway=stub} 时注册）。
 *
 * <p><b>为什么要有它</b>：stub 网关发平台证书时密钥对即生成即弃（私钥不落任何地方），
 * 测试方永远无法伪造合法验签回调 —— 「支付成功」在 HTTP 侧设计性不可达，
 * 支付闭环 E2E 只能绕。本端点补上这条通道：<b>跳过验签/解密</b>（stub 本来就不真收钱），
 * 直接走与真实回调完全相同的原子确认 {@link PayConfirmTxService#confirmPaidInTx}——
 * 支付单置 1、订单销账、会话累计、KDS、积分，一条不少。
 *
 * <p><b>定位租户</b>：真实回调靠 notify_token 白名单表认商户；stub 无 token，
 * 支付单表又带租户行过滤（无上下文查询直接抛错），所以先用 JdbcTemplate
 * 绕过拦截器定位记录拿 merchant_id，再进租户上下文走业务。
 *
 * <p><b>订单无支付单时自动补</b>：等价「已拉起支付并付款成功」两步合一 ——
 * 真实链路里 prepay（M21）才会建 payment_order，E2E 用代客下单的待付单
 * 没有 prepay 环节，mock-notify 直接替它落一张 0 状态支付单再统一确认。
 *
 * <p><b>安全边界</b>：{@code @ConditionalOnProperty(stub)} 保证生产（http 网关）下
 * 本控制器根本不存在；路径在 {@code /pay/**} 免 JWT 范围内，与真实回调同一暴露面，
 * stub 环境本身就是全隔离的测试栈，不构成额外风险。
 */
@Slf4j
@RestController
@RequestMapping("/pay/stub")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "dining.pay.gateway", havingValue = "stub")
public class StubPayNotifyController {

    private final JdbcTemplate jdbc;
    private final PaymentOrderMapper paymentOrderMapper;
    private final MerchantPayConfigMapper payConfigMapper;
    private final PayConfirmTxService payConfirmTxService;
    private final IdGenerator idGenerator;

    /**
     * 模拟「微信支付成功」回调。
     *
     * @param payNo 支付单号或业务单号（订单 O / 充值 RC / 购卡 PC 前缀，与真实回调的 out_trade_no 口径一致）
     */
    @PostMapping("/mock-notify/{payNo}")
    public Result<Map<String, String>> mockNotify(@PathVariable String payNo) {
        // 免租户过滤定位（payment_no 全局唯一；order_no 按 (merchant,order_no) 唯一，跨商户重名取其一足够测试用）
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, merchant_id, payment_no, order_no, status FROM payment_order"
                        + " WHERE payment_no = ? OR order_no = ? LIMIT 1", payNo, payNo);
        final Long merchantId;
        final String orderNo;
        if (rows.isEmpty()) {
            // 没有支付单：仅订单单号可补（等价 prepay+支付成功）；充值/购卡本来就有支付单，缺=号写错
            List<Map<String, Object>> os = jdbc.queryForList(
                    "SELECT id, merchant_id, order_no, wxpay_amount, status FROM `order`"
                            + " WHERE order_no = ? LIMIT 1", payNo);
            if (os.isEmpty()) {
                throw new BizException(ResultCode.BIZ_ERROR, "支付单不存在: " + payNo);
            }
            merchantId = (Long) os.get(0).get("merchant_id");
            orderNo = (String) os.get(0).get("order_no");
        } else {
            merchantId = (Long) rows.get(0).get("merchant_id");
            orderNo = (String) rows.get(0).get("order_no");
        }

        String transactionId = "stubtx" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        PayConfirmTxService.Outcome outcome = TenantContext.supplyWithTenant(merchantId, () -> {
            PaymentOrder po = ensurePaymentOrder(merchantId, orderNo);
            return payConfirmTxService.confirmPaidInTx(po, transactionId);
        });
        log.info("stub mock-notify: payNo={}, orderNo={}, outcome={}", payNo, orderNo, outcome);

        Map<String, String> body = new LinkedHashMap<>();
        body.put("orderNo", orderNo);
        body.put("transactionId", transactionId);
        body.put("outcome", outcome.name());
        return Result.ok(body);
    }

    /** 业务单已建支付单则取回；没有（未 prepay 的订单）则补一张 0 状态支付单 */
    private PaymentOrder ensurePaymentOrder(Long merchantId, String orderNo) {
        PaymentOrder po = paymentOrderMapper.findByOrderNo(orderNo);
        if (po != null) {
            return po;
        }
        Map<String, Object> o = jdbc.queryForMap(
                "SELECT wxpay_amount, status FROM `order` WHERE order_no = ?", orderNo);
        long amount = o.get("wxpay_amount") == null ? 0L : ((Number) o.get("wxpay_amount")).longValue();

        MerchantPayConfig cfg = payConfigMapper.findByMerchant(merchantId);
        PaymentOrder created = new PaymentOrder();
        created.setId(idGenerator.nextId());
        created.setMerchantId(merchantId);
        created.setOrderNo(orderNo);
        created.setPaymentNo("SP" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
        created.setMchId(cfg != null ? cfg.getMchId() : "stub-mch");
        created.setAppid(cfg != null ? cfg.getAppid() : "stub-app");
        created.setAmount(amount);
        created.setStatus(0);
        created.setPayType(1);
        paymentOrderMapper.insert(created);
        log.info("stub mock-notify: prepay skipped, payment order created: orderNo={}, amount={}",
                orderNo, amount);
        return created;
    }
}
