package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.pay.service.PaymentAnomalyService;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="dining.pay.require-config-on-order=false")
@org.springframework.context.annotation.Import(StaffOrderShopScopeTest.GateConfig.class)
class StaffOrderShopScopeTest {
    static final long M=9978000,A=9978011,B=9978012,ROOT=9978020,STAFF=9978021,VIEW=9978022;
    static final long TA=9978031,TB=9978032,TARGET=9978033,EMPTY=9978034,DA=9978041,DB=9978042;
    static volatile CountDownLatch atTotal,continueTotal,beforeLock,continueLock,atMergeLock;
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        DiningSessionMapper gatedSessions(@org.springframework.beans.factory.annotation.Qualifier("diningSessionMapper") DiningSessionMapper actual){
            return (DiningSessionMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),new Class<?>[]{DiningSessionMapper.class},(proxy,method,args)->{
                String thread=Thread.currentThread().getName();
                if(method.getName().equals("lockById") && thread.equals("scope-merge") && atMergeLock!=null) atMergeLock.countDown();
                if(method.getName().equals("addTotal") && thread.equals("scope-order-write") && atTotal!=null){atTotal.countDown();assertTrue(continueTotal.await(5,TimeUnit.SECONDS));}
                if(method.getName().equals("lockById") && thread.equals("scope-stale-lock") && beforeLock!=null){beforeLock.countDown();assertTrue(continueLock.await(5,TimeUnit.SECONDS));}
                try{return method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            });
        }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired StaffOrderService staff;
    @Autowired OrderService orders;
    @Autowired RefundService refunds;
    @Autowired com.dining.saas.module.pay.service.RefundNotifyTxService refundNotify;
    @Autowired TableService tables;
    @Autowired PaymentAnomalyService anomalies;
    @Autowired AdminPermissionService permissions;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    String sa,sb,targetSession,oa,ob;long orderA,orderB;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;
    @BeforeEach void seed(){
        clear();jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'STAFF_SCOPE','Staff scope',1)",M);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,business_status,status) VALUES(?,?,'A',1,1),(?,?,'B',1,1)",A,M,B,M);
        for(long id:List.of(TA,TB,TARGET,EMPTY))jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,4,?,0)",id,M,id==TB?B:A,"T"+id,"staff_scope_"+id);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'A dish',1,100,1,0),(?,?,?,'B dish',1,300,1,0)",DA,M,A,DB,M,B);
        FixtureEntitlements.active(jdbc,M);
        FixtureActors.admin(jdbc,M,ROOT);
        FixtureShopOpening.opened(jdbc,manager,M,A,M+80);FixtureShopOpening.opened(jdbc,manager,M,B,M+81);
        FixtureShopCalendar.set(jdbc,manager,M,A,FixtureShopCalendar.allDay());
        FixtureShopCalendar.set(jdbc,manager,M,B,FixtureShopCalendar.allDay());
        for(long id:List.of(STAFF,VIEW)){
            jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'unused',0,1,?)",id,M,"staff_"+id,id==VIEW?"ALL":"SET");
            if(id==STAFF)jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id+100,M,id,A);
            jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,'staff')",id+1000,M,"staff_"+id);
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id+2000,M,id,id+1000);
            for(String code:id==VIEW?List.of("table:operate"):List.of("table:operate","order:settle","order:refund"))jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",key(),M,id+1000,code);
        }
        sa=tables.open(new TableService.OpenRequest(TA,2)).sessionNo();sb=tables.open(new TableService.OpenRequest(TB,2)).sessionNo();targetSession=tables.open(new TableService.OpenRequest(TARGET,2)).sessionNo();
        oa=staff.create(new StaffOrderService.CreateRequest(sa,lines(DA),"test")).orderNo();ob=staff.create(new StaffOrderService.CreateRequest(sb,lines(DB),"test")).orderNo();
        orderA=jdbc.queryForObject("SELECT id FROM `order` WHERE order_no=?",Long.class,oa);orderB=jdbc.queryForObject("SELECT id FROM `order` WHERE order_no=?",Long.class,ob);actor(STAFF);
    }
    @AfterEach void cleanup(){if(continueTotal!=null)continueTotal.countDown();if(continueLock!=null)continueLock.countDown();atTotal=null;continueTotal=null;beforeLock=null;continueLock=null;atMergeLock=null;clear();}
    void clear(){FixtureShopCalendar.cleanup(jdbc,M);FixtureEntitlements.cleanup(jdbc,M);UserContext.clear();TenantContext.clear();for(String t:List.of("idempotent_commit","idempotent_record","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_payment","order_discount","order_item","refund_order_item","refund_order","payment_order","order","dining_session","dining_table","dish","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user","shop_opening_evidence","shop"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    long key(){return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;}
    List<StaffOrderService.StaffLine> lines(long dish){return List.of(new StaffOrderService.StaffLine(dish,null,1));}
    CurrentUser actor(long id){TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(id==ROOT);u.setPermissions(permissions.loadPermissionCodes(id,M,id==ROOT));u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));UserContext.set(u);return u;}
    void denied(Runnable action){assertEquals(2003,assertThrows(BizException.class,action::run).getCode());}
    StaffOrderService.SettleRequest cash(String no,long amount){return new StaffOrderService.SettleRequest(no,List.of(new StaffOrderService.SettlePayment(5,amount)),null);}
    @Test void scopedStaffCannotReadOrMutateOtherShopOrders(){
        denied(()->staff.sessionBill(TB));denied(()->anomalies.list(ob));denied(()->staff.create(new StaffOrderService.CreateRequest(sb,lines(DB),"bad")));
        denied(()->staff.updateItems(orderB,new StaffOrderService.UpdateItemsRequest(lines(DB),"bad")));denied(()->staff.settle(cash(ob,300)));
        denied(()->staff.settlePlan(new StaffOrderService.SettlePlanRequest(TB,List.of(ob),null,List.of())));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderB));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Long.class,M));
        assertEquals(100,staff.sessionBill(TA).payableAmount());assertTrue(anomalies.list(oa).records().isEmpty());
    }
    @Test void mixedSettlePlanCannotRevealOrPartiallyAcceptAnotherShop(){
        assertThrows(BizException.class,()->staff.settlePlan(new StaffOrderService.SettlePlanRequest(TA,List.of(oa,ob),null,List.of())));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=? AND status=0",Long.class,M));
    }
    @Test void allScopeDoesNotSupplyFundsPermission(){actor(VIEW);denied(()->staff.settle(cash(oa,100)));denied(()->staff.settlePlan(new StaffOrderService.SettlePlanRequest(TA,List.of(oa),null,List.of())));assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderA));}
    @Test void transferredTableUsesCurrentSessionAndRetainsOriginalSnapshot(){
        actor(ROOT);tables.transfer(new TableService.TransferRequest(sa,EMPTY));actor(STAFF);
        assertEquals(TA,jdbc.queryForObject("SELECT table_id FROM `order` WHERE id=?",Long.class,orderA));
        var plan=staff.settlePlan(new StaffOrderService.SettlePlanRequest(EMPTY,List.of(oa),null,List.of()));assertEquals(100,plan.totalCashAmount());assertEquals(100,staff.sessionBill(EMPTY).payableAmount());
        staff.updateItems(orderA,new StaffOrderService.UpdateItemsRequest(lines(DA),"after transfer"));staff.settle(cash(oa,100));
        assertEquals(1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderA));
    }
    @Test void currentTransferredSessionWinsOverNewerClosedHistory() {
        actor(ROOT); tables.close(new TableService.CloseRequest(TARGET));
        tables.transfer(new TableService.TransferRequest(sa,TARGET)); actor(STAFF);
        assertEquals(sa, staff.sessionBill(TARGET).sessionNo());
        assertEquals(100, staff.sessionBill(TARGET).payableAmount());
        assertEquals(100, staff.settlePlan(new StaffOrderService.SettlePlanRequest(TARGET,List.of(oa),null,List.of())).totalCashAmount());
        staff.settle(cash(oa,100));
        assertEquals(100, refunds.previewTable(new RefundService.TablePreviewRequest(TARGET,null,null)).cap());
    }
    @Test void sameShopTableCannotPointAtAnotherTablesLiveSession() {
        jdbc.update("UPDATE dining_table SET session_id=(SELECT id FROM dining_session WHERE session_no=?) WHERE id=?",targetSession,TA);
        String targetOrder=staff.create(new StaffOrderService.CreateRequest(targetSession,lines(DA),"target")).orderNo();
        assertAll(()->denied(()->staff.sessionBill(TA)),
                ()->denied(()->staff.settlePlan(new StaffOrderService.SettlePlanRequest(TA,List.of(targetOrder),null,List.of()))),
                ()->denied(()->refunds.previewTable(new RefundService.TablePreviewRequest(TA,null,null))));
    }
    @Test void mismatchedSessionShopRefusesMutationAndLeaksNoBillOrders(){
        jdbc.update("UPDATE `order` SET shop_id=? WHERE id=?",B,orderA);assertEquals(0,staff.sessionBill(TA).orders().size());
        actor(ROOT);denied(()->staff.updateItems(orderA,new StaffOrderService.UpdateItemsRequest(lines(DA),"bad")));denied(()->staff.settle(cash(oa,100)));
        assertEquals(100,jdbc.queryForObject("SELECT pay_amount FROM `order` WHERE id=?",Long.class,orderA));
    }
    @Test void currentScopeHttpBillIsCoveredButOtherShopStillRefused(){
        CurrentUser u=actor(STAFF);String token=jwt.generate(STAFF,TokenType.ADMIN,M,false,u.getPermissions(),false,0,0);HttpHeaders h=new HttpHeaders();h.setBearerAuth(token);
        JsonNode a=http.exchange("/admin/order/table/"+TA+"/bill",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(0,a.path("code").asInt());assertEquals(100,a.path("data").path("payableAmount").asLong());
        JsonNode b=http.exchange("/admin/order/table/"+TB+"/bill",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(2003,b.path("code").asInt());
    }
    JsonNode post(String route,Object body,String key){
        CurrentUser u=UserContext.get();HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(u.getUserId(),TokenType.ADMIN,M,u.isSuperAdmin(),u.getPermissions(),false,0,u.getTokenVersion()));h.set("Idempotency-Key",key);
        return http.exchange(route,HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();
    }
    @Test void httpCreateAndSettleReplayOnlyOnce(){
        actor(STAFF);var body=new StaffOrderService.CreateRequest(sa,lines(DA),"http create");
        JsonNode created=post("/admin/order/create",body,"http-create");assertEquals(0,created.path("code").asInt(),created.toString());String no=created.path("data").path("orderNo").asText();
        assertEquals(no,post("/admin/order/create",body,"http-create").path("data").path("orderNo").asText());
        JsonNode settled=post("/admin/order/settle",cash(no,100),"http-settle");assertEquals(0,settled.path("code").asInt(),settled.toString());
        assertEquals(0,post("/admin/order/settle",cash(no,100),"http-settle").path("code").asInt());
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Long.class,M));
        assertEquals(100,jdbc.queryForObject("SELECT SUM(amount) FROM order_payment p JOIN `order` o ON o.id=p.order_id WHERE o.order_no=?",Long.class,no));
    }
    @Test void httpTableOpenHasActualReadCommittedScopeTransaction(){
        actor(STAFF);var body=new TableService.OpenRequest(EMPTY,2);JsonNode opened=post("/admin/table/open",body,"http-open");assertEquals(0,opened.path("code").asInt(),opened.toString());
        assertEquals(opened.path("data"),post("/admin/table/open",body,"http-open").path("data"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE table_id=?",Long.class,EMPTY));
    }
    @Test void cancellationAndMergeFollowSessionThenOrder() throws Exception {raceMerge(true);}
    @Test void amendmentAndMergeFollowSessionThenOrder() throws Exception {raceMerge(false);}
    void raceMerge(boolean cancel) throws Exception {
        atTotal=new CountDownLatch(1);continueTotal=new CountDownLatch(1);atMergeLock=new CountDownLatch(1);AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread writer=new Thread(()->{try{actor(STAFF);if(cancel)orders.cancel(oa);else staff.updateItems(orderA,new StaffOrderService.UpdateItemsRequest(List.of(new StaffOrderService.StaffLine(DA,null,2)),"race"));}catch(Throwable e){failure.set(e);}finally{TenantContext.clear();UserContext.clear();}},"scope-order-write");
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try{writer.start();assertTrue(atTotal.await(5,TimeUnit.SECONDS));CountDownLatch entered=new CountDownLatch(1);
            Future<?> merge=pool.submit(()->{Thread.currentThread().setName("scope-merge");actor(ROOT);entered.countDown();try{tables.merge(new TableService.MergeRequest(sa,targetSession));}finally{TenantContext.clear();UserContext.clear();}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));assertTrue(atMergeLock.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->merge.get(200,TimeUnit.MILLISECONDS));
            continueTotal.countDown();writer.join(5000);merge.get(5,TimeUnit.SECONDS);assertFalse(writer.isAlive());assertNull(failure.get());
            assertEquals(cancel?0L:200L,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,targetSession));
            assertEquals(targetSession,jdbc.queryForObject("SELECT s.session_no FROM `order` o JOIN dining_session s ON s.id=o.session_id WHERE o.id=?",String.class,orderA));
        }finally{continueTotal.countDown();writer.join(5000);pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void confirmedRefundCompletionAndMergeUseSameSessionOrder() throws Exception {
        staff.settle(cash(oa,100));
        var plan=refunds.preparePlan(new RefundService.RefundRequest(oa,null,"test refund",50L),"scope-refund-merge");
        refunds.startPlan(plan.refundNo(),plan.planVersion());
        atTotal=new CountDownLatch(1);continueTotal=new CountDownLatch(1);atMergeLock=new CountDownLatch(1);AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread writer=new Thread(()->{try{actor(STAFF);refunds.confirmPlan(plan.refundNo(),plan.planVersion(),50L,true);}catch(Throwable e){failure.set(e);}finally{TenantContext.clear();UserContext.clear();}},"scope-order-write");
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try{writer.start();assertTrue(atTotal.await(5,TimeUnit.SECONDS));CountDownLatch entered=new CountDownLatch(1);
            Future<?> merge=pool.submit(()->{Thread.currentThread().setName("scope-merge");actor(ROOT);entered.countDown();try{tables.merge(new TableService.MergeRequest(sa,targetSession));}finally{TenantContext.clear();UserContext.clear();}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));assertTrue(atMergeLock.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->merge.get(200,TimeUnit.MILLISECONDS));
            continueTotal.countDown();writer.join(5000);merge.get(5,TimeUnit.SECONDS);assertFalse(writer.isAlive());assertNull(failure.get());
            assertEquals(50,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,targetSession));
            assertEquals(1,jdbc.queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,plan.refundNo()));
            actor(STAFF);refunds.confirmPlan(plan.refundNo(),plan.planVersion(),50L,true);
            assertEquals(50,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,targetSession));
        }finally{continueTotal.countDown();writer.join(5000);pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }

    @Test void failedRefundNotificationAndMergeRestoreTotalOnlyOnce() throws Exception {
        staff.settle(cash(oa,100));
        var plan=refunds.preparePlan(new RefundService.RefundRequest(oa,null,"test refund",50L),"scope-failed-refund-merge");
        refunds.startPlan(plan.refundNo(),plan.planVersion());refunds.confirmPlan(plan.refundNo(),plan.planVersion(),50L,true);
        // Trusted callback transaction fixture: convert the settled channel snapshot to WeChat.
        // Signature/decryption belongs to RefundNotifyTest; no external payment is performed here.
        jdbc.update("UPDATE `order` SET cash_amount=0,wxpay_amount=100 WHERE id=?",orderA);
        jdbc.update("UPDATE order_payment SET pay_channel=1 WHERE order_id=?",orderA);
        jdbc.update("UPDATE refund_order SET cash_amount=0,wxpay_amount=50 WHERE refund_no=?",plan.refundNo());
        var plain=new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"refund_status\":\"CLOSED\",\"amount\":{\"refund\":50}}");
        atTotal=new CountDownLatch(1);continueTotal=new CountDownLatch(1);atMergeLock=new CountDownLatch(1);AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread writer=new Thread(()->{try{UserContext.clear();TenantContext.setTenantId(M);
            assertEquals(com.dining.saas.module.pay.notify.NotifyGateway.P_DONE,refundNotify.driveTerminalState(plan.refundNo(),plain,"REFUND.CLOSED").processStatus());
        }catch(Throwable e){failure.set(e);}finally{TenantContext.clear();UserContext.clear();}},"scope-order-write");
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try{writer.start();assertTrue(atTotal.await(5,TimeUnit.SECONDS));
            Future<?> merge=pool.submit(()->{Thread.currentThread().setName("scope-merge");actor(ROOT);try{tables.merge(new TableService.MergeRequest(sa,targetSession));}finally{TenantContext.clear();UserContext.clear();}});
            assertTrue(atMergeLock.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->merge.get(200,TimeUnit.MILLISECONDS));
            continueTotal.countDown();writer.join(5000);merge.get(5,TimeUnit.SECONDS);assertFalse(writer.isAlive());assertNull(failure.get());
            assertEquals(100,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,targetSession));
            assertEquals(2,jdbc.queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,plan.refundNo()));
            UserContext.clear();TenantContext.setTenantId(M);assertEquals(com.dining.saas.module.pay.notify.NotifyGateway.P_DUP,refundNotify.driveTerminalState(plan.refundNo(),plain,"REFUND.CLOSED").processStatus());
            assertEquals(100,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,targetSession));
            assertEquals(0,jdbc.queryForObject("SELECT refunded_amount FROM order_payment WHERE order_id=?",Long.class,orderA));
        }finally{continueTotal.countDown();writer.join(5000);pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }

    @Test void movedOrderBetweenParentDiscoveryAndLockRollsBackInsteadOfFollowingNewParent() throws Exception {
        beforeLock=new CountDownLatch(1);continueLock=new CountDownLatch(1);AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread cancel=new Thread(()->{try{actor(STAFF);orders.cancel(oa);}catch(Throwable e){failure.set(e);}finally{TenantContext.clear();UserContext.clear();}},"scope-stale-lock");
        try{cancel.start();assertTrue(beforeLock.await(5,TimeUnit.SECONDS));actor(ROOT);tables.merge(new TableService.MergeRequest(sa,targetSession));continueLock.countDown();cancel.join(5000);
            assertInstanceOf(BizException.class,failure.get());assertEquals(3014,((BizException)failure.get()).getCode());
            assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderA));assertEquals(100,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,targetSession));
            orders.cancel(oa);assertEquals(0,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,targetSession));
        }finally{continueLock.countDown();cancel.join(5000);}
    }
}
