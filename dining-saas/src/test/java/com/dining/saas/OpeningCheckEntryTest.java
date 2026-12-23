package com.dining.saas;

import com.dining.saas.module.merchant.dto.OpeningCheckInput;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

/**
 * T-RESUME-CHECK-20261111. The eight protocol-named CHECK/MATERIAL/Rehearsal entries against the deployment gate.
 * Real HTTP, real transactions and committed rows; only issuance is SYNTHETIC_TEST_ONLY.
 * First run on the unwired baseline production code as the initial red examples, then unchanged after wiring.
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.rehearsal-schema-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningCheckEntryTest extends OpeningCheckEntryFixture {

    // ---- 8 entries x gate ----

    @ParameterizedTest @MethodSource("entries")
    void noDeploymentRefusesEveryEntryBeforeAnyBusinessSql(String entry){
        var before=snapshot();
        var command=direct(entry,"no-deployment");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{untrusted(command);assertTrue(OpeningWriterW1aTest.SQL.isEmpty(),OpeningWriterW1aTest.SQL.toString());}
        finally{OpeningWriterW1aTest.tracing=false;}
        assertEquals(before,snapshot());
        var http=request(entry,"no-deployment-http");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;JsonNode response;
        try{response=http.get();}finally{OpeningWriterW1aTest.tracing=false;}
        untrusted(response);for(String sql:OpeningWriterW1aTest.SQL)assertFalse(opening(sql),sql);
        assertEquals(before,snapshot());
    }

    @ParameterizedTest @MethodSource("wrongScopes")
    void permitWithoutTheEntryRefusesItAndLeavesEveryRowUnchanged(String scope,String entry){
        attach(scope);var before=snapshot();
        untrusted(direct(entry,"wrong-scope"));assertEquals(before,snapshot());
        untrusted(request(entry,"wrong-scope-http").get());assertEquals(before,snapshot());
    }

    @Test void validPermitCommitsCheckRunAndMaterialOnceAndServesEveryEntry(){
        valid();var before=snapshot();var checkBody=checkBody("valid-check");
        var run=ok(call(HttpMethod.POST,"/checks",checkBody));
        assertFalse(run.path("replayed").asBoolean());assertEquals(15,run.path("result").path("items").size());assertEquals("opening-local-v1",run.path("result").path("checkerVersion").asText());
        var afterRun=snapshot();assertEquals(Set.of("shop_opening_check_run","opening_request","admin_operation_log"),changed(before,afterRun));
        assertEquals(1,rows("shop_opening_check_run"));assertEquals(0,rows("opening_source_revision"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=? AND actor_id=? AND shop_id=? AND operation='CHECK_RUN' AND request_id='valid-check'",Integer.class,M,A,S));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND user_id=? AND module='SHOP_OPENING' AND action='CHECK_RUN' AND target_id=?",Integer.class,M,A,S));
        var materialBody=materialBody("valid-material");var material=ok(call(HttpMethod.POST,"/materials",materialBody));
        assertFalse(material.path("replayed").asBoolean());assertEquals("PENDING",material.path("result").path("status").asText());
        var settled=snapshot();assertEquals(Set.of("shop_opening_material","opening_source_revision","opening_request","admin_operation_log"),changed(afterRun,settled));
        assertEquals(1,rows("shop_opening_material"));assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='MATERIAL'",Long.class,M,S));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND user_id=? AND module='SHOP_OPENING' AND action='MATERIAL_ADD' AND target_id=?",Integer.class,M,A,S));
        // the two history entries return the committed receipts, and a miss is not a write
        assertEquals(run.path("result"),ok(call(HttpMethod.GET,"/requests/CHECK_RUN/valid-check",null)).path("receipt").path("result"));
        assertEquals(material.path("result"),ok(call(HttpMethod.GET,"/requests/MATERIAL_ADD/valid-material",null)).path("receipt").path("result"));
        assertEquals("NOT_FOUND",ok(call(HttpMethod.GET,"/requests/CHECK_RUN/absent",null)).path("state").asText());
        assertEquals("NOT_FOUND",ok(call(HttpMethod.GET,"/requests/MATERIAL_ADD/absent",null)).path("state").asText());
        // the original keys replay without a second row
        var replayedRun=ok(call(HttpMethod.POST,"/checks",checkBody));assertTrue(replayedRun.path("replayed").asBoolean());assertEquals(run.path("result"),replayedRun.path("result"));
        var replayedMaterial=ok(call(HttpMethod.POST,"/materials",materialBody));assertTrue(replayedMaterial.path("replayed").asBoolean());assertEquals(material.path("result"),replayedMaterial.path("result"));
        // Rehearsal stays replay-only: a miss is closed, never a new intent
        for(var closed:List.of(call(HttpMethod.POST,"/rehearsals",trialCreateBody("valid-trial")),call(HttpMethod.POST,"/rehearsals/TRIAL-1/steps",trialStepBody("valid-step")))){
            refused(3013,TRIAL_CLOSED,closed);
        }
        assertEquals("NOT_FOUND",ok(call(HttpMethod.GET,"/requests/TRIAL_CREATE/absent",null)).path("state").asText());
        assertEquals("NOT_FOUND",ok(call(HttpMethod.GET,"/requests/TRIAL_STEP/absent",null)).path("state").asText());
        assertEquals(settled,snapshot());
    }

    @Test void ordinaryAuthorizedReadsStayOutsideTheDeploymentGate(){
        var before=snapshot();
        assertEquals(0,ok(call(HttpMethod.GET,"/checks",null)).path("total").asInt(-1));
        assertEquals(0,ok(call(HttpMethod.GET,"/materials",null)).path("total").asInt(-1));
        assertEquals(0,ok(call(HttpMethod.GET,"/rehearsals",null)).path("total").asInt(-1));
        assertEquals(15,ok(call(HttpMethod.GET,"",null)).path("items").size());
        assertEquals(2003,call(HttpMethod.GET,"/checks/1",null).path("code").asInt(-1));
        assertEquals(2003,call(HttpMethod.GET,"/rehearsals/TRIAL-1",null).path("code").asInt(-1));
        assertEquals(before,snapshot());
    }

    // ---- history independence ----

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void revokedWriteLeaseRefusesNewIntentAndAMissNeverWrites(String operation){
        var granted=valid();granted.revokeWrite();var before=snapshot();String route=operation.equals("CHECK_RUN")?"/checks":"/materials";
        untrusted(call(HttpMethod.POST,route,operation.equals("CHECK_RUN")?checkBody("revoked-write"):materialBody("revoked-write")));assertEquals(before,snapshot());
        assertEquals("NOT_FOUND",ok(call(HttpMethod.GET,"/requests/"+operation+"/revoked-write",null)).path("state").asText());
        var in=input(operation,"revoked-write-direct");untrusted(()->checks.save(S,in));
        assertEquals("NOT_FOUND",checks.request(S,operation,"revoked-write-direct").state());assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void revokedWriteStillRecoversTheOriginalKeyWithoutLocksSourcesOrWrites(String operation){
        var granted=valid();var in=input(operation,"recover");var first=checks.save(S,in);assertFalse(first.path("replayed").asBoolean());
        String route=operation.equals("CHECK_RUN")?"/checks":"/materials";var body=operation.equals("CHECK_RUN")?checkBody("recover-http"):materialBody("recover-http");
        var firstHttp=ok(call(HttpMethod.POST,route,body));var before=snapshot();granted.revokeWrite();
        // direct service path: every statement of the recovery is observed on this thread
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{
            var replay=checks.save(S,in);assertTrue(replay.path("replayed").asBoolean());
            assertEquals(first.path("result"),replay.path("result"));assertEquals(first.path("completedAt"),replay.path("completedAt"));
            assertEquals("SUCCEEDED",checks.request(S,operation,"recover").state());
        }finally{OpeningWriterW1aTest.tracing=false;}
        assertFalse(OpeningWriterW1aTest.SQL.isEmpty());
        for(String sql:OpeningWriterW1aTest.SQL)assertFalse(sql.contains(" FOR ")||sql.contains("opening_source_revision")||sql.contains("opening_coverage")||sql.contains("shop_rehearsal")
                ||sql.contains("information_schema")||sql.startsWith("INSERT")||sql.startsWith("UPDATE")||sql.startsWith("DELETE"),sql);
        assertEquals(before,snapshot());
        // real HTTP path: the same original key and its receipt, still without a write lease
        var replayHttp=ok(call(HttpMethod.POST,route,body));assertTrue(replayHttp.path("replayed").asBoolean());assertEquals(firstHttp.path("result"),replayHttp.path("result"));
        assertEquals(firstHttp.path("result"),ok(call(HttpMethod.GET,"/requests/"+operation+"/recover-http",null)).path("receipt").path("result"));
        assertEquals(before,snapshot());
    }

    @ParameterizedTest @MethodSource("entries")
    void revokedHistoryLeaseRefusesEveryEntryEvenWithAnActiveWriteLease(String entry){
        var granted=valid();granted.revokeHistory();var before=snapshot();
        untrusted(direct(entry,"revoked-history"));assertEquals(before,snapshot());
        untrusted(request(entry,"revoked-history-http").get());assertEquals(before,snapshot());
    }

    @ParameterizedTest @CsvSource({"token,2001","scope,2003"})
    void currentAuthorizationFailurePrecedesHistoryLeaseFailure(String fault,int expected){
        var granted=valid();var in=input("CHECK_RUN","authorization-first");var trial=trial(true,"authorization-first");granted.revokeHistory();
        if(fault.equals("token"))jdbc.update("UPDATE admin_user SET token_version=token_version+1 WHERE id=?",A);
        else jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
        var before=snapshot();
        code(expected,()->checks.request(S,"CHECK_RUN","authorization-first"));code(expected,()->checks.save(S,in));
        code(expected,()->rehearsals.request(S,"TRIAL_CREATE","authorization-first"));code(expected,()->rehearsals.save(S,trial));
        assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void replayPayloadConflictPrecedesRevokedWrite(String operation){
        var granted=valid();var in=input(operation,"conflict");checks.save(S,in);granted.revokeWrite();var before=snapshot();
        var other=new OpeningCheckInput(in.operation(),in.requestId(),"不同的原因",in.expectedProfileVersion(),in.checkCode(),in.reference(),in.note(),in.expectedSourceVersions());
        code(3014,()->checks.save(S,other));assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void historicalRecoveryNeedsNeitherWriteLeaseNorCurrentClock(String operation){
        var granted=valid();var in=input(operation,"clock");var first=checks.save(S,in);granted.revokeWrite();var before=snapshot();
        OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("SYNTHETIC_TEST_ONLY bad clock");
        var replay=checks.save(S,in);assertTrue(replay.path("replayed").asBoolean());assertEquals(first.path("result"),replay.path("result"));
        assertEquals("SUCCEEDED",checks.request(S,operation,"clock").state());
        OpeningWriterW1aTest.CLOCK_FAILURE=null;assertEquals(before,snapshot());
    }

    // ---- transaction, lease and identity freezing ----

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void historyThenBindingPrecedeBusinessStatementsAndTheSourceTailIsLast(String operation){
        valid();var in=input(operation,"order");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{assertFalse(checks.save(S,in).path("replayed").asBoolean());}finally{OpeningWriterW1aTest.tracing=false;}
        var sql=List.copyOf(OpeningWriterW1aTest.SQL);String binding="SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER(),CONNECTION_ID()";
        int first=sql.indexOf(binding),last=sql.lastIndexOf(binding);
        assertEquals(0,first,sql.toString());assertTrue(last>first,sql.toString());
        // between the two bindings (miss history) there is no lock, no write and no source access
        for(String q:sql.subList(first+1,last))assertFalse(q.contains(" FOR ")||q.contains("opening_source_revision")||q.startsWith("INSERT")||q.startsWith("UPDATE")||q.startsWith("DELETE"),q);
        // the write binding is immediately followed by the merchant row lock, the first business statement
        assertEquals("SELECT id,status FROM merchant WHERE id=? FOR UPDATE",sql.get(last+1),sql.toString());
        int firstDml=-1,firstCapture=-1,tail=-1;
        for(int i=last+1;i<sql.size();i++){String q=sql.get(i);
            if(firstDml<0&&(q.startsWith("INSERT")||q.startsWith("UPDATE")||q.startsWith("DELETE")))firstDml=i;
            if(firstCapture<0&&q.contains("opening_source_revision"))firstCapture=i;
            if(tail<0&&q.contains("opening_source_revision")&&q.contains(" FOR "))tail=i;}
        assertTrue(firstCapture>last&&firstCapture<firstDml,sql.toString());
        assertTrue(tail>firstDml,sql.toString());
        for(String q:sql.subList(tail,sql.size()))assertTrue(q.contains("opening_source_revision"),q);
    }

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void badClockStillRefusesANewIntentWithoutAnyRow(String operation){
        valid();var in=input(operation,"bad-clock");var before=snapshot();
        OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("SYNTHETIC_TEST_ONLY bad clock");
        var error=assertThrows(com.dining.saas.common.BizException.class,()->checks.save(S,in));OpeningWriterW1aTest.CLOCK_FAILURE=null;
        assertEquals(3013,error.getCode());assertNotEquals(UNTRUSTED,error.getMessage());assertEquals(before,snapshot());
        assertEquals("NOT_FOUND",checks.request(S,operation,"bad-clock").state());
    }

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void writeLeaseRevokedAfterAuditRollsBackEveryBusinessRow(String operation){
        var granted=valid();var in=input(operation,"late-revoke");var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))granted.revokeWrite();};
        untrusted(()->checks.save(S,in));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        assertEquals("NOT_FOUND",checks.request(S,operation,"late-revoke").state());
    }

    @ParameterizedTest @ValueSource(strings={"request","save-hit","save-miss"})
    void principalReplacedDuringHistoryReadIsNeverAdopted(String path){
        valid();var in=input("CHECK_RUN","identity");if(!path.equals("save-miss"))checks.save(S,in);
        var original=UserContext.get();var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(TransactionSynchronizationManager.isCurrentTransactionReadOnly()&&hit.compareAndSet(false,true))UserContext.set(copy(UserContext.get()));};
        code(2001,()->{if(path.equals("request"))checks.request(S,"CHECK_RUN","identity");else checks.save(S,in);});
        OpeningWriterW1aTest.afterSql=null;UserContext.set(original);assertTrue(hit.get());assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"request","save-hit","save-miss"})
    void historyCompletionCannotReplaceTheEntryPrincipal(String path){
        valid();var in=input("MATERIAL_ADD","completion");if(!path.equals("save-miss"))checks.save(S,in);
        var original=UserContext.get();var before=snapshot();var hit=new AtomicBoolean();var completed=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(TransactionSynchronizationManager.isCurrentTransactionReadOnly()&&hit.compareAndSet(false,true)){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCompletion(int status){assertEquals(STATUS_COMMITTED,status);completed.set(true);UserContext.set(copy(UserContext.get()));}
            });
        }};
        code(2001,()->{if(path.equals("request"))checks.request(S,"MATERIAL_ADD","completion");else checks.save(S,in);});
        OpeningWriterW1aTest.afterSql=null;UserContext.set(original);assertTrue(completed.get());assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void committedWriteCannotReturnToAReplacementPrincipal(String operation){
        valid();var in=input(operation,"committed");var original=UserContext.get();var hit=new AtomicBoolean();var completed=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCompletion(int status){assertEquals(STATUS_COMMITTED,status);completed.set(true);UserContext.set(copy(UserContext.get()));}
            });
        }};
        code(2001,()->checks.save(S,in));OpeningWriterW1aTest.afterSql=null;assertTrue(completed.get());
        UserContext.set(original);assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=? AND operation=? AND request_id='committed'",Integer.class,M,operation));
        var before=snapshot();assertTrue(checks.save(S,in).path("replayed").asBoolean());assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void callerMutationAfterTheGateCannotChangeTheFrozenIntent(String operation){
        valid();var frozen=input(operation,"frozen");var mutable=new ArrayList<>(frozen.expectedSourceVersions());
        var in=new OpeningCheckInput(frozen.operation(),frozen.requestId(),frozen.reason(),frozen.expectedProfileVersion(),frozen.checkCode(),frozen.reference(),frozen.note(),mutable);
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(hit.compareAndSet(false,true))mutable.clear();};
        var receipt=checks.save(S,in);OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertTrue(mutable.isEmpty());assertFalse(receipt.path("replayed").asBoolean());
        String stored=jdbc.queryForObject("SELECT input_json FROM opening_request WHERE merchant_id=? AND operation=? AND request_id='frozen'",String.class,M,operation);
        assertEquals(frozen.canonical(M,A,S),ShopResourceInput.strict(stored));
        assertEquals(frozen.hash(M,A,S),jdbc.queryForObject("SELECT payload_hash FROM opening_request WHERE merchant_id=? AND operation=? AND request_id='frozen'",String.class,M,operation));
        var before=snapshot();assertTrue(checks.save(S,frozen).path("replayed").asBoolean());assertEquals(before,snapshot());
    }
}
