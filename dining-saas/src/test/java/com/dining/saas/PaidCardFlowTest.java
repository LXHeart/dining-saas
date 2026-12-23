package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.module.marketing.entity.PaidCardProduct;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.marketing.service.PaidCardService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.WxpayNotifyService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 付费卡全链路（M34–M36 / P08）。
 *
 * <p>验证资金路径的三条纪律：
 * <ol>
 *   <li><b>用商户自己的商户号收款</b>：购卡支付单的 mch_id / appid / 金额都取自商户配置；</li>
 *   <li><b>开卡时机 = 支付成功回调之后</b>：confirmPaid 幂等（重推不重复开卡），
 *       权益快照拷贝自产品当前 benefits；</li>
 *   <li><b>幂等购买</b>：同会员同产品重试返回同一订单，不重复建支付单。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("付费卡停售 + 历史支付回调开卡与权益快照善后")
class PaidCardFlowTest {

    private static final String MERCHANT_NO = "T00D6";
    private static final String MCH_ID = "1900000110";
    private static final String APPID = "wxappid0006";
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    private static final String NOTIFY_TOKEN = "paidcardtoken01aaaaaaaaaaaaaaaa";
    private static final String NOTIFY_SERIAL = "PAIDCARDNOTIFYS01";
    private static final String NONCE = "abcdefghijkl";

    private static final long MEMBER = 72071L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PaidCardService paidCardService;
    @Autowired
    private CouponService couponService;
    @Autowired
    private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private WxpayNotifyService notifyService;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private com.dining.saas.id.IdGenerator idGenerator;

    private Long merchantId;
    /** 回调验签用的「微信平台证书」密钥对：公钥落库、私钥模拟微信侧签名 */
    private KeyPair notifyKeyPair;

    @BeforeEach
    void setUp() throws Exception {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '付费卡测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        TenantContext.setTenantId(merchantId);

        jdbc.update("INSERT INTO member (id, merchant_id, openid, status) VALUES (?,?,?,1)",
                MEMBER, merchantId, "o-paidcard-test");

        CurrentUser cu = new CurrentUser();
        cu.setUserId(MEMBER);
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.MEMBER);
        UserContext.set(cu);

        insertPayConfig(1);   // 1 = 已验证
        insertPlatformCert();
    }

    /** 平台证书（回调验签用）：真实 RSA 公钥，私钥留在手里给测试签名 */
    private void insertPlatformCert() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        notifyKeyPair = gen.generateKeyPair();
        String pubPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(notifyKeyPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
        jdbc.update("INSERT INTO wxpay_platform_cert (id, merchant_id, serial_no, cert_pem,effective_at,expire_at,status)"
                + " VALUES(?,?,?,?,UTC_TIMESTAMP()+INTERVAL 8 HOUR-INTERVAL 1 DAY,UTC_TIMESTAMP()+INTERVAL 8 HOUR+INTERVAL 30 DAY,1)", 78061L, merchantId, NOTIFY_SERIAL, pubPem);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM member_paid_card WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM paid_card_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM paid_card_product WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_instance WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_template WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM wxpay_notify_log WHERE merchant_id = ? OR notify_token = ?",
                merchantId, NOTIFY_TOKEN);
        jdbc.update("DELETE FROM wxpay_platform_cert WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== M34 / P08 产品 ==================== */

    @Test
    @DisplayName("AC-PRE-12/14: 历史产品保留后台查询，小程序停售列表为空")
    void historicalProductsRemainManageableWhileMiniListEmpty() {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        Long offId = createHistoricalProduct(19900L, 90, "{\"discount_percent\":92}");
        jdbc.update("UPDATE paid_card_product SET status=0 WHERE id=?", offId);
        assertTrue(paidCardService.products().isEmpty());
        var list = paidCardService.productList(null, 1, 20).getRecords();
        assertEquals(2, list.size());
        assertTrue(list.stream().anyMatch(p -> p.getId().equals(pid)));
    }

    @Test
    @DisplayName("建产品校验：权益引用的券模板必须存在且启用 —— 否则卖出空卡")
    void createProductValidatesBenefitsTemplate() {
        PaidCardProduct p = product(9900L, 30,
                "{\"monthly_coupons\":[{\"template_id\":999999999,\"qty\":4}]}");
        BizException e = assertThrows(BizException.class, () -> FixtureActors.withAdmin(jdbc, () -> paidCardService.createProduct(p)));
        assertEquals(1000, e.getCode());
        assertTrue(e.getMessage().contains("券模板"), "msg 要指明哪里配错了: " + e.getMessage());
    }

    /* ==================== IF-PRE-05: 新售停售 ==================== */

    @Test
    @DisplayName("AC-PRE-12: 历史上架商品和有效支付配置也不允许新购卡")
    void allNewPurchasesAreRejected() {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        BizException e = assertThrows(BizException.class, () -> paidCardService.buy(MEMBER, pid));
        assertEquals(3007, e.getCode());
        assertEquals("付费卡暂未开放购买", e.getMessage());
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM paid_card_order WHERE merchant_id=?", Long.class, merchantId));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=?", Long.class, merchantId));
    }

    @Test
    @DisplayName("AC-PRE-12: 重复购卡均拒绝，不产生新资金记录")
    void repeatedPurchaseAttemptsRemainRejected() {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        for (int i = 0; i < 2; i++) {
            BizException e = assertThrows(BizException.class, () -> paidCardService.buy(MEMBER, pid));
            assertEquals(3007, e.getCode());
        }
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM paid_card_order WHERE merchant_id=?", Long.class, merchantId));
    }

    @Test
    @DisplayName("AC-PRE-12: 支付配置不影响全局停售口径")
    void unverifiedConfigAlsoReturnsSalesClosure() {
        jdbc.update("UPDATE merchant_pay_config SET status=0 WHERE merchant_id=?", merchantId);
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        assertEquals(3007, assertThrows(BizException.class, () -> paidCardService.buy(MEMBER, pid)).getCode());
    }

    @Test
    @DisplayName("AC-PRE-12: 下架商品也返回停售，不进入原购买分支")
    void offShelfProductCannotBeBought() {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        jdbc.update("UPDATE paid_card_product SET status=0 WHERE id=?", pid);
        assertEquals(3007, assertThrows(BizException.class, () -> paidCardService.buy(MEMBER, pid)).getCode());
    }

    /* ==================== confirmPaid 开卡（M35 支付成功之后） ==================== */

    @Test
    @DisplayName("支付成功开卡：paid_card_order 置已支付，member_paid_card 落权益快照")
    void confirmPaidIssuesCardWithBenefitSnapshot() {
        Long couponId = createCouponTemplate();
        Long pid = createHistoricalProduct(9900L, 30,
                "{\"discount_percent\":95,\"monthly_coupons\":[{\"template_id\":"
                        + couponId + ",\"qty\":4}]}");
        String benefits = jdbc.queryForObject(
                "SELECT benefits_json FROM paid_card_product WHERE id = ?", String.class, pid);
        PaidCardService.BuyResult r = seedHistoricalPendingPurchase(pid);

        paidCardService.confirmPaid(r.orderNo());

        var order = jdbc.queryForMap(
                "SELECT status, paid_at FROM paid_card_order WHERE order_no = ?", r.orderNo());
        assertEquals(1, ((Number) order.get("status")).intValue());
        assertNotNull(order.get("paid_at"));

        var card = jdbc.queryForMap(
                "SELECT card_no, start_at, end_at, status, benefits_remain_json "
                        + "FROM member_paid_card WHERE member_id = ?", MEMBER);
        assertTrue(((String) card.get("card_no")).startsWith("MC"), "卡号 MC 开头（对外）");
        assertEquals(1, ((Number) card.get("status")).intValue());
        assertEquals(benefits, card.get("benefits_remain_json"),
                "开卡时把产品权益拷贝成快照，之后改产品不影响这张卡");
        long days = java.time.Duration.between(
                ((java.time.LocalDateTime) card.get("start_at")),
                ((java.time.LocalDateTime) card.get("end_at"))).toDays();
        assertEquals(30L, days, "月卡 end_at = start_at + valid_days");
    }

    @Test
    @DisplayName("回调重推不重复开卡（幂等）")
    void confirmPaidIsIdempotent() {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        PaidCardService.BuyResult r = seedHistoricalPendingPurchase(pid);

        paidCardService.confirmPaid(r.orderNo());
        paidCardService.confirmPaid(r.orderNo());

        Long cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_paid_card WHERE member_id = ?", Long.class, MEMBER);
        assertEquals(1L, cnt, "重推只能开一张卡");
    }

    @Test
    @DisplayName("★ 支付回调按 PC 前缀分发开卡：购卡单不能掉进订单 confirmPaid")
    void notifyDispatchOpensPaidCard() throws Exception {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        PaidCardService.BuyResult r = seedHistoricalPendingPurchase(pid);
        PaymentOrder po = paymentOrderMapper.findByOrderNo(r.orderNo());

        // 微信回调的 out_trade_no 是我们下单时传的支付单号（对齐订单支付口径）
        String raw = notifyBody(po.getPaymentNo(), 9900L, MCH_ID);
        WxpayNotifyService.Ack ack = notifyService.handle(NOTIFY_TOKEN,
                notifyHeaders(raw), raw);

        assertEquals(200, ack.httpStatus(), "回调应成功: " + ack.message());
        assertEquals("SUCCESS", ack.code());

        // 回调处理完会清租户上下文，查库要显式带租户（与 PayNotifyTest 同款约束）
        TenantContext.setTenantId(merchantId);
        Integer orderStatus = jdbc.queryForObject(
                "SELECT status FROM paid_card_order WHERE order_no = ?", Integer.class, r.orderNo());
        assertEquals(1, orderStatus, "购卡单应被回调置为已支付");
        Long cardCnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_paid_card WHERE member_id = ?", Long.class, MEMBER);
        assertEquals(1L, cardCnt, "回调必须开出会员卡 —— 这正是 PC 分支存在的意义");
    }

    @Test
    @DisplayName("AC-PRE-14: 停售拒绝新购买时，不改写历史待支付资金记录")
    void salesClosureDoesNotMutateHistoricalPendingOrder() {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        var old = seedHistoricalPendingPurchase(pid);
        jdbc.update("UPDATE paid_card_order SET created_at=NOW(3)-INTERVAL 16 MINUTE WHERE order_no=?", old.orderNo());
        assertEquals(3007, assertThrows(BizException.class, () -> paidCardService.buy(MEMBER, pid)).getCode());
        assertEquals(0, jdbc.queryForObject("SELECT status FROM paid_card_order WHERE order_no=?", Integer.class, old.orderNo()));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE order_no=?", Long.class, old.orderNo()));
    }

    /* ==================== M36 我持有的卡 ==================== */

    @Test
    @DisplayName("我的卡：有效卡在前，过期卡惰性置 0，产品名 join 展开")
    void mineSortsActiveFirstAndExpiresLazily() {
        Long pid = createHistoricalProduct(9900L, 30, "{\"discount_percent\":95}");
        PaidCardService.BuyResult r = seedHistoricalPendingPurchase(pid);
        paidCardService.confirmPaid(r.orderNo());
        // 手工造一张已过期的旧卡
        jdbc.update("INSERT INTO member_paid_card (id, merchant_id, member_id, product_id, card_no,"
                        + " start_at, end_at, status, used_count) VALUES (?,?,?,?,?, NOW(3) - INTERVAL 40 DAY,"
                        + " NOW(3) - INTERVAL 10 DAY, 1, 0)",
                78071L, merchantId, MEMBER, pid, "MCOLDCARD001");

        List<PaidCardService.CardView> cards = paidCardService.mine(MEMBER);

        assertEquals(2, cards.size());
        PaidCardService.CardView active = cards.get(0);
        assertEquals("99 元月卡", active.productName());
        assertEquals(1, active.status());
        assertNotNull(active.benefitsRemain());
        assertEquals(95, active.benefitsRemain().path("discount_percent").asInt());
        assertEquals(0, cards.get(1).status(), "过期卡在查询时被置 0 且排在后面");
    }

    /* ==================== helpers ==================== */

    private PaidCardProduct product(long price, int validDays, String benefits) {
        PaidCardProduct p = new PaidCardProduct();
        p.setName("99 元月卡");
        p.setPriceAmount(price);
        p.setValidDays(validDays);
        p.setBenefitsJson(benefits);
        return p;
    }

    /** Historical fixtures intentionally bypass new-sale APIs, per IF-PRE-05 / AC-PRE-14. */
    private Long createHistoricalProduct(long price, int validDays, String benefits) {
        long id = idGenerator.nextId();
        jdbc.update("INSERT INTO paid_card_product (id,merchant_id,name,price_amount,valid_days,benefits_json,status) VALUES (?,?,'99 元月卡',?,?,?,1)",
                id, merchantId, price, validDays, benefits);
        return id;
    }

    private PaidCardService.BuyResult seedHistoricalPendingPurchase(Long productId) {
        long id = idGenerator.nextId();
        String orderNo = "PC" + id;
        String paymentNo = "P" + id;
        long amount = jdbc.queryForObject("SELECT price_amount FROM paid_card_product WHERE id=?", Long.class, productId);
        jdbc.update("INSERT INTO paid_card_order (id,merchant_id,member_id,product_id,order_no,pay_amount,status) VALUES (?,?,?,?,?,?,0)",
                id, merchantId, MEMBER, productId, orderNo, amount);
        jdbc.update("INSERT INTO payment_order (id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,pay_type,expire_at) VALUES (?,?,?,?,?,?,?,0,1,DATE_ADD(NOW(),INTERVAL 15 MINUTE))",
                idGenerator.nextId(), merchantId, orderNo, paymentNo, MCH_ID, APPID, amount);
        return new PaidCardService.BuyResult(orderNo, productId, amount, paymentNo, APPID,
                "1", "historical", "prepay_id=historical", "RSA", "historical-fixture",
                java.time.LocalDateTime.now().plusMinutes(15));
    }

    private Long createCouponTemplate() {
        CouponTemplate t = new CouponTemplate();
        t.setName("全单 85 折券");
        t.setType(1);
        t.setFaceValue(85L);
        t.setMaxDiscount(800L);
        t.setThresholdAmount(0L);
        t.setValidType(2);
        t.setValidDays(30);
        t.setReceiveLimit(100);
        t.setTotalQuantity(1000);
        return FixtureActors.withAdmin(jdbc, () -> couponService.createTemplate(t));
    }

    private void insertPayConfig(int status) {
        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,?)",
                79061L, merchantId, APPID, MCH_ID,
                secretCipher.encryptString(API_V3_KEY),
                secretCipher.encryptString(privateKeyPem()),
                "PAIDCARDSERIAL01", NOTIFY_TOKEN, status);
    }

    private String privateKeyPem() {
        try {
            java.security.KeyPairGenerator gen = java.security.KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return "-----BEGIN PRIVATE KEY-----\n"
                    + java.util.Base64.getMimeEncoder(64, "\n".getBytes())
                    .encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /* ---- 支付回调报文构造（真实 AES-GCM 加密 + 真实 RSA 签名，抄 PayNotifyTest 的模式） ---- */

    private String notifyBody(String outTradeNo, long total, String mchid) throws Exception {
        ObjectNode plain = objectMapper.createObjectNode();
        plain.put("appid", APPID);
        plain.put("mchid", mchid);
        plain.put("out_trade_no", outTradeNo);
        plain.put("transaction_id", "4200000000000099001");
        plain.put("trade_type", "JSAPI");
        plain.put("trade_state", "SUCCESS");
        plain.putObject("amount").put("total", total).put("currency", "CNY");

        String ciphertext = WxPayV3Crypto.encryptAesGcm(
                API_V3_KEY, "transaction", NONCE, objectMapper.writeValueAsString(plain));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "EV-PAIDCARD-0001");
        root.put("create_time", "2026-10-14T12:00:01+08:00");
        root.put("event_type", "TRANSACTION.SUCCESS");
        root.put("resource_type", "encrypt-resource");
        ObjectNode res = root.putObject("resource");
        res.put("algorithm", "AEAD_AES_256_GCM");
        res.put("ciphertext", ciphertext);
        res.put("associated_data", "transaction");
        res.put("nonce", NONCE);
        return objectMapper.writeValueAsString(root);
    }

    /** 用「平台证书对应的私钥」对报文签名，模拟微信侧 */
    private WxpayNotifyService.NotifyHeaders notifyHeaders(String rawBody) throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(notifyKeyPair.getPrivate());
        sig.update((timestamp + "\n" + NONCE + "\n" + rawBody + "\n").getBytes(StandardCharsets.UTF_8));
        return new WxpayNotifyService.NotifyHeaders(NOTIFY_SERIAL,
                Base64.getEncoder().encodeToString(sig.sign()), timestamp, NONCE);
    }
}
