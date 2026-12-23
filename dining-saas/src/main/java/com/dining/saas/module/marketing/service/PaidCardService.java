package com.dining.saas.module.marketing.service;

import com.dining.saas.module.pay.service.PaymentRouting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.module.marketing.entity.MemberPaidCard;
import com.dining.saas.module.marketing.entity.PaidCardOrder;
import com.dining.saas.module.marketing.entity.PaidCardProduct;
import com.dining.saas.module.marketing.dto.PaidCardProductWriteRequest;
import com.dining.saas.security.MerchantConfigurationAccess;
import com.dining.saas.module.marketing.mapper.CouponTemplateMapper;
import com.dining.saas.module.marketing.mapper.MemberPaidCardMapper;
import com.dining.saas.module.marketing.mapper.PaidCardOrderMapper;
import com.dining.saas.module.marketing.mapper.PaidCardProductMapper;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayRequestSigner;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 付费会员卡（接口清单 M34–M36 / P07–P09）。
 *
 * <p>购卡是资金操作，支付链路与订单支付（{@code PaymentService#prepay}）同款：
 * <b>用商户自己的商户号收款</b>、{@code notify_url} 带该商户的随机 token、
 * {@code out_trade_no} 用支付单号。没有直接复用 {@code prepay(orderNo)} 是因为它
 * 强依赖 {@code order} 表（点餐订单），购卡单在 {@code paid_card_order} 表。
 *
 * <p><b>开卡时机 = 支付成功回调之后</b>（与"发积分在支付成功之后"同一条纪律）：
 * 回调把 {@code payment_order} 置已支付后，由 {@link #confirmPaid} 把购卡单置已支付并
 * 生成 {@code member_paid_card}（权益快照 {@code benefits_remain_json} 拷贝自产品）。
 *
 * <p>权益的<b>使用</b>（折扣、每月发券）在结算引擎裁决，本批结算引擎仍按付费卡抵 0 处理
 * （{@code OrderService#calc}），接入点留给后续。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaidCardService {

    /** 支付窗口，与订单支付的 15 分钟冻结窗口一致 */
    private static final int EXPIRE_MINUTES = 15;

    /**
     * 购卡单号前缀。支付回调按业务单号前缀分发（对齐储值 RC 前缀的模式，
     * {@code WxpayNotifyService}）：PC 开头的单子支付成功后走本服务开卡，
     * 而不是被当成点餐订单去 {@code OrderService#confirmPaid} 查一个不存在的 order。
     */
    public static final String ORDER_NO_PREFIX = "PC";

    private final PaidCardProductMapper productMapper;
    private final PaidCardOrderMapper orderMapper;
    private final MemberPaidCardMapper cardMapper;
    private final CouponTemplateMapper templateMapper;
    private final MemberMapper memberMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final MerchantPayConfigService payConfigService;
    private final WxPayGateway wxPayGateway;
    private final SecretCipher secretCipher;
    private final IdGenerator idGenerator;
    private final ObjectMapper objectMapper;

    @Value("${dining.pay.public-base-url:}")
    private String publicBaseUrl;

    /* ==================== VO ==================== */

    /** M34 产品（benefits 为解析后的 JSON 对象，键名沿用 DDL 注释） */
    public record ProductView(Long id,
                              String name,
                              Long priceAmount,
                              Integer validDays,
                              JsonNode benefits) {
    }

    /** M35 购卡结果：购卡单 + 小程序 wx.requestPayment 所需参数 */
    public record BuyResult(String orderNo,
                            Long productId,
                            Long payAmount,
                            String paymentNo,
                            String appId,
                            String timeStamp,
                            String nonceStr,
                            /** prepay_id=xxx */
                            String pkg,
                            String signType,
                            String paySign,
                            LocalDateTime expireAt) {
    }

    /** M36 我持有的卡 */
    public record CardView(String cardNo,
                           Long productId,
                           String productName,
                           LocalDateTime startAt,
                           LocalDateTime endAt,
                           Integer status,
                           Integer usedCount,
                           JsonNode benefitsRemain,
                           LocalDateTime createdAt) {
    }

    /* ==================== C 端：M34 产品列表 ==================== */

    public List<ProductView> products() {
        return List.of();
    }

    /** 先于购卡幂等缓存执行；只有权益消费完成并重新批准契约后才可开放。 */
    public void requireSaleOpen() {
        throw new BizException(ResultCode.ORDER_STATUS_INVALID, "付费卡暂未开放购买");
    }

    /* ==================== C 端：M35 购买 ==================== */

    /**
     * 购买已暂停；历史持卡与支付回调由独立查询/确认入口处理。
     */
    // 停售期间不进入幂等回放，服务代理的直接调用也不能取到历史成功支付参数。
    @Transactional(rollbackFor = Exception.class)
    public BuyResult buy(Long memberId, Long productId) {
        requireSaleOpen();
        // 惰性关闭超时未付的旧购卡单 —— 不开卡，也不让待支付单无限堆积
        orderMapper.closeExpiredPending(memberId);

        PaidCardProduct p = productMapper.selectById(productId);
        if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
            throw new BizException(ResultCode.PARAM_ERROR, "付费卡产品不存在或已下架");
        }
        if (p.getPriceAmount() == null || p.getPriceAmount() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "付费卡产品售价无效，请联系商户");
        }
        // ★ 配置没验证通过不允许收款 —— 否则"能下单但收不到款"
        MerchantPayConfig cfg = payConfigService.requirePayable();
        Member m = memberMapper.selectById(memberId);
        if (m == null || m.getOpenid() == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "会员 openid 不存在，无法拉起支付");
        }

        // 1) 购卡单
        PaidCardOrder o = new PaidCardOrder();
        o.setId(idGenerator.nextId());
        o.setMemberId(memberId);
        o.setProductId(productId);
        o.setOrderNo(newOrderNo());
        o.setPayAmount(p.getPriceAmount());
        o.setStatus(0);
        orderMapper.insert(o);

        // 2) 支付单（out_trade_no 用 payment_no，与订单支付同一套幂等语义）
        LocalDateTime expireAt = LocalDateTime.now().plusMinutes(EXPIRE_MINUTES);
        PaymentOrder po = new PaymentOrder();
        po.setId(idGenerator.nextId());
        po.setOrderNo(o.getOrderNo());
        po.setPaymentNo(newPaymentNo());
        po.setMchId(cfg.getMchId());
        po.setAppid(cfg.getAppid());
        po.setAmount(o.getPayAmount());
        po.setStatus(0);
        po.setPayType(1);
        po.setExpireAt(expireAt);
        PaymentRouting.snapshot(po,cfg);
                paymentOrderMapper.insert(po);

        // 3) 拉起微信支付（stub 网关在测试下可用，不发真实请求）
        String prepayId;
        try {
            prepayId = PaymentRouting.prepay(wxPayGateway, cfg,
                    secretCipher.decryptToString(cfg.getPrivateKeyEnc()),
                    new WxPayGateway.JsapiOrder(cfg.getAppid(),
                            "付费卡-" + p.getName(), po.getPaymentNo(),
                            notifyUrl(cfg.getNotifyToken()), o.getPayAmount(), m.getOpenid(), expireAt));
        } catch (WxPayGateway.WxPayException e) {
            log.error("paidcard prepay failed: orderNo={}, code={}, msg={}",
                    o.getOrderNo(), e.getCode(), e.getMessage());
            throw new BizException(ResultCode.PAY_CONFIG_INVALID,
                    "拉起支付失败（" + e.getCode() + "）：" + e.getMessage());
        }

        String timeStamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonceStr = WxPayRequestSigner.randomNonce();
        String pkg = "prepay_id=" + prepayId;
        String paySign = WxPayRequestSigner.signPrepay(cfg.getAppid(), timeStamp, nonceStr,
                prepayId, secretCipher.decryptToString(cfg.getPrivateKeyEnc()));

        log.info("paidcard order created: orderNo={}, product={}, payAmount={}, memberId={}",
                o.getOrderNo(), p.getName(), o.getPayAmount(), memberId);
        return new BuyResult(o.getOrderNo(), productId, o.getPayAmount(), po.getPaymentNo(),
                cfg.getAppid(), timeStamp, nonceStr, pkg, "RSA", paySign, expireAt);
    }

    /* ==================== C 端：M36 我持有的卡 ==================== */

    public List<CardView> mine(Long memberId) {
        // 惰性过期：过了 end_at 的有效卡置 status=0
        cardMapper.expireOutdated(memberId);

        List<MemberPaidCard> cards = cardMapper.selectList(
                new LambdaQueryWrapper<MemberPaidCard>()
                        .eq(MemberPaidCard::getMemberId, memberId)
                        .orderByDesc(MemberPaidCard::getId));
        // 有效卡在前，按 endAt 升序（最快到期的排最前，提醒用户优先用）
        LocalDateTime now = LocalDateTime.now();
        cards.sort(Comparator
                .comparing((MemberPaidCard c) -> isActive(c, now) ? 0 : 1)
                .thenComparing(MemberPaidCard::getEndAt, Comparator.nullsLast(Comparator.naturalOrder())));

        Map<Long, PaidCardProduct> products = new HashMap<>();
        if (!cards.isEmpty()) {
            List<Long> ids = cards.stream().map(MemberPaidCard::getProductId).distinct().toList();
            for (PaidCardProduct p : productMapper.selectBatchIds(ids)) {
                products.put(p.getId(), p);
            }
        }
        List<CardView> views = new ArrayList<>(cards.size());
        for (MemberPaidCard c : cards) {
            PaidCardProduct p = products.get(c.getProductId());
            views.add(new CardView(c.getCardNo(), c.getProductId(),
                    p == null ? null : p.getName(),
                    c.getStartAt(), c.getEndAt(), c.getStatus(), c.getUsedCount(),
                    parseBenefits(c.getBenefitsRemainJson()), c.getCreatedAt()));
        }
        return views;
    }

    /* ==================== 支付成功：开卡 ==================== */

    /**
     * 支付成功回调后开卡（幂等）。
     *
     * <p>购卡单 0→1 的条件更新是幂等闸门：回调重推时第二个事务改不动，直接返回。
     * 开卡 = 生成 {@code member_paid_card}：start_at 取当前时刻、end_at = start_at + valid_days、
     * {@code benefits_remain_json} 拷贝产品当前权益作为<b>快照</b>（之后改产品不影响这张卡）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmPaid(String orderNo) {
        PaidCardOrder o = orderMapper.findByOrderNo(orderNo);
        if (o == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "购卡订单不存在");
        }
        if (orderMapper.markPaid(orderNo) == 0) {
            log.warn("paidcard confirmPaid ignored, orderNo={}, status={}", orderNo, o.getStatus());
            return;
        }
        PaidCardProduct p = productMapper.selectById(o.getProductId());
        if (p == null) {
            // 钱已收、产品却没了：不能静默吞，必须留下 ERROR 供人工补卡
            log.error("★ paid card product missing after paid: orderNo={}, productId={}",
                    orderNo, o.getProductId());
            throw new BizException(ResultCode.BIZ_ERROR, "付费卡产品不存在，无法开卡，需人工处理");
        }
        int days = p.getValidDays() == null || p.getValidDays() <= 0 ? 30 : p.getValidDays();
        LocalDateTime start = LocalDateTime.now();

        MemberPaidCard card = new MemberPaidCard();
        card.setId(idGenerator.nextId());
        card.setMemberId(o.getMemberId());
        card.setProductId(p.getId());
        card.setCardNo(newCardNo());
        card.setStartAt(start);
        card.setEndAt(start.plusDays(days));
        card.setStatus(1);
        card.setUsedCount(0);
        card.setBenefitsRemainJson(p.getBenefitsJson());
        cardMapper.insert(card);

        log.info("paid card issued: orderNo={}, cardNo={}, memberId={}, endAt={}",
                orderNo, card.getCardNo(), o.getMemberId(), card.getEndAt());
    }

    /* ==================== 商户端：P07–P09 产品 ==================== */

    public PageResult<PaidCardProduct> productList(Integer status, long page, long pageSize) {
        Page<PaidCardProduct> p = new Page<>(Math.max(page, 1), Math.min(Math.max(pageSize, 1), 100));
        var res = productMapper.selectPage(p, new LambdaQueryWrapper<PaidCardProduct>()
                .eq(status != null, PaidCardProduct::getStatus, status)
                .orderByDesc(PaidCardProduct::getId));
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), res.getRecords());
    }

    /** P08 建产品 */
    @Transactional(rollbackFor = Exception.class)
    public Long createProduct(PaidCardProduct request) {
        Long merchantId = MerchantConfigurationAccess.requireWrite(request);
        PaidCardProduct p = PaidCardProductWriteRequest.copyBusinessFields(request);
        requireDraftStatus(p.getStatus());
        if (p.getName() == null || p.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "产品名称必填");
        }
        if (p.getPriceAmount() == null || p.getPriceAmount() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "售价必须大于 0（单位分）");
        }
        if (p.getValidDays() != null && p.getValidDays() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "有效天数必须大于 0");
        }
        validateBenefits(p.getBenefitsJson());

        p.setId(idGenerator.nextId());
        p.setMerchantId(merchantId);
        p.setValidDays(p.getValidDays() == null ? 30 : p.getValidDays());
        p.setStatus(0);
        productMapper.insert(p);
        log.info("paidcard product created: id={}, name={}, price={}",
                p.getId(), p.getName(), p.getPriceAmount());
        return p.getId();
    }

    /**
     * P09 编辑产品。<b>只影响之后购买的卡</b>：已售卡的权益是购买时的快照
     * （{@code benefits_remain_json}），改这里不会动会员手里的卡。
     */
    @Transactional(rollbackFor = Exception.class)
    public void updateProduct(Long id, PaidCardProduct req) {
        Long merchantId = MerchantConfigurationAccess.requireWrite(req);
        requireDraftStatus(req.getStatus());
        PaidCardProduct exist = productMapper.selectById(id);
        if (exist == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "付费卡产品不存在");
        }
        MerchantConfigurationAccess.requireOwned(exist, merchantId);
        String benefits = req.getBenefitsJson() != null ? req.getBenefitsJson() : exist.getBenefitsJson();
        validateBenefits(benefits);
        if (req.getPriceAmount() != null && req.getPriceAmount() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "售价必须大于 0（单位分）");
        }
        if (req.getValidDays() != null && req.getValidDays() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "有效天数必须大于 0");
        }

        PaidCardProduct up = new PaidCardProduct();
        up.setId(id);
        up.setName(req.getName());
        up.setPriceAmount(req.getPriceAmount());
        up.setValidDays(req.getValidDays());
        up.setBenefitsJson(req.getBenefitsJson());
        up.setStatus(req.getStatus());
        productMapper.updateById(up);
        log.info("paidcard product updated: id={}", id);
    }

    /* ==================== helpers ==================== */

    private void requireDraftStatus(Integer status) {
        if (Integer.valueOf(1).equals(status)) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "付费卡暂未开放上架");
        }
        if (status != null && status != 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "付费卡状态只能为未上架");
        }
    }

    /**
     * 权益结构校验：{discount_percent?, monthly_coupons?:[{template_id,qty}]}，
     * 至少一项；引用的券模板必须存在且启用 —— 配错模板等于卖出一张空卡。
     */
    private void validateBenefits(String benefitsJson) {
        if (benefitsJson == null || benefitsJson.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "权益配置必填");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(benefitsJson);
        } catch (Exception e) {
            throw new BizException(ResultCode.PARAM_ERROR, "权益配置不是合法的 JSON");
        }
        if (!root.isObject()) {
            throw new BizException(ResultCode.PARAM_ERROR, "权益配置必须是 JSON 对象");
        }

        boolean hasAny = false;
        JsonNode dp = root.get("discount_percent");
        if (dp != null && !dp.isNull()) {
            int v = dp.asInt(0);
            if (v < 1 || v > 99) {
                throw new BizException(ResultCode.PARAM_ERROR, "discount_percent 必须是 1–99（95 = 95 折）");
            }
            hasAny = true;
        }
        JsonNode coupons = root.get("monthly_coupons");
        if (coupons != null && !coupons.isNull()) {
            if (!coupons.isArray() || coupons.isEmpty()) {
                throw new BizException(ResultCode.PARAM_ERROR, "monthly_coupons 必须是非空数组");
            }
            for (JsonNode c : coupons) {
                long templateId = c.path("template_id").asLong(0);
                int qty = c.path("qty").asInt(0);
                if (templateId <= 0 || qty <= 0) {
                    throw new BizException(ResultCode.PARAM_ERROR,
                            "monthly_coupons 每项必须含 template_id 与 qty（均大于 0）");
                }
                // 引用的券模板必须真实存在且启用（拦截器保证只查到本商户的）
                Long cnt = templateMapper.selectCount(new LambdaQueryWrapper<CouponTemplate>()
                        .eq(CouponTemplate::getId, templateId)
                        .eq(CouponTemplate::getStatus, 1));
                if (cnt == null || cnt == 0) {
                    throw new BizException(ResultCode.PARAM_ERROR,
                            "权益引用的券模板不存在或已停用：" + templateId);
                }
            }
            hasAny = true;
        }
        if (!hasAny) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "权益至少要配 discount_percent 或 monthly_coupons 之一");
        }
    }

    private JsonNode parseBenefits(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("benefits json invalid: {}", json);
            return null;
        }
    }

    private boolean isActive(MemberPaidCard c, LocalDateTime now) {
        return Integer.valueOf(1).equals(c.getStatus())
                && c.getEndAt() != null && c.getEndAt().isAfter(now);
    }

    /** 与 {@code MerchantPayConfigService} 保持一致：/pay/notify/{token} */
    private String notifyUrl(String token) {
        return (publicBaseUrl == null ? "" : publicBaseUrl) + "/pay/notify/" + token;
    }

    private String newOrderNo() {
        return ORDER_NO_PREFIX + System.currentTimeMillis()
                + String.format("%04d", (int) (Math.random() * 10000));
    }

    /** 对齐 {@code PaymentService#newPaymentNo} 的拼接方式 */
    private String newPaymentNo() {
        return "P" + System.currentTimeMillis()
                + String.format("%04d", (int) (Math.random() * 10000));
    }

    /** 卡号：MC + 10 位随机串，(merchant_id, card_no) 唯一索引兜底 */
    private static final String NO_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private String newCardNo() {
        StringBuilder sb = new StringBuilder("MC");
        for (int i = 0; i < 10; i++) {
            sb.append(NO_ALPHABET.charAt(RANDOM.nextInt(NO_ALPHABET.length())));
        }
        return sb.toString();
    }
}
