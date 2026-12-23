package com.dining.saas;

import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.module.entitlement.service.EntitlementReader;
import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** C1 assertions use explicit source evidence, never status=1 as an opening proof. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class ShopQuotaReadTest {
    static final long M=998418100L,B=998418200L;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntitlementReader reader;
    @Autowired EntitlementSnapshotCodec codec;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager manager;
    @BeforeEach void setup(){
        clear();
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'SF_QUOTA_A','门店用量测试A',1)",M);
        FixtureEntitlements.active(jdbc,M);
    }
    @AfterEach void clear(){
        com.dining.saas.security.UserContext.clear();com.dining.saas.tenant.TenantContext.clear();
        for(long merchant:List.of(M,B)){
            jdbc.update("DELETE FROM resource_request WHERE merchant_id=?",merchant);
            jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchant);
            jdbc.update("DELETE FROM shop WHERE merchant_id=?",merchant);
            FixtureEntitlements.cleanup(jdbc,merchant);
            jdbc.update("DELETE FROM merchant WHERE id=?",merchant);
        }
    }
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return t;}
    void quota(String mode,Long limit){
        tx().execute(s->{
            jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);
            try {
                ObjectNode root=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
                var q=(ObjectNode)root.path("quotas").get(0);q.put("mode",mode);if(limit==null)q.putNull("limit");else q.put("limit",limit);
                var encoded=codec.encode(root.toString());
                jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",encoded.json(),encoded.hash(),M);
            }catch(java.io.IOException e){throw new IllegalStateException(e);}
            return null;
        });
    }
    EntitlementView.Quota shopQuota(){return reader.read(M).view().quotas().stream().filter(q->"SHOP".equals(q.resource())).findFirst().orElseThrow();}
    @Test void emptyTenantLimitedZeroIsKnownZero(){
        quota("LIMITED",0L);var q=shopQuota();
        assertAll(()->assertEquals(0L,q.used()),()->assertEquals("AVAILABLE",q.countingStatus()),()->assertEquals(0L,q.overLimit()),()->assertEquals(0L,q.limit()));
    }
    @Test void emptyTenantUnlimitedIsKnownZeroWithoutInventingLimit(){
        quota("UNLIMITED",null);var q=shopQuota();
        assertAll(()->assertEquals(0L,q.used()),()->assertEquals("AVAILABLE",q.countingStatus()),()->assertEquals(0L,q.overLimit()),()->assertNull(q.limit()));
    }
    @Test void disabledDoesNotTranslateIntoOverLimit(){
        quota("DISABLED",null);var q=shopQuota();
        assertAll(()->assertEquals(0L,q.used()),()->assertEquals("AVAILABLE",q.countingStatus()),()->assertNull(q.overLimit()),()->assertEquals("DISABLED",q.mode()));
    }

    void guarded(Runnable action){tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);action.run();return null;});}
    void shop(long id,int status,int business){jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status,created_at) VALUES(?,?,'显式测试店',?,?,'2026-11-01 08:00:00')",id,M,status,business);}
    void legacy(long shop){guarded(()->FixtureShopOpening.legacy(jdbc,M,shop,shop+1000));}
    @Test void pausedAndDisabledStillConsumeAndArchivedParentIsRetained(){
        quota("LIMITED",2L);
        shop(M+1,1,1);shop(M+2,1,0);shop(M+3,0,0);
        for(long id:List.of(M+1,M+2,M+3))legacy(id);
        var q=shopQuota();assertEquals(3L,q.used());assertEquals(1L,q.overLimit());
        guarded(()->FixtureShopOpening.archive(jdbc,M,M+2,M+2002));
        q=shopQuota();assertEquals(2L,q.used());assertEquals(0L,q.overLimit());
        // Explicit contract still refers to this archived real parent, not a foreign/deleted shop.
        guarded(()->{try{ObjectNode n=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
            ((ObjectNode)n.path("capabilities").get(0)).putObject("scope").put("mode","SHOP_SET").putArray("shopIds").add(Long.toString(M+2));
            var encoded=codec.encode(n.toString());jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",encoded.json(),encoded.hash(),M);
        }catch(Exception e){throw new IllegalStateException(e);}});
        assertEquals("ACTIVE",reader.read(M).view().serviceState());assertFalse(reader.read(M).view().reasonCodes().contains("FOREIGN_SHOP_SCOPE"));
    }
    @ParameterizedTest @ValueSource(strings={"missing","reference","tenant","revoked","hash","json","timestamp","schema","kind","emptyArtifacts","unknownField","trailingJson"})
    void badLegacyEvidenceMakesWholeTenantUnknown(String failure){
        shop(M+1,1,1);shop(M+2,0,0);legacy(M+1);legacy(M+2);
        guarded(()->{
            switch(failure){
                case "missing"->jdbc.update("DELETE FROM shop_opening_evidence WHERE id=?",M+1002);
                case "reference"->jdbc.update("UPDATE shop SET opened_reference='shop_opening_evidence:0998419102' WHERE id=?",M+2);
                case "tenant"->jdbc.update("UPDATE shop_opening_evidence SET merchant_id=? WHERE id=?",B,M+1002);
                case "revoked"->jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE id=?",M+1002);
                case "hash"->jdbc.update("UPDATE shop_opening_evidence SET evidence_hash=REPEAT('0',64) WHERE id=?",M+1002);
                case "json"->jdbc.update("UPDATE shop_opening_evidence SET evidence_json='{}',evidence_hash=SHA2('{}',256) WHERE id=?",M+1002);
                case "timestamp"->jdbc.update("UPDATE shop SET opened_at=opened_at+INTERVAL 1000 MICROSECOND WHERE id=?",M+2);
                case "schema"->jdbc.update("UPDATE shop_opening_evidence SET schema_version=2 WHERE id=?",M+1002);
                case "kind"->jdbc.update("UPDATE shop_opening_evidence SET evidence_class='GUESSED' WHERE id=?",M+1002);
                default->{String raw=jdbc.queryForObject("SELECT evidence_json FROM shop_opening_evidence WHERE id=?",String.class,M+1002);
                    try{ObjectNode n=(ObjectNode)json.readTree(raw);if(failure.equals("emptyArtifacts"))n.putArray("sourceArtifacts");if(failure.equals("unknownField"))n.put("unexpected",true);raw=n.toString();if(failure.equals("trailingJson"))raw+=" {}";
                    jdbc.update("UPDATE shop_opening_evidence SET evidence_json=?,evidence_hash=? WHERE id=?",raw,FixtureShopOpening.hash(raw),M+1002);}catch(Exception e){throw new IllegalStateException(e);}}
            }
        });
        var q=shopQuota();assertNull(q.used());assertNull(q.overLimit());assertEquals("UNAVAILABLE",q.countingStatus());
        assertTrue(reader.read(M).view().reasonCodes().contains("SHOP_SOURCE_INVALID"));
    }
    @Test void unknownShopDoesNotBecomeZeroAndDoesNotPoisonAnotherTenant(){
        shop(M+1,0,0);assertNull(shopQuota().used());
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'SF_QUOTA_B','用量测试B',1)",B);FixtureEntitlements.active(jdbc,B);
        assertEquals(0L,reader.read(B).view().quotas().get(0).used());
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",B);assertNull(reader.read(B).view().quotas().get(0).used());
    }
    @Test void knownUsageSurvivesUnconfiguredMissingAndEndedContract(){
        shop(M+1,0,0);legacy(M+1);assertEquals(1L,shopQuota().used());assertNull(shopQuota().limit());assertNull(shopQuota().overLimit());
        jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE id=?",M);assertEquals(1L,shopQuota().used());
        jdbc.update("UPDATE merchant_entitlement_guard SET current_subscription_id=NULL WHERE merchant_id=?",M);assertEquals(1L,shopQuota().used());assertEquals("UNCONFIGURED",reader.read(M).view().serviceState());
    }
    @ParameterizedTest @ValueSource(strings={"wrong","missing","null","number"})
    void trustedUsageSurvivesInvalidContractCountingPolicy(String shape){
        shop(M+1,0,0);legacy(M+1);quota("LIMITED",1L);
        guarded(()->{try {
            ObjectNode n=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
            ObjectNode q=(ObjectNode)n.path("quotas").get(0);
            switch(shape){case "wrong"->q.put("countingPolicy","GUESSED_COUNT");case "missing"->q.remove("countingPolicy");case "null"->q.putNull("countingPolicy");case "number"->q.put("countingPolicy",1);}
            var encoded=codec.encode(n.toString());
            jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",encoded.json(),encoded.hash(),M);
        }catch(Exception e){throw new IllegalStateException(e);}});
        var q=shopQuota();
        assertAll(()->assertEquals("UNCONFIGURED",q.mode()),()->assertNull(q.limit()),()->assertNull(q.overLimit()),
            ()->assertEquals(1L,q.used()),()->assertEquals("OPENED_NOT_ARCHIVED",q.countingPolicy()),()->assertEquals("AVAILABLE",q.countingStatus()));
    }
    @Test void createReceiptRetainsOriginalVersionAfterEditsAndCorruptBindingIsUnknown(){
        shop(M+1,1,0);guarded(()->FixtureShopOpening.created(jdbc,M,M+1,M+2001));assertEquals(1L,shopQuota().used());
        jdbc.update("UPDATE shop SET resource_version=9 WHERE id=?",M+1);assertEquals(1L,shopQuota().used());
        jdbc.update("UPDATE resource_request SET resource_id=? WHERE id=?",M+2,M+2001);assertNull(shopQuota().used());
    }
    @ParameterizedTest @ValueSource(strings={"missingReceipt","wrongActor","wrongTime","staleMetadata","invalidHash","invalidQuota","wrongVersion"})
    void archiveOnlyReleasesWithCompleteMatchingReceipt(String failure){
        shop(M+1,1,0);legacy(M+1);guarded(()->FixtureShopOpening.archive(jdbc,M,M+1,M+2001));assertEquals(0L,shopQuota().used());
        switch(failure){
            case "missingReceipt"->jdbc.update("DELETE FROM resource_request WHERE id=?",M+2001);
            case "wrongActor"->jdbc.update("UPDATE shop SET archived_by=1 WHERE id=?",M+1);
            case "wrongTime"->jdbc.update("UPDATE shop SET archived_at=archived_at+INTERVAL 1 SECOND WHERE id=?",M+1);
            case "staleMetadata"->jdbc.update("UPDATE shop SET archived_at=NULL WHERE id=?",M+1);
            case "invalidHash"->jdbc.update("UPDATE resource_request SET result_hash=REPEAT('0',64) WHERE id=?",M+2001);
            default->{try{ObjectNode n=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT result_json FROM resource_request WHERE id=?",String.class,M+2001));
                if(failure.equals("invalidQuota"))((ObjectNode)n.path("quota")).put("used","0");else n.put("resourceVersion","9");
                String raw=n.toString();jdbc.update("UPDATE resource_request SET result_json=?,result_hash=? WHERE id=?",raw,FixtureShopOpening.hash(raw),M+2001);
            }catch(Exception e){throw new IllegalStateException(e);}}
        }
        assertNull(shopQuota().used());assertEquals("UNAVAILABLE",shopQuota().countingStatus());
    }
    @Test void readsNeverChangeOriginalRowsOrInventEvidence(){
        shop(M+1,1,1);legacy(M+1);var before=new java.util.HashMap<String,String>();
        for(String table:List.of("shop","shop_opening_evidence","resource_request","merchant_entitlement_guard","merchant_subscription_revision","stored_account","order_payment","refund_order"))before.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id=?",M).toString());
        for(int i=0;i<3;i++)assertEquals(1L,shopQuota().used());
        before.forEach((table,rows)->assertEquals(rows,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id=?",M).toString(),table));
    }

    @Test void readerWaitsForActualGuardAndSeesCommittedSourceAndVersion()throws Exception {
        shop(M+1,1,0);ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        try {
            Future<?> writer=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);FixtureShopOpening.legacy(jdbc,M,M+1,M+1001);jdbc.update("UPDATE merchant_entitlement_guard SET version=2 WHERE merchant_id=?",M);held.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("release timeout");}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));Future<?> reading=pool.submit(()->reader.read(M));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);boolean waiting=false;
            do {Integer n=jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='merchant_entitlement_guard'",Integer.class);if(n!=null&&n>0){waiting=true;break;}Thread.sleep(10);}while(System.nanoTime()<deadline);
            assertTrue(waiting,"reader must reach an actual InnoDB guard wait");assertFalse(reading.isDone());release.countDown();writer.get(5,TimeUnit.SECONDS);
            var result=(com.dining.saas.module.entitlement.service.EntitlementEvaluator.Evaluation)reading.get(5,TimeUnit.SECONDS);assertEquals("2",result.view().entitlementVersion());assertEquals(1L,result.view().quotas().get(0).used());
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void rollbackOfSourceImportKeepsUnknownAndOriginalVersion(){
        shop(M+1,1,0);assertThrows(IllegalStateException.class,()->guarded(()->{FixtureShopOpening.legacy(jdbc,M,M+1,M+1001);jdbc.update("UPDATE merchant_entitlement_guard SET version=2 WHERE merchant_id=?",M);throw new IllegalStateException("TEST rollback");}));
        assertNull(shopQuota().used());assertEquals("1",reader.read(M).view().entitlementVersion());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_evidence WHERE merchant_id=?",Integer.class,M));
    }
}
