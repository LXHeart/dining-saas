package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 拉起微信支付（M16 第 4 步）。
 *
 * <p>验证路径 A 的核心：<b>用商户自己的商户号收款</b>，
 * 以及三条最容易写错的地方：
 * <ol>
 *   <li>{@code notify_url} 必须带该商户的随机 token（stub 网关会校验，写错直接失败）；</li>
 *   <li>{@code out_trade_no} 用支付单号，重复拉起要复用同一个（幂等，不重复扣款）；</li>
 *   <li>支付配置没验证通过就不允许下单/收款。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("拉起微信支付（商户自己的商户号收款）")
class PayPrepayTest {

    private static final String MERCHANT_NO = "T0005";
    private static final long TABLE_ID = 90151L;
    private static final long SESSION_ID = 90152L;
    private static final String MCH_ID = "1900000109";
    private static final String APPID = "wxappid0005";
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";

    private static final long DISH_A = 71051L;
    private static final long MEMBER = 72051L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private MerchantPayConfigService payConfigService;
    @Autowired
    private SecretCipher secretCipher;

    private Long merchantId;
    private Order order;

    @Autowired org.springframework.transaction.PlatformTransactionManager lifecycleTxManager;
    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '预支付测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 70051L, merchantId, "会话夹具门店90151", 1);
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 70051L, "T90151", "qrtk90151");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 70051L, TABLE_ID, "SN90151");
        TenantContext.setTenantId(merchantId);
        FixtureEntitlements.active(jdbc,merchantId);
        FixtureShopOpening.opened(jdbc,lifecycleTxManager,merchantId,70051L,76981L);
        FixtureShopCalendar.set(jdbc,lifecycleTxManager,merchantId,70051L,FixtureShopCalendar.allDay());


        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, 70051L, "牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, status) VALUES (?,?,?,1)",
                MEMBER, merchantId, "o-prepay-test");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", 73051L, merchantId, MEMBER, 3000L, 500L);

        CurrentUser cu = new CurrentUser();
        cu.setUserId(MEMBER);
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.MEMBER);
        cu.setTokenVersion(0);

        // 明确模拟已扫描本测试桌码；不为其他身份或会话隐式授予绑定。
        jdbc.update("INSERT INTO dining_session_participant (id,merchant_id,session_id,principal_type,principal_id) VALUES (?, ?,?,'MEMBER',?)",
                MEMBER, merchantId, SESSION_ID, MEMBER);

        UserContext.set(cu);

        insertPayConfig(1);   // 1 = 已验证

        // 15000 - 3000 会员价 - 3500 储值 = 8500 走微信
        order = orderService.create(new OrderService.CreateRequest(70051L, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true, null));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        FixtureShopCalendar.cleanup(jdbc,merchantId);FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM payment_admission_attempt WHERE merchant_id=?",merchantId);
        UserContext.clear();
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session_participant WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 正常拉起 ==================== */

    @Test
    @DisplayName("拉起支付：用商户自己的商户号，返回小程序可直接用的参数")
    void prepayUsesMerchantOwnMchId() {
        PaymentService.PrepayResult r = paymentService.prepay(order.getOrderNo());

        assertEquals(APPID, r.appId());
        assertNotNull(r.pkg());
        assertTrue(r.pkg().startsWith("prepay_id="));
        assertEquals("RSA", r.signType());
        assertNotNull(r.paySign(), "paySign 必须有，否则小程序报签名错误");
        assertNotNull(r.nonceStr());
        assertNotNull(r.timeStamp());

        PaymentOrder po = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        assertNotNull(po, "必须落一条支付单");
        assertEquals(MCH_ID, po.getMchId(), "★ 必须用商户自己的商户号收款");
        assertEquals(APPID, po.getAppid());
        assertEquals(8500L, po.getAmount().longValue(), "只收微信那一段，储值部分不进微信");
        assertEquals(0, po.getStatus());
        assertEquals(r.paymentNo(), po.getPaymentNo());
    }

    @Test
    @DisplayName("支付单 15 分钟超时 —— 与储值冻结窗口一致")
    void paymentExpiresIn15Minutes() {
        PaymentService.PrepayResult r = paymentService.prepay(order.getOrderNo());

        long minutes = java.time.Duration.between(LocalDateTime.now(), r.expireAt()).toMinutes();
        assertTrue(minutes >= 14 && minutes <= 15, "组合支付冻结 15 分钟，实际=" + minutes);

        PaymentOrder po = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        assertNotNull(po.getExpireAt());
    }

    @Test
    @DisplayName("重复拉起复用同一个支付单号 —— 幂等，不会重复扣款")
    void rePrepayReusesSamePaymentNo() {
        PaymentService.PrepayResult first = paymentService.prepay(order.getOrderNo());
        PaymentService.PrepayResult second = paymentService.prepay(order.getOrderNo());

        assertEquals(first.paymentNo(), second.paymentNo(),
                "payment_no 不变，微信侧才不会认为是新订单");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_order WHERE order_no = ?",
                Integer.class, order.getOrderNo()).intValue());
    }

    /* ==================== 拒绝场景 ==================== */

    @Test
    @DisplayName("支付配置没验证通过，不允许下单 —— 否则能下单但收不到款")
    void unverifiedConfigBlocksOrdering() {
        jdbc.update("UPDATE merchant_pay_config SET status = 0 WHERE merchant_id = ?", merchantId);

        BizException e = assertThrows(BizException.class, () -> orderService.create(
                new OrderService.CreateRequest(70051L, TABLE_ID, SESSION_ID, MEMBER,
                        List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null)));
        assertEquals(3009, e.getCode(), "应返回支付配置不可用");

        assertThrows(BizException.class, () -> paymentService.prepay(order.getOrderNo()));
    }

    @Test
    @DisplayName("没有支付配置的商户，一下单就被拦下")
    void missingConfigBlocksOrdering() {
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);

        assertThrows(BizException.class, () -> orderService.create(
                new OrderService.CreateRequest(70051L, TABLE_ID, SESSION_ID, MEMBER,
                        List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null)));
    }

    @Test
    @DisplayName("全额储值的订单不需要拉起微信支付")
    void fullStoredOrderNeedsNoPrepay() {
        // setUp 那一单已经把储值冻结掉了，这里重置一下才能构造"全额储值"场景
        jdbc.update("UPDATE stored_account SET balance = 50000, gift_balance = 0,"
                + " frozen_principal = 0, frozen_gift = 0 WHERE member_id = ?", MEMBER);

        Order full = orderService.create(new OrderService.CreateRequest(70051L, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, true, null));

        assertEquals(0L, full.getWxpayAmount(), "储值足够时应全额走储值");
        assertThrows(BizException.class, () -> paymentService.prepay(full.getOrderNo()));
    }

    @Test
    @DisplayName("已支付的订单不能重复拉起")
    void paidOrderCannotPrepayAgain() {
        paymentService.prepay(order.getOrderNo());
        orderService.confirmPaid(order.getOrderNo());

        assertThrows(BizException.class, () -> paymentService.prepay(order.getOrderNo()));
    }

    @Test
    @DisplayName("网关失败提示按原意图核对，保留同paymentNo待付意图")
    void prepayFailureCarriesWechatCode() {
        // 换成"未关联 AppID"的商户号，stub 会抛 APPID_MCHID_NOT_MATCH
        jdbc.update("UPDATE merchant_pay_config SET mch_id = '1900000000' WHERE merchant_id = ?",
                merchantId);

        BizException e = assertThrows(BizException.class,
                () -> paymentService.prepay(order.getOrderNo()));
        assertEquals(3009, e.getCode());
        assertTrue(e.getMessage().contains("原支付单") && e.getMessage().contains("核对"), e.getMessage());
        PaymentOrder intent = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        assertNotNull(intent, "外呼失败不得删除已提交意图");
        assertEquals(0, intent.getStatus());
        assertEquals(8500L, intent.getAmount());
        assertEquals("1900000000", intent.getMchId());
        assertEquals(0, jdbc.queryForObject("SELECT status FROM `order` WHERE order_no=? AND merchant_id=?", Integer.class, order.getOrderNo(), merchantId));
        BizException retry = assertThrows(BizException.class, () -> paymentService.prepay(order.getOrderNo()));
        assertEquals(3009, retry.getCode());
        assertEquals(intent.getPaymentNo(), paymentOrderMapper.findByOrderNo(order.getOrderNo()).getPaymentNo());
    }

    /* ==================== helpers ==================== */

    private void insertPayConfig(int status) {
        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,?)",
                79051L, merchantId, APPID, MCH_ID,
                secretCipher.encryptString(API_V3_KEY),
                secretCipher.encryptString(privateKeyPem()),
                "PREPAYSERIAL001", "prepaytoken0001aaaaaaaaaaaaaaaaa", status);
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
}
