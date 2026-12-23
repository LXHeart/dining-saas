package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** SYNTHETIC_TEST_ONLY launch, real HTTP, transaction callbacks and SQL. No actual issuance claim. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
abstract class OpeningLegacyShopCreationEntryCases extends OpeningWriterW1aFixture {
    @Override boolean useSyntheticCreationLaunch(){return false;}
    @BeforeEach void attachLegacy(){creationLaunch=OpeningCreationSyntheticLaunch.attachLegacy(creationGate,jdbc);}
    @Test void revokedWriteRecoversStrictReceiptWithoutWritePrerequisites(){
        var body=body("CREATE","legacy-replay");var first=ok(send("CREATE",body));var before=snapshot();creationLaunch.revokeWrite();SQL.clear();tracing=true;
        var result=send("CREATE",body);var get=call(HttpMethod.GET,"/admin/shop/requests/CREATE/legacy-replay",null);tracing=false;
        assertTrue(ok(result).path("replayed").asBoolean());assertEquals(first.path("completedAt"),result.path("data").path("completedAt"));
        assertEquals("SUCCEEDED",ok(get).path("state").asText());
        assertTrue(SQL.stream().noneMatch(q->q.contains(" FOR ")||q.contains("merchant_entitlement_guard")||q.contains("merchant_subscription")||q.contains("opening_source")||q.contains("shop_rehearsal")||q.contains("opening_coverage")||q.contains("information_schema")||q.startsWith("INSERT")||q.startsWith("UPDATE")||q.startsWith("DELETE")),SQL.toString());
        assertEquals(before,snapshot());
    }
    @Test void revokedWriteMissCannotCreate(){var before=snapshot();creationLaunch.revokeWrite();assertEquals(3013,send("CREATE",body("CREATE","missing")).path("code").asInt());assertEquals(before,snapshot());}
    @Test void payloadConflictPrecedesRevokedWrite(){var b=body("CREATE","conflict");ok(send("CREATE",b));creationLaunch.revokeWrite();b.put("name","另一个名字");assertEquals(3014,send("CREATE",b).path("code").asInt());}
    @Test void historyRevocationPreventsReceiptReadEvenWithWrite(){
        creationLaunch.revokeHistory();var before=snapshot();SQL.clear();tracing=true;var r=send("CREATE",body("CREATE","no-history"));tracing=false;
        assertEquals(3013,r.path("code").asInt());assertTrue(SQL.stream().noneMatch(q->q.startsWith("SELECT * FROM resource_request")),SQL.toString());assertEquals(before,snapshot());
    }
    @Test void scopeDenialPrecedesHistoryRevocation(){creationLaunch.revokeHistory();jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);assertEquals(2003,send("CREATE",body("CREATE","scope")).path("code").asInt());}
    @ParameterizedTest @ValueSource(strings={"GUARD","AUDIT","COMMIT"})
    void revocationThroughLastLegacyCommitSqlRollsBack(String stage){
        var before=snapshot();var hit=new AtomicBoolean();afterSql=q->{
            boolean target=stage.equals("GUARD")?q.startsWith("UPDATE merchant_entitlement_guard"):
                    stage.equals("AUDIT")?q.startsWith("INSERT INTO admin_operation_log"):
                    q.startsWith("SELECT resource_version FROM shop")&&!TransactionSynchronizationManager.isCurrentTransactionReadOnly();
            if(target&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();
        };
        var result=send("CREATE",body("CREATE","revocation-"+stage));afterSql=null;
        assertAll(()->assertTrue(hit.get(),"target SQL was not reached"),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
    }
    @Test void swallowedNestedWriterCannotCommitLegacyCreation(){
        var before=snapshot();var hit=new AtomicBoolean();afterSql=q->{if(q.startsWith("INSERT INTO resource_request")&&hit.compareAndSet(false,true)){try{com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resourceCommand(writer,()->null);}catch(IllegalStateException expected){}}};
        var result=send("CREATE",body("CREATE","nested"));afterSql=null;
        assertTrue(hit.get());assertNotEquals(0,result.path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void helperInSuspendedTransactionPoisonsOriginalCreation(){
        var before=snapshot();var hit=new AtomicBoolean();var rejected=new AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO resource_request")&&hit.compareAndSet(false,true)){
            var other=new TransactionTemplate(manager);other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);other.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            try{other.execute(tx->ReflectionTestUtils.invokeMethod(writer,"insertNewShop"));}catch(RuntimeException expected){rejected.set(true);}
        }};
        var result=send("CREATE",body("CREATE","suspended-helper"));afterSql=null;
        assertTrue(hit.get());assertTrue(rejected.get());assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
    }
    @Test void concurrentSameKeyReturnsOneReceiptAndOneBusinessEffect()throws Exception{
        var bothRead=new CountDownLatch(2);var threads=ConcurrentHashMap.<Thread>newKeySet();
        afterSql=q->{if(q.startsWith("SELECT * FROM resource_request")&&TransactionSynchronizationManager.isCurrentTransactionReadOnly()&&threads.add(Thread.currentThread())){
            bothRead.countDown();try{assertTrue(bothRead.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}
        }};
        var pool=Executors.newFixedThreadPool(2);var body=body("CREATE","same-key");
        try{
            var a=pool.submit(()->send("CREATE",body));var b=pool.submit(()->send("CREATE",body));var first=ok(a.get(15,TimeUnit.SECONDS));var second=ok(b.get(15,TimeUnit.SECONDS));
            assertEquals(first.path("shopId"),second.path("shopId"));assertNotEquals(first.path("replayed"),second.path("replayed"));
            assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=? AND request_id='same-key'",Long.class,M));
            assertEquals(3L,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Long.class,M));
        }finally{afterSql=null;pool.shutdownNow();}
    }
    @Test void damagedReceiptDoesNotFallThroughToNewWrite(){
        var b=body("CREATE","bad-receipt");ok(send("CREATE",b));jdbc.update("UPDATE resource_request SET result_hash=REPEAT('0',64) WHERE merchant_id=? AND request_id='bad-receipt'",M);
        var before=snapshot();assertEquals(3013,send("CREATE",b).path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void historySqlFailureDoesNotBecomeMiss(){
        var before=snapshot();var hit=new AtomicBoolean();afterSql=q->{if(q.startsWith("SELECT * FROM resource_request")&&hit.compareAndSet(false,true))throw new IllegalStateException("SYNTHETIC_TEST_ONLY history SQL failure");};
        SQL.clear();tracing=true;var r=send("CREATE",body("CREATE","failed-read"));tracing=false;afterSql=null;
        assertTrue(hit.get());assertNotEquals(0,r.path("code").asInt());assertTrue(SQL.stream().noneMatch(q->q.startsWith("INSERT")||q.startsWith("UPDATE")),SQL.toString());assertEquals(before,snapshot());
    }
    @Test void historyHelperMisusedDuringWriteIsStickyEvenWhenCaught(){
        var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO resource_request")&&hit.compareAndSet(false,true)){
            try{ReflectionTestUtils.invokeMethod(writer,"authorizeCreationHistory");}
            catch(com.dining.saas.common.BizException expected){assertEquals(3013,expected.getCode());caught.set(true);}
        }};
        var result=send("CREATE",body("CREATE","wrong-helper"));afterSql=null;
        assertAll(()->assertTrue(hit.get()),()->assertTrue(caught.get()),()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()));
    }
    @Test void profileOnlyLaunchCannotCreateOrRevokeProfileLease(){
        creationLaunch.close();creationLaunch=null;
        try(var profile=com.dining.saas.module.merchant.service.OpeningProfileSyntheticLaunch.attach(creationGate,jdbc)){
            var before=snapshot();SQL.clear();tracing=true;var result=send("CREATE",body("CREATE","profile-only"));tracing=false;
            assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());
            assertTrue(SQL.stream().noneMatch(q->q.startsWith("INSERT")||q.startsWith("UPDATE")||q.startsWith("DELETE")),SQL.toString());
            assertNotNull(ReflectionTestUtils.invokeMethod(creationGate,"requireNewIntent","OpeningProfileService.save"));
        }
    }
}

class OpeningLegacyShopCreationEntryTest extends OpeningLegacyShopCreationEntryCases {
    @Test void explicitLegacyPermitCreatesWithoutPlanOrSource(){
        SQL.clear();tracing=true;var result=send("CREATE",body("CREATE","legacy-permitted"));tracing=false;
        assertFalse(ok(result).path("replayed").asBoolean());
        assertTrue(SQL.stream().noneMatch(q->q.contains("opening_source_revision")||q.contains("shop_rehearsal")||q.contains("opening_coverage")||q.contains("information_schema")),SQL.toString());
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
class OpeningTrackedShopCreationEntryTest extends OpeningLegacyShopCreationEntryCases {
    @BeforeEach @Override void attachLegacy(){creationLaunch=OpeningCreationSyntheticLaunch.attach(creationGate,jdbc);}
    @Test void explicitTrackedPermitCreatesAndAdvancesOnlyCreationDomains(){
        SQL.clear();tracing=true;var result=send("CREATE",body("CREATE","tracked-permitted"));tracing=false;
        var receipt=ok(result);assertFalse(receipt.path("replayed").asBoolean());long shop=receipt.path("shopId").asLong();
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE id=? AND merchant_id=?",Integer.class,shop,M));
        assertEquals(java.util.Map.of("SHOP",1L,"CALENDAR",1L),revisions(shop));
        assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND scope_id=? AND domain='SERVICE'",Long.class,M,M));
        assertTrue(revisions(S).isEmpty());assertTrue(revisions(T).isEmpty());
        assertTrue(SQL.stream().anyMatch(q->q.startsWith("INSERT INTO shop")),SQL.toString());
    }
    @Test void rejectionDuringCommandRegistrationDoesNotPoisonNextTransaction(){
        FixtureActors.admin(jdbc,M,A);var input=com.dining.saas.module.merchant.dto.ShopResourceInput.parse(body("CREATE","registration-retry").toString(),"CREATE",null);
        var before=snapshot();var hit=new AtomicBoolean();Object markerKey=ReflectionTestUtils.getField(resources,"commandKey");
        try{
            afterSql=q->{if(q.startsWith("UPDATE merchant_entitlement_guard")&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();};
            var error=assertThrows(com.dining.saas.common.BizException.class,()->shops.create(input));afterSql=null;
            boolean leaked=TransactionSynchronizationManager.hasResource(markerKey);var afterRejected=snapshot();
            creationLaunch.close();creationLaunch=OpeningCreationSyntheticLaunch.attach(creationGate,jdbc);
            assertAll(()->assertTrue(hit.get()),()->assertEquals(3013,error.getCode()),()->assertEquals(before,afterRejected),
                    ()->assertFalse(leaked,"Command marker survived the rolled-back transaction"),
                    ()->assertFalse(assertDoesNotThrow(()->shops.create(input)).path("replayed").asBoolean()));
        }finally{
            afterSql=null;
            // Test cleanup occurs only after recording the leak and asserting real retry behavior.
            if(TransactionSynchronizationManager.hasResource(markerKey))TransactionSynchronizationManager.unbindResource(markerKey);
        }
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningLegacyTenantCreationEntryTest extends OpeningWriterW2Fixture {
    @org.springframework.beans.factory.annotation.Autowired org.springframework.transaction.PlatformTransactionManager manager;
    @org.springframework.beans.factory.annotation.Autowired com.dining.saas.module.merchant.service.OpeningOnboardingTx onboarding;
    @Override boolean useSyntheticCreationLaunch(){return false;}
    @BeforeEach void attachLegacy(){creationLaunch=OpeningCreationSyntheticLaunch.attachLegacy(creationGate,jdbc);}
    @Test void explicitLegacyPermitCreatesDraftWithoutSource(){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;var result=send("ONBOARD");OpeningWriterW1aTest.tracing=false;
        assertEquals(2,ok(result).path("status").asInt());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")||q.contains("shop_rehearsal")||q.contains("opening_coverage")||q.contains("information_schema")),OpeningWriterW1aTest.SQL.toString());
    }
    @Test void noRequestIdCannotUseHistoryAfterWriteRevoked(){var before=snapshot();creationLaunch.revokeWrite();assertEquals(3013,send("ONBOARD").path("code").asInt());assertEquals(before,snapshot());}
    @Test void revocationAfterActualAuditRollsBackDraft(){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();};
        var result=send("ONBOARD");OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
    }
    @Test void helperInSuspendedTransactionPoisonsOriginalDraft(){
        var before=snapshot();var hit=new AtomicBoolean();var rejected=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{
            if(q.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true)){
                var other=new TransactionTemplate(manager);other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);other.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                try{other.execute(tx->onboarding.initializeNewMerchantGuard(M));}catch(RuntimeException expected){rejected.set(true);}
            }
        };
        var result=send("ONBOARD");OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertTrue(rejected.get());assertNotEquals(0,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
    }
    @Test void profileOnlyLaunchCannotCreateDraft(){
        creationLaunch.close();creationLaunch=null;
        try(var profile=com.dining.saas.module.merchant.service.OpeningProfileSyntheticLaunch.attach(creationGate,jdbc)){
            var before=snapshot();assertEquals(3013,send("ONBOARD").path("code").asInt());assertEquals(before,snapshot());
            assertNotNull(ReflectionTestUtils.invokeMethod(creationGate,"requireNewIntent","OpeningProfileService.save"));
        }
    }
}
