package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.entity.StoredFlow;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.mapper.StoredFlowMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.dining.saas.module.pay.service.WxpayNotifyService;
import com.dining.saas.module.stored.entity.StoredRechargeOrder;
import com.dining.saas.module.stored.entity.StoredRechargePlan;
import com.dining.saas.module.stored.mapper.StoredRechargeOrderMapper;
import com.dining.saas.module.stored.service.StoredValueService;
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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 储值全链路 —— 验证四条最容易出错的（资金域关键路径）：
 *
 * <ol>
 *   <li><b>到账时机 = 支付回调成功之后</b>：发起充值不动账，回调成功才入账；
 *       入账必须同事务双写流水（本金一条、赠送金一条），回调重推不得重复入账；</li>
 *   <li><b>仅本金可退，赠送金不退</b>：退款只动 {@code balance}，
 *       赠送金轨道一动不动；超渠道时限的部分降级商户线下处理，不能静默吞掉；</li>
 *   <li><b>日结对账铁律</b>：充值 + 消费（冻结/解冻）+ 退款跑完一圈后，
 *       {@code SUM(stored_flow)} 按 account_type 分组必须恰好等于账户余额 ——
 *       少记任何一条流水，对账就会凭空多出一块钱；</li>
 *   <li><b>档位快照</b>：入账只认充值单上的金额快照，档位后来改价不影响进行中的充值。</li>
 * </ol>
 *
 * <p>回调用真实 RSA 密钥对与真实 AES-GCM 报文走完整链路
 * （照 PayNotifyTest 的做法）—— 用假签名或假证书测出来的"通过"没有意义。
 */
@SpringBootTest
@DisplayName("储值全链路（充值入账 / 退款只退本金 / 对账平）")
class StoredValueFlowTest {

    private static final String MERCHANT_NO = "T0040";
    private static final long TABLE_ID = 90301L;
    private static final long SESSION_ID = 90302L;
    private static final String MCH_ID = "1900000109";
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";   // 32 字节
    private static final String SERIAL = "STOREDSERIAL01";
    private static final String NOTIFY_TOKEN = "nt" + "s1t2o3r4e5d6v7a8";
    private static final String NONCE = "storedfghijkl";

    /** 档位：充 300 送 50 */
    private static final long PLAN_300_50 = 91001L;
    private static final long PLAN_ID_2 = 91002L;
    private static final long MEMBER = 92001L;
    private static final long DISH_A = 93001L;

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
    private ObjectMapper objectMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private StoredValueService storedValueService;
    @Autowired private com.dining.saas.module.pay.service.PayConfirmTxService payConfirm;
    @Autowired private com.dining.saas.module.pay.mapper.PaymentOrderMapper paymentOrders;
    @Autowired private com.dining.saas.module.stored.service.RechargePreparationService preparation;
    @Autowired
    private WxpayNotifyService notifyService;
    @Autowired
    private OrderService orderService;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private StoredFlowMapper storedFlowMapper;
    @Autowired
    private StoredRechargeOrderMapper rechargeOrderMapper;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;
    private KeyPair platformKeyPair;

    @BeforeEach
    void setUp() throws Exception {
        TenantContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '储值测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 96001L, merchantId, "会话夹具门店90301", 1);
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 96001L, "T90301", "qrtk90301");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 96001L, TABLE_ID, "SN90301");
        TenantContext.setTenantId(merchantId);
        FixtureEntitlements.active(jdbc,merchantId);
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, 96001L, merchantId + 855001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, 96001L, FixtureShopCalendar.allDay());

        // 档位：充 300 送 50（第二个档位给停用场景用）
        jdbc.update("INSERT INTO stored_recharge_plan (id, merchant_id, name, recharge_amount,"
                        + " gift_amount, sort, status) VALUES (?,?,?,?,?,1,1)",
                PLAN_300_50, merchantId, "充 300 送 50", 30000L, 5000L);
        jdbc.update("INSERT INTO stored_recharge_plan (id, merchant_id, name, recharge_amount,"
                        + " gift_amount, sort, status) VALUES (?,?,?,?,?,2,0)",
                PLAN_ID_2, merchantId, "充 1000 送 250", 100000L, 25000L);

        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-stored-test", "储值测试顾客");

        // 平台证书（真实 RSA 公钥，不造假）
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        platformKeyPair = gen.generateKeyPair();
        String pubPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(platformKeyPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
        jdbc.update("INSERT INTO wxpay_platform_cert (id, merchant_id, serial_no, cert_pem,effective_at,expire_at,status)"
                + " VALUES(?,?,?,?,UTC_TIMESTAMP()+INTERVAL 8 HOUR-INTERVAL 1 DAY,UTC_TIMESTAMP()+INTERVAL 8 HOUR+INTERVAL 30 DAY,1)", 94001L, merchantId, SERIAL, pubPem);

        // 商户支付配置（真实私钥，stub 网关会真的去解析它）
        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                95001L, merchantId, "wxappid-stored", MCH_ID,
                secretCipher.encryptString(API_V3_KEY),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                SERIAL, NOTIFY_TOKEN);

        // 消费场景用的菜：50 元，会员价 40 元
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price,"
                + " status, sold_out) VALUES (?,?,?,?,1,?,?,1,0)",
                DISH_A, merchantId, 96001L, "储值测试牛肉面", 5000L, 4000L);
    }

    @AfterEach
    void tearDown() {
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM stored_recharge_request WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM payment_admission_attempt WHERE merchant_id=?",merchantId);
        FixtureActors.cleanup(jdbc,merchantId);
        com.dining.saas.security.UserContext.clear();
        TenantContext.clear();
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=? AND idempotent_key LIKE 'stored:%'", merchantId);
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_refund_segment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_recharge_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM wxpay_notify_log WHERE notify_token = ?", NOTIFY_TOKEN);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM wxpay_platform_cert WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_recharge_plan WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 1. 充值：到账时机 ==================== */

    @Test
    @DisplayName("发起充值只建单不入账 —— 钱没到，账不能先动")
    void rechargeDoesNotCreditBeforePaid() {
        var r = prepareRecharge(PLAN_300_50,java.util.UUID.randomUUID().toString());

        assertNotNull(r.rechargeNo());
        assertTrue(r.rechargeNo().startsWith("RC"), "充值单号必须 RC 前缀，回调靠它分发");
        assertEquals(30000L, r.rechargeAmount());
        assertEquals(5000L, r.giftAmount());
        assertNotNull(r.paymentNo());
        assertNotNull(r.paymentParameters().paySign(), "paySign 为空则前端拉不起支付");

        // 没支付：账户全 0、无任何流水、充值单待支付
        StoredAccount acc = storedValueService.account(MEMBER);
        assertEquals(0L, acc.getBalance());
        assertEquals(0L, acc.getGiftBalance());
        assertEquals(0, countFlows());
        StoredRechargeOrder rro = rechargeOrderMapper.findByRechargeNo(r.rechargeNo());
        assertEquals(0, rro.getStatus(), "未支付回调前充值单必须停在待支付");
    }

    @Test
    @DisplayName("停用档位不能充值 —— 档位表是充值的唯一入口")
    void disabledPlanRejected() {
        BizException e = assertThrows(BizException.class,
                () -> prepareRecharge(PLAN_ID_2,java.util.UUID.randomUUID().toString()));
        assertEquals(1000, e.getCode());
    }

    /* ==================== 2. 回调入账：本金 / 赠送金分记 ==================== */

    @Test
    @DisplayName("支付回调成功 → 本金与赠送金分记两条流水，total_recharge 只加本金")
    void realNotifyCreditsAccount() throws Exception {
        var r = prepareRecharge(PLAN_300_50,java.util.UUID.randomUUID().toString());

        // 真实微信回调：out_trade_no 回传的是支付单号（不是业务单号）
        String raw = notifyBody(r.paymentNo(), 30000L, "4200000000000000041");
        WxpayNotifyService.Ack ack = notifyService.handle(NOTIFY_TOKEN,
                headers(raw, SERIAL), raw);

        assertEquals(200, ack.httpStatus(), ack.message());
        assertEquals("SUCCESS", ack.code());

        StoredAccount acc = account();
        assertEquals(30000L, acc.getBalance(), "本金必须入账");
        assertEquals(5000L, acc.getGiftBalance(), "赠送金必须入账");
        assertEquals(0L, acc.getFrozenPrincipal());
        assertEquals(0L, acc.getFrozenGift());
        assertEquals(30000L, acc.getTotalRecharge(), "total_recharge 只加本金，不含赠送金");

        // 流水：本金 0→30000、赠送金 0→5000，各一条
        StoredFlow principal = flowOf(1, 1);
        assertNotNull(principal, "本金入账流水不能少 —— 少一条对账就多出一块钱");
        assertEquals(30000L, principal.getAmount());
        assertEquals(0L, principal.getBeforeBalance());
        assertEquals(30000L, principal.getAfterBalance());
        assertEquals(r.rechargeNo(), principal.getBizNo());

        StoredFlow gift = flowOf(1, 2);
        assertNotNull(gift, "赠送金入账流水不能少");
        assertEquals(5000L, gift.getAmount());
        assertEquals(0L, gift.getBeforeBalance());
        assertEquals(5000L, gift.getAfterBalance());

        StoredRechargeOrder rro = rechargeOrder(r.rechargeNo());
        assertEquals(1, rro.getStatus(), "充值单应变为已入账");
        assertNotNull(rro.getPaidAt());
        assertEquals("4200000000000000041", rro.getWxTransactionId(), "微信单号要回填，FIFO 退款要用");
    }

    @Test
    @DisplayName("回调重推不能重复入账 —— 三道幂等防线一道都不能漏")
    void duplicateNotifyDoesNotDoubleCredit() throws Exception {
        var r = prepareRecharge(PLAN_300_50,java.util.UUID.randomUUID().toString());
        String raw = notifyBody(r.paymentNo(), 30000L, "4200000000000000042");
        notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);
        WxpayNotifyService.Ack second = notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);

        assertEquals(200, second.httpStatus());
        assertEquals(30000L, account().getBalance(), "重推不能把本金翻倍");
        assertEquals(5000L, account().getGiftBalance(), "重推不能把赠送金翻倍");
        assertEquals(2, countFlows(), "重推不能多出第三条流水");
    }

    @Test
    @DisplayName("直接重放入账方法也安全（幂等）—— 不依赖回调入口的防线")
    void replayConfirmIsSafe() throws Exception {
        var r = prepareRecharge(PLAN_300_50,java.util.UUID.randomUUID().toString());
        String raw = notifyBody(r.paymentNo(), 30000L, "4200000000000000043");
        notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);

        // 模拟人工重放 / MQ 重投：直接再调一次入账方法（回调已清掉租户上下文，显式带回）
        TenantContext.runWithTenant(merchantId,
                () -> storedValueService.confirmRechargePaid(r.rechargeNo(), "4200000000000000043"));

        assertEquals(30000L, account().getBalance());
        assertEquals(2, countFlows());
    }

    /* ==================== 3. 退款：仅本金可退 ==================== */

    @Test
    @DisplayName("退款只退本金：赠送金轨道一动不动，FIFO 回写充值单可退额")
    void refundOnlyTakesPrincipal() {
        String rechargeNo = creditedRecharge();

        StoredValueService.RefundResult result =
                refund(MEMBER, 10000L, "不再常来，退部分本金");

        assertNotNull(result.refundNo());
        assertEquals(10000L, result.refundAmount());
        assertEquals(0, result.status(), "APPLY only accepts the refund");
        assertEquals(0L, rechargeOrder(rechargeNo).getRefundedAmount(), "Acceptance cannot book a successful refund");
        var abnormal = FixtureRefunds.segment(jdbc, result.refundNo(), 1, "ABNORMAL");
        assertEquals(1, storedValueService.observeSegment(result.refundNo(), 1, abnormal).processStatus());
        assertEquals(20000L, account().getBalance(), "ABNORMAL keeps the original reservation");
        assertEquals(0L, rechargeOrder(rechargeNo).getRefundedAmount());
        var success = FixtureRefunds.segment(jdbc, result.refundNo(), 1, "SUCCESS");
        assertEquals(1, storedValueService.observeSegment(result.refundNo(), 1, success).processStatus());
        assertEquals(3, storedValueService.observeSegment(result.refundNo(), 1, success).processStatus());
        assertEquals(2, storedValueService.observeSegment(result.refundNo(), 1,
                FixtureRefunds.segment(jdbc, result.refundNo(), 1, "CLOSED")).processStatus());
        assertEquals(1, jdbc.queryForObject("SELECT status FROM stored_refund_order WHERE refund_no=?", Integer.class, result.refundNo()));

        StoredAccount acc = account();
        assertEquals(20000L, acc.getBalance(), "本金扣 10000");
        assertEquals(5000L, acc.getGiftBalance(), "赠送金一分不能动 —— 不退不折现");
        assertEquals(30000L, acc.getTotalRecharge(), "累计充值是历史口径，不因退款回退");

        StoredFlow refund = flowOf(3, 1);
        assertNotNull(refund, "退款必须记本金负流水");
        assertEquals(-10000L, refund.getAmount());
        assertEquals(30000L, refund.getBeforeBalance());
        assertEquals(20000L, refund.getAfterBalance());
        assertNull(flowOf(3, 2), "赠送金不允许出现退款流水");

        StoredRechargeOrder rro = rechargeOrder(rechargeNo);
        assertEquals(10000L, rro.getRefundedAmount(), "充值单可退额账本必须回写");

        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_refund_order WHERE status = 1 AND merchant_id=?",
                Integer.class,merchantId), "退款单必须留痕");

        // 对账平：本金 / 赠送金分别守恒
        assertEquals(account().getBalance(),
                storedFlowMapper.sumAmount(merchantId, MEMBER, 1));
        assertEquals(account().getGiftBalance(),
                storedFlowMapper.sumAmount(merchantId, MEMBER, 2));
    }

    @Test
    @DisplayName("商户端受理退款必须绑定当前真实操作员，旧C端直调已关闭")
    void merchantRefundRecordsOperator() {
        creditedRecharge();

        StoredValueService.RefundResult byAdmin = refund(MEMBER, 3000L, "商户端受理", 8_600_000_000_000L+merchantId);
        StoredValueService.RefundResult bySelf = refund(MEMBER, 2000L, "另一商户端受理");

        assertEquals(8_600_000_000_000L+merchantId, jdbc.queryForObject(
                "SELECT operator_id FROM stored_refund_order WHERE refund_no = ?",
                Long.class, byAdmin.refundNo()), "商户端受理必须记 admin_user.id");
        assertEquals(8_700_000_000_000L+merchantId,jdbc.queryForObject(
                "SELECT operator_id FROM stored_refund_order WHERE refund_no = ?",
                Long.class, bySelf.refundNo()), "所有新受理必须是合法员工");
        assertEquals(25000L, account().getBalance());
    }

    @Test
    @DisplayName("退超本金余额必须拒绝 —— 赠送金折现是合规红线")
    void refundBeyondPrincipalRejected() {
        creditedRecharge();

        // 本金 30000 + 赠送金 5000，退 30001 已经碰到了赠送金
        BizException e = assertThrows(BizException.class,
                () -> refund(MEMBER, 30001L, "试图把赠送金一起退走"));

        assertEquals(3008, e.getCode());
        assertEquals(30000L, account().getBalance(), "被拒绝的退款不能动账");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_refund_order WHERE merchant_id=?", Integer.class,merchantId));
    }

    @Test
    @DisplayName("充值超渠道退款时限（1 年）→ 降级商户线下处理，不静默吞")
    void overDeadlineRefundDowngradesOffline() {
        creditedRecharge();
        // 把入账时间改成 2 年前，模拟超时限
        jdbc.update("UPDATE stored_recharge_order SET paid_at = DATE_SUB(NOW(3), INTERVAL 2 YEAR)"
                + " WHERE member_id = ?", MEMBER);

        BizException e = assertThrows(BizException.class,
                () -> refund(MEMBER, 10000L, "超时限退款"));

        assertEquals(3000, e.getCode(), "超时限不是参数错，是业务降级");
        assertEquals(30000L, account().getBalance(), "降级线下时不能先扣钱");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_refund_order WHERE merchant_id=?", Integer.class,merchantId));
    }

    /* ==================== 3.5 三段式受理（v4.0.4：RISK-A 修复） ==================== */

    @Test
    @DisplayName("受理后崩溃 → 同键重试续跑同一张单：不二次扣款，一次补完账")
    void sameKeyRetryResumesStuckRefundWithoutDoubleDeduct() {
        String rechargeNo = creditedRecharge();
        String idemKey = "resume-key-1";
        String refundNo = derivedRefundNo(idemKey);
        // 模拟：受理事务（扣款+落单+落段）已提交，外部受理前进程崩溃
        seedStuckRefund(92901L, refundNo, rechargeNo, 10000L);
        jdbc.update("UPDATE stored_refund_order SET reason=?,operator_id=? WHERE refund_no=?","崩溃后重试",8_700_000_000_000L+merchantId,refundNo);
        assertEquals(20000L, account().getBalance());

        // 同键重试仅续跑外部受理，随后显式可信成功才完成
        StoredValueService.RefundResult r = refund(MEMBER, 10000L, "崩溃后重试", null, idemKey);

        assertEquals(refundNo, r.refundNo(), "同键必须找回同一张退款单");
        assertEquals(0, r.status(), "Repeated APPLY is not success");
        assertEquals(0L,rechargeOrder(rechargeNo).getRefundedAmount());
        assertEquals(1,storedValueService.observeSegment(refundNo,1,FixtureRefunds.segment(jdbc,refundNo,1,"SUCCESS")).processStatus());
        assertEquals(20000L, account().getBalance(), "续跑绝不能再扣一次本金");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_flow WHERE idempotent_key = ?",
                Integer.class, "STORED:REFUND:" + refundNo), "扣款流水只有一条");
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM stored_refund_order WHERE refund_no = ?",
                Integer.class, refundNo), "补完成后单据转成功");
        assertEquals(10000L, rechargeOrder(rechargeNo).getRefundedAmount(),
                "充值单可退额账本回写且只回写一次");
        assertNotNull(jdbc.queryForObject(
                "SELECT wx_refund_id FROM stored_refund_segment WHERE refund_no = ?",
                String.class, refundNo), "段受理凭证已落库");
    }

    @Test
    @DisplayName("卡壳重试仅受理：可信段成功后完成闸门和一次账本回写")
    void retryStuckStoredCompletesCrashedRefund() {
        String rechargeNo = creditedRecharge();
        String refundNo = "SR-stuck-retry-1";
        seedStuckRefund(92911L, refundNo, rechargeNo, 10000L);

        storedValueService.retryStuckStored(java.time.LocalDateTime.now().plusMinutes(1));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM stored_refund_order WHERE refund_no=?",Integer.class,refundNo));
        assertEquals(0L,rechargeOrder(rechargeNo).getRefundedAmount());
        assertEquals(1,storedValueService.observeSegment(refundNo,1,FixtureRefunds.segment(jdbc,refundNo,1,"SUCCESS")).processStatus());

        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM stored_refund_order WHERE refund_no = ?",
                Integer.class, refundNo), "卡壳单被补完成");
        assertEquals(20000L, account().getBalance(), "补完成不再动账户");
        assertEquals(10000L, rechargeOrder(rechargeNo).getRefundedAmount());
        // 无卡壳单时重跑一次：幂等，什么都不能动
        storedValueService.retryStuckStored(java.time.LocalDateTime.now().plusMinutes(1));
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM stored_refund_order WHERE refund_no = ?",
                Integer.class, refundNo));
        assertEquals(10000L, rechargeOrder(rechargeNo).getRefundedAmount(),
                "完成闸门保证账本只回写一次");
    }

    @Test
    @DisplayName("处理中段预占 FIFO 可退额：并发第二笔不会再吃同一笔充值单")
    void pendingSegmentOccupiesFifoRoom() {
        String rc1 = creditedRecharge();
        // recharge 的幂等切面按参数摘要去重（同会员同档位重放首笔结果），
        // 测试要的是两笔真实充值 —— 清掉占位再充第二笔
        jdbc.update("DELETE FROM idempotent_record WHERE idempotent_key LIKE 'stored:recharge:%'");
        String rc2 = creditedRecharge();
        // RC1 提前 1 小时入账，FIFO 必先吃它；再让一笔处理中退款把 RC1 的额度全占住
        jdbc.update("UPDATE stored_recharge_order SET paid_at = DATE_SUB(NOW(3), INTERVAL 1 HOUR)"
                + " WHERE recharge_no = ?", rc1);
        seedStuckRefund(92921L, "SR-pending-occ", rc1, 30000L);
        assertEquals(30000L, account().getBalance());

        // 第二笔 25000：不看预占会落 RC1（合计 55000 > RC1 的 30000，微信必拒第二段）
        StoredValueService.RefundResult r = refund(MEMBER, 25000L, "并发第二笔");

        assertEquals(0, r.status(), "APPLY still pending");
        String picked = jdbc.queryForObject(
                "SELECT recharge_no FROM stored_refund_segment"
                        + " WHERE refund_no = ? AND seq = 1", String.class, r.refundNo());
        assertEquals(rc2, picked, "RC1 已被处理中段预占，第二笔必须落 RC2");
        assertEquals(0L, rechargeOrder(rc1).getRefundedAmount(),
                "RC1 账本还没动（处理中段的回写在完成事务）");
        assertEquals(0L,rechargeOrder(rc2).getRefundedAmount());
        assertEquals(1,storedValueService.observeSegment(r.refundNo(),1,FixtureRefunds.segment(jdbc,r.refundNo(),1,"SUCCESS")).processStatus());
        assertEquals(25000L, rechargeOrder(rc2).getRefundedAmount());
        assertEquals(0L,rechargeOrder(rc1).getRefundedAmount());
    }

    /* ==================== 4. 日结对账：混合场景后必须平 ==================== */

    @Test
    @DisplayName("充值 + 消费（冻结销账）+ 退款跑完一圈，SUM(stored_flow)==余额")
    void reconciliationStaysBalancedAfterMixedActivity() {
        creditedRecharge();   // 充 30000 送 5000

        // 消费：牛肉面 ×2，会员价 40×2=80 元，全额储值（先本金后赠送金 → 本金 8000）。
        // 全额储值的冻结在 create 内部即转正式扣减（销账不记流水 —— 再记就重复扣一次），
        // 不需要 prepay / confirmPaid。
        Order order = orderService.create(new OrderService.CreateRequest(
                96001L, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 2)), 0L, true, null));
        assertEquals(8000L, order.getStoredPrincipalAmount());
        assertEquals(0L, order.getWxpayAmount(), "本金足够时不应产生微信支付段");

        // 退部分本金 5000
        refund(MEMBER, 5000L, "对账测试退款");

        StoredAccount acc = account();
        assertEquals(30000L - 8000L - 5000L, acc.getBalance());
        assertEquals(5000L, acc.getGiftBalance());

        // ★ 日结对账铁律：本金与赠送金两轨分别守恒
        assertEquals(acc.getBalance(), storedFlowMapper.sumAmount(merchantId, MEMBER, 1),
                "本金轨不平 —— 少记/多记了流水");
        assertEquals(acc.getGiftBalance(), storedFlowMapper.sumAmount(merchantId, MEMBER, 2),
                "赠送金轨不平 —— 少记/多记了流水");

        // 流水分页（M26）：充 2 + 冻 1 + 退 1 = 4 条，倒序第一页应全量返回
        PageResult<StoredFlow> page = storedValueService.flow(MEMBER, 1, 20, null, null);
        assertEquals(4, page.getTotal());
        PageResult<StoredFlow> filtered = storedValueService.flow(MEMBER, 1, 20, 1, null);
        assertEquals(2, filtered.getTotal(), "bizType=1 筛选应只剩充值流水");
    }

    /* ==================== 5. 幂等充值与档位管理 ==================== */

    @Test
    @DisplayName("同参数重复充值（幂等）返回同一张充值单 —— 不重复建单不重复扣款")
    void idempotentRechargeReusesSameOrder() {
        String original=java.util.UUID.randomUUID().toString();
        prepareRecharge(PLAN_300_50,original);
        prepareRecharge(PLAN_300_50,original);   // Same v2 request, not a new business action

        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_recharge_order WHERE merchant_id=?", Integer.class,merchantId),
                "幂等命中时应返回首次结果，不能建第二张充值单");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_order WHERE merchant_id=?", Integer.class,merchantId));
    }

    @Test
    @DisplayName("档位管理（P12–P14）：新建 / 编辑 / 停用，C 端只见启用档位")
    void planCrudWorks() {
        StoredRechargePlan plan = new StoredRechargePlan();
        plan.setName("充 500 送 100");
        plan.setRechargeAmount(50000L);
        plan.setGiftAmount(10000L);
        plan.setSort(5);
        Long id = FixtureActors.withAdmin(jdbc, () -> storedValueService.createPlan(plan));
        assertNotNull(id);

        List<StoredRechargePlan> mine = storedValueService.plans();
        assertEquals(2, mine.size(), "C 端只返回启用档位（停用的充 1000 不在列）");
        assertTrue(mine.stream().anyMatch(p -> "充 500 送 100".equals(p.getName())));

        // 编辑：改金额并停用
        StoredRechargePlan up = new StoredRechargePlan();
        up.setName("充 500 送 120");
        up.setRechargeAmount(50000L);
        up.setGiftAmount(12000L);
        up.setSort(5);
        up.setStatus(0);
        FixtureActors.asAdmin(jdbc, () -> storedValueService.updatePlan(id, up));
        assertEquals(1, storedValueService.plans().size(), "停用后 C 端不再可见");

        // 非法档位：本金必须大于 0
        StoredRechargePlan bad = new StoredRechargePlan();
        bad.setName("零元充");
        bad.setRechargeAmount(0L);
        bad.setGiftAmount(0L);
        assertEquals(1000, assertThrows(BizException.class,
                () -> FixtureActors.withAdmin(jdbc, () -> storedValueService.createPlan(bad))).getCode());
    }

    @Test
    @DisplayName("退款规则明示（M28）：仅本金可退与赠送金不退必须恒为 true")
    void refundRuleAlwaysStated() {
        StoredValueService.RefundRuleVO rule = storedValueService.refundRule();
        assertTrue(rule.onlyPrincipalRefundable());
        assertTrue(rule.giftNonRefundable());
        assertTrue(rule.fullText().contains("赠送金不可退款"));
    }

    /* ==================== 7. CR23-003/004 回归：分段完成闸门与账本冲正 ==================== */

    @Autowired
    private com.dining.saas.module.pay.service.RefundNotifyTxService refundNotifyTx;

    @Test
    @DisplayName("★ CR23-003：一段成功回调不得把未受理的其他段一起完成")
    void singleSegmentCallbackMustNotCompleteAllSegments() {
        String recharge = creditedRecharge();
        String no = "SR-CR23-003";
        seedStuckRefund(92981L,no,recharge,20000L);
        jdbc.update("UPDATE stored_refund_segment SET amount=10000 WHERE refund_no=?",no);
        jdbc.update("INSERT INTO stored_refund_segment(id,merchant_id,refund_no,member_id,seq,recharge_no,amount,status) VALUES(?,?,?,?,2,?,10000,0)",92984L,merchantId,no,MEMBER,recharge);
        var observation=FixtureRefunds.segment(jdbc,no,1,"SUCCESS");
        var result=refundNotifyTx.driveTerminalState(no+"-1",FixtureRefunds.notification(observation),"REFUND.SUCCESS");
        assertEquals(1,result.processStatus(),"Must hit the bound successful segment");
        assertEquals(0,jdbc.queryForObject("SELECT status FROM stored_refund_order WHERE refund_no=?",Integer.class,no));
        assertEquals(1,jdbc.queryForObject("SELECT status FROM stored_refund_segment WHERE refund_no=? AND seq=1",Integer.class,no));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM stored_refund_segment WHERE refund_no=? AND seq=2",Integer.class,no));
        assertEquals(10000L,rechargeOrder(recharge).getRefundedAmount(),"Only the trusted successful segment is booked");
        assertEquals(observation.refundId(),jdbc.queryForObject("SELECT wx_refund_id FROM stored_refund_segment WHERE refund_no=? AND seq=1",String.class,no));
        assertEquals(3,refundNotifyTx.driveTerminalState(no+"-1",FixtureRefunds.notification(observation),"REFUND.SUCCESS").processStatus());
        assertEquals(10000L,rechargeOrder(recharge).getRefundedAmount());
    }

    @Test
    @DisplayName("★ CR23-004：未入账段的失败冲正不得抹掉同充值单已成功退款")
    void failedUnbookedSegmentMustNotErasePriorRefundLedger() {
        String recharge=creditedRecharge();
        var prior=refund(MEMBER,10000L,"prior confirmed refund");
        assertEquals(0,prior.status());
        assertEquals(1,storedValueService.observeSegment(prior.refundNo(),1,FixtureRefunds.segment(jdbc,prior.refundNo(),1,"SUCCESS")).processStatus());
        assertEquals(10000L,rechargeOrder(recharge).getRefundedAmount());
        String no="SR-CR23-004";
        seedStuckRefund(92991L,no,recharge,5000L);
        var plain=FixtureRefunds.notification(FixtureRefunds.segment(jdbc,no,1,"CLOSED"));
        assertEquals(1,refundNotifyTx.driveTerminalState(no+"-1",plain,"REFUND.CLOSED").processStatus());
        assertEquals(2,jdbc.queryForObject("SELECT status FROM stored_refund_order WHERE refund_no=?",Integer.class,no));
        assertEquals(10000L,rechargeOrder(recharge).getRefundedAmount(),"Closing an unbooked segment cannot erase another successful refund");
        assertEquals(20000L,account().getBalance());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE idempotent_key=?",Integer.class,"STORED:REFUND:CLOSED:"+no+"-1"));
        assertEquals(3,refundNotifyTx.driveTerminalState(no+"-1",plain,"REFUND.CLOSED").processStatus());
        assertEquals(20000L,account().getBalance());
        assertEquals(10000L,rechargeOrder(recharge).getRefundedAmount());
    }

    /* ==================== helpers ==================== */

    private com.dining.saas.module.stored.service.RechargePreparationService.View prepareRecharge(long plan,String key){
        var prior=com.dining.saas.security.UserContext.get();var tenant=TenantContext.peekTenantId();
        var user=new com.dining.saas.security.CurrentUser();user.setUserId(MEMBER);user.setMerchantId(merchantId);user.setTokenType(com.dining.saas.security.TokenType.MEMBER);user.setTokenVersion(0);
        com.dining.saas.security.UserContext.set(user);TenantContext.setTenantId(merchantId);
        try{return preparation.submit(new com.dining.saas.module.stored.service.RechargePreparationService.Request(2,key,plan),key);}
        finally{if(prior==null)com.dining.saas.security.UserContext.clear();else com.dining.saas.security.UserContext.set(prior);if(tenant==null)TenantContext.clear();else TenantContext.setTenantId(tenant);}
    }

    /** 充值并直接入账（绕过回调报文，用于聚焦后续环节的用例） */
    private String creditedRecharge() {
        var r = prepareRecharge(PLAN_300_50,java.util.UUID.randomUUID().toString());
        // 微信单号必须每次唯一：支付侧按它幂等，重号第二笔会被当成重放而不入账
        payConfirm.confirmPaidInTx(paymentOrders.findByOrderNo(r.rechargeNo()),
                "42000000000000" + System.nanoTime() % 100000);
        return r.rechargeNo();
    }

    /** 回调处理完会把租户上下文清掉，查库要显式带租户 */
    private StoredAccount account() {
        return TenantContext.supplyWithTenant(merchantId, () -> storedValueService.account(MEMBER));
    }

    private StoredRechargeOrder rechargeOrder(String rechargeNo) {
        return TenantContext.supplyWithTenant(merchantId,
                () -> rechargeOrderMapper.findByRechargeNo(rechargeNo));
    }

    private int countFlows() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_flow WHERE member_id = ?", Integer.class, MEMBER);
    }

    private StoredFlow flowOf(int bizType, int accountType) {
        return TenantContext.supplyWithTenant(merchantId, () -> storedFlowMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<StoredFlow>()
                        .eq(StoredFlow::getMemberId, MEMBER)
                        .eq(StoredFlow::getBizType, bizType)
                        .eq(StoredFlow::getAccountType, accountType)));
    }

    /** 构造一条完整的支付成功回调报文（AES-GCM 真实加密），out_trade_no 用支付单号 */
    private String notifyBody(String paymentNo, long total, String transactionId) throws Exception {
        ObjectNode plain = objectMapper.createObjectNode();
        plain.put("appid", "wxappid-stored");
        plain.put("mchid", MCH_ID);
        plain.put("out_trade_no", paymentNo);
        plain.put("transaction_id", transactionId);
        plain.put("trade_type", "JSAPI");
        plain.put("trade_state", "SUCCESS");
        plain.put("trade_state_desc", "支付成功");
        plain.putObject("amount").put("total", total).put("currency", "CNY");
        plain.put("success_time", "2026-10-14T12:00:00+08:00");

        String ciphertext = WxPayV3Crypto.encryptAesGcm(
                API_V3_KEY, "transaction", NONCE, objectMapper.writeValueAsString(plain));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "EV-20261014120000001");
        root.put("create_time", "2026-10-14T12:00:01+08:00");
        root.put("event_type", "TRANSACTION.SUCCESS");
        root.put("resource_type", "encrypt-resource");
        ObjectNode res = root.putObject("resource");
        res.put("algorithm", "AEAD_AES_256_GCM");
        res.put("ciphertext", ciphertext);
        res.put("associated_data", "transaction");
        res.put("nonce", NONCE);
        root.put("summary", "支付成功");
        return objectMapper.writeValueAsString(root);
    }

    /** 用「平台证书对应的私钥」对报文签名，模拟微信侧 */
    private WxpayNotifyService.NotifyHeaders headers(String rawBody, String serial) throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = NONCE;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(platformKeyPair.getPrivate());
        sig.update((timestamp + "\n" + nonce + "\n" + rawBody + "\n").getBytes(StandardCharsets.UTF_8));
        return new WxpayNotifyService.NotifyHeaders(serial,
                Base64.getEncoder().encodeToString(sig.sign()), timestamp, nonce);
    }

    /**
     * refundApply 已强制 Idempotency-Key（requireKey）—— 测试直调 service 也必须带，
     * 每次调用生成唯一键，幂等语义留给业务层（stored_flow 唯一索引）验证。
     */
    private StoredValueService.RefundResult refund(Long memberId, long amount, String reason) {
        return refund(memberId, amount, reason, null);
    }

    private StoredValueService.RefundResult refund(Long memberId, long amount, String reason,
                                                   Long operatorId) {
        return refund(memberId, amount, reason, operatorId,
                "test-refund-" + java.util.UUID.randomUUID());
    }

    private StoredValueService.RefundResult refund(Long memberId, long amount, String reason,
                                                   Long operatorId, String idemKey) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.addHeader("Idempotency-Key", idemKey);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));
        var before=com.dining.saas.security.UserContext.get();
        long actor=operatorId==null?8_700_000_000_000L+merchantId:operatorId;
        FixtureActors.admin(jdbc,merchantId,actor);
        try {
            return storedValueService.refundApply(memberId, amount, reason, actor, idemKey);
        } finally {
            if(before==null)com.dining.saas.security.UserContext.clear();else com.dining.saas.security.UserContext.set(before);
            RequestContextHolder.resetRequestAttributes();
        }
    }

    /** 与 StoredValueService.deriveRefundNo 同一派生式（测试侧独立复算，校验契约） */
    private String derivedRefundNo(String idemKey) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((merchantId + ":" + MEMBER + ":" + idemKey)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return "SR" + sb.substring(0, 20);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 铺一张「受理事务已提交、外部受理未完成」的卡壳退款单（模拟受理后崩溃）：
     * 余额已扣、负流水已记、status=0、段未取得受理凭证。
     */
    private void seedStuckRefund(long orderId, String refundNo, String rechargeNo, long amount) {
        jdbc.update("INSERT INTO stored_refund_order (id, merchant_id, refund_no, member_id,"
                        + " refund_amount, reason, status) VALUES (?,?,?,?,?,?,0)",
                orderId, merchantId, refundNo, MEMBER, amount, "卡壳退款夹具");
        jdbc.update("INSERT INTO stored_refund_segment (id, merchant_id, refund_no, member_id,"
                        + " seq, recharge_no, amount, status) VALUES (?,?,?,?,1,?,?,0)",
                orderId + 1, merchantId, refundNo, MEMBER, rechargeNo, amount);
        jdbc.update("UPDATE stored_account SET balance = balance - ? WHERE member_id = ?",
                amount, MEMBER);
        long after = jdbc.queryForObject(
                "SELECT balance FROM stored_account WHERE member_id = ?", Long.class, MEMBER);
        jdbc.update("INSERT INTO stored_flow (id, merchant_id, member_id, biz_no, biz_type,"
                        + " account_type, amount, before_balance, after_balance, idempotent_key)"
                        + " VALUES (?,?,?,?,3,1,?,?,?,CONCAT('STORED:REFUND:',?))",
                orderId + 2, merchantId, MEMBER, refundNo, -amount, after + amount, after, refundNo);
    }
}
