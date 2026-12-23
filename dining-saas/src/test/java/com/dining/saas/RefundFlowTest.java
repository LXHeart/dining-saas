package com.dining.saas;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderItem;
import com.dining.saas.module.order.entity.OrderPayment;
import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.OrderItemMapper;
import com.dining.saas.module.order.mapper.OrderPaymentMapper;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.mapper.StoredFlowMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.report.mapper.AdminReportMapper;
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

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 退款（接口清单 T10）—— 验证组合支付退款最容易算错的三件事：
 *
 * <ol>
 *   <li><b>必须按 {@code order_payment} 的渠道占比分摊</b>：顾客用「储值 35 + 微信 85」付了 120，
 *       退一道菜时把钱全退到微信，等于把商户的储值负债变成现金支出；</li>
 *   <li><b>尾差必须补回来</b>：按占比整除必然丢分币，多笔之后日结对账天天告警；</li>
 *   <li><b>退菜要按行的应付金额算，不能按原价</b>：不做优惠分摊的话，
 *       退一道会员价菜会退得比顾客实付的还多。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("退款（组合支付分摊 / 尾差 / 退菜 / 可信确认与关闭保护）")
class RefundFlowTest {

    @Test
    @DisplayName("IF-AUDIT-002: APPLY/ABNORMAL do not book assets; trusted SUCCESS books once and CLOSED cannot reverse it")
    void channelFactsControlFinancialCompletion() {
        Order order = paidOrder();
        var request = new RefundService.RefundRequest(order.getOrderNo(), null, "channel facts", 1000L);
        var accepted = FixtureActors.apply(jdbc, refundService, request);
        assertEquals(0, accepted.status());
        assertEquals(0L, account().getBalance());
        assertEquals(0L, account().getGiftBalance());
        assertEquals(0L, refundOrderMapper.sumRefunded(order.getOrderNo()));
        assertEquals(1, status(order));
        var abnormal = FixtureRefunds.order(jdbc, accepted.refundNo(), "ABNORMAL");
        assertEquals(1, refundService.observeChannel(accepted.refundNo(), abnormal).processStatus());
        assertEquals(0, jdbc.queryForObject("SELECT status FROM refund_order WHERE refund_no=?", Integer.class, accepted.refundNo()));
        assertEquals("ABNORMAL", jdbc.queryForObject("SELECT channel_status FROM refund_order WHERE refund_no=?", String.class, accepted.refundNo()));
        assertEquals(0L, account().getBalance());
        var success = FixtureRefunds.order(jdbc, accepted.refundNo(), "SUCCESS");
        assertEquals(1, refundService.observeChannel(accepted.refundNo(), success).processStatus());
        assertEquals(250L, account().getBalance());
        assertEquals(41L, account().getGiftBalance());
        assertEquals(1000L, refundOrderMapper.sumRefunded(order.getOrderNo()));
        assertEquals(3, refundService.observeChannel(accepted.refundNo(), success).processStatus());
        assertEquals(2, refundService.observeChannel(accepted.refundNo(), FixtureRefunds.order(jdbc, accepted.refundNo(), "CLOSED")).processStatus());
        assertEquals(250L, account().getBalance());
        assertEquals(41L, account().getGiftBalance());
        assertEquals(1000L, refundOrderMapper.sumRefunded(order.getOrderNo()));
        assertEquals(1, jdbc.queryForObject("SELECT status FROM refund_order WHERE refund_no=?", Integer.class, accepted.refundNo()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND idempotent_key LIKE 'REFUND_ROLLBACK:%'", Integer.class, merchantId));
    }

    private static final String MERCHANT_NO = "T0008";
    private static final long TABLE_ID = 90901L;
    private static final long SESSION_ID = 90902L;

    /** 单品：原价 50 元，会员价 40 元 */
    private static final long DISH_A = 76001L;
    /** 单品：30 元，无会员价 */
    private static final long DISH_B = 76002L;
    /** DISH_A 的 SKU（price_delta=0，保持既有金额口径不变）：CR-C11-01 当日限量夹具 */
    private static final long SKU_A = 76501L;
    private static final long SKU_STOCK_ID = 76502L;
    private static final long MEMBER = 77001L;
    private static final long ACCOUNT_ID = 78001L;
    private static final long PAY_CONFIG_ID = 78501L;

    /** 储值：本金 30 元 + 赠送金 5 元 */
    private static final long PRINCIPAL = 3000L;
    private static final long GIFT = 500L;

    /** DISH_A × 3：原价 150，会员价优惠 30，实付 120（储值 35 + 微信 85） */
    private static final long PAY_TOTAL = 12000L;
    private static final long WX_TOTAL = 8500L;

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
    // Fixture enters the same payment-confirm transaction as a verified notification.
    // No external payment/signature is simulated here; PayNotifyTest covers that boundary.
    @Autowired private PayConfirmTxService paymentConfirmTxService;
    @Autowired private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private RefundService refundService;
    @Autowired
    private com.dining.saas.module.member.service.PointService pointService;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private StoredFlowMapper storedFlowMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private OrderPaymentMapper orderPaymentMapper;
    @Autowired
    private RefundOrderMapper refundOrderMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '退款测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 70001L, merchantId, "会话夹具门店90901", 1);
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, 70001L, merchantId + 820001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, 70001L, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 70001L, "T90901", "qrtk90901");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 70001L, TABLE_ID, "SN90901");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, 70001L, "招牌牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_B, merchantId, 70001L, "凉拌黄瓜", 3000L, null);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-refund-test", "退款测试顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", ACCOUNT_ID, merchantId, MEMBER, PRINCIPAL, GIFT);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                PAY_CONFIG_ID, merchantId, "wxappid-refund", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                "REFUNDSERIAL001", "refundtoken0001aaaaaaaaaaaaaaa");

        CurrentUser op = new CurrentUser();
        op.setUserId(77099L);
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
        jdbc.update("DELETE FROM order_sku_occupation WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM sku_stock WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM sku WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_admission_attempt WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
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
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        for (String table : java.util.List.of("kitchen_order_item", "payment_admission_attempt", "admin_operation_log"))
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE merchant_id=?", Integer.class, merchantId), table);
    }

    /* ==================== 1. 组合支付按渠道占比分摊 ==================== */

    @Test
    @DisplayName("组合支付退款必须按渠道占比分摊，不能整单退微信")
    void refundSplitByChannelRatio() {
        Order order = paidOrder();

        // 退 10 元：微信 8500/12000、本金 3000/12000、赠送金 500/12000
        RefundService.RefundResult r = FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "顾客不要了", 1000L));

        assertEquals(1000L, r.refundAmount());
        assertEquals(709L, r.wxpayAmount(), "8500/12000 占比 + 尾差 1 分");
        assertEquals(250L, r.storedPrincipalAmount());
        assertEquals(41L, r.storedGiftAmount());
        // 守恒：分摊合计必须恰好等于应退总额
        assertEquals(r.refundAmount(),
                r.wxpayAmount() + r.storedPrincipalAmount() + r.storedGiftAmount() + r.pointAmount(),
                "分摊不平 = 日结对账必然告警");
        for (String table : java.util.List.of("kitchen_order_item", "payment_admission_attempt", "admin_operation_log"))
            assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE merchant_id=?", Integer.class, merchantId) > 0, table + " must exist before teardown");
    }

    @Test
    @DisplayName("整除丢掉的分币必须补回来 —— 尾差兜底")
    void remainderMustBeFilled() {
        Order order = paidOrder();

        // 1000 × 8500/12000 = 708.33、1000 × 500/12000 = 41.67
        // 直接取整只有 999 分，少的 1 分必须显式补到某个渠道上
        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "退一元", 1000L));

        long sum = r.wxpayAmount() + r.storedPrincipalAmount()
                + r.storedGiftAmount() + r.pointAmount();
        assertEquals(1000L, sum, "少了 1 分说明尾差没补");

        RefundOrder ro = refundOrderMapper.findByRefundNo(r.refundNo());
        assertEquals(1000L, ro.getRefundAmount());
        assertEquals(1, ro.getStatus());
        assertEquals(77099L, ro.getOperatorId(), "退款必须记操作人，出事能追到人");
    }

    @Test
    @DisplayName("回写 order_payment：已退金额累加，未退完只置部分退款")
    void orderPaymentRefundedAmountAccumulates() {
        Order order = paidOrder();

        FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "第一次退", 6000L));
        assertEquals(1, status(order), "还没退完，订单状态应保持已支付");

        FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "第二次退", 6000L));

        List<OrderPayment> pays = orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, order.getId()));
        assertEquals(3, pays.size(), "微信 / 本金 / 赠送金三条渠道明细");

        for (OrderPayment p : pays) {
            assertEquals(p.getAmount(), p.getRefundedAmount(), "两次各退一半，累计应恰好退完");
            assertEquals(3, p.getStatus(), "已退完的渠道应置为已退款");
        }
        // 分两次退完，累计额达到实付时才置为已退款 —— 判定依据是累计额而不是"单次是否整单退"
        assertEquals(6, status(order));
    }

    /* ==================== 2. 退菜：按应付金额，不按原价 ==================== */

    @Test
    @DisplayName("退菜必须按行的应付金额算 —— 不能把会员价优惠白送给顾客")
    void refundByItemUsesPayableNotOrigin() {
        Order order = paidOrder();
        OrderItem item = parentItem(order.getId());

        assertEquals(15000L, item.getOriginAmount(), "原价 3 份 × 50 元");
        assertEquals(3000L, item.getDiscountAmount(), "会员价优惠必须分摊到行");
        assertEquals(12000L, item.getPayableAmount());

        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(
                order.getOrderNo(),
                List.of(new RefundService.RefundLine(item.getId(), 1)),
                "这道菜不要了", null));

        assertEquals(4000L, r.refundAmount(), "按原价退是 5000，按应付退才是 4000");

        OrderItem after = orderItemMapper.selectById(item.getId());
        assertEquals(1, after.getRefundQty());
        assertEquals(1, after.getStatus(), "退 1 份还剩 2 份，不应标记整行退完");
    }

    @Test
    @DisplayName("退没有会员价的菜必须退全价 —— 不能替别人背优惠")
    void refundNonVipDishReturnsFullPrice() {
        Order order = paid(List.of(new OrderService.Line(DISH_A, 1),
                new OrderService.Line(DISH_B, 1)));

        // 原价 80，会员价省 10，实付 70（储值 35 + 微信 35）
        assertEquals(8000L, order.getOriginAmount());
        assertEquals(1000L, order.getDiscountAmount());
        assertEquals(7000L, order.getPayAmount());

        List<OrderItem> items = parentItems(order.getId());
        assertEquals(0L, items.get(1).getDiscountAmount(), "B 不该背会员价优惠");

        RefundService.RefundResult r = FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(
                order.getOrderNo(),
                List.of(new RefundService.RefundLine(items.get(1).getId(), 1)),
                "黄瓜不要了", null));

        assertEquals(3000L, r.refundAmount(), "无会员价的菜就该退 30 元整");
        assertEquals(r.refundAmount(),
                r.wxpayAmount() + r.storedPrincipalAmount() + r.storedGiftAmount() + r.pointAmount());
    }

    @Test
    @DisplayName("退款数量超出可退数量必须拒绝")
    void refundQtyBeyondRemainRejected() {
        Order order = paidOrder();
        OrderItem item = parentItem(order.getId());

        BizException e = assertThrows(BizException.class, () -> FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(),
                        List.of(new RefundService.RefundLine(item.getId(), 4)), "多退一份", null)));
        assertEquals(3008, e.getCode());
    }

    @Test
    @DisplayName("部分退过一份后整单退：退剩余额而非被全额上限拒掉，行账本不越过份数")
    void wholeOrderRefundAfterPartialRefundsRemainder() {
        Order order = paidOrder();
        OrderItem item = parentItem(order.getId());

        FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(),
                List.of(new RefundService.RefundLine(item.getId(), 1)), "先退一份", null));
        assertEquals(1, status(order));

        // items 空 + refundAmount 空 = 整单退（API 直调形态，页面总是传行）
        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "余下整单退", null));

        assertEquals(PAY_TOTAL - PAY_TOTAL / 3, r.refundAmount(), "整单退应只退剩余 8000，而非全额 12000");
        assertEquals(6, status(order), "剩余退清后订单进入已退款");

        OrderItem after = orderItemMapper.selectById(item.getId());
        assertEquals(3, after.getRefundQty(), "行已退份数恰为 3，不能被整单快照记成 1+3");
        assertEquals(PAY_TOTAL, after.getRefundedAmount().longValue(), "行已退金额恰为整行 payable");
        var snap = jdbc.queryForMap(
                "SELECT roi.qty, roi.amount FROM refund_order_item roi"
                        + " JOIN refund_order ro ON ro.merchant_id = roi.merchant_id AND ro.refund_no = roi.refund_no"
                        + " WHERE ro.order_no = ? AND ro.refund_amount = ?",
                order.getOrderNo(), r.refundAmount());
        assertEquals(2, ((Number) snap.get("qty")).intValue(), "整单退快照份数 = 剩余 2 份");
        assertEquals(8000L, ((Number) snap.get("amount")).longValue(), "整单退快照金额 = 8000，不是整行 12000");
    }

    @Test
    @DisplayName("另一笔同行退款处理中时，本笔行快照金额须扣掉预占份额")
    void pendingOccupationMustReduceLineSnapshotAmount() {
        Order order = paidOrder();
        OrderItem item = parentItem(order.getId());
        // 铺一笔「已预占未完成」的同行退款：1 份 / 4000（渠道按 8500:3000:500 分摊）
        jdbc.update("INSERT INTO refund_order (id, merchant_id, order_no, refund_no, payment_no,"
                        + " refund_amount, wxpay_amount, stored_principal_amount, stored_gift_amount,"
                        + " point_amount, status) VALUES (9876125,?,?,?,'pending-payment',4000,2833,1000,167,0,0)",
                merchantId, order.getOrderNo(), "R13-pending-line");
        jdbc.update("INSERT INTO refund_order_item (id, merchant_id, refund_no, order_item_id, qty, amount)"
                        + " VALUES (9876126,?,?,?,1,4000)",
                merchantId, "R13-pending-line", item.getId());

        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(
                order.getOrderNo(), List.of(new RefundService.RefundLine(item.getId(), 1)), "再退一份", null));

        // 累计份额 2/3 = 8000，减已完成 0、减预占 4000 → 本笔 4000；旧口径会记成 8000
        assertEquals(4000L, r.refundAmount(), "本笔 1 份只能记 4000，不能把处理中那份的额再记一遍");
        OrderItem after = orderItemMapper.selectById(item.getId());
        assertEquals(1, after.getRefundQty(), "预占的那份未完成，行已退份数只记本笔");
        assertEquals(4000L, after.getRefundedAmount().longValue());
        assertEquals(1, status(order), "另一笔仍处理中，不得被推成全退");
    }

    /* ==================== 3. 储值退回与日结对账 ==================== */

    @Test
    @DisplayName("全额退款：储值退回余额，日结对账仍然平")
    void fullRefundRestoresBalanceAndKeepsLedgerBalanced() {
        Order order = paidOrder();
        assertEquals(0L, account().getBalance(), "支付完成后本金已消费完");

        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "整单退", PAY_TOTAL));

        assertEquals(WX_TOTAL, r.wxpayAmount());
        assertEquals(PRINCIPAL, r.storedPrincipalAmount());
        assertEquals(GIFT, r.storedGiftAmount());

        StoredAccount acc = account();
        assertEquals(PRINCIPAL, acc.getBalance(), "本金必须原样退回");
        assertEquals(GIFT, acc.getGiftBalance(), "赠送金必须原样退回");
        assertEquals(0L, acc.getFrozenPrincipal(), "退款不经过冻结额");
        assertEquals(0L, acc.getFrozenGift());

        // 日结恒等式：期初 + 流水合计 == 当前余额
        assertEquals(PRINCIPAL + storedFlowMapper.sumAmount(merchantId, MEMBER, 1),
                acc.getBalance().longValue(), "本金对账不平");
        assertEquals(GIFT + storedFlowMapper.sumAmount(merchantId, MEMBER, 2),
                acc.getGiftBalance().longValue(), "赠送金对账不平");

        assertEquals(6, status(order), "全额退完应置为已退款");
    }

    @Test
    @DisplayName("部分退款后储值只退回对应份额，日结仍平")
    void partialRefundKeepsLedgerBalanced() {
        Order order = paidOrder();

        FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "退 10 元", 1000L));

        StoredAccount acc = account();
        assertEquals(250L, acc.getBalance(), "本金退回 1000×3000/12000 = 250");
        assertEquals(41L, acc.getGiftBalance());
        assertEquals(PRINCIPAL + storedFlowMapper.sumAmount(merchantId, MEMBER, 1),
                acc.getBalance().longValue(), "本金对账不平");
        assertEquals(GIFT + storedFlowMapper.sumAmount(merchantId, MEMBER, 2),
                acc.getGiftBalance().longValue(), "赠送金对账不平");
        assertEquals(1, status(order), "部分退款不应改变订单状态");
    }

    @Test
    @DisplayName("已全额退款的订单不允许再退（状态先拦，不会走到金额校验）")
    void fullyRefundedOrderCannotRefundAgain() {
        Order order = paidOrder();
        FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "整单退", PAY_TOTAL));
        assertEquals(6, status(order));

        BizException e = assertThrows(BizException.class, () -> FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "再退一次", 100L)));
        // 3007「订单状态不允许」而不是 3008「金额超范围」：状态守卫在金额校验之前，
        // 已退款的订单连金额都不该再计算
        assertEquals(3007, e.getCode());
    }

    @Test
    @DisplayName("退款金额超出可退范围必须拒绝")
    void refundBeyondPayableRejected() {
        Order order = paidOrder();

        BizException e = assertThrows(BizException.class, () -> FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "多退", PAY_TOTAL + 1)));
        assertEquals(3008, e.getCode());
        assertTrue(e.getMessage().contains(String.valueOf(PAY_TOTAL)), "提示里要给可退上限");
    }

    /* ==================== 4. 拒绝与失败分支 ==================== */

    @Test
    @DisplayName("未支付的订单不能退款")
    void unpaidOrderCannotRefund() {
        Order order = orderService.create(req(3));

        BizException e = assertThrows(BizException.class, () -> FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "还没付钱", 100L)));
        assertEquals(3007, e.getCode());
    }

    @Test
    @DisplayName("未可信确认的网关错误保留待核对原号，不改变任何财务事实")
    void untrustedGatewayFailureKeepsPendingAndAllAssetsUnchanged() {
        Order order = paidOrder();
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(refundService);
        Object original = org.springframework.test.util.ReflectionTestUtils.getField(target, "wxPayGateway");
        var gateway = org.mockito.Mockito.mock(com.dining.saas.module.pay.gateway.WxPayGateway.class);
        org.mockito.Mockito.when(gateway.refund(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new com.dining.saas.module.pay.gateway.WxPayGateway.WxPayException("APPID_MCHID_NOT_MATCH", "AppID 与商户号未关联"));
        org.springframework.test.util.ReflectionTestUtils.setField(target, "wxPayGateway", gateway);
        RefundService.RefundResult pending;
        try {
            pending = FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(), null, "退", 1000L));
            org.mockito.Mockito.verify(gateway).refund(org.mockito.ArgumentMatchers.eq("1900000109"),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.argThat(a -> a.total() == 8500L && a.refund() == 709L));
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(target, "wxPayGateway", original); }
        assertEquals(0, pending.status(), "A gateway exception does not prove CLOSED");
        assertEquals(0L, account().getBalance());
        assertEquals(0L, account().getGiftBalance());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?", Long.class, merchantId));
        assertTrue(jdbc.queryForObject("SELECT fail_reason FROM refund_order WHERE refund_no=?", String.class, pending.refundNo()).contains("APPID_MCHID_NOT_MATCH"));
        assertEquals(0L, channelRefundedSum(order.getId()));
        assertEquals(1, status(order));
        assertStoredLedgerBalanced();
    }

    /* ==================== helpers ==================== */

    /** 下单 → 拉起支付 → 支付成功，返回一条已支付的组合支付订单 */
    private Order paidOrder() {
        return paid(List.of(new OrderService.Line(DISH_A, 3)));
    }

    private Order paid(List<OrderService.Line> lines) {
        Order order = orderService.create(new OrderService.CreateRequest(
                70001L, TABLE_ID, SESSION_ID, MEMBER, lines, 0L, true, null));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(order.getOrderNo()), "420000-refund-test");
        return order;
    }


    /* ==================== 5. 消费获得积分回收（REC-01） ==================== */

    @Test
    @DisplayName("全额退款必须收回全部消费获得积分 —— 不能赚了积分再全额退款套现")
    void fullRefundClawsBackAllEarnedPoints() {
        Order order = paidOrder();
        long earned = pointService.earnedOf(order.getOrderNo());
        assertTrue(earned > 0, "微信实付 85 元应产生积分（默认 1 元 1 分）");
        assertEquals(earned, pointService.balanceOf(MEMBER), "赚的积分都在账户里");

        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "整单退", PAY_TOTAL));

        assertEquals(earned, r.pointEarnBack(), "赚多少收多少");
        assertEquals(0L, pointService.balanceOf(MEMBER), "积分应被全额收回");
        assertEquals(earned, refundOrderMapper.sumPointEarnBack(order.getOrderNo()),
                "回收量落库是对账依据");
    }

    @Test
    @DisplayName("部分退款按赚取基数（微信轨道）比例收回积分 —— 只退储值轨道不回收")
    void partialRefundClawsEarnedPointsByWxShare() {
        Order order = paidOrder();
        long earned = pointService.earnedOf(order.getOrderNo());

        // 退 6000（一半）：微信轨道退 4250 = 赚取基数 8500 的一半 → 收回 85×4250/8500 = 42
        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "退一半", 6000L));

        assertEquals(earned * 4250 / 8500, r.pointEarnBack());
        assertEquals(earned - earned * 4250 / 8500, pointService.balanceOf(MEMBER));
    }

    @Test
    @DisplayName("积分已被花掉时按余额封顶收回（短收留痕），不透支成负数")
    void clawbackCappedAtBalance() {
        Order order = paidOrder();
        long earned = pointService.earnedOf(order.getOrderNo());
        pointService.useForOrder(MEMBER, "FIXTURE-SPEND-ALL", earned);

        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "整单退", PAY_TOTAL));

        assertEquals(0L, r.pointEarnBack(), "余额 0 收回 0");
        assertEquals(0L, pointService.balanceOf(MEMBER));
    }

    @Test
    @DisplayName("积分回收：返回值=实扣量=流水记账量 —— 记没扣到的钱就是幻影流水（CR-003）")
    void clawbackLedgerMatchesActualDeduction() {
        Order order = paidOrder();
        long earned = pointService.earnedOf(order.getOrderNo());
        // 先花掉一部分，制造「余额 < 应收回」的封顶场景（并发挤兑余额的静态形态）
        pointService.useForOrder(MEMBER, "FIXTURE-SPEND-HALF", earned / 2);

        long balBefore = pointService.balanceOf(MEMBER);
        long flowBefore = jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM point_flow WHERE merchant_id=? AND member_id=?",
                Long.class, merchantId, MEMBER);

        RefundService.RefundResult r = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "整单退", PAY_TOTAL));

        long balAfter = pointService.balanceOf(MEMBER);
        long flowAfter = jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM point_flow WHERE merchant_id=? AND member_id=?",
                Long.class, merchantId, MEMBER);
        assertEquals(balBefore - balAfter, r.pointEarnBack(),
                "返回的收回量必须等于账户实际扣减量");
        assertEquals(balAfter - balBefore, flowAfter - flowBefore,
                "流水增量必须与余额增量一致 —— 记了没扣到的钱 point_flow 与账户从此对不上");
    }

    /* ==================== 6. CR23-002/005/006/007 回归 ==================== */

    @Autowired
    private com.dining.saas.module.pay.service.RefundNotifyTxService refundNotifyTx;
    @Autowired
    private com.dining.saas.module.report.mapper.AdminReportMapper reportMapper;
    @Autowired
    private com.dining.saas.module.report.service.DailySettleService dailySettleService;

    @Test
    @DisplayName("★ CR23-005：另一笔退款处理中时，本笔完成不得把订单置全退/收回全部权益")
    void pendingRefundMustNotFinalizeOrder() {
        Order order = paidOrder();
        var pending = FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(), null, "pending half", 6000L));
        var completed = FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(), null, "second half", 6000L));
        assertEquals(6000L, completed.refundAmount());
        assertEquals(1, status(order));
        assertNotEquals(3, jdbc.queryForObject("SELECT status FROM kitchen_order WHERE order_id=?", Integer.class, order.getId()));
        long earned = pointService.earnedOf(order.getOrderNo());
        assertEquals(earned * 4250 / 8500, completed.pointEarnBack());
        assertEquals(1, pushClosed(pending).processStatus(), "The complete bound pending notification must reach CLOSED");
        assertEquals(2, refundOrderMapper.findByRefundNo(pending.refundNo()).getStatus());
        assertEquals(1, status(order));
        assertEquals(1500L, account().getBalance());
        assertEquals(6000L, channelRefundedSum(order.getId()));
    }

    @Test
    @DisplayName("★ CR23-002：网络超时（结果不确定）保留处理中，卡壳重试同单号补完成")
    void networkTimeoutMustRemainRecoverable() throws Exception {
        Order order = paidOrder();
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(refundService);
        Object original = org.springframework.test.util.ReflectionTestUtils.getField(target, "wxPayGateway");
        var gateway = org.mockito.Mockito.mock(com.dining.saas.module.pay.gateway.WxPayGateway.class);
        org.mockito.Mockito.when(gateway.refund(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new com.dining.saas.module.pay.gateway.WxPayGateway.WxPayException("NETWORK_ERROR", "response lost after acceptance"));
        org.springframework.test.util.ReflectionTestUtils.setField(target, "wxPayGateway", gateway);
        try {
            var pending = FixtureActors.apply(jdbc, refundService,
                    new RefundService.RefundRequest(order.getOrderNo(), null, "timeout", 6000L), "cr23-002-timeout");
            assertEquals(0, pending.status());
            assertEquals("SEND_UNKNOWN", pending.channelStatus());
            assertEquals(0L, account().getBalance());
            assertEquals(0L, channelRefundedSum(order.getId()));
            String no = pending.refundNo();
            org.mockito.Mockito.when(gateway.queryRefund(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(no)))
                    .thenReturn(FixtureRefunds.order(jdbc, no, "SUCCESS"));
            refundService.retryStuck(java.time.LocalDateTime.now().plusMinutes(1));
            assertEquals(1, refundOrderMapper.findByRefundNo(no).getStatus());
            org.mockito.Mockito.verify(gateway, org.mockito.Mockito.times(1)).refund(org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
            org.mockito.Mockito.verify(gateway).queryRefund(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(no));
            refundService.retryStuck(java.time.LocalDateTime.now().plusMinutes(1));
            assertEquals(1500L, account().getBalance());
            assertEquals(250L, account().getGiftBalance());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND idempotent_key=?",
                    Integer.class, merchantId, "REFUND:1:" + no));
            assertEquals(6000L, channelRefundedSum(order.getId()));
            assertStoredLedgerBalanced();
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(target, "wxPayGateway", original); }
    }

    @Test
    @DisplayName("★ CR23-006：CLOSED未成功单保留会话/积分，迟到CLOSED不得冲正成功账")
    void closedPendingPreservesSessionAndEarnedPointsAndLateClosedKeepsSuccess() {
        Order order = paidOrder();
        long earned = pointService.earnedOf(order.getOrderNo());
        long before = sessionTotal();
        assertTrue(earned > 0);
        var pending = FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(), null, "close pending", 6000L));
        assertEquals(0L, pending.pointEarnBack());
        assertEquals(before, sessionTotal());
        assertEquals(earned, pointService.balanceOf(MEMBER));
        assertEquals(1, pushClosed(pending).processStatus());
        assertEquals(2, refundOrderMapper.findByRefundNo(pending.refundNo()).getStatus());
        assertAll(() -> assertEquals(earned, pointService.balanceOf(MEMBER)),
                () -> assertEquals(before, sessionTotal()), () -> assertEquals(0L, channelRefundedSum(order.getId())));
        var success = FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(), null, "retry closed amount", 6000L));
        assertTrue(success.pointEarnBack() > 0);
        assertEquals(2, pushClosed(success).processStatus(), "Late CLOSED conflicts with confirmed SUCCESS");
        assertEquals(earned-success.pointEarnBack(), pointService.balanceOf(MEMBER));
        assertEquals(before-6000, sessionTotal());
        assertStoredLedgerBalanced();
    }

    @Test
    @DisplayName("★ CR23-006：未成功单不划菜；成功行/整单收到迟到CLOSED保持已退款事实")
    void closedPendingLeavesKitchenMarksAndLateClosedCannotReviveConfirmedRefund() {
        Order order = paidOrder();
        OrderItem item = parentItem(order.getId());
        Long kitchen = jdbc.queryForObject("SELECT id FROM kitchen_order WHERE order_id=?", Long.class, order.getId());
        var pending = FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(),
                List.of(new RefundService.RefundLine(item.getId(),1)), "close one", null));
        assertEquals(0, kitchenRefundedQty(kitchen));
        assertEquals(1, pushClosed(pending).processStatus());
        assertEquals(0, kitchenRefundedQty(kitchen));
        var row = FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(),
                List.of(new RefundService.RefundLine(item.getId(),1)), "confirm one", null));
        assertEquals(1, kitchenRefundedQty(kitchen));
        assertEquals(2, pushClosed(row).processStatus());
        assertEquals(1, kitchenRefundedQty(kitchen), "Confirmed row marks cannot be revived by late failure");
        var rest = FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(),null,"rest",null));
        assertEquals(6,status(order)); assertEquals(3,kitchenStatus(kitchen)); assertEquals(3,kitchenRefundedQty(kitchen));
        assertEquals(2,pushClosed(rest).processStatus());
        assertEquals(6,status(order)); assertEquals(3,kitchenStatus(kitchen)); assertEquals(3,kitchenRefundedQty(kitchen));
    }

    /** 直调回调事务驱动失败终态（绕过报文签名，聚焦冲正逻辑）；返回处理结果供重复回调断言 */
    @Test
    @DisplayName("★ CR-C11-01：未成功末笔关闭保留库存占用，重新退款可信成功只回补一次")
    void closedPendingDoesNotReleaseDailyStockAndRetryReleasesOnce() {
        // 当日限量 3 份的 SKU，走真实建单链占用（price_delta=0 不改变既有金额口径）
        jdbc.update("INSERT INTO sku (id, merchant_id, dish_id, spec_signature, price_delta, status)"
                + " VALUES (?,?,?,?,0,1)", SKU_A, merchantId, DISH_A, "spec-c11");
        jdbc.update("INSERT INTO sku_stock (id, merchant_id, sku_id, stock_date, total_qty, sold_qty)"
                + " VALUES (?,?,?,CURDATE(),3,0)", SKU_STOCK_ID, merchantId, SKU_A);

        Order order = paid(List.of(new OrderService.Line(DISH_A, SKU_A, null, 3)));
        OrderItem item = parentItem(order.getId());
        assertEquals(3, soldQty(), "建单应占用全部 3 份限量");

        // 第一笔：按行退 1 份成功 —— 完成事务回补 1 份限量、账本推进 1
        FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(),
                List.of(new RefundService.RefundLine(item.getId(), 1)), "first", null));
        assertEquals(2, soldQty(), "成功退款回补 1 份");
        assertEquals(1, occupationRefunded(), "占用快照 refunded_qty 推进 1");

        // 第二笔：余下整单只受理，尚未回补库存
        RefundService.RefundResult last = FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "last", null));
        assertEquals(1, status(order));
        assertEquals(2, soldQty(), "待确认不能提前回补限量");
        assertEquals(1, occupationRefunded());

        // 末笔可信CLOSED：订单、限量与账本应保持第一笔成功后的状态
        // —— 不回冲则 sold_qty 停在 0，当日限量凭空多 2 份（超卖窗口，CR-C11-01）
        assertEquals(1, pushClosed(last).processStatus());
        assertEquals(1, status(order));
        assertEquals(2, soldQty(), "冲正必须保留未成功退款的 2 份占用");
        assertEquals(1, occupationRefunded(), "快照 refunded_qty 保持已成功的 1");

        // 重试退清：守恒 —— sold 回 0、账本回 3，渠道已退合计回满
        FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(order.getOrderNo(), null, "retry", null));
        assertEquals(0, soldQty());
        assertEquals(3, occupationRefunded());
        assertEquals(PAY_TOTAL, channelRefundedSum(order.getId()));
        assertStoredLedgerBalanced();
    }

    /** Direct verified-notification boundary; full original payment/merchant/amount binding is mandatory. */
    private com.dining.saas.module.pay.notify.NotifyGateway.ProcessResult pushClosed(RefundService.RefundResult r) {
        var plain = FixtureRefunds.notification(FixtureRefunds.order(jdbc, r.refundNo(), "CLOSED"));
        return refundNotifyTx.driveTerminalState(r.refundNo(), plain, "REFUND.CLOSED");
    }

    @Test
    @DisplayName("★ CR23-007：经营概览净额扣除部分退款，与日结 netAmount 同口径")
    void partialRefundMustReduceNetRevenue() {
        Order order = paidOrder();
        FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "half refund", 6000L));

        java.time.LocalDate day = FixtureRefunds.SUCCESS_TIME.toLocalDate();
        jdbc.update("UPDATE `order` SET paid_at=? WHERE id=?", day.atTime(8,0), order.getId());
        AdminReportMapper.DayStat stat = reportMapper.dayOrderStat(
                day.atStartOfDay(), day.plusDays(1).atStartOfDay(), FixtureActors.reportScope(merchantId,70001L));
        assertEquals(6000L, stat.getPayAmount(), "净营业额应为 12000 − 6000（CR23-007）");
        // 与 T13 日结必须对得上：同日同单两个页面一个数
        assertEquals(FixtureActors.withAdmin(jdbc,()->dailySettleService.report(day.toString(), 70001L)).netAmount(),
                stat.getPayAmount(), "概览净额与日结净额同日应一致");
    }

    /* ==================== 7. CR25-004：分次退款末笔失败的状态重算 ==================== */

    @Test
    @DisplayName("★ CR25-004：分次退款最后一笔失败后，订单不得停在「全额已退」（审查复现用例移植）")
    void closedFinalRefundPreservesPartiallyPaidState() {
        Order order = paidOrder();
        FixtureActors.applyAndConfirmSuccess(jdbc,refundService,new RefundService.RefundRequest(order.getOrderNo(),null,"first",6000L));
        var last=FixtureActors.apply(jdbc,refundService,new RefundService.RefundRequest(order.getOrderNo(),null,"second",6000L));
        assertEquals(1,status(order),"Pending final refund must not mark the order fully refunded");
        assertEquals(1,pushClosed(last).processStatus());
        assertEquals(1,status(order));
        assertEquals(6000L,channelRefundedSum(order.getId()));
    }

    @Test
    @DisplayName("★ CR25-004：末笔失败冲正保留成功退款的划菜与行账本，订单回到可退款态，剩余款可继续退")
    void closedFinalRefundKeepsSurvivingMarksAndRemainsRefundable() {
        Order order = paidOrder();
        OrderItem item = parentItem(order.getId());
        Long kitchenOrderId = jdbc.queryForObject(
                "SELECT id FROM kitchen_order WHERE order_id = ?", Long.class, order.getId());
        int kitchenBefore = kitchenStatus(kitchenOrderId);
        assertEquals(0, kitchenBefore, "已支付但未接单的厨房单为待接单；本用例未执行接单动作");
        long sessionBefore = sessionTotal();

        // 第一笔：按行退 1 份（4000）成功 —— 划掉 1 份厨房菜、行账本记 1 份
        RefundService.RefundResult first = FixtureActors.applyAndConfirmSuccess(jdbc, refundService, new RefundService.RefundRequest(
                order.getOrderNo(), List.of(new RefundService.RefundLine(item.getId(), 1)), "first", null));
        assertEquals(4000L, first.refundAmount());
        assertEquals(1, status(order));
        assertEquals(1, kitchenRefundedQty(kitchenOrderId), "第一笔成功退款划掉 1 份");
        long balanceAfterFirst = account().getBalance();
        long giftAfterFirst = account().getGiftBalance();

        // 第二笔：余下整单退（8000）只受理，成功的第一笔事实保持
        RefundService.RefundResult last = FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "second", null));
        assertEquals(8000L, last.refundAmount());
        assertEquals(1, status(order));
        assertEquals(kitchenBefore, kitchenStatus(kitchenOrderId), "待确认末笔不取消厨房单");
        assertEquals(1, kitchenRefundedQty(kitchenOrderId));

        // 末笔收到 CLOSED 失败终态
        assertEquals(1, pushClosed(last).processStatus());

        assertAll(
                () -> assertEquals(1, status(order),
                        "仍有 4000 成功退款（<12000），订单应回到已支付而不是卡在已退款"),
                () -> assertEquals(4000L, refundOrderMapper.sumRefunded(order.getOrderNo()),
                        "净退款 = 第一笔 4000"),
                () -> assertEquals(kitchenBefore, kitchenStatus(kitchenOrderId), "CLOSED未成功退款保持原厨房状态"),
                () -> assertEquals(1, kitchenRefundedQty(kitchenOrderId),
                        "关闭未成功退款不能清掉第一笔成功退款划掉的 1 份 —— 那份钱已真退给顾客"),
                () -> assertEquals(1, orderItemMapper.selectById(item.getId()).getRefundQty(),
                        "行已退份数回到第一笔的 1"),
                () -> assertEquals(4000L, orderItemMapper.selectById(item.getId()).getRefundedAmount().longValue(),
                        "行已退金额回到第一笔的 4000"),
                () -> assertEquals(balanceAfterFirst, account().getBalance().longValue(),
                        "储值本金回到第一笔退款后的值"),
                () -> assertEquals(giftAfterFirst, account().getGiftBalance().longValue(),
                        "赠送金回到第一笔退款后的值"),
                () -> assertEquals(sessionBefore - 4000L, sessionTotal(), "会话金额只扣成功退款"),
                () -> assertEquals(4000L, channelRefundedSum(order.getId()),
                        "渠道已退合计必须等于成功退款合计"));
        assertStoredLedgerBalanced();

        // 剩余 8000 必须能走正常退款入口退清（失败单不占额度）
        RefundService.RefundResult again = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "retry remainder", null));
        assertEquals(8000L, again.refundAmount(), "可退额 = 实付 − 成功退款，不受失败单影响");
        assertEquals(6, status(order), "剩余退清后进入已退款");
        assertEquals(3, kitchenStatus(kitchenOrderId), "再次全退应再次取消厨房单");
        assertEquals(3, orderItemMapper.selectById(item.getId()).getRefundQty(), "行已退份数恰为 3");
        assertEquals(PAY_TOTAL, channelRefundedSum(order.getId()), "渠道已退合计 = 实付");
        assertStoredLedgerBalanced();
    }

    @Test
    @DisplayName("★ CR25-004：乱序失败回调 + 重复回调 —— 储值/积分/会话/渠道/行级数量全部守恒")
    void outOfOrderAndDuplicateClosedCallbacksConservePendingAssets() {
        Order order = paidOrder();
        OrderItem item = parentItem(order.getId());
        Long kitchenOrderId = jdbc.queryForObject(
                "SELECT id FROM kitchen_order WHERE order_id = ?", Long.class, order.getId());
        int kitchenBefore = kitchenStatus(kitchenOrderId);
        assertEquals(0, kitchenBefore, "已支付但未接单的厨房单为待接单；本用例未执行接单动作");
        long sessionBefore = sessionTotal();
        long earned = pointService.earnedOf(order.getOrderNo());
        assertTrue(earned > 0, "微信实付应产生消费积分");

        // 三笔人工金额退款各4000占满额度，尚未成功，不变更任何已付事实
        RefundService.RefundResult r1 = FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "r1", 4000L));
        RefundService.RefundResult r2 = FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "r2", 4000L));
        RefundService.RefundResult r3 = FixtureActors.apply(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "r3", 4000L));
        assertEquals(1, status(order));
        assertEquals(kitchenBefore, kitchenStatus(kitchenOrderId));
        assertEquals(0L, channelRefundedSum(order.getId()));
        assertEquals(earned, pointService.balanceOf(MEMBER), "未确认退款不得回收积分");

        // 乱序：中间那笔先关闭，其余两笔仍待确认
        assertEquals(1, pushClosed(r2).processStatus());
        assertEquals(1, status(order), "成功合计为0，订单保持已支付");
        assertEquals(0L, refundOrderMapper.sumRefunded(order.getOrderNo()));
        assertEquals(kitchenBefore, kitchenStatus(kitchenOrderId), "CLOSED不改变原厨房状态");
        assertEquals(0, kitchenRefundedQty(kitchenOrderId), "人工金额退款不划菜，未成功退款的划菜始终为 0");
        assertEquals(0L, channelRefundedSum(order.getId()), "渠道已退合计保持0");
        long balanceAfterR2Fail = account().getBalance();
        long giftAfterR2Fail = account().getGiftBalance();
        long pointsAfterR2Fail = pointService.balanceOf(MEMBER);

        // 重复回调：同一笔失败重推必须按重复忽略，不得二次冲正
        var dup = pushClosed(r2);
        assertEquals(com.dining.saas.module.pay.notify.NotifyGateway.P_DUP, dup.processStatus(),
                "重复失败回调应被识别为重复通知");
        assertEquals(balanceAfterR2Fail, account().getBalance().longValue(), "重复回调不得再次加回储值本金");
        assertEquals(giftAfterR2Fail, account().getGiftBalance().longValue(), "重复回调不得再次加回赠送金");
        assertEquals(pointsAfterR2Fail, pointService.balanceOf(MEMBER), "重复回调不得再次恢复积分");
        assertEquals(0L, channelRefundedSum(order.getId()), "重复回调不得改变渠道已退额");
        assertEquals(0L, refundOrderMapper.sumRefunded(order.getOrderNo()));
        assertEquals(1, status(order));

        // 余下两笔也先后失败（r3 再 r1）：订单已是 1，不应再被改动
        assertEquals(1,pushClosed(r3).processStatus());
        assertEquals(1, status(order));
        assertEquals(0L, refundOrderMapper.sumRefunded(order.getOrderNo()));
        assertEquals(1,pushClosed(r1).processStatus());

        assertAll(
                () -> assertEquals(1, status(order)),
                () -> assertEquals(0L, refundOrderMapper.sumRefunded(order.getOrderNo())),
                () -> assertEquals(0L, account().getBalance().longValue(), "全部退款失败：储值本金回到支付后的 0"),
                () -> assertEquals(0L, account().getGiftBalance().longValue(), "赠送金回到支付后的 0"),
                () -> assertEquals(earned, pointService.balanceOf(MEMBER), "消费获得积分按实际收回量全部恢复"),
                () -> assertEquals(sessionBefore, sessionTotal(), "会话累计金额回到退款前"),
                () -> assertEquals(0L, channelRefundedSum(order.getId()), "渠道已退额全部回退"),
                () -> assertEquals(0, orderItemMapper.selectById(item.getId()).getRefundQty(),
                        "人工金额路径不碰行，行已退份数始终为 0"),
                () -> assertEquals(kitchenBefore, kitchenStatus(kitchenOrderId), "厨房单保持退款前的待接单状态"),
                () -> assertEquals(0, kitchenRefundedQty(kitchenOrderId)));
        assertStoredLedgerBalanced();

        // 失败单不占额度：重新申请整单并可信确认后仍可正常退清
        RefundService.RefundResult again = FixtureActors.applyAndConfirmSuccess(jdbc, refundService,
                new RefundService.RefundRequest(order.getOrderNo(), null, "again", PAY_TOTAL));
        assertEquals(PAY_TOTAL, again.refundAmount());
        assertEquals(6, status(order));
        assertEquals(3, kitchenStatus(kitchenOrderId));
        assertEquals(PAY_TOTAL, channelRefundedSum(order.getId()));
        assertStoredLedgerBalanced();
    }

    private int kitchenStatus(Long kitchenOrderId) {
        return jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id = ?",
                Integer.class, kitchenOrderId);
    }

    private int kitchenRefundedQty(Long kitchenOrderId) {
        return jdbc.queryForObject(
                "SELECT IFNULL(SUM(refunded_qty),0) FROM kitchen_order_item WHERE kitchen_order_id = ?",
                Integer.class, kitchenOrderId);
    }

    private long sessionTotal() {
        return jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE id = ?",
                Long.class, SESSION_ID);
    }

    /** 渠道已退合计：任何终态下都必须等于成功退款单的 refund_amount 合计 */
    private long channelRefundedSum(Long orderId) {
        return jdbc.queryForObject(
                "SELECT IFNULL(SUM(refunded_amount),0) FROM order_payment WHERE order_id = ?",
                Long.class, orderId);
    }

    /** 日结恒等式：期初 + 流水合计 == 当前余额（冲正负流水也必须入账） */
    private void assertStoredLedgerBalanced() {
        StoredAccount acc = account();
        assertEquals(PRINCIPAL + storedFlowMapper.sumAmount(merchantId, MEMBER, 1),
                acc.getBalance().longValue(), "本金对账不平");
        assertEquals(GIFT + storedFlowMapper.sumAmount(merchantId, MEMBER, 2),
                acc.getGiftBalance().longValue(), "赠送金对账不平");
    }

    private List<OrderItem> parentItems(Long orderId) {
        return orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId)
                        .isNull(OrderItem::getParentItemId)
                        .orderByAsc(OrderItem::getSort));
    }

    private OrderService.CreateRequest req(int qty) {
        return new OrderService.CreateRequest(70001L, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, qty)), 0L, true, null);
    }

    private OrderItem parentItem(Long orderId) {
        return orderItemMapper.selectList(
                        new LambdaQueryWrapper<OrderItem>()
                                .eq(OrderItem::getOrderId, orderId)
                                .isNull(OrderItem::getParentItemId))
                .get(0);
    }

    private StoredAccount account() {
        return storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, MEMBER));
    }

    private int status(Order order) {
        return jdbc.queryForObject("SELECT status FROM `order` WHERE id = ?",
                Integer.class, order.getId());
    }

    /** CR-C11-01 夹具：当日限量已售份数 */
    private int soldQty() {
        return jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id = ?",
                Integer.class, SKU_A);
    }

    /** CR-C11-01 夹具：占用快照已退款累计 */
    private int occupationRefunded() {
        return jdbc.queryForObject(
                "SELECT refunded_qty FROM order_sku_occupation WHERE sku_id = ?",
                Integer.class, SKU_A);
    }
}
