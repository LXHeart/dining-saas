package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.report.service.DailySettleService;
import com.dining.saas.module.report.service.ShiftService;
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

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 交接班（T12）与日结（T13）—— 两份报表同一套口径（order_payment + refund_order），
 * 互相对不上就是有一边算错了。钉住三件事：
 *
 * <ol>
 *   <li><b>班次窗口</b>：本班 = 该操作员上次交接时点 → 本次，首次交接从当天 0 点起；</li>
 *   <li><b>本人经手</b>：交接班只算该收银员经手的收款（created_by）与退款（operator_id），
 *       可选 shopId 再按门店切；顾客自助单/别人的单不进交接数字；</li>
 *   <li><b>收退款都算</b>：净收款 = 渠道收款合计 − 退款合计，只算收款净额必然虚高；</li>
 *   <li><b>日结守恒</b>：Σ渠道拆分 == Σ订单实付、原价 − 优惠 == 实付、退款 ≤ 实付，
 *       任何一条不平 checkResult 必须写差异描述而不是硬说 OK。</li>
 * </ol>
 *
 * <p>时间铺数刻意避开边界：交接班数据用「现在往前推 N 分钟」（永远落在
 * [上次交接, 本次) 窗口内），日结数据固定铺在昨天中午并显式传 date=昨天 ——
 * 两套窗口互不重叠，测试在一天中任何时刻运行结论都一致。
 */
@SpringBootTest
@DisplayName("交接班汇总（T12）与日结守恒（T13）")
class ShiftDailyReportTest {

    private static final String MERCHANT_NO = "T00D8";

    private static final long SHOP_A = 88101L;   // 交接班数据挂这家
    private static final long SHOP_B = 88102L;   // 日结（平账）数据
    private static final long SHOP_C = 88103L;   // 日结（故意不平）数据

    private static final long ORDER_1 = 88201L;  // 已支付 12000 = 微信8500+本金3000+积分500
    private static final long ORDER_2 = 88202L;  // 已支付 6800 全微信
    private static final long ORDER_3 = 88203L;  // 待支付（不入任何统计）
    private static final long ORDER_4 = 88204L;  // SHOP_B 昨日：10000 = 微信8000+赠送金2000
    private static final long ORDER_5 = 88205L;  // SHOP_C 昨日：实付5000 但渠道只铺4000（不平）

    private static final long REFUND_1 = 88301L; // 退 ORDER_2 6800
    private static final long REFUND_2 = 88302L; // 退 ORDER_4 3000
    private static final long CASHIER = 88401L;  // 收银操作员

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ShiftService shiftService;
    @Autowired
    private DailySettleService dailySettleService;

    private Long merchantId;
    private LocalDate yesterday;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '交接班日结测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP_A, merchantId, "交接班门店");
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP_B, merchantId, "日结门店");
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP_C, merchantId, "不平账门店");

        yesterday = LocalDate.now().minusDays(1);
        LocalDateTime noonYesterday = yesterday.atTime(12, 0);

        /* ---------- 交接班（T12）数据：相对时间，永远在 [上次交接, 本次) 内 ---------- */
        // 上次交接：90 分钟前（admin_operation_log 就是班次起点的留痕）
        jdbc.update("INSERT INTO admin_operation_log (id, merchant_id, user_id, module, action,"
                        + " target_type, target_id, created_at) VALUES (?,?,?,?,?,?,?,?)",
                88351L, merchantId, CASHIER, "shift", "handover", "admin_user", CASHIER,
                LocalDateTime.now().minusMinutes(90));

        // ORDER_1：60 分钟前支付，12000 = 微信 8500 + 本金 3000 + 积分 500
        insertPaidOrder(ORDER_1, SHOP_A, 12000L, 12000L,
                LocalDateTime.now().minusMinutes(60), CASHIER);
        insertPayment(88311L, ORDER_1, 1, 8500L, LocalDateTime.now().minusMinutes(60));
        insertPayment(88312L, ORDER_1, 2, 3000L, LocalDateTime.now().minusMinutes(60));
        insertPayment(88313L, ORDER_1, 4, 500L, LocalDateTime.now().minusMinutes(60));

        // ORDER_2：45 分钟前支付，6800 全微信
        insertPaidOrder(ORDER_2, SHOP_A, 6800L, 6800L,
                LocalDateTime.now().minusMinutes(45), CASHIER);
        insertPayment(88314L, ORDER_2, 1, 6800L, LocalDateTime.now().minusMinutes(45));

        // ORDER_3：待支付，任何统计都不该有它
        insertPendingOrder(ORDER_3, SHOP_A, 3000L, CASHIER);

        // REFUND_1：30 分钟前退掉 ORDER_2 的 6800
        insertRefund(REFUND_1, "O" + ORDER_2, 6800L, 6800L, 0L, LocalDateTime.now().minusMinutes(30), CASHIER);

        /* ---------- 日结（T13）数据：固定昨天中午，显式传 date 查询 ---------- */
        // ORDER_4：10000 = 微信 8000 + 赠送金 2000（守恒成立）
        insertPaidOrder(ORDER_4, SHOP_B, 10000L, 10000L, noonYesterday, null);
        insertPayment(88315L, ORDER_4, 1, 8000L, noonYesterday);
        insertPayment(88316L, ORDER_4, 3, 2000L, noonYesterday);
        insertRefund(REFUND_2, "O" + ORDER_4, 3000L, 2400L, 600L, noonYesterday.plusHours(1), null);

        // ORDER_5：实付 5000 但渠道只铺 4000（差 1000，故意不平）
        insertPaidOrder(ORDER_5, SHOP_C, 5000L, 5000L, noonYesterday, null);
        insertPayment(88317L, ORDER_5, 1, 4000L, noonYesterday);

        login(CASHIER);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        FixtureActors.cleanup(jdbc,merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM idempotent_record WHERE biz_type = 'shift:handover'");
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== T12 交接班 ==================== */

    @Test
    @DisplayName("旧交班在各店均明确拒绝且保留历史日志；日报仍可读")
    void legacyHandoverClosedWithoutNewLogs() {
        Long before = jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND module='shift'",Long.class,merchantId);
        for (Long shopId : new Long[]{null, SHOP_A, SHOP_B}) {
            BizException e=assertThrows(BizException.class, () -> shiftService.handover(new ShiftService.HandoverRequest(shopId,"核对")));
            assertEquals(3000,e.getCode());assertTrue(e.getMessage().contains("暂未开放"));
        }
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND module='shift'",Long.class,merchantId));
    }

    @Test
    @DisplayName("未登录不能交接班")
    void handoverRejectsWithoutLogin() {
        UserContext.clear();
        BizException e = assertThrows(BizException.class,
                () -> shiftService.handover(new ShiftService.HandoverRequest(null, "未登录")));
        assertEquals(2001, e.getCode());
    }

    /* ==================== T13 日结 ==================== */

    @Test
    @DisplayName("日结守恒：渠道拆分==实付、退款≤实付，checkResult=OK；不传 shopId 统计全部门店")
    void dailyReportChecksConservation() {
        DailySettleService.ReportResult r = dailySettleService.report(yesterday.toString(), SHOP_B);

        assertEquals(yesterday.toString(), r.date());
        assertEquals(1L, r.orderCount());
        assertEquals(10000L, r.originAmount());
        assertEquals(0L, r.discountAmount());
        assertEquals(10000L, r.payAmount());
        assertEquals(8000L, r.byChannel().wxpay());
        assertEquals(2000L, r.byChannel().storedGift(), "赠送金收款也要进渠道汇总");
        assertEquals(1L, r.refundCount());
        assertEquals(3000L, r.refundAmount());
        assertEquals(2400L, r.refundByChannel().wxpay());
        assertEquals(600L, r.refundByChannel().storedGift());
        assertEquals(5600L, r.netByChannel().wxpay());
        assertEquals(1400L, r.netByChannel().storedGift());
        assertEquals(7000L, r.netAmount());
        assertEquals(10000L, r.avgOrderAmount());
        assertEquals("OK", r.checkResult(), "守恒成立时 checkResult 必须是 OK");

        // 不传 shopId = 商户全部门店：SHOP_C 的不平单混入，checkResult 必须报警。
        // （交接班测试的铺数用的是"现在往前推"的相对时间，午夜前后可能也落进昨天窗口，
        //  但它们自身守恒，不影响"混入不平门店必须报警"这条断言。）
        DailySettleService.ReportResult all = dailySettleService.report(yesterday.toString(), null);
        assertTrue(all.orderCount() >= 2L);
        assertNotEquals("OK", all.checkResult(), "混入不平门店后，全店口径必须报差异");
    }

    @Test
    @DisplayName("渠道拆分合计≠订单实付时，checkResult 写差异描述而不是硬说 OK")
    void dailyReportDetectsImbalance() {
        DailySettleService.ReportResult r = dailySettleService.report(yesterday.toString(), SHOP_C);

        // SHOP_C：实付 5000，渠道只铺了 4000 —— 差 1000 必须被点名
        assertEquals(5000L, r.payAmount());
        assertTrue(r.checkResult().contains("渠道拆分合计"),
                "差异描述要指明是哪条恒等式不平，实际=" + r.checkResult());
        assertTrue(r.checkResult().contains("4000"));
        assertTrue(r.checkResult().contains("5000"));
    }

    @Test
    @DisplayName("date 格式非法返回 1000")
    void dailyReportRejectsBadDate() {
        BizException e = assertThrows(BizException.class,
                () -> dailySettleService.report("2026/10/13", null));
        assertEquals(1000, e.getCode());
    }

    /* ==================== helpers ==================== */

    /** IF-PRE-03: 订单快照与渠道流水需同时守恒；insertPayment 补齐订单的对应渠道。 */
    private void insertPaidOrder(long id, long shopId, long originAndPay, long payAmount,
                                 LocalDateTime paidAt, Long createdBy) {
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, order_no, status,"
                        + " origin_amount, discount_amount, point_amount, stored_principal_amount,"
                        + " stored_gift_amount, wxpay_amount, pay_amount, paid_at, created_by)"
                        + " VALUES (?,?,?,?,1,?,0,0,0,0,0,?,?,?)",
                id, merchantId, shopId, "O" + id, originAndPay, payAmount, paidAt, createdBy);
    }

    private void insertPendingOrder(long id, long shopId, long payAmount, Long createdBy) {
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, order_no, status,"
                        + " origin_amount, discount_amount, point_amount, stored_principal_amount,"
                        + " stored_gift_amount, wxpay_amount, pay_amount, created_by)"
                        + " VALUES (?,?,?,?,0,?,0,0,0,0,0,?,?)",
                id, merchantId, shopId, "O" + id, payAmount, payAmount, createdBy);
    }

    private void insertPayment(long id, long orderId, int channel, long amount,
                               LocalDateTime paidAt) {
        jdbc.update("INSERT INTO order_payment (id, merchant_id, order_id, pay_channel, amount,"
                        + " refunded_amount, status, paid_at) VALUES (?,?,?,?,?,0,1,?)",
                id, merchantId, orderId, channel, amount, paidAt);
        String column = switch (channel) {
            case 1 -> "wxpay_amount";
            case 2 -> "stored_principal_amount";
            case 3 -> "stored_gift_amount";
            case 4 -> "point_amount";
            default -> throw new IllegalArgumentException("Unexpected fixture channel " + channel);
        };
        jdbc.update("UPDATE `order` SET " + column + "=" + column + "+? WHERE id=?", amount, orderId);
    }

    private void insertRefund(long id, String orderNo, long refundAmount, long wxAmount, long giftAmount, LocalDateTime refundedAt,
                              Long operatorId) {
        jdbc.update("INSERT INTO refund_order (id, merchant_id, order_no, refund_no, payment_no,"
                        + " refund_amount, wxpay_amount, stored_principal_amount,"
                        + " stored_gift_amount, point_amount, status, operator_id, refunded_at)"
                        + " VALUES (?,?,?,?,?,?,?,0,?,0,1,?,?)",
                id, merchantId, orderNo, "R" + id, "P" + id, refundAmount, wxAmount, giftAmount, operatorId, refundedAt);
    }

    private void login(long userId) {
        FixtureActors.admin(jdbc,merchantId,userId);
    }
}
