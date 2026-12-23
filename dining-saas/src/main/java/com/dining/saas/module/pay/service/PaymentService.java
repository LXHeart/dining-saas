package com.dining.saas.module.pay.service;

import com.dining.saas.module.pay.service.PaymentRouting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderPayment;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.OrderPaymentMapper;
import com.dining.saas.module.order.service.OrderPaymentLedger;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayRequestSigner;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 拉起微信支付（接口清单 M16 第 4 步）。
 *
 * <p><b>路径 A 的核心：用「商户自己的商户号」收款。</b>
 * 平台只是代为组装请求，钱从顾客直接清算进商户的商户号 ——
 * 平台既不归集也不清分，所以不构成二清。
 *
 * <p>三条容易错的：
 * <ol>
 *   <li><b>{@code notify_url} 必须带该商户的随机 token</b> —— 回调进来时靠它认商户（8.4.3）；</li>
 *   <li><b>{@code out_trade_no} 用支付单号不用订单号</b> —— 同一订单可能重付，
 *       用订单号会让第二次支付因"商户订单号重复"而失败；</li>
 *   <li><b>{@code paySign} 的字段名是驼峰 {@code appId}</b>，与下单报文的 {@code appid} 不同。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    /** 组合支付的储值冻结窗口（方案 5.3.3） */
    private static final int EXPIRE_MINUTES = 15;

    private final com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    private final com.dining.saas.module.entitlement.service.PaymentAdmissionAudit admissionAudit;
    private final java.time.Clock clock;
    private final OrderMapper orderMapper;
    private final OrderPaymentMapper orderPaymentMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final MemberMapper memberMapper;
    private final com.dining.saas.module.mini.service.CustomerIdentityService customerIdentityService;
    private final MerchantPayConfigService payConfigService;
    private final WxPayGateway wxPayGateway;
    private final SecretCipher secretCipher;
    private final IdGenerator idGenerator;
    private final org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @org.springframework.beans.factory.annotation.Value("${dining.pay.public-base-url:}")
    private String publicBaseUrl;

    /** 小程序调起 {@code wx.requestPayment} 所需的全部参数 */
    public record PrepayResult(String paymentNo,
                               String appId,
                               String timeStamp,
                               String nonceStr,
                               /** {@code prepay_id=xxx} */
                               String pkg,
                               String signType,
                               String paySign,
                               LocalDateTime expireAt) {
    }

    /**
     * 拉起支付。
     *
     * <p>幂等：同一笔 {@code payment_order} 未支付时重复调用会复用同一个 {@code payment_no}，
     * 微信侧也认同一个商户订单号，不会重复扣款。
     */
    public PrepayResult prepay(String orderNo) {
        return prepay(orderNo, null);
    }

    public PrepayResult prepay(String orderNo, String openid) {
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Payment preparation cannot inherit a transaction across the gateway");
        if (orderNo == null || orderNo.isBlank()) throw new BizException(ResultCode.PARAM_ERROR, "缺少订单号");
        PrepayIntent intent = shortTransaction().execute(tx -> {
            var permit=admission.begin();
            Order order = orderMapper.lockByOrderNo(orderNo);
            requireOwnedPendingOrder(order);
            permit.require(order.getShopId(),"ORDER_PREPAY");
            requirePaymentLedger(order);
            if (order.getWxpayAmount() == null || order.getWxpayAmount() <= 0) {
                throw new BizException(ResultCode.ORDER_STATUS_INVALID, "该订单无需微信支付");
            }
            var customer = UserContext.get().getTokenType()==com.dining.saas.security.TokenType.CUSTOMER
                    ? customerIdentityService.current() : null;
            String payer = customer==null ? resolveOpenid(order.getMemberId()) : customer.getOpenid();
            if (openid != null && !openid.equals(payer)) throw new BizException(ResultCode.FORBIDDEN, "付款人身份不符");
            PaymentOrder existing = paymentOrderMapper.findByOrderNo(orderNo);
            MerchantPayConfig cfg = existing==null ? payConfigService.requirePayable() : payConfigService.forOriginalPayment(existing);
            if (customer!=null && !customer.getAppid().equals(cfg.getAppid()))
                throw new BizException(ResultCode.PAY_CONFIG_INVALID,"支付配置与当前小程序不一致");
            PaymentOrder po = paymentOrderMapper.findByOrderNo(orderNo);
            if(po!=null)po=paymentOrderMapper.lockByPaymentNo(po.getPaymentNo());
            if (po == null) {
                po = new PaymentOrder(); po.setId(idGenerator.nextId()); po.setMerchantId(order.getMerchantId());
                po.setOrderNo(orderNo); po.setPaymentNo(newPaymentNo()); po.setMchId(cfg.getMchId());
                po.setAppid(cfg.getAppid()); po.setAmount(order.getWxpayAmount()); po.setStatus(0); po.setPayType(1);
                po.setExpireAt(businessNow().plusMinutes(EXPIRE_MINUTES));
                PaymentRouting.snapshot(po,cfg);
                paymentOrderMapper.insert(po);
            } else {
                if (!Integer.valueOf(0).equals(po.getStatus())) {
                    throw new BizException(ResultCode.ORDER_STATUS_INVALID, "原支付意图已支付或关闭，不能重新拉起");
                }
                if (!java.util.Objects.equals(po.getAmount(), order.getWxpayAmount())
                        || !java.util.Objects.equals(po.getMchId(), cfg.getMchId())
                        || !java.util.Objects.equals(po.getAppid(), cfg.getAppid())) {
                    throw new BizException(ResultCode.ORDER_STATUS_INVALID, "原支付意图与当前订单或配置不符，请核对");
                }
                // A committed intent is immutable. Do not revive/extend an expired intent without a trusted close.
                if (po.getExpireAt() == null || !po.getExpireAt().isAfter(businessNow())) {
                    throw new BizException(ResultCode.ORDER_STATUS_INVALID, "原支付意图已过期，结果待核对");
                }
            }
            admissionAudit.record(permit,po,order.getShopId(),"ORDER_PREPAY");
            return new PrepayIntent(orderNo, po, cfg, payer);
        });
        // Intent committed before the remote call. Failures retain status=0 and block cash settlement.
        PaymentOrder po = intent.payment(); MerchantPayConfig cfg = intent.config();
        String prepayId;
        try {
            prepayId = PaymentRouting.prepay(wxPayGateway, cfg,
                    secretCipher.decryptToString(cfg.getPrivateKeyEnc()),
                    new WxPayGateway.JsapiOrder(po.getAppid(), "点餐支付-" + orderNo, po.getPaymentNo(),
                            notifyUrl(cfg.getNotifyToken()), po.getAmount(), intent.payer(), po.getExpireAt()));
        } catch (WxPayGateway.WxPayException e) {
            log.warn("prepay outcome requires original intent verification: orderNo={}, paymentNo={}, code={}", orderNo, po.getPaymentNo(), e.getCode());
            throw new BizException(ResultCode.PAY_CONFIG_INVALID, "拉起支付未完成，请按原支付单重试或核对");
        }
        return shortTransaction().execute(tx -> {
            var permit=admission.begin();
            Order latestOrder = orderMapper.lockByOrderNo(orderNo);
            requireOwnedPendingOrder(latestOrder);
            requirePaymentLedger(latestOrder);
            PaymentOrder latest = paymentOrderMapper.lockByPaymentNo(po.getPaymentNo());
            if (latest == null || !Integer.valueOf(0).equals(latest.getStatus())
                    || !java.util.Objects.equals(latest.getAmount(), latestOrder.getWxpayAmount())
                    || latest.getExpireAt() == null || !latest.getExpireAt().isAfter(businessNow())) {
                throw new BizException(ResultCode.ORDER_STATUS_INVALID, "订单或原支付意图已变化，请查询支付状态");
            }
            permit.require(latestOrder.getShopId(),"ORDER_PREPAY");
            MerchantPayConfig current=payConfigService.forOriginalPayment(latest);
            PaymentRouting.requireMatch(latest,current);
            if(!java.util.Objects.equals(latest.getAppid(),current.getAppid())
                    || !java.util.Objects.equals(latest.getMchId(),current.getMchId())
                    || (UserContext.get().getTokenType()==com.dining.saas.security.TokenType.CUSTOMER
                    && !java.util.Objects.equals(UserContext.get().getAppid(),current.getAppid())))
                throw new BizException(ResultCode.PAY_CONFIG_INVALID,"原支付主体配置待核对");
            if(prepayId==null || prepayId.isBlank())throw new BizException(ResultCode.PAY_CONFIG_INVALID,"原支付准备结果未知，请查询原单");
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization(){
                        public void beforeCommit(boolean readOnly){
                            permit.recheck();
                            if(!latest.getExpireAt().isAfter(businessNow()))throw new BizException(ResultCode.ORDER_STATUS_INVALID,"原支付意图已过期，请查询原单");
                        }
                    });
            String stamp=String.valueOf(clock.millis()/1000), nonce=WxPayRequestSigner.randomNonce();
            String sign=WxPayRequestSigner.signPrepay(latest.getAppid(), stamp, nonce, prepayId,
                    secretCipher.decryptToString(current.getPrivateKeyEnc()));
            return new PrepayResult(latest.getPaymentNo(),latest.getAppid(),stamp,nonce,"prepay_id="+prepayId,"RSA",sign,latest.getExpireAt());
        });
    }

    private record PrepayIntent(String orderNo, PaymentOrder payment, MerchantPayConfig config, String payer) {}

    private void requirePaymentLedger(Order order) {
        OrderPaymentLedger.requireConserved(order, orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, order.getId())));
    }

    private org.springframework.transaction.support.TransactionTemplate shortTransaction() {
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionTemplate.getTransactionManager());
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }

    private void requireOwnedPendingOrder(Order order) {
        var user=UserContext.get();
        if (order==null) throw new BizException(ResultCode.FORBIDDEN,"订单不存在或不可见");
        if (user==null || (user.getTokenType()!=com.dining.saas.security.TokenType.MEMBER
                    && user.getTokenType()!=com.dining.saas.security.TokenType.CUSTOMER)
                || !com.dining.saas.module.mini.service.CustomerOrderAccess.owns(order,UserContext.optionalMemberId())
                || !java.util.Objects.equals(order.getMerchantId(),user.getMerchantId())) {
            throw new BizException(ResultCode.FORBIDDEN,"仅订单本人可拉起支付");
        }
        if (!Integer.valueOf(0).equals(order.getStatus()) || order.getCreatedBy()!=null) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,"订单不是可支付的顾客订单");
        }
    }

    /**
     * 储值充值拉起支付（接口清单 M25）。
     *
     * <p>与订单支付共用 {@code payment_order} 与回调链路，靠单号区分业务：
     * 充值单号 {@code RC} 前缀（{@code stored_recharge_order.recharge_no}），
     * 回调按它分发到储值入账而不是订单销账。
     *
     * <p>金额只认充值单快照里的本金 —— 赠送金到账但不参与支付金额；
     * 档位后续被商户改价不影响已创建的充值单。
     */
    public PrepayResult prepayRecharge(com.dining.saas.module.stored.entity.StoredRechargeOrder recharge,String openid) {
        throw new BizException(3013,"旧充值方式已停用，请按原充值单核对；新充值使用v2原请求恢复");
    }

    /* ==================== helpers ==================== */

    /**
     * 优先用登录态带的 openid，其次查会员表。
     * 没有 openid 就没法 JSAPI 下单 —— JSAPI 支付必须要付款人的 openid。
     */
    private LocalDateTime businessNow(){return LocalDateTime.ofInstant(clock.instant(),java.time.ZoneId.of("Asia/Shanghai"));}

    private String resolveOpenid(Long memberId) {
        if (memberId == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少付款人 openid");
        }
        Member m = memberMapper.selectById(memberId);
        if (m == null || m.getOpenid() == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "会员 openid 不存在");
        }
        return m.getOpenid();
    }

    /** 与 {@link MerchantPayConfigService} 里的拼接保持一致：{@code /pay/notify/{token}} */
    private String notifyUrl(String token) {
        return (publicBaseUrl == null ? "" : publicBaseUrl) + "/pay/notify/" + token;
    }

    private String orderDesc(Order order) {
        return "点餐支付-" + order.getOrderNo();
    }

    private String newPaymentNo() {
        return "P" + System.currentTimeMillis()
                + String.format("%04d", (int) (Math.random() * 10000));
    }
}
