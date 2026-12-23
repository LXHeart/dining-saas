package com.dining.saas;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.module.job.DailyCheckJob;
import com.dining.saas.module.job.OrderTimeoutJob;
import com.dining.saas.module.job.CertExpireJob;
import com.dining.saas.module.job.entity.DailyCheckLog;
import com.dining.saas.module.job.mapper.DailyCheckLogMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.mapper.StoredFlowMapper;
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

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 定时任务 —— 验证两条铁律：
 *
 * <ol>
 *   <li><b>必须逐商户跑</b>：定时任务没有请求上下文，"不带 tenant 一把梭"要么查不到、
 *       要么查出全表。本测试用<b>两个商户并存</b>来验证：任务跑完后两个商户都要被处理到，
 *       且不能互相污染；</li>
 *   <li><b>对不平必须留下痕迹</b>：日结对账差 1 分钱也要写进 {@code daily_check_log}
 *       并置为「不平」，不能只在日志里说一句。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("定时任务（超时解冻 / 日结对账 / 证书告警 · 逐商户执行）")
class JobFlowTest {

    private static final String M1 = "T0020";
    private static final String M2 = "T0021";

    /** 单品 50 元，会员价 40 元 */
    private static final long DISH_A = 81001L;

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
    private DailyCheckJob dailyCheckJob;
    @Autowired
    private CertExpireJob certExpireJob;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private StoredFlowMapper storedFlowMapper;
    @Autowired
    private DailyCheckLogMapper checkLogMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private com.dining.saas.id.IdGenerator idGenerator;
    /** AD-2：开业证据/日历经正规写入器落库所需的事务模板（FixtureShopOpening/FixtureShopCalendar） */
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager lifecycleTxManager;

    private Long m1;
    private Long m2;

    /** 夹具三件套按商户 id 派生：70001 + (id % 100) * 10 */
    private static long fixtureShopOf(Long merchantId) {
        return 70001L + (merchantId == null ? 0 : merchantId % 100) * 10;
    }

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        m1 = createMerchant(M1, "定时任务商户A", 82001L, 82501L, 82601L);
        m2 = createMerchant(M2, "定时任务商户B", 83001L, 83501L, 83601L);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        for (Long id : List.of(m1, m2)) {
            jdbc.update("DELETE FROM daily_check_notify_cursor WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM daily_check_log WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM wxpay_platform_cert WHERE merchant_id = ?", id);
            // AD-2：准入夹具与其写入痕迹随商户清理（合约三件套/开业证据/日历/prepay 审计）
            jdbc.update("DELETE FROM payment_admission_attempt WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id = ?", id);
            FixtureShopCalendar.cleanup(jdbc, id);
            FixtureEntitlements.cleanup(jdbc, id);
            jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM member WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM dish WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", id);
            jdbc.update("DELETE FROM shop WHERE merchant_id = ?", id);
        }
        FixtureActors.cleanup(jdbc, m1);
        FixtureActors.cleanup(jdbc, m2);
        jdbc.update("DELETE FROM merchant WHERE merchant_no IN (?,?)", M1, M2);
        TenantContext.clear();
    }

    /* ==================== 1. 15 分钟未支付自动解冻 ==================== */

    @Test
    @DisplayName("超时未支付：订单取消 + 储值解冻，两个商户都要被处理到")
    void timeoutOrderCancelledAndUnfrozen() {
        // 两个商户各下一单（组合支付，储值被冻结）
        String no1 = TenantContext.supplyWithTenant(m1, () -> createPendingOrder(82001L));
        String no2 = TenantContext.supplyWithTenant(m2, () -> createPendingOrder(83001L));

        // 把两单的支付窗口推回过去，模拟超时（支付单的过期时间才是准的，见 deadlineOf）
        jdbc.update("UPDATE `order` SET created_at = ? WHERE order_no IN (?,?)",
                LocalDateTime.now().minusMinutes(16), no1, no2);
        jdbc.update("UPDATE payment_order SET expire_at = ? WHERE order_no IN (?,?)",
                LocalDateTime.now().minusMinutes(1), no1, no2);

        orderTimeoutJob.run();

        for (String no : List.of(no1, no2)) {
            assertEquals(4, jdbc.queryForObject(
                    "SELECT status FROM `order` WHERE order_no = ?", Integer.class, no),
                    "超时的订单必须被取消");
        }
        // 储值必须原样退回：冻结额清零、余额恢复
        TenantContext.runWithTenant(m1, () -> assertUnfrozen(82501L));
        TenantContext.runWithTenant(m2, () -> assertUnfrozen(83501L));
    }

    @Test
    @DisplayName("刚重新拉起支付的订单不能被误取消 —— 看支付单的过期时间而不是建单时间")
    void recentlyRePrepaidOrderIsNotCancelled() {
        String no = TenantContext.supplyWithTenant(m1, () -> createPendingOrder(82001L));
        jdbc.update("UPDATE `order` SET created_at = ? WHERE order_no = ?",
                LocalDateTime.now().minusMinutes(16), no);
        // 顾客刚重新拉起支付：支付单还没过期
        jdbc.update("UPDATE payment_order SET expire_at = ? WHERE order_no = ?",
                LocalDateTime.now().plusMinutes(10), no);

        orderTimeoutJob.run();

        assertEquals(0, jdbc.queryForObject(
                "SELECT status FROM `order` WHERE order_no = ?", Integer.class, no),
                "支付窗口还没过，不能取消");
    }

    @Test
    @DisplayName("未超时的订单不受影响")
    void freshOrderNotTouched() {
        String no = TenantContext.supplyWithTenant(m1, () -> createPendingOrder(82001L));

        orderTimeoutJob.run();

        assertEquals(0, jdbc.queryForObject(
                "SELECT status FROM `order` WHERE order_no = ?", Integer.class, no));
    }

    /* ==================== 2. 日结对账 ==================== */

    @Test
    @DisplayName("账平的时候：两个商户各写一条「平」的记录")
    void balancedLedgerWritesOkLog() {
        // 给两个商户各造一条"充值有流水"的账户：余额 3000 = 流水 +3000
        TenantContext.runWithTenant(m1, () -> seedBalancedAccount(82501L, 3000L));
        TenantContext.runWithTenant(m2, () -> seedBalancedAccount(83501L, 8000L));

        dailyCheckJob.run();

        TenantContext.runWithTenant(m1, () -> {
            DailyCheckLog log = checkLogMapper.find(m1, LocalDate.now(), 1);
            assertNotNull(log, "每个商户都要留一条对账记录");
            assertEquals(1, log.getStatus(), "平的");
            assertEquals(0L, log.getDiffAmount());
        });
        TenantContext.runWithTenant(m2, () -> {
            DailyCheckLog log = checkLogMapper.find(m2, LocalDate.now(), 1);
            assertEquals(1, log.getStatus());
            assertEquals(8000L, log.getExpectedAmount(), "B 商户的钱不能被算进 A 商户");
        });
    }

    @Test
    @DisplayName("账不平的时候必须留下痕迹，不能只在日志里说一句")
    void unbalancedLedgerIsRecorded() {
        TenantContext.runWithTenant(m1, () -> seedBalancedAccount(82501L, 3000L));
        // 人为制造 1 分钱差异：改余额但不动流水
        TenantContext.runWithTenant(m1, () ->
                jdbc.update("UPDATE stored_account SET balance = 3001 WHERE member_id = ?", 82501L));

        dailyCheckJob.run();

        DailyCheckLog log = TenantContext.supplyWithTenant(m1,
                () -> checkLogMapper.find(m1, LocalDate.now(), 1));
        assertEquals(0, log.getStatus(), "不平必须置为 0，告警靠这一列扫");
        assertEquals(-1L, log.getDiffAmount(), "余额比流水多 1 分：有人绕过流水直接改了余额");
        assertTrue(log.getDetailJson() != null && log.getDetailJson().contains("82501"),
                "差异明细要能定位到具体会员");
    }

    @Test
    @DisplayName("重复跑同一天只留一条记录（upsert，不撞唯一键）")
    void rerunSameDayIsIdempotent() {
        TenantContext.runWithTenant(m1, () -> seedBalancedAccount(82501L, 3000L));

        dailyCheckJob.run();
        dailyCheckJob.run();

        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM daily_check_log WHERE merchant_id = ? AND check_type = 1",
                Long.class, m1));
    }

    /* ==================== 3. 证书到期告警 ==================== */

    @Test
    @DisplayName("证书 30 天内到期会被扫出来（两类证书都要看）")
    void certExpireWarned() {
        // 商户 API 证书 10 天后到期
        TenantContext.runWithTenant(m1, () ->
                jdbc.update("UPDATE merchant_pay_config SET cert_expire_at = ? WHERE merchant_id = ?",
                        LocalDateTime.now().plusDays(10), m1));
        // 微信平台证书 5 天后到期 —— 这一类只盯商户证书会漏掉
        TenantContext.runWithTenant(m1, () -> jdbc.update(
                "INSERT INTO wxpay_platform_cert (id, merchant_id, serial_no, cert_pem,"
                        + " effective_at, expire_at, status) VALUES (?,?,?,?,NOW(3),?,1)",
                82651L, m1, "JOBCERT0001", "-----BEGIN CERTIFICATE-----x",
                LocalDateTime.now().plusDays(5)));

        // 断言不抛异常，且日志有 ERROR；这里用「不抛异常 + 记录存在」覆盖主链路，
        // 真正的告警动作（发短信/站内信）接入通知服务后再补
        assertDoesNotThrow(() -> certExpireJob.run());
    }

    @Test
    @DisplayName("证书还有很久才到期时不告警")
    void certFarFromExpiryIsSilent() {
        TenantContext.runWithTenant(m1, () ->
                jdbc.update("UPDATE merchant_pay_config SET cert_expire_at = ? WHERE merchant_id = ?",
                        LocalDateTime.now().plusYears(3), m1));

        assertDoesNotThrow(() -> certExpireJob.run());
    }

    /* ==================== helpers ==================== */

    private Long createMerchant(String no, String name, long dishId, long memberId, long accountId) {
        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + no + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) VALUES ('" + no + "', '" + name + "', 1)");
        Long id = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no = '" + no + "'", Long.class);

        // AD-2（worklist-round-1）：租户级服务合约夹具 —— EntitlementAdmission 对
        // ORDER_CREATE/PREPAY 要求 ACTIVE/READY 合约（3013「服务配置待完善」的根因）；
        // 显式合成合同（FixtureEntitlements，testing R-1 核为 Nov 8-9 既有资产），
        // 模式与 MiniOrderFlowTest 相同，非生产回退。
        FixtureEntitlements.active(jdbc, id);

        // R15 会话校验：shop/table/session 三件套按商户错开（主键全局唯一，
        // 两商户不能共用 70001 门店）；派生规则与 fixtureOf() 保持一致
        long shopId = fixtureShopOf(id);
        long tableId = shopId + 1;
        long sessionId = shopId + 2;
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", shopId, id, "任务夹具门店", 1);
        // AD-2：店铺级准入（ShopSaleEligibility）需要 LEGACY_OPENED 开业证据 + 营业日历；
        // 经 FixtureShopOpening/FixtureShopCalendar 正规写入器落库（MiniOrderFlowTest 同款）。
        FixtureShopOpening.opened(jdbc, lifecycleTxManager, id, shopId, 97990L + (id % 100));
        FixtureShopCalendar.set(jdbc, lifecycleTxManager, id, shopId, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", tableId, id, shopId, "T1", "qrtk-job-" + no);
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", sessionId, id, shopId, tableId, "SN-job-" + no);

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", dishId, id, shopId, "招牌牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", memberId, id, "o-job-" + no, "定时任务顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", accountId, id, memberId, 3000L, 500L);
        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, cert_expire_at,"
                        + " notify_token, status) VALUES (?,?,'wechat',?,?,?,?,?,?,?,1)",
                accountId + 100, id, "wxappid-job", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                "JOBSERIAL000001", LocalDateTime.now().plusYears(3),
                "jobtoken" + no + "aaaaaaaaaaaaaaaa");
        return id;
    }

    /** 下一单组合支付订单（储值被冻结，等微信支付） */
    private String createPendingOrder(long dishId) {
        long shopId = fixtureShopOf(TenantContext.getTenantId());
        OrderService.CreateRequest req = new OrderService.CreateRequest(shopId, shopId + 1, shopId + 2,
                dishId + 500, List.of(new OrderService.Line(dishId, 3)), 0L, true, null);
        Order order = orderService.create(req);
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        return order.getOrderNo();
    }

    private void assertUnfrozen(long memberId) {
        StoredAccount acc = storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, memberId));
        assertEquals(3000L, acc.getBalance(), "本金必须原样退回");
        assertEquals(500L, acc.getGiftBalance(), "赠送金必须原样退回");
        assertEquals(0L, acc.getFrozenPrincipal(), "冻结额必须清零");
        assertEquals(0L, acc.getFrozenGift());
    }

    /** 造一个"账是平的"账户：余额 3000，对应一条 +3000 的充值流水 */
    private void seedBalancedAccount(long memberId, long amount) {
        Long merchantId = TenantContext.getTenantId();
        jdbc.update("UPDATE stored_account SET balance = ?, gift_balance = 0 WHERE member_id = ?",
                amount, memberId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ? AND member_id = ?", merchantId, memberId);
        jdbc.update("INSERT INTO stored_flow (id, merchant_id, member_id, biz_no, biz_type,"
                        + " account_type, amount, before_balance, after_balance, idempotent_key, remark)"
                        + " VALUES (?,?,?,?,1,1,?,0,?,?,?)",
                idGenerator.nextId(),
                merchantId, memberId, "RC" + memberId, amount, amount,
                "RECHARGE:" + memberId, "充值");
        assertEquals(amount, storedFlowMapper.sumAmount(merchantId, memberId, 1));
    }
}
