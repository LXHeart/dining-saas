package com.dining.saas;

import com.dining.saas.module.platform.mapper.PlatformStatsMapper;
import com.dining.saas.module.report.mapper.AdminReportMapper;
import com.dining.saas.module.report.mapper.DailySettleMapper;
import com.dining.saas.security.ReportScope;
import com.dining.saas.security.ShopScope;
import com.dining.saas.security.TokenType;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * R-OPT-C-01 author regression: executes the production MyBatis annotations and ReportSql scopes
 * on private H2. Only DATE_FORMAT's date-label function is adapted; no SQL predicates are replaced.
 * No Spring server, external database, network, tenant interceptor or payment execution is involved.
 * This proves aggregation behavior, not MySQL transaction semantics or HTTP authorization.
 */
public class OptReportingCompensationTest {
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 3, 0, 0);
    private static final LocalDateTime TO = FROM.plusDays(1);
    private static final LocalDateTime NOON = FROM.plusHours(12);

    @Test void cancelledWechatCompensationHasNoFoodRevenueButKeepsChannelRefund() {
        cancelledCompensation(5000, 5000, "SYSTEM");
    }

    @Test void cancelledMixedPaymentCompensationHasNoFoodRevenueButKeepsChannelRefund() {
        // The order's 3000 stored balance was already released by cancellation; only 5000 WX arrived late.
        cancelledCompensation(8000, 5000, "SYSTEM");
    }

    @Test void legacyCancelledCompensationAlsoRequiresAnOriginalPaidFact() {
        cancelledCompensation(5000, 5000, null);
    }

    private void cancelledCompensation(long orderAmount, long wxAmount, String actorType) {
        try (Db db = new Db()) {
            db.order("cancelled", 1, 11, 101L, 4, orderAmount, null, wxAmount, 0);
            db.refund("cancelled", 1, wxAmount, NOON, 1, actorType, wxAmount, 0);
            assertAll(
                    () -> db.assertNet(1L, all(1), FROM, TO, 0, 0),
                    () -> db.assertNet(1L, all(1), FROM.minusDays(30), TO, 0, 0),
                    () -> db.assertNet(1L, all(1), LocalDateTime.of(2000, 1, 1, 0, 0), TO, 0, 0),
                    () -> assertEquals(0, db.admin.memberConsume(FROM, TO, all(1), "totalPayAmount", 0, 20).size()),
                    () -> assertEquals(1, db.channel.refundStat(FROM, TO, all(1)).getRefundCount()),
                    () -> assertEquals(wxAmount, db.channel.refundStat(FROM, TO, all(1)).getRefundAmount()),
                    () -> assertEquals(wxAmount, db.jdbc.queryForObject("SELECT SUM(wxpay_amount) FROM refund_order", Long.class)),
                    () -> assertNull(db.jdbc.queryForObject("SELECT paid_at FROM `order`", Timestamp.class)),
                    () -> assertEquals(4, db.jdbc.queryForObject("SELECT status FROM `order`", Integer.class)));
        }
    }

    @Test void ordinaryPartialRefundStillReducesFoodAndMemberConsumption() {
        try (Db db = new Db()) {
            db.order("partial", 1, 11, 101L, 5, 10000, NOON, 8000, 2000);
            db.refund("partial", 1, 2500, NOON.plusHours(1), 1, "ADMIN", 2000, 500);
            db.assertNet(1L, all(1), FROM, TO, 7500, 1);
            db.assertMember(all(1), 7500, 6000, 1500, 1);
            assertEquals(2500, db.channel.refundStat(FROM, TO, all(1)).getRefundAmount());
        }
    }

    @Test void ordinaryFullRefundRetainsOriginalIncomeAndNetsToZero() {
        try (Db db = new Db()) {
            db.order("full", 1, 11, 101L, 6, 10000, NOON, 10000, 0);
            db.refund("full", 1, 10000, NOON.plusHours(1), 1, "ADMIN", 10000, 0);
            db.assertNet(1L, all(1), FROM, TO, 0, 0);
            assertEquals(10000, db.admin.trendRows(FROM, TO, all(1)).get(0).getPayAmount());
            assertEquals(10000, db.admin.refundTrendRows(FROM, TO, all(1)).get(0).getRefundAmount());
        }
    }

    @Test void ordinaryCrossDayRefundKeepsNegativeCurrentDayAndOriginalPaymentDay() {
        try (Db db = new Db()) {
            db.order("yesterday", 1, 11, 101L, 6, 5000, NOON.minusDays(1), 5000, 0);
            db.refund("yesterday", 1, 5000, NOON, 1, "ADMIN", 5000, 0);
            db.assertNet(1L, all(1), FROM, TO, -5000, 0);
            db.assertNet(1L, all(1), FROM.minusDays(1), FROM, 5000, 0);
            db.assertNet(1L, all(1), FROM.minusDays(1), TO, 0, 0);
            var refundDay = db.admin.refundTrendRows(FROM.minusDays(1), TO, all(1));
            assertEquals(1, refundDay.size());
            assertEquals("2026-12-03", refundDay.get(0).getDate());
        }
    }

    @Test void pendingAndFailedRefundsDoNotReduceFoodRevenue() {
        try (Db db = new Db()) {
            db.order("pending", 1, 11, 101L, 1, 5000, NOON, 5000, 0);
            db.refund("pending", 1, 1000, NOON, 0, "ADMIN", 1000, 0);
            db.refund("pending", 1, 2000, NOON, 2, "ADMIN", 2000, 0);
            db.assertNet(1L, all(1), FROM, TO, 5000, 1);
            db.assertMember(all(1), 5000, 5000, 0, 1);
        }
    }

    @Test void refundWindowStillIncludesStartAndExcludesEnd() {
        try (Db db = new Db()) {
            db.order("old", 1, 11, 101L, 5, 10000, NOON.minusDays(2), 10000, 0);
            db.refund("old", 1, 500, FROM.minusSeconds(1), 1, "ADMIN", 500, 0);
            db.refund("old", 1, 1000, FROM, 1, "ADMIN", 1000, 0);
            db.refund("old", 1, 2000, TO, 1, "ADMIN", 2000, 0);
            db.assertNet(1L, all(1), FROM, TO, -1000, 0);
            assertEquals("2026-12-03", db.admin.refundTrendRows(FROM, TO, all(1)).get(0).getDate());
        }
    }

    @Test void sameMemberNormalConsumptionIsNotReducedByCancelledCompensation() {
        try (Db db = new Db()) {
            db.order("normal", 1, 11, 101L, 5, 10000, NOON, 8000, 2000);
            db.refund("normal", 1, 2500, NOON.plusHours(1), 1, "ADMIN", 2000, 500);
            db.order("cancelled", 1, 11, 101L, 4, 8000, null, 5000, 0);
            db.refund("cancelled", 1, 5000, NOON.plusHours(2), 1, "SYSTEM", 5000, 0);
            assertAll(
                    () -> db.assertNet(1L, all(1), FROM, TO, 7500, 1),
                    () -> db.assertMember(all(1), 7500, 6000, 1500, 1),
                    () -> assertEquals(7500, db.channel.refundStat(FROM, TO, all(1)).getRefundAmount()));
        }
    }

    @Test void memberConsumptionStillIncludesOrdinaryCrossPeriodRefund() {
        try (Db db = new Db()) {
            db.order("old", 1, 11, 101L, 6, 5000, NOON.minusDays(1), 5000, 0);
            db.refund("old", 1, 5000, NOON, 1, "ADMIN", 5000, 0);
            db.order("today", 1, 11, 101L, 1, 2000, NOON, 2000, 0);
            db.assertNet(1L, all(1), FROM, TO, -3000, 1);
            db.assertMember(all(1), -3000, -3000, 0, 1);
        }
    }

    @Test void tenantAndRealShopScopesStillApplyBeforeAggregation() {
        try (Db db = new Db()) {
            db.order("shop-a", 1, 11, 101L, 5, 10000, NOON, 10000, 0);
            db.refund("shop-a", 1, 1000, NOON, 1, "ADMIN", 1000, 0);
            db.order("shop-b", 1, 12, 101L, 5, 20000, NOON, 20000, 0);
            db.refund("shop-b", 1, 2000, NOON, 1, "ADMIN", 2000, 0);
            db.order("tenant-b", 2, 21, 101L, 5, 40000, NOON, 40000, 0);
            db.refund("tenant-b", 2, 4000, NOON, 1, "ADMIN", 4000, 0);
            db.order("wrong-shop-owner", 1, 21, 101L, 5, 50000, NOON, 50000, 0);
            db.refund("wrong-shop-owner", 1, 5000, NOON, 1, "ADMIN", 5000, 0);
            db.order("missing-shop", 1, 99, 101L, 5, 60000, NOON, 60000, 0);
            db.refund("missing-shop", 1, 6000, NOON, 1, "ADMIN", 6000, 0);
            db.refund("shop-a", 2, 7777, NOON, 1, "ADMIN", 7777, 0);
            db.assertNet(1L, all(1), FROM, TO, 27000, 2);
            db.assertNet(2L, all(2), FROM, TO, 36000, 1);
            assertEquals(63000, db.platform.gmvBetween(FROM, TO, null).getGmv());
            db.assertAdminNet(shops(1, Set.of(11L)), FROM, TO, 9000, 1);
            db.assertAdminNet(shops(1, Set.of(12L)), FROM, TO, 18000, 1);
            db.assertAdminNet(shops(1, Set.of()), FROM, TO, 0, 0);
            db.assertMember(all(1), 27000, 27000, 0, 2);
            db.assertMember(shops(1, Set.of(11L)), 9000, 9000, 0, 1);
            assertTrue(db.admin.memberConsume(FROM, TO, shops(1, Set.of()), "totalPayAmount", 0, 20).isEmpty());
        }
    }

    private static ReportScope all(long merchant) {
        return new ReportScope(merchant, new ShopScope(ShopScope.Mode.ALL, Set.of(), 1), 1L, 1, TokenType.ADMIN);
    }

    private static ReportScope shops(long merchant, Set<Long> shops) {
        return new ReportScope(merchant, new ShopScope(ShopScope.Mode.SET, shops, 1), 1L, 1, TokenType.ADMIN);
    }

    public static String dateFormat(Timestamp value, String format) {
        if (!"%Y-%m-%d".equals(format)) throw new IllegalArgumentException("Unsupported test date format");
        return value == null ? null : value.toLocalDateTime().toLocalDate().toString();
    }

    private static final class Db implements AutoCloseable {
        final JdbcTemplate jdbc;
        final SqlSession session;
        final PlatformStatsMapper platform;
        final AdminReportMapper admin;
        final DailySettleMapper channel;

        Db() {
            var ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:optReporting" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
            jdbc = new JdbcTemplate(ds);
            jdbc.execute("CREATE ALIAS DATE_FORMAT FOR 'com.dining.saas.OptReportingCompensationTest.dateFormat'");
            jdbc.execute("CREATE TABLE shop(id BIGINT PRIMARY KEY, merchant_id BIGINT)");
            jdbc.execute("INSERT INTO shop VALUES(11,1),(12,1),(21,2)");
            jdbc.execute("CREATE TABLE `order`(order_no VARCHAR(80), merchant_id BIGINT, shop_id BIGINT, member_id BIGINT, status INT, pay_amount BIGINT, paid_at TIMESTAMP, wxpay_amount BIGINT, cash_amount BIGINT)");
            jdbc.execute("CREATE TABLE refund_order(order_no VARCHAR(80), merchant_id BIGINT, refund_amount BIGINT, refunded_at TIMESTAMP, status INT, actor_type VARCHAR(20), wxpay_amount BIGINT, cash_amount BIGINT)");
            var configuration = new Configuration(new Environment("private-h2", new JdbcTransactionFactory(), ds));
            configuration.addMapper(PlatformStatsMapper.class);
            configuration.addMapper(AdminReportMapper.class);
            configuration.addMapper(DailySettleMapper.class);
            session = new SqlSessionFactoryBuilder().build(configuration).openSession(true);
            platform = session.getMapper(PlatformStatsMapper.class);
            admin = session.getMapper(AdminReportMapper.class);
            channel = session.getMapper(DailySettleMapper.class);
        }

        void order(String no, long merchant, long shop, Long member, int status, long pay,
                   LocalDateTime paidAt, long wx, long cash) {
            jdbc.update("INSERT INTO `order` VALUES(?,?,?,?,?,?,?,?,?)", no, merchant, shop, member, status, pay, paidAt, wx, cash);
        }

        void refund(String no, long merchant, long amount, LocalDateTime at, int status,
                    String actorType, long wx, long cash) {
            jdbc.update("INSERT INTO refund_order VALUES(?,?,?,?,?,?,?,?)", no, merchant, amount, at, status, actorType, wx, cash);
        }

        void assertNet(Long merchant, ReportScope scope, LocalDateTime from, LocalDateTime to,
                       long expectedAmount, long expectedCount) {
            var platformRow = platform.gmvBetween(from, to, merchant);
            assertAll(
                    () -> assertEquals(expectedAmount, platformRow.getGmv(), "platform food net"),
                    () -> assertEquals(expectedCount, platformRow.getOrderCount(), "platform effective count"),
                    () -> assertAdminNet(scope, from, to, expectedAmount, expectedCount));
        }

        void assertAdminNet(ReportScope scope, LocalDateTime from, LocalDateTime to,
                            long expectedAmount, long expectedCount) {
            var row = admin.dayOrderStat(from, to, scope);
            var gross = admin.trendRows(from, to, scope);
            var refunds = admin.refundTrendRows(from, to, scope);
            long trendNet = gross.stream().mapToLong(AdminReportMapper.TrendRow::getPayAmount).sum()
                    - refunds.stream().mapToLong(AdminReportMapper.RefundTrendRow::getRefundAmount).sum();
            assertAll(
                    () -> assertEquals(expectedAmount, row.getPayAmount(), "merchant food net"),
                    () -> assertEquals(expectedCount, row.getOrderCount(), "merchant effective count"),
                    () -> assertEquals(expectedAmount, trendNet, "merchant trend food net"),
                    () -> assertEquals(expectedCount, gross.stream().mapToLong(AdminReportMapper.TrendRow::getOrderCount).sum()));
        }

        void assertMember(ReportScope scope, long pay, long wx, long cash, long count) {
            var rows = admin.memberConsume(FROM, TO, scope, "totalPayAmount", 0, 20);
            assertEquals(1, rows.size());
            var row = rows.get(0);
            assertAll(
                    () -> assertEquals(101L, row.getMemberId()),
                    () -> assertEquals(count, row.getOrderCount()),
                    () -> assertEquals(pay, row.getTotalPayAmount()),
                    () -> assertEquals(wx, row.getTotalWxpayAmount()),
                    () -> assertEquals(cash, row.getTotalCashAmount()));
        }

        @Override public void close() {
            session.close();
            jdbc.execute("DROP ALL OBJECTS");
        }
    }
}
