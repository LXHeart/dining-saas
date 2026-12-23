package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.job.OrderTimeoutJob;
import com.dining.saas.module.order.controller.MiniOrderController;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.report.mapper.DailySettleMapper;
import com.dining.saas.module.report.mapper.ShiftMapper;
import com.dining.saas.module.report.service.DailySettleService;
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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 结算守卫 —— 2026-10-25 审查三项（CR25-006 / CR25-009 / BUG-c7-04）的回归：
 *
 * <ol>
 *   <li><b>渠道行区分「冻结」与「支付完成」</b>（CR25-006）：组合支付建单时储值 / 积分渠道
 *       只是冻结 / 预占，不是收入；支付完成才置已付并写真实支付时间；取消把渠道行撤回。
 *       日结 / 交接班按「status>=1 + paid_at + 订单未取消」统计有效成交 ——
 *       待支付、取消、超时取消都不能计入收入，跨日支付记在支付日，部分退款收退两边都算；</li>
 *   <li><b>两种会话定位形态同一营业校验</b>（CR25-009）：顾客省掉 sessionNo 改传
 *       shopId/tableId/sessionId 不能绕过「打烊 / 停用不接单」；</li>
 *   <li><b>SKU 每日限量真正接进下单链</b>（BUG-c7-04）：建单事务内原子占用并落「占用快照」，
 *       超限按售罄拒绝并整单回滚；取消 / 退款一律<b>按快照回补</b> —— T08 改单
 *       （StaffOrderService.updateItems 整删整插明细、可改数量换 SKU、不动库存）之后
 *       也不与实际占用量脱钩：改大数量后取消不得多补，换 SKU 后原 SKU 归还、新 SKU
 *       不凭空回补；退款完成按行回补、累计不超占用量、跨日退款补回占用当天；
 *       最后一份两人同时抢只能成交一单。</li>
 * </ol>
 *
 * <p>夹具：单品 50 元（会员价 40）×3 = 应付 120 元，储值 30+5 元冻结、微信 85 元 ——
 * 与 OrderFlowTest / RefundFlowTest 同构，便于口径互验。
 */
@SpringBootTest
@DisplayName("结算守卫（渠道有效成交 / 营业状态同口径 / SKU 日限量）")
class OrderSettlementGuardTest {

    private static final String MERCHANT_NO = "T0032";

    private static final long SHOP = 87601L;
    private static final long TABLE_ID = 87602L;
    private static final long SESSION_ID = 87603L;
    private static final String SESSION_NO = "SN87603";

    /** 单品：50 元，会员价 40 元；带一条无规格 SKU（日限量挂在 SKU 上） */
    private static final long DISH_A = 87611L;
    private static final long SKU_A = 87612L;
    /** 同菜的第二个规格 —— T08 改单「换 SKU」回归用 */
    private static final long SKU_B = 87613L;
    /** DISH_A 的两个规格值：同 SKU 配不同规格 = 两条独立行（复审驳回①的触发形态） */
    private static final long SPEC_SPICY = 87614L;
    private static final long SPEC_LIGHT = 87615L;

    private static final long MEMBER = 87621L;
    private static final long STORED_ACCOUNT_ID = 87622L;
    private static final long PAY_CONFIG_ID = 87631L;
    private static final long SKU_STOCK_ID = 87641L;    // SKU_A 今日限量行
    private static final long SKU_STOCK_ID_B = 87642L;  // SKU_B 今日限量行
    private static final long SKU_STOCK_ID_Y = 87643L;  // SKU_A 昨日限量行（跨日退款）
    private static final long OPERATOR = 87699L;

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
    private StaffOrderService staffOrderService;
    @Autowired
    private OrderTimeoutJob orderTimeoutJob;
    @Autowired
    private MiniOrderController miniOrderController;
    @Autowired
    private DailySettleMapper dailySettleMapper;
    @Autowired
    private ShiftMapper shiftMapper;
    @Autowired
    private DailySettleService dailySettleService;
    @Autowired
    private com.dining.saas.module.pay.crypto.SecretCipher secretCipher;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '结算守卫测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // 上轮异常退出可能遗留固定 PK 的孤儿行（商户已不存在），先清扫
        jdbc.update("DELETE FROM order_sku_occupation WHERE merchant_id NOT IN (SELECT id FROM merchant)");
        jdbc.update("DELETE FROM sku_stock WHERE merchant_id NOT IN (SELECT id FROM merchant)");
        jdbc.update("DELETE FROM dish_spec WHERE merchant_id NOT IN (SELECT id FROM merchant)");
        jdbc.update("DELETE FROM sku WHERE merchant_id NOT IN (SELECT id FROM merchant)");

        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP, merchantId, "结算守卫门店");
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, SHOP, "T87602", "qrtk87602");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, SHOP, TABLE_ID, SESSION_NO);

        jdbc.update("UPDATE dining_table SET session_id=? WHERE id=? AND merchant_id=?", SESSION_ID, TABLE_ID, merchantId);

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, SHOP, "限量小龙虾", 5000L, 4000L);
        jdbc.update("INSERT INTO sku (id, merchant_id, dish_id, spec_signature, price_delta, status)"
                + " VALUES (?,?,?,'',0,1)", SKU_A, merchantId, DISH_A);
        jdbc.update("INSERT INTO sku (id, merchant_id, dish_id, spec_signature, price_delta, status)"
                + " VALUES (?,?,?,'large',0,1)", SKU_B, merchantId, DISH_A);
        jdbc.update("INSERT INTO dish_spec (id, merchant_id, dish_id, spec_group, spec_value,"
                        + " price_delta, sort, status) VALUES (?,?,?,?,?,0,0,1)",
                SPEC_SPICY, merchantId, DISH_A, "辣度", "加辣");
        jdbc.update("INSERT INTO dish_spec (id, merchant_id, dish_id, spec_group, spec_value,"
                        + " price_delta, sort, status) VALUES (?,?,?,?,?,0,1,1)",
                SPEC_LIGHT, merchantId, DISH_A, "口味", "少盐");

        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-settle-guard", "守卫顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", STORED_ACCOUNT_ID, merchantId, MEMBER, 3000L, 500L);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                PAY_CONFIG_ID, merchantId, "wxappid-guard", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(RsaKeyForTest.PRIVATE_KEY_PEM),
                "GUARDSERIAL0001", "guardtoken0001aaaaaaaaaaaaaaaa");

        loginAdmin();
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_sku_occupation WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM sku_stock WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish_spec WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM sku WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session_participant WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 1. CR25-006：渠道行与收入口径 ==================== */

    @Test
    @DisplayName("CR25-006：组合支付建单只是冻结 —— 渠道行待支付、无支付时间，不进任何收入统计")
    void pendingMixedOrderIsNotIncome() {
        Order o = orderService.create(mixedReq(3));
        assertEquals(0, o.getStatus());
        assertEquals(8500L, o.getWxpayAmount());

        List<Map<String, Object>> rows = paymentRows(o.getId());
        assertEquals(3, rows.size(), "微信 / 本金 / 赠送金三条渠道行");
        for (Map<String, Object> r : rows) {
            assertEquals(0, ((Number) r.get("status")).intValue(),
                    "建单时任何渠道都不能写成已付（储值只是冻结）：channel=" + r.get("pay_channel"));
            assertNull(r.get("paid_at"), "没支付就不能有支付时间：channel=" + r.get("pay_channel"));
        }

        assertEquals(0L, channelIncomeToday(), "日结渠道收入必须为 0");
        assertEquals(0L, shiftIncomeToday(), "交接班渠道收入必须为 0");
        assertEquals(0L, shiftMapper.countPaidOrders(startOfToday(), startOfTomorrow(), null, FixtureActors.reportScope(merchantId,SHOP)));
    }

    @Test
    @DisplayName("★ CR25-006：取消的组合支付订单不能被渠道收入报表计入（审查复现用例移植）")
    void review_cancelledMixedPaymentMustNotCountIncome() {
        Order o = orderService.create(mixedReq(3));
        orderService.cancel(o.getOrderNo());
        var day = LocalDate.now();
        var sum = dailySettleMapper.channelStat(day.atStartOfDay(), day.plusDays(1).atStartOfDay(), FixtureActors.reportScope(merchantId,SHOP))
                .stream().mapToLong(x -> x.getTotal()).sum();
        assertEquals(0L, sum);

        // 资产与渠道行同步撤销：储值回到期初，渠道行全部待支付
        assertStoredRestored();
        for (Map<String, Object> r : paymentRows(o.getId())) {
            assertEquals(0, ((Number) r.get("status")).intValue());
            assertNull(r.get("paid_at"));
        }
    }

    @Test
    @DisplayName("CR25-006：历史上被写成已付的冻结渠道行，取消时也必须撤回，报表不再计入")
    void legacyPaidChannelRowsAreRevertedOnCancel() {
        Order o = orderService.create(mixedReq(3));
        // 复现修复前的脏数据：待支付单的储值渠道被写成已付并带 paid_at
        jdbc.update("UPDATE order_payment SET status = 1, paid_at = NOW(3)"
                + " WHERE order_id = ? AND pay_channel IN (2,3)", o.getId());
        assertTrue(channelIncomeToday() > 0, "脏数据此刻确实会被算成收入（前提成立）");

        orderService.cancel(o.getOrderNo());

        assertEquals(0L, channelIncomeToday(), "取消必须把渠道行撤回待支付");
        assertEquals(0L, shiftIncomeToday());
        for (Map<String, Object> r : paymentRows(o.getId())) {
            assertEquals(0, ((Number) r.get("status")).intValue());
            assertNull(r.get("paid_at"));
        }
    }

    @Test
    @DisplayName("CR25-006：超时取消与会员取消同一路径 —— 解冻 + 渠道行撤回，收入为 0")
    void timeoutCancelIsNotIncome() {
        Order o = orderService.create(mixedReq(3));
        FixtureActors.prepay(jdbc, paymentService, o.getOrderNo());
        // 把支付窗口推回过去（支付单的过期时间才是准的，见 OrderTimeoutJob.deadlineOf）
        jdbc.update("UPDATE `order` SET created_at = ? WHERE order_no = ?",
                LocalDateTime.now().minusMinutes(16), o.getOrderNo());
        jdbc.update("UPDATE payment_order SET expire_at = ? WHERE order_no = ?",
                LocalDateTime.now().minusMinutes(1), o.getOrderNo());

        orderTimeoutJob.run();

        assertEquals(4, orderStatus(o.getOrderNo()), "超时单必须被取消");
        assertStoredRestored();
        assertEquals(0L, channelIncomeToday(), "超时取消的单不能计入收入");
        assertEquals(0L, shiftIncomeToday());
    }

    @Test
    @DisplayName("CR25-006：跨日支付记在支付日 —— 渠道 paid_at 是真实支付时间，不是建单时间")
    void crossDayPaymentCountsOnPaidDay() {
        Order o = orderService.create(mixedReq(3));
        LocalDate yesterday = LocalDate.now().minusDays(1);
        // 昨天中午下的单，今天才付
        jdbc.update("UPDATE `order` SET created_at = ? WHERE id = ?", yesterday.atTime(12, 0), o.getId());
        jdbc.update("UPDATE order_payment SET created_at = ? WHERE order_id = ?",
                yesterday.atTime(12, 0), o.getId());

        FixtureActors.prepay(jdbc, paymentService, o.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(o.getOrderNo()), "420000-cross-day");

        // 昨天：没有任何收入；今天：三渠道合计 = 实付 12000
        assertEquals(0L, sumChannel(yesterday), "建单日不是成交日");
        assertEquals(0L, dailySettleMapper.orderStat(yesterday.atStartOfDay(),
                LocalDate.now().atStartOfDay(), FixtureActors.reportScope(merchantId,SHOP)).getOrderCount());
        assertEquals(12000L, channelIncomeToday(), "支付日按真实支付时间计入全部渠道");
        assertEquals(12000L, shiftIncomeToday());
        assertEquals(1L, shiftMapper.countPaidOrders(startOfToday(), startOfTomorrow(), null, FixtureActors.reportScope(merchantId,SHOP)));

        for (Map<String, Object> r : paymentRows(o.getId())) {
            assertEquals(1, ((Number) r.get("status")).intValue());
            LocalDateTime paidAt = toLocalDateTime(r.get("paid_at"));
            assertNotNull(paidAt);
            assertEquals(LocalDate.now(), paidAt.toLocalDate(), "渠道支付时间必须是支付那一刻");
        }
        // 日结：订单汇总与渠道汇总同日对得上
        DailySettleService.ReportResult report = FixtureActors.withAdmin(jdbc,()->dailySettleService.report(LocalDate.now().toString(), SHOP));
        assertEquals(12000L, report.payAmount());
        assertEquals("OK", report.checkResult(), "Σ渠道 == Σ实付 必须守恒");
    }

    @Test
    @DisplayName("CR25-006：部分退款 —— 收过的钱仍算收入，退款单独计，净额 = 收 − 退，守恒 OK")
    void partialRefundKeepsIncomeAndCountsRefundSeparately() {
        Order o = paidMixedOrder();
        assertEquals(12000L, channelIncomeToday());

        FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(o.getOrderNo(), null, "退一半", 6000L));

        assertEquals(12000L, channelIncomeToday(), "部分退款不抹掉已收款，退款另算");
        LocalDate today = LocalDate.now();
        assertEquals(6000L, dailySettleMapper.refundStat(today.atStartOfDay(),
                today.plusDays(1).atStartOfDay(), FixtureActors.reportScope(merchantId,SHOP)).getRefundAmount());
        DailySettleService.ReportResult report = FixtureActors.withAdmin(jdbc,()->dailySettleService.report(today.toString(), SHOP));
        assertEquals(6000L, report.netAmount(), "净额 = 12000 − 6000");
        assertEquals("OK", report.checkResult());
        // 渠道行进入部分退款态（>=1），paid_at 不变仍计入
        for (Map<String, Object> r : paymentRows(o.getId())) {
            assertTrue(((Number) r.get("status")).intValue() >= 1);
            assertNotNull(r.get("paid_at"));
        }
    }

    /* ==================== 2. CR25-009：两种会话形态同一营业校验 ==================== */

    @Test
    @DisplayName("CR25-009：打烊后 sessionNo 形态被拒")
    void closedShopRejectsSessionNoForm() {
        jdbc.update("UPDATE shop SET business_status = 0 WHERE id = ?", SHOP);
        BizException e = assertThrows(BizException.class,
                () -> orderService.create(OrderService.CreateRequest.forMini(SESSION_NO, MEMBER,
                        List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null, null)));
        assertTrue(e.getMessage().contains("打烊"), "实际：" + e.getMessage());
        assertEquals(0L, orderCount());
    }

    @Test
    @DisplayName("★ CR25-009：顾客经 MiniOrderController 传显式 shopId/tableId/sessionId 不能绕过打烊校验（审查复现用例移植）")
    void review_explicitIdsMustRespectClosedShop() {
        jdbc.update("UPDATE shop SET business_status = 0 WHERE id = ?", SHOP);
        loginMember();
        withHeader("review-closed-shop");
        assertThrows(BizException.class, () -> miniOrderController.create(explicitIdsReq()));
        assertEquals(0L, orderCount(), "被拒的单不能落库");
    }

    @Test
    @DisplayName("CR25-009：门店停用时显式三元组同样被拒（sessionNo 分支早已如此）")
    void disabledShopRejectsExplicitIds() {
        jdbc.update("UPDATE shop SET status = 0 WHERE id = ?", SHOP);
        BizException e = assertThrows(BizException.class, () -> orderService.create(explicitIdsReq()));
        assertTrue(e.getMessage().contains("停用"), "实际：" + e.getMessage());
    }

    @Test
    @DisplayName("CR25-009：营业中两种形态都能下单，且金额完全一致（校验收紧不误伤正常单）")
    void openShopAcceptsBothFormsIdentically() {
        Order byIds = orderService.create(explicitIdsReq());
        Order bySessionNo = orderService.create(OrderService.CreateRequest.forMini(SESSION_NO, MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null, null));
        assertEquals(byIds.getPayAmount(), bySessionNo.getPayAmount());
        assertEquals(SHOP, byIds.getShopId());
        assertEquals(SHOP, bySessionNo.getShopId());
        assertEquals(SESSION_ID, bySessionNo.getSessionId());
    }

    /* ==================== 3. BUG-c7-04：SKU 每日限量 ==================== */

    @Test
    @DisplayName("★ BUG-c7-04：配了日限量的 SKU 下单即扣减，超限按售罄拒绝且不落单")
    void dailyLimitIsOccupiedOnCreateAndRejectsOverSell() {
        setTodayLimit(2);

        Order first = orderService.create(skuReq(1));
        assertEquals(1, soldToday(), "下单必须占用当日限量");
        assertNotNull(first.getOrderNo());

        BizException e = assertThrows(BizException.class, () -> orderService.create(skuReq(2)));
        assertEquals(3002, e.getCode(), "剩 1 份要 2 份：按售罄（3002）拒绝");
        assertEquals(1, soldToday(), "被拒的请求一份都不能占");
        assertEquals(1L, orderCount(), "被拒的单不能落库");

        // 剩下的 1 份仍可卖
        orderService.create(skuReq(1));
        assertEquals(2, soldToday());
        assertEquals(3002, assertThrows(BizException.class,
                () -> orderService.create(skuReq(1))).getCode(), "卖完自动售罄");
    }

    @Test
    @DisplayName("BUG-c7-04：占用与订单同一事务 —— 后续步骤失败时占用随整单回滚")
    void occupationRollsBackWithOrderTransaction() {
        setTodayLimit(5);
        // IF-PRE-01: MEMBER 需要微信配置；可信 ADMIN 现金入口已允许无配置建单。
        loginMember();
        FixtureActors.bindMember(jdbc,merchantId,SESSION_NO,MEMBER);
        // MEMBER 建单会在占用库存之后被支付配置守卫拒绝
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);

        assertEquals(3009, assertThrows(BizException.class, () -> orderService.create(skuReq(2))).getCode());

        assertEquals(0, soldToday(), "订单没成，占用必须一起回滚，不能留下幻影占用");
        assertEquals(0L, orderCount());
    }

    @Test
    @DisplayName("BUG-c7-04：取消回补当日限量，且只回补一次（第二次取消被 CAS 拒绝）")
    void cancelRestocksExactlyOnce() {
        setTodayLimit(2);
        Order o = orderService.create(skuReq(2));
        assertEquals(2, soldToday());
        assertEquals(1, occupationRows(o.getId()), "占用必须同步落快照 —— 回补的唯一依据");

        orderService.cancel(o.getOrderNo());
        assertEquals(0, soldToday(), "取消必须把占用的份数还回去");
        assertEquals(0, occupationRows(o.getId()),
                "回补后快照必须删除：迟到路径（补偿退款等）不可能再补第二次");

        assertThrows(BizException.class, () -> orderService.cancel(o.getOrderNo()), "重复取消必须被拒");
        assertEquals(0, soldToday(), "回补只做一次，不能减成负数");

        // 回补后的份数能被再次售出
        orderService.create(skuReq(2));
        assertEquals(2, soldToday());
    }

    @Test
    @DisplayName("AC-PRE-09: 已售满时2→5改单被拒，原占用取消只回补2份")
    void updateItemsQtyInflationThenCancelMustNotOverRestock() {
        setTodayLimit(10);
        // 店员单占用 2 份（占用快照 qty=2）
        StaffOrderService.CreateResult staff = staffOrderService.create(
                new StaffOrderService.CreateRequest(SESSION_NO,
                        List.of(new StaffOrderService.StaffLine(DISH_A, SKU_A, 2)), "复核-改大"));
        assertEquals(2, soldToday());

        // 其他顾客把当日余量买满（sold=10）：之后任何虚增回补都能直接挤出超卖
        orderService.create(skuReq(8));
        assertEquals(10, soldToday());

        // IF-PRE-04: 已售满时新增3份必须拒绝，不能允许已知的无占用改单。
        assertEquals(3002, assertThrows(BizException.class, () -> staffOrderService.updateItems(orderIdOf(staff.orderNo()),
                new StaffOrderService.UpdateItemsRequest(
                        List.of(new StaffOrderService.StaffLine(DISH_A, SKU_A, 5)), "改大数量"))).getCode());
        assertEquals(2, jdbc.queryForObject("SELECT qty FROM order_item WHERE order_id=? AND parent_item_id IS NULL", Integer.class, orderIdOf(staff.orderNo())));

        orderService.cancel(staff.orderNo());
        assertEquals(8, soldToday(),
                "只归还实际占用的 2 份 —— 按改单后现值回补会还 5 份，当日就能超卖");
        assertEquals(0, occupationRows(orderIdOf(staff.orderNo())));

        // 复核示例的攻击链在此被掐断：当日真实成交上限仍是 total_qty=10
        // （旧口径：回补 5 → sold=5 → 再卖 5 → 实售 13 > 10）
        orderService.create(skuReq(2));
        assertEquals(10, soldToday());
        assertEquals(3002, assertThrows(BizException.class,
                () -> orderService.create(skuReq(1))).getCode(), "当日总成交不能超过限量");
    }

    @Test
    @DisplayName("AC-PRE-10: 换入SKU余量不足时完整回滚，取消仍只释放原SKU")
    void updateItemsSkuSwapMustNotLeakOrPhantomRestock() {
        setTodayLimit(10);
        insertStock(SKU_STOCK_ID_B, SKU_B, LocalDate.now(), 5, 0);

        // 店员单占用 SKU_A×2；另一张真实订单占用 SKU_B×3
        StaffOrderService.CreateResult staff = staffOrderService.create(
                new StaffOrderService.CreateRequest(SESSION_NO,
                        List.of(new StaffOrderService.StaffLine(DISH_A, SKU_A, 2)), "复核-换SKU"));
        orderService.create(skuReqB(3));
        assertEquals(2, soldToday());
        assertEquals(3, soldTodayB());

        // B剩余2份，A×2→B×3必须拒绝并保持原A占用。
        assertEquals(3002, assertThrows(BizException.class, () -> staffOrderService.updateItems(orderIdOf(staff.orderNo()),
                new StaffOrderService.UpdateItemsRequest(
                        List.of(new StaffOrderService.StaffLine(DISH_A, SKU_B, 3)), "换规格"))).getCode());
        assertEquals(2, soldToday());
        assertEquals(3, soldTodayB());

        orderService.cancel(staff.orderNo());
        assertEquals(0, soldToday(), "原 SKU 的占用必须随取消归还，不能永久泄漏");
        assertEquals(3, soldTodayB(),
                "换入的 SKU 没有这张单的占用量，不能凭空回补（回补会放超 B 的当日限量）");

        // 双向验证：A 的占用归还后整份限量都能再卖；B 的真实余量只剩 2（sold 3 / total 5）
        orderService.create(skuReq(10));
        assertEquals(10, soldToday());
        orderService.create(skuReqB(2));
        assertEquals(5, soldTodayB());
        assertEquals(3002, assertThrows(BizException.class,
                () -> orderService.create(skuReqB(1))).getCode(), "B 的当日成交不能超过 5");
    }

    @Test
    @DisplayName("★ BUG-c7-04（复审驳回①）：同单同 SKU 不同规格两行 —— 按 SKU 聚合占用一次，正常成交不撞快照唯一键")
    void sameSkuDifferentSpecLinesOccupyOnceAggregated() {
        setTodayLimit(4);
        // 购物车真实形态（合并键 dishId|skuId|specIds，小程序 cart.js 同款行键）：
        // 同一 SKU 配不同规格修饰是两条独立行 —— 逐行落快照会撞 uk_merchant_order_sku，
        // 下单直接 DuplicateKeyException（上一版引入的回归形态）
        Order o = orderService.create(new OrderService.CreateRequest(SHOP, TABLE_ID, SESSION_ID,
                MEMBER, List.of(
                        new OrderService.Line(DISH_A, SKU_A, List.of(SPEC_SPICY), 1),
                        new OrderService.Line(DISH_A, SKU_A, List.of(SPEC_LIGHT), 2)),
                0L, false, null));
        assertEquals(3, soldToday(), "两行按 SKU 聚合一次占用 1+2");
        assertEquals(1, occupationRows(o.getId()), "每单每 SKU 只落一行快照（不撞唯一键）");
        assertEquals(3, jdbc.queryForObject(
                "SELECT qty FROM order_sku_occupation WHERE order_id = ?",
                Integer.class, o.getId()), "快照份数 = 两行合计");

        // 两行分头不超、合计超限：聚合后同样按售罄整单拒绝
        assertEquals(3002, assertThrows(BizException.class,
                () -> orderService.create(new OrderService.CreateRequest(SHOP, TABLE_ID, SESSION_ID,
                        MEMBER, List.of(
                                new OrderService.Line(DISH_A, SKU_A, List.of(SPEC_SPICY), 2),
                                new OrderService.Line(DISH_A, SKU_A, List.of(SPEC_LIGHT), 2)),
                        0L, false, null))).getCode(), "剩 1 份聚合要 4 份：按售罄拒绝");
        assertEquals(3, soldToday(), "被拒的请求不能占用");
        assertEquals(1L, orderCount());

        // 取消按聚合快照整体归还（= 两行合计占用量）
        orderService.cancel(o.getOrderNo());
        assertEquals(0, soldToday());
    }

    @Test
    @DisplayName("BUG-c7-04：未配限量的 SKU 不受影响（不限量，也不凭空建库存行）")
    void noLimitConfiguredMeansUnlimited() {
        orderService.create(skuReq(5));
        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sku_stock WHERE sku_id = ?", Long.class, SKU_A));
    }

    @Test
    @DisplayName("★ BUG-c7-04：最后一份两人同时下单，只能成交一单")
    void concurrentLastUnitOnlyOneOrderWins() throws Exception {
        setTodayLimit(1);

        AtomicInteger ok = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        AtomicReference<Throwable> unexpected = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = List.of(
                    pool.submit(() -> tryCreate(ok, soldOut, unexpected, ready)),
                    pool.submit(() -> tryCreate(ok, soldOut, unexpected, ready)));
            futures.get(0).get(30, TimeUnit.SECONDS);
            futures.get(1).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertNull(unexpected.get(), "失败方必须是售罄拒绝，不能是其他异常: " + unexpected.get());
        assertEquals(1, ok.get(), "恰好一单成交");
        assertEquals(1, soldOut.get(), "另一单按售罄拒绝");
        assertEquals(1, soldToday(), "sold_qty 不能超过 total_qty");
        assertEquals(1L, orderCount(), "库里只能有一张订单");
    }

    @Test
    @DisplayName("★ BUG-c7-04（复核驳回②）：按行退款完成即回补当日限量，累计回补不超过占用量")
    void refundRestocksOccupiedDailyLimitPerLine() {
        setTodayLimit(4);
        Order o = orderService.create(skuReq(3));
        FixtureActors.prepay(jdbc, paymentService, o.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(o.getOrderNo()), "420000-refund-restock");
        assertEquals(3, soldToday());
        Long itemId = jdbc.queryForObject(
                "SELECT id FROM order_item WHERE order_id = ?", Long.class, o.getId());

        FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(o.getOrderNo(),
                List.of(new RefundService.RefundLine(itemId, 1)), "退 1 份", null));
        assertEquals(2, soldToday(), "退款完成必须按退掉份数回补当日限量");

        FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(o.getOrderNo(),
                List.of(new RefundService.RefundLine(itemId, 2)), "再退 2 份", null));
        assertEquals(0, soldToday(), "累计回补恰好等于占用量 3");

        // 行内份额已退完：第三笔按行退款被拒，不能带动任何回补
        assertThrows(BizException.class, () -> FixtureActors.apply(jdbc, refundService, 
                new RefundService.RefundRequest(o.getOrderNo(),
                        List.of(new RefundService.RefundLine(itemId, 1)), "超退", null)));
        assertEquals(0, soldToday(), "被拒的退款一份都不能回补");

        // 回补出的可售量精确等于占用量：total=4 还能卖 4 份，第 5 份售罄
        orderService.create(skuReq(4));
        assertEquals(4, soldToday());
        assertEquals(3002, assertThrows(BizException.class,
                () -> orderService.create(skuReq(1))).getCode(), "回补不得放大当日可售量");
    }

    @Test
    @DisplayName("★ BUG-c7-04（复核驳回②）：跨日退款按占用快照的 stock_date 补回占用当天，不碰今天")
    void crossDayRefundRestocksOnOccupationDay() {
        setTodayLimit(3);
        Order o = orderService.create(skuReq(3));
        FixtureActors.prepay(jdbc, paymentService, o.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(o.getOrderNo()), "420000-cross-day-refund");
        assertEquals(3, soldToday());

        // 模拟「昨天下的单、今天退」：占用快照挪回昨天，昨天行铺成已售 3，今天行还原
        LocalDate yesterday = LocalDate.now().minusDays(1);
        jdbc.update("UPDATE order_sku_occupation SET stock_date = ? WHERE order_id = ?",
                yesterday, o.getId());
        insertStock(SKU_STOCK_ID_Y, SKU_A, yesterday, 3, 3);
        jdbc.update("UPDATE sku_stock SET sold_qty = 0 WHERE id = ?", SKU_STOCK_ID);

        // 今天另有真实订单占用 2 份（今天行与昨天行互不相干）
        orderService.create(skuReq(2));
        assertEquals(2, soldToday());

        // 今天全额退款：回补必须落在占用发生的那一天（快照 stock_date）
        FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(o.getOrderNo(), null, "隔日整单退", null));
        assertEquals(0, soldOf(SKU_A, yesterday), "回补落在占用发生的昨天");
        assertEquals(2, soldToday(), "今天的限量行不能被隔日退款碰 —— 补错天会虚增今日可售");
    }

    private void tryCreate(AtomicInteger ok, AtomicInteger soldOut,
                           AtomicReference<Throwable> unexpected, CountDownLatch ready) {
        TenantContext.setTenantId(merchantId);
        try {
            ready.countDown();
            ready.await();
            orderService.create(skuReq(1));
            ok.incrementAndGet();
        } catch (BizException e) {
            if (e.getCode() == 3002) {
                soldOut.incrementAndGet();
            } else {
                unexpected.compareAndSet(null, e);
            }
        } catch (Throwable t) {
            unexpected.compareAndSet(null, t);
        } finally {
            TenantContext.clear();
        }
    }

    /* ==================== helpers ==================== */

    /** DISH_A×qty，用储值（30+5 元冻结）、剩余微信 —— 组合支付 */
    private OrderService.CreateRequest mixedReq(int qty) {
        return new OrderService.CreateRequest(SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, qty)), 0L, true, null);
    }

    /** 带 SKU 的行（日限量按 SKU 计），全微信 */
    private OrderService.CreateRequest skuReq(int qty) {
        return new OrderService.CreateRequest(SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, SKU_A, null, qty)), 0L, false, null);
    }

    /** 带 SKU_B 的行（T08 换规格回归用），全微信 */
    private OrderService.CreateRequest skuReqB(int qty) {
        return new OrderService.CreateRequest(SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, SKU_B, null, qty)), 0L, false, null);
    }

    /** 顾客省掉 sessionNo、改传显式三元组（CR25-009 的绕过形态） */
    private OrderService.CreateRequest explicitIdsReq() {
        return new OrderService.CreateRequest(null, SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false, null, null);
    }

    private Order paidMixedOrder() {
        Order o = orderService.create(mixedReq(3));
        FixtureActors.prepay(jdbc, paymentService, o.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(o.getOrderNo()), "420000-guard-paid");
        return o;
    }

    private void setTodayLimit(int total) {
        insertStock(SKU_STOCK_ID, SKU_A, LocalDate.now(), total, 0);
    }

    private void insertStock(long stockId, long skuId, LocalDate date, int total, int sold) {
        jdbc.update("INSERT INTO sku_stock (id, merchant_id, sku_id, stock_date, total_qty, sold_qty, version)"
                + " VALUES (?,?,?,?,?,?,0)", stockId, merchantId, skuId, date, total, sold);
    }

    private int soldOf(long skuId, LocalDate date) {
        return jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id = ? AND stock_date = ?",
                Integer.class, skuId, date);
    }

    private int soldToday() {
        return soldOf(SKU_A, LocalDate.now());
    }

    private int soldTodayB() {
        return soldOf(SKU_B, LocalDate.now());
    }

    private long orderIdOf(String orderNo) {
        return jdbc.queryForObject("SELECT id FROM `order` WHERE order_no = ?", Long.class, orderNo);
    }

    private int occupationRows(Long orderId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM order_sku_occupation WHERE order_id = ?",
                Integer.class, orderId);
    }

    private long orderCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id = ?",
                Long.class, merchantId);
    }

    private int orderStatus(String orderNo) {
        return jdbc.queryForObject("SELECT status FROM `order` WHERE order_no = ?", Integer.class, orderNo);
    }

    private List<Map<String, Object>> paymentRows(Long orderId) {
        return jdbc.queryForList(
                "SELECT pay_channel, status, paid_at FROM order_payment WHERE order_id = ? ORDER BY pay_channel",
                orderId);
    }

    private long sumChannel(LocalDate day) {
        return dailySettleMapper.channelStat(day.atStartOfDay(), day.plusDays(1).atStartOfDay(), FixtureActors.reportScope(merchantId,SHOP))
                .stream().mapToLong(ShiftMapper.ChannelSum::getTotal).sum();
    }

    private long channelIncomeToday() {
        return sumChannel(LocalDate.now());
    }

    private long shiftIncomeToday() {
        return shiftMapper.incomeByChannel(startOfToday(), startOfTomorrow(), null, FixtureActors.reportScope(merchantId,SHOP))
                .stream().mapToLong(ShiftMapper.ChannelSum::getTotal).sum();
    }

    private LocalDateTime startOfToday() {
        return LocalDate.now().atStartOfDay();
    }

    private LocalDateTime startOfTomorrow() {
        return LocalDate.now().plusDays(1).atStartOfDay();
    }

    private void assertStoredRestored() {
        Map<String, Object> acc = jdbc.queryForMap(
                "SELECT balance, gift_balance, frozen_principal, frozen_gift FROM stored_account"
                        + " WHERE member_id = ?", MEMBER);
        assertEquals(3000L, ((Number) acc.get("balance")).longValue(), "本金必须原样退回");
        assertEquals(500L, ((Number) acc.get("gift_balance")).longValue(), "赠送金必须原样退回");
        assertEquals(0L, ((Number) acc.get("frozen_principal")).longValue());
        assertEquals(0L, ((Number) acc.get("frozen_gift")).longValue());
    }

    private static LocalDateTime toLocalDateTime(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (v instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        throw new IllegalStateException("unexpected paid_at type: " + v.getClass());
    }

    private void loginAdmin() {
        FixtureActors.admin(jdbc,merchantId,OPERATOR);
    }

    private void loginMember() {
        CurrentUser member = new CurrentUser();
        member.setUserId(MEMBER);
        member.setTokenType(TokenType.MEMBER);
        member.setMerchantId(merchantId);
        UserContext.set(member);
    }

    private void withHeader(String idempotencyKey) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Idempotency-Key", idempotencyKey);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
}
