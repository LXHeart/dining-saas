package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.entitlement.service.EntitlementAdmission;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.module.store.service.TableSessionService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** C3-A: real HTTP, actors and MySQL; only the remote payment gateway is stubbed. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="dining.pay.require-config-on-order=false")
@org.springframework.context.annotation.Import(ShopLifecycleAdmissionTest.CalendarTime.class)
class ShopLifecycleAdmissionTest {
    static final java.util.concurrent.atomic.AtomicLong NOW=new java.util.concurrent.atomic.AtomicLong(java.time.Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
    @org.springframework.boot.test.context.TestConfiguration static class CalendarTime {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary java.time.Clock clock(){return new java.time.Clock(){public java.time.ZoneId getZone(){return java.time.ZoneId.of("Asia/Shanghai");}public java.time.Clock withZone(java.time.ZoneId z){return this;}public java.time.Instant instant(){return java.time.Instant.ofEpochMilli(NOW.get());}};}
    }
    static final long M=998460100L,SHOP=M+1,ACTOR=M+2,TABLE=M+3,EMPTY=M+4,SESSION=M+5,DISH=M+6,MEMBER=M+7;
    static final List<String> ACTIONS=List.of("mini-create","mini-add","staff-create","staff-items","staff-settle","mini-prepay","table-open","mini-bind");
    @Autowired JdbcTemplate jdbc;@Autowired TestRestTemplate http;@Autowired JwtUtil jwt;
    @Autowired StaffOrderService staffOrders;@Autowired OrderService orders;@Autowired TableSessionService sessions;@Autowired EntitlementAdmission admission;
    @Autowired PlatformTransactionManager manager;@Autowired SecretCipher cipher;
    @MockBean WxPayGateway gateway;
    String unpaid,paid,staff;long unpaidId,staffId;boolean owned;
    @BeforeEach void seed()throws Exception{
        NOW.set(java.time.Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='SHOP_LIFECYCLE_TEST'",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'SHOP_LIFECYCLE_TEST','生命周期合成测试',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,ACTOR);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'Lifecycle',1,1)",SHOP,M);
        tx().execute(t->{admission.begin();FixtureShopOpening.legacy(jdbc,M,SHOP,M+80);return null;});
        FixtureShopCalendar.set(jdbc,manager,M,SHOP,FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?,'C3-A','c3-active',1,?),(?,?,?,'C3-B','c3-empty',0,NULL)",TABLE,M,SHOP,SESSION,EMPTY,M,SHOP);
        jdbc.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,total_amount) VALUES(?,?,?,?,'C3-SESSION',1,0)",SESSION,M,SHOP,TABLE);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'本地菜品',1,100,1,0)",DISH,M,SHOP);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,'c3-member','本地顾客',1)",MEMBER,M);
        member();sessions.bind("c3-active");
        unpaid=orders.create(OrderService.CreateRequest.forMini("C3-SESSION",MEMBER,List.of(new OrderService.Line(DISH,1)),0L,false,null,null)).getOrderNo();
        paid=orders.create(OrderService.CreateRequest.forMini("C3-SESSION",MEMBER,List.of(new OrderService.Line(DISH,1)),0L,false,null,null)).getOrderNo();
        admin();staff=staffOrders.create(new StaffOrderService.CreateRequest("C3-SESSION",List.of(new StaffOrderService.StaffLine(DISH,null,1)),null)).orderNo();
        staffId=jdbc.queryForObject("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?",Long.class,M,staff);
        unpaidId=jdbc.queryForObject("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?",Long.class,M,unpaid);
        // Separate synthetic paid parent for the add-dish path, no actual payment or real funds.
        jdbc.update("UPDATE `order` SET status=1 WHERE merchant_id=? AND order_no=?",M,paid);
        var generator=java.security.KeyPairGenerator.getInstance("RSA");generator.initialize(2048);
        String pem="-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(generator.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat','wx-c3','1900000333',?,?,'C3-SERIAL','c3-notify',1)",M,M,cipher.encryptString("0123456789abcdef0123456789abcdef"),cipher.encryptString(pem));
        when(gateway.jsapiPrepay(anyString(),anyString(),anyString(),any())).thenReturn("local-c3-prepay");
        UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){
        UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String t:List.of("shop_calendar_request","shop_calendar_rule","shop_calendar","idempotent_commit","idempotent_record","payment_admission_attempt","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_discount","order_payment","order_item","payment_order","order","merchant_pay_config","dining_session_participant","dining_session","dining_table","dish","admin_operation_log","business_hour","resource_request","shop_opening_evidence","shop","admin_user_shop","admin_user_role","admin_user","member"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);
        FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=? AND merchant_no='SHOP_LIFECYCLE_TEST'",M);owned=false;
    }
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return t;}
    void admin(){FixtureActors.admin(jdbc,M,ACTOR);}
    void member(){var u=new CurrentUser();u.setUserId(MEMBER);u.setMerchantId(M);u.setTokenType(TokenType.MEMBER);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);}
    JsonNode call(boolean admin,HttpMethod method,String path,Object body){
        HttpHeaders h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.set("Idempotency-Key","c3-"+path.replaceAll("[^A-Za-z0-9]","-"));
        if(body instanceof Map<?,?> map && map.get("requestId") instanceof String key)h.set("Idempotency-Key",key);
        if(body instanceof JsonNode node && node.path("requestId").isTextual())h.set("Idempotency-Key",node.path("requestId").asText());
        h.setBearerAuth(jwt.generate(admin?ACTOR:MEMBER,admin?TokenType.ADMIN:TokenType.MEMBER,M,admin,Set.of(),false,0,0));
        return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();
    }
    Object lines(){return List.of(Map.of("dishId",Long.toString(DISH),"qty",1));}
    JsonNode action(String action){return switch(action){
        case "mini-create"->call(false,HttpMethod.POST,"/mini/order/create",Map.of("sessionNo","C3-SESSION","items",lines()));
        case "mini-add"->call(false,HttpMethod.POST,"/mini/order/"+paid+"/add-dish",Map.of("items",lines()));
        case "staff-create"->call(true,HttpMethod.POST,"/admin/order/create",Map.of("sessionNo","C3-SESSION","items",lines()));
        case "staff-items"->call(true,HttpMethod.PUT,"/admin/order/"+staffId+"/items",Map.of("items",List.of(Map.of("dishId",Long.toString(DISH),"qty",2))));
        case "staff-settle"->call(true,HttpMethod.POST,"/admin/order/settle",Map.of("orderNo",staff,"payments",List.of(Map.of("channel",5,"amount",100))));
        case "mini-prepay"->call(false,HttpMethod.POST,"/mini/order/"+unpaid+"/prepay",null);
        case "table-open"->call(true,HttpMethod.POST,"/admin/table/open",Map.of("tableId",Long.toString(EMPTY),"peopleCount",2));
        case "mini-bind"->call(false,HttpMethod.POST,"/mini/table/bind",Map.of("qrToken","c3-empty"));
        default->throw new IllegalArgumentException(action);
    };}
    void state(String state){
        admin();tx().execute(t->{admission.begin();switch(state){
            case "ARCHIVED"->FixtureShopOpening.archive(jdbc,M,SHOP,M+81);
            case "UNVERIFIED"->jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);
            case "DISABLED"->jdbc.update("UPDATE shop SET status=0 WHERE merchant_id=?",M);
            case "PAUSED"->jdbc.update("UPDATE shop SET business_status=0 WHERE merchant_id=?",M);
            case "UNKNOWN_STATUS"->jdbc.update("UPDATE shop SET status=7 WHERE merchant_id=?",M);
            case "UNKNOWN_BUSINESS"->jdbc.update("UPDATE shop SET business_status=7 WHERE merchant_id=?",M);
        }return null;});UserContext.clear();TenantContext.clear();
    }
    static Stream<Arguments> blocked(){return Stream.of("ARCHIVED","UNVERIFIED","DISABLED","PAUSED","UNKNOWN_STATUS","UNKNOWN_BUSINESS").flatMap(s->ACTIONS.stream().map(a->Arguments.of(s,a)));}
    @ParameterizedTest @MethodSource("blocked") void everyNewHttpPathRejectsUnavailableShopWithoutMutation(String state,String action){
        state(state);int expected=Set.of("UNVERIFIED","UNKNOWN_STATUS","UNKNOWN_BUSINESS").contains(state)?3013:3011;
        JsonNode response=action(action);assertEquals(expected,response.path("code").asInt(),state+" "+action+" "+response);
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,unpaidId));
        assertEquals(100,jdbc.queryForObject("SELECT pay_amount FROM `order` WHERE id=?",Integer.class,unpaidId));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE merchant_id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,staffId));
        assertEquals(100,jdbc.queryForObject("SELECT pay_amount FROM `order` WHERE id=?",Integer.class,staffId));
        verify(gateway,never()).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    @ParameterizedTest @ValueSource(strings={"mini-create","mini-add","staff-create","staff-items","staff-settle","mini-prepay","table-open","mini-bind"})
    void validOpenedShopHasRealPositiveControlForEachHttpPath(String action){JsonNode r=action(action);assertEquals(0,r.path("code").asInt(),r.toString());}
    @ParameterizedTest @ValueSource(strings={"ARCHIVED","UNVERIFIED","DISABLED","PAUSED","UNKNOWN_STATUS","UNKNOWN_BUSINESS"})
    void miniProjectionExplainsUnavailableShopAndOriginalOrdersStayReadable(String state){
        state(state);JsonNode r=call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null);assertEquals(0,r.path("code").asInt(),r.toString());JsonNode view=r.path("data");
        assertTrue(view.has("canAcceptNewOrder"));assertFalse(view.path("canAcceptNewOrder").asBoolean());assertEquals(switch(state){case "ARCHIVED"->"SHOP_ARCHIVED";case "UNVERIFIED"->"SHOP_SOURCE_UNVERIFIED";case "DISABLED"->"SHOP_DISABLED";case "PAUSED"->"SHOP_PAUSED";default->"SHOP_STATE_UNVERIFIED";},view.path("statusReason").asText());
        assertEquals(state.equals("ARCHIVED")?"ARCHIVED":state.equals("UNVERIFIED")?"UNVERIFIED":"OPENED",view.path("lifecycle").asText());
        assertEquals(0,call(false,HttpMethod.GET,"/mini/order/"+unpaid,null).path("code").asInt());
        assertEquals(0,call(false,HttpMethod.POST,"/mini/table/bind",Map.of("qrToken","c3-active")).path("code").asInt());
        assertEquals(0,call(false,HttpMethod.POST,"/mini/order/"+unpaid+"/cancel",null).path("code").asInt());
        assertEquals(4,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,unpaidId));
    }
    @ParameterizedTest @ValueSource(strings={"PAUSED","UNVERIFIED","ARCHIVED","UNKNOWN_STATUS"})
    void beforeCommitRechecksFreshShopStateAndRollsBackNewOrder(String state){
        admin();assertThrows(BizException.class,()->tx().execute(t->{
            orders.create(OrderService.CreateRequest.forStaff(SHOP,TABLE,SESSION,null,List.of(new OrderService.Line(DISH,1)),0L,false,null));
            switch(state){
                case "PAUSED"->jdbc.update("UPDATE shop SET business_status=0 WHERE id=?",SHOP);
                case "UNVERIFIED"->jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);
                case "ARCHIVED"->FixtureShopOpening.archive(jdbc,M,SHOP,M+81);
                case "UNKNOWN_STATUS"->jdbc.update("UPDATE shop SET status=7 WHERE id=?",SHOP);
            }return null;
        }));assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,M));assertEquals(1,jdbc.queryForObject("SELECT business_status FROM shop WHERE id=?",Integer.class,SHOP));
    }

    @ParameterizedTest @ValueSource(strings={"mini-create","mini-add","staff-create","staff-items","staff-settle","mini-prepay","table-open","mini-bind"})
    void anotherUnverifiedShopDoesNotBlockThisTrustedShop(String action){
        tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);
            jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'独立未核来源',1,1)",M+20,M);return null;});
        JsonNode view=call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null);assertTrue(view.path("data").path("canAcceptNewOrder").asBoolean(),view.toString());
        JsonNode result=action(action);assertEquals(0,result.path("code").asInt(),result.toString());
    }
    @ParameterizedTest @ValueSource(strings={"ARCHIVED","UNVERIFIED","DISABLED","PAUSED","UNKNOWN_STATUS","UNKNOWN_BUSINESS"})
    void changeDuringGatewayReturnsNoSignatureAndRetainsOriginalPayment(String changed){
        doAnswer(c->{assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            var user=UserContext.get();Long tenant=TenantContext.peekTenantId();
            try{state(changed);}finally{UserContext.set(user);TenantContext.setTenantId(tenant);}return "accepted-before-state-change";
        }).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        int expected=Set.of("UNVERIFIED","UNKNOWN_STATUS","UNKNOWN_BUSINESS").contains(changed)?3013:3011;
        JsonNode r=action("mini-prepay");assertEquals(expected,r.path("code").asInt(),r.toString());assertFalse(r.path("data").has("paySign"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=?",Integer.class,M));
        var original=jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M);assertEquals(0,((Number)original.get("status")).intValue());
        assertEquals(expected,action("mini-prepay").path("code").asInt());
        assertEquals(original,jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,unpaidId));
        verify(gateway,times(1)).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    @ParameterizedTest @ValueSource(strings={"PAUSED","UNVERIFIED"})
    void realGuardWaitUsesCommittedShopFacts(String changed)throws Exception{
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{
            var writer=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);
                if(changed.equals("PAUSED"))jdbc.update("UPDATE shop SET business_status=0 WHERE id=?",SHOP);
                else jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);
                held.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));var sale=pool.submit(()->action("mini-create"));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);boolean observed=false;
            while(System.nanoTime()<until){
                if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='merchant_entitlement_guard'",Integer.class)>0){observed=true;break;}Thread.sleep(10);
            }
            assertTrue(observed,"real tenant guard lock wait");release.countDown();writer.get(5,TimeUnit.SECONDS);
            assertEquals(changed.equals("PAUSED")?3011:3013,sale.get(5,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    static Stream<Arguments> dualLimits(){return Stream.of("ARCHIVED","UNVERIFIED","DISABLED","PAUSED","UNKNOWN_STATUS","UNKNOWN_BUSINESS").flatMap(s->Stream.of("ENDED","UNCONFIGURED").map(t->Arguments.of(s,t)));}
    void tenantLimit(String limit){tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);if(limit.equals("ENDED"))jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);else jdbc.update("UPDATE merchant_entitlement_guard SET current_subscription_id=NULL WHERE merchant_id=?",M);jdbc.update("UPDATE merchant_entitlement_guard SET version=version+1 WHERE merchant_id=?",M);return null;});}
    @ParameterizedTest @MethodSource("dualLimits")
    void targetShopReasonAndCodeWinOverContractRestriction(String state,String contract){
        state(state);tenantLimit(contract);admin();
        var decision=tx().execute(t->admission.begin().decision(SHOP,"ORDER_CREATE"));
        int expected=Set.of("UNVERIFIED","UNKNOWN_STATUS","UNKNOWN_BUSINESS").contains(state)?3013:3011;
        var view=call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null).path("data");
        var response=action("mini-create");
        assertAll(()->assertEquals(expected,decision.errorCode()),()->assertEquals(view.path("statusReason").asText(),decision.reason()),
                ()->assertEquals(expected,response.path("code").asInt(),response.toString()),
                ()->assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,M)));
    }
    @ParameterizedTest @ValueSource(strings={"UNVERIFIED","ARCHIVED"})
    void gatewayRecheckUsesTargetReasonWhenBothRestrictionsChanged(String state){
        doAnswer(c->{var user=UserContext.get();var tenant=TenantContext.peekTenantId();try{state(state);tenantLimit(state.equals("UNVERIFIED")?"ENDED":"UNCONFIGURED");}finally{UserContext.set(user);TenantContext.setTenantId(tenant);}return "accepted-before-dual-limit";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        var response=action("mini-prepay");assertEquals(state.equals("UNVERIFIED")?3013:3011,response.path("code").asInt(),response.toString());
        assertFalse(response.path("data").has("paySign"));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=?",Integer.class,M));
        var original=jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M);assertEquals(0,((Number)original.get("status")).intValue());
        assertEquals(state.equals("UNVERIFIED")?3013:3011,action("mini-prepay").path("code").asInt());assertEquals(original,jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,unpaidId));verify(gateway,times(1)).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    Map<String,List<Map<String,Object>>> saleSnapshot(){
        Map<String,List<Map<String,Object>>> result=new TreeMap<>();
        for(String table:List.of("shop_calendar","shop_calendar_rule","shop_calendar_request","order","order_item","order_payment","order_discount","order_sku_occupation","payment_order","payment_admission_attempt","local_message","kitchen_order","kitchen_order_item","dining_session","dining_table","dish","resource_request","admin_operation_log","shop","shop_opening_evidence","merchant_entitlement_guard","merchant_subscription_revision")){
            var rows=new ArrayList<>(jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M));rows.sort(Comparator.comparing(Object::toString));result.put(table,rows);
        }return result;
    }
    static Stream<Arguments> dualActions(){return Stream.of("UNVERIFIED","ARCHIVED").flatMap(s->ACTIONS.stream().filter(a->!a.equals("mini-create")).map(a->Arguments.of(s,a)));}
    @ParameterizedTest @MethodSource("dualActions") void targetRestrictionWinsAcrossDistinctHttpWritersWithNoSideEffects(String state,String action){
        state(state);tenantLimit(state.equals("UNVERIFIED")?"ENDED":"UNCONFIGURED");var before=saleSnapshot();
        var r=action(action);assertEquals(state.equals("UNVERIFIED")?3013:3011,r.path("code").asInt(),r.toString());
        var projection=call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null);assertEquals(0,projection.path("code").asInt());assertFalse(projection.path("data").path("canAcceptNewOrder").asBoolean());
        assertEquals(state.equals("UNVERIFIED")?"SHOP_SOURCE_UNVERIFIED":"SHOP_ARCHIVED",projection.path("data").path("statusReason").asText());
        assertEquals(before,saleSnapshot());verify(gateway,never()).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    @ParameterizedTest @ValueSource(strings={"UNVERIFIED","ARCHIVED"}) void finalDualRestrictionRollsBackEveryNewSaleEffect(String state){
        admin();var before=saleSnapshot();BizException error=assertThrows(BizException.class,()->tx().execute(t->{
            orders.create(OrderService.CreateRequest.forStaff(SHOP,TABLE,SESSION,null,List.of(new OrderService.Line(DISH,2)),0L,false,null));
            if(state.equals("UNVERIFIED"))jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);
            else FixtureShopOpening.archive(jdbc,M,SHOP,M+81);
            jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);return null;
        }));assertEquals(state.equals("UNVERIFIED")?3013:3011,error.getCode());assertEquals(before,saleSnapshot());
    }
    @Test void realInFlightPaymentPreventsArchiveAndLateSignatureAfterPause()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        doAnswer(c->{entered.countDown();assertTrue(release.await(8,TimeUnit.SECONDS));return "accepted-before-pause";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        try{
            var paying=pool.submit(()->action("mini-prepay"));assertTrue(entered.await(5,TimeUnit.SECONDS));
            var original=jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M);assertEquals(0,((Number)original.get("status")).intValue());
            var before=saleSnapshot();var preview=call(true,HttpMethod.GET,"/admin/shop/"+SHOP+"/archive-preview",null);assertEquals(0,preview.path("code").asInt(),preview.toString());
            boolean unconfirmed=false;for(var blocker:preview.path("data").path("blockers"))if(blocker.path("kind").asText().equals("UNCONFIRMED_PAYMENT")){assertTrue(blocker.path("count").asInt()>0);unconfirmed=true;}assertTrue(unconfirmed,preview.toString());
            long version=jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,SHOP);
            var archived=call(true,HttpMethod.POST,"/admin/shop/"+SHOP+"/archive",Map.of("contractVersion",2,"requestId","inflight-archive","expectedVersion",Long.toString(version),"reason","真实在途支付检查"));
            assertEquals(3013,archived.path("code").asInt(),archived.toString());assertEquals(before,saleSnapshot());
            state("PAUSED");release.countDown();var r=paying.get(8,TimeUnit.SECONDS);assertEquals(3011,r.path("code").asInt(),r.toString());assertFalse(r.path("data").has("paySign"));
            var retained=jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M);
            for(String col:List.of("payment_no","amount","status","expire_at")){assertNotNull(original.get(col),col);assertEquals(original.get(col),retained.get(col),col);}
            assertEquals(3011,action("mini-prepay").path("code").asInt());assertEquals(retained,jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M));verify(gateway,times(1)).jsapiPrepay(anyString(),anyString(),anyString(),any());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @Test void pausedTrustedShopCanBeEnabledThroughV2Maintenance(){
        state("PAUSED");long version=jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,SHOP);
        var r=call(true,HttpMethod.PUT,"/admin/shop/"+SHOP,Map.of("contractVersion",2,"requestId","c3-enable","expectedVersion",Long.toString(version),"reason","本地启用验证","patch",Map.of("businessStatus",1)));
        assertEquals(0,r.path("code").asInt(),r.toString());assertEquals(0,action("mini-create").path("code").asInt());
    }

    static Stream<Arguments> calendarBlocks(){return Stream.of("CLOSED","OUTSIDE_HOURS","UNCONFIGURED","INVALID").flatMap(s->ACTIONS.stream().map(a->Arguments.of(s,a)));}
    void calendarState(String state){
        if(state.equals("UNCONFIGURED")){tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);jdbc.update("DELETE FROM shop_calendar_rule WHERE merchant_id=?",M);jdbc.update("DELETE FROM shop_calendar WHERE merchant_id=?",M);return null;});}
        else if(state.equals("INVALID"))jdbc.update("UPDATE shop_calendar SET calendar_hash=REPEAT('a',64) WHERE merchant_id=?",M);
        else {var c=FixtureShopCalendar.slots("11:00","12:00",0);if(state.equals("CLOSED"))for(var day:c.get("weekly")){((com.fasterxml.jackson.databind.node.ObjectNode)day).put("mode","CLOSED");((com.fasterxml.jackson.databind.node.ArrayNode)day.get("slots")).removeAll();}FixtureShopCalendar.set(jdbc,manager,M,SHOP,c);}
    }
    @ParameterizedTest @MethodSource("calendarBlocks") void everyNewPathUsesSameCalendarDecisionAndPreservesOriginals(String state,String action){
        calendarState(state);var before=saleSnapshot();var result=action(action);assertEquals(state.equals("UNCONFIGURED")||state.equals("INVALID")?3013:3011,result.path("code").asInt(),result.toString());
        var view=call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null).path("data");assertEquals(1,view.path("tradingContractVersion").asInt());assertEquals(state,view.path("scheduleState").asText());assertFalse(view.path("canAcceptNewOrder").asBoolean());assertFalse(view.path("isOpenNow").asBoolean());assertTrue(view.path("businessDate").isNull());assertEquals("UNCONFIGURED",view.path("businessDayStatus").asText());assertEquals(NOW.get(),view.path("evaluatedAt").asLong());
        assertEquals(0,call(false,HttpMethod.GET,"/mini/order/"+unpaid,null).path("code").asInt());assertEquals(before,saleSnapshot());verify(gateway,never()).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    @ParameterizedTest @ValueSource(strings={"CLOCK","CONFIG"}) void crossingCalendarBeforeCommitRollsBackAllNewSaleEffects(String cause){
        FixtureShopCalendar.set(jdbc,manager,M,SHOP,FixtureShopCalendar.slots("09:00","11:00",0));admin();var before=saleSnapshot();
        var e=assertThrows(BizException.class,()->tx().execute(t->{orders.create(OrderService.CreateRequest.forStaff(SHOP,TABLE,SESSION,null,List.of(new OrderService.Line(DISH,2)),0L,false,null));if(cause.equals("CLOCK"))NOW.addAndGet(3600000);else jdbc.update("UPDATE shop_calendar SET calendar_hash=REPEAT('b',64) WHERE merchant_id=?",M);return null;}));
        assertEquals(cause.equals("CLOCK")?3011:3013,e.getCode());assertEquals(before,saleSnapshot());
    }
    @Test void originalOrderSnapshotsStayAtCreationAcrossItemsCancellationAndClosedCalendar()throws Exception{
        var original=jdbc.queryForList("SELECT order_no,trading_snapshot_json FROM `order` WHERE merchant_id=? ORDER BY order_no",M);assertEquals(3,original.size());
        for(var row:original){var n=new com.fasterxml.jackson.databind.ObjectMapper().readTree((String)row.get("trading_snapshot_json"));assertEquals(1,n.path("schemaVersion").asInt());assertEquals("2026-11-09",n.path("scheduleDate").asText());assertEquals("Asia/Shanghai",n.path("zone").asText());assertEquals(NOW.get(),n.path("evaluatedAt").asLong());assertFalse(n.has("businessDate"));assertEquals("1",n.path("calendarVersion").asText());assertEquals(jdbc.queryForObject("SELECT calendar_hash FROM shop_calendar WHERE merchant_id=?",String.class,M),n.path("calendarHash").asText());assertEquals(java.time.Instant.parse("2026-11-08T16:00:00Z").toEpochMilli(),n.path("windowStart").asLong());assertEquals(java.time.Instant.parse("2026-11-09T16:00:00Z").toEpochMilli(),n.path("windowEnd").asLong());}
        assertEquals(0,action("staff-items").path("code").asInt());assertEquals(original,jdbc.queryForList("SELECT order_no,trading_snapshot_json FROM `order` WHERE merchant_id=? ORDER BY order_no",M));
        calendarState("CLOSED");assertEquals(0,call(false,HttpMethod.POST,"/mini/order/"+unpaid+"/cancel",null).path("code").asInt());assertEquals(original,jdbc.queryForList("SELECT order_no,trading_snapshot_json FROM `order` WHERE merchant_id=? ORDER BY order_no",M));
        assertEquals(4,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,unpaidId));
    }
    @Test void calendarReasonRemainsAfterEarlierTenantRestrictionAndResumingDoesNotOverrideHours(){
        calendarState("OUTSIDE_HOURS");state("PAUSED");String key="calendar-resume";var request=Map.of("contractVersion",2,"requestId",key,"expectedVersion","1","reason","仅解除暂停","patch",Map.of("businessStatus",1));
        assertEquals(0,call(true,HttpMethod.PUT,"/admin/shop/"+SHOP,request).path("code").asInt());var view=call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null).path("data");assertEquals("SHOP_OUTSIDE_HOURS",view.path("statusReason").asText());assertFalse(view.path("canAcceptNewOrder").asBoolean());
        tenantLimit("ENDED");view=call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null).path("data");assertEquals("RESTRICTED_NEW",view.path("statusReason").asText());
    }
    @Autowired com.dining.saas.module.merchant.service.ShopCalendarService calendarService;
    com.fasterxml.jackson.databind.node.ObjectNode closeBody(){var n=FixtureShopCalendar.JSON.createObjectNode().put("contractVersion",1).put("requestId","calendar-race").put("expectedResourceVersion","1").put("expectedCalendarVersion","1").put("reason","日历与销售真实竞争");n.set("calendar",FixtureShopCalendar.closed());return n;}
    void awaitCalendarGuardWait(long holder)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(System.nanoTime()<until){var waits=jdbc.queryForList("SELECT r.OBJECT_NAME,r.LOCK_DATA,rt.PROCESSLIST_ID waiter,bt.PROCESSLIST_ID holder FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=r.THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=b.THREAD_ID WHERE r.OBJECT_SCHEMA=DATABASE() AND r.OBJECT_NAME='merchant_entitlement_guard' AND bt.PROCESSLIST_ID=?",holder);if(!waits.isEmpty()){System.out.println("Calendar guard wait "+waits);return;}Thread.sleep(10);}
        fail("Expected competing request to wait on the owned tenant guard");
    }
    @ParameterizedTest @ValueSource(booleans={false,true}) void actualCalendarSaveAndSaleSerializeBothDirections(boolean calendarFirst)throws Exception{
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var holder=new java.util.concurrent.atomic.AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{
            var first=pool.submit(()->{admin();try{return tx().execute(t->{holder.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));
                if(calendarFirst)calendarService.save(SHOP,com.dining.saas.module.merchant.dto.ShopCalendarInput.parse(closeBody().toString(),false,null));
                else orders.create(OrderService.CreateRequest.forStaff(SHOP,TABLE,SESSION,null,List.of(new OrderService.Line(DISH,1)),0L,false,null));
                held.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return true;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(held.await(5,TimeUnit.SECONDS));var second=pool.submit(()->calendarFirst?action("mini-create"):call(true,HttpMethod.PUT,"/admin/shop/"+SHOP+"/calendar",closeBody()));
            awaitCalendarGuardWait(holder.get());release.countDown();assertTrue(first.get(5,TimeUnit.SECONDS));assertEquals(calendarFirst?3011:0,second.get(5,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(calendarFirst?3:4,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,M));
            assertEquals(2,jdbc.queryForObject("SELECT version FROM shop_calendar WHERE merchant_id=?",Integer.class,M));assertEquals(2,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Integer.class,SHOP));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop_calendar_request WHERE merchant_id=?",Integer.class,M));
            for(String snapshot:jdbc.queryForList("SELECT trading_snapshot_json FROM `order` WHERE merchant_id=?",String.class,M))assertEquals("1",FixtureShopCalendar.JSON.readTree(snapshot).path("calendarVersion").asText());
            assertEquals("CLOSED",call(false,HttpMethod.GET,"/mini/shop/"+SHOP,null).path("data").path("scheduleState").asText());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @Test void saleWaitingOnGuardRechecksTheClockAfterCalendarCloses()throws Exception{
        FixtureShopCalendar.set(jdbc,manager,M,SHOP,FixtureShopCalendar.slots("09:00","11:00",0));var before=saleSnapshot();
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var holder=new java.util.concurrent.atomic.AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{var blocker=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);holder.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return true;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));var sale=pool.submit(()->action("mini-create"));awaitCalendarGuardWait(holder.get());NOW.addAndGet(3600000);release.countDown();assertTrue(blocker.get(5,TimeUnit.SECONDS));assertEquals(3011,sale.get(5,TimeUnit.SECONDS).path("code").asInt());assertEquals(before,saleSnapshot());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }

    @Test void addDishCreatesItsOwnCalendarSnapshotWithoutRewritingParent()throws Exception{
        String parent=jdbc.queryForObject("SELECT trading_snapshot_json FROM `order` WHERE order_no=?",String.class,paid);
        NOW.addAndGet(1000);var response=action("mini-add");assertEquals(0,response.path("code").asInt(),response.toString());
        assertEquals(parent,jdbc.queryForObject("SELECT trading_snapshot_json FROM `order` WHERE order_no=?",String.class,paid));
        var rows=jdbc.queryForList("SELECT trading_snapshot_json FROM `order` WHERE merchant_id=? AND order_no NOT IN (?,?,?)",String.class,M,unpaid,paid,staff);assertEquals(1,rows.size());
        var added=FixtureShopCalendar.JSON.readTree(rows.get(0));assertEquals(NOW.get(),added.path("evaluatedAt").asLong());assertEquals("1",added.path("calendarVersion").asText());assertEquals("2026-11-09",added.path("scheduleDate").asText());assertEquals(FixtureShopCalendar.JSON.readTree(parent).path("calendarHash"),added.path("calendarHash"));
    }

}
