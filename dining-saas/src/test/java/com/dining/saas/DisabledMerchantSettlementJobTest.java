package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.job.OrderTimeoutJob;
import com.dining.saas.module.job.RefundRetryJob;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 商户停用后的资金善后（CR25-010）—— 修的是「停止接新单 ≠ 已有资金义务失去完成出口」：
 *
 * <p>OrderTimeoutJob / RefundRetryJob 原来只枚举 status=1 的商户。商户被停用 / 欠费停用后：
 * <ol>
 *   <li>存量冻结的待支付单不能自动超时解冻 —— 顾客的钱永远挂在冻结额里；</li>
 *   <li>处理中的退款单（外部已受理、本地未销账）不能补跑 —— 微信退了、本地账没动；</li>
 *   <li>已取消订单的迟到支付补偿单不能执行 —— 微信收了钱、没人退回。</li>
 * </ol>
 * 三个场景都必须在商户停用（status=0）后仍然被任务处理到；欠费停用（status=3）同口径。
 */
@SpringBootTest
@DisplayName("★ CR25-010：商户停用后的资金善后（超时解冻 / 卡壳退款 / 迟到支付补偿）")
class DisabledMerchantSettlementJobTest {

    private static final String MERCHANT_NO = "T9012";
    private static final long SHOP = 79901L;
    private static final long TABLE_ID = 79902L;
    private static final long SESSION_ID = 79903L;
    private static final long DISH_A = 79911L;
    private static final long MEMBER = 79921L;
    private static final long STORED_ACCOUNT = 79931L;
    private static final long PAY_CONFIG_ID = 79941L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private PayConfirmTxService payConfirmTxService;
    @Autowired
    private RefundService refundService;
    @Autowired
    private OrderTimeoutJob orderTimeoutJob;
    @Autowired
    private RefundRetryJob refundRetryJob;
    @Autowired
    private PlatformMerchantService merchantService;
    @Autowired
    private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private RefundOrderMapper refundOrderMapper;
    @Autowired
    private SecretCipher secretCipher;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '停用善后测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        FixtureEntitlements.active(jdbc, merchantId);

        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", SHOP, merchantId, "善后夹具门店79901", 1);
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, SHOP, "T79902", "qrtk79902");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, SHOP, TABLE_ID, "SN79903");

        // 单品 50 元；会员储值本金 3000 + 赠送 500 —— 组合支付下单即冻结
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, SHOP, "善后测试菜", 5000L, null);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-settle", "善后顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", STORED_ACCOUNT, merchantId, MEMBER, 3000L, 500L);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                PAY_CONFIG_ID, merchantId, "wxappid-settle", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(RsaKeyForTest.PRIVATE_KEY_PEM),
                "SETTLESERIAL01", "settletokenaaaaaaaaaaaaaa");

        CurrentUser op = new CurrentUser();
        op.setUserId(79999L);
        op.setTokenType(TokenType.ADMIN);
        op.setMerchantId(merchantId);
        UserContext.set(op);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        for (String sql : List.of(
                "DELETE FROM local_message WHERE merchant_id = ?",
                "DELETE FROM kitchen_order_item WHERE merchant_id = ?",
                "DELETE FROM kitchen_order WHERE merchant_id = ?",
                "DELETE FROM refund_order_item WHERE merchant_id = ?",
                "DELETE FROM refund_order WHERE merchant_id = ?",
                "DELETE FROM stored_refund_segment WHERE merchant_id = ?",
                "DELETE FROM stored_refund_order WHERE merchant_id = ?",
                "DELETE FROM order_payment WHERE merchant_id = ?",
                "DELETE FROM payment_order WHERE merchant_id = ?",
                "DELETE FROM wxpay_platform_cert WHERE merchant_id = ?",
                "DELETE FROM merchant_pay_config WHERE merchant_id = ?",
                "DELETE FROM stored_flow WHERE merchant_id = ?",
                "DELETE FROM order_discount WHERE merchant_id = ?",
                "DELETE FROM order_item WHERE merchant_id = ?",
                "DELETE FROM `order` WHERE merchant_id = ?",
                "DELETE FROM point_flow WHERE merchant_id = ?",
                "DELETE FROM growth_flow WHERE merchant_id = ?",
                "DELETE FROM member_growth WHERE merchant_id = ?",
                "DELETE FROM point_account WHERE merchant_id = ?",
                "DELETE FROM stored_account WHERE merchant_id = ?",
                "DELETE FROM member WHERE merchant_id = ?",
                "DELETE FROM dish WHERE merchant_id = ?",
                "DELETE FROM dining_session WHERE merchant_id = ?",
                "DELETE FROM dining_table WHERE merchant_id = ?",
                "DELETE FROM shop WHERE merchant_id = ?")) {
            jdbc.update(sql, merchantId);
        }
        FixtureActors.cleanup(jdbc, merchantId);
        FixtureEntitlements.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        TenantContext.clear();
    }

    /* ==================== 1. 停用后超时解冻 ==================== */

    @ParameterizedTest @ValueSource(ints={0,2,4})
    @DisplayName("★ 安全停用/待开通/未知状态的存量待支付单仍超时取消并解冻")
    void timeoutUnfreezeStillRunsAfterMerchantDisabled(int merchantStatus) {
        runTimeoutScenario(merchantStatus);
    }

    @Test
    @DisplayName("★ 历史欠费标记（3）：冻结款仍按原资金事实善后")
    void timeoutUnfreezeStillRunsAfterMerchantOverdue() {
        runTimeoutScenario(3);
    }

    private void runTimeoutScenario(int disabledStatus) {
        // 组合支付下单：储值 3500 被冻结（本金 3000 + 赠送 500），等微信支付
        String orderNo = pendingMixedOrder();
        jdbc.update("UPDATE `order` SET created_at = DATE_SUB(NOW(), INTERVAL 16 MINUTE)"
                + " WHERE order_no = ?", orderNo);
        jdbc.update("UPDATE payment_order SET expire_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE)"
                + " WHERE order_no = ?", orderNo);

        // 商户停用 / 欠费停用 —— 旧实现从此不再枚举到该租户，冻结款永远挂着
        jdbc.update("UPDATE merchant SET status = ? WHERE id = ?", disabledStatus, merchantId);
        assertFalse(merchantService.activeMerchantIds().contains(merchantId),
                "前置确认：该商户已不在营业名单里");

        orderTimeoutJob.run();

        assertEquals(4, jdbc.queryForObject(
                "SELECT status FROM `order` WHERE order_no = ?", Integer.class, orderNo),
                "停用商户的存量待支付单也必须被超时取消");
        assertUnfrozen();
    }

    /* ==================== 2. 停用后卡壳退款补跑 ==================== */

    @ParameterizedTest @ValueSource(ints={0,2,3,4})
    @DisplayName("★ 商户非营业状态的处理中退款仍按原事实补完成")
    void stuckRefundStillRetriedAfterMerchantDisabled(int merchantStatus) {
        Order order = paidWxOnlyOrder();

        // 外部受理结果不确定（网络超时）→ 单据保留 status=0，等待对账（CR23-002 口径）
        Object target = AopTestUtils.getUltimateTargetObject(refundService);
        Object original = ReflectionTestUtils.getField(target, "wxPayGateway");
        WxPayGateway flaky = Mockito.mock(WxPayGateway.class);
        Mockito.when(flaky.refund(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                        ArgumentMatchers.anyString(), ArgumentMatchers.any()))
                .thenThrow(new WxPayGateway.WxPayException(
                        "NETWORK_ERROR", "response lost after acceptance"));
        ReflectionTestUtils.setField(target, "wxPayGateway", flaky);
        String refundNo;
        try {
            BizException e = assertThrows(BizException.class, () -> FixtureActors.apply(jdbc, refundService, 
                    new RefundService.RefundRequest(order.getOrderNo(), null, "stuck", 5000L),
                    "cr25-010-stuck"));
            assertTrue(e.getMessage().contains("待核对") && e.getMessage().contains("原计划"), "实际=" + e.getMessage());
            assertEquals(0, jdbc.queryForObject(
                    "SELECT status FROM refund_order WHERE order_no = ?",
                    Integer.class, order.getOrderNo()), "卡壳单必须留在处理中");
            refundNo = jdbc.queryForObject(
                    "SELECT refund_no FROM refund_order WHERE order_no = ?",
                    String.class, order.getOrderNo());
        } finally {
            ReflectionTestUtils.setField(target, "wxPayGateway", original);
        }

        // 超过卡壳阈值 + 商户停用 —— 任务必须仍能按租户补跑（stub 网关恢复后同单号幂等受理）
        jdbc.update("UPDATE refund_order SET created_at = DATE_SUB(NOW(), INTERVAL 3 MINUTE)"
                + " WHERE merchant_id = ?", merchantId);
        jdbc.update("UPDATE merchant SET status = ? WHERE id = ?", merchantStatus, merchantId);

        refundRetryJob.run();

        RefundOrder done = refundOrderMapper.findByRefundNo(refundNo);
        assertEquals(1, done.getStatus(), "停用商户的处理中退款必须被补完成，微信已退、本地必须销账");
    }

    /* ==================== 3. 停用后迟到支付补偿 ==================== */

    @ParameterizedTest @ValueSource(ints={0,2,3,4})
    @DisplayName("★ 商户非营业状态的迟到支付补偿仍原路退回")
    void latePaymentCompensationStillRefundedAfterMerchantDisabled(int merchantStatus) {
        Order order = pendingWxOnlyOrder();
        PaymentOrder po = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        assertNotNull(po, "prepay 后应有支付单");

        // 支付在途时取消，微信迟到回调到账 —— 回调事务只预占补偿退款单（status=0）
        orderService.cancelByMember(order.getOrderNo(), MEMBER);
        PayConfirmTxService.Outcome outcome = payConfirmTxService.confirmPaidInTx(po, "420000-cr25-010");
        assertEquals(PayConfirmTxService.Outcome.REFUND_LATE_PAYMENT, outcome,
                "迟到支付撞已取消单必须走补偿退款分支");
        String refundNo = jdbc.queryForObject(
                "SELECT refund_no FROM refund_order WHERE order_no = ?",
                String.class, order.getOrderNo());
        assertEquals(0, jdbc.queryForObject("SELECT status FROM refund_order WHERE refund_no = ?",
                Integer.class, refundNo), "回调事务内只预占，外部退款交给重试任务");

        jdbc.update("UPDATE refund_order SET created_at = DATE_SUB(NOW(), INTERVAL 3 MINUTE)"
                + " WHERE merchant_id = ?", merchantId);
        jdbc.update("UPDATE merchant SET status = ? WHERE id = ?", merchantStatus, merchantId);

        refundRetryJob.run();

        assertEquals(1, jdbc.queryForObject("SELECT status FROM refund_order WHERE refund_no = ?",
                Integer.class, refundNo), "停用商户的迟到支付补偿必须被退回，不能吞钱");
        assertEquals(1, paymentOrderMapper.findByPaymentNo(po.getPaymentNo()).getStatus(),
                "支付单本身仍要落账 —— 钱真实到了，只是被退回");
    }

    /* ==================== 4. 租户枚举口径 ==================== */

    @ParameterizedTest @ValueSource(ints={0,2,3,4})
    @DisplayName("资金善后按原待处理事实枚举0/2/3/4，完成后出列")
    void settlementEnumerationFollowsPendingBusinessNotMerchantStatus(int merchantStatus) {
        String orderNo = pendingMixedOrder();
        jdbc.update("UPDATE merchant SET status = ? WHERE id = ?", merchantStatus, merchantId);

        assertTrue(merchantService.merchantIdsWithPendingSettlement().contains(merchantId),
                "有待支付单的停用商户必须在资金善后名单里");
        assertFalse(merchantService.activeMerchantIds().contains(merchantId),
                "营业名单与善后名单口径不同 —— 前者只看 status=1");

        jdbc.update("UPDATE `order` SET created_at = DATE_SUB(NOW(), INTERVAL 16 MINUTE)"
                + " WHERE order_no = ?", orderNo);
        jdbc.update("UPDATE payment_order SET expire_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE)"
                + " WHERE order_no = ?", orderNo);
        orderTimeoutJob.run();

        assertFalse(merchantService.merchantIdsWithPendingSettlement().contains(merchantId),
                "善后完成后（无待支付单、无处理中退款）不应再被枚举 —— 枚举跟着业务走，不是全量扫停用商户");
    }

    /* ==================== 夹具 ==================== */

    /** 150 元组合单（储值冻结 3500，剩余微信待支付），prepay 已拉起 */
    private String pendingMixedOrder() {
        Order order = orderService.create(new OrderService.CreateRequest(
                SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true, null));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        return order.getOrderNo();
    }

    /** 50 元全微信单，已支付（订单 status=1）—— 退款场景用 */
    private Order paidWxOnlyOrder() {
        Order order = orderService.create(new OrderService.CreateRequest(
                SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        payConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(order.getOrderNo()), "420000-cr25-010-paid");
        return order;
    }

    /** 50 元全微信单（待支付），prepay 已拉起 —— 迟到支付场景用 */
    private Order pendingWxOnlyOrder() {
        Order order = orderService.create(new OrderService.CreateRequest(
                SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        return order;
    }

    /** 储值必须原样退回：冻结额清零、余额恢复 */
    private void assertUnfrozen() {
        java.util.Map<String, Long> acc = TenantContext.supplyWithTenant(merchantId, () ->
                jdbc.queryForObject("SELECT balance, gift_balance, frozen_principal, frozen_gift"
                                + " FROM stored_account WHERE merchant_id = ? AND member_id = ?",
                        (rs, i) -> {
                            var m = new java.util.HashMap<String, Long>();
                            m.put("balance", rs.getLong(1));
                            m.put("gift", rs.getLong(2));
                            m.put("frozenP", rs.getLong(3));
                            m.put("frozenG", rs.getLong(4));
                            return m;
                        }, merchantId, MEMBER));
        assertEquals(3000L, acc.get("balance"), "本金必须原样退回");
        assertEquals(500L, acc.get("gift"), "赠送金必须原样退回");
        assertEquals(0L, acc.get("frozenP"), "冻结本金必须清零");
        assertEquals(0L, acc.get("frozenG"), "冻结赠送金必须清零");
    }
}
