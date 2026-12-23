package com.dining.saas;

import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderPayment;
import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.OrderPaymentMapper;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.RefundNotifyService;
import com.dining.saas.module.pay.service.WxpayNotifyService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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

/** Real RSA/AES notifications over controlled keys and MySQL; no live payment provider. */
@SpringBootTest
@DisplayName("微信退款回调（待确认 / 可信成功 / 关闭与冲突幂等）")
class RefundNotifyTest {

    private static final String MERCHANT_NO = "T0010";
    private static final long TABLE_ID = 90401L;
    private static final long SESSION_ID = 90402L;
    private static final String MCH_ID = "1900000110";
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    private static final String SERIAL = "REFUNDNOTIFYSER01";
    private static final String NOTIFY_TOKEN = "nt" + "r7s8t9u0v1w2x3y4";
    private static final String NONCE = "1234567890ab";

    private static final long DISH_A = 79001L;
    private static final long MEMBER = 80001L;
    private static final long ACCOUNT_ID = 81001L;

    /** DISH_A × 3：会员价 12000，储值 3500（本金 3000 + 赠送金 500）+ 微信 8500 */
    private static final long PAY_TOTAL = 12000L;
    private static final long WX_TOTAL = 8500L;
    private static final long PRINCIPAL = 3000L;
    private static final long GIFT = 500L;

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
    @Autowired private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;
    @Autowired private com.dining.saas.module.pay.service.MerchantPayConfigService payConfig;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private RefundNotifyService refundNotifyService;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PaymentService paymentService;
    // Fixture enters the same payment-confirm transaction as a verified notification.
    // No external payment/signature is simulated here; PayNotifyTest covers that boundary.
    @Autowired private PayConfirmTxService paymentConfirmTxService;
    @Autowired
    private RefundService refundService;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private RefundOrderMapper refundOrderMapper;
    @Autowired
    private OrderPaymentMapper orderPaymentMapper;
    @Autowired
    private PaymentOrderMapper paymentOrderMapper;

    private Long merchantId;
    private KeyPair keyPair;
    private Order order;
    private String paymentNo;
    private String refundNo;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '退款回调测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 70001L, merchantId, "会话夹具门店90401", 1);
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, 70001L, merchantId + 830001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, 70001L, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 70001L, "T90401", "qrtk90401");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 70001L, TABLE_ID, "SN90401");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, 70001L, "牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, status) VALUES (?,?,?,1)",
                MEMBER, merchantId, "o-refund-notify-test");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", ACCOUNT_ID, merchantId, MEMBER, PRINCIPAL, GIFT);

        // 平台证书：真实 RSA 公钥（验签方）
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            keyPair = gen.generateKeyPair();
            String pubPem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                    .encodeToString(keyPair.getPublic().getEncoded())
                    + "\n-----END PUBLIC KEY-----";
            jdbc.update("INSERT INTO wxpay_platform_cert (id, merchant_id, serial_no, cert_pem,effective_at,expire_at,status)"
                    + " VALUES(?,?,?,?,UTC_TIMESTAMP()+INTERVAL 8 HOUR-INTERVAL 1 DAY,UTC_TIMESTAMP()+INTERVAL 8 HOUR+INTERVAL 30 DAY,1)", 82001L, merchantId, SERIAL, pubPem);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                83001L, merchantId, "wxappid-refund-notify", MCH_ID,
                secretCipher.encryptString(API_V3_KEY),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                SERIAL, NOTIFY_TOKEN);

        CurrentUser op = new CurrentUser();
        op.setUserId(88099L);
        op.setTokenType(TokenType.ADMIN);
        op.setMerchantId(merchantId);
        UserContext.set(op);
        TenantContext.setTenantId(merchantId);

        // 下单 → 拉起支付 → 支付成功（冻结销账、发成长值）
        order = orderService.create(new OrderService.CreateRequest(70001L, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true, null));
        assertEquals(WX_TOTAL, order.getWxpayAmount());
        paymentNo = FixtureActors.prepay(jdbc, paymentService, order.getOrderNo()).paymentNo();
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(order.getOrderNo()), "420000-refund-notify-test");

        // 发起退款 1000 分：微信 709 + 本金 250 + 赠送金 41；APPLY仅受理，status=0。
        RefundService.RefundResult r = FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "顾客不要了", 1000L));
        refundNo = r.refundNo();
        assertEquals(709L, r.wxpayAmount());
        assertEquals(250L, r.storedPrincipalAmount());
        assertEquals(41L, r.storedGiftAmount());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        FixtureShopCalendar.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?", merchantId);
        FixtureEntitlements.cleanup(jdbc, merchantId);
        for (String table : List.of("refund_order_item", "payment_admission_attempt", "kitchen_order_item", "kitchen_order", "local_message", "dining_session_participant")) {
            jdbc.update("DELETE FROM `" + table + "` WHERE merchant_id=?", merchantId);
        }
        jdbc.update("DELETE FROM merchant_pay_config_request WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_refund_segment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_recharge_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM wxpay_notify_log WHERE notify_token = ?", NOTIFY_TOKEN);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM wxpay_platform_cert WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 1. 失败冲正 ==================== */

    @Test
    @DisplayName("REFUND.ABNORMAL保持待确认，资产/成长/渠道无乐观入账或冲正")
    void abnormalKeepsPendingWithoutOptimisticEntryOrRollback() throws Exception {
        assertEquals(0L, account().getBalance());
        assertEquals(0L, account().getGiftBalance());
        int originalGrowth = growthOfOrder();
        assertEquals(originalGrowth, growth());
        RefundNotifyService.Ack ack = push("REFUND.ABNORMAL", "ABNORMAL", 709L, MCH_ID);
        assertEquals(0, refundOrder().getStatus(), "ABNORMAL is pending, not proof of CLOSED");
        assertEquals("ABNORMAL", refundOrder().getChannelStatus());
        assertNull(refundOrder().getRefundedAt());
        assertEquals(0L, account().getBalance());
        assertEquals(0L, account().getGiftBalance());
        assertEquals(0, countFlow("REFUND:1:" + refundNo));
        assertEquals(0, countFlow("REFUND_ROLLBACK:1:" + refundNo));
        assertEquals(0, countFlow("REFUND_ROLLBACK:2:" + refundNo));
        for (OrderPayment channel : pays()) assertEquals(0L, channel.getRefundedAmount());
        assertEquals(originalGrowth, growth());
        assertEquals(1, status());
        assertStoredLedgerBalanced();
        assertEquals(2, jdbc.queryForObject("SELECT notify_type FROM wxpay_notify_log WHERE notify_token=? ORDER BY id DESC LIMIT 1", Integer.class, NOTIFY_TOKEN));
        assertEquals(1, lastProcessStatus(), "Must reach the matched ABNORMAL branch");
        assertEquals(200, ack.httpStatus(), ack.message());
        assertEquals("SUCCESS", ack.code());
    }

    @Test
    @DisplayName("已确认退款被消费后迟到CLOSED不得制造债务")
    void lateClosedAfterSpentConfirmedRefundCannotCreateDebt() throws Exception {
        successFromProcessingDrivesTerminal();
        // Spend the confirmed refund and retain the matching account ledger.
        jdbc.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key) VALUES(99010,?,?,?,2,1,-250,250,0,'QA-SPEND-CONFIRMED-PRINCIPAL')", merchantId, MEMBER, refundNo);
        jdbc.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key) VALUES(99011,?,?,?,2,2,-41,41,0,'QA-SPEND-CONFIRMED-GIFT')", merchantId, MEMBER, refundNo);
        jdbc.update("UPDATE stored_account SET balance=0,gift_balance=0 WHERE id=?", ACCOUNT_ID);
        var firstTime = refundOrder().getRefundedAt();
        RefundNotifyService.Ack ack = push("REFUND.CLOSED", "CLOSED", 709L, MCH_ID);
        assertEquals(1, refundOrder().getStatus());
        assertEquals(firstTime, refundOrder().getRefundedAt());
        assertEquals(0L, account().getBalance(), "Late conflict cannot create principal debt");
        assertEquals(0L, account().getGiftBalance());
        assertEquals(0, countFlow("REFUND_ROLLBACK:1:" + refundNo));
        assertEquals(0, countFlow("REFUND_ROLLBACK:2:" + refundNo));
        assertStoredLedgerBalanced();
        assertEquals(2, lastProcessStatus());
        assertEquals(500, ack.httpStatus());
        assertEquals("FAIL", ack.code());
    }

    @Test
    @DisplayName("全额待确认退款ABNORMAL后CLOSED，订单和渠道保持未退事实")
    void fullPendingRefundAbnormalThenClosedKeepsPaidOrder() throws Exception {
        assertEquals(200, push("REFUND.CLOSED", "CLOSED", 709L, MCH_ID).httpStatus());
        assertEquals(2, refundOrder().getStatus());
        TenantContext.setTenantId(merchantId);
        var accepted = FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(),null,"整单退",PAY_TOTAL));
        refundNo = accepted.refundNo();
        assertEquals(0, accepted.status());
        assertEquals(1, status());
        assertEquals(WX_TOTAL, accepted.wxpayAmount());
        assertEquals(200, push("REFUND.ABNORMAL", "ABNORMAL", WX_TOTAL, MCH_ID).httpStatus());
        assertEquals(0, refundOrder().getStatus());
        assertEquals(1, status());
        assertEquals(200, push("REFUND.CLOSED", "CLOSED", WX_TOTAL, MCH_ID).httpStatus());
        assertEquals(2, refundOrder().getStatus());
        assertEquals(1, status());
        assertEquals(0L, account().getBalance()); assertEquals(0L, account().getGiftBalance());
        for (OrderPayment channel : pays()) assertEquals(0L, channel.getRefundedAmount());
        assertStoredLedgerBalanced();
    }

    @Test
    @DisplayName("★ 储值分段仅CLOSED恢复自身预扣，成功段保持且重复幂等")
    void storedClosedRestoresOnlyItsUnsuccessfulSegmentOnce() throws Exception {
        String no = seedPendingStoredSegments(99001L, "SR99001", 1200L, 800L);
        assertEquals(200, pushSeg(no+"-1",1200L,"REFUND.SUCCESS","SUCCESS").httpStatus());
        assertEquals(200, pushSeg(no+"-2",800L,"REFUND.ABNORMAL","ABNORMAL").httpStatus());
        assertEquals(0, storedStatus(no)); assertEquals(1000L,account().getBalance());
        assertEquals(1200L,rechargeRefunded(no));
        assertEquals(200, pushSeg(no+"-2",800L,"REFUND.CLOSED","CLOSED").httpStatus());
        assertEquals(2,storedStatus(no));
        assertEquals(1800L,account().getBalance(),"Only the closed 800 is restored");
        assertEquals(0L,account().getGiftBalance());
        assertEquals(1200L,rechargeRefunded(no));
        assertEquals(1,countFlow("STORED:REFUND:CLOSED:"+no+"-2"));
        assertEquals(800L,jdbc.queryForObject("SELECT amount FROM stored_flow WHERE idempotent_key=?",Long.class,"STORED:REFUND:CLOSED:"+no+"-2"));
        assertEquals(0,countFlow("STORED:REFUND:CLOSED:"+no+"-1"));
        assertEquals(200,pushSeg(no+"-2",800L,"REFUND.CLOSED","CLOSED").httpStatus());
        assertEquals(3,lastProcessStatus());
        assertEquals(1800L,account().getBalance());
        assertEquals(1,countFlow("STORED:REFUND:CLOSED:"+no+"-2"));
        assertStoredLedgerBalanced();
    }

    @Test
    @DisplayName("已确认储值成功段收到CLOSED保持充值成功账和首成功时间")
    void lateClosedCannotEraseSuccessfulStoredRechargeLedger() throws Exception {
        String no = seedPendingStoredSegments(99101L, "SR99002", 1200L, 800L);
        assertEquals(200,pushSeg(no+"-1",1200L,"REFUND.SUCCESS","SUCCESS").httpStatus());
        assertEquals(200,pushSeg(no+"-2",800L,"REFUND.SUCCESS","SUCCESS").httpStatus());
        assertEquals(1,storedStatus(no)); assertEquals(2000L,rechargeRefunded(no));
        var successTime=jdbc.queryForObject("SELECT refunded_at FROM stored_refund_order WHERE refund_no=?",java.time.LocalDateTime.class,no);
        var ack=pushSeg(no+"-2",800L,"REFUND.CLOSED","CLOSED");
        assertEquals(1,storedStatus(no)); assertEquals(2000L,rechargeRefunded(no),"Late CLOSED cannot erase successful recharge ledger");
        assertEquals(1000L,account().getBalance());
        assertEquals(successTime,jdbc.queryForObject("SELECT refunded_at FROM stored_refund_order WHERE refund_no=?",java.time.LocalDateTime.class,no));
        assertEquals(0,countFlow("STORED:REFUND:CLOSED:"+no+"-2"));
        assertEquals(0,countFlow("STORED:REFUND:CLOSED:"+no+"-1"));
        assertEquals(2,lastProcessStatus()); assertEquals(500,ack.httpStatus());
        assertStoredLedgerBalanced();
    }

    @Test
    @DisplayName("关闭一段不连带恢复未发段；未发段后续成功保留部分完成事实")
    void closedSegmentKeepsUnsentSegmentReservedAndSuccessfulSegmentIntact() throws Exception {
        String no=seedPendingStoredSegments(99201L,"SR99003",1200L,800L,800L);
        assertEquals(200,pushSeg(no+"-1",1200L,"REFUND.SUCCESS","SUCCESS").httpStatus());
        assertEquals(200,pushSeg(no+"-2",800L,"REFUND.CLOSED","CLOSED").httpStatus());
        assertEquals(0,storedStatus(no),"An unsent third segment must keep the parent pending");
        assertEquals(1000L,account().getBalance(),"Only seq2 restores 800; seq3 reservation remains");
        assertEquals(1200L,rechargeRefunded(no));
        assertEquals(1,countFlow("STORED:REFUND:CLOSED:"+no+"-2"));
        assertEquals(0,countFlow("STORED:REFUND:CLOSED:"+no+"-3"));
        assertEquals(0,countFlow("STORED:REFUND:CLOSED:"+no+"-1"));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM stored_refund_segment WHERE refund_no=? AND seq=3",Integer.class,no));
        assertEquals(200,pushSeg(no+"-3",800L,"REFUND.SUCCESS","SUCCESS").httpStatus());
        assertEquals(2,storedStatus(no),"All terminal with a CLOSED segment exposes partial completion");
        assertEquals(2000L,rechargeRefunded(no));
        assertEquals(1000L,account().getBalance());
        assertStoredLedgerBalanced();
    }

    /* ==================== 2. 重推幂等 ==================== */

    @Test
    @DisplayName("微信重推同一条CLOSED识别重复，不产生退款或冲正流水")
    void duplicateClosedPushIsIdempotentWithoutRollback() throws Exception {
        assertEquals(200,push("REFUND.CLOSED","CLOSED",709L,MCH_ID).httpStatus());
        RefundNotifyService.Ack second=push("REFUND.CLOSED","CLOSED",709L,MCH_ID);
        assertEquals(2,refundOrder().getStatus());
        assertEquals(0L,account().getBalance()); assertEquals(0L,account().getGiftBalance());
        assertEquals(0,countFlow("REFUND_ROLLBACK:1:"+refundNo));
        assertEquals(0,countFlow("REFUND:1:"+refundNo));
        assertEquals(3,lastProcessStatus());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE notify_token=? AND process_status=3",Integer.class,NOTIFY_TOKEN));
        assertEquals(200,second.httpStatus()); assertEquals("SUCCESS",second.code());
    }

    @Test
    @DisplayName("先CLOSED后SUCCESS保留原账并500/P_FAIL留待核对")
    void successAfterClosedRetainsClosedAndReportsConflict() throws Exception {
        assertEquals(200,push("REFUND.CLOSED","CLOSED",709L,MCH_ID).httpStatus());
        RefundNotifyService.Ack late=push("REFUND.SUCCESS","SUCCESS",709L,MCH_ID);
        assertEquals(2,refundOrder().getStatus());
        assertEquals(0L,account().getBalance()); assertEquals(0L,account().getGiftBalance());
        assertNull(refundOrder().getRefundedAt());
        assertEquals(2,lastProcessStatus());
        String error=jdbc.queryForObject("SELECT error_msg FROM wxpay_notify_log WHERE notify_token=? ORDER BY id DESC LIMIT 1",String.class,NOTIFY_TOKEN);
        assertTrue(error.contains("冲突") && error.contains("核对"),error);
        assertEquals(500,late.httpStatus()); assertEquals("FAIL",late.code());
    }

    /* ==================== 3. 终态状态机 ==================== */

    @Test
    @DisplayName("处理中（0）的单子收到 SUCCESS → 成功终态，回填微信退款单号")
    void successFromProcessingDrivesTerminal() throws Exception {
        assertEquals(0, refundOrder().getStatus(), "APPLY remains processing");
        assertEquals(0L, account().getBalance(), "APPLY cannot credit principal");
        assertEquals(0L, account().getGiftBalance(), "APPLY cannot credit gift");
        String acceptedId = refundOrder().getWxRefundId();
        assertNotNull(acceptedId);
        RefundNotifyService.Ack ack = push("REFUND.SUCCESS", "SUCCESS", 709L, MCH_ID);
        assertEquals(200, ack.httpStatus(), ack.message());
        RefundOrder ro = refundOrder();
        assertEquals(1, ro.getStatus(), "Trusted notification completes the pending refund");
        assertNotNull(ro.getRefundedAt());
        assertEquals(acceptedId, ro.getWxRefundId(), "Original channel acceptance identity is retained");
        assertEquals(250L, account().getBalance());
        assertEquals(41L, account().getGiftBalance());
    }

    @Test
    @DisplayName("已是成功终态的单子再收 SUCCESS → 幂等忽略，不重复入账")
    void duplicateSuccessIgnored() throws Exception {
        successFromProcessingDrivesTerminal();
        RefundNotifyService.Ack ack = push("REFUND.SUCCESS", "SUCCESS", 709L, MCH_ID);
        assertEquals(200, ack.httpStatus());
        assertEquals(1, refundOrder().getStatus());
        assertEquals(250L, account().getBalance(), "Duplicate must not book twice");
        assertEquals(41L, account().getGiftBalance());
        assertEquals(1, countFlow("REFUND:1:" + refundNo));
        assertEquals(1, countFlow("REFUND:2:" + refundNo));
        int dup = jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE notify_token=? AND process_status=3",
                Integer.class, NOTIFY_TOKEN);
        assertEquals(1, dup);
    }

    @Test
    void originalRefundAfterTwoCredentialRotationsStillCompletesOnlyOnce() throws Exception {
        FixtureActors.rotatePaymentConfigTwice(jdbc,payConfig,"wxappid-refund-notify",MCH_ID);
        successFromProcessingDrivesTerminal();
        long balance=account().getBalance();
        assertEquals(200,push("REFUND.SUCCESS","SUCCESS",709L,MCH_ID).httpStatus());
        assertEquals(balance,account().getBalance());assertEquals(1,refundOrder().getStatus());
    }

    /* ==================== 4. 安全防线 ==================== */

    @Test
    @DisplayName("★ mchid 不匹配必须拒绝 —— 别家商户号的退款不能驱动我的状态机")
    void mchidMismatchRejected() throws Exception {
        RefundNotifyService.Ack ack = push("REFUND.ABNORMAL", "ABNORMAL", 709L, "1900000999");
        assertEquals(403, ack.httpStatus());
        assertEquals(0, refundOrder().getStatus(), "Wrong merchant cannot advance the pending refund");
        assertEquals(0L, account().getBalance());
        assertEquals(0L, account().getGiftBalance());
    }

    @Test
    @DisplayName("退款金额与单据不符必须拒绝并标记处理失败")
    void amountMismatchRejected() throws Exception {
        RefundNotifyService.Ack ack = push("REFUND.SUCCESS", "SUCCESS", 999L, MCH_ID);
        // Check unchanged financial facts before ACK so an ACK mismatch cannot hide effects.
        assertEquals(0, refundOrder().getStatus());
        assertEquals(0L, account().getBalance());
        Integer ps = jdbc.queryForObject("SELECT process_status FROM wxpay_notify_log WHERE notify_token=? ORDER BY id DESC LIMIT 1",
                Integer.class, NOTIFY_TOKEN);
        assertEquals(2, ps);
        assertEquals(0L, account().getGiftBalance());
        assertNull(refundOrder().getRefundedAt());
        assertNull(refundOrder().getChannelConfirmedAt());
        for (OrderPayment channel : pays()) assertEquals(0L, channel.getRefundedAmount());
        assertEquals(0, countFlow("REFUND:1:" + refundNo));
        assertEquals(0, countFlow("REFUND:2:" + refundNo));
        assertEquals(500, ack.httpStatus(), "Untrusted amount must retain retryable failure");
        assertEquals("FAIL", ack.code());
    }

    @Test
    @DisplayName("验签失败必须拒绝 —— 没有登录态的接口，验签是唯一凭证")
    void badSignatureRejected() throws Exception {
        String raw = body("REFUND.ABNORMAL", "ABNORMAL", 709L, MCH_ID);
        WxpayNotifyService.NotifyHeaders h = new WxpayNotifyService.NotifyHeaders(
                SERIAL, "这不是一个合法的签名",
                String.valueOf(System.currentTimeMillis() / 1000), NONCE);

        RefundNotifyService.Ack ack = refundNotifyService.handle(NOTIFY_TOKEN, convert(h), raw);

        assertEquals(401, ack.httpStatus());
        assertEquals(0, refundOrder().getStatus(), "Invalid signature cannot advance the pending refund");
    }

    /* ==================== helpers ==================== */

    /** 推一条退款回调（真实 RSA 签名 + AES-GCM 加密），返回应答 */
    private RefundNotifyService.Ack push(String eventType, String refundStatus,
                                        long refundAmount, String mchid) throws Exception {
        String raw = body(eventType, refundStatus, refundAmount, mchid);
        WxpayNotifyService.NotifyHeaders h = headers(raw);
        return refundNotifyService.handle(NOTIFY_TOKEN, convert(h), raw);
    }

    /** 储值分段退款回调：out_refund_no 用完整段号（-N 后缀），amount.refund = 段金额 */
    private RefundNotifyService.Ack pushSeg(String outRefundNo, long segAmount,
                                            String eventType, String refundStatus) throws Exception {
        int dash=outRefundNo.lastIndexOf('-');
        String parent=outRefundNo.substring(0,dash);
        int seq=Integer.parseInt(outRefundNo.substring(dash+1));
        ObjectNode plain=FixtureRefunds.notification(FixtureRefunds.segment(jdbc,parent,seq,refundStatus));
        assertEquals(segAmount,plain.path("amount").path("refund").longValue(),"The signed notification binds the actual segment");

        String ciphertext = WxPayV3Crypto.encryptAesGcm(
                API_V3_KEY, "refund", NONCE, objectMapper.writeValueAsString(plain));
        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "EV-REFUND-SEG-" + outRefundNo);
        root.put("create_time", "2026-10-15T12:00:01+08:00");
        root.put("event_type", eventType);
        root.put("resource_type", "encrypt-resource");
        ObjectNode res = root.putObject("resource");
        res.put("algorithm", "AEAD_AES_256_GCM");
        res.put("ciphertext", ciphertext);
        res.put("associated_data", "refund");
        res.put("nonce", NONCE);

        String raw = objectMapper.writeValueAsString(root);
        WxpayNotifyService.NotifyHeaders h = headers(raw);
        return refundNotifyService.handle(NOTIFY_TOKEN, convert(h), raw);
    }

    private RefundNotifyService.NotifyHeaders convert(WxpayNotifyService.NotifyHeaders h) {
        return new RefundNotifyService.NotifyHeaders(h.serial(), h.signature(),
                h.timestamp(), h.nonce());
    }

    /** 构造退款回调报文（AES-GCM 真实加密），associated_data 与微信一致用 "refund" */
    private String body(String eventType, String refundStatus, long refundAmount,
                        String mchid) throws Exception {
        ObjectNode plain = objectMapper.createObjectNode();
        plain.put("mchid", mchid);
        plain.put("out_trade_no", paymentNo);
        plain.put("transaction_id", "420000-refund-notify-test");
        plain.put("out_refund_no", refundNo);
        plain.put("refund_id", refundOrder().getWxRefundId());
        plain.put("refund_status", refundStatus);
        plain.put("success_time", "2026-10-15T12:00:00+08:00");
        plain.putObject("amount")
                .put("total", WX_TOTAL)
                .put("refund", refundAmount)
                .put("currency", "CNY");

        String ciphertext = WxPayV3Crypto.encryptAesGcm(
                API_V3_KEY, "refund", NONCE, objectMapper.writeValueAsString(plain));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "EV-REFUND-20261015120000001");
        root.put("create_time", "2026-10-15T12:00:01+08:00");
        root.put("event_type", eventType);
        root.put("resource_type", "encrypt-resource");
        ObjectNode res = root.putObject("resource");
        res.put("algorithm", "AEAD_AES_256_GCM");
        res.put("ciphertext", ciphertext);
        res.put("associated_data", "refund");
        res.put("nonce", NONCE);
        return objectMapper.writeValueAsString(root);
    }

    /** 用平台证书对应的私钥对报文签名，模拟微信侧（与支付回调同一签名串格式） */
    private WxpayNotifyService.NotifyHeaders headers(String rawBody) throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(keyPair.getPrivate());
        sig.update((timestamp + "\n" + NONCE + "\n" + rawBody + "\n")
                .getBytes(StandardCharsets.UTF_8));
        return new WxpayNotifyService.NotifyHeaders(SERIAL,
                Base64.getEncoder().encodeToString(sig.sign()), timestamp, NONCE);
    }

    @Test
    void abnormalThenSuccessCanCompleteExactlyOnce() throws Exception {
        assertEquals(200,push("REFUND.ABNORMAL","ABNORMAL",709L,MCH_ID).httpStatus());
        assertEquals(0,refundOrder().getStatus());
        successFromProcessingDrivesTerminal();
        assertEquals(200,push("REFUND.SUCCESS","SUCCESS",709L,MCH_ID).httpStatus());
        assertEquals(3,lastProcessStatus());
        assertEquals(1,countFlow("REFUND:1:"+refundNo));
        assertStoredLedgerBalanced();
    }

    private int lastProcessStatus() {
        return jdbc.queryForObject("SELECT process_status FROM wxpay_notify_log WHERE notify_token=? ORDER BY id DESC LIMIT 1",Integer.class,NOTIFY_TOKEN);
    }
    private int storedStatus(String no) { return jdbc.queryForObject("SELECT status FROM stored_refund_order WHERE refund_no=?",Integer.class,no); }
    private long rechargeRefunded(String no) { return jdbc.queryForObject("SELECT refunded_amount FROM stored_recharge_order WHERE recharge_no=?",Long.class,"RC-"+no); }
    private void assertStoredLedgerBalanced() {
        assertEquals(PRINCIPAL+jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM stored_flow WHERE merchant_id=? AND member_id=? AND account_type=1",Long.class,merchantId,MEMBER),account().getBalance());
        assertEquals(GIFT+jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM stored_flow WHERE merchant_id=? AND member_id=? AND account_type=2",Long.class,merchantId,MEMBER),account().getGiftBalance());
    }
    private String seedPendingStoredSegments(long id,String no,long... amounts) {
        long total=java.util.Arrays.stream(amounts).sum();
        String recharge="RC-"+no, payment="P-"+no;
        jdbc.update("INSERT INTO stored_recharge_order(id,merchant_id,recharge_no,member_id,plan_id,plan_name,recharge_amount,gift_amount,status,paid_at,refunded_amount) VALUES(?,?,?,?,?,'QA stored reservation',3000,0,1,NOW(3),0)",id,merchantId,recharge,MEMBER,id+40);
        jdbc.update("INSERT INTO payment_order(id,merchant_id,payment_no,order_no,appid,amount,status,mch_id,wx_transaction_id) VALUES(?,?,?,?,'wxappid-refund-notify',3000,1,?,?)",id+1,merchantId,payment,recharge,MCH_ID,"TX-"+no);
        jdbc.update("INSERT INTO stored_refund_order(id,merchant_id,refund_no,member_id,refund_amount,reason,status) VALUES(?,?,?,?,?,'QA pending segments',0)",id+2,merchantId,no,MEMBER,total);
        for(int seq=1;seq<=amounts.length;seq++) jdbc.update("INSERT INTO stored_refund_segment(id,merchant_id,refund_no,member_id,seq,recharge_no,amount,status) VALUES(?,?,?,?,?,?,?,0)",id+10+seq,merchantId,no,MEMBER,seq,recharge,amounts[seq-1]);
        jdbc.update("UPDATE stored_account SET balance=3000-? WHERE id=?",total,ACCOUNT_ID);
        jdbc.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,1,1,3000,0,3000,?)",id+3,merchantId,MEMBER,recharge,"QA-RECHARGE:"+no);
        jdbc.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,3,1,?,3000,?,?)",id+4,merchantId,MEMBER,no,-total,3000-total,"STORED:REFUND:"+no);
        return no;
    }

    /** 回调处理完会清租户上下文，查询统一显式带租户（与 MQ 消费端同理） */
    private StoredAccount account() {
        return TenantContext.supplyWithTenant(merchantId, () ->
                storedAccountMapper.selectOne(new LambdaQueryWrapper<StoredAccount>()
                        .eq(StoredAccount::getMemberId, MEMBER)));
    }

    private RefundOrder refundOrder() {
        return TenantContext.supplyWithTenant(merchantId,
                () -> refundOrderMapper.findByRefundNo(refundNo));
    }

    private List<OrderPayment> pays() {
        return TenantContext.supplyWithTenant(merchantId, () ->
                orderPaymentMapper.selectList(new LambdaQueryWrapper<OrderPayment>()
                        .eq(OrderPayment::getOrderId, order.getId())));
    }

    private int status() {
        return jdbc.queryForObject("SELECT status FROM `order` WHERE id = ?",
                Integer.class, order.getId());
    }

    private int growth() {
        // member_growth 的当前成长值列叫 growth_value（growth 只是 flow 表的增减值列名）
        Integer g = jdbc.queryForObject(
                "SELECT growth_value FROM member_growth WHERE merchant_id=? AND member_id=?",
                Integer.class, merchantId, MEMBER);
        return g == null ? 0 : g;
    }

    /** 该订单发放过的成长值（幂等键 GROWTH:EARN:orderNo，不受退款影响） */
    private int growthOfOrder() {
        Integer g = jdbc.queryForObject(
                "SELECT growth FROM growth_flow WHERE idempotent_key = ?",
                Integer.class, "GROWTH:EARN:" + order.getOrderNo());
        return g == null ? 0 : g;
    }

    private int countFlow(String key) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_flow WHERE idempotent_key = ?",
                Integer.class, key);
    }
}
