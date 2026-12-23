package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningProfileInput;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningProfileOwnerBoundaryTest extends OpeningWriterW3Fixture {
    @Autowired OpeningProfileService profiles;
    @Autowired OpeningSourceTx source;
    @Autowired OpeningCoverageEntryGate deploymentGate;
    OpeningProfileSyntheticLaunch syntheticLaunch;
    /** The parent fixture already installed its MENU session; this class needs the PROFILE-only session instead. */
    @org.junit.jupiter.api.BeforeEach void attachSyntheticDeployment(){closeLaunch();syntheticLaunch=OpeningProfileSyntheticLaunch.attach(deploymentGate,jdbc);}
    @org.junit.jupiter.api.AfterEach void detachSyntheticDeployment(){if(syntheticLaunch!=null)syntheticLaunch.close();}
    OpeningProfileInput intent(String key,long v){return new OpeningProfileInput(key,"边界保存",v,null,"KDS");}
    void save(){profiles.save(S,intent("boundary",0));}
    void failWith(int code,Runnable command){var before=snapshot();Throwable ex=null;try{command.run();}catch(Throwable e){ex=e;}OpeningWriterW1aTest.afterSql=null;var actual=ex;
        assertAll(()->{assertInstanceOf(BizException.class,actual);assertEquals(code,((BizException)actual).getCode());},()->assertEquals(before,snapshot()));}
    @ParameterizedTest @ValueSource(strings={"appid","member","skip","instance","token","tenant","authorization-version"})
    void tailChecksAllIdentityFields(String kind){
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            var u=UserContext.get();switch(kind){case "appid"->u.setAppid("changed");case "member"->u.setMemberId(7L);case "skip"->TenantContext.setSkip(true);case "instance"->UserContext.set(new CurrentUser());case "token"->u.setTokenVersion(1);case "tenant"->TenantContext.setTenantId(OTHER);case "authorization-version"->{var scope=u.getShopScope();u.setShopScope(new ShopScope(scope.mode(),scope.shopIds(),scope.authorizationVersion()+1));}}
        }};
        failWith(2001,this::save);assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"Clock","Identity"})
    void actualBeforeCommitStillRejectsChangesAfterSourceReturns(String kind){
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public int getOrder(){return -100;}
            @Override public void beforeCommit(boolean readOnly){if(kind.equals("Clock"))OpeningWriterW1aTest.NOW.decrementAndGet();else UserContext.get().setImpersonate(true);}
        });};
        failWith(kind.equals("Clock")?3013:2001,this::save);assertTrue(hit.get());
    }
    @Test void allPersistedTimesUseThePlannedCommandTimeEvenWhenClockAdvances(){
        long now=OpeningWriterW1aTest.NOW.get();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO shop_opening_profile")&&hit.compareAndSet(false,true))OpeningWriterW1aTest.NOW.addAndGet(1234);};
        var receipt=profiles.save(S,intent("times",0));OpeningWriterW1aTest.afterSql=null;assertEquals(now,receipt.path("completedAt").asLong());
        for(String query:List.of("SELECT created_at FROM shop_opening_profile WHERE merchant_id=?","SELECT updated_at FROM shop_opening_profile WHERE merchant_id=?","SELECT completed_at FROM opening_request WHERE merchant_id=?","SELECT created_at FROM admin_operation_log WHERE merchant_id=?","SELECT updated_at FROM admin_operation_log WHERE merchant_id=?","SELECT updated_at FROM opening_source_revision WHERE merchant_id=?"))
            for(var date:jdbc.query(query,(r,n)->r.getObject(1,LocalDateTime.class),M))assertEquals(now,date.atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli(),query);
    }
    @ParameterizedTest @ValueSource(strings={"extra-key","fence"})
    void anotherPlanCannotSmuggleChangesIntoThePrivateSourceTail(String kind){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            var plan=source.plan(M);if(kind.equals("extra-key"))plan.advance(OpeningSourceTx.Key.shop(M,S,"MENU"));else plan.fence(source.read(M,S,List.of("SHOP.OWNER"),true));
        }};
        assertThrows(IllegalStateException.class,this::save);OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());save();
    }
    @ParameterizedTest @ValueSource(ints={3,4})
    void ownerMarkerSurvivesSuspensionAndCaughtNestedEntry(int propagation){
        var before=snapshot();var hit=new AtomicBoolean();var rejected=new AtomicReference<RuntimeException>();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))W2OwnershipProbe.nested(manager,propagation,()->profiles.save(S,null),rejected);};
        assertThrows(IllegalStateException.class,this::save);OpeningWriterW1aTest.afterSql=null;W2OwnershipProbe.rejected(hit,rejected);assertEquals(before,snapshot());save();
    }
    @Test void replayDoesNotReadCurrentProfileSourcesOrCandidateOwnerScope(){
        save();OpeningWriterW1aTest.tracing=true;OpeningWriterW1aTest.SQL.clear();assertTrue(profiles.save(S,intent("boundary",0)).path("replayed").asBoolean());OpeningWriterW1aTest.tracing=false;
        for(String sql:OpeningWriterW1aTest.SQL)assertFalse(sql.contains("shop_opening_profile")||sql.contains("opening_source_revision")||sql.startsWith("INSERT")||sql.startsWith("UPDATE")||sql.contains("admin_operation_log"),sql);
    }
    @ParameterizedTest @ValueSource(longs={0,253402271999999L})
    void legalClockEndpointsAndEqualSamplesAreAccepted(long time){OpeningWriterW1aTest.NOW.set(time);save();assertEquals(2,sources().size());}
    @ParameterizedTest @ValueSource(strings={"identity","clock"})
    void realMerchantLockWaitCannotHideAnEntryChange(String fault)throws Exception{
        var before=snapshot();var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var principal=new AtomicReference<CurrentUser>();var pool=Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",M);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));
            var writing=pool.submit(()->{var u=new CurrentUser();u.setUserId(A);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);TenantContext.setTenantId(M);principal.set(u);try{save();return 0;}catch(BizException e){return e.getCode();}finally{UserContext.clear();TenantContext.clear();}});
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(writing.isDone());if(fault.equals("identity"))principal.get().setImpersonate(true);else OpeningWriterW1aTest.NOW.decrementAndGet();release.countDown();lock.get(5,TimeUnit.SECONDS);
            assertEquals(fault.equals("identity")?2001:3013,writing.get(5,TimeUnit.SECONDS));assertEquals(before,snapshot());
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
}
