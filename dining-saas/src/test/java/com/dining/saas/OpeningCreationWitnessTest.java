package com.dining.saas;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.merchant.service.OpeningOnboardingTx;
import com.dining.saas.module.entitlement.service.EntitlementReader;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=true"})
abstract class OpeningNewTenantWitnessCases extends OpeningWriterW2Fixture {
    @Autowired OpeningOnboardingTx owner;@Autowired EntitlementReader entitlements;@Autowired PlatformTransactionManager manager;
    @Autowired com.dining.saas.module.merchant.service.OpeningStaffWriterTx staff;
    @Autowired com.dining.saas.module.merchant.service.OpeningServiceParticipant service;
    @Autowired com.dining.saas.module.platform.service.PlatformLogService log;
    IdGenerator original;
    void nextId(long id){original=(IdGenerator)ReflectionTestUtils.getField(owner,"ids");var used=new AtomicBoolean();ReflectionTestUtils.setField(owner,"ids",(IdGenerator)()->used.compareAndSet(false,true)?id:original.nextId());}
    @AfterEach void restoreIds(){if(original!=null)ReflectionTestUtils.setField(owner,"ids",original);}
    @Test void participantAuthorizationRevocationStopsBeforeSourceCapture(){
        var before=snapshot();var historyDone=new AtomicBoolean();var revoked=new AtomicBoolean();var captureAfterRevocation=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=q->{
            if(q.equals("SELECT COUNT(*) FROM shop_rehearsal_event WHERE merchant_id=?"))historyDone.set(true);
            if(historyDone.get()&&q.contains("FROM platform_user")&&revoked.compareAndSet(false,true))creationLaunch.revokeWrite();
            if(revoked.get()&&q.startsWith("SELECT revision,updated_at FROM opening_source_revision"))captureAfterRevocation.set(true);
        };
        var result=send("ONBOARD");OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertAll(()->assertTrue(historyDone.get()),()->assertTrue(revoked.get()),()->assertFalse(captureAfterRevocation.get(),"source capture ran after participant authorization revoked the creation lease"),
                ()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()),
                ()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE "))));
    }
    @ParameterizedTest @ValueSource(strings={"history","guard","audit","source-tail"})
    void sameCreationLeaseMustRemainLiveThroughTheOwnerTail(String point){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=q->{
            boolean at=switch(point){
                case "history"->q.equals("SELECT COUNT(*) FROM shop_rehearsal_event WHERE merchant_id=?");
                case "guard"->q.startsWith("INSERT INTO merchant_entitlement_guard");
                case "audit"->q.startsWith("INSERT INTO platform_operation_log");
                default->q.startsWith("INSERT INTO opening_source_revision");
            };
            if(at&&hit.compareAndSet(false,true)){captureNewTenant();creationLaunch.revokeWrite();}
        };
        var result=send("ONBOARD");OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertAll(()->assertTrue(hit.get(),point),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
        if(point.equals("source-tail")){
            boolean tail=false;for(String q:OpeningWriterW1aTest.SQL){if(q.startsWith("INSERT INTO opening_source_revision"))tail=true;if(tail)assertTrue(q.contains("opening_source_revision"),q);}
        }
    }
    @Test void tenantSourceAppearingBetweenHistoryAndCaptureCannotBeAdopted(){
        long id=M+800;nextId(id);attemptedTenants.add(id);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.equals("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?")&&hit.compareAndSet(false,true))jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',3,NOW(3))",id,id);};
        var result=send("ONBOARD");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"missing","value"})
    void creationAuditCannotDisappearOrChangeAfterActualInsert(String field){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true)){
            captureNewTenant();long id=com.dining.saas.tenant.TenantContext.getTenantId();
            if(field.equals("missing"))jdbc.update("DELETE FROM platform_operation_log WHERE merchant_id=?",id);else jdbc.update("UPDATE platform_operation_log SET after_json='{}' WHERE merchant_id=?",id);
        }};
        var result=send("ONBOARD");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void swallowedInitialGuardSqlFailureCannotBeReplacedByMatchingPostState(boolean preinsert){
        var principal=new com.dining.saas.security.CurrentUser();principal.setUserId(P);principal.setTokenType(com.dining.saas.security.TokenType.PLATFORM);principal.setSuperAdmin(true);principal.setTokenVersion(0);com.dining.saas.security.UserContext.set(principal);
        var before=snapshot();var caught=new AtomicBoolean();java.util.function.Supplier<com.dining.saas.module.merchant.entity.Merchant> work=()->{
            var m=new com.dining.saas.module.merchant.entity.Merchant();m.setMerchantNo("TEST_GUARD_WITNESS");m.setName(NAME);m.setStatus(2);assertTrue(owner.insertNewMerchant(m));attemptedTenants.add(m.getId());
            staff.planEmptyGuard();service.planEmptyGuard();
            if(preinsert)jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id) VALUES(?,0,NULL)",m.getId());
            try{entitlements.initializeForNewMerchant(m.getId());}catch(RuntimeException e){caught.set(true);}
            var a=new com.dining.saas.module.account.entity.AdminUser();a.setId(m.getId()+1);a.setMerchantId(m.getId());a.setUsername("owner");a.setPasswordHash("local-test-only");a.setRealName("管理员");a.setIsSuper(1);a.setStatus(1);a.setScopeMode("ALL");a.setAuthorizationVersion(0L);
            staff.planInitialAdmin(a);service.planInitialAdmin(a);
            jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode,authorization_version,token_version) VALUES(?,?,'owner','local-test-only','管理员',1,1,'ALL',0,0)",a.getId(),m.getId());
            log.record(P,"onboard","create","merchant",m.getId(),m.getId(),false,null,"{\"merchantNo\":\"TEST_GUARD_WITNESS\"}","local",null);return m;
        };
        if(preinsert){assertThrows(RuntimeException.class,()->staff.platformCreate("local",work));assertTrue(caught.get());assertEquals(before,snapshot());attemptedTenants.forEach(this::assertTenantAbsent);}
        else{assertNotNull(staff.platformCreate("local",work));assertFalse(caught.get());}
    }
    @ParameterizedTest @ValueSource(strings={"source","audit","idempotent","guard","account","receipt"})
    void newTenantCannotReuseAnIdWithOrphanHistoryBeforeAnyBusinessWrite(String kind){
        long id=M+800;attemptedTenants.add(id);nextId(id);
        switch(kind){
            case "source"->jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',3,NOW(3))",id,id);
            case "audit"->jdbc.update("INSERT INTO platform_operation_log(id,user_id,module,action,target_type,target_id,merchant_id) VALUES(?,?,'onboard','create','merchant',?,?)",id+1,P,id,id);
            case "idempotent"->jdbc.update("INSERT INTO idempotent_commit(id,idempotent_key,merchant_id,biz_type,result_json,expire_at) VALUES(?,?,?,'old:create','{}','2020-01-01')",id+1,"old-tenant-"+id,id);
            case "guard"->jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version) VALUES(?,0)",id);
            case "account"->jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'old-account','unused',0,0,'NONE')",id+1,id);
            default->jdbc.update("INSERT INTO resource_request(id,merchant_id,actor_id,actor_type,operation,request_id,contract_version,payload_hash,resource_id,status,result_json,result_hash,created_at,completed_at) VALUES(?,?,?,'ADMIN','CREATE','old',2,?,?, 'SUCCEEDED','{}',?,NOW(3),NOW(3))",id+1,id,id+2,"a".repeat(64),id+3,"b".repeat(64));
        }
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=send("ONBOARD");OpeningWriterW1aTest.tracing=false;
        assertAll(()->assertNotEquals(0,result.path("code").asInt()),()->assertEquals(before,snapshot()),
                ()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE "))));
    }
    @ParameterizedTest @ValueSource(longs={0,-1,M})
    void generatedInvalidOrExistingIdRejectsBeforeInsert(long id){nextId(id);var before=snapshot();assertNotEquals(0,send("ONBOARD").path("code").asInt());assertEquals(before,snapshot());}
    @Test void guardHelperCannotRepairAnExistingTenantInAnUnrelatedTransaction(){
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);var before=snapshot();
        assertThrows(RuntimeException.class,()->new TransactionTemplate(manager).execute(t->{entitlements.initializeForNewMerchant(M);return null;}));assertEquals(before,snapshot());
    }
}

class OpeningNewTenantWitnessTest extends OpeningNewTenantWitnessCases {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=false","dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=true"})
class OpeningNewTenantStaffOnlyWitnessTest extends OpeningNewTenantWitnessCases {}

class OpeningNewShopWitnessTest extends OpeningWriterW1aFixture {
    IdGenerator original;
    void nextId(long id){original=(IdGenerator)ReflectionTestUtils.getField(shops,"ids");var used=new AtomicBoolean();ReflectionTestUtils.setField(shops,"ids",(IdGenerator)()->used.compareAndSet(false,true)?id:original.nextId());}
    @AfterEach void restoreIds(){if(original!=null)ReflectionTestUtils.setField(shops,"ids",original);}
    @Test void swallowedCreationAuditParseFailureCannotBeRepairedByTheLaterValidAudit(){
        var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO resource_request")&&hit.compareAndSet(false,true)){
            long shop=jdbc.queryForObject("SELECT id FROM shop WHERE merchant_id=? AND name='W1a新店'",Long.class,M);
            try{ReflectionTestUtils.invokeMethod(writer,"planNewShopAudit",M,shop,M+900,A,"CREATE","{",NOW.get());}
            catch(com.dining.saas.common.BizException ex){assertEquals(3013,ex.getCode());caught.set(true);}
        }};
        var result=send("CREATE",body("CREATE","swallowed-audit"));afterSql=null;
        assertAll(()->assertTrue(hit.get()),()->assertTrue(caught.get()),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
    }
    @ParameterizedTest @ValueSource(strings={"history","guard","audit","source-tail"})
    void sameCreationLeaseMustRemainLiveThroughTheOwnerTail(String point){
        var before=snapshot();var hit=new AtomicBoolean();SQL.clear();tracing=true;
        afterSql=q->{
            boolean at=switch(point){
                case "history"->q.equals("SELECT COUNT(*) FROM shop_rehearsal_event WHERE merchant_id=? AND shop_id=?");
                case "guard"->q.startsWith("UPDATE merchant_entitlement_guard");
                case "audit"->q.startsWith("INSERT INTO admin_operation_log");
                default->q.startsWith("INSERT INTO opening_source_revision");
            };
            if(at&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();
        };
        var result=send("CREATE",body("CREATE","revoked-"+point));afterSql=null;tracing=false;
        assertAll(()->assertTrue(hit.get(),point),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
        if(point.equals("source-tail")){
            boolean tail=false;for(String q:SQL){if(q.startsWith("INSERT INTO opening_source_revision"))tail=true;if(tail)assertTrue(q.contains("opening_source_revision"),q);}
        }
    }
    @Test void shopSourceAppearingBetweenHistoryAndCaptureCannotBeAdopted(){
        long id=M+800;nextId(id);var before=snapshot();var hit=new AtomicBoolean();
        afterSql=q->{if(q.startsWith("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP'")&&hit.compareAndSet(false,true))jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'CALENDAR',3,NOW(3))",M,id);};
        var result=send("CREATE",body("CREATE","source-appeared"));afterSql=null;assertTrue(hit.get());assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"name","hours","receipt","audit-missing","audit-value"})
    void newShopCreationFactsCannotDriftAfterTheActualAudit(String field){
        var before=snapshot();var hit=new AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            long shop=jdbc.queryForObject("SELECT id FROM shop WHERE merchant_id=? AND name='W1a新店'",Long.class,M);
            switch(field){
                case "name"->jdbc.update("UPDATE shop SET name='unexpected' WHERE id=?",shop);
                case "hours"->jdbc.update("UPDATE business_hour SET close_time='23:00' WHERE merchant_id=? AND shop_id=?",M,shop);
                case "audit-missing"->jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id=? AND target_id=?",M,shop);
                case "audit-value"->jdbc.update("UPDATE admin_operation_log SET after_json='{}' WHERE merchant_id=? AND target_id=?",M,shop);
                default->jdbc.update("UPDATE resource_request SET result_hash=? WHERE merchant_id=? AND resource_id=?","0".repeat(64),M,shop);
            }
        }};
        var result=send("CREATE",body("CREATE","new-facts"));afterSql=null;assertTrue(hit.get());
        assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
    }
    @ParameterizedTest @ValueSource(strings={"source","audit","idempotent","calendar","receipt"})
    void newShopCannotReuseAnIdWithOrphanHistoryBeforeGuardWrite(String kind){
        long id=M+800;nextId(id);
        switch(kind){
            case "source"->jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'CALENDAR',3,NOW(3))",M,id);
            case "audit"->jdbc.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id) VALUES(?,?,?,'SHOP_RESOURCE','CREATE','SHOP',?)",id+1,M,A,id);
            case "idempotent"->jdbc.update("INSERT INTO idempotent_commit(id,idempotent_key,merchant_id,biz_type,result_json,expire_at) VALUES(?,?,?,'shop:create',?,'2020-01-01')",id+1,"shop:create:"+M+":old",M,"{\"code\":0,\"data\":\""+id+"\"}");
            case "calendar"->jdbc.update("INSERT INTO business_hour(id,merchant_id,shop_id,day_type,open_time,close_time,status) VALUES(?,?,?,8,'09:00','18:00',1)",id+1,M,id);
            default->jdbc.update("INSERT INTO resource_request(id,merchant_id,actor_id,actor_type,operation,request_id,contract_version,payload_hash,resource_id,status,result_json,result_hash,created_at,completed_at) VALUES(?,?,?,'ADMIN','CREATE','old',2,?,?,'SUCCEEDED','{}',?,NOW(3),NOW(3))",id+1,M,A+1,"a".repeat(64),id,"b".repeat(64));
        }
        var before=snapshot();SQL.clear();tracing=true;var result=send("CREATE",body("CREATE","witness"));tracing=false;
        assertAll(()->assertNotEquals(0,result.path("code").asInt()),()->assertEquals(before,snapshot()),()->assertTrue(SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE "))));
    }
    @ParameterizedTest @ValueSource(longs={0,-1,S})
    void newShopInvalidOrExistingIdRejectsBeforeGuardWrite(long id){
        nextId(id);var before=snapshot();SQL.clear();tracing=true;var result=send("CREATE",body("CREATE","bad-id"));tracing=false;
        assertNotEquals(0,result.path("code").asInt());assertEquals(before,snapshot());assertTrue(SQL.stream().noneMatch(q->q.startsWith("UPDATE merchant_entitlement_guard")));
    }
}
