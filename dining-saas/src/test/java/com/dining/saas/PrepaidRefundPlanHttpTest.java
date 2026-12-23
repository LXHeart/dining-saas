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
class PrepaidRefundPlanHttpTest {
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
                "point_rule_config", "stored_account", "member", "sku_stock", "sku", "combo_item", "dish", "dining_session", "dining_table", "table_area", "shop", "admin_user")) {
            jdbc.update("DELETE FROM `" + table + "` WHERE merchant_id=?", merchantId);
        }
        jdbc.update("DELETE FROM merchant WHERE id=?", merchantId);
    }


    @Test
    @DisplayName("AD001/TC027: prepare fixes 3-cent cash allocation before handover")
    void interleavedRefundsKeepPreparedCashOneCent() {
        jdbc.update("UPDATE dish SET price=3 WHERE id=?",DISH);
        String no=create();assertCode(post("/admin/order/settle",settleBody(no,List.of(pay(2,1),pay(5,2)),MEMBER),key()),0);
        JsonNode a=preparePlan(no,2L,key());assertEquals(1,a.path("cashAmount").asLong());
        JsonNode b=preparePlan(no,1L,key());assertEquals(1,b.path("cashAmount").asLong());
        assertEquals(0,refunded(no,5));assertEquals(0,refunded(no,2));
        completePlan(b);
        startPlan(a);
        assertCode(confirmPlan(a,2,true),1000);assertEquals(1,refunded(no,5));
        JsonNode done=confirmPlan(a,1,true);assertCode(done,0);
        assertEquals("COMPLETED",done.path("data").path("executionPhase").asText());
        assertEquals(1,done.path("data").path("result").path("cashAmount").asLong());
        assertEquals(1,refunded(no,2));assertEquals(2,refunded(no,5));assertEquals(3,successRefundTotal(no));
        assertEquals(1,confirmedCash(a));assertEquals(1,confirmedCash(b));
        trace("v13-AD001-plans",planRows(no));
    }

    @Test
    @DisplayName("AC06: legacy apply never bypasses prepare/start/confirm even with true")
    void legacyCashApplyIsRejectedRegardlessOfBoolean() {
        String no=paidCash();
        for(boolean confirmed:List.of(false,true))assertCode(post("/admin/refund/apply",refundBody(no,100L,confirmed),key()),3007);
        assertEquals(0,count("refund_order"));assertEquals(0,refunded(no,5));
    }

    @Test
    @DisplayName("AD001: PREPARED/HANDOVER_PENDING cannot auto-complete and cancellations release only original plan")
    void unconfirmedPhasesCannotCompleteOrRunAndCancellationIsExplicit() {
        String no=paidCash();JsonNode a=preparePlan(no,100L,key());
        assertEquals("PREPARED",a.path("executionPhase").asText());assertEquals(0,refunded(no,5));
        assertCode(confirmPlan(a,100,true),3007);
        asActor();
        try {
            assertThrows(RuntimeException.class,()->refundService.completeRefund(a.path("refundNo").asText()));
            refundService.retryStuck(java.time.LocalDateTime.now().plusMinutes(1));
        }finally{UserContext.clear();TenantContext.clear();}
        assertEquals(0,refunded(no,5));assertEquals("PREPARED",planPhase(a));
        startPlan(a);
        assertCode(confirmPlan(a,100,false),1000);
        assertCode(confirmPlan(a,101,true),1000);
        assertCode(post(planPath(a,"cancel"),Map.of("planVersion",1),null),1000);
        asActor();try{refundService.retryStuck(java.time.LocalDateTime.now().plusMinutes(1));}finally{UserContext.clear();TenantContext.clear();}
        assertEquals(0,refunded(no,5));assertEquals("HANDOVER_PENDING",planPhase(a));
        assertCode(post(planPath(a,"cancel"),Map.of("planVersion",1,"cashNotDeliveredConfirmed",true),null),0);
        assertEquals("CANCELLED",planPhase(a));assertEquals(0,refunded(no,5));
        JsonNode full=preparePlan(no,null,key());assertEquals(10001,full.path("cashAmount").asLong());
        assertCode(post(planPath(full,"cancel"),Map.of("planVersion",1),null),0);
        assertEquals(0,successRefundTotal(no));trace("v13-cancelled",planRows(no));
    }

    @ParameterizedTest(name="AD004 persistent binding: changed {0} after CONFIRMED completion DB failure")
    @ValueSource(strings={"amount","items","reason","actor","identity"})
    void confirmedPlanRetainsBindingAcrossCompletionFailure(String change) {
        String no=paidCash();String idem=key();Map<String,Object> body=prepareBody(no,100L);
        JsonNode p=post("/admin/refund/prepare",body,idem);assertCode(p,0);JsonNode plan=p.path("data");
        startPlan(plan);
        String trigger="qa_r1_v13_fail_complete";
        try {
            createOwnedTrigger("CREATE TRIGGER "+trigger+" BEFORE UPDATE ON refund_order FOR EACH ROW BEGIN IF OLD.merchant_id="+merchantId
                    +" AND OLD.order_no='"+no+"' AND OLD.status=0 AND NEW.status=1 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='QA_R1_V13_COMPLETE_FAILURE'; END IF; END");
            JsonNode response=confirmPlan(plan,100,true);
            assertNotEquals(0,response.path("code").asInt(),response.toString());
            assertEquals("CONFIRMED",planPhase(plan));assertEquals(100,confirmedCash(plan));
            assertEquals(0,refunded(no,5));assertEquals(0,successRefundTotal(no));
            trace("v13-confirmed-before-complete",planRows(no));
        } finally {jdbc.execute("DROP TRIGGER IF EXISTS "+trigger);trace("v13-trigger-dropped",trigger);}
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM idempotent_commit WHERE merchant_id=? AND biz_type LIKE '%refund%'",merchantId);
        var altered=new LinkedHashMap<>(body);String auth=token;
        switch(change){
            case "amount" -> altered.put("refundAmount",200L);
            case "items" -> {altered.remove("refundAmount");long item=jdbc.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,orderId(no));altered.put("items",List.of(Map.of("orderItemId",item,"qty",1)));}
            case "reason" -> altered.put("reason","a different reason");
            case "actor" -> {jdbc.update("INSERT INTO admin_user (id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES (?,?,'qa-r1-other',?,1,1,'ALL')",ADMIN+1,merchantId,new BCryptPasswordEncoder().encode(PASSWORD));auth=jwt.generate(ADMIN+1,TokenType.ADMIN,merchantId,true,Set.of());}
            case "identity" -> auth=jwt.generate(ADMIN,TokenType.ADMIN_IMPERSONATE,merchantId,true,Set.of());
            default -> fail();
        }
        JsonNode refused=request(HttpMethod.POST,"/admin/refund/prepare",altered,idem,auth);
        assertNotEquals(0,refused.path("code").asInt(),refused.toString());
        if(change.equals("actor")||change.equals("identity")) {
            assertNotEquals(0,request(HttpMethod.GET,"/admin/refund/"+plan.path("refundNo").asText(),null,null,auth).path("code").asInt());
            assertNotEquals(0,request(HttpMethod.POST,planPath(plan,"confirm"),confirmBody(plan,100,true),null,auth).path("code").asInt());
        }
        assertEquals("CONFIRMED",planPhase(plan));assertEquals(0,refunded(no,5));
        JsonNode resumed=post("/admin/refund/prepare",body,idem);assertCode(resumed,0);
        assertEquals(plan.path("refundNo"),resumed.path("data").path("refundNo"));
        assertCode(confirmPlan(plan,100,true),0);assertCode(confirmPlan(plan,100,true),0);
        assertEquals(100,refunded(no,5));assertEquals(1,planRows(no).size());
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=?",merchantId);
        JsonNode terminalWrong=request(HttpMethod.POST,"/admin/refund/prepare",altered,idem,auth);
        assertNotEquals(0,terminalWrong.path("code").asInt());
        assertEquals(100,refunded(no,5));trace("v13-binding-"+change,planRows(no));
    }

    @Test
    @DisplayName("AD004: canonical FULL/default and trimmed reason replay; duplicate items and foreign plans reject")
    void normalizedFullRequestAndPersonalPlanRecovery() {
        String no=paidCash();String idem=key();var body=prepareBody(no,null);body.put("reason","  stable reason  ");
        JsonNode first=post("/admin/refund/prepare",body,idem);assertCode(first,0);JsonNode p=first.path("data");
        body.put("reason","stable reason");assertEquals(p.path("refundNo"),post("/admin/refund/prepare",body,idem).path("data").path("refundNo"));
        JsonNode list=get("/admin/refund/plans?page=1&pageSize=20");assertCode(list,0);
        assertEquals(1,list.path("data").path("total").asInt());
        assertEquals(p.path("refundNo"),list.path("data").path("records").get(0).path("refundNo"));
        assertCode(get("/admin/refund/plans?page=0&pageSize=20"),1000);
        assertCode(get("/admin/refund/plans?page=1&pageSize=101"),1000);
        assertCode(post(planPath(p,"cancel"),Map.of("planVersion",1),null),0);
        long item=jdbc.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,orderId(no));
        JsonNode duplicates=post("/admin/refund/prepare",Map.of("orderNo",no,"reason","dup","items",List.of(Map.of("orderItemId",item,"qty",1),Map.of("orderItemId",item,"qty",1))),key());
        assertCode(duplicates,1000);assertEquals(1,planRows(no).size());
        String otherMerchant=jwt.generate(ADMIN,TokenType.ADMIN,merchantId+10000,true,Set.of());
        assertNotEquals(0,request(HttpMethod.GET,"/admin/refund/"+p.path("refundNo").asText(),null,null,otherMerchant).path("code").asInt());
    }

    @Test
    @DisplayName("AD007/TC032: mixed cash pending branch reached without total-cap rejection")
    void mixedPendingCashIsReservedAndReleasedByPlanLifecycle() {
        String no=create();assertCode(post("/admin/order/settle",settleBody(no,List.of(pay(2,3000),pay(3,1000),pay(5,6001)),MEMBER),key()),0);
        // First allocate one-cent tails legally to consume all 4000 asset cents, leaving cash-only residue.
        JsonNode assets=preparePlan(no,4000L,key());
        long pendingCash=assets.path("cashAmount").asLong();assertTrue(pendingCash>0);
        long cap=10001-assets.path("refundAmount").asLong();assertEquals(6001,cap);
        JsonNode rest=preparePlan(no,6001L,key()); // exact remaining total, so total-cap guard permits channel allocation
        assertEquals(6001-pendingCash,rest.path("cashAmount").asLong());
        assertEquals(3000,assets.path("storedPrincipalAmount").asLong()+rest.path("storedPrincipalAmount").asLong());
        assertEquals(1000,assets.path("storedGiftAmount").asLong()+rest.path("storedGiftAmount").asLong());
        assertEquals(6001,pendingCash+rest.path("cashAmount").asLong());
        assertEquals(0,refunded(no,5));assertStored(0,0,0,0);
        trace("v13-mixed-pending",planRows(no));
        assertCode(post(planPath(rest,"cancel"),Map.of("planVersion",1),null),0);
        JsonNode replacement=preparePlan(no,6001L,key());
        assertEquals(rest.path("cashAmount"),replacement.path("cashAmount"));
        completePlan(assets);completePlan(replacement);
        assertEquals(6001,refunded(no,5));assertEquals(3000,refunded(no,2));assertEquals(1000,refunded(no,3));
        assertStored(3000,1000,0,0);assertEquals(10001,successRefundTotal(no));
    }

    @Test
    @DisplayName("AD007: migrated LEGACY_REVIEW cash6000 forces new4000 split cash1/principal3000/gift999")
    void migratedReviewCashReservationMustReachPerChannelClamp() {
        String no=create();assertCode(post("/admin/order/settle",settleBody(no,List.of(pay(2,3000),pay(3,1000),pay(5,6001)),MEMBER),key()),0);
        // Legal migration state: the old processing cash row has no trusted actor binding and must stay reserved/manual-review.
        jdbc.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,cash_amount,status,reason,execution_phase) VALUES(?,?,?,?,?,6000,6000,0,'legacy review cash','LEGACY_REVIEW')",
                8090090L,merchantId,no,"R-R1-LEGACY-REVIEW","CASH-LEGACY");
        assertEquals(4001,orderLong(no,"pay_amount")-jdbc.queryForObject("SELECT SUM(refund_amount) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=0",Long.class,merchantId,no));
        JsonNode next=preparePlan(no,4000L,key()); // total4000 <= available4001, so the target channel branch must be reached
        assertEquals(1,next.path("cashAmount").asLong());assertEquals(3000,next.path("storedPrincipalAmount").asLong());assertEquals(999,next.path("storedGiftAmount").asLong());
        trace("AD007-effective-channel-clamp",planRows(no));
        asActor();try{refundService.retryStuck(java.time.LocalDateTime.now().plusMinutes(1));}finally{UserContext.clear();TenantContext.clear();}
        assertEquals(0,refunded(no,5));assertEquals("LEGACY_REVIEW",jdbc.queryForObject("SELECT execution_phase FROM refund_order WHERE id=8090090",String.class));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM refund_order WHERE id=8090090",Integer.class));
        completePlan(next);assertEquals(1,refunded(no,5));assertEquals(3000,refunded(no,2));assertEquals(999,refunded(no,3));
        assertEquals(6000,jdbc.queryForObject("SELECT cash_amount FROM refund_order WHERE id=8090090 AND status=0",Long.class));
    }

    @ParameterizedTest(name="K05 cash cooking={0}")
    @ValueSource(booleans={false,true})
    @DisplayName("AD003/TC036: real K05 produces fixed plan and only confirmation changes kitchen/items")
    void kitchenCashRefundUsesSharedPlanAndUpdatesOnlyOnce(boolean cooking) {
        String no=paidCash();
        long kitchenItem=jdbc.queryForObject("SELECT ki.id FROM kitchen_order_item ki JOIN kitchen_order k ON k.id=ki.kitchen_order_id WHERE k.order_id=?",Long.class,orderId(no));
        long priced=jdbc.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,orderId(no));
        if(cooking){long kitchenId=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE order_id=?",Long.class,orderId(no));assertCode(post("/admin/kitchen/order/"+kitchenId+"/accept",null,null),0);assertEquals(1,jdbc.queryForObject("SELECT status FROM kitchen_order_item WHERE id=?",Integer.class,kitchenItem));}
        String viewOnly=jwt.generate(ADMIN,TokenType.ADMIN,merchantId,false,Set.of("kitchen:view"));
        Map<String,Object> body=Map.of("qty",1,"reason","K05 cash test");
        assertCode(request(HttpMethod.POST,"/admin/kitchen/item/"+kitchenItem+"/refund",body,key(),viewOnly),2003);
        String idem=key();JsonNode prepared=post("/admin/kitchen/item/"+kitchenItem+"/refund",body,idem);assertCode(prepared,0);JsonNode p=prepared.path("data");
        assertEquals(TABLE,p.path("tableId").asLong());assertEquals(kitchenItem,p.path("sourceKitchenItemId").asLong());
        assertFalse(p.path("touchedItemIds").isEmpty());assertEquals("PREPARED",p.path("executionPhase").asText());
        assertEquals(0,refunded(no,5));assertEquals(0,jdbc.queryForObject("SELECT refund_qty FROM order_item WHERE id=?",Integer.class,priced));
        assertEquals(p.path("refundNo"),post("/admin/kitchen/item/"+kitchenItem+"/refund",body,idem).path("data").path("refundNo"));
        JsonNode compete=post("/admin/refund/prepare",Map.of("orderNo",no,"reason","ordinary concurrent","items",List.of(Map.of("orderItemId",priced,"qty",1))),key());
        assertNotEquals(0,compete.path("code").asInt());
        completePlan(p);assertCode(confirmPlan(p,10001,true),0);
        assertEquals(10001,refunded(no,5));assertEquals(1,jdbc.queryForObject("SELECT refund_qty FROM order_item WHERE id=?",Integer.class,priced));
        trace("v13-K05-kitchen",jdbc.queryForList("SELECT * FROM kitchen_order_item WHERE id=?",kitchenItem));
    }

    @Test
    @DisplayName("AD003: making combo cash K05 fixes whole-set mapping, survives real completion failure, replays once")
    void makingComboKitchenRefundKeepsMappingAcrossFailure() {
        long combo=8090040L,child=8090041L;
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'现金套餐',2,8800,1,0),(?,?,?,'套餐子菜',1,3000,1,0)",combo,merchantId,SHOP,child,merchantId,SHOP);
        jdbc.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty,sort) VALUES(8090042,?,?,?,1,0),(8090043,?,?,?,2,1)",merchantId,combo,DISH,merchantId,combo,child);
        JsonNode created=post("/admin/order/create",Map.of("sessionNo",sessionNo,"memberId",MEMBER,"items",List.of(Map.of("dishId",combo,"qty",1))),key());assertCode(created,0);String no=created.path("data").path("orderNo").asText();
        assertCode(post("/admin/order/settle",settleBody(no,List.of(pay(5,8800)),MEMBER),key()),0);
        long k=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE order_id=?",Long.class,orderId(no));assertCode(post("/admin/kitchen/order/"+k+"/accept",null,null),0);
        long target=jdbc.queryForObject("SELECT id FROM kitchen_order_item WHERE kitchen_order_id=? AND dish_id=?",Long.class,k,child);
        long priced=jdbc.queryForObject("SELECT id FROM order_item WHERE order_id=? AND parent_item_id IS NULL",Long.class,orderId(no));
        assertCode(post("/admin/kitchen/item/"+target+"/refund",Map.of("qty",1,"reason","半套餐拒绝"),key()),1000);
        String idem=key();Map<String,Object> body=Map.of("reason","整份制作中退菜");
        JsonNode prepared=post("/admin/kitchen/item/"+target+"/refund",body,idem);assertCode(prepared,0);JsonNode plan=prepared.path("data");assertEquals(8800,plan.path("cashAmount").asLong());assertEquals(2,plan.path("touchedItemIds").size());assertEquals(1,plan.path("items").get(0).path("qty").asInt());
        assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_qty) FROM kitchen_order_item WHERE kitchen_order_id=?",Integer.class,k));assertEquals(0,jdbc.queryForObject("SELECT refund_qty FROM order_item WHERE id=?",Integer.class,priced));
        startPlan(plan);
        String trigger="qa_r1_completion_fail";
        createOwnedTrigger("CREATE TRIGGER "+trigger+" BEFORE UPDATE ON refund_order FOR EACH ROW BEGIN IF OLD.merchant_id="+merchantId+" AND OLD.order_no='"+no+"' AND OLD.status=0 AND NEW.status=1 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='QA_R1_REAL_COMPLETE_FAILURE'; END IF; END");
        try {assertCode(confirmPlan(plan,8800,true),5000);assertEquals("CONFIRMED",get("/admin/refund/"+plan.path("refundNo").asText()).path("data").path("executionPhase").asText());assertEquals(0,refunded(no,5));assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_qty) FROM kitchen_order_item WHERE kitchen_order_id=?",Integer.class,k));}
        finally {jdbc.execute("DROP TRIGGER IF EXISTS "+trigger);}
        JsonNode recovered=post("/admin/kitchen/item/"+target+"/refund",body,idem);assertCode(recovered,0);assertEquals(plan.path("refundNo"),recovered.path("data").path("refundNo"));
        assertCode(confirmPlan(plan,8800,true),0);assertCode(confirmPlan(plan,8800,true),0);
        assertEquals(8800,refunded(no,5));assertEquals(1,jdbc.queryForObject("SELECT refund_qty FROM order_item WHERE id=?",Integer.class,priced));
        for(var row:jdbc.queryForList("SELECT qty,refunded_qty,status FROM kitchen_order_item WHERE kitchen_order_id=?",k)){assertEquals(row.get("qty"),row.get("refunded_qty"));assertEquals(3,((Number)row.get("status")).intValue());}
        trace("AD003-making-combo",Map.of("plan",plan,"rows",jdbc.queryForList("SELECT * FROM kitchen_order_item WHERE kitchen_order_id=?",k)));
    }

    private Map<String,Object> prepareBody(String no,Long amount){var b=new LinkedHashMap<String,Object>();b.put("orderNo",no);b.put("reason","QA cash return");if(amount!=null)b.put("refundAmount",amount);return b;}
    private JsonNode preparePlan(String no,Long amount,String idem){JsonNode p=post("/admin/refund/prepare",prepareBody(no,amount),idem);assertCode(p,0);assertEquals(1,p.path("data").path("planVersion").asInt());return p.path("data");}
    private String planPath(JsonNode p,String action){return "/admin/refund/"+p.path("refundNo").asText()+"/"+action;}
    private Map<String,Object> confirmBody(JsonNode p,long cash,boolean flag){return Map.of("planVersion",p.path("planVersion").asInt(),"confirmedCashAmount",cash,"cashRefundConfirmed",flag);}
    private void startPlan(JsonNode p){assertCode(post(planPath(p,"start"),Map.of("planVersion",p.path("planVersion").asInt()),null),0);}
    private JsonNode confirmPlan(JsonNode p,long cash,boolean flag){return post(planPath(p,"confirm"),confirmBody(p,cash,flag),null);}
    private void completePlan(JsonNode p){long cash=p.path("cashAmount").asLong();if(cash>0)startPlan(p);JsonNode done=confirmPlan(p,cash,cash>0);assertCode(done,0);assertEquals("COMPLETED",done.path("data").path("executionPhase").asText());}
    private String planPhase(JsonNode p){JsonNode r=get("/admin/refund/"+p.path("refundNo").asText());assertCode(r,0);return r.path("data").path("executionPhase").asText();}
    private long confirmedCash(JsonNode p){return jdbc.queryForObject("SELECT confirmed_cash_amount FROM refund_order WHERE refund_no=?",Long.class,p.path("refundNo").asText());}
    private List<Map<String,Object>> planRows(String no){return jdbc.queryForList("SELECT refund_no,refund_amount,stored_principal_amount,stored_gift_amount,cash_amount,status,execution_phase,actor_type,actor_id,request_hash,confirmed_cash_amount FROM refund_order WHERE merchant_id=? AND order_no=? ORDER BY id",merchantId,no);}
    private void asActor(){TenantContext.setTenantId(merchantId);var u=new com.dining.saas.security.CurrentUser();u.setUserId(ADMIN);u.setMerchantId(merchantId);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(true);UserContext.set(u);}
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
