package com.dining.saas;

import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** IF-PRE-01..03 v1.3. Actual login, HTTP, real SQL transactions; no payment configuration exists. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrepaidCashHttpFlowTest {
    private static final String MERCHANT_NO = "T_PREPAID_CASH";
    private static final long SHOP = 8070001L, AREA = 8070002L, TABLE = 8070003L;
    private static final long DISH = 8070010L, MEMBER = 8070020L, ACCOUNT = 8070021L, ADMIN = 8070030L;
    private static final String PASSWORD = "prepaid-fixture-only-123";
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    private Long merchantId;
    private String token;
    private String sessionNo;
    private LocalDate today;

    @BeforeEach
    void prepare() {
        UserContext.clear();
        TenantContext.clear();
        today = LocalDate.now();
        jdbc.update("INSERT INTO merchant (merchant_no,name,status) VALUES (?,'现金回归商户',1)", MERCHANT_NO);
        merchantId = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no=?", Long.class, MERCHANT_NO);
        jdbc.update("INSERT INTO admin_user (id,merchant_id,username,password_hash,is_super,status) VALUES (?,?,'qa-cash',?,1,1)",
                ADMIN, merchantId, new BCryptPasswordEncoder().encode(PASSWORD));
        jdbc.update("INSERT INTO shop (id,merchant_id,name,business_status,status) VALUES (?,?,'现金门店',1,1)", SHOP, merchantId);
        jdbc.update("INSERT INTO table_area (id,merchant_id,shop_id,name,status) VALUES (?,?,?,'大厅',1)", AREA, merchantId, SHOP);
        jdbc.update("INSERT INTO dining_table (id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES (?,?,?,?,'C01',4,'qa-prepaid-cash-table',0)", TABLE, merchantId, SHOP, AREA);
        jdbc.update("INSERT INTO dish (id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES (?,?,?,'现金验证菜',1,10001,1,0)", DISH, merchantId, SHOP);
        jdbc.update("INSERT INTO member (id,merchant_id,openid,nickname,status) VALUES (?,?,'prepaid-cash-member','现金会员',1)", MEMBER, merchantId);
        jdbc.update("INSERT INTO stored_account (id,merchant_id,member_id,balance,gift_balance,status) VALUES (?,?,?,3000,1000,1)", ACCOUNT, merchantId, MEMBER);
        jdbc.update("INSERT INTO point_rule_config (id,merchant_id,base_type,point_per_yuan,max_deduct_percent,point_value,status) VALUES (?, ?,1,1,20,1,1)", 8070022L, merchantId);
        JsonNode logged = request(HttpMethod.POST, "/admin/login", Map.of("merchantNo", MERCHANT_NO, "username", "qa-cash", "password", PASSWORD), null, null);
        assertCode(logged, 0);
        token = logged.path("data").path("token").asText();
        assertFalse(token.isBlank());
        JsonNode opened = post("/admin/table/open", Map.of("tableId", TABLE, "peopleCount", 2), key());
        assertCode(opened, 0);
        sessionNo = opened.path("data").path("sessionNo").asText();
        assertFalse(sessionNo.isBlank());
        FixtureActors.bindMember(jdbc,merchantId,sessionNo,MEMBER);
        assertEquals(0L, count("merchant_pay_config"), "No WeChat config is allowed in this fixture");
    }

    @AfterEach
    void clean() {
        UserContext.clear();
        TenantContext.clear();
        if (merchantId == null) return;
        for (String table : List.of("idempotent_record", "idempotent_commit", "local_message", "kitchen_order_item", "kitchen_order",
                "admin_operation_log", "payment_order", "refund_order_item", "refund_order", "order_sku_occupation", "order_payment",
                "order_discount", "order_item", "order", "stored_flow", "point_flow", "growth_flow", "member_growth", "point_account",
                "point_rule_config", "stored_account", "member", "sku_stock", "sku", "dish", "dining_session_participant", "dining_session", "dining_table", "table_area", "shop", "admin_user")) {
            jdbc.update("DELETE FROM `" + table + "` WHERE merchant_id=?", merchantId);
        }
        jdbc.update("DELETE FROM merchant WHERE id=?", merchantId);
    }

    @Test
    @DisplayName("AC-PRE-01 boundary: default config gate still rejects member orders requiring WeChat")
    void memberCannotBypassMissingWechatConfiguration() {
        String memberToken = jwt.generate(MEMBER, TokenType.MEMBER, merchantId, false, Set.of());
        JsonNode result = request(HttpMethod.POST, "/mini/order/create", createBody(), key(), memberToken);
        assertCode(result, 3009);
        assertEquals(0L, count("order"));
        assertEquals(0L, count("kitchen_order"));
        assertStored(3000, 1000, 0, 0);
    }

    @Test
    @DisplayName("AC-PRE-01/04: no payment config, exact cash 10001, one kitchen ticket, repeat and add-dish")
    void cashPaymentIsRealLedgerAndKeepsDiningSession() {
        String no = create();
        assertPending(no);
        String settleKey = key();
        var body = settleBody(no, List.of(pay(5, 10001)), null);
        var paid = post("/admin/order/settle", body, settleKey);
        assertCode(paid, 0);
        assertEquals(10001, paid.path("data").path("payAmount").asLong());
        assertPaidCash(no, 10001);
        assertEquals(0L, count("payment_order"));
        assertEquals(1L, kitchen(no));
        assertEquals(1, sessionStatus());
        assertEquals(1, tableStatus());
        assertCode(post("/admin/order/settle", body, settleKey), 0);
        assertPaidCash(no, 10001);
        assertEquals(1L, kitchen(no));
        String added = create();
        assertNotEquals(no, added);
        assertPending(added);
        assertCode(post("/admin/table/close", Map.of("tableId", TABLE), null), 3007);
        assertEquals(1, sessionStatus());
        assertEquals(1, tableStatus());
    }

    @Test
    @DisplayName("AC-PRE-02/08: cash6001 + principal3000 + gift1000 consumes balances and earns only 60 points")
    void mixedCashStoredSettlementConservesAndEarnsExternalPoints() {
        String no = create();
        var body = settleBody(no, List.of(pay(2, 3000), pay(3, 1000), pay(5, 6001)), MEMBER);
        String settleKey = key();
        assertCode(post("/admin/order/settle", body, settleKey), 0);
        assertEquals(Map.of(2, 3000L, 3, 1000L, 5, 6001L), channelPaid(no));
        assertStored(0, 0, 0, 0);
        assertEquals(6001L, orderLong(no, "cash_amount"));
        assertEquals(0L, orderLong(no, "wxpay_amount"));
        assertEquals(60L, pointBalance());
        assertEquals(1L, kitchen(no));
        assertCode(post("/admin/order/settle", body, settleKey), 0);
        assertStored(0, 0, 0, 0);
        assertEquals(60L, pointBalance());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND idempotent_key=?", Long.class, merchantId, "POINT:EARN:" + no));
        assertEquals(0L, count("payment_order"));
    }

    @Test
    @DisplayName("AC-PRE-03: manual WeChat, unknown/on-account channel and invalid totals reject atomically")
    void invalidSettlementLeavesNoFinancialOrKitchenSideEffects() {
        String no = create();
        var cases = new ArrayList<List<Map<String, Object>>>();
        cases.add(List.of(pay(1, 10001))); // untrusted manual WeChat
        cases.add(List.of(pay(6, 10001))); // no on-account channel exists
        cases.add(List.of(pay(99, 10001)));
        cases.add(List.of(pay(5, 10000)));
        cases.add(List.of(pay(5, 10002)));
        cases.add(List.of(pay(5, 1), pay(5, 10000)));
        cases.add(List.of(pay(5, 0)));
        cases.add(List.of(pay(5, -1)));
        cases.add(List.of());
        for (int i = 0; i < cases.size(); i++) {
            JsonNode result = post("/admin/order/settle", settleBody(no, cases.get(i), null), key());
            assertCode(result, i == 0 ? 3007 : i == cases.size() - 1 ? 1001 : 1000);
            assertPending(no);
            assertStored(3000, 1000, 0, 0);
            assertEquals(0L, count("payment_order"));
            assertEquals(0L, count("stored_flow"));
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM order_payment WHERE order_id=? AND status<>0", Long.class, orderId(no)));
        }
        assertCode(post("/admin/order/settle", settleBody(no, List.of(pay(5, 10001)), null), null), 1001);
        assertPending(no);
    }

    @Test
    @DisplayName("AC-PRE-04: distinct keys racing on one mixed order can debit and push KDS only once")
    void concurrentSettlementCannotDoubleDebit() throws Exception {
        String no = create();
        var body = settleBody(no, List.of(pay(2, 3000), pay(3, 1000), pay(5, 6001)), MEMBER);
        var results = race(() -> post("/admin/order/settle", body, key()), () -> post("/admin/order/settle", body, key()));
        assertEquals(1, results.stream().filter(r -> r.path("code").asInt() == 0).count());
        assertEquals(1, results.stream().filter(r -> r.path("code").asInt() == 3007).count());
        assertStored(0, 0, 0, 0);
        assertEquals(60L, pointBalance());
        assertEquals(Map.of(2, 3000L, 3, 1000L, 5, 6001L), channelPaid(no));
        assertEquals(1L, kitchen(no));
    }

    @Test
    @DisplayName("AC-PRE-05/08: partial cash refunds and retries preserve exact ledger and cumulative earned-point clawback")
    void cashPartialRefundRetryAndFullRefund() {
        String no = create();
        assertCode(post("/admin/order/settle", settleBody(no, List.of(pay(5, 10001)), MEMBER), key()), 0);
        assertEquals(100L, pointBalance());
        String refundKey = key();
        JsonNode refund = executeCashPlan(refundBody(no, 5000L, true), refundKey);
        assertCode(refund, 0);
        assertEquals(5000L, refund.path("data").path("cashAmount").asLong());
        assertEquals(0L, refund.path("data").path("wxpayAmount").asLong());
        assertEquals(51L, pointBalance(), "100 earned; floor(100*5000/10001)=49 recovered");
        assertEquals(5000L, refunded(no, 5));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='cash_refund_confirmed' AND user_id=? AND JSON_EXTRACT(after_json,'$.confirmed')=true AND JSON_EXTRACT(after_json,'$.cashAmount')=5000", Long.class, merchantId, ADMIN));
        assertCode(executeCashPlan(refundBody(no, 5000L, true), refundKey), 0);
        assertEquals(5000L, refunded(no, 5));
        assertEquals(51L, pointBalance());
        assertCode(executeCashPlan(refundBody(no, null, true), key()), 0);
        assertEquals(10001L, refunded(no, 5));
        assertEquals(10001L, successRefundTotal(no));
        assertEquals(0L, pointBalance());
        assertEquals(6L, orderLong(no, "status"));
        assertEquals(0L, count("payment_order"), "Cash refunds must never require or create a WeChat transaction");
    }

    @Test
    @DisplayName("AC-PRE-06: 1-cent remainder follows channel order; repeated partial/full refunds return exact original assets")
    void mixedRefundRemaindersCloseEveryChannel() {
        String no = create();
        assertCode(post("/admin/order/settle", settleBody(no, List.of(pay(2, 3000), pay(3, 1000), pay(5, 6001)), MEMBER), key()), 0);
        JsonNode first = executeCashPlan(refundBody(no, 1L, true), key());
        assertCode(first, 0);
        assertEquals(1L, first.path("data").path("storedPrincipalAmount").asLong(), "All proportional floors are zero; channel2 receives the first remainder cent");
        assertEquals(0L, first.path("data").path("cashAmount").asLong());
        assertCode(executeCashPlan(refundBody(no, 3333L, true), key()), 0);
        assertCode(executeCashPlan(refundBody(no, null, true), key()), 0);
        assertEquals(3000L, refunded(no, 2));
        assertEquals(1000L, refunded(no, 3));
        assertEquals(6001L, refunded(no, 5));
        assertEquals(10001L, successRefundTotal(no));
        assertStored(3000, 1000, 0, 0);
        assertEquals(0L, pointBalance());
        assertCode(executeCashPlan(refundBody(no, 1L, true), key()), 3007);
    }

    @Test
    @DisplayName("AC-PRE-06/P-PRE-02: unconfirmed cash refund rejects before any refund or asset mutation")
    void cashRefundRequiresExplicitConfirmation() {
        String no = paidCash();
        assertCode(post("/admin/refund/apply", refundBody(no, 100L, false), key()), 3007);
        assertCode(post("/admin/refund/apply", refundBody(no, 100L, true), key()), 3007);
        var missing = refundBody(no, 100L, false);
        missing.remove("cashRefundConfirmed");
        assertCode(post("/admin/refund/apply", missing, key()), 3007);
        assertEquals(0L, count("refund_order"));
        assertEquals(0L, refunded(no, 5));
        assertPaidCash(no, 10001);
    }

    @Test
    @DisplayName("AC-PRE-06: two refunds competing for 10001 cannot each refund 6000")
    void concurrentRefundsCannotExceedCashPaid() throws Exception {
        String no = paidCash();
        var results = race(() -> executeCashPlan(refundBody(no, 6000L, true), key()),
                () -> executeCashPlan(refundBody(no, 6000L, true), key()));
        assertEquals(1, results.stream().filter(r -> r.path("code").asInt() == 0).count());
        assertEquals(1, results.stream().filter(r -> r.path("code").asInt() == 3008).count());
        assertEquals(6000L, successRefundTotal(no));
        assertEquals(6000L, refunded(no, 5));
        assertCode(executeCashPlan(refundBody(no, 4001L, true), key()), 0);
        assertEquals(10001L, refunded(no, 5));
    }

    @Test
    @DisplayName("AC-PRE-06: pending cash refund reservation is counted before accepting a new refund")
    void pendingCashReservationPreventsOverRefund() {
        String no = paidCash();
        var pendingBody = new LinkedHashMap<>(refundBody(no, 6000L, false));
        pendingBody.remove("cashRefundConfirmed");
        assertCode(post("/admin/refund/prepare", pendingBody, key()), 0);
        assertCode(executeCashPlan(refundBody(no, 5000L, true), key()), 3008);
        assertEquals(1L, count("refund_order"));
        assertEquals(0L, refunded(no, 5));
        assertEquals(0L, successRefundTotal(no));
    }

    @Test
    @DisplayName("AC-PRE-06: anomalous historical cash+WeChat cannot be previewed or refunded automatically")
    void anomalousCashWechatHistoryIsRejectedBeforeSideEffects() {
        String no = paidCash();
        long id = orderId(no);
        jdbc.update("UPDATE `order` SET cash_amount=5001,wxpay_amount=5000 WHERE id=?", id);
        jdbc.update("UPDATE order_payment SET amount=5001 WHERE order_id=? AND pay_channel=5", id);
        jdbc.update("INSERT INTO order_payment (id,merchant_id,order_id,pay_channel,amount,status,paid_at) VALUES (?,?,?,1,5000,1,NOW(3))", 8070091L, merchantId, id);
        assertCode(post("/admin/refund/preview", Map.of("tableId", TABLE, "manualAmount", 100L), null), 3007);
        assertCode(post("/admin/refund/apply", refundBody(no, 100L, true), key()), 3007);
        assertEquals(0L, count("refund_order"));
        assertEquals(0L, refunded(no, 5));
        assertEquals(0L, refunded(no, 1));
        assertEquals(0L, count("payment_order"));
    }

    @Test
    @DisplayName("P-PRE-01/02: historical WeChat refunds require a successful matching original payment record")
    void untrustedHistoricalWechatEvidenceIsRejectedBeforeRefund() {
        String no = paidCash();
        long id = orderId(no);
        // Model an old record claiming WeChat income; absence/pending/blank/mismatch must not be trusted.
        jdbc.update("UPDATE `order` SET cash_amount=0,wxpay_amount=10001 WHERE id=?", id);
        jdbc.update("UPDATE order_payment SET pay_channel=1 WHERE order_id=?", id);
        assertRejectedWechatRefund(no);
        jdbc.update("INSERT INTO payment_order (id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,wx_transaction_id) VALUES (?,?,?,'P-untrusted-fixture','mch-fixture','wx-fixture',10001,0,'tx-fixture')",
                8070092L, merchantId, no);
        assertRejectedWechatRefund(no);
        jdbc.update("UPDATE payment_order SET status=1,wx_transaction_id='' WHERE order_no=?", no);
        assertRejectedWechatRefund(no);
        jdbc.update("UPDATE payment_order SET wx_transaction_id='tx-fixture',amount=10000 WHERE order_no=?", no);
        assertRejectedWechatRefund(no);
    }

    private void assertRejectedWechatRefund(String no) {
        JsonNode response = post("/admin/refund/apply", refundBody(no, 100L, false), key());
        assertCode(response, 3007);
        assertTrue(response.path("msg").asText().contains("可信微信原交易凭据"), response.toString());
        assertEquals(0L, count("refund_order"));
        assertEquals(0L, refunded(no, 1));
        assertEquals(1L, orderLong(no, "status"));
        assertStored(3000, 1000, 0, 0);
    }

    @Test
    @DisplayName("AC-PRE-07: cash paid yesterday/refunded today gives negative today net, and CSV includes cash")
    void crossDayReportsUseSeparateCashOccurrenceDates() {
        String no = paidCash();
        LocalDate yesterday = today.minusDays(1);
        jdbc.update("UPDATE `order` SET created_at=?,paid_at=? WHERE id=?", yesterday.atTime(12, 0), yesterday.atTime(12, 0), orderId(no));
        jdbc.update("UPDATE order_payment SET paid_at=? WHERE order_id=?", yesterday.atTime(12, 0), orderId(no));
        assertCode(executeCashPlan(refundBody(no, 5000L, true), key()), 0);
        JsonNode oldDay = get("/admin/daily-settle?date=" + yesterday + "&shopId=" + SHOP);
        assertCode(oldDay, 0);
        assertEquals(10001L, oldDay.path("data").path("byChannel").path("cash").asLong());
        assertEquals(0L, oldDay.path("data").path("refundAmount").asLong());
        JsonNode day = get("/admin/daily-settle?date=" + today + "&shopId=" + SHOP);
        assertCode(day, 0);
        assertEquals(0L, day.path("data").path("payAmount").asLong());
        assertEquals(5000L, day.path("data").path("refundByChannel").path("cash").asLong());
        assertEquals(-5000L, day.path("data").path("netByChannel").path("cash").asLong());
        assertEquals(-5000L, day.path("data").path("netAmount").asLong());
        assertEquals("OK", day.path("data").path("checkResult").asText());
        JsonNode shift = post("/admin/shift/handover", Map.of("shopId", SHOP, "remark", "现金核对-5000"), key());
        assertCode(shift, 0);
        assertEquals(ADMIN, shift.path("data").path("operatorId").asLong());
        assertEquals(5000L, shift.path("data").path("refundByChannel").path("cash").asLong());
        assertEquals(-5000L, shift.path("data").path("netByChannel").path("cash").asLong());
        var csv = http.exchange("/admin/report/order?dateStart=" + yesterday + "&dateEnd=" + today + "&export=csv", HttpMethod.GET,
                new HttpEntity<>(headers(token, null)), String.class);
        assertTrue(csv.getStatusCode().is2xxSuccessful());
        assertNotNull(csv.getBody());
        assertTrue(csv.getBody().contains("现金实付"), csv.getBody());
        assertTrue(csv.getBody().contains(no), csv.getBody());
    }

    @Test
    @DisplayName("AC-PRE-04: add-order racing clear-table cannot leave an unpaid order under a closed session")
    void clearTableAndAddOrderShareSessionGuard() throws Exception {
        paidCash();
        var body = createBody();
        var results = race(() -> post("/admin/table/close", Map.of("tableId", TABLE), null),
                () -> post("/admin/order/create", body, key()));
        long pending = jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=? AND status=0", Long.class, merchantId);
        if (sessionStatus() == 2) {
            assertEquals(0L, pending, "No pending order may survive under a closed dining session");
            assertEquals(0, tableStatus());
            assertCode(results.get(0), 0);
            assertTrue(Set.of(3000, 3007).contains(results.get(1).path("code").asInt()), results.toString());
        } else {
            assertEquals(1, sessionStatus());
            assertEquals(1, tableStatus());
            assertEquals(1L, pending);
            assertCode(results.get(0), 3007);
            assertCode(results.get(1), 0);
        }
    }

    @Test
    @DisplayName("AC-PRE-11: a cash-paid amended order refunds the actual old-day SKU occupation")
    void crossDayAmendedCashRefundRestocksOriginalDate() {
        long sku = 8070040L, stock = 8070041L;
        jdbc.update("INSERT INTO sku (id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES (?,?,?,'cash-day',0,1)", sku, merchantId, DISH);
        jdbc.update("INSERT INTO sku_stock (id,merchant_id,sku_id,stock_date,total_qty,sold_qty,version) VALUES (?,?,?,?,5,0,0)", stock, merchantId, sku, today);
        JsonNode made = post("/admin/order/create", Map.of("sessionNo", sessionNo, "items", List.of(Map.of("dishId", DISH, "skuId", sku, "qty", 1))), key());
        assertCode(made, 0);
        String no = made.path("data").path("orderNo").asText();
        long id = orderId(no);
        jdbc.update("UPDATE sku_stock SET stock_date=? WHERE id=?", today.minusDays(1), stock);
        jdbc.update("UPDATE order_sku_occupation SET stock_date=? WHERE order_id=?", today.minusDays(1), id);
        jdbc.update("INSERT INTO sku_stock (id,merchant_id,sku_id,stock_date,total_qty,sold_qty,version) VALUES (?,?,?,?,5,2,0)", 8070042L, merchantId, sku, today);
        assertCode(request(HttpMethod.PUT, "/admin/order/" + id + "/items",
                Map.of("items", List.of(Map.of("dishId", DISH, "skuId", sku, "qty", 2))), null, token), 0);
        assertEquals(2, jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE id=?", Integer.class, stock));
        assertCode(post("/admin/order/settle", settleBody(no, List.of(pay(5, 20002)), null), key()), 0);
        assertCode(executeCashPlan(refundBody(no, null, true), key()), 0);
        assertEquals(0, jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE id=?", Integer.class, stock));
        assertEquals(2, jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE id=?", Integer.class, 8070042L), "Today's unrelated stock must be untouched");
        assertEquals(2, jdbc.queryForObject("SELECT refunded_qty FROM order_sku_occupation WHERE order_id=? AND sku_id=?", Integer.class, id, sku));
    }

    @Test
    @DisplayName("HTTP permission boundary: report-only identity cannot settle; cashier can handover without account manage")
    void financialPermissionsRemainServerEnforced() {
        String no = create();
        String reportOnly = jwt.generate(ADMIN, TokenType.ADMIN, merchantId, false, Set.of("report:view"));
        assertCode(request(HttpMethod.POST, "/admin/order/settle", settleBody(no, List.of(pay(5, 10001)), null), key(), reportOnly), 2003);
        assertPending(no);
        assertCode(request(HttpMethod.GET, "/admin/daily-settle?date=" + today, null, null, reportOnly), 0);
        assertCode(request(HttpMethod.POST, "/admin/shift/handover", Map.of("shopId", SHOP), key(), reportOnly), 2003);
        String cashier = jwt.generate(ADMIN, TokenType.ADMIN, merchantId, false, Set.of("order:refund"));
        assertCode(request(HttpMethod.POST, "/admin/shift/handover", Map.of("shopId", SHOP), key(), cashier), 0);
        assertCode(request(HttpMethod.GET, "/admin/daily-settle?date=" + today, null, null, cashier), 2003);
    }

    private String create() {
        JsonNode made = post("/admin/order/create", createBody(), key());
        assertCode(made, 0);
        return made.path("data").path("orderNo").asText();
    }
    private Map<String, Object> createBody() { return Map.of("sessionNo", sessionNo, "items", List.of(Map.of("dishId", DISH, "qty", 1)), "remark", "prepaid-cash-test"); }
    private String paidCash() { String no = create(); assertCode(post("/admin/order/settle", settleBody(no, List.of(pay(5, 10001)), null), key()), 0); return no; }
    private Map<String, Object> pay(int channel, long amount) { return Map.of("channel", channel, "amount", amount); }
    private Map<String, Object> settleBody(String no, List<Map<String, Object>> payments, Long member) {
        var body = new LinkedHashMap<String, Object>(); body.put("orderNo", no); body.put("payments", payments); if (member != null) body.put("memberId", member); return body;
    }
    private Map<String, Object> refundBody(String no, Long amount, boolean confirmed) {
        var body = new LinkedHashMap<String, Object>(); body.put("orderNo", no); body.put("reason", "QA cash return"); body.put("cashRefundConfirmed", confirmed); if (amount != null) body.put("refundAmount", amount); return body;
    }
    /** Full v1.3 public protocol; returns its immutable RefundResult for existing financial assertions. */
    private JsonNode executeCashPlan(Map<String, Object> original, String idem) {
        var request = new LinkedHashMap<>(original);
        request.remove("cashRefundConfirmed");
        JsonNode prepared = post("/admin/refund/prepare", request, idem);
        if (prepared.path("code").asInt() != 0) return prepared;
        JsonNode plan = prepared.path("data");
        String no = plan.path("refundNo").asText();
        assertFalse(no.isBlank());
        long cash = plan.path("cashAmount").asLong();
        int version = plan.path("planVersion").asInt();
        if (cash > 0) {
            JsonNode started = post("/admin/refund/" + no + "/start", Map.of("planVersion", version), null);
            if (started.path("code").asInt() != 0) return started;
        }
        JsonNode confirmed = post("/admin/refund/" + no + "/confirm",
                Map.of("planVersion", version, "confirmedCashAmount", cash, "cashRefundConfirmed", cash > 0), null);
        if (confirmed.path("code").asInt() != 0) return confirmed;
        assertEquals("COMPLETED", confirmed.path("data").path("executionPhase").asText(), confirmed.toString());
        var result = confirmed.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) result).set("data", confirmed.path("data").path("result"));
        return result;
    }
    private JsonNode post(String path, Object body, String key) { return request(HttpMethod.POST, path, body, key, token); }
    private JsonNode get(String path) { return request(HttpMethod.GET, path, null, null, token); }
    private JsonNode request(HttpMethod method, String path, Object body, String key, String auth) {
        var response = http.exchange(path, method, new HttpEntity<>(body, headers(auth, key)), String.class);
        assertNotNull(response.getBody(), "HTTP response body " + path);
        try { return json.readTree(response.getBody()); }
        catch (Exception e) { throw new AssertionError(path + " returned non-JSON: " + response.getBody(), e); }
    }
    private HttpHeaders headers(String auth, String key) { var h = new HttpHeaders(); h.set("Content-Type", "application/json"); if (auth != null) h.setBearerAuth(auth); if (key != null) h.add("Idempotency-Key", key); return h; }
    private static void assertCode(JsonNode body, int expected) { assertEquals(expected, body.path("code").asInt(-1), body.toString()); }
    private static String key() { return UUID.randomUUID().toString(); }
    private long orderId(String no) { return orderLong(no, "id"); }
    private long orderLong(String no, String column) { return jdbc.queryForObject("SELECT `" + column + "` FROM `order` WHERE merchant_id=? AND order_no=?", Long.class, merchantId, no); }
    private long count(String table) { return jdbc.queryForObject("SELECT COUNT(*) FROM `" + table + "` WHERE merchant_id=?", Long.class, merchantId); }
    private long kitchen(String no) { return jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=? AND order_id=?", Long.class, merchantId, orderId(no)); }
    private int sessionStatus() { return jdbc.queryForObject("SELECT status FROM dining_session WHERE merchant_id=? AND session_no=?", Integer.class, merchantId, sessionNo); }
    private int tableStatus() { return jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?", Integer.class, TABLE); }
    private long pointBalance() { Long value = jdbc.queryForObject("SELECT COALESCE(SUM(balance),0) FROM point_account WHERE merchant_id=? AND member_id=?", Long.class, merchantId, MEMBER); return value; }
    private void assertPending(String no) { assertEquals(0L, orderLong(no, "status")); assertEquals(0L, kitchen(no)); }
    private void assertPaidCash(String no, long cash) { assertEquals(1L, orderLong(no, "status")); assertEquals(cash, orderLong(no, "cash_amount")); assertEquals(0L, orderLong(no, "wxpay_amount")); assertEquals(Map.of(5, cash), channelPaid(no)); }
    private Map<Integer, Long> channelPaid(String no) {
        var result = new LinkedHashMap<Integer, Long>();
        for (var row : jdbc.queryForList("SELECT pay_channel,amount FROM order_payment WHERE merchant_id=? AND order_id=? AND status<>0", merchantId, orderId(no))) result.put(((Number)row.get("pay_channel")).intValue(), ((Number)row.get("amount")).longValue());
        return result;
    }
    private long refunded(String no, int channel) { return jdbc.queryForObject("SELECT COALESCE(SUM(refunded_amount),0) FROM order_payment WHERE merchant_id=? AND order_id=? AND pay_channel=?", Long.class, merchantId, orderId(no), channel); }
    private long successRefundTotal(String no) { return jdbc.queryForObject("SELECT COALESCE(SUM(refund_amount),0) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=1", Long.class, merchantId, no); }
    private void assertStored(long principal, long gift, long frozen, long frozenGift) {
        var row = jdbc.queryForMap("SELECT balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE id=?", ACCOUNT);
        assertEquals(principal, ((Number)row.get("balance")).longValue()); assertEquals(gift, ((Number)row.get("gift_balance")).longValue());
        assertEquals(frozen, ((Number)row.get("frozen_principal")).longValue()); assertEquals(frozenGift, ((Number)row.get("frozen_gift")).longValue());
    }
    private List<JsonNode> race(Callable<JsonNode> first, Callable<JsonNode> second) throws Exception {
        var ready = new CountDownLatch(2); var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> { ready.countDown(); assertTrue(start.await(10, TimeUnit.SECONDS)); return first.call(); });
            var b = pool.submit(() -> { ready.countDown(); assertTrue(start.await(10, TimeUnit.SECONDS)); return second.call(); });
            assertTrue(ready.await(10, TimeUnit.SECONDS)); start.countDown();
            return List.of(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS));
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS)); }
    }
}
