package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.module.merchant.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalMachine.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalCodec.*;
import static org.junit.jupiter.api.Assertions.*;

/** C0 internal persistence fixtures, deliberately not a public READY/create path. Run only trial* methods. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.rehearsal-schema-enabled=true"})
class OpeningRehearsalStoreTest extends OpeningCheckFlowCases {
    @Autowired OpeningRehearsalStore rehearsals;
    static final AtomicLong IDS=new AtomicLong(Long.getLong("dining.test.opening-rehearsal-id-base",799849210000L));
    record Prepared(OpeningRehearsalInput input,Trial trial){}
    Prepared prepare(Scenario scenario,String key){
        JsonNode run=ok(post("/checks",check("run-"+key))).path("result");var sources=json.createArrayNode();
        for(var source:run.path("sourceVersions"))if(OpeningRehearsalInput.DOMAINS.contains(source.path("scopeType").asText()+"."+source.path("domain").asText()))sources.add(source.deepCopy());
        ObjectNode body=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","C0内部机制测试，不是READY")
            .put("checkRunId",run.path("id").asText()).put("expectedProfileVersion",run.path("profileVersion").asText()).put("skuId",Long.toString(M+401)).put("tableId",Long.toString(M+402)).put("scenario",scenario.name());body.set("expectedSourceVersions",sources);
        var input=OpeningRehearsalInput.parse(body.toString(),"TRIAL_CREATE",null,null);long now=run.path("checkedAt").asLong();
        Trial trial=new Trial("TRIAL-"+IDS.incrementAndGet(),Long.toString(S),"1","SIMULATION",true,Stage.AWAITING_SIM_PAYMENT,scenario,"opening-local-v1",input.checkRunId().toString(),input.expectedProfileVersion().toString(),input.expectedSourceVersions(),new Item(Long.toString(M+401),Long.toString(M+400),"演练合成菜品","默认",1,4800,4800),new Table(Long.toString(M+402),"TEST01"),"KDS",false,false,Long.toString(A),now,now);
        return new Prepared(input,trial);
    }
    TransactionTemplate tx(){var tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);return tx;}
    JsonNode persist(OpeningRehearsalInput input,Trial trial){return tx().execute(status->{jdbc.queryForObject("SELECT id FROM merchant WHERE id=? FOR UPDATE",Long.class,M);return invoke(input,trial);});}
    JsonNode invoke(OpeningRehearsalInput input,Trial trial){
        try{Method m=OpeningRehearsalStore.class.getDeclaredMethod("persist",long.class,long.class,OpeningRehearsalInput.class,Trial.class,long.class,long.class,long.class);m.setAccessible(true);return (JsonNode)m.invoke(rehearsals,M,A,input,trial,IDS.incrementAndGet(),IDS.incrementAndGet(),IDS.incrementAndGet());}
        catch(InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;if(e.getCause() instanceof Error r)throw r;throw new RuntimeException(e.getCause());}catch(ReflectiveOperationException e){throw new RuntimeException(e);}
    }
    Prepared step(Trial before,String key){Action action=allowedActions(before.state()).get(0);var state=OpeningRehearsalMachine.apply(before.state(),action).after();var n=tree(before).put("version",Long.toString(state.version())).put("stage",state.stage().name()).put("simulatedPaid",state.simulatedPaid()).put("simulatedRefunded",state.simulatedRefunded()).put("updatedAt",before.updatedAt()+1);
        var body=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","明确推进模拟").put("expectedVersion",before.version()).put("action",action.name());return new Prepared(OpeningRehearsalInput.parse(body.toString(),"TRIAL_STEP",before.trialNo(),null),decode(1,n.toString(),M,S));}
    ObjectNode body(OpeningRehearsalInput input){var n=input.canonical(M,A,S);n.remove(List.of("merchantId","actorType","actorId","shopId","operation","trialNo"));return n;}
    JsonNode history(Trial trial){return get("/rehearsals/"+trial.trialNo());}
    JsonNode result(JsonNode receipt){return receipt.path("result");}

    @ParameterizedTest @EnumSource(Scenario.class)
    void trialAllScenariosPersistAnExactChainWithNoFormalSideEffects(Scenario scenario){
        var p=prepare(scenario,"scenario");var before=snapshot();JsonNode first=persist(p.input(),p.trial());Trial current=p.trial();int count=1;
        while(current.stage()!=Stage.COMPLETED){var next=step(current,"step-"+count);assertFalse(persist(next.input(),next.trial()).path("replayed").asBoolean());current=next.trial();count++;}
        assertEquals(scenario==Scenario.HAPPY_PATH?5:scenario==Scenario.BOTH_UNKNOWN_ONCE?7:6,count);
        var detail=ok(history(current));assertEquals(tree(current),detail.path("trial"));assertEquals(count,detail.path("events").size());assertFalse(detail.path("canContinue").asBoolean());assertTrue(detail.path("allowedActions").isEmpty());assertEquals("STALE",detail.path("effectiveState").asText());
        var after=snapshot();var changed=new TreeSet<String>();before.forEach((k,v)->{if(!v.equals(after.get(k)))changed.add(k);});assertEquals(Set.of("shop_rehearsal","shop_rehearsal_event","opening_request","admin_operation_log"),changed);
        assertEquals(result(first),ok(get("/requests/TRIAL_CREATE/scenario")).path("receipt").path("result"));assertEquals(after,snapshot());
    }
    @Test void trialOldStepRecoversOwnSnapshotAfterCurrentAdvancesAndStoreIsReconstructed(){
        var p=prepare(Scenario.HAPPY_PATH,"origin");persist(p.input(),p.trial());var second=step(p.trial(),"old-step");JsonNode saved=persist(second.input(),second.trial());Trial current=second.trial();
        while(current.stage()!=Stage.COMPLETED){var next=step(current,"later-"+current.version());persist(next.input(),next.trial());current=next.trial();}
        rehearsals=new OpeningRehearsalStore(jdbc,true,false);var before=snapshot();
        assertEquals(result(saved),result(persist(second.input(),second.trial())));assertTrue(persist(second.input(),second.trial()).path("replayed").asBoolean());
        assertEquals("2",ok(get("/requests/TRIAL_STEP/old-step")).path("receipt").path("resourceVersion").asText());
        var response=ok(post("/rehearsals/"+current.trialNo()+"/steps",body(second.input())));assertTrue(response.path("replayed").asBoolean());assertEquals(result(saved),result(response));assertEquals("5",ok(history(current)).path("trial").path("version").asText());assertEquals(before,snapshot());
    }
    @Test void trialOriginalKeysReplayWithoutTheWriteLeaseButNeverWithoutTheHistoryLease(){
        var p=prepare(Scenario.HAPPY_PATH,"gate-origin");JsonNode created=persist(p.input(),p.trial());var second=step(p.trial(),"gate-step");JsonNode stepped=persist(second.input(),second.trial());
        var before=snapshot();syntheticLaunch.revokeWrite();
        // the write lease is gone, yet both original keys still recover through the independent history permission
        var replayedCreate=ok(post("/rehearsals",body(p.input())));assertTrue(replayedCreate.path("replayed").asBoolean());assertEquals(result(created),result(replayedCreate));
        var replayedStep=ok(post("/rehearsals/"+p.trial().trialNo()+"/steps",body(second.input())));assertTrue(replayedStep.path("replayed").asBoolean());assertEquals(result(stepped),result(replayedStep));
        assertEquals(result(created),ok(get("/requests/TRIAL_CREATE/gate-origin")).path("receipt").path("result"));
        assertEquals(result(stepped),ok(get("/requests/TRIAL_STEP/gate-step")).path("receipt").path("result"));
        // a miss stays closed and never becomes a new intent
        var closed=post("/rehearsals",body(p.input()).put("requestId","gate-miss"));assertEquals(3013,closed.path("code").asInt(),closed.toString());assertEquals("隔离演练新建与推进尚未开放，已保存记录可继续核对",closed.path("msg").asText());
        assertEquals("NOT_FOUND",ok(get("/requests/TRIAL_CREATE/gate-miss")).path("state").asText());assertEquals(before,snapshot());
        // the history lease revoked: existing rows alone never authorize recovery, while ordinary projection reads stay outside the gate
        syntheticLaunch.revokeHistory();
        for(var refused:List.of(post("/rehearsals",body(p.input())),post("/rehearsals/"+p.trial().trialNo()+"/steps",body(second.input())),get("/requests/TRIAL_CREATE/gate-origin"),get("/requests/TRIAL_STEP/gate-step"))){
            assertEquals(3013,refused.path("code").asInt(),refused.toString());assertEquals("COV_ENVIRONMENT_UNTRUSTED",refused.path("msg").asText(),refused.toString());}
        assertEquals(tree(second.trial()),ok(history(second.trial())).path("trial"));assertEquals(1,ok(get("/rehearsals")).path("total").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"trial","event","request","audit","commit","swallowed"})
    void trialPartialWritesAndSwallowedFailuresRollbackTheWholeTransaction(String at){
        var p=prepare(Scenario.BOTH_UNKNOWN_ONCE,"atomic");var before=snapshot();String target=switch(at){case "trial"->"INSERT INTO shop_rehearsal(";case "event"->"INSERT INTO shop_rehearsal_event";case "request"->"INSERT INTO opening_request";default->"INSERT INTO admin_operation_log";};var hit=new AtomicBoolean();
        observed.afterUpdate=q->{if(q.startsWith(target)&&hit.compareAndSet(false,true)){if(at.equals("commit"))TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){public void beforeCommit(boolean readOnly){throw new IllegalStateException("C0_BEFORE_COMMIT");}});else throw new IllegalStateException("C0_AFTER_"+at);}};
        if(at.equals("swallowed"))assertThrows(UnexpectedRollbackException.class,()->tx().execute(status->{try{invoke(p.input(),p.trial());}catch(IllegalStateException expected){}return null;}));
        else assertThrows(RuntimeException.class,()->persist(p.input(),p.trial()));observed.afterUpdate=null;assertTrue(hit.get());assertEquals(before,snapshot());assertFalse(persist(p.input(),p.trial()).path("replayed").asBoolean());
    }
    @ParameterizedTest @ValueSource(strings={"gap","event-hash","event-actor","event-shop","event-time","event-action","event-result","current-hash","current-amount","definition","request-hash","request-input","contract","extra-event"})
    void trialCorruptionIsExplicitAndReadsNeverRepairIt(String change){
        var p=prepare(Scenario.HAPPY_PATH,"corrupt");persist(p.input(),p.trial());var next=step(p.trial(),"corrupt-step");persist(next.input(),next.trial());
        switch(change){
            case "gap"->jdbc.update("DELETE FROM shop_rehearsal_event WHERE merchant_id=? AND seq=1",M);
            case "event-hash"->jdbc.update("UPDATE shop_rehearsal_event SET result_hash=REPEAT('a',64) WHERE merchant_id=? AND seq=2",M);
            case "event-actor"->jdbc.update("UPDATE shop_rehearsal_event SET actor_id=? WHERE merchant_id=? AND seq=2",O,M);
            case "event-shop"->jdbc.update("UPDATE shop_rehearsal_event SET shop_id=? WHERE merchant_id=? AND seq=2",T,M);
            case "event-time"->jdbc.update("UPDATE shop_rehearsal_event SET created_at=DATE_ADD(created_at,INTERVAL 1 SECOND) WHERE merchant_id=? AND seq=2",M);
            case "event-action"->jdbc.update("UPDATE shop_rehearsal_event SET action='RESOLVE_SIM_PAYMENT' WHERE merchant_id=? AND seq=2",M);
            case "event-result"->jdbc.update("UPDATE shop_rehearsal_event SET result_json=JSON_SET(result_json,'$.item.unitAmount',1) WHERE merchant_id=? AND seq=2",M);
            case "current-hash"->jdbc.update("UPDATE shop_rehearsal SET state_hash=REPEAT('a',64) WHERE merchant_id=?",M);
            case "current-amount"->jdbc.update("UPDATE shop_rehearsal SET item_snapshot_json=JSON_SET(item_snapshot_json,'$.totalAmount',1) WHERE merchant_id=?",M);
            case "definition"->jdbc.update("UPDATE shop_rehearsal SET definition_hash=REPEAT('a',64) WHERE merchant_id=?",M);
            case "request-hash"->jdbc.update("UPDATE opening_request SET result_hash=REPEAT('a',64) WHERE merchant_id=? AND operation='TRIAL_STEP'",M);
            case "request-input"->jdbc.update("UPDATE opening_request SET input_json=JSON_SET(input_json,'$.reason','changed') WHERE merchant_id=? AND operation='TRIAL_STEP'",M);
            case "contract"->jdbc.update("UPDATE shop_rehearsal_event SET contract_version=2 WHERE merchant_id=? AND seq=2",M);
            case "extra-event"->jdbc.update("INSERT INTO shop_rehearsal_event SELECT id+999,merchant_id,shop_id,rehearsal_id,3,contract_version,action,from_stage,to_stage,request_id,actor_id,outcome,created_at,input_hash,result_json,result_hash FROM shop_rehearsal_event WHERE merchant_id=? AND seq=2",M);
        }
        var before=snapshot();assertEquals(3013,code(history(next.trial())));assertEquals(3013,code(get("/rehearsals")));assertEquals(before,snapshot());
    }
    @Test void trialPublicNewIntentsStayClosedWhileHistoricalGetAndOriginalReplayAreReadOnly(){
        var p=prepare(Scenario.BOTH_UNKNOWN_ONCE,"closed");var before=snapshot();assertEquals(3013,code(post("/rehearsals",body(p.input()))));assertEquals("NOT_FOUND",ok(get("/requests/TRIAL_CREATE/closed")).path("state").asText());assertEquals(before,snapshot());
        persist(p.input(),p.trial());var next=step(p.trial(),"closed-step");before=snapshot();assertEquals(3013,code(post("/rehearsals/"+p.trial().trialNo()+"/steps",body(next.input()))));ok(history(p.trial()));assertTrue(ok(post("/rehearsals",body(p.input()))).path("replayed").asBoolean());assertEquals(before,snapshot());
        assertFalse(read().path("canStartRehearsal").asBoolean());assertEquals(4,read().path("supportedOperations").size());
    }
    @Test void trialAuthorizationAndOriginalActorBoundaryAndArchivedHistory(){
        var p=prepare(Scenario.HAPPY_PATH,"auth");persist(p.input(),p.trial());limitActor();jdbc.update("UPDATE admin_user SET is_super=1 WHERE id=?",O);var before=snapshot();
        assertEquals(2003,code(request(M,A,path(T)+"/rehearsals/"+p.trial().trialNo(),HttpMethod.GET,null)));assertEquals(2003,code(request(F,F+1,path(F+2)+"/rehearsals/"+p.trial().trialNo(),HttpMethod.GET,null)));
        assertEquals("NOT_FOUND",ok(request(M,O,path(S)+"/requests/TRIAL_CREATE/auth",HttpMethod.GET,null)).path("state").asText());assertEquals(before,snapshot());
        jdbc.update("UPDATE shop SET archived_at=NOW(3),business_status=0 WHERE id=?",S);ok(history(p.trial()));jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);before=snapshot();assertEquals(2003,code(history(p.trial())));assertEquals(2003,code(get("/requests/TRIAL_CREATE/auth")));assertEquals(before,snapshot());
        jdbc.update("UPDATE admin_user SET is_super=1 WHERE id=?",O);jdbc.update("DELETE FROM admin_user WHERE id=?",A);before=snapshot();assertEquals(tree(p.trial()),ok(request(M,O,path(S)+"/rehearsals/"+p.trial().trialNo(),HttpMethod.GET,null)).path("trial"));assertEquals(before,snapshot());
    }
    @Test void trialDifferentIntentSameKeyConflictsAndQueriesFromAnotherShopDoNotLeak(){
        var p=prepare(Scenario.HAPPY_PATH,"key");persist(p.input(),p.trial());var changed=body(p.input()).put("reason","不同理由");var before=snapshot();assertEquals(3014,code(post("/rehearsals",changed)));
        assertEquals("NOT_FOUND",ok(request(M,A,path(T)+"/requests/TRIAL_CREATE/key",HttpMethod.GET,null)).path("state").asText());
        var other=body(p.input());for(var s:other.path("expectedSourceVersions"))if(s.path("scopeType").asText().equals("SHOP"))((ObjectNode)s).put("scopeId",Long.toString(T));
        assertEquals(3014,code(request(M,A,path(T)+"/rehearsals",HttpMethod.POST,other)));assertEquals(before,snapshot());
    }
    @Test void trialConcurrentSameKeyAndCasAreSerializedAtRealMerchantLock()throws Exception{
        var p=prepare(Scenario.HAPPY_PATH,"race");var pool=Executors.newFixedThreadPool(2);var release=new CountDownLatch(1);
        try{
            var held=new CountDownLatch(1);var blocker=new AtomicLong();var once=new AtomicBoolean();
            observed.afterUpdate=q->{if(q.startsWith("INSERT INTO shop_rehearsal(")&&once.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
            var a=pool.submit(()->persist(p.input(),p.trial()));assertTrue(held.await(5,TimeUnit.SECONDS));var b=pool.submit(()->persist(p.input(),p.trial()));FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(b.isDone());release.countDown();
            var one=a.get(10,TimeUnit.SECONDS);var two=b.get(10,TimeUnit.SECONDS);observed.afterUpdate=null;assertNotEquals(one.path("replayed").asBoolean(),two.path("replayed").asBoolean());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop_rehearsal_event WHERE merchant_id=?",Integer.class,M));
            var first=step(p.trial(),"cas-a");var second=step(p.trial(),"cas-b");var start=new CountDownLatch(1);
            Callable<Integer> aa=()->{start.await();try{persist(first.input(),first.trial());return 0;}catch(BizException ex){return ex.getCode();}};Callable<Integer> bb=()->{start.await();try{persist(second.input(),second.trial());return 0;}catch(BizException ex){return ex.getCode();}};
            var x=pool.submit(aa);var y=pool.submit(bb);start.countDown();assertEquals(Set.of(0,3014),Set.of(x.get(10,TimeUnit.SECONDS),y.get(10,TimeUnit.SECONDS)));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM shop_rehearsal_event WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();observed.afterUpdate=null;pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(strings={"trial","event","request","audit","commit","swallowed"})
    void trialStepFailuresPreservePreviousVersionAndReceipt(String at){
        var p=prepare(Scenario.PAYMENT_UNKNOWN_ONCE,"atomic-step");persist(p.input(),p.trial());var next=step(p.trial(),"unknown-step");var before=snapshot();String target=switch(at){case "trial"->"UPDATE shop_rehearsal SET";case "event"->"INSERT INTO shop_rehearsal_event";case "request"->"INSERT INTO opening_request";default->"INSERT INTO admin_operation_log";};var hit=new AtomicBoolean();
        observed.afterUpdate=q->{if(q.startsWith(target)&&hit.compareAndSet(false,true)){if(at.equals("commit"))TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){public void beforeCommit(boolean readOnly){throw new IllegalStateException("STEP_BEFORE_COMMIT");}});else throw new IllegalStateException("STEP_AFTER_"+at);}};
        if(at.equals("swallowed"))assertThrows(UnexpectedRollbackException.class,()->tx().execute(status->{try{invoke(next.input(),next.trial());}catch(IllegalStateException expected){}return null;}));
        else assertThrows(RuntimeException.class,()->persist(next.input(),next.trial()));observed.afterUpdate=null;assertTrue(hit.get());assertEquals(before,snapshot());assertEquals("SIM_PAYMENT_UNKNOWN",persist(next.input(),next.trial()).path("result").path("stage").asText());
    }
    @Test void trialPersistentPlanCannotChangeOriginalCheckBindings(){
        var p=prepare(Scenario.HAPPY_PATH,"binding");var changed=tree(p.trial());var source=(ObjectNode)changed.path("sourceVersions").get(0);source.put("revision",Long.toString(source.path("revision").isNull()?1:Long.parseLong(source.path("revision").asText())+1));
        var intent=body(p.input());intent.set("expectedSourceVersions",changed.path("sourceVersions"));var input=OpeningRehearsalInput.parse(intent.toString(),"TRIAL_CREATE",null,null);var before=snapshot();
        assertThrows(BizException.class,()->persist(input,decode(1,changed.toString(),M,S)));assertEquals(before,snapshot());
        var early=tree(p.trial()).put("createdAt",p.trial().createdAt()-1).put("updatedAt",p.trial().updatedAt()-1);assertThrows(BizException.class,()->persist(p.input(),decode(1,early.toString(),M,S)));assertEquals(before,snapshot());
    }
    @Test void trialDatabaseFailuresAreNotNotFoundOrEmptyHistory(){
        var p=prepare(Scenario.HAPPY_PATH,"database");persist(p.input(),p.trial());var before=snapshot();
        observed.afterQuery=(q,args)->{if(q.contains(" FROM shop_rehearsal"))throw new org.springframework.dao.DataAccessResourceFailureException("C0_READ_DATABASE_FAILURE");};
        assertEquals(5000,code(history(p.trial())));assertEquals(5000,code(get("/requests/TRIAL_CREATE/database")));observed.afterQuery=null;assertEquals(before,snapshot());
    }
    @Test void trialStrictStartupRejectsRealWrongKeyAndRestorationKeepsExistingData(){
        var p=prepare(Scenario.HAPPY_PATH,"schema");persist(p.input(),p.trial());var before=snapshot();
        try{jdbc.execute("ALTER TABLE shop_rehearsal_event DROP INDEX uk_rehearsal_seq, ADD UNIQUE KEY uk_rehearsal_seq(merchant_id,rehearsal_id,seq,id)");assertThrows(IllegalStateException.class,()->new OpeningRehearsalStore(jdbc,true,false));}
        finally{jdbc.execute("ALTER TABLE shop_rehearsal_event DROP INDEX uk_rehearsal_seq, ADD UNIQUE KEY uk_rehearsal_seq(merchant_id,rehearsal_id,seq)");}
        assertTrue(new OpeningRehearsalStore(jdbc,true,false).enabled());assertEquals(before,snapshot());
    }
    @Test void trialNonemptyMigrationAcceptsBothOperationsWithoutRewritingHistory()throws Exception{
        var p=prepare(Scenario.HAPPY_PATH,"migration");persist(p.input(),p.trial());var next=step(p.trial(),"migration-step");persist(next.input(),next.trial());var before=snapshot();
        assertEquals(3418,jdbc.queryForObject("SELECT @@port",Integer.class));assertEquals("/tmp/y2-DEV-SAAS-20261108-01/mysql-data/",jdbc.queryForObject("SELECT @@datadir",String.class));assertEquals("dining_saas_opening_c0001",jdbc.queryForObject("SELECT DATABASE()",String.class));
        var file=java.nio.file.Path.of("../docs/db/migrations/migrate-v4.0.22-opening-rehearsal.sql").toAbsolutePath();
        for(int n=0;n<2;n++){
            var proc=new ProcessBuilder("/opt/homebrew/bin/mysql","--no-defaults","--socket=/tmp/y2-DEV-SAAS-20261108-01/mysql.sock","-uroot","dining_saas_opening_c0001").redirectErrorStream(true).start();
            try(var out=proc.getOutputStream()){out.write(java.nio.file.Files.readAllBytes(file));}
            String output=new String(proc.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,proc.waitFor(),output);
        }
        assertEquals(before,snapshot());assertEquals("2",ok(get("/requests/TRIAL_STEP/migration-step")).path("receipt").path("resourceVersion").asText());
    }
    @Test void trialCompletedNewIntentCannotAppendAnEvent(){
        var p=prepare(Scenario.HAPPY_PATH,"completed");persist(p.input(),p.trial());Trial current=p.trial();while(current.stage()!=Stage.COMPLETED){var next=step(current,"done-"+current.version());persist(next.input(),next.trial());current=next.trial();}
        var body=json.createObjectNode().put("contractVersion",1).put("requestId","after-completed").put("reason","完成后误操作").put("expectedVersion",current.version()).put("action","SIMULATE_REFUND");var input=OpeningRehearsalInput.parse(body.toString(),"TRIAL_STEP",current.trialNo(),null);Trial completed=current;var before=snapshot();
        assertEquals(3014,assertThrows(BizException.class,()->persist(input,completed)).getCode());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"state_hash","stage","version","simulated_paid","simulated_refunded","updated_at"})
    void trialOriginalStepRecoversWhenOnlyCurrentMutableStateIsDamaged(String field){
        var p=prepare(Scenario.HAPPY_PATH,"isolate-current");persist(p.input(),p.trial());var second=step(p.trial(),"retained-seq2");JsonNode original=persist(second.input(),second.trial());Trial current=second.trial();
        while(current.stage()!=Stage.COMPLETED){var next=step(current,"newer-"+current.version());persist(next.input(),next.trial());current=next.trial();}
        String value=switch(field){case "state_hash"->"REPEAT('a',64)";case "stage"->"'BROKEN_CURRENT'";case "version"->"7";case "simulated_paid","simulated_refunded"->"0";default->"DATE_ADD(updated_at,INTERVAL 1 SECOND)";};
        jdbc.update("UPDATE shop_rehearsal SET "+field+"="+value+" WHERE merchant_id=?",M);var before=snapshot();
        assertEquals(3013,code(history(current)));assertEquals(3013,code(get("/rehearsals")));
        JsonNode recovered=ok(get("/requests/TRIAL_STEP/retained-seq2")).path("receipt");assertTrue(recovered.path("replayed").asBoolean());assertEquals(result(original),result(recovered));
        assertEquals(recovered,ok(post("/rehearsals/"+current.trialNo()+"/steps",body(second.input()))));assertEquals(before,snapshot());
    }
    @Test void trialAdminTokenWithImpersonationFlagIsRejectedBeforeHistory(){
        var p=prepare(Scenario.HAPPY_PATH,"impersonation");persist(p.input(),p.trial());var next=step(p.trial(),"impersonation-step");var before=snapshot();
        var headers=new org.springframework.http.HttpHeaders();headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);headers.setBearerAuth(jwt.generate(A,com.dining.saas.security.TokenType.ADMIN,M,true,Set.of(),true,0,0));
        for(String suffix:List.of("/rehearsals","/rehearsals/"+p.trial().trialNo(),"/requests/TRIAL_CREATE/impersonation","/requests/TRIAL_STEP/impersonation-step")){
            var response=http.exchange(java.net.URI.create(http.getRootUri()+path(S)+suffix),HttpMethod.GET,new org.springframework.http.HttpEntity<>(headers),JsonNode.class).getBody();assertEquals(2003,code(response));
        }
        for(var pair:List.of(new Object[]{"/rehearsals",body(p.input())},new Object[]{"/rehearsals/"+p.trial().trialNo()+"/steps",body(next.input())})){
            var response=http.exchange(java.net.URI.create(http.getRootUri()+path(S)+pair[0]),HttpMethod.POST,new org.springframework.http.HttpEntity<>(pair[1],headers),JsonNode.class).getBody();assertEquals(2003,code(response));
        }
        assertEquals(tree(p.trial()),ok(history(p.trial())).path("trial"));assertTrue(ok(post("/rehearsals",body(p.input()))).path("replayed").asBoolean());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"definition","event","receipt"})
    void trialRecoveryStillRejectsCorruptionInItsOwnProof(String field){
        var p=prepare(Scenario.HAPPY_PATH,"proof");persist(p.input(),p.trial());var second=step(p.trial(),"proof-step");persist(second.input(),second.trial());
        if(field.equals("definition"))jdbc.update("UPDATE shop_rehearsal SET definition_hash=REPEAT('a',64) WHERE merchant_id=?",M);
        else if(field.equals("event"))jdbc.update("UPDATE shop_rehearsal_event SET result_hash=REPEAT('a',64) WHERE merchant_id=? AND seq=2",M);
        else jdbc.update("UPDATE opening_request SET result_hash=REPEAT('a',64) WHERE merchant_id=? AND operation='TRIAL_STEP'",M);
        var before=snapshot();assertEquals(3013,code(get("/requests/TRIAL_STEP/proof-step")));assertEquals(3013,code(post("/rehearsals/"+p.trial().trialNo()+"/steps",body(second.input()))));assertEquals(before,snapshot());
    }
    @Test void trialExportNonemptyRestoreFixture()throws Exception{
        assertEquals(3418,jdbc.queryForObject("SELECT @@port",Integer.class));assertEquals("/tmp/y2-DEV-SAAS-20261108-01/mysql-data/",jdbc.queryForObject("SELECT @@datadir",String.class));assertEquals("dining_saas_opening_c0001",jdbc.queryForObject("SELECT DATABASE()",String.class));
        var intents=new ArrayList<Object>();
        for(Scenario scenario:List.of(Scenario.HAPPY_PATH,Scenario.BOTH_UNKNOWN_ONCE)){
            String key="restore-"+scenario.name();var p=prepare(scenario,key);persist(p.input(),p.trial());var first=step(p.trial(),key+"-seq2");persist(first.input(),first.trial());Trial current=first.trial();
            while(current.stage()!=Stage.COMPLETED){var next=step(current,key+"-seq"+(Long.parseLong(current.version())+1));persist(next.input(),next.trial());current=next.trial();}
            intents.add(Map.of("trialNo",current.trialNo(),"createBody",body(p.input()),"oldStepBody",body(first.input()),"oldStepResult",tree(first.trial()),"current",tree(current)));
        }
        var dump=java.nio.file.Path.of("/tmp/y2-DEV-SAAS-20261108-01/opening-c0-nonempty008.sql");assertFalse(java.nio.file.Files.exists(dump));
        var process=new ProcessBuilder("/opt/homebrew/bin/mysqldump","--no-defaults","--socket=/tmp/y2-DEV-SAAS-20261108-01/mysql.sock","-uroot","--single-transaction","--routines","--triggers","--hex-blob","dining_saas_opening_c0001").redirectOutput(dump.toFile()).start();
        String stderr=new String(process.getErrorStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,process.waitFor(),stderr);
        var meta=Map.of("database","dining_saas_opening_c0001","tenant",Long.toString(M),"actor",Long.toString(A),"otherActor",Long.toString(O),"shop",Long.toString(S),"otherShop",Long.toString(T),"intents",intents,"scope","Synthetic C0 persistence fixture; no READY or production promotion");
        java.nio.file.Files.writeString(dump.resolveSibling("opening-c0-nonempty008.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(meta),java.nio.file.StandardOpenOption.CREATE_NEW);
        System.out.println("C0_NONEMPTY_FIXTURE "+dump+" sha256="+java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(dump))));
    }
    @Test void trialIllegalQueriesAndBodyCannotReachStoredHistory(){var p=prepare(Scenario.HAPPY_PATH,"query");persist(p.input(),p.trial());var before=snapshot();for(String q:List.of("?stage=INVALID","?page=0","?pageSize=101","?page=1&page=2","?extra=1","?page=9223372036854775807&pageSize=100"))assertEquals(1000,code(get("/rehearsals"+q)));assertEquals(1000,code(get("/rehearsals/"+p.trial().trialNo()+"?x=1")));assertEquals(before,snapshot());}
}
