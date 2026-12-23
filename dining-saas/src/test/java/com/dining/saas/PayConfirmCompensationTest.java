package com.dining.saas;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.PayConfirmTxService;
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
 * 支付回调原子确认（R02）—— 本轮修复的核心承诺：
 *
 * <ol>
 *   <li><b>迟到支付撞已取消订单</b>：回调确认不再静默吞钱 ——
 *       预占补偿退款单（status=0），退款重试任务原路退回；
 *       回调事务内不做外部调用，崩了微信会重推；</li>
 *   <li><b>重复确认幂等</b>：同一支付单二次确认返回 DUPLICATE，
 *       业务侧（订单确认）不重复执行；</li>
 *   <li><b>补偿退款单也幂等</b>：同一迟到支付再次确认不会建第二张退款单。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("支付确认（迟到支付补偿 / 重复确认幂等）")
class PayConfirmCompensationTest {

    private static final String MERCHANT_NO = "T9003";
    private static final long TABLE_ID = 91301L;
    private static final long SESSION_ID = 91302L;
    private static final long SHOP = 79501L;
    private static final long DISH_A = 79511L;
    private static final long MEMBER = 79521L;
    private static final long PAY_CONFIG_ID = 79531L;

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
    private OrderMapper orderMapper;
    @Autowired
    private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private RefundOrderMapper refundOrderMapper;
    @Autowired
    private com.dining.saas.module.pay.crypto.SecretCipher secretCipher;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '支付确认测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", SHOP, merchantId, "会话夹具门店91301", 1);
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, SHOP, merchantId + 835001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, SHOP, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, SHOP, "T91301", "qrtk91301");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, SHOP, TABLE_ID, "SN91301");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, SHOP, "支付确认测试菜", 5000L, null);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-payconfirm", "支付确认顾客");

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                PAY_CONFIG_ID, merchantId, "wxappid-payconfirm", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(RsaKeyForTest.PRIVATE_KEY_PEM),
                "PAYCONFIRMSER", "payconfirmtokenaaaaaaaaaaaaa");

        CurrentUser op = new CurrentUser();
        op.setUserId(79599L);
        op.setTokenType(TokenType.ADMIN);
        op.setMerchantId(merchantId);
        UserContext.set(op);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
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
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    @Test
    @DisplayName("迟到支付撞已取消订单：预占补偿退款单 + 重试任务原路退回")
    void latePaymentOnCancelledOrderGetsRefunded() {
        Order order = pendingWxOnlyOrder();
        PaymentOrder po = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        assertNotNull(po, "prepay 后应有支付单");

        // 支付在途时顾客/店员取消了订单（储值已解冻、券已释放）
        orderService.cancelByMember(order.getOrderNo(), MEMBER);

        // 微信迟到回调：单事务确认 —— 必须给出补偿而不是吞钱
        PayConfirmTxService.Outcome outcome = payConfirmTxService.confirmPaidInTx(po, "420000-late-1");
        assertEquals(PayConfirmTxService.Outcome.REFUND_LATE_PAYMENT, outcome,
                "迟到支付撞已取消单，必须走补偿退款分支");

        Order cancelled = reload(order);
        assertEquals(4, cancelled.getStatus(), "订单保持已取消，不复活");

        List<RefundOrder> refunds = refundOrderMapper.selectList(
                new LambdaQueryWrapper<RefundOrder>().eq(RefundOrder::getOrderNo, order.getOrderNo()));
        assertEquals(1, refunds.size(), "恰好一张补偿退款单");
        RefundOrder ro = refunds.get(0);
        assertEquals(cancelled.getWxpayAmount(), ro.getRefundAmount(), "全额退回微信收款");
        assertEquals(0, ro.getStatus(), "回调事务内只预占（status=0），外部退款交给重试任务");

        // 重试任务驱动外部退款（stub 同步成功）+ 本地销账
        refundService.retryStuck(LocalDateTime.now().plusMinutes(5));
        RefundOrder done = refundOrderMapper.findByRefundNo(ro.getRefundNo());
        assertEquals(1, done.getStatus(), "重试后退款成功");

        // 支付单本身仍要落账：钱真实到了，只是被退回
        PaymentOrder paid = paymentOrderMapper.findByPaymentNo(po.getPaymentNo());
        assertEquals(1, paid.getStatus());
    }

    @Test
    @DisplayName("同一迟到支付重复确认：不建第二张补偿退款单")
    void latePaymentCompensationIsIdempotent() {
        Order order = pendingWxOnlyOrder();
        PaymentOrder po = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        orderService.cancelByMember(order.getOrderNo(), MEMBER);

        payConfirmTxService.confirmPaidInTx(po, "420000-late-2");
        payConfirmTxService.confirmPaidInTx(po, "420000-late-2");

        long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM refund_order WHERE order_no = ?",
                Long.class, order.getOrderNo());
        assertEquals(1L, count, "补偿退款单只能有一张");
    }

    @Test
    @DisplayName("正常支付重复确认：第二次返回 DUPLICATE，不重复触发业务确认")
    void confirmTwiceReportsDuplicate() {
        Order order = pendingWxOnlyOrder();
        PaymentOrder po = paymentOrderMapper.findByOrderNo(order.getOrderNo());

        PayConfirmTxService.Outcome first = payConfirmTxService.confirmPaidInTx(po, "420000-ok-1");
        assertEquals(PayConfirmTxService.Outcome.CONFIRMED, first);
        assertEquals(1, reload(order).getStatus(), "订单已支付");

        LocalDateTime paidAt = reload(order).getPaidAt();

        PayConfirmTxService.Outcome second = payConfirmTxService.confirmPaidInTx(po, "420000-ok-1");
        assertEquals(PayConfirmTxService.Outcome.DUPLICATE, second);
        assertEquals(paidAt, reload(order).getPaidAt(), "确认只执行一次");
    }

    /* ==================== 夹具 ==================== */

    /** 50 元全微信单（待支付），prepay 已拉起 —— 支付单存在且在途 */
    private Order pendingWxOnlyOrder() {
        Order order = orderService.create(new OrderService.CreateRequest(
                SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        return order;
    }

    private Order reload(Order order) {
        return orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, order.getOrderNo()));
    }
}
