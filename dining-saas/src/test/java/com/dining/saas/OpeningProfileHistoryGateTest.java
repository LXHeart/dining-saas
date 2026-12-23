package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningProfileInput;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.UserContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Real business/database execution with explicitly synthetic bootstrap, never actual issuance evidence. */
@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningProfileHistoryGateTest extends OpeningWriterW3Fixture {
    @Autowired OpeningProfileService profiles;
    @Autowired OpeningCoverageEntryGate gate;
    OpeningProfileSyntheticLaunch launch;
    /** The parent fixture already installed its MENU session; this class needs the PROFILE-only session instead. */
    @BeforeEach void attach(){closeLaunch();launch=OpeningProfileSyntheticLaunch.attach(gate,jdbc);}
    @AfterEach void detach(){if(launch!=null)launch.close();}
    OpeningProfileInput intent(){return new OpeningProfileInput("history-gate","资料",0,null,"KDS");}
    void code(int expected,Runnable work){var e=assertThrows(BizException.class,work::run);assertEquals(expected,e.getCode());}
    @Test void revokedWriteStillRecoversExistingKeyWithoutLocksSourcesOrWrites(){
        var first=profiles.save(S,intent());var before=snapshot();launch.revokeWrite();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{
            var replay=profiles.save(S,intent());assertTrue(replay.path("replayed").asBoolean());assertEquals(first.path("completedAt"),replay.path("completedAt"));
            assertEquals("SUCCEEDED",profiles.request(S,"PROFILE_SAVE",intent().requestId()).state());
            for(var sql:OpeningWriterW1aTest.SQL)assertFalse(sql.contains(" FOR ")||sql.contains("opening_source_revision")||sql.contains("shop_opening_profile")||sql.contains("shop_rehearsal")||sql.contains("opening_coverage")||sql.contains("information_schema")||sql.startsWith("INSERT")||sql.startsWith("UPDATE")||sql.startsWith("DELETE"),sql);
        }finally{OpeningWriterW1aTest.tracing=false;}assertEquals(before,snapshot());
    }
    @Test void historicalMissNeverCreatesNewIntentWhenWriteRevoked(){
        var before=snapshot();launch.revokeWrite();assertEquals("NOT_FOUND",profiles.request(S,"PROFILE_SAVE","absent").state());code(3013,()->profiles.save(S,intent()));assertEquals(before,snapshot());
    }
    @Test void replayPayloadConflictPrecedesRevokedWrite(){
        profiles.save(S,intent());launch.revokeWrite();code(3014,()->profiles.save(S,new OpeningProfileInput(intent().requestId(),"不同",0,null,"PRINT")));
    }
    @Test void revokedHistoryCannotBeReplacedByAnActiveWriteLease(){launch.revokeHistory();var before=snapshot();code(3013,()->profiles.save(S,intent()));assertEquals(before,snapshot());}
    @Test void currentTokenFailurePrecedesHistoryLeaseFailure(){
        launch.revokeHistory();jdbc.update("UPDATE admin_user SET token_version=token_version+1 WHERE id=?",A);code(2001,()->profiles.request(S,"PROFILE_SAVE","absent"));
    }
    @Test void currentScopeFailurePrecedesHistoryLeaseFailure(){
        launch.revokeHistory();jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);code(2003,()->profiles.request(S,"PROFILE_SAVE","absent"));
    }
    @Test void historicalRecoveryDoesNotRequireNewWriteClock(){
        profiles.save(S,intent());launch.revokeWrite();OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("SYNTHETIC_TEST_ONLY bad clock");
        assertTrue(profiles.save(S,intent()).path("replayed").asBoolean());
    }
    @Test void leaseRevocationAfterAuditRollsBackAllBusinessRows(){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))launch.revokeWrite();};
        code(3013,()->profiles.save(S,intent()));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
    }
    @Test void typedInputCannotSkipFullSyntaxChecks(){
        launch.close();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{code(1000,()->profiles.save(S,new OpeningProfileInput("bad"," ",0,null,"KDS")));assertTrue(OpeningWriterW1aTest.SQL.isEmpty());}
        finally{OpeningWriterW1aTest.tracing=false;}
    }
    @Test void identityChangeDuringHistoryReadIsRejected(){
        profiles.save(S,intent());var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT shop_id,contract_version")&&hit.compareAndSet(false,true))UserContext.get().setTokenVersion(99);};
        code(2001,()->profiles.request(S,"PROFILE_SAVE",intent().requestId()));assertTrue(hit.get());
    }
    @Test void newPrincipalAfterParentReadCannotAdoptAnotherActorsHistoricalRequest(){
        profiles.save(S,intent());var hit=new AtomicBoolean();var original=UserContext.get();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.equals("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?")&&hit.compareAndSet(false,true)){
            var replacement=new com.dining.saas.security.CurrentUser();replacement.setUserId(original.getUserId());replacement.setMerchantId(original.getMerchantId());
            replacement.setTokenType(original.getTokenType());replacement.setTokenVersion(original.getTokenVersion());replacement.setSuperAdmin(original.isSuperAdmin());
            replacement.setPermissions(original.getPermissions());replacement.setShopScope(original.getShopScope());UserContext.set(replacement);
        }};
        code(2001,()->profiles.request(S,"PROFILE_SAVE",intent().requestId()));assertTrue(hit.get());
    }
    com.dining.saas.security.CurrentUser copyPrincipal(com.dining.saas.security.CurrentUser original){
        var replacement=new com.dining.saas.security.CurrentUser();replacement.setUserId(original.getUserId());replacement.setMerchantId(original.getMerchantId());
        replacement.setTokenType(original.getTokenType());replacement.setTokenVersion(original.getTokenVersion());replacement.setSuperAdmin(original.isSuperAdmin());
        replacement.setPermissions(original.getPermissions());replacement.setShopScope(original.getShopScope());replacement.setAppid(original.getAppid());replacement.setMemberId(original.getMemberId());
        return replacement;
    }
    @ParameterizedTest @ValueSource(strings={"request","save-hit","save-miss"})
    void historyCompletionCannotReplaceEntryPrincipal(String path){
        if(!path.equals("save-miss"))profiles.save(S,intent());
        var before=snapshot();var hit=new AtomicBoolean();var completed=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(TransactionSynchronizationManager.isCurrentTransactionReadOnly()&&hit.compareAndSet(false,true)){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCompletion(int status){assertEquals(STATUS_COMMITTED,status);completed.set(true);UserContext.set(copyPrincipal(UserContext.get()));}
            });
        }};
        code(2001,()->{if(path.equals("request"))profiles.request(S,"PROFILE_SAVE",intent().requestId());else profiles.save(S,intent());});
        OpeningWriterW1aTest.afterSql=null;assertTrue(completed.get());assertEquals(before,snapshot());
    }
    @Test void committedWriteCannotReturnToAReplacementPrincipal(){
        var original=UserContext.get();var hit=new AtomicBoolean();var completed=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCompletion(int status){assertEquals(STATUS_COMMITTED,status);completed.set(true);UserContext.set(copyPrincipal(UserContext.get()));}
            });
        }};
        code(2001,()->profiles.save(S,intent()));OpeningWriterW1aTest.afterSql=null;assertTrue(completed.get());
        UserContext.set(original);assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=?",Integer.class,M));
        var before=snapshot();assertTrue(profiles.save(S,intent()).path("replayed").asBoolean());assertEquals(before,snapshot());
    }
    @Test void rollbackRecoveryCannotAdoptAReplacementPrincipal() throws Exception {
        var caller=Thread.currentThread();var original=UserContext.get();var scheduled=new AtomicBoolean();var rollback=new AtomicBoolean();
        var winnerError=new AtomicReference<Throwable>();var winnerRows=new AtomicReference<java.util.Map<String,String>>();
        var pool=Executors.newSingleThreadExecutor();try{
            OpeningWriterW1aTest.afterSql=sql->{
                if(Thread.currentThread()!=caller)return;
                if(TransactionSynchronizationManager.isCurrentTransactionReadOnly()&&scheduled.compareAndSet(false,true)){
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                        @Override public void afterCompletion(int status){
                            try{pool.submit(()->{
                                UserContext.set(copyPrincipal(original));com.dining.saas.tenant.TenantContext.setTenantId(M);
                                try{assertFalse(profiles.save(S,intent()).path("replayed").asBoolean());winnerRows.set(snapshot());}
                                finally{UserContext.clear();com.dining.saas.tenant.TenantContext.clear();}
                            }).get(10,TimeUnit.SECONDS);}catch(Throwable e){winnerError.set(e);}
                        }
                    });
                }else if(sql.startsWith("SELECT id,merchant_id,actor_type,actor_id,shop_id,operation,request_id")){
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                        @Override public void afterCompletion(int status){if(status==STATUS_ROLLED_BACK){rollback.set(true);UserContext.set(copyPrincipal(original));}}
                    });
                }
            };
            code(2001,()->profiles.save(S,intent()));OpeningWriterW1aTest.afterSql=null;
            assertNull(winnerError.get());assertTrue(rollback.get());assertNotNull(winnerRows.get());assertEquals(winnerRows.get(),snapshot());
        }finally{pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
}
