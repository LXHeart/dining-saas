package com.dining.saas;

import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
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

/**
 * CR1 testing attempt-2 gaps, contract v1.3. Real HTTP, transactions and independent JDBC reads.
 * No test outer transaction or mocked persistence. Only the configured external WeChat gateway is stubbed.
 * The two concurrency cases require the exclusive, owned MySQL3417 dining_saas environment; stop GUI traffic.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrepaidR1SupplementalHttpTest {
    private static final String PASSWORD = "prepaid-supplement-only-123";
    private static final String API_KEY = "0123456789abcdef0123456789abcdef";
    private static final String APP_ID = "wx-r1-supplement", MCH_ID = "1900000109";
    private static final String SERIAL = "QA_R1_SUPPLEMENT_SERIAL";
    private static final String NOTIFY_TOKEN = "r1supplementnotify00000000000000";
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired SecretCipher cipher;
    @Autowired DataSource dataSource;
    private final List<Long> createdTenants = new ArrayList<>();
    private Tenant a;
    private KeyPair signingKey;

    private record Tenant(long id, long base, String token, String session) {
        long shop() { return base + 1; }
        long table() { return base + 3; }
        long dish() { return base + 10; }
        long member() { return base + 20; }
        long account() { return base + 21; }
    }

    @BeforeEach
    void prepare() {
        UserContext.clear();
        TenantContext.clear();
        assertEquals(OwnedQaDatabase.port(), scalar("SELECT @@port"), "Supplement is restricted to the owned QA database");
        assertEquals("dining_saas", jdbc.queryForObject("SELECT DATABASE()", String.class));
        assertEquals(OwnedQaDatabase.dataDir(), jdbc.queryForObject("SELECT @@datadir", String.class));
        a = seedTenant("T_PREPAID_R1_SUP_A", 8091000L);
    }

    @AfterEach
    void clean() {
        UserContext.clear();
        TenantContext.clear();
        for (long tenant : createdTenants) {
            for (String table : List.of("idempotent_record", "idempotent_commit", "local_message",
                    "kitchen_order_item", "kitchen_order", "admin_operation_log", "wxpay_notify_log",
                    "wxpay_platform_cert", "merchant_pay_config", "payment_order", "refund_order_item",
                    "refund_order", "order_sku_occupation", "order_payment", "order_discount", "order_item",
                    "order", "stored_flow", "point_flow", "growth_flow", "member_growth", "point_account",
                    "point_rule_config", "stored_account", "member", "sku_stock", "sku", "dish",
                    "dining_session_participant", "dining_session", "dining_table", "table_area", "shop", "admin_user")) {
                jdbc.update("DELETE FROM `" + table + "` WHERE merchant_id=?", tenant);
            }
            jdbc.update("DELETE FROM merchant WHERE id=?", tenant);
        }
    }

    @Test
    @DisplayName("TC033-S1 / AD007: mixed cash6001/principal3000/gift1000 different-key HTTPs really overlap")
    void concurrentMixedPlansReserveEveryChannelAndRecoverWithoutDoubleRefund() throws Exception {
        String no = create(a, null);
        settle(a, no, List.of(pay(2, 3000), pay(3, 1000), pay(5, 6001)), a.member(), key());
        assertPaid(a, no, Map.of(2, 3000L, 3, 1000L, 5, 6001L));
        String firstKey = key(), secondKey = key();
        Map<String, Object> firstBody = prepareBody(no, 4000L), secondBody = prepareBody(no, 6001L);
        Tenant otherActor = secondActor(a);
        List<JsonNode> raced = raceAtOrderLock(no,
                () -> post(a, "/admin/refund/prepare", firstBody, firstKey),
                () -> post(otherActor, "/admin/refund/prepare", secondBody, secondKey));
        assertCode(raced.get(0), 0);
        assertCode(raced.get(1), 0);
        JsonNode first = raced.get(0).path("data"), second = raced.get(1).path("data");
        assertNotEquals(first.path("refundNo"), second.path("refundNo"));
        assertEquals(2, rows("SELECT id FROM refund_order WHERE merchant_id=? AND order_no=? AND status=0", a.id(), no).size());
        assertChannelReservations(no, Map.of(2, 3000L, 3, 1000L, 5, 6001L), true);
        assertEquals(0, successfulRefunds(a, no));
        assertStored(a, 0, 0);

        // Recover by the original public request after deleting only this fixture's short-lived cache.
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=?", a.id());
        for (int i = 0; i < 2; i++) {
            JsonNode recovered = post(i == 0 ? a : otherActor, "/admin/refund/prepare", i == 0 ? firstBody : secondBody,
                    i == 0 ? firstKey : secondKey);
            assertCode(recovered, 0);
            assertEquals(raced.get(i).path("data").path("refundNo"), recovered.path("data").path("refundNo"));
            assertEquals(raced.get(i).path("data"), recovered.path("data"));
        }
        cancel(otherActor, second);
        assertChannelReservations(no, Map.of(2, 3000L, 3, 1000L, 5, 6001L), false);
        JsonNode replacement = preparePlan(a, secondBody, key());
        for (String field : List.of("cashAmount", "storedPrincipalAmount", "storedGiftAmount")) {
            assertEquals(second.path(field), replacement.path(field), "Cancellation releases exactly its fixed channel reservation");
        }
        assertChannelReservations(no, Map.of(2, 3000L, 3, 1000L, 5, 6001L), true);
        complete(a, first);
        assertChannelReservations(no, Map.of(2, 3000L, 3, 1000L, 5, 6001L), true);
        complete(a, replacement);
        assertCode(confirm(a, replacement), 0);
        assertEquals(10001, successfulRefunds(a, no));
        assertEquals(0, scalar("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=0", a.id(), no));
        assertChannelReservations(no, Map.of(2, 3000L, 3, 1000L, 5, 6001L), true);
        assertEquals(Map.of(2, 3000L, 3, 1000L, 5, 6001L), refundedChannels(a, no));
        assertStored(a, 3000, 1000);
        trace("TC033-S1-conservation", snapshot(a, no));
    }

    @Test
    @DisplayName("TC035-S1 / AD002: actual pointValue3 settlement of prices5002/7004 consumes333/466 points")
    void pointValueThreeSettlesDifferentPricesAndRoundingTailsThroughHttp() {
        jdbc.update("UPDATE point_rule_config SET point_value=3,max_deduct_percent=20 WHERE merchant_id=?", a.id());
        jdbc.update("INSERT INTO point_account(id,merchant_id,member_id,balance) VALUES(?,?,?,1000)", a.base() + 70, a.id(), a.member());
        jdbc.update("UPDATE dish SET price=5002 WHERE id=?", a.dish());
        String first = create(a, null);
        jdbc.update("UPDATE dish SET price=7004 WHERE id=?", a.dish());
        String second = create(a, null);
        JsonNode planned = post(a, "/admin/order/settle-plan", Map.of("tableId", a.table(),
                "orderNos", List.of(second, first), "assetPayments", List.of(pay(4, 2397)), "memberId", a.member()), null);
        assertCode(planned, 0);
        JsonNode plan = planned.path("data");
        // Independent business example: 5002 permits333 points=999 cents; 7004 permits466=1398.
        // Their cash tails are4003 and5606, not rounded to a multiple of pointValue.
        assertEquals(3, plan.path("pointValue").asInt());
        assertEquals(12006, plan.path("totalAmount").asLong());
        assertEquals(9609, plan.path("totalCashAmount").asLong());
        assertEquals(2, plan.path("orders").size());
        assertPlannedOrder(plan.path("orders").get(0), first, 5002, 999, 4003);
        assertPlannedOrder(plan.path("orders").get(1), second, 7004, 1398, 5606);
        assertEquals(1000, pointBalance(a));
        String firstKey = key();
        settle(a, first, List.of(pay(4, 999), pay(5, 4003)), a.member(), firstKey);
        assertEquals(707, pointBalance(a), "1000-333 used+40 earned from cash4003");
        settle(a, first, List.of(pay(4, 999), pay(5, 4003)), a.member(), firstKey);
        assertEquals(707, pointBalance(a));
        settle(a, second, List.of(pay(4, 1398), pay(5, 5606)), a.member(), key());
        assertEquals(297, pointBalance(a), "1000-333-466+40+56; cents are not point counts");
        assertPointFlows(first, -333, 40);
        assertPointFlows(second, -466, 56);
        assertPaid(a, first, Map.of(4, 999L, 5, 4003L));
        assertPaid(a, second, Map.of(4, 1398L, 5, 5606L));
        assertStored(a, 3000, 1000);
        trace("TC035-S1-settled", Map.of("first", snapshot(a, first), "second", snapshot(a, second)));
    }

    @Test
    @DisplayName("TC036-S1 / AD003: K05 and ordinary same-line HTTPs overlap; SKU returns exactly once")
    void kitchenAndOrdinaryRefundRaceForSameSkuLineAndRestockOnlyOnce() throws Exception {
        long sku = a.base() + 11, stock = a.base() + 12;
        jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'QA-SKU',0,1)", sku, a.id(), a.dish());
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        jdbc.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty,version) VALUES(?,?,?,?,3,0,0)", stock, a.id(), sku, today);
        String no = create(a, sku);
        settle(a, no, List.of(pay(5, 10001)), null, key());
        long priced = scalar("SELECT id FROM order_item WHERE merchant_id=? AND order_id=?", a.id(), orderId(a, no));
        long kitchen = scalar("SELECT ki.id FROM kitchen_order_item ki JOIN kitchen_order ko ON ko.id=ki.kitchen_order_id AND ko.merchant_id=ki.merchant_id WHERE ko.merchant_id=? AND ko.order_id=?", a.id(), orderId(a, no));
        String kitchenKey = key(), ordinaryKey = key();
        Map<String, Object> kitchenBody = Map.of("qty", 1, "reason", "QA same SKU line race");
        Map<String, Object> ordinaryBody = Map.of("orderNo", no, "items", List.of(Map.of("orderItemId", priced, "qty", 1)), "reason", "QA same SKU line race");
        String kitchenPath = "/admin/kitchen/item/" + kitchen + "/refund";
        Tenant otherActor = secondActor(a);
        List<JsonNode> raced = raceAtOrderLock(no,
                () -> post(a, kitchenPath, kitchenBody, kitchenKey),
                () -> post(otherActor, "/admin/refund/prepare", ordinaryBody, ordinaryKey));
        assertEquals(1, raced.stream().filter(r -> r.path("code").asInt(-1) == 0).count(), raced.toString());
        JsonNode refused = raced.get(0).path("code").asInt() == 0 ? raced.get(1) : raced.get(0);
        assertCode(refused, 3008);
        assertEquals(1, scalar("SELECT SUM(roi.qty) FROM refund_order_item roi JOIN refund_order ro ON ro.merchant_id=roi.merchant_id AND ro.refund_no=roi.refund_no WHERE ro.merchant_id=? AND ro.order_no=? AND ro.status=0", a.id(), no));
        assertSkuState(no, stock, sku, priced, kitchen, 1, 0);

        // If ordinary preparation won, explicitly cancel it so this case always completes a real cash K05.
        JsonNode k05;
        if (raced.get(0).path("code").asInt() == 0) {
            k05 = raced.get(0).path("data");
        } else {
            cancel(otherActor, raced.get(1).path("data"));
            assertSkuState(no, stock, sku, priced, kitchen, 1, 0);
            JsonNode prepared = post(a, kitchenPath, kitchenBody, kitchenKey);
            assertCode(prepared, 0);
            k05 = prepared.path("data");
        }
        assertEquals(kitchen, k05.path("sourceKitchenItemId").asLong());
        assertEquals(10001, k05.path("cashAmount").asLong());
        assertEquals(priced, k05.path("items").get(0).path("orderItemId").asLong());
        JsonNode replayed = post(a, kitchenPath, kitchenBody, kitchenKey);
        assertCode(replayed, 0);
        assertEquals(k05.path("refundNo"), replayed.path("data").path("refundNo"));
        assertSkuState(no, stock, sku, priced, kitchen, 1, 0);
        complete(a, k05);
        assertCode(confirm(a, k05), 0);
        assertCode(post(a, kitchenPath, kitchenBody, kitchenKey), 0);
        JsonNode after = post(a, "/admin/refund/prepare", ordinaryBody, key());
        assertTrue(Set.of(3007, 3008).contains(after.path("code").asInt(-1)), after.toString());
        assertSkuState(no, stock, sku, priced, kitchen, 0, 1);
        assertEquals(3, scalar("SELECT status FROM kitchen_order_item WHERE id=? AND merchant_id=?", kitchen, a.id()));
        assertEquals(1, scalar("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=1", a.id(), no));
        assertEquals(10001, successfulRefunds(a, no));
        assertEquals(Map.of(5, 10001L), refundedChannels(a, no));
        trace("TC036-S1-stock", rows("SELECT * FROM order_sku_occupation WHERE merchant_id=? AND order_id=?", a.id(), orderId(a, no)));
    }

    @ParameterizedTest(name = "TC039-S1 signed refund notifications in {0}")
    @ValueSource(strings = {"PREPARED", "CANCELLED"})
    @DisplayName("AD001/BUG009: legitimate wx-positive/cash-zero unconfirmed plan cannot advance or reverse")
    void signedRefundNotificationsCannotAdvancePreparedOrCancelledWxPlan(String phase) throws Exception {
        installSigningConfig();
        String memberToken = jwt.generate(a.member(), TokenType.MEMBER, a.id(), false, Set.of());
        JsonNode made = request(HttpMethod.POST, "/mini/order/create", Map.of("sessionNo", a.session(),
                "items", List.of(Map.of("dishId", a.dish(), "qty", 1)), "useStored", true, "usePoint", 0), key(), memberToken);
        assertCode(made, 0);
        String no = made.path("data").path("orderNo").asText();
        assertEquals(6001, scalar("SELECT wxpay_amount FROM `order` WHERE merchant_id=? AND order_no=?", a.id(), no));
        JsonNode prepay = request(HttpMethod.POST, "/mini/order/" + no + "/prepay", null, null, memberToken);
        assertCode(prepay, 0);
        String paymentNo = prepay.path("data").path("paymentNo").asText();
        assertFalse(paymentNo.isBlank());
        var paid = json.createObjectNode();
        paid.put("appid", APP_ID).put("mchid", MCH_ID).put("out_trade_no", paymentNo)
                .put("transaction_id", "WX-SUP-" + key()).put("trade_state", "SUCCESS");
        paid.putObject("amount").put("total", 6001).put("currency", "CNY");
        signedNotify("/pay/notify/", "TRANSACTION.SUCCESS", paid);
        assertPaid(a, no, Map.of(1, 6001L, 2, 3000L, 3, 1000L));
        assertStored(a, 0, 0);
        JsonNode plan = preparePlan(a, prepareBody(no, 1000L), key());
        assertTrue(plan.path("wxpayAmount").asLong() > 0, "Must pass the earlier wx/cash channel guard");
        assertEquals(0, plan.path("cashAmount").asLong());
        if (phase.equals("CANCELLED")) cancel(a, plan);
        assertEquals(phase, rows("SELECT execution_phase FROM refund_order WHERE merchant_id=? AND refund_no=?", a.id(), plan.path("refundNo").asText()).get(0).get("execution_phase"));
        Map<String, Object> before = snapshot(a, no);
        for (String event : List.of("REFUND.SUCCESS", "REFUND.ABNORMAL", "REFUND.CLOSED", "REFUND.SUCCESS_OFFSET")) {
            for (int retry = 0; retry < 2; retry++) {
                var plain = json.createObjectNode();
                plain.put("mchid", MCH_ID).put("out_trade_no", paymentNo)
                        .put("out_refund_no", plan.path("refundNo").asText()).put("refund_id", "WX-REF-SUP")
                        .put("refund_status", event.substring("REFUND.".length()));
                plain.putObject("amount").put("refund", plan.path("wxpayAmount").asLong()).put("total", 6001);
                String eventId = signedNotify("/pay/refund-notify/", event, plain);
                Map<String, Object> log = jdbc.queryForMap("SELECT decrypt_status,process_status,error_msg,event_type FROM wxpay_notify_log WHERE merchant_id=? AND resource_id=?", a.id(), eventId);
                assertEquals(1, ((Number) log.get("decrypt_status")).intValue(), "Real RSA/AES input reached the business guard");
                assertEquals(2, ((Number) log.get("process_status")).intValue());
                assertEquals(event, log.get("event_type"));
                assertTrue(String.valueOf(log.get("error_msg")).contains("退款计划尚未确认"), log.toString());
                assertEquals(before, snapshot(a, no), "No stage/credential/channel/asset/flow/kitchen/confirmation-audit mutation: " + phase + " " + event);
                trace("TC039-S1-" + phase, log);
            }
        }
    }

    @Test
    @DisplayName("TC028-S1 / AD004: real enabled B login with order:refund cannot read or act on A's plan")
    void validForeignAdminIsDeniedForExistingPlanWhileOwnPlanWorks() {
        String no = create(a, null);
        settle(a, no, List.of(pay(5, 10001)), a.member(), key());
        String originalKey = key();
        Map<String, Object> body = prepareBody(no, 100L);
        JsonNode target = preparePlan(a, body, originalKey);
        Tenant b = seedTenant("T_PREPAID_R1_SUP_B", 8092000L);
        String ownNo = create(b, null);
        settle(b, ownNo, List.of(pay(5, 10001)), null, key());
        JsonNode own = preparePlan(b, prepareBody(ownNo, 100L), key());
        JsonNode control = request(HttpMethod.GET, planPath(own, null), null, null, b.token());
        assertCode(control, 0);
        assertEquals(own.path("refundNo"), control.path("data").path("refundNo"));
        Map<String, Object> before = snapshot(a, no);
        assertHidden(request(HttpMethod.GET, planPath(target, null), null, null, b.token()));
        assertHidden(request(HttpMethod.POST, planPath(target, "start"), version(target), null, b.token()));
        assertHidden(request(HttpMethod.POST, planPath(target, "confirm"), confirmBody(target), null, b.token()));
        assertHidden(request(HttpMethod.POST, planPath(target, "cancel"), version(target), null, b.token()));
        assertHidden(request(HttpMethod.POST, "/admin/refund/prepare", body, originalKey, b.token()));
        JsonNode foreignList = request(HttpMethod.GET, "/admin/refund/plans?page=1&pageSize=20", null, null, b.token());
        assertCode(foreignList, 0);
        assertEquals(1, foreignList.path("data").path("total").asLong());
        assertEquals(own.path("refundNo"), foreignList.path("data").path("records").get(0).path("refundNo"));
        assertEquals(before, snapshot(a, no), "A remains unchanged after valid foreign access and action attempts");
        complete(b, own);
        assertEquals(100, successfulRefunds(b, ownNo));
        assertEquals(before, snapshot(a, no), "B's successful own-plan action is a positive authorization control");
        JsonNode recovered = post(a, "/admin/refund/prepare", body, originalKey);
        assertCode(recovered, 0);
        assertEquals(target.path("refundNo"), recovered.path("data").path("refundNo"));
        complete(a, target);
        assertEquals(100, successfulRefunds(a, no));
        trace("TC028-S1-valid-tenant-isolation", Map.of("A", snapshot(a, no), "B", snapshot(b, ownNo)));
    }

    private Tenant seedTenant(String merchantNo, long base) {
        jdbc.update("INSERT INTO merchant(merchant_no,name,status) VALUES(?,'QA补测商户',1)", merchantNo);
        long id = scalar("SELECT id FROM merchant WHERE merchant_no=?", merchantNo);
        createdTenants.add(id);
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'qa-supplement',?,1,1,'ALL')", base + 30, id, new BCryptPasswordEncoder().encode(PASSWORD));
        jdbc.update("INSERT INTO shop(id,merchant_id,name,business_status,status) VALUES(?,?,'QA补测店',1,1)", base + 1, id);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,status) VALUES(?,?,?,'大厅',1)", base + 2, id, base + 1);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,'SUP01',4,?,0)", base + 3, id, base + 1, base + 2, "qa-supplement-" + base);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'QA补测菜',1,10001,1,0)", base + 10, id, base + 1);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,?,'QA补测会员',1)", base + 20, id, "qa-supplement-member-" + base);
        jdbc.update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,status) VALUES(?,?,?,3000,1000,1)", base + 21, id, base + 20);
        jdbc.update("INSERT INTO point_rule_config(id,merchant_id,base_type,point_per_yuan,max_deduct_percent,point_value,status) VALUES(?,?,1,1,20,1,1)", base + 22, id);
        JsonNode login = request(HttpMethod.POST, "/admin/login", Map.of("merchantNo", merchantNo, "username", "qa-supplement", "password", PASSWORD), null, null);
        assertCode(login, 0);
        assertEquals(1, login.path("data").path("merchantStatus").asInt());
        boolean refundPermission = false;
        for (JsonNode permission : login.path("data").path("permissions")) {
            if (permission.asText().equals("order:refund")) refundPermission = true;
        }
        assertTrue(refundPermission, "Real login must issue order:refund from the seeded permission dictionary");
        String token = login.path("data").path("token").asText();
        assertFalse(token.isBlank());
        JsonNode opened = request(HttpMethod.POST, "/admin/table/open", Map.of("tableId", base + 3, "peopleCount", 2), key(), token);
        assertCode(opened, 0);
        String session = opened.path("data").path("sessionNo").asText();
        FixtureActors.bindMember(jdbc,id,session,base+20);
        assertFalse(session.isBlank());
        return new Tenant(id, base, token, session);
    }

    /** Different authorized actors reach the same business lock; same-actor writes now serialize at the actor guard. */
    private Tenant secondActor(Tenant original) {
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'qa-supplement-second',?,1,1,'ALL')",original.base()+31,original.id(),new BCryptPasswordEncoder().encode(PASSWORD));
        String merchantNo=jdbc.queryForObject("SELECT merchant_no FROM merchant WHERE id=?",String.class,original.id());
        JsonNode login=request(HttpMethod.POST,"/admin/login",Map.of("merchantNo",merchantNo,"username","qa-supplement-second","password",PASSWORD),null,null);assertCode(login,0);
        return new Tenant(original.id(),original.base(),login.path("data").path("token").asText(),original.session());
    }

    /** Autocommit table-lock coordinator is separate from both HTTP entry transactions. */
    private List<JsonNode> raceAtOrderLock(String no, Callable<JsonNode> first, Callable<JsonNode> second) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (Connection gate = dataSource.getConnection()) {
            assertTrue(gate.getAutoCommit(), "Coordinator must have no outer transaction");
            gate.setNetworkTimeout(Runnable::run, 15000);
            try (var statement = gate.createStatement(); var target = statement.executeQuery("SELECT @@port,DATABASE(),@@datadir")) {
                assertTrue(target.next());
                assertEquals(OwnedQaDatabase.port(), target.getInt(1), "Exclusive QA environment only");
                assertEquals("dining_saas", target.getString(2));
                assertEquals(OwnedQaDatabase.dataDir(), target.getString(3));
            }
            try {
                try (var statement = gate.createStatement()) {
                    statement.setQueryTimeout(10);
                    statement.execute("LOCK TABLES `order` READ");
                }
                var one = pool.submit(() -> { ready.countDown(); assertTrue(start.await(10, TimeUnit.SECONDS)); return first.call(); });
                var two = pool.submit(() -> { ready.countDown(); assertTrue(start.await(10, TimeUnit.SECONDS)); return second.call(); });
                assertTrue(ready.await(10, TimeUnit.SECONDS));
                start.countDown();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                List<Map<String, Object>> waiters = List.of();
                while (System.nanoTime() < deadline) {
                    waiters = rows("SELECT ID,STATE,INFO FROM information_schema.PROCESSLIST WHERE ID<>CONNECTION_ID() AND INFO LIKE ? AND UPPER(INFO) LIKE '%FOR UPDATE%' AND LOWER(STATE) LIKE '%lock%'", "%" + no + "%");
                    if (waiters.stream().map(row -> ((Number) row.get("ID")).longValue()).distinct().count() >= 2) break;
                    if (one.isDone() || two.isDone()) break;
                    Thread.sleep(25);
                }
                trace("two-real-http-order-lock-waiters-" + no, waiters);
                assertEquals(2, waiters.stream().map(row -> ((Number) row.get("ID")).longValue()).distinct().count(),
                        "Both real HTTP transactions must wait on the actual orderNo at different DB connections; requires LOCK TABLES and visibility of own PROCESSLIST");
                assertFalse(one.isDone());
                assertFalse(two.isDone());
                try (var statement = gate.createStatement()) { statement.setQueryTimeout(10); statement.execute("UNLOCK TABLES"); }
                return List.of(one.get(25, TimeUnit.SECONDS), two.get(25, TimeUnit.SECONDS));
            } finally {
                start.countDown();
                try (var statement = gate.createStatement()) { statement.setQueryTimeout(10); statement.execute("UNLOCK TABLES"); }
            }
        } finally {
            start.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        }
    }

    private void installSigningConfig() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        signingKey = generator.generateKeyPair();
        String privatePem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(signingKey.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----";
        String publicPem = "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(signingKey.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----";
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat',?,?,?,?,?,?,1)", a.base() + 80, a.id(), APP_ID, MCH_ID, cipher.encryptString(API_KEY), cipher.encryptString(privatePem), SERIAL, NOTIFY_TOKEN);
        jdbc.update("INSERT INTO wxpay_platform_cert(id,merchant_id,serial_no,cert_pem,effective_at,expire_at,status) VALUES(?,?,?,?,UTC_TIMESTAMP()+INTERVAL 8 HOUR-INTERVAL 1 DAY,UTC_TIMESTAMP()+INTERVAL 8 HOUR+INTERVAL 30 DAY,1)", a.base() + 81, a.id(), SERIAL, publicPem);
    }

    private String signedNotify(String endpoint, String event, JsonNode plain) throws Exception {
        String nonce = "abcdefghijkl", eventId = "QA-SUP-" + key();
        var envelope = json.createObjectNode();
        envelope.put("id", eventId).put("event_type", event);
        var resource = envelope.putObject("resource");
        resource.put("associated_data", "transaction").put("nonce", nonce)
                .put("ciphertext", WxPayV3Crypto.encryptAesGcm(API_KEY, "transaction", nonce, json.writeValueAsString(plain)));
        String raw = json.writeValueAsString(envelope), timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(signingKey.getPrivate());
        signature.update((timestamp + "\n" + nonce + "\n" + raw + "\n").getBytes(StandardCharsets.UTF_8));
        HttpHeaders headers = headers(null, null);
        headers.set("Wechatpay-Serial", SERIAL);
        headers.set("Wechatpay-Signature", Base64.getEncoder().encodeToString(signature.sign()));
        headers.set("Wechatpay-Timestamp", timestamp);
        headers.set("Wechatpay-Nonce", nonce);
        var response = http.exchange(endpoint + NOTIFY_TOKEN, HttpMethod.POST, new HttpEntity<>(raw, headers), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("SUCCESS", response.getBody().path("code").asText(), "ACK does not by itself mean refund execution");
        return eventId;
    }

    private void assertChannelReservations(String no, Map<Integer, Long> original, boolean exhausts) {
        Map<Integer, String> columns = Map.of(2, "stored_principal_amount", 3, "stored_gift_amount", 5, "cash_amount");
        for (var entry : original.entrySet()) {
            int channel = entry.getKey();
            long succeeded = scalar("SELECT COALESCE(SUM(refunded_amount),0) FROM order_payment WHERE merchant_id=? AND order_id=? AND pay_channel=?", a.id(), orderId(a, no), channel);
            long pending = scalar("SELECT COALESCE(SUM(" + columns.get(channel) + "),0) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=0", a.id(), no);
            long successPlans = scalar("SELECT COALESCE(SUM(" + columns.get(channel) + "),0) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=1", a.id(), no);
            assertEquals(successPlans, succeeded, "Successful plan/channel ledgers agree for channel" + channel);
            assertTrue(succeeded >= 0 && pending >= 0 && succeeded + pending <= entry.getValue(), "Success+pending cannot exceed original channel" + channel);
            if (exhausts) assertEquals(entry.getValue().longValue(), succeeded + pending, "Full prepared/completed total consumes exact original channel" + channel);
            trace("channel-reservation-" + channel, Map.of("success", succeeded, "pending", pending, "original", entry.getValue()));
        }
    }

    private void assertSkuState(String no, long stock, long sku, long item, long kitchen, long sold, long refunded) {
        assertEquals(sold, scalar("SELECT sold_qty FROM sku_stock WHERE merchant_id=? AND id=?", a.id(), stock));
        var occupation = jdbc.queryForMap("SELECT qty,refunded_qty,stock_date FROM order_sku_occupation WHERE merchant_id=? AND order_id=? AND sku_id=?", a.id(), orderId(a, no), sku);
        assertEquals(1, ((Number) occupation.get("qty")).longValue());
        assertEquals(refunded, ((Number) occupation.get("refunded_qty")).longValue());
        assertEquals(refunded, scalar("SELECT refund_qty FROM order_item WHERE merchant_id=? AND id=?", a.id(), item));
        assertEquals(refunded, scalar("SELECT refunded_qty FROM kitchen_order_item WHERE merchant_id=? AND id=?", a.id(), kitchen));
    }

    private void assertPointFlows(String no, long used, long earned) {
        List<Map<String, Object>> use = rows("SELECT amount FROM point_flow WHERE merchant_id=? AND biz_no=? AND biz_type=2", a.id(), no);
        List<Map<String, Object>> earn = rows("SELECT amount FROM point_flow WHERE merchant_id=? AND biz_no=? AND biz_type=1", a.id(), no);
        assertEquals(1, use.size());
        assertEquals(used, ((Number) use.get(0).get("amount")).longValue());
        assertEquals(1, earn.size());
        assertEquals(earned, ((Number) earn.get(0).get("amount")).longValue());
    }

    private void assertPlannedOrder(JsonNode order, String no, long pay, long point, long cash) {
        assertEquals(no, order.path("orderNo").asText());
        assertEquals(pay, order.path("payAmount").asLong());
        assertEquals(point, order.path("pointCapAmount").asLong());
        assertEquals(cash, order.path("cashAmount").asLong());
        Map<Integer, Long> channels = new LinkedHashMap<>();
        for (JsonNode p : order.path("payments")) assertNull(channels.put(p.path("channel").asInt(), p.path("amount").asLong()));
        assertEquals(Map.of(4, point, 5, cash), channels);
    }

    private void assertPaid(Tenant tenant, String no, Map<Integer, Long> expected) {
        assertEquals(1, scalar("SELECT status FROM `order` WHERE merchant_id=? AND order_no=?", tenant.id(), no));
        Map<Integer, Long> actual = new LinkedHashMap<>();
        for (var p : rows("SELECT pay_channel,amount,status FROM order_payment WHERE merchant_id=? AND order_id=? AND amount>0", tenant.id(), orderId(tenant, no))) {
            assertTrue(((Number) p.get("status")).intValue() > 0);
            assertNull(actual.put(((Number) p.get("pay_channel")).intValue(), ((Number) p.get("amount")).longValue()));
        }
        assertEquals(expected, actual);
        assertEquals(expected.values().stream().mapToLong(Long::longValue).sum(), scalar("SELECT pay_amount FROM `order` WHERE merchant_id=? AND order_no=?", tenant.id(), no));
        assertEquals(1, scalar("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=? AND order_id=?", tenant.id(), orderId(tenant, no)));
    }

    private Map<String, Object> snapshot(Tenant tenant, String no) {
        Map<String, Object> result = new LinkedHashMap<>();
        long order = orderId(tenant, no);
        for (String table : List.of("order_payment", "order_item", "order_sku_occupation", "kitchen_order")) {
            result.put(table, rows("SELECT * FROM `" + table + "` WHERE merchant_id=? AND order_id=? ORDER BY id", tenant.id(), order));
        }
        result.put("order", rows("SELECT * FROM `order` WHERE merchant_id=? AND id=?", tenant.id(), order));
        result.put("refund", rows("SELECT * FROM refund_order WHERE merchant_id=? AND order_no=? ORDER BY id", tenant.id(), no));
        result.put("refund_items", rows("SELECT roi.* FROM refund_order_item roi JOIN refund_order ro ON ro.merchant_id=roi.merchant_id AND ro.refund_no=roi.refund_no WHERE ro.merchant_id=? AND ro.order_no=? ORDER BY roi.id", tenant.id(), no));
        for (String table : List.of("kitchen_order_item", "stored_account", "point_account", "member_growth", "stored_flow", "point_flow", "growth_flow", "dining_session")) {
            result.put(table, rows("SELECT * FROM `" + table + "` WHERE merchant_id=? ORDER BY id", tenant.id()));
        }
        result.put("confirmation_audit", rows("SELECT * FROM admin_operation_log WHERE merchant_id=? AND module='refund' ORDER BY id", tenant.id()));
        return result;
    }

    private String create(Tenant tenant, Long sku) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("dishId", tenant.dish()); line.put("qty", 1);
        if (sku != null) line.put("skuId", sku);
        JsonNode result = post(tenant, "/admin/order/create", Map.of("sessionNo", tenant.session(), "items", List.of(line)), key());
        assertCode(result, 0);
        String no = result.path("data").path("orderNo").asText();
        assertFalse(no.isBlank());
        return no;
    }

    private void settle(Tenant tenant, String no, List<Map<String, Object>> payments, Long member, String idem) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderNo", no); body.put("payments", payments);
        if (member != null) body.put("memberId", member);
        assertCode(post(tenant, "/admin/order/settle", body, idem), 0);
    }
    private Map<String, Object> pay(int channel, long amount) { return Map.of("channel", channel, "amount", amount); }
    private Map<String, Object> prepareBody(String no, Long amount) { return Map.of("orderNo", no, "reason", "QA supplemental refund", "refundAmount", amount); }
    private JsonNode preparePlan(Tenant tenant, Object body, String idem) {
        JsonNode response = post(tenant, "/admin/refund/prepare", body, idem);
        assertCode(response, 0);
        assertEquals("PREPARED", response.path("data").path("executionPhase").asText());
        assertEquals(1, response.path("data").path("planVersion").asInt());
        return response.path("data");
    }
    private String planPath(JsonNode plan, String action) { return "/admin/refund/" + plan.path("refundNo").asText() + (action == null ? "" : "/" + action); }
    private Map<String, Object> version(JsonNode plan) { return Map.of("planVersion", plan.path("planVersion").asInt()); }
    private Map<String, Object> confirmBody(JsonNode plan) { return Map.of("planVersion", plan.path("planVersion").asInt(), "confirmedCashAmount", plan.path("cashAmount").asLong(), "cashRefundConfirmed", plan.path("cashAmount").asLong() > 0); }
    private JsonNode confirm(Tenant tenant, JsonNode plan) { return post(tenant, planPath(plan, "confirm"), confirmBody(plan), null); }
    private void cancel(Tenant tenant, JsonNode plan) { assertCode(post(tenant, planPath(plan, "cancel"), version(plan), null), 0); }
    private void complete(Tenant tenant, JsonNode plan) {
        if (plan.path("cashAmount").asLong() > 0) assertCode(post(tenant, planPath(plan, "start"), version(plan), null), 0);
        JsonNode completed = confirm(tenant, plan);
        assertCode(completed, 0);
        assertEquals("COMPLETED", completed.path("data").path("executionPhase").asText());
    }
    private JsonNode post(Tenant tenant, String path, Object body, String idem) { return request(HttpMethod.POST, path, body, idem, tenant.token()); }
    private JsonNode request(HttpMethod method, String path, Object body, String idem, String auth) {
        var response = http.exchange(path, method, new HttpEntity<>(body, headers(auth, idem)), String.class);
        assertNotNull(response.getBody(), "HTTP body " + path);
        try { return json.readTree(response.getBody()); }
        catch (Exception e) { throw new AssertionError(path + " returned non-JSON: " + response.getBody(), e); }
    }
    private HttpHeaders headers(String auth, String idem) {
        var headers = new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        if (auth != null) headers.setBearerAuth(auth);
        if (idem != null) headers.set("Idempotency-Key", idem);
        return headers;
    }
    private void assertHidden(JsonNode response) { assertCode(response, 2003); assertTrue(response.path("data").isNull() || response.path("data").isMissingNode(), response.toString()); }
    private static void assertCode(JsonNode response, int code) { assertEquals(code, response.path("code").asInt(-1), response.toString()); }
    private long scalar(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    private List<Map<String, Object>> rows(String sql, Object... args) { return jdbc.queryForList(sql, args); }
    private long orderId(Tenant tenant, String no) { return scalar("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?", tenant.id(), no); }
    private long successfulRefunds(Tenant tenant, String no) { return scalar("SELECT COALESCE(SUM(refund_amount),0) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=1", tenant.id(), no); }
    private long pointBalance(Tenant tenant) { return scalar("SELECT COALESCE(SUM(balance),0) FROM point_account WHERE merchant_id=? AND member_id=?", tenant.id(), tenant.member()); }
    private Map<Integer, Long> refundedChannels(Tenant tenant, String no) {
        Map<Integer, Long> channels = new LinkedHashMap<>();
        for (var row : rows("SELECT pay_channel,refunded_amount FROM order_payment WHERE merchant_id=? AND order_id=? AND amount>0", tenant.id(), orderId(tenant, no))) channels.put(((Number) row.get("pay_channel")).intValue(), ((Number) row.get("refunded_amount")).longValue());
        return channels;
    }
    private void assertStored(Tenant tenant, long principal, long gift) {
        var row = jdbc.queryForMap("SELECT balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE merchant_id=? AND id=?", tenant.id(), tenant.account());
        assertEquals(principal, ((Number) row.get("balance")).longValue());
        assertEquals(gift, ((Number) row.get("gift_balance")).longValue());
        assertEquals(0, ((Number) row.get("frozen_principal")).longValue());
        assertEquals(0, ((Number) row.get("frozen_gift")).longValue());
    }
    private static String key() { return UUID.randomUUID().toString(); }
    private void trace(String label, Object value) {
        try { System.out.println("QA_R1_SUPPLEMENT " + label + " " + json.writeValueAsString(value)); }
        catch (Exception e) { throw new AssertionError(e); }
    }
}
