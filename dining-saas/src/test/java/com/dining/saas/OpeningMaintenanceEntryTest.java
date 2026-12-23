package com.dining.saas;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/** Actual HTTP and SQL; missing launch must reject maintenance before the first DML. */
abstract class OpeningMaintenanceGateCases extends OpeningWriterW1aFixture {
    @Override boolean useSyntheticCreationLaunch(){return false;}
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void missingLaunchRejectsBeforeFirstMaintenanceWrite(String operation){
        prepare(operation);var input=body(operation,"maintenance-no-launch");var before=snapshot();
        SQL.clear();tracing=true;var result=send(operation,input);tracing=false;
        assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),
                ()->assertEquals(before,snapshot()),
                ()->assertTrue(SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),SQL.toString()));
    }
}

class OpeningMaintenanceGateTest extends OpeningMaintenanceGateCases {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningLegacyMaintenanceGateTest extends OpeningMaintenanceGateCases {}

/** W1A-TEST-002 (T-RESUME-W1A-20261112 independent QA): explicit tracked w1a=true variant of the maintenance gate.
 * Adds only an annotated variant; assertions are inherited verbatim from OpeningMaintenanceGateTest. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
class OpeningTrackedMaintenanceGateTest extends OpeningMaintenanceGateCases {}

/** Synthetic launch only; actual services, HTTP, driver, transactions and full tenant snapshots. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
abstract class OpeningLegacyMaintenanceEntryCases extends OpeningWriterW1aFixture {
    @Override boolean useSyntheticCreationLaunch(){return false;}
    boolean tracked(){return false;}
    @org.junit.jupiter.api.BeforeEach void attachMaintenance(){creationLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(creationGate,jdbc);}
    com.fasterxml.jackson.databind.JsonNode request(String operation,String key){
        return call(org.springframework.http.HttpMethod.GET,operation.equals("CALENDAR")?"/admin/shop/"+S+"/calendar/requests/"+key:"/admin/shop/requests/"+operation+"/"+key,null);
    }
    com.fasterxml.jackson.databind.JsonNode direct(String operation,com.fasterxml.jackson.databind.node.ObjectNode body){
        if(operation.equals("CALENDAR"))return calendars.save(S,com.dining.saas.module.merchant.dto.ShopCalendarInput.parse(body.toString(),false,null));
        var input=com.dining.saas.module.merchant.dto.ShopResourceInput.parse(body.toString(),operation,null);
        return switch(operation){case "UPDATE"->shops.update(S,input);case "HOURS"->shops.saveHours(S,input);case "ARCHIVE"->shops.archive(S,input);default->shops.restore(S,input);};
    }
    static boolean historyForbidden(String sql){
        return sql.contains(" FOR ")||sql.contains("merchant_entitlement_guard")||sql.contains("merchant_subscription")||sql.contains("opening_source")
                ||sql.contains("opening_coverage")||sql.contains("shop_rehearsal")||sql.contains("information_schema")
                ||sql.startsWith("INSERT ")||sql.startsWith("UPDATE ")||sql.startsWith("DELETE ");
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void permitRunsTheActualCommandAndTracksOnlyWhenEnabled(String operation){
        prepare(operation);var b=body(operation,"permitted");SQL.clear();tracing=true;var result=send(operation,b);tracing=false;
        assertFalse(ok(result).path("replayed").asBoolean());
        if(tracked()){var expected=new java.util.TreeMap<String,Long>();domains(operation).forEach(d->expected.put(d,1L));assertEquals(expected,revisions(S));}
        else assertTrue(SQL.stream().noneMatch(q->q.contains("opening_source")||q.contains("opening_coverage")||q.contains("shop_rehearsal")||q.contains("information_schema")),SQL.toString());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void revokedWriteStillRecoversPostAndGetWithoutNewWritePrerequisites(String operation){
        prepare(operation);var b=body(operation,"recover");var first=ok(send(operation,b));
        // Current versions and entitlement facts no longer match this old command; recovery must not require them.
        jdbc.update("UPDATE shop SET resource_version=999 WHERE id=?",S);
        jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);
        var before=snapshot();creationLaunch.revokeWrite();SQL.clear();tracing=true;
        var replay=send(operation,b);var get=request(operation,"recover");tracing=false;
        assertTrue(ok(replay).path("replayed").asBoolean());assertEquals(first.path("completedAt"),replay.path("data").path("completedAt"));
        assertEquals("SUCCEEDED",ok(get).path("state").asText());assertTrue(SQL.stream().noneMatch(OpeningLegacyMaintenanceEntryTest::historyForbidden),SQL.toString());
        FixtureActors.admin(jdbc,M,A);CLOCK_FAILURE=new IllegalStateException("new-write-clock-unavailable");
        try{assertTrue(direct(operation,b).path("replayed").asBoolean());}finally{CLOCK_FAILURE=null;}
        assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void revokedWriteMissCannotStartMaintenance(String operation){
        prepare(operation);var b=body(operation,"missing");var before=snapshot();creationLaunch.revokeWrite();
        SQL.clear();tracing=true;var result=send(operation,b);var get=request(operation,"missing");tracing=false;
        assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals("NOT_FOUND",ok(get).path("state").asText());
        assertTrue(SQL.stream().noneMatch(OpeningLegacyMaintenanceEntryTest::historyForbidden),SQL.toString());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void changedPayloadConflictsBeforeRevokedWrite(String operation){
        prepare(operation);var b=body(operation,"payload");ok(send(operation,b));var before=snapshot();creationLaunch.revokeWrite();b.put("reason","changed");
        assertEquals(3014,send(operation,b).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void historyRevocationStopsBeforeReceiptButCurrentScopeDenialWins(String operation){
        prepare(operation);var b=body(operation,"history-revoked");creationLaunch.revokeHistory();var before=snapshot();
        SQL.clear();tracing=true;var result=send(operation,b);tracing=false;
        assertEquals(3013,result.path("code").asInt());assertTrue(SQL.stream().noneMatch(q->q.startsWith("SELECT * FROM resource_request")||q.startsWith("SELECT * FROM shop_calendar_request")),SQL.toString());assertEquals(before,snapshot());
        jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
        assertEquals(2003,send(operation,b).path("code").asInt());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","CALENDAR"})
    void currentSetScopeCanMaintainAndRecoverItsActualParent(String operation){
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+90,M,A,S);
        var b=body(operation,"set-scope");ok(send(operation,b));creationLaunch.revokeWrite();assertTrue(ok(send(operation,b)).path("replayed").asBoolean());
        assertEquals("SUCCEEDED",ok(request(operation,"set-scope")).path("state").asText());
        jdbc.update("DELETE FROM admin_user_shop WHERE id=?",M+90);assertEquals(2003,send(operation,b).path("code").asInt());
        assertEquals(2003,request(operation,"set-scope").path("code").asInt());
    }
    @ParameterizedTest @ValueSource(strings={"ARCHIVE","RESTORE"})
    void lifecycleAlwaysRequiresAllScope(String operation){
        prepare(operation);var original=body(operation,"all-scope");ok(send(operation,original));
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+90,M,A,S);
        var before=snapshot();assertEquals(2003,send(operation,original).path("code").asInt());assertEquals(2003,request(operation,"all-scope").path("code").asInt());
        assertEquals("NOT_FOUND",ok(request(operation,"missing")).path("state").asText());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void revokeAfterRealAuditRollsBackAndFreshLaunchCanRetry(String operation){
        prepare(operation);var b=body(operation,"audit-revocation");var before=snapshot();var hit=new java.util.concurrent.atomic.AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();};
        var result=send(operation,b);afterSql=null;
        assertAll(()->assertTrue(hit.get()),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
        creationLaunch.close();creationLaunch=tracked()?com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(creationGate,jdbc):com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(creationGate,jdbc);
        assertFalse(ok(send(operation,b)).path("replayed").asBoolean());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void creationHelperCannotBorrowMaintenanceOwnerEvenWhenCaught(String operation){
        prepare(operation);var b=body(operation,"creation-helper");var before=snapshot();var hit=new java.util.concurrent.atomic.AtomicBoolean();var caught=new java.util.concurrent.atomic.AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            try{org.springframework.test.util.ReflectionTestUtils.invokeMethod(writer,"insertNewShop");}catch(com.dining.saas.common.BizException e){assertEquals(3013,e.getCode());caught.set(true);}
        }};
        var result=send(operation,b);afterSql=null;assertAll(()->assertTrue(hit.get()),()->assertTrue(caught.get()),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void sameKeyConcurrencyRecoversOneEffectAfterWriteRollback(String operation)throws Exception{
        prepare(operation);var b=body(operation,"concurrent");long beforeVersion=version();
        var bothRead=new java.util.concurrent.CountDownLatch(2);var threads=java.util.concurrent.ConcurrentHashMap.<Thread>newKeySet();
        afterSql=q->{if((q.startsWith("SELECT * FROM resource_request")||q.startsWith("SELECT * FROM shop_calendar_request"))
                &&org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()&&threads.add(Thread.currentThread())){
            bothRead.countDown();try{assertTrue(bothRead.await(8,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}
        }};
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            var a=pool.submit(()->send(operation,b));var c=pool.submit(()->send(operation,b));var first=ok(a.get(15,java.util.concurrent.TimeUnit.SECONDS));var second=ok(c.get(15,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(first.path("completedAt"),second.path("completedAt"));assertNotEquals(first.path("replayed"),second.path("replayed"));assertEquals(beforeVersion+1,version());
            assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM "+(operation.equals("CALENDAR")?"shop_calendar_request":"resource_request")+" WHERE merchant_id=? AND request_id='concurrent'",Long.class,M));
        }finally{afterSql=null;pool.shutdownNow();}
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void invalidReceiptNeverFallsThroughToNewWrite(String operation){
        prepare(operation);var b=body(operation,"damaged");ok(send(operation,b));
        jdbc.update("UPDATE "+(operation.equals("CALENDAR")?"shop_calendar_request":"resource_request")+" SET result_hash=REPEAT('0',64) WHERE merchant_id=? AND request_id='damaged'",M);
        var before=snapshot();assertEquals(3013,send(operation,b).path("code").asInt());assertEquals(3013,request(operation,"damaged").path("code").asInt());assertEquals(before,snapshot());
    }
    @org.junit.jupiter.api.Test void typedResourceInputIsCopiedBeforeFirstHistoryQuery(){
        FixtureActors.admin(jdbc,M,A);var b=body("UPDATE","input-copy");((com.fasterxml.jackson.databind.node.ObjectNode)b.get("patch")).put("name","冻结输入");
        var input=com.dining.saas.module.merchant.dto.ShopResourceInput.parse(b.toString(),"UPDATE",null);var hit=new java.util.concurrent.atomic.AtomicBoolean();
        afterSql=q->{if(q.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))((com.fasterxml.jackson.databind.node.ObjectNode)input.input().get("patch")).put("name","调用方后来改名");};
        assertFalse(shops.update(S,input).path("replayed").asBoolean());afterSql=null;assertTrue(hit.get());
        assertEquals("冻结输入",jdbc.queryForObject("SELECT name FROM shop WHERE id=?",String.class,S));assertTrue(direct("UPDATE",b).path("replayed").asBoolean());
    }
    @ParameterizedTest @ValueSource(strings={"RULES","AT","VERSION","REASON"})
    void forgedCalendarRecordCannotSkipStrictSaveParser(String fault){
        FixtureActors.admin(jdbc,M,A);var valid=com.dining.saas.module.merchant.dto.ShopCalendarInput.parse(body("CALENDAR","forged").toString(),false,null);
        var validation=fault.equals("RULES")?new com.dining.saas.module.store.service.ShopCalendarRules.Validation(new com.dining.saas.module.store.service.ShopCalendarRules.Calendar(java.util.Map.of(),java.util.Map.of()),java.util.List.of()):valid.validation();
        var forged=new com.dining.saas.module.merchant.dto.ShopCalendarInput(valid.requestId(),fault.equals("VERSION")?-1:valid.expectedResourceVersion(),valid.expectedCalendarVersion(),fault.equals("REASON")?" ":valid.reason(),validation,fault.equals("AT")?java.time.Instant.EPOCH:null);
        var before=snapshot();SQL.clear();tracing=true;var error=assertThrows(com.dining.saas.common.BizException.class,()->calendars.save(S,forged));tracing=false;
        assertEquals(1000,error.getCode());assertTrue(SQL.isEmpty(),SQL.toString());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void revocationAfterLastBusinessCheckStillRollsBack(String operation){
        prepare(operation);var b=body(operation,"last-business-check");var before=snapshot();var audited=new java.util.concurrent.atomic.AtomicBoolean();var hit=new java.util.concurrent.atomic.AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log"))audited.set(true);
            if(audited.get()&&q.startsWith("SELECT resource_version FROM shop")&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();};
        var result=send(operation,b);afterSql=null;assertAll(()->assertTrue(hit.get()),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void historySqlFailureCannotBecomeMiss(String operation){
        prepare(operation);var b=body(operation,"read-failure");var before=snapshot();var hit=new java.util.concurrent.atomic.AtomicBoolean();
        afterSql=q->{if((q.startsWith("SELECT * FROM resource_request")||q.startsWith("SELECT * FROM shop_calendar_request"))&&hit.compareAndSet(false,true))throw new IllegalStateException("history-read-failure");};
        SQL.clear();tracing=true;var result=send(operation,b);tracing=false;afterSql=null;
        assertTrue(hit.get());assertNotEquals(0,result.path("code").asInt());assertTrue(SQL.stream().noneMatch(OpeningLegacyMaintenanceEntryTest::historyForbidden),SQL.toString());assertEquals(before,snapshot());
    }
    @org.junit.jupiter.api.Test void unownedHelpersRejectInsteadOfTakingFalseEarlyReturn(){
        assertThrows(com.dining.saas.common.BizException.class,()->com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resource(writer,M,S,"SHOP"));
        assertThrows(com.dining.saas.common.BizException.class,()->writer.advance(M,S,"SHOP"));
        assertThrows(com.dining.saas.common.BizException.class,()->writer.beforeSource(()->fail("Unowned callback executed")));
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void receiptCommittedAfterFirstMissUsesExistingRecoveryProtocol(String operation){
        prepare(operation);var b=body(operation,"appearing-receipt");long beforeVersion=version();
        var hit=new java.util.concurrent.atomic.AtomicBoolean();var winner=new java.util.concurrent.atomic.AtomicReference<com.fasterxml.jackson.databind.JsonNode>();
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        afterSql=q->{if((q.startsWith("SELECT * FROM resource_request")||q.startsWith("SELECT * FROM shop_calendar_request"))
                &&org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()&&hit.compareAndSet(false,true)){
            try{winner.set(pool.submit(()->send(operation,b)).get(15,java.util.concurrent.TimeUnit.SECONDS));}
            catch(Exception e){throw new IllegalStateException(e);}
        }};
        try{
            var follower=send(operation,b);assertTrue(hit.get());var committed=ok(winner.get());var recovered=ok(follower);
            assertFalse(committed.path("replayed").asBoolean());assertTrue(recovered.path("replayed").asBoolean());
            assertEquals(committed.path("shopId"),recovered.path("shopId"));assertEquals(committed.path("completedAt"),recovered.path("completedAt"));
            if(operation.equals("CREATE"))assertEquals(3L,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Long.class,M));else assertEquals(beforeVersion+1,version());
            assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM "+(operation.equals("CALENDAR")?"shop_calendar_request":"resource_request")+" WHERE merchant_id=? AND request_id='appearing-receipt'",Long.class,M));
        }finally{afterSql=null;pool.shutdownNow();}
    }
    @ParameterizedTest @ValueSource(strings={"CLOCK","PARTICIPANT","COMMIT"})
    void missingTrackedStateDuringSuspensionIsSticky(String helper){missingState(helper,true);}
    void missingState(String helper,boolean suspend){
        FixtureActors.admin(jdbc,M,A);var b=body("UPDATE","missing-state");var before=snapshot();
        var hit=new java.util.concurrent.atomic.AtomicBoolean();var caught=new java.util.concurrent.atomic.AtomicBoolean();
        Runnable misuse=()->{switch(helper){case "CLOCK"->writer.checkedTime();case "PARTICIPANT"->writer.participant(M,()->{},()->{});default->writer.atCommit(()->{});}};
        afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            try{
                if(suspend){var other=new org.springframework.transaction.support.TransactionTemplate(manager);other.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);other.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);other.executeWithoutResult(tx->misuse.run());}
                else misuse.run();
            }catch(IllegalStateException expected){caught.set(true);}
        }};
        var failure=new java.util.concurrent.atomic.AtomicReference<RuntimeException>();
        try{direct("UPDATE",b);}catch(RuntimeException e){failure.set(e);}finally{afterSql=null;}
        assertAll(()->assertTrue(hit.get()),()->assertTrue(caught.get()),()->assertNotNull(failure.get(),"Caught helper failure must poison its original owner"),()->assertEquals(before,snapshot()));
        assertFalse(direct("UPDATE",b).path("replayed").asBoolean(),"Same thread must recover after completion cleanup");
    }
}

class OpeningLegacyMaintenanceEntryTest extends OpeningLegacyMaintenanceEntryCases {
    @ParameterizedTest @ValueSource(strings={"CLOCK","PARTICIPANT","COMMIT"})
    void missingTrackedStateMisuseInFalseCommandIsSticky(String helper){missingState(helper,false);}
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
class OpeningTrackedMaintenanceEntryTest extends OpeningLegacyMaintenanceEntryCases {
    @Override boolean tracked(){return true;}
    @org.junit.jupiter.api.BeforeEach @Override void attachMaintenance(){creationLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(creationGate,jdbc);}
    @org.junit.jupiter.api.Test void duplicateTrackedParticipantPoisonsActualOwner(){missingState("PARTICIPANT",false);}
    @ParameterizedTest @ValueSource(strings={"CLOCK","COMMIT"})
    void validTrackedHelperDuringBusinessRetainsOwnerAndCommits(String helper){
        FixtureActors.admin(jdbc,M,A);var b=body("UPDATE","valid-tracked-helper");long beforeVersion=version();
        var hit=new java.util.concurrent.atomic.AtomicBoolean();var checked=new java.util.concurrent.atomic.AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            if(helper.equals("CLOCK")){assertEquals(NOW.get(),writer.checkedTime());checked.set(true);}
            else writer.atCommit(()->{assertTrue(writer.active());checked.set(true);});
        }};
        try{assertFalse(direct("UPDATE",b).path("replayed").asBoolean());}finally{afterSql=null;}
        assertTrue(hit.get(),"actual audit DML must be reached");assertTrue(checked.get(),"helper callback must execute");
        assertEquals(beforeVersion+1,version());assertEquals(java.util.Map.of("SHOP",1L),revisions(S));
        assertTrue(direct("UPDATE",b).path("replayed").asBoolean());assertEquals(beforeVersion+1,version());
    }
}
