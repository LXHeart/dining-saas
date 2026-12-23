package com.dining.saas;

import com.dining.saas.module.job.OrderTimeoutJob;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T-QT1-BE-01 定向验证（DEV-QT1-20261114-01，D-FIX-03 恢复确认页支付倒计时）：
 * payDeadline 必须与超时取消任务（OrderTimeoutJob → OrderService.payDeadlineOf）
 * <b>同一推导、同一实现</b> —— 有支付单取 payment_order.expire_at（首次 prepay 冻结，
 * 重拉不延期），无支付单退回 created_at+15min；仅 status=0 非空，其余状态 null。
 *
 * <p>断言口径：断言到推导值本身（created_at+15min / expire_at 列值逐字相等），
 * 不是只断言"非空"。夹具沿用 JobFlowTest 商户三件套模式（开业准入门可过）。
 */
@SpringBootTest
@DisplayName("T-QT1-BE-01：payDeadline 与超时任务同一推导")
class OrderPayDeadlineTest {

    private static final String MERCHANT_NO = "TQT1BE1";

    /** 单品 50 元，无会员价（87xxx 段，避开派生 shop 段 86001+） */
    private static final long DISH_ID = 87001L;
    private static final long MEMBER_ID = 87051L;
    private static final long ACCOUNT_ID = 87101L;

    private static final String PRIVATE_KEY_PEM;

    static {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            byte[] pkcs8 = gen.generateKeyPair().getPrivate().getEncoded();
            PRIVATE_KEY_PEM = "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                    .encodeToString(pkcs8)
                    + "\n-----END PRIVATE KEY-----";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private OrderTimeoutJob orderTimeoutJob;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private com.dining.saas.id.IdGenerator idGenerator;
    @Autowired
    private PlatformTransactionManager lifecycleTxManager;

    private Long merchantId;
    private long shopId;
    private long tableId;
    private long sessionId;

    /** 夹具三件套按商户 id 派生（与 JobFlowTest.fixtureShopOf 同式） */
    private static long fixtureShopOf(Long merchantId) {
        return 86001L + (merchantId == null ? 0 : merchantId % 100) * 10;
    }

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) VALUES ('"
                + MERCHANT_NO + "', '倒计时测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        // 租户级合约 + 店铺开业证据 + 全天日历：create/prepay 准入门（EntitlementAdmission）
        // 的合法夹具三件套，模式与 MiniOrderFlowTest 一致（合成合同显式声明，非生产回退）。
        FixtureEntitlements.active(jdbc, merchantId);

        shopId = fixtureShopOf(merchantId);
        tableId = shopId + 1;
        sessionId = shopId + 2;
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", shopId, merchantId, "倒计时测试门店", 1);
        FixtureShopOpening.opened(jdbc, lifecycleTxManager, merchantId, shopId, 87990L);
        FixtureShopCalendar.set(jdbc, lifecycleTxManager, merchantId, shopId, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", tableId, merchantId, shopId, "T1", "qrtl-qt1-" + MERCHANT_NO);
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", sessionId, merchantId, shopId, tableId, "SN-qt1-" + MERCHANT_NO);

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,1,0)", DISH_ID, merchantId, shopId, "招牌牛肉面", 5000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER_ID, merchantId, "o-qt1-" + MERCHANT_NO, "倒计时顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", ACCOUNT_ID, merchantId, MEMBER_ID, 3000L, 500L);
        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, cert_expire_at,"
                        + " notify_token, status) VALUES (?,?,'wechat',?,?,?,?,?,?,?,1)",
                ACCOUNT_ID + 100, merchantId, "wxappid-qt1", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                "QT1SERIAL000001", LocalDateTime.now().plusYears(3),
                "qt1token" + MERCHANT_NO + "aaaaaaaaaaaaaa");
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        FixtureShopCalendar.cleanup(jdbc, merchantId);
        FixtureEntitlements.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_admission_attempt WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        TenantContext.clear();
    }

    /* ==================== M16 create 响应 ==================== */

    @Test
    @DisplayName("M16 create wxpay>0：status=0 且 payDeadline=建单时刻+15min（14~16 分钟窗口）")
    void createPendingOrderCarriesPayDeadline() {
        LocalDateTime before = LocalDateTime.now();
        Order order = createWxpayOrder();
        LocalDateTime after = LocalDateTime.now();

        assertEquals(0, order.getStatus(), "微信支付单出生即待支付");
        assertNotNull(order.getPayDeadline(), "待支付单 create 响应必须带支付截止（createdAt 恒 null，payDeadline 是唯一窗口事实）");
        assertFalse(order.getPayDeadline().isBefore(before.plusMinutes(14)),
                "不得早于建单+14min");
        assertFalse(order.getPayDeadline().isAfter(after.plusMinutes(16)),
                "不得晚于建单+16min");
        assertNull(order.getPaidAt(), "待支付单不应有支付时间");
    }

    @Test
    @DisplayName("0 元单出生即已支付：create 响应 status=1 且 payDeadline=null")
    void zeroYuanOrderHasNullPayDeadline() {
        jdbc.update("UPDATE stored_account SET balance = 50000, gift_balance = 0 WHERE id = ?", ACCOUNT_ID);
        Order order = orderService.create(new OrderService.CreateRequest(
                shopId, tableId, sessionId, MEMBER_ID,
                List.of(new OrderService.Line(DISH_ID, 1)), 0L, true, null));

        assertEquals(1, order.getStatus(), "全额储值 0 元单出生即已支付，不存在待支付窗口");
        assertNull(order.getPayDeadline(), "已支付单不返回支付截止");
        assertNotNull(order.getPaidAt());
    }

    /* ==================== M19 detail 响应 ==================== */

    @Test
    @DisplayName("M19 detail：待支付无支付单 → payDeadline=created_at+15min（推导值本身）")
    void detailPendingWithoutPaymentOrderDerivesFromCreatedAt() {
        String orderNo = "O-QT1-NOPO";
        insertOrder(orderNo, 0, LocalDateTime.now().minusMinutes(5));

        LocalDateTime createdDb = createdAtOf(orderNo);
        OrderService.OrderDetail d = orderService.detail(orderNo, MEMBER_ID);
        assertEquals(0, d.status());
        assertEquals(createdDb.plusMinutes(15), d.payDeadline(),
                "必须逐字等于 created_at+15min（与超时任务无支付单分支同一值）");
    }

    @Test
    @DisplayName("M19 detail：待支付有支付单 → payDeadline=payment_order.expire_at（推导值本身）")
    void detailPendingWithPaymentOrderUsesExpireAt() {
        String orderNo = "O-QT1-PO";
        insertOrder(orderNo, 0, LocalDateTime.now().minusMinutes(10));
        insertPaymentOrder(orderNo, LocalDateTime.now().plusMinutes(10));

        OrderService.OrderDetail d = orderService.detail(orderNo, MEMBER_ID);
        assertEquals(0, d.status());
        assertEquals(expireAtOf(orderNo), d.payDeadline(),
                "必须逐字等于 expire_at 列值（与超时任务有支付单分支同一值）");
    }

    @Test
    @DisplayName("M19 detail：status≠0（1/4）→ payDeadline=null，即便支付单存在也不给")
    void detailNonPendingYieldsNull() {
        String paid = "O-QT1-S1";
        insertOrder(paid, 1, LocalDateTime.now().minusMinutes(1));
        insertPaymentOrder(paid, LocalDateTime.now().plusMinutes(10));
        assertNull(orderService.detail(paid, MEMBER_ID).payDeadline(),
                "已支付单窗口已终结，不返回可被误渲染的时间");

        String cancelled = "O-QT1-S4";
        insertOrder(cancelled, 4, LocalDateTime.now().minusMinutes(30));
        assertNull(orderService.detail(cancelled, MEMBER_ID).payDeadline(),
                "已取消单不返回支付截止");
    }

    @Test
    @DisplayName("重拉支付不延期：窗口锚定首次 prepay，detail.payDeadline 恒等于首次 expire_at")
    void rePrepayDoesNotExtendDeadline() {
        Order order = createWxpayOrder();
        assertEquals(0, order.getStatus());

        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        LocalDateTime expireAfterFirst = expireAtOf(order.getOrderNo());

        // 窗口内重拉：复用同一支付意图，expire_at 不重置
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        LocalDateTime expireAfterSecond = expireAtOf(order.getOrderNo());
        assertEquals(expireAfterFirst, expireAfterSecond, "重拉不得重置支付意图过期时间");

        OrderService.OrderDetail d = orderService.detail(order.getOrderNo(), MEMBER_ID);
        assertEquals(expireAfterFirst, d.payDeadline(),
                "M19 必须与超时任务同锚：取首次 prepay 冻结的 expire_at 本身");
        assertTrue(d.payDeadline().isAfter(LocalDateTime.now().plusMinutes(9)),
                "窗口应仍在未来（首次 prepay+15min 口径）");
    }

    /* ==================== 超时任务（委托 payDeadlineOf 后的行为锚） ==================== */

    /**
     * JobFlowTest 既有超时腿在纯 surefire 环境被开业准入门拦截（基线同红，见回执），
     * 这里以同语义定向腿锁定委托重构后的任务行为：取消判定走共享 payDeadlineOf。
     * 任务路径是系统级调用，不经准入，jdbc 直插夹具即可。
     */
    @Test
    @DisplayName("超时任务：过 deadlineOf（共享推导）的过期单被取消——expire_at 已过 → status=4")
    void jobCancelsExpiredOrderViaSharedDeadline() {
        String orderNo = "O-QT1-JOB-EXP";
        insertOrder(orderNo, 0, LocalDateTime.now().minusMinutes(16));
        insertPaymentOrder(orderNo, LocalDateTime.now().minusMinutes(1));

        orderTimeoutJob.run();

        assertEquals(4, jdbc.queryForObject(
                "SELECT status FROM `order` WHERE merchant_id=? AND order_no=?",
                Integer.class, merchantId, orderNo), "截止已过的待支付单必须被超时任务取消");
    }

    @Test
    @DisplayName("超时任务：窗口未过（expire_at 在未来）不得误取消——建单时间旧但重拉过支付")
    void jobKeepsOrderInsideWindow() {
        String orderNo = "O-QT1-JOB-KEEP";
        insertOrder(orderNo, 0, LocalDateTime.now().minusMinutes(16));
        insertPaymentOrder(orderNo, LocalDateTime.now().plusMinutes(10));

        orderTimeoutJob.run();

        assertEquals(0, jdbc.queryForObject(
                "SELECT status FROM `order` WHERE merchant_id=? AND order_no=?",
                Integer.class, merchantId, orderNo), "支付窗口没过不能取消（看 expire_at 不是建单时间）");
    }

    /* ==================== helpers ==================== */

    /** wxpay>0 的待支付单：1×50 元，不动储值 */
    private Order createWxpayOrder() {
        return orderService.create(new OrderService.CreateRequest(
                shopId, tableId, sessionId, MEMBER_ID,
                List.of(new OrderService.Line(DISH_ID, 1)), 0L, false, null));
    }

    private void insertOrder(String orderNo, int status, LocalDateTime createdAt) {
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, table_id, session_id, member_id,"
                        + " order_no, status, origin_amount, pay_amount, wxpay_amount, cash_amount, created_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,0,?)",
                idGenerator.nextId(), merchantId, shopId, tableId, sessionId, MEMBER_ID,
                orderNo, status, 5000L, 5000L, 5000L, createdAt);
    }

    private void insertPaymentOrder(String orderNo, LocalDateTime expireAt) {
        jdbc.update("INSERT INTO payment_order (id, merchant_id, order_no, payment_no, mch_id, appid,"
                        + " amount, status, pay_type, expire_at) VALUES (?,?,?,?,?,?,?,0,1,?)",
                idGenerator.nextId(), merchantId, orderNo, "P" + idGenerator.nextId(),
                "1900000109", "wxappid-qt1", 5000L, expireAt);
    }

    private LocalDateTime createdAtOf(String orderNo) {
        return jdbc.queryForObject(
                "SELECT created_at FROM `order` WHERE merchant_id=? AND order_no=?",
                Timestamp.class, merchantId, orderNo).toLocalDateTime();
    }

    private LocalDateTime expireAtOf(String orderNo) {
        return jdbc.queryForObject(
                "SELECT expire_at FROM payment_order WHERE merchant_id=? AND order_no=?",
                Timestamp.class, merchantId, orderNo).toLocalDateTime();
    }
}
