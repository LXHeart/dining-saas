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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.dining.saas.module.pay.crypto.SecretCipher;
import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Duration;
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

/** IF-PRE v1.3 round-1 plan/state/binding regressions. Real HTTP and MySQL; no outer transaction or mocked persistence. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrepaidPaymentBoundaryHttpTest {
    private static final String MERCHANT_NO = "T_PREPAID_BOUNDARY";
    private static final long SHOP = 8090001L, AREA = 8090002L, TABLE = 8090003L;
    private static final long DISH = 8090010L, MEMBER = 8090020L, ACCOUNT = 8090021L, ADMIN = 8090030L;
    private static final String PASSWORD = "prepaid-fixture-only-123";
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired SecretCipher secretCipher;
    @Autowired DataSource dataSource;
    @Autowired com.dining.saas.module.order.service.RefundService refundService;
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
        FixtureEntitlements.active(jdbc,merchantId);
        jdbc.update("INSERT INTO admin_user (id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES (?,?,'qa-cash',?,1,1,'ALL')",
                ADMIN, merchantId, new BCryptPasswordEncoder().encode(PASSWORD));
        jdbc.update("INSERT INTO shop (id,merchant_id,name,business_status,status) VALUES (?,?,'现金门店',1,1)", SHOP, merchantId);
        jdbc.update("INSERT INTO table_area (id,merchant_id,shop_id,name,status) VALUES (?,?,?,'大厅',1)", AREA, merchantId, SHOP);
        jdbc.update("INSERT INTO dining_table (id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES (?,?,?,?,'C01',4,'qa-prepaid-cash-table',0)", TABLE, merchantId, SHOP, AREA);
        jdbc.update("INSERT INTO dish (id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES (?,?,?,'现金验证菜',1,10001,1,0)", DISH, merchantId, SHOP);
        jdbc.update("INSERT INTO member (id,merchant_id,openid,nickname,status) VALUES (?,?,'prepaid-cash-member','现金会员',1)", MEMBER, merchantId);
        jdbc.update("INSERT INTO stored_account (id,merchant_id,member_id,balance,gift_balance,status) VALUES (?,?,?,3000,1000,1)", ACCOUNT, merchantId, MEMBER);
        jdbc.update("INSERT INTO point_rule_config (id,merchant_id,base_type,point_per_yuan,max_deduct_percent,point_value,status) VALUES (?, ?,1,1,20,1,1)", 8090022L, merchantId);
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
        FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM payment_admission_attempt WHERE merchant_id=?",merchantId);
        for (String table : List.of("idempotent_record", "idempotent_commit", "local_message", "kitchen_order_item", "kitchen_order",
                "admin_operation_log", "wxpay_notify_log", "wxpay_platform_cert", "merchant_pay_config", "payment_order", "refund_order_item", "refund_order", "order_sku_occupation", "order_payment",
                "order_discount", "order_item", "order", "stored_flow", "point_flow", "growth_flow", "member_growth", "point_account",
                "point_rule_config", "stored_account", "member", "sku_stock", "sku", "dish", "dining_session_participant", "dining_session", "dining_table", "table_area", "shop", "admin_user")) {
            jdbc.update("DELETE FROM `" + table + "` WHERE merchant_id=?", merchantId);
        }
        jdbc.update("DELETE FROM merchant WHERE id=?", merchantId);
    }



    @Autowired com.dining.saas.module.pay.service.PaymentService paymentService;

    @Test
    @DisplayName("AD006/TC031: unknown remote prepay leaves committed intent and reuses original paymentNo")
    void unknownGatewayResultDoesNotReleasePaymentIntent() throws Exception {
        insertValidPayConfig();String memberAuth=jwt.generate(MEMBER,TokenType.MEMBER,merchantId,false,Set.of());
        JsonNode made=request(HttpMethod.POST,"/mini/order/create",createBody(),key(),memberAuth);assertCode(made,0);
        String no=made.path("data").path("orderNo").asText();
        Object target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(paymentService);
        Object original=org.springframework.test.util.ReflectionTestUtils.getField(target,"wxPayGateway");
        var gateway=org.mockito.Mockito.mock(com.dining.saas.module.pay.gateway.WxPayGateway.class);
        org.mockito.Mockito.when(gateway.jsapiPrepay(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any()))
                .thenThrow(new com.dining.saas.module.pay.gateway.WxPayGateway.WxPayException("NETWORK_ERROR","accepted then response lost"));
        String paymentNo;
        org.springframework.test.util.ReflectionTestUtils.setField(target,"wxPayGateway",gateway);
        try {
            JsonNode failure=request(HttpMethod.POST,"/mini/order/"+no+"/prepay",null,null,memberAuth);assertCode(failure,3009);
            assertTrue(failure.path("message").asText(failure.path("msg").asText()).contains("原支付单"),failure.toString());
            var rows=jdbc.queryForList("SELECT payment_no,amount,status,mch_id,appid,expire_at FROM payment_order WHERE merchant_id=? AND order_no=?",merchantId,no);
            assertEquals(1,rows.size());var intent=rows.get(0);paymentNo=intent.get("payment_no").toString();
            assertEquals(10001,((Number)intent.get("amount")).longValue());assertEquals(0,((Number)intent.get("status")).intValue());
            assertEquals("1900000109",intent.get("mch_id"));assertEquals("wx-r1-http",intent.get("appid"));assertNotNull(intent.get("expire_at"));
            assertPending(no);assertStored(3000,1000,0,0);
            trace("AD006-remote-unknown-committed",rows);
        } finally {org.springframework.test.util.ReflectionTestUtils.setField(target,"wxPayGateway",original);}
        JsonNode recovered=request(HttpMethod.POST,"/mini/order/"+no+"/prepay",null,null,memberAuth);assertCode(recovered,0);
        assertEquals(paymentNo,recovered.path("data").path("paymentNo").asText());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=? AND order_no=?",Integer.class,merchantId,no));
        assertPending(no);trace("AD006-remote-original-intent-reused",recovered);
    }

    @Test
    @DisplayName("AD006/TC031: actual HTTP cancellation while external prepay waits cannot return payable parameters")
    void cancelWhileRemotePrepayWaitsRevalidatesBeforeReturn() throws Exception {
        insertValidPayConfig();String memberAuth=jwt.generate(MEMBER,TokenType.MEMBER,merchantId,false,Set.of());
        JsonNode made=request(HttpMethod.POST,"/mini/order/create",createBody(),key(),memberAuth);assertCode(made,0);String no=made.path("data").path("orderNo").asText();
        Object target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(paymentService);Object original=org.springframework.test.util.ReflectionTestUtils.getField(target,"wxPayGateway");
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        var gateway=org.mockito.Mockito.mock(com.dining.saas.module.pay.gateway.WxPayGateway.class);
        org.mockito.Mockito.when(gateway.jsapiPrepay(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any()))
                .thenAnswer(call->{entered.countDown();assertTrue(release.await(15,TimeUnit.SECONDS));return "wx-qa-accepted-before-cancel";});
        org.springframework.test.util.ReflectionTestUtils.setField(target,"wxPayGateway",gateway);
        try {
            var waiting=pool.submit(()->request(HttpMethod.POST,"/mini/order/"+no+"/prepay",null,null,memberAuth));
            assertTrue(entered.await(10,TimeUnit.SECONDS));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=? AND order_no=? AND status=0",Integer.class,merchantId,no),"Intent committed before external call");
            JsonNode canceled=request(HttpMethod.POST,"/mini/order/"+no+"/cancel",null,null,memberAuth);assertCode(canceled,0);
            release.countDown();JsonNode result=waiting.get(15,TimeUnit.SECONDS);assertCode(result,3007);
            assertEquals(4,orderLong(no,"status"));assertEquals(0,kitchen(no));assertStored(3000,1000,0,0);
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=? AND order_no=?",Integer.class,merchantId,no),"Unknown old intent must remain for late-payment accounting");
            trace("AD006-cancel-external-prepay",Map.of("cancel",canceled,"prepay",result,"intent",jdbc.queryForList("SELECT * FROM payment_order WHERE merchant_id=? AND order_no=?",merchantId,no)));
        } finally {release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));org.springframework.test.util.ReflectionTestUtils.setField(target,"wxPayGateway",original);}
    }

    @ParameterizedTest(name="AD006 late signed payment: legacy intent status {0}")
    @ValueSource(ints={0,2})
    void verifiedLatePaymentIsReadableWithoutChangingCashOrKitchen(int oldStatus) throws Exception {
        insertValidPayConfig();String no=create();assertCode(post("/admin/order/settle",settleBody(no,List.of(pay(5,10001)),MEMBER),key()),0);
        String paymentNo="P-QA-LATE-"+oldStatus;
        // A precisely modelled historical r1 race: cash has committed while an old WeChat intent survives.
        // status=2 is the closed legacy alternative; neither fixture claims the new prepay API can create it.
        jdbc.update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,pay_type,expire_at) VALUES(8090082,?,?,?,'1900000109','wx-r1-http',10001,?,1,DATE_ADD(NOW(),INTERVAL 10 MINUTE))",merchantId,no,paymentNo,oldStatus);
        var gen=java.security.KeyPairGenerator.getInstance("RSA");gen.initialize(2048);var pair=gen.generateKeyPair();
        String pem="-----BEGIN PUBLIC KEY-----\n"+java.util.Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(pair.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----";
        jdbc.update("INSERT INTO wxpay_platform_cert(id,merchant_id,serial_no,cert_pem,effective_at,expire_at,status) VALUES(8090083,?,'QA_LATE_SERIAL',?,UTC_TIMESTAMP()+INTERVAL 8 HOUR-INTERVAL 1 DAY,UTC_TIMESTAMP()+INTERVAL 8 HOUR+INTERVAL 30 DAY,1)",merchantId,pem);
        var plain=json.createObjectNode();plain.put("appid","wx-r1-http");plain.put("mchid","1900000109");plain.put("out_trade_no",paymentNo);plain.put("transaction_id","WX-QA-LATE-"+oldStatus);plain.put("trade_state","SUCCESS");plain.putObject("amount").put("total",10001).put("currency","CNY");
        String nonce="abcdefghijkl";String encrypted=com.dining.saas.module.pay.crypto.WxPayV3Crypto.encryptAesGcm("0123456789abcdef0123456789abcdef","transaction",nonce,json.writeValueAsString(plain));
        var envelope=json.createObjectNode();envelope.put("id","QA-LATE-EVENT-"+oldStatus);envelope.put("event_type","TRANSACTION.SUCCESS");var resource=envelope.putObject("resource");resource.put("associated_data","transaction");resource.put("nonce",nonce);resource.put("ciphertext",encrypted);
        String raw=json.writeValueAsString(envelope);String stamp=String.valueOf(System.currentTimeMillis()/1000);
        var signature=java.security.Signature.getInstance("SHA256withRSA");signature.initSign(pair.getPrivate());signature.update((stamp+"\n"+nonce+"\n"+raw+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        HttpHeaders headers=new HttpHeaders();headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);headers.set("Wechatpay-Serial","QA_LATE_SERIAL");headers.set("Wechatpay-Signature",java.util.Base64.getEncoder().encodeToString(signature.sign()));headers.set("Wechatpay-Timestamp",stamp);headers.set("Wechatpay-Nonce",nonce);
        for(int retry=0;retry<2;retry++) {
            var notified=http.exchange("/pay/notify/r1notifytoken0000000000000000000",HttpMethod.POST,new HttpEntity<>(raw,headers),JsonNode.class);
            assertEquals(200,notified.getStatusCode().value());assertEquals("SUCCESS",notified.getBody().path("code").asText());
        }
        assertPaidCash(no,10001);assertEquals(1,kitchen(no));assertEquals(100,pointBalance());assertEquals(0,count("refund_order"));
        var fact=jdbc.queryForMap("SELECT status,wx_transaction_id,notify_at FROM payment_order WHERE merchant_id=? AND order_no=?",merchantId,no);
        assertEquals(oldStatus==2?2:1,((Number)fact.get("status")).intValue());assertEquals("WX-QA-LATE-"+oldStatus,fact.get("wx_transaction_id"));assertNotNull(fact.get("notify_at"));
        JsonNode anomalies=get("/admin/order/"+no+"/payment-anomalies");assertCode(anomalies,0);assertEquals(no,anomalies.path("data").path("orderNo").asText());assertEquals(2,anomalies.path("data").path("records").size());
        for(JsonNode a:anomalies.path("data").path("records")){assertEquals(10001,a.path("amount").asLong());assertEquals(paymentNo,a.path("paymentNo").asText());assertEquals("WX-QA-LATE-"+oldStatus,a.path("transactionId").asText());assertEquals("LATE_PAYMENT_CONFLICT",a.path("exceptionCode").asText());}
        assertFalse(anomalies.toString().contains("rawBody"));assertFalse(anomalies.toString().contains("apiV3Key"));
        String view=jwt.generate(ADMIN,TokenType.ADMIN,merchantId,false,Set.of("kitchen:view"));assertCode(request(HttpMethod.GET,"/admin/order/"+no+"/payment-anomalies",null,null,view),2003);
        String foreignNo="T_QA_LATE_"+UUID.randomUUID().toString().substring(0,8);jdbc.update("INSERT INTO merchant(merchant_no,name,status) VALUES(?,'异常隔离商户',1)",foreignNo);Long foreign=jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no=?",Long.class,foreignNo);
        try {jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(8090098,?,'foreign-qa','not-used',1,1,'ALL')",foreign);String foreignToken=jwt.generate(8090098L,TokenType.ADMIN,foreign,true,Set.of("order:refund"));JsonNode denied=request(HttpMethod.GET,"/admin/order/"+no+"/payment-anomalies",null,null,foreignToken);assertCode(denied,2003);assertTrue(denied.path("data").isNull());}
        finally {jdbc.update("DELETE FROM admin_user WHERE merchant_id=?",foreign);jdbc.update("DELETE FROM merchant WHERE id=?",foreign);}
        trace("AD006-signed-late-payment",Map.of("oldStatus",oldStatus,"payment",fact,"anomalies",anomalies,"trustedLogs",jdbc.queryForList("SELECT biz_order_no,payment_no,wx_transaction_id,verified_amount,exception_code,process_status FROM wxpay_notify_log WHERE merchant_id=?",merchantId)));
    }

    private void insertValidPayConfig() {
        try {
            var gen=java.security.KeyPairGenerator.getInstance("RSA");gen.initialize(2048);
            String pem="-----BEGIN PRIVATE KEY-----\n"+java.util.Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(gen.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
            jdbc.update("INSERT INTO merchant_pay_config (id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                    8090080L,merchantId,"wx-r1-http","1900000109",secretCipher.encryptString("0123456789abcdef0123456789abcdef"),secretCipher.encryptString(pem),"R1SERIAL","r1notifytoken0000000000000000000");
        }catch(Exception e){throw new AssertionError(e);}
    }

    private long channelValue(JsonNode channels,int channel,String field) {
        for(JsonNode c:channels)if(c.path("channel").asInt()==channel)return c.path(field).asLong();
        return 0;
    }
    /** Binlog forbids application-user trigger creation; use the already authorized owned socket, never change global privileges. */
    private void createOwnedTrigger(String ddl) {
        OwnedQaDatabase.trigger(jdbc,merchantId,ddl);
        trace("owned-trigger-created",Map.of("target",OwnedQaDatabase.port()+" "+OwnedQaDatabase.dataDir(),"ddl",ddl));
    }
    private String ownedSql(String sql) {return OwnedQaDatabase.sql(jdbc,sql);}

    private List<Map<String,Object>> refundRows(String no) {
        return jdbc.queryForList("SELECT refund_no,order_no,operator_id,refund_amount,stored_principal_amount,stored_gift_amount,cash_amount,status,reason FROM refund_order WHERE merchant_id=? AND order_no=? ORDER BY id",merchantId,no);
    }
    private void trace(String label,Object value) {
        try { System.out.println("QA_R1 "+label+" "+json.writeValueAsString(value)); }
        catch(Exception e){throw new AssertionError(e);}
    }
    private List<List<String>> parseCsv(String csv) {
        var rows=new ArrayList<List<String>>();var row=new ArrayList<String>();var cell=new StringBuilder();boolean quoted=false;
        for(int i=0;i<csv.length();i++) {
            char c=csv.charAt(i);
            if(c=='"') {if(quoted&&i+1<csv.length()&&csv.charAt(i+1)=='"'){cell.append('"');i++;}else quoted=!quoted;}
            else if(c==','&&!quoted){row.add(cell.toString());cell.setLength(0);}
            else if((c=='\r'||c=='\n')&&!quoted){if(c=='\r'&&i+1<csv.length()&&csv.charAt(i+1)=='\n')i++;row.add(cell.toString());cell.setLength(0);if(row.size()>1||!row.get(0).isEmpty())rows.add(row);row=new ArrayList<>();}
            else cell.append(c);
        }
        assertFalse(quoted,"Unterminated quoted CSV field");
        if(cell.length()>0||!row.isEmpty()){row.add(cell.toString());rows.add(row);}return rows;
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
