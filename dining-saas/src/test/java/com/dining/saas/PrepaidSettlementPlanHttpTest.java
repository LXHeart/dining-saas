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
class PrepaidSettlementPlanHttpTest {
    private static final String MERCHANT_NO = "T_PREPAID_R1";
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
        jdbc.update("INSERT INTO admin_user (id,merchant_id,username,password_hash,is_super,status) VALUES (?,?,'qa-cash',?,1,1)",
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
        for (String table : List.of("idempotent_record", "idempotent_commit", "local_message", "kitchen_order_item", "kitchen_order",
                "admin_operation_log", "merchant_pay_config", "payment_order", "refund_order_item", "refund_order", "order_sku_occupation", "order_payment",
                "order_discount", "order_item", "order", "stored_flow", "point_flow", "growth_flow", "member_growth", "point_account",
                "point_rule_config", "stored_account", "member", "sku_stock", "sku", "dish", "dining_session_participant", "dining_session", "dining_table", "table_area", "shop", "admin_user")) {
            jdbc.update("DELETE FROM `" + table + "` WHERE merchant_id=?", merchantId);
        }
        jdbc.update("DELETE FROM merchant WHERE id=?", merchantId);
    }


    @Test
    @DisplayName("AD002/TC035: two5000/20percent orders use points1000 each, cash4000 each, actual debits once")
    void legalPointTargetIsSplitPerOrderAndSettledThroughHttp() {
        jdbc.update("UPDATE dish SET price=5000 WHERE id=?",DISH);
        jdbc.update("INSERT INTO point_account(id,merchant_id,member_id,balance) VALUES(?,?,?,2000)",8090070L,merchantId,MEMBER);
        String a=create(),b=create();
        JsonNode response=post("/admin/order/settle-plan",planBody(List.of(b,a),List.of(pay(4,2000)),MEMBER),null);assertCode(response,0);JsonNode p=response.path("data");
        assertEquals(10000,p.path("totalAmount").asLong());assertEquals(8000,p.path("totalCashAmount").asLong());
        assertEquals(1,p.path("pointValue").asInt());assertEquals(20,p.path("maxDeductPercent").asInt());
        assertEquals(2,p.path("orders").size());
        assertEquals(a,p.path("orders").get(0).path("orderNo").asText());
        for(JsonNode o:p.path("orders")) {
            assertEquals(1000,o.path("pointCapAmount").asLong());assertEquals(1000,channelValue(o.path("payments"),4,"amount"));assertEquals(4000,o.path("cashAmount").asLong());
        }
        assertEquals(2000,pointBalance());assertEquals(0,count("kitchen_order"));
        String firstKey=key();Map<String,Object> first=settleBody(a,List.of(pay(4,1000),pay(5,4000)),MEMBER);
        assertCode(post("/admin/order/settle",first,firstKey),0);assertCode(post("/admin/order/settle",first,firstKey),0);
        JsonNode next=post("/admin/order/settle-plan",planBody(List.of(b),List.of(pay(4,1000)),MEMBER),null);assertCode(next,0);
        assertEquals(1000,channelValue(next.path("data").path("orders").get(0).path("payments"),4,"amount"));
        assertCode(post("/admin/order/settle",settleBody(b,List.of(pay(4,1000),pay(5,4000)),MEMBER),key()),0);
        assertEquals(Map.of(4,1000L,5,4000L),channelPaid(a));assertEquals(Map.of(4,1000L,5,4000L),channelPaid(b));
        assertEquals(1,kitchen(a));assertEquals(1,kitchen(b));
        assertEquals(80,pointBalance(),"StrategyA earns40 points on each cash4000, original2000 points spent once");
        assertEquals(MEMBER,orderLong(a,"member_id"));assertEquals(MEMBER,orderLong(b,"member_id"));
        trace("AD002-valid-point-plan",p);
    }

    @Test
    @DisplayName("AD002: pointValue3 creates999-per-order caps; invalid unit/cap/balance reject before money")
    void pointUnitsAndInsufficientAssetsRejectBeforeAnySideEffect() {
        jdbc.update("UPDATE dish SET price=5000 WHERE id=?",DISH);
        jdbc.update("UPDATE point_rule_config SET point_value=3,max_deduct_percent=20 WHERE merchant_id=?",merchantId);
        jdbc.update("INSERT INTO point_account(id,merchant_id,member_id,balance) VALUES(?,?,?,666)",8090070L,merchantId,MEMBER);
        String a=create(),b=create();
        JsonNode ok=post("/admin/order/settle-plan",planBody(List.of(a,b),List.of(pay(4,1998)),MEMBER),null);assertCode(ok,0);
        for(JsonNode o:ok.path("data").path("orders")){assertEquals(999,o.path("pointCapAmount").asLong());assertEquals(999,channelValue(o.path("payments"),4,"amount"));}
        for(long invalid:List.of(1999L,2001L))assertNotEquals(0,post("/admin/order/settle-plan",planBody(List.of(a,b),List.of(pay(4,invalid)),MEMBER),null).path("code").asInt());
        jdbc.update("UPDATE point_account SET balance=665 WHERE merchant_id=?",merchantId);
        assertNotEquals(0,post("/admin/order/settle-plan",planBody(List.of(a,b),List.of(pay(4,1998)),MEMBER),null).path("code").asInt());
        assertEquals(0,count("kitchen_order"));assertEquals(0,orderLong(a,"status"));assertEquals(0,orderLong(b,"status"));
        assertEquals(665,pointBalance());assertStored(3000,1000,0,0);assertEquals(0,count("refund_order"));
    }

    @Test
    @DisplayName("AD005: selected member belongs to pure-cash child and is visible before each confirmation")
    void selectedMemberIsRetainedForCashOnlyChild() {
        jdbc.update("UPDATE dish SET price=5000 WHERE id=?",DISH);jdbc.update("UPDATE stored_account SET balance=5000 WHERE id=?",ACCOUNT);
        String a=create(),b=create();
        JsonNode p=post("/admin/order/settle-plan",planBody(List.of(a,b),List.of(pay(2,5000)),MEMBER),null);assertCode(p,0);
        assertEquals(5000,p.path("data").path("totalCashAmount").asLong());
        for(JsonNode o:p.path("data").path("orders"))assertEquals(MEMBER,o.path("memberId").asLong());
        assertEquals(0,p.path("data").path("orders").get(0).path("cashAmount").asLong());
        assertEquals(5000,p.path("data").path("orders").get(1).path("cashAmount").asLong());
        assertCode(post("/admin/order/settle",settleBody(a,List.of(pay(2,5000)),MEMBER),key()),0);
        JsonNode remaining=post("/admin/order/settle-plan",planBody(List.of(b),List.of(),MEMBER),null);assertCode(remaining,0);
        assertEquals(MEMBER,remaining.path("data").path("orders").get(0).path("memberId").asLong());
        assertCode(post("/admin/order/settle",settleBody(b,List.of(pay(5,5000)),MEMBER),key()),0);
        assertEquals(MEMBER,orderLong(a,"member_id"));assertEquals(MEMBER,orderLong(b,"member_id"));assertEquals(50,pointBalance());
        assertStored(0,1000,0,0);
    }

    @Test
    @DisplayName("IF01/06: mini source is not staff source; duplicated orders and selected member conflicts reject")
    void staffSourceAndPlanInputsAreRevalidatedOnRealHttp() {
        String no=create();
        assertNotEquals(0,post("/admin/order/settle-plan",planBody(List.of(no,no),List.of(),null),null).path("code").asInt());
        jdbc.update("INSERT INTO member(id,merchant_id,openid,status) VALUES(?,?,?,1)",MEMBER+1,merchantId,"qa-other-member");
        jdbc.update("UPDATE `order` SET member_id=? WHERE order_no=?",MEMBER+1,no);
        assertNotEquals(0,post("/admin/order/settle-plan",planBody(List.of(no),List.of(),MEMBER),null).path("code").asInt());
        assertNotEquals(0,post("/admin/order/settle",settleBody(no,List.of(pay(5,10001)),MEMBER),key()).path("code").asInt());
        insertValidPayConfig();String memberAuth=jwt.generate(MEMBER,TokenType.MEMBER,merchantId,false,Set.of());
        JsonNode mini=request(HttpMethod.POST,"/mini/order/create",createBody(),key(),memberAuth);assertCode(mini,0);String self=mini.path("data").path("orderNo").asText();
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE order_no=? AND created_by IS NOT NULL",Integer.class,self));
        assertNotEquals(0,post("/admin/order/settle-plan",planBody(List.of(self),List.of(),MEMBER),null).path("code").asInt());
        assertNotEquals(0,post("/admin/order/settle",settleBody(self,List.of(pay(5,10001)),MEMBER),key()).path("code").asInt());
        assertEquals(0,kitchen(self));assertEquals(0,orderLong(self,"status"));assertStored(3000,1000,0,0);
    }

    private Map<String,Object> planBody(List<String> nos,List<Map<String,Object>> assets,Long member){var b=new LinkedHashMap<String,Object>();b.put("tableId",TABLE);b.put("orderNos",nos);b.put("assetPayments",assets);if(member!=null)b.put("memberId",member);return b;}
    @Test
    @DisplayName("AD009/TC034: exported cash10001 is parsed by header with BOM, quotes and channel conservation")
    void csvCashAmountsAreParsedByHeaderAndConserve() {
        jdbc.update("UPDATE dish SET name=? WHERE id=?", "中文,\"现金\"菜", DISH);
        JsonNode made=post("/admin/order/create",Map.of("sessionNo",sessionNo,"items",List.of(Map.of("dishId",DISH,"qty",1)),"remark","中文,\"核账\""),key());
        assertCode(made,0);
        String no=made.path("data").path("orderNo").asText();
        assertCode(post("/admin/order/settle",settleBody(no,List.of(pay(5,10001)),null),key()),0);
        var response=http.exchange("/admin/report/order?dateStart="+today+"&dateEnd="+today+"&export=csv",HttpMethod.GET,new HttpEntity<>(headers(token,null)),String.class);
        assertTrue(response.getStatusCode().is2xxSuccessful());
        String raw=response.getBody(); assertNotNull(raw); assertTrue(raw.startsWith("\uFEFF"));
        List<List<String>> rows=parseCsv(raw.substring(1));
        List<String> header=rows.get(0);
        Map<String,String> row=new LinkedHashMap<>();
        List<String> cells=rows.stream().skip(1).filter(r->r.get(header.indexOf("订单号")).equals(no)).findFirst().orElseThrow();
        assertEquals(header.size(),cells.size());
        for(int i=0;i<header.size();i++)row.put(header.get(i),cells.get(i));
        trace("AD009-parsed-csv",row);
        assertEquals("中文,\"核账\"",row.get("备注"));
        assertEquals(10001,Long.parseLong(row.get("现金实付(分)")));
        assertEquals(0,Long.parseLong(row.get("微信支付(分)")));
        long sum=0;
        for(String col:List.of("积分抵现(分)","储值本金(分)","储值赠送金(分)","微信支付(分)","现金实付(分)"))sum+=Long.parseLong(row.get(col));
        assertEquals(10001,sum);
        assertEquals(sum,Long.parseLong(row.get("实付合计(分)")));
        assertEquals(orderLong(no,"cash_amount"),Long.parseLong(row.get("现金实付(分)")));
        assertEquals(orderLong(no,"pay_amount"),Long.parseLong(row.get("实付合计(分)")));
    }

    @Test
    @DisplayName("AD006/TC030: real HTTP prepay/cash cannot both commit across payment-intent insertion barrier")
    void httpPrepayAndCashCannotBothSucceed() throws Exception {
        insertValidPayConfig();
        String memberAuth=jwt.generate(MEMBER,TokenType.MEMBER,merchantId,false,Set.of());
        JsonNode made=request(HttpMethod.POST,"/mini/order/create",createBody(),key(),memberAuth);
        assertCode(made,0);
        String no=made.path("data").path("orderNo").asText();
        assertEquals(10001,orderLong(no,"wxpay_amount"));
        String gateName="qa_r1_gate_"+UUID.randomUUID().toString().replace("-","");
        String trigger="qa_r1_prepay_gate";
        String ddl="CREATE TRIGGER "+trigger+" BEFORE INSERT ON payment_order FOR EACH ROW BEGIN IF NEW.merchant_id="+merchantId
                +" AND NEW.order_no='"+no+"' THEN SET @qa_r1_lock=GET_LOCK('"+gateName+"',20); DO RELEASE_LOCK('"+gateName+"'); END IF; END";
        var pool=Executors.newFixedThreadPool(2);
        try(Connection gate=dataSource.getConnection()) {
            assertTrue(gate.getAutoCommit(),"Coordinator has no outer transaction");
            try(var st=gate.createStatement();var held=st.executeQuery("SELECT GET_LOCK('"+gateName+"',0)")){
                assertTrue(held.next());assertEquals(1,held.getInt(1));
            }
            try {
                createOwnedTrigger(ddl);
                var prepay=pool.submit(()->request(HttpMethod.POST,"/mini/order/"+no+"/prepay",null,null,memberAuth));
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
                boolean blocked=false;
                while(System.nanoTime()<deadline) {
                    String state=ownedSql("SELECT OBJECT_TYPE,OBJECT_NAME,LOCK_TYPE,LOCK_STATUS FROM performance_schema.metadata_locks WHERE OBJECT_TYPE='USER LEVEL LOCK' AND OBJECT_NAME='"+gateName+"' AND LOCK_STATUS='PENDING'");
                    if(!state.isBlank()){trace("AD006-barrier-observed",state);blocked=true;break;}
                    if(prepay.isDone())break;
                    Thread.sleep(25);
                }
                assertTrue(blocked,"Actual HTTP INSERT must reach the DB barrier after its order read");
                trace("AD006-blocked-intent",ownedSql("SELECT OBJECT_TYPE,OBJECT_NAME,LOCK_TYPE,LOCK_STATUS FROM performance_schema.metadata_locks WHERE OBJECT_TYPE='USER LEVEL LOCK' AND OBJECT_NAME='"+gateName+"'"));
                assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=? AND order_no=?",Integer.class,merchantId,no));
                var cash=pool.submit(()->post("/admin/order/settle",settleBody(no,List.of(pay(5,10001)),null),key()));
                boolean cashFinishedWhileIntentHeld;
                try { cash.get(1500,TimeUnit.MILLISECONDS);cashFinishedWhileIntentHeld=true; }
                catch(java.util.concurrent.TimeoutException waiting){cashFinishedWhileIntentHeld=false;}
                trace("AD006-cash-finished-before-intent",cashFinishedWhileIntentHeld);
                try(var st=gate.createStatement()){st.execute("DO RELEASE_LOCK('"+gateName+"')");}
                JsonNode prepayResult=prepay.get(20,TimeUnit.SECONDS);
                JsonNode cashResult=cash.get(20,TimeUnit.SECONDS);
                trace("AD006-prepay",prepayResult);trace("AD006-cash",cashResult);
                trace("AD006-payment-order",jdbc.queryForList("SELECT order_no,payment_no,amount,status FROM payment_order WHERE merchant_id=? AND order_no=?",merchantId,no));
                trace("AD006-order",jdbc.queryForList("SELECT order_no,status,cash_amount,wxpay_amount FROM `order` WHERE merchant_id=? AND order_no=?",merchantId,no));
                trace("AD006-kitchen",kitchen(no));
                assertFalse(prepayResult.path("code").asInt()==0 && cashResult.path("code").asInt()==0,
                        "Cash success and a payable WeChat intent must not both be returned by real HTTP");
                if(cashResult.path("code").asInt()==0) {
                    assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=? AND order_no=? AND status=0",Integer.class,merchantId,no));
                    assertPaidCash(no,10001);assertEquals(1,kitchen(no));
                }
            } finally {
                try(var st=gate.createStatement()){st.execute("DO RELEASE_LOCK('"+gateName+"')");}
                pool.shutdownNow();assertTrue(pool.awaitTermination(25,TimeUnit.SECONDS));
                jdbc.execute("DROP TRIGGER IF EXISTS "+trigger);trace("AD006-drop-trigger",trigger);
            }
        } finally {pool.shutdownNow();}
    }

    @Test
    @DisplayName("BUG008: another merchant cash refund cannot reduce real HTTP overview")
    void overviewDoesNotSubtractAnotherTenantsRefund() {
        String no=create();assertCode(post("/admin/order/settle",settleBody(no,List.of(pay(5,10001)),null),key()),0);
        LocalDate day=today.minusDays(20);
        jdbc.update("UPDATE `order` SET paid_at=? WHERE merchant_id=? AND order_no=?",day.atTime(11,0),merchantId,no);
        String foreignNo="T_QA_FOREIGN_"+UUID.randomUUID().toString().substring(0,8);
        jdbc.update("INSERT INTO merchant(merchant_no,name,status) VALUES(?,'隔离报表商户',1)",foreignNo);
        Long foreign=jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no=?",Long.class,foreignNo);
        try {
            jdbc.update("INSERT INTO `order`(id,merchant_id,shop_id,order_no,status,origin_amount,pay_amount,cash_amount,wxpay_amount,paid_at) VALUES(8099901,?,8099900,'O-QA-FOREIGN-REPORT',6,5000,5000,5000,0,?)",foreign,day.atTime(10,0));
            jdbc.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,cash_amount,wxpay_amount,status,refunded_at) VALUES(8099902,?,'O-QA-FOREIGN-REPORT','R-QA-FOREIGN-REPORT','',5000,5000,0,1,?)",foreign,day.atTime(10,1));
            trace("BUG008-independent-own-paid",jdbc.queryForList("SELECT merchant_id,order_no,pay_amount,cash_amount,paid_at FROM `order` WHERE merchant_id=?",merchantId));
            trace("BUG008-independent-refunds",jdbc.queryForList("SELECT merchant_id,refund_no,refund_amount,cash_amount,refunded_at FROM refund_order WHERE refunded_at>=? AND refunded_at<?",day.atStartOfDay(),day.plusDays(1).atStartOfDay()));
            JsonNode result=get("/admin/report/overview?date="+day+"&trendDays=7");assertCode(result,0);
            trace("BUG008-real-http-overview",result);
            assertEquals(10001,result.path("data").path("cards").path("payAmount").asLong(),"Own paid10001 minus own refund0 must ignore foreign refund5000");
        } finally {
            jdbc.update("DELETE FROM refund_order WHERE merchant_id=?",foreign);
            jdbc.update("DELETE FROM `order` WHERE merchant_id=?",foreign);
            jdbc.update("DELETE FROM merchant WHERE id=?",foreign);
        }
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
