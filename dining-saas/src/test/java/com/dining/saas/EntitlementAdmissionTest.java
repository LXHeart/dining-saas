package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.entitlement.service.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.module.store.service.TableSessionService;
import com.dining.saas.module.merchant.service.ShopService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.account.service.AdminAccountService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="dining.pay.require-config-on-order=false")
@Import(EntitlementAdmissionTest.TimeConfig.class)
class EntitlementAdmissionTest {
    static final long M=998417100,B=998417200,SHOP=M+1,ACTOR=M+2,TABLE=M+3,EMPTY=M+4,SESSION=M+5,DISH=M+6,MEMBER=M+7;
    static final long START=Instant.parse("2026-11-01T00:00:00Z").toEpochMilli(),END=START+10000,GRACE=END+10000;
    static final AtomicLong NOW=new AtomicLong(START+100);
    @TestConfiguration static class TimeConfig {
        @Bean @Primary Clock admissionClock(){return new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}public Instant instant(){return Instant.ofEpochMilli(NOW.get());}};}
    }
    @Autowired JdbcTemplate jdbc;@Autowired EntitlementAdmission admission;@Autowired PlatformTransactionManager manager;
    @Autowired TokenRevocationService revocations;
    @Autowired TableService tables;@Autowired TableSessionService sessions;@Autowired StaffOrderService staff;@Autowired OrderService orders;
    @Autowired com.dining.saas.module.merchant.service.ShopResourceService resources;
    @Autowired ShopService shops;@Autowired AdminAccountService accounts;@Autowired TestRestTemplate http;@Autowired JwtUtil jwt;
    @BeforeEach void seed(){
        clear();NOW.set(START+100);
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'ADMISSION_A','Admission A',1),(?,'ADMISSION_B','Admission B',1)",M,B);
        FixtureEntitlements.active(jdbc,M,START,END,GRACE);FixtureEntitlements.active(jdbc,B,START,END,GRACE);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'A',1,1)",SHOP,M);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?,'A','adm-a',1,?),(?,?,?,'B','adm-b',0,NULL)",TABLE,M,SHOP,SESSION,EMPTY,M,SHOP);
        jdbc.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,total_amount) VALUES(?,?,?,?,'ADMISSION-S',1,0)",SESSION,M,SHOP,TABLE);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'菜',1,100,1,0)",DISH,M,SHOP);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,'adm-member','会员',1)",MEMBER,M);
        admin();openedShop();
        FixtureShopCalendar.set(jdbc,manager,M,SHOP,FixtureShopCalendar.allDay());
    }
    @AfterEach void clear(){
        UserContext.clear();TenantContext.clear();
        for(long tenant:List.of(M,B)){FixtureShopCalendar.cleanup(jdbc,tenant);FixtureEntitlements.cleanup(jdbc,tenant);}
        for(String table:List.of("idempotent_commit","idempotent_record","resource_request","shop_opening_evidence","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_discount","order_payment","order_item","order","customer_identity","merchant_miniapp","dining_session_participant","dining_session","dining_table","dish","admin_operation_log","admin_user_shop","admin_user_role","admin_user","member","shop"))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id IN (?,?)",M,B);
        jdbc.update("DELETE FROM merchant WHERE id IN (?,?)",M,B);
    }
    void admin(){FixtureActors.admin(jdbc,M,ACTOR);}
    void member(){var u=new CurrentUser();u.setUserId(MEMBER);u.setMerchantId(M);u.setTokenType(TokenType.MEMBER);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);}
    TransactionTemplate tx(){var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx;}
    String create(){return staff.create(new StaffOrderService.CreateRequest("ADMISSION-S",List.of(new StaffOrderService.StaffLine(DISH,null,1)),null)).orderNo();}
    int count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE merchant_id=?",Integer.class,M);}
    void denied(int code,Runnable action){assertEquals(code,assertThrows(BizException.class,action::run).getCode());}
    @Test void requiresActualReadCommittedAndNeverLeaksPermitAcrossTransactions(){
        assertThrows(IllegalStateException.class,admission::begin);
        var rr=tx();rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThrows(IllegalStateException.class,()->rr.execute(s->admission.begin()));
        var permit=tx().execute(s->{var p=admission.begin();assertSame(p,admission.begin());p.require(SHOP,"ORDER_CREATE");return p;});
        assertThrows(IllegalStateException.class,permit::recheck);
        tx().execute(s->{assertNotSame(permit,admission.begin());return null;});
    }
    @Test void nestedRequiresNewSuspendsAndRestoresTheOuterPermit(){
        tx().execute(s->{var outer=admission.begin();outer.require(SHOP,"ORDER_CREATE");
            var inner=tx();inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            UserContext.clear();TenantContext.setTenantId(B);
            try{inner.execute(t->{admission.begin().require(null,"ORDER_CREATE");return null;});}finally{admin();}
            assertSame(outer,admission.begin());outer.recheck();return null;});
    }
    @Test void missingGuardNeverCreatesAContractOrANewTableSession(){
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);
        denied(3013,()->tables.open(new TableService.OpenRequest(EMPTY,2)));
        assertEquals(1,count("dining_session"));assertEquals(0,count("merchant_entitlement_guard"));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,EMPTY));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void nestedStaffOrderCreationUsesOnePermitAndPreservesBusinessAmounts(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        String no=create();assertEquals(100,jdbc.queryForObject("SELECT pay_amount FROM `order` WHERE merchant_id=? AND order_no=?",Long.class,M,no));
        assertEquals(1,count("order"));assertEquals(ACTOR,jdbc.queryForObject("SELECT created_by FROM `order` WHERE order_no=?",Long.class,no));
    }
    @Test void expiryAtCommitRollsBackSessionAndTableTogether(){
        assertThrows(BizException.class,()->tx().execute(s->{tables.open(new TableService.OpenRequest(EMPTY,2));NOW.set(GRACE);return null;}));
        assertEquals(1,count("dining_session"));assertEquals(0,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,EMPTY));
    }
    @Test void futureDenialIsReevaluatedFromRawFactsBeforeCommit(){
        long from=START+1000;
        jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT','SYN-FUTURE','stored_card','TENANT','[]','{\"enabled\":false}',?,?,'ACTIVE',1,'test')",M+50,M,M,FixtureEntitlements.date(from),FixtureEntitlements.date(GRACE));
        denied(3019,()->tx().execute(s->{var p=admission.begin();p.require(null,"STORED_RECHARGE");assertEquals(from,p.validTo("STORED_RECHARGE"));
            jdbc.update("UPDATE merchant SET name='must rollback' WHERE id=?",M);NOW.set(from);return null;}));
        assertEquals("Admission A",jdbc.queryForObject("SELECT name FROM merchant WHERE id=?",String.class,M));
    }
    @Test void expiredServiceRejectsNewSalesButAllowsExistingSessionBinding(){
        String no=create();long order=jdbc.queryForObject("SELECT id FROM `order` WHERE order_no=?",Long.class,no);NOW.set(GRACE);
        denied(3011,this::create);
        denied(3011,()->staff.updateItems(order,new StaffOrderService.UpdateItemsRequest(List.of(new StaffOrderService.StaffLine(DISH,null,2)),null)));
        denied(3011,()->staff.settle(new StaffOrderService.SettleRequest(no,List.of(new StaffOrderService.SettlePayment(5,100L)),null)));
        assertEquals(100,jdbc.queryForObject("SELECT pay_amount FROM `order` WHERE id=?",Long.class,order));assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,order));
        member();assertNotNull(sessions.bind("adm-a"));denied(3011,()->sessions.bind("adm-b"));assertEquals(1,count("dining_session_participant"));
    }
    void openedShop(){
        jdbc.update("UPDATE shop SET created_at=? WHERE id=?",FixtureEntitlements.date(START-1000),SHOP);
        tx().execute(t->{admission.begin();FixtureShopOpening.legacy(jdbc,M,SHOP,M+80);return null;});
    }
    void resourcePatch(String key,String patch){
        long v=jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,SHOP);
        String raw="{\"contractVersion\":2,\"requestId\":\""+key+"\",\"expectedVersion\":\""+v+"\",\"reason\":\"本地兼容验证\",\"patch\":"+patch+"}";
        resources.update(SHOP,com.dining.saas.module.merchant.dto.ShopResourceInput.parse(raw,"UPDATE",null));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void missingQuotaBlocksOnlyNewResourcesAndReopenUsesExistingSlot(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        denied(3013,()->shops.create(new Shop()));denied(3013,()->accounts.create("blocked","local-secret","test",null));assertEquals(1,count("admin_user"));assertEquals(1,count("shop"));
        resourcePatch("close","{\"businessStatus\":0}");
        resourcePatch("open","{\"businessStatus\":1}");assertEquals(1,jdbc.queryForObject("SELECT business_status FROM shop WHERE id=?",Integer.class,SHOP));
        NOW.set(GRACE);resourcePatch("expired-close","{\"businessStatus\":0}");denied(3011,()->resourcePatch("expired-open","{\"businessStatus\":1}"));
        resourcePatch("details","{\"name\":\"善后联系方式\"}");assertEquals("善后联系方式",jdbc.queryForObject("SELECT name FROM shop WHERE id=?",String.class,SHOP));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void realTableLockWaitCrossingExpiryCannotCommitNewSession(int merchantStatus)throws Exception{
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var blocker=pool.submit(()->tx().execute(s->{jdbc.queryForObject("SELECT id FROM dining_table WHERE id=? FOR UPDATE",Long.class,EMPTY);held.countDown();await(release);return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));
            var opening=pool.submit(()->{admin();try{return tables.open(new TableService.OpenRequest(EMPTY,2));}finally{UserContext.clear();TenantContext.clear();}});
            waitForLock("dining_table");NOW.set(GRACE);release.countDown();blocker.get(5,TimeUnit.SECONDS);
            var error=assertThrows(ExecutionException.class,()->opening.get(5,TimeUnit.SECONDS));assertInstanceOf(BizException.class,error.getCause());assertEquals(3011,((BizException)error.getCause()).getCode());
            assertEquals(1,count("dining_session"));assertEquals(0,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,EMPTY));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
    }
    @Test void guardSerializesSourceWriterWhileOtherTenantContinues()throws Exception{
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var sale=pool.submit(()->{admin();try{return tx().execute(s->{admission.begin().require(SHOP,"ORDER_CREATE");held.countDown();await(release);return true;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(held.await(5,TimeUnit.SECONDS));var writer=pool.submit(()->tx().execute(s->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);jdbc.update("UPDATE merchant_entitlement_guard SET version=version+1 WHERE merchant_id=?",M);return true;}));
            waitForLock("merchant_entitlement_guard");UserContext.clear();TenantContext.setTenantId(B);tx().execute(s->{admission.begin().require(null,"ORDER_CREATE");return null;});admin();
            release.countDown();sale.get(5,TimeUnit.SECONDS);writer.get(5,TimeUnit.SECONDS);denied(3011,this::create);
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
    }
    @Test void merchantDisableCannotPassAnAdmissionSafetyLock()throws Exception{
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var disable=pool.submit(()->tx().execute(s->{jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);held.countDown();await(release);return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));var opening=pool.submit(()->{admin();try{return tables.open(new TableService.OpenRequest(EMPTY,2));}finally{UserContext.clear();TenantContext.clear();}});
            waitForLock("merchant");release.countDown();disable.get(5,TimeUnit.SECONDS);
            var error=assertThrows(ExecutionException.class,()->opening.get(5,TimeUnit.SECONDS));assertInstanceOf(BizException.class,error.getCause());assertEquals(1,count("dining_session"));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void httpMiniCreateUsesActualReadCommittedAndHistoricalReplaySurvivesExpiry(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        member();sessions.bind("adm-a");HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(MEMBER,TokenType.MEMBER,M,false,Set.of(),false,0,0));h.set("Idempotency-Key","admission-mini-create");
        String body="{\"sessionNo\":\"ADMISSION-S\",\"items\":[{\"dishId\":\""+DISH+"\",\"qty\":1}],\"pointAmount\":0,\"useStored\":false}";
        h.setContentType(MediaType.APPLICATION_JSON);
        var first=http.exchange("/mini/order/create",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();assertEquals(0,first.path("code").asInt(),first.toString());
        NOW.set(GRACE);var replay=http.exchange("/mini/order/create",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();assertEquals(0,replay.path("code").asInt(),replay.toString());assertEquals(first.path("data"),replay.path("data"));assertEquals(1,count("order"));
        h.set("Idempotency-Key","admission-mini-new");assertEquals(3011,http.exchange("/mini/order/create",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody().path("code").asInt());
    }
    @ParameterizedTest @ValueSource(strings={"status","business_status"}) void existingShopEnableAndUnknownStateAreNotNewQuotaOrGuessedState(String column){
        resourcePatch("disable","{\"status\":0}");
        resourcePatch("enable","{\"status\":1}");
        assertEquals(1,jdbc.queryForObject("SELECT status FROM shop WHERE id=?",Integer.class,SHOP));
        denied(1000,()->resourcePatch("invalid","{\"status\":7}"));assertEquals(1,jdbc.queryForObject("SELECT status FROM shop WHERE id=?",Integer.class,SHOP));
        jdbc.update("UPDATE shop SET "+column+"=7 WHERE id=?",SHOP);denied(3013,()->resourcePatch("unknown-enable","{\"status\":1}"));
        jdbc.update("UPDATE shop SET status=1,business_status=1 WHERE id=?",SHOP);
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);
        denied(3013,()->resourcePatch("no-guard-disable","{\"status\":0}"));denied(3013,()->resourcePatch("no-guard-enable","{\"status\":1}"));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void httpAddDishUsesReadCommittedAndExpiredPaidOrderGivesNoNewSale(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        member();sessions.bind("adm-a");
        String no=orders.create(OrderService.CreateRequest.forMini("ADMISSION-S",MEMBER,List.of(new OrderService.Line(DISH,1)),0L,false,null,null)).getOrderNo();
        jdbc.update("UPDATE `order` SET status=1 WHERE order_no=? AND merchant_id=?",no,M);
        HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(MEMBER,TokenType.MEMBER,M,false,Set.of(),false,0,0));h.set("Idempotency-Key","admission-add");h.setContentType(MediaType.APPLICATION_JSON);
        String body="{\"items\":[{\"dishId\":\""+DISH+"\",\"qty\":1}]}";
        var result=http.exchange("/mini/order/"+no+"/add-dish",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();assertEquals(0,result.path("code").asInt(),result.toString());assertEquals(2,count("order"));
        NOW.set(GRACE);h.set("Idempotency-Key","admission-add-expired");
        assertEquals(3011,http.exchange("/mini/order/"+no+"/add-dish",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody().path("code").asInt());assertEquals(2,count("order"));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void miniRevokedAfterHttpAuthenticationWhileWaitingGuardCannotCreate(int merchantStatus)throws Exception{
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        member();sessions.bind("adm-a");
        HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(MEMBER,TokenType.MEMBER,M,false,Set.of(),false,0,0));h.set("Idempotency-Key","admission-revoke-wait");h.setContentType(MediaType.APPLICATION_JSON);
        String body="{\"sessionNo\":\"ADMISSION-S\",\"items\":[{\"dishId\":\""+DISH+"\",\"qty\":1}]}";
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var blocker=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();await(release);return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));var request=pool.submit(()->http.exchange("/mini/order/create",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class));
            waitForLock("merchant_entitlement_guard");revocations.revokeMember(MEMBER);assertEquals(1,jdbc.queryForObject("SELECT token_version FROM member WHERE id=?",Integer.class,MEMBER));
            release.countDown();blocker.get(5,TimeUnit.SECONDS);var response=request.get(5,TimeUnit.SECONDS).getBody();
            assertAll(()->assertEquals(2001,response.path("code").asInt(),response.toString()),()->assertEquals(0,count("order")));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void customerChangesAfterAuthenticationWhileWaitingGuardAreRejected(int merchantStatus)throws Exception{
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        long customer=M+8;String appid="wx-admission-fixture";
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,X'01',1)",M+9,M,appid);
        jdbc.update("INSERT INTO customer_identity(id,merchant_id,appid,openid,status,token_version) VALUES(?,?,?,'customer-admission',1,0)",customer,M,appid);
        for(String change:List.of("logout","app-revoked","membership-linked")){
            jdbc.update("UPDATE merchant_miniapp SET auth_status=1 WHERE merchant_id=?",M);
            jdbc.update("UPDATE customer_identity SET token_version=0,member_id=NULL WHERE id=?",customer);
            CurrentUser u=new CurrentUser();u.setUserId(customer);u.setMerchantId(M);u.setTokenType(TokenType.CUSTOMER);u.setAppid(appid);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);
            sessions.bind("adm-a");
            HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(customer,TokenType.CUSTOMER,M,false,Set.of(),false,0,0,JwtUtil.Purpose.ACCESS,appid));h.set("Idempotency-Key","customer-"+change);h.setContentType(MediaType.APPLICATION_JSON);
            String body="{\"sessionNo\":\"ADMISSION-S\",\"items\":[{\"dishId\":\""+DISH+"\",\"qty\":1}]}";
            var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
            try{
                var blocker=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();await(release);return null;}));
                assertTrue(held.await(5,TimeUnit.SECONDS));var request=pool.submit(()->http.exchange("/mini/order/create",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class));
                waitForLock("merchant_entitlement_guard");
                if(change.equals("logout"))revocations.revokeCustomer(customer);
                else if(change.equals("app-revoked"))jdbc.update("UPDATE merchant_miniapp SET auth_status=2 WHERE merchant_id=?",M);
                else tx().execute(t->{jdbc.queryForObject("SELECT id FROM merchant WHERE id=? FOR UPDATE",Long.class,M);jdbc.update("UPDATE customer_identity SET member_id=? WHERE id=?",MEMBER,customer);return null;});
                release.countDown();blocker.get(5,TimeUnit.SECONDS);var response=request.get(5,TimeUnit.SECONDS).getBody();
                assertAll(()->assertEquals(2001,response.path("code").asInt(),change+response),()->assertEquals(0,count("order")));
            }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
        }
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void revocationWaitsForAnAdmittedTransactionThenRejectsTheOldToken(int merchantStatus)throws Exception{
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var transaction=pool.submit(()->{member();try{return tx().execute(t->{admission.begin().require(SHOP,"ORDER_CREATE");held.countDown();await(release);return true;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(held.await(5,TimeUnit.SECONDS));var revoke=pool.submit(()->{TenantContext.setTenantId(M);try{revocations.revokeMember(MEMBER);return true;}finally{TenantContext.clear();}});
            waitForLock("merchant");assertEquals(0,jdbc.queryForObject("SELECT token_version FROM member WHERE id=?",Integer.class,MEMBER));
            release.countDown();assertTrue(transaction.get(5,TimeUnit.SECONDS));assertTrue(revoke.get(5,TimeUnit.SECONDS));
            member();denied(2001,()->sessions.bind("adm-a"));assertEquals(1,jdbc.queryForObject("SELECT token_version FROM member WHERE id=?",Integer.class,MEMBER));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
    }
    void waitForLock(String table)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(System.nanoTime()<until){if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=?",Integer.class,table)>0)return;Thread.sleep(10);}
        fail("No real InnoDB lock wait observed");
    }
    static void await(CountDownLatch latch){try{assertTrue(latch.await(6,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
}
