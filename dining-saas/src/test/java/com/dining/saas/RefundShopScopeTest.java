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
@org.springframework.context.annotation.Import(RefundShopScopeTest.GateConfig.class)
class RefundShopScopeTest {
    static final long M=9979000,A=9979011,B=9979012,ROOT=9979020,STAFF=9979021,VIEW=9979022;
    static final long TA=9979031,TB=9979032,TARGET=9979033,EMPTY=9979034,DA=9979041,DB=9979042;
    static volatile CountDownLatch beforeActor,continueActor;
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.account.mapper.AdminUserMapper gatedActor(@org.springframework.beans.factory.annotation.Qualifier("adminUserMapper") com.dining.saas.module.account.mapper.AdminUserMapper actual){
            return (com.dining.saas.module.account.mapper.AdminUserMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),new Class<?>[]{com.dining.saas.module.account.mapper.AdminUserMapper.class},(proxy,method,args)->{
                if(method.getName().equals("selectOne") && Thread.currentThread().getName().equals("refund-before-actor")
                        && args!=null && args[0] instanceof com.baomidou.mybatisplus.core.conditions.Wrapper<?> w
                        && w.getSqlSegment().contains("FOR UPDATE") && beforeActor!=null){
                    assertTrue(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                    assertEquals(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED,org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
                    beforeActor.countDown();assertTrue(continueActor.await(5,TimeUnit.SECONDS));
                }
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
    @Autowired com.dining.saas.module.account.service.AdminShopScopeService scopeChanges;
    @Autowired com.dining.saas.module.account.service.AdminRoleService roleChanges;
    @Autowired com.dining.saas.module.pay.crypto.SecretCipher cipher;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    String sa,sb,targetSession,oa,ob;long orderA,orderB;
    @BeforeEach void seed(){
        clear();jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'REFUND_SCOPE','Refund scope',1)",M);
        FixtureEntitlements.active(jdbc,M);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,business_status,status) VALUES(?,?,'A',1,1),(?,?,'B',1,1)",A,M,B,M);
        for(long id:List.of(TA,TB,TARGET,EMPTY))jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,4,?,0)",id,M,id==TB?B:A,"T"+id,"refund_scope_"+id);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'A dish',1,100,1,0),(?,?,?,'B dish',1,300,1,0)",DA,M,A,DB,M,B);
        FixtureActors.admin(jdbc,M,ROOT);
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
    @AfterEach void cleanup(){if(continueActor!=null)continueActor.countDown();beforeActor=null;continueActor=null;clear();}
    void clear(){UserContext.clear();TenantContext.clear();FixtureEntitlements.cleanup(jdbc,M);for(String t:List.of("idempotent_commit","idempotent_record","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_payment","order_discount","order_item","refund_order_item","refund_order","payment_order","merchant_pay_config","order","dining_session","dining_table","dish","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user","shop"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    long key(){return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;}
    List<StaffOrderService.StaffLine> lines(long dish){return List.of(new StaffOrderService.StaffLine(dish,null,1));}
    CurrentUser actor(long id){TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(id==ROOT);u.setPermissions(permissions.loadPermissionCodes(id,M,id==ROOT));u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));UserContext.set(u);return u;}
    void denied(Runnable action){assertEquals(2003,assertThrows(BizException.class,action::run).getCode());}
    StaffOrderService.SettleRequest cash(String no,long amount){return new StaffOrderService.SettleRequest(no,List.of(new StaffOrderService.SettlePayment(5,amount)),null);}

    void setScope(String mode,List<Long> ids){
        actor(ROOT);long version=jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Long.class,STAFF);
        scopeChanges.update(STAFF,new com.dining.saas.module.account.service.AdminShopScopeService.Update(mode,ids,version,"test scope"),"127.0.0.1");actor(STAFF);
    }
    RefundService.RefundRequest request(String no){return new RefundService.RefundRequest(no,null,"scope test",50L);}
    void payBoth(){actor(ROOT);staff.settle(cash(oa,100));staff.settle(cash(ob,300));actor(STAFF);}
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={1,3})
    void crossShopRefundPreparePreviewAndKitchenParentAreRefused(int merchantStatus){
        payBoth();restrictOriginalMerchant(merchantStatus);denied(()->refunds.preparePlan(request(ob),"foreign"));denied(()->refunds.apply(request(ob),"foreign-apply"));
        denied(()->refunds.previewTable(new RefundService.TablePreviewRequest(TB,null,null)));
        long kitchen=jdbc.queryForObject("SELECT ki.id FROM kitchen_order_item ki JOIN kitchen_order ko ON ko.id=ki.kitchen_order_id WHERE ko.order_id=? LIMIT 1",Long.class,orderB);
        denied(()->refunds.prepareKitchenPlan(kitchen,1,"wrong shop","foreign-kitchen"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Long.class,M));
        var own=refunds.preparePlan(request(oa),"own");assertEquals(50,own.cashAmount());
        refunds.startPlan(own.refundNo(),1);assertEquals("COMPLETED",refunds.confirmPlan(own.refundNo(),1,50L,true).executionPhase());
        assertEquals(50,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,sa));
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={1,3})
    void allScopeStillNeedsFundsAction(int merchantStatus){payBoth();restrictOriginalMerchant(merchantStatus);actor(VIEW);denied(()->refunds.preparePlan(request(oa),"no-action"));denied(()->refunds.previewTable(new RefundService.TablePreviewRequest(TA,null,null)));denied(()->refunds.listPlans(null,1,20));}
    @Test void listTotalAndEveryExistingPlanActionFollowNarrowedScope(){
        payBoth();setScope("ALL",List.of());var pa=refunds.preparePlan(request(oa),"a");var pb=refunds.preparePlan(request(ob),"b");
        setScope("SET",List.of(A));var list=refunds.listPlans(null,1,1);assertEquals(1,list.getTotal());assertEquals(pa.refundNo(),list.getRecords().get(0).refundNo());
        denied(()->refunds.getPlan(pb.refundNo()));denied(()->refunds.startPlan(pb.refundNo(),1));denied(()->refunds.confirmPlan(pb.refundNo(),1,50L,true));denied(()->refunds.cancelPlan(pb.refundNo(),1,true));
        assertEquals("PREPARED",jdbc.queryForObject("SELECT execution_phase FROM refund_order WHERE refund_no=?",String.class,pb.refundNo()));
        refunds.cancelPlan(pa.refundNo(),1,false);assertEquals(1,refunds.listPlans("CANCELLED",1,20).getTotal());
        setScope("NONE",List.of());assertEquals(0,refunds.listPlans("CANCELLED",1,20).getTotal());denied(()->refunds.getPlan(pa.refundNo()));
    }
    @Test void listRejectsInvalidParentEvenForAllBeforeCount(){
        payBoth();setScope("ALL",List.of());refunds.preparePlan(request(oa),"a");var pb=refunds.preparePlan(request(ob),"b");
        for(String invalid:List.of("session_id=999999999","session_id=(SELECT id FROM dining_session WHERE session_no='"+sa+"')","shop_id=999999999")){
            jdbc.update("UPDATE `order` SET "+invalid+" WHERE id=?",orderB);
            assertEquals(1,refunds.listPlans(null,1,1).getTotal());denied(()->refunds.getPlan(pb.refundNo()));
            jdbc.update("UPDATE `order` SET shop_id=?,session_id=(SELECT id FROM dining_session WHERE session_no=?) WHERE id=?",B,sb,orderB);
        }
        assertEquals(2,refunds.listPlans(null,1,1).getTotal());
        actor(ROOT);denied(()->refunds.getPlan(pb.refundNo()));assertEquals(0,refunds.listPlans(null,1,20).getTotal());
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={1,3})
    void scopedRefundRoutesWorkThroughRealHttp(int merchantStatus){
        payBoth();restrictOriginalMerchant(merchantStatus);CurrentUser u=actor(STAFF);String token=jwt.generate(STAFF,TokenType.ADMIN,M,false,u.getPermissions(),false,0,u.getTokenVersion());HttpHeaders h=new HttpHeaders();h.setBearerAuth(token);h.set("Idempotency-Key","http-refund");
        JsonNode own=http.exchange("/admin/refund/prepare",HttpMethod.POST,new HttpEntity<>(request(oa),h),JsonNode.class).getBody();assertEquals(0,own.path("code").asInt(),own.toString());
        JsonNode list=http.exchange("/admin/refund/plans",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(0,list.path("code").asInt());assertEquals(1,list.path("data").path("total").asLong());
        String refundNo=own.path("data").path("refundNo").asText();
        var start=http.exchange("/admin/refund/"+refundNo+"/start",HttpMethod.POST,new HttpEntity<>(Map.of("planVersion",1),h),JsonNode.class).getBody();assertEquals(0,start.path("code").asInt(),start.toString());
        for(int repeat=0;repeat<2;repeat++){
            var done=http.exchange("/admin/refund/"+refundNo+"/confirm",HttpMethod.POST,new HttpEntity<>(Map.of("planVersion",1,"confirmedCashAmount",50,"cashRefundConfirmed",true),h),JsonNode.class).getBody();
            assertEquals(0,done.path("code").asInt(),done.toString());assertEquals("COMPLETED",done.path("data").path("executionPhase").asText());
        }
        assertEquals(50,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,sa));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Long.class,M));
        h.set("Idempotency-Key","http-other");JsonNode other=http.exchange("/admin/refund/prepare",HttpMethod.POST,new HttpEntity<>(request(ob),h),JsonNode.class).getBody();assertEquals(2003,other.path("code").asInt());
    }
    void restrictOriginalMerchant(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);
        assertEquals(3011,assertThrows(BizException.class,()->tables.open(new TableService.OpenRequest(EMPTY,2))).getCode());
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"prepare","start","confirm","cancel"})
    void revocationBeforeActualActorLockRefusesEveryEmployeeWrite(String action) throws Exception {
        payBoth();var p=refunds.preparePlan(request(oa),"first");if(action.equals("confirm"))refunds.startPlan(p.refundNo(),1);
        String phase=jdbc.queryForObject("SELECT execution_phase FROM refund_order WHERE refund_no=?",String.class,p.refundNo());
        beforeActor=new CountDownLatch(1);continueActor=new CountDownLatch(1);AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread employee=new Thread(()->{try{actor(STAFF);switch(action){case "prepare"->refunds.preparePlan(request(oa),"second");case "start"->refunds.startPlan(p.refundNo(),1);case "confirm"->refunds.confirmPlan(p.refundNo(),1,50L,true);case "cancel"->refunds.cancelPlan(p.refundNo(),1,false);}}catch(Throwable e){failure.set(e);}finally{UserContext.clear();TenantContext.clear();}},"refund-before-actor");
        try{employee.start();assertTrue(beforeActor.await(5,TimeUnit.SECONDS));setScope("NONE",List.of());continueActor.countDown();employee.join(5000);assertFalse(employee.isAlive());
            assertInstanceOf(BizException.class,failure.get());assertEquals(2001,((BizException)failure.get()).getCode());
            assertEquals(phase,jdbc.queryForObject("SELECT execution_phase FROM refund_order WHERE refund_no=?",String.class,p.refundNo()));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Long.class,M));
            assertEquals(100,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,sa));
        }finally{continueActor.countDown();employee.join(5000);}
    }
    @Test void freshLoginAfterFundsActionRevocationCannotContinuePlan(){
        payBoth();var p=refunds.preparePlan(request(oa),"funds");actor(ROOT);Long permission=jdbc.queryForObject("SELECT id FROM admin_permission WHERE perm_code='table:operate'",Long.class);
        roleChanges.bindPermissions(STAFF+1000,List.of(permission),"127.0.0.1");actor(STAFF);
        denied(()->refunds.startPlan(p.refundNo(),1));denied(()->refunds.listPlans(null,1,20));
        assertEquals("PREPARED",jdbc.queryForObject("SELECT execution_phase FROM refund_order WHERE refund_no=?",String.class,p.refundNo()));
    }
    JsonNode post(String route,Object body,String key){
        CurrentUser u=UserContext.get();HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(u.getUserId(),TokenType.ADMIN,M,u.isSuperAdmin(),u.getPermissions(),false,0,u.getTokenVersion()));h.set("Idempotency-Key",key);
        return http.exchange(route,HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"commit","placeholder","commit-only"})
    void idempotentResultsRespectNewScopeWithoutRepeatingBusiness(String receipt) {
        setScope("ALL",List.of());var create=new StaffOrderService.CreateRequest(sb,lines(DB),"replay");
        JsonNode created=post("/admin/order/create",create,"scope-replay-create");assertEquals(0,created.path("code").asInt(),created.toString());
        String no=created.path("data").path("orderNo").asText();var pay=cash(no,300);
        JsonNode paid=post("/admin/order/settle",pay,"scope-replay-settle");assertEquals(0,paid.path("code").asInt(),paid.toString());
        jdbc.update("UPDATE dining_table SET shop_id=? WHERE id=?",B,EMPTY);var open=new TableService.OpenRequest(EMPTY,2);
        JsonNode opened=post("/admin/table/open",open,"scope-replay-open");assertEquals(0,opened.path("code").asInt(),opened.toString());
        tables.close(new TableService.CloseRequest(EMPTY));
        if(receipt.equals("placeholder"))jdbc.update("DELETE FROM idempotent_commit WHERE merchant_id=?",M);
        if(receipt.equals("commit-only"))jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=?",M);
        setScope("SET",List.of(A));
        assertAll(()->assertEquals(2003,post("/admin/order/create",create,"scope-replay-create").path("code").asInt()),
                ()->assertEquals(2003,post("/admin/order/settle",pay,"scope-replay-settle").path("code").asInt()),
                ()->assertEquals(2003,post("/admin/table/open",open,"scope-replay-open").path("code").asInt()));
        setScope("ALL",List.of());
        assertEquals(created.path("data"),post("/admin/order/create",create,"scope-replay-create").path("data"));
        assertEquals(paid.path("data"),post("/admin/order/settle",pay,"scope-replay-settle").path("data"));
        assertEquals(opened.path("data"),post("/admin/table/open",open,"scope-replay-open").path("data"));
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Long.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE table_id=?",Long.class,EMPTY));
        assertEquals(300,jdbc.queryForObject("SELECT SUM(amount) FROM order_payment p JOIN `order` o ON o.id=p.order_id WHERE o.order_no=?",Long.class,no));
    }
    void makeWxFixture(){
        staff.settle(cash(oa,100));
        jdbc.update("UPDATE `order` SET cash_amount=0,wxpay_amount=100 WHERE id=?",orderA);jdbc.update("UPDATE order_payment SET pay_channel=1 WHERE order_id=?",orderA);
        jdbc.update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,pay_type,wx_transaction_id) VALUES(?,?,?,'scope-payment','1900000109','wx-scope',100,1,1,'scope-verified-payment')",M+90,M,oa);
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat','wx-scope','1900000109',?,?,'SCOPE-CERT','scope-notify-token',1)",M+91,M,cipher.encryptString("0123456789abcdef0123456789abcdef"),cipher.encryptString(RsaKeyForTest.PRIVATE_KEY_PEM));
    }
    @Test void slowExternalRefundReleasesActorAndAcceptedResultSurvivesRevocation() throws Exception {
        makeWxFixture();var p=refunds.preparePlan(request(oa),"slow-external");
        Object target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(refunds);
        var original=(com.dining.saas.module.pay.gateway.WxPayGateway)org.springframework.test.util.ReflectionTestUtils.getField(target,"wxPayGateway");
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);AtomicInteger calls=new AtomicInteger();
        var gateway=(com.dining.saas.module.pay.gateway.WxPayGateway)java.lang.reflect.Proxy.newProxyInstance(original.getClass().getClassLoader(),new Class<?>[]{com.dining.saas.module.pay.gateway.WxPayGateway.class},(proxy,method,args)->{
            if(method.getName().equals("refund")){assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());calls.incrementAndGet();entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));}
            try{return method.invoke(original,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
        });
        org.springframework.test.util.ReflectionTestUtils.setField(target,"wxPayGateway",gateway);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{Future<?> confirmation=pool.submit(()->{actor(STAFF);try{return refunds.confirmPlan(p.refundNo(),1,0L,false);}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));assertEquals("CONFIRMED",jdbc.queryForObject("SELECT execution_phase FROM refund_order WHERE refund_no=?",String.class,p.refundNo()));
            Future<?> revoke=pool.submit(()->{try{setScope("NONE",List.of());}finally{UserContext.clear();TenantContext.clear();}});revoke.get(2,TimeUnit.SECONDS);
            release.countDown();var failedRead=assertThrows(ExecutionException.class,()->confirmation.get(5,TimeUnit.SECONDS));assertInstanceOf(BizException.class,failedRead.getCause());assertEquals(2001,((BizException)failedRead.getCause()).getCode());
            assertEquals(1,calls.get());assertEquals(1,jdbc.queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,p.refundNo()));
            assertEquals(50,jdbc.queryForObject("SELECT refunded_amount FROM order_payment WHERE order_id=?",Long.class,orderA));
            UserContext.clear();TenantContext.setTenantId(M);refunds.completeRefund(p.refundNo());refunds.completeRefund(p.refundNo());
            assertEquals(50,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE session_no=?",Long.class,sa));assertEquals(1,calls.get());
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));org.springframework.test.util.ReflectionTestUtils.setField(target,"wxPayGateway",original);}
    }
}
