package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningCheckInput;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningCheckOwnerBoundaryTest extends OpeningWriterW3Fixture {
    @Autowired OpeningCheckService checks;
    @Autowired OpeningSourceTx source;
    /** CHECK/MATERIAL are gated entries: the single session carries them next to the MENU commands of the parent fixture. */
    OpeningCheckSyntheticLaunch checkLaunch;
    @BeforeEach void attachCheckDeployment(){closeLaunch();checkLaunch=OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,OpeningMenuSyntheticLaunch.ENTRY_SCOPE,OpeningCheckSyntheticLaunch.PROFILE_HISTORY);}
    @AfterEach void detachCheckDeployment(){if(checkLaunch!=null){checkLaunch.close();checkLaunch=null;}}
    OpeningCheckInput input(String operation,String key){return input(operation,key,"APP_SUBJECT");}
    OpeningCheckInput input(String operation,String key,String code){boolean check=operation.equals("CHECK_RUN");return new OpeningCheckInput(operation,key,"验证检查边界",check?0L:null,check?null:code,check?null:"TEST-COV01-BOUNDARY",null,source.read(M,S,check?OpeningCheckInput.ALL:OpeningCheckInput.domains(code),true));}
    @AfterEach void clearContracts(){FixtureEntitlements.cleanup(jdbc,M);}
    void rejected(int code,Runnable command){var before=snapshot();Throwable e=null;try{command.run();}catch(Throwable ex){e=ex;}OpeningWriterW1aTest.afterSql=null;var actual=e;
        assertAll(()->{assertInstanceOf(BizException.class,actual);assertEquals(code,((BizException)actual).getCode());},()->assertEquals(before,snapshot()));}
    long prepareBoundary(String kind){
        long now=OpeningWriterW1aTest.NOW.get(),boundary=now+1000;
        if(kind.startsWith("service")||kind.startsWith("grant")){
            FixtureEntitlements.active(jdbc,M,kind.equals("service-start")?boundary:now-10000,kind.equals("service-end")?boundary:kind.equals("service-grace")?now-1:boundary+100000,kind.equals("service-grace")?boundary:boundary+200000);
            if(kind.startsWith("grant"))jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason,created_by) VALUES(?,?,?,'GIFT','cov01-boundary','stored_card','TENANT','[]','{\"enabled\":true}',?,?,'ACTIVE',1,'合成边界',?)",M+80,M,M,FixtureEntitlements.date(kind.equals("grant-start")?boundary:now-1),FixtureEntitlements.date(kind.equals("grant-end")?boundary:boundary+100000),A);
        }else jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status,verified_at,cert_expire_at,version,active_version,validation_source) VALUES(?,?,'SYN_APP','SYN_MCH','SYN_KEY','SYN_PEM','SYN_CERT',?,1,?,?,1,1,'STUB')",M+81,M,"SYN_NOTIFY_"+M,FixtureEntitlements.date(kind.equals("payment-verified")?boundary:now-1),FixtureEntitlements.date(kind.equals("payment-expiry")?boundary:boundary+100000));
        return boundary;
    }
    @ParameterizedTest @CsvSource({"service-start,tail","service-end,tail","service-grace,tail","grant-start,tail","grant-end,tail","payment-expiry,tail","payment-verified,tail",
            "service-start,commit","service-end,commit","service-grace,commit","grant-start,commit","grant-end,commit","payment-expiry,commit","payment-verified,commit"})
    void crossingKnownNaturalBoundaryRollsBackCheck(String kind,String point){
        long boundary=prepareBoundary(kind);var intent=input("CHECK_RUN","boundary");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.contains("opening_source_revision")&&sql.contains("FOR ")&&hit.compareAndSet(false,true)){
            if(point.equals("tail"))OpeningWriterW1aTest.NOW.set(boundary);
            else TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){public int getOrder(){return -100;}public void beforeCommit(boolean ro){OpeningWriterW1aTest.NOW.set(boundary);}});
        }};
        rejected(3014,()->checks.save(S,intent));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"service-start","service-end","service-grace","grant-start","grant-end","payment-expiry","payment-verified"})
    void materialCanCrossSameNaturalBoundary(String kind){
        long boundary=prepareBoundary(kind);var intent=input("MATERIAL_ADD","material-boundary");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.contains("opening_source_revision")&&sql.contains("FOR ")&&hit.compareAndSet(false,true))OpeningWriterW1aTest.NOW.set(boundary);};
        var result=checks.save(S,intent);assertTrue(hit.get());assertEquals("PENDING",result.path("result").path("status").asText());
    }
    @ParameterizedTest @ValueSource(strings={"service-start","service-end","service-grace","grant-start","grant-end","payment-expiry","payment-verified"})
    void checkStartingAtBoundaryUsesNewFactsAndCanSave(String kind){
        long boundary=prepareBoundary(kind);OpeningWriterW1aTest.NOW.set(boundary);var result=checks.save(S,input("CHECK_RUN","at-boundary"));assertEquals(boundary,result.path("completedAt").asLong());assertEquals(15,result.path("result").path("items").size());
    }
    @ParameterizedTest @CsvSource({"CHECK_RUN,empty","CHECK_RUN,same","CHECK_RUN,extra","MATERIAL_ADD,empty","MATERIAL_ADD,same","MATERIAL_ADD,extra"})
    void exactTailRejectsEvenEmptyInheritedPlans(String operation,String kind){
        var intent=input(operation,"plan");var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            var plan=source.plan(M);if(kind.equals("same"))plan.fence(intent.expectedSourceVersions());else if(kind.equals("extra"))plan.advance(OpeningSourceTx.Key.shop(M,T,"OWNER"));
        }};
        assertThrows(IllegalStateException.class,()->checks.save(S,intent));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());assertFalse(checks.save(S,intent).path("replayed").asBoolean());
    }
    @ParameterizedTest @CsvSource({"CHECK_RUN,3","CHECK_RUN,4","MATERIAL_ADD,3","MATERIAL_ADD,4"})
    void ownerSurvivesSuspensionAndCaughtNestedEntry(String operation,int propagation){
        var intent=input(operation,"nested-owner");var before=snapshot();var hit=new AtomicBoolean();var error=new AtomicReference<RuntimeException>();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))W2OwnershipProbe.nested(manager,propagation,()->checks.save(S,null),error);};
        assertThrows(IllegalStateException.class,()->checks.save(S,intent));OpeningWriterW1aTest.afterSql=null;W2OwnershipProbe.rejected(hit,error);assertEquals(before,snapshot());checks.save(S,intent);
    }
    @ParameterizedTest @CsvSource({"CHECK_RUN,throws","CHECK_RUN,negative","CHECK_RUN,max","MATERIAL_ADD,throws","MATERIAL_ADD,negative","MATERIAL_ADD,max"})
    void invalidEntryClockRejectsNewIntentButNotOriginalSuccess(String operation,String kind){
        var original=input(operation,"old");var saved=checks.save(S,original);var next=input(operation,"new");
        switch(kind){case "throws"->OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("entry clock failed");case "negative"->OpeningWriterW1aTest.NOW.set(-1);case "max"->OpeningWriterW1aTest.NOW.set(253402300800000L);}
        rejected(3013,()->checks.save(S,next));var before=snapshot();assertEquals(saved.path("result"),checks.save(S,original).path("result"));assertEquals(before,snapshot());
    }
    @ParameterizedTest @CsvSource({"CHECK_RUN,identity","CHECK_RUN,clock","CHECK_RUN,none","MATERIAL_ADD,identity","MATERIAL_ADD,clock","MATERIAL_ADD,none"})
    void realMerchantWaitCannotNormalizeChangedPrincipalOrClock(String operation,String fault)throws Exception{
        var intent=input(operation,"lock-wait");var before=snapshot();var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var principal=new AtomicReference<CurrentUser>();var pool=Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",M);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            var writing=pool.submit(()->{var u=new CurrentUser();u.setUserId(A);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);TenantContext.setTenantId(M);principal.set(u);try{checks.save(S,intent);return 0;}catch(BizException ex){return ex.getCode();}finally{UserContext.clear();TenantContext.clear();}});
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(writing.isDone());if(fault.equals("identity"))principal.get().setImpersonate(true);else if(fault.equals("clock"))OpeningWriterW1aTest.NOW.decrementAndGet();release.countDown();lock.get(5,TimeUnit.SECONDS);assertEquals(fault.equals("identity")?2001:fault.equals("clock")?3013:0,writing.get(5,TimeUnit.SECONDS));if(fault.equals("none"))assertNotEquals(before,snapshot());else assertEquals(before,snapshot());
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(strings={"APP_SUBJECT","APP_CATEGORY_TRADE","APP_PRIVACY_LOGIN","APP_AUTH_RELEASE","PAYMENT_REAL","SCAN_REAL","FULFILLMENT_REAL"})
    void allMaterialDependencySetsAdvanceOnlyMaterial(String code){
        var one=checks.save(S,input("MATERIAL_ADD","one",code));var two=checks.save(S,input("MATERIAL_ADD","two",code));assertEquals(Map.of("SHOP:"+S+":MATERIAL",2L),sources());
        assertEquals("1",one.path("resourceVersion").asText());assertEquals("1",two.path("resourceVersion").asText());assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_material WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @CsvSource({"2,advance","2,missing","2,unchanged","4,advance","4,missing","4,unchanged"})
    void observedConfigurationDriftUsesSourceReadAfterThatObservation(int capture,String mutation){
        jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,'MENU',1,?)",M,S,FixtureEntitlements.date(OpeningWriterW1aTest.NOW.get()));
        var intent=input("CHECK_RUN","raw-cas");var observations=new AtomicInteger();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT id,merchant_id,shop_id FROM dish_category WHERE id IN")&&observations.incrementAndGet()==capture){
            hit.set(true);jdbc.update("UPDATE sku SET price_delta=price_delta+1 WHERE id=?",SKU);
            if(mutation.equals("advance"))jdbc.update("UPDATE opening_source_revision SET revision=2 WHERE merchant_id=? AND domain='MENU'",M);
            else if(mutation.equals("missing"))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",M);
        }};
        rejected(mutation.equals("advance")?3014:3013,()->checks.save(S,intent));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"table01","table12","table20","stock","login"})
    void ordinaryOccupancyStockAndNonActorLoginDoNotInvalidateConfiguration(String kind){
        int initial=kind.equals("table12")?1:kind.equals("table20")?2:0;
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,'T1',?,?)",M+83,M,S,"COV-OPS-"+M,initial);
        jdbc.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty) VALUES(?,?,?,'2026-11-09',10)",M+84,M,SKU);
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,status,is_super,scope_mode) VALUES(?,?,'cov-other-login','old',1,0,'NONE')",M+85,M);
        var intent=input("CHECK_RUN","operations");var hit=new AtomicBoolean();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            if(kind.startsWith("table"))jdbc.update("UPDATE dining_table SET status=?,session_id=?,updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND) WHERE id=?",(initial+1)%3,M+86,M+83);
            else if(kind.equals("stock"))jdbc.update("UPDATE sku_stock SET sold_qty=1,version=1 WHERE id=?",M+84);
            else jdbc.update("UPDATE admin_user SET token_version=token_version+1,password_hash='rotated',last_login_at=NOW(3) WHERE id=?",M+85);
        }};
        assertFalse(checks.save(S,intent).path("replayed").asBoolean());OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());
        var after=snapshot();var changed=new TreeSet<String>();before.forEach((name,value)->{if(!value.equals(after.get(name)))changed.add(name);});
        assertEquals(Set.of("shop_opening_check_run","opening_request","admin_operation_log",kind.startsWith("table")?"dining_table":kind.equals("stock")?"sku_stock":"admin_user"),changed);
        assertEquals(Map.of(),sources());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(sql->sql.contains("sku_stock")));
    }
    @Test void ownerEligibilityMustNotReplacePreviouslyObservedScope(){
        long owner=M+85;
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,status,is_super,scope_mode) VALUES(?,?,'cov-owner','synthetic',1,0,'SET')",owner,M);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+86,M,owner,S);
        jdbc.update("INSERT INTO shop_opening_profile(id,merchant_id,shop_id,version,opening_owner_id,fulfillment_mode,updated_by,created_at,updated_at) VALUES(?,?,?,1,?,'KDS',?,NOW(3),NOW(3))",M+87,M,S,owner,A);
        var intent=new OpeningCheckInput("CHECK_RUN","owner-raw","验证负责人已观察范围",1L,null,null,null,source.read(M,S,OpeningCheckInput.ALL,true));var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.contains("FROM admin_user u WHERE u.merchant_id=? AND u.status=1 AND")&&sql.endsWith("AND u.id=?")&&hit.compareAndSet(false,true))jdbc.update("UPDATE admin_user_shop SET shop_id=? WHERE id=?",T,M+86);};
        rejected(3013,()->checks.save(S,intent));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void originalKeyDoesNotReadCurrentProfileOrConfigurationEvenAfterChanges(String operation){
        var intent=input(operation,"unchanged-old-key");var first=checks.save(S,intent);
        jdbc.update("INSERT INTO shop_opening_profile(id,merchant_id,shop_id,version,opening_owner_id,fulfillment_mode,updated_by,created_at,updated_at) VALUES(?,?,?,1,?,'PRINT',?,NOW(3),NOW(3))",M+87,M,S,M+999,A);
        jdbc.update("UPDATE sku SET price_delta=price_delta+7 WHERE id=?",SKU);var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("current clock unavailable");var replay=checks.save(S,intent);OpeningWriterW1aTest.tracing=false;
        assertTrue(replay.path("replayed").asBoolean());assertEquals(first.path("result"),replay.path("result"));assertEquals(before,snapshot());
        for(String sql:OpeningWriterW1aTest.SQL)assertFalse(sql.contains("shop_opening_profile")||sql.contains("opening_source_revision")||sql.contains(" FROM sku ")||sql.contains("merchant_subscription_revision"),sql);
    }
    @Test void actualSourceRowWaitCrossingNaturalBoundaryRollsBackCheck()throws Exception{
        long boundary=prepareBoundary("service-end");jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,'MENU',1,?)",M,S,FixtureEntitlements.date(OpeningWriterW1aTest.NOW.get()));
        var intent=input("CHECK_RUN","real-source-wait");var before=snapshot();var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='MENU' FOR UPDATE",M,S);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            var writing=pool.submit(()->{var u=new CurrentUser();u.setUserId(A);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);TenantContext.setTenantId(M);try{checks.save(S,intent);return 0;}catch(BizException ex){return ex.getCode();}finally{UserContext.clear();TenantContext.clear();}});
            FixtureLockWait.await(jdbc,"opening_source_revision",blocker.get());assertFalse(writing.isDone());OpeningWriterW1aTest.NOW.set(boundary);release.countDown();lock.get(5,TimeUnit.SECONDS);assertEquals(3014,writing.get(5,TimeUnit.SECONDS));assertEquals(before,snapshot());
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }

}
