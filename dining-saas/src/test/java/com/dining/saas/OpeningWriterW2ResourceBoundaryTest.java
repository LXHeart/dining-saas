package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
class OpeningWriterW2ResourceBoundaryTest extends OpeningWriterW1aCases {
    @ParameterizedTest @CsvSource({"END,-1","END,0","END,1","GRACE,-1","GRACE,0","GRACE,1","FROM,-1","FROM,0","FROM,1","TO,-1","TO,0","TO,1","ZERO,-1","ZERO,0","ZERO,1"})
    void actualSourceWaitUsesCompleteFactsAtCommit(String kind,int offset)throws Exception {
        long boundary=NOW.get()+1000;NOW.set(boundary-2);
        var raw=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
        long end=kind.equals("GRACE")?boundary-1000:boundary,grace=Set.of("GRACE","ZERO").contains(kind)?boundary:boundary+100000;
        if(!Set.of("FROM","TO").contains(kind)){
            ((ObjectNode)raw.get("explicitWindow")).put("serviceEnd",end).put("graceEnd",grace);var encoded=new EntitlementSnapshotCodec().encode(raw.toString());
            jdbc.update("UPDATE merchant_subscription_revision SET service_end=?,grace_end=?,snapshot_json=?,snapshot_hash=? WHERE id=?",FixtureEntitlements.date(end),FixtureEntitlements.date(grace),encoded.json(),encoded.hash(),M);
        }else jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT','W2-SEALED-FUTURE','stored_card','TENANT','[]','{\"enabled\":false}',?,?,'ACTIVE',1,'local future boundary')",M+90,M,M,FixtureEntitlements.date(boundary),FixtureEntitlements.date(FixtureEntitlements.END));
        if(kind.equals("TO")){
            raw.putArray("capabilities");var encoded=new EntitlementSnapshotCodec().encode(raw.toString());jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",encoded.json(),encoded.hash(),M);
            jdbc.update("UPDATE merchant_entitlement_grant SET value_json='{\"enabled\":true}',valid_from=?,valid_to=? WHERE id=?",FixtureEntitlements.date(boundary-100000),FixtureEntitlements.date(boundary),M+90);
        }
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'SHOP',3,NOW(3))",M,S);var before=snapshot();
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try {
            var blocker=pool.submit(()->{var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx.execute(status->{jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='SHOP' FOR UPDATE",Long.class,M,S);held.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;});});
            assertTrue(held.await(5,TimeUnit.SECONDS));
            var response=pool.submit(()->{
                if(!Set.of("FROM","TO").contains(kind)){var b=body("UPDATE","w2-boundary");((ObjectNode)b.get("patch")).put("businessStatus",1);return send("UPDATE",b).path("code").asInt();}
                var u=new CurrentUser();u.setUserId(A);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(true);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);
                try {com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resourceCommand(writer,()->{var c=resources.begin(true);c.permit().require(null,"STORED_RECHARGE");com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resource(writer,M,S,"SHOP");resources.reserveShopCommand(c,S,2,1);jdbc.update("UPDATE shop SET name='W2 future grant',resource_version=2 WHERE id=?",S);writer.advance(M,S,"SHOP");return null;});return 0;}
                catch(BizException ex){return ex.getCode();}finally{UserContext.clear();TenantContext.clear();}
            });
            awaitSourceWait();NOW.set(boundary+offset);release.countDown();blocker.get(5,TimeUnit.SECONDS);int code=response.get(5,TimeUnit.SECONDS);
            boolean allowed=kind.equals("END")||offset<0;assertEquals(allowed?0:kind.equals("FROM")?3019:kind.equals("TO")?3013:3011,code);
            if(allowed){assertEquals(2L,version());assertEquals(Map.of("SHOP",4L),revisions(S));}
            else assertEquals(before,snapshot(),"All business, receipts and source increments must roll back");
        } finally {release.countDown();pool.shutdownNow();}
    }

    @ParameterizedTest @ValueSource(strings={"BACKWARD","NEGATIVE","OVERFLOW"})
    void invalidClockAfterActualSourceWriteRollsBackResourceIntent(String kind){
        long began=NOW.get();var before=snapshot();var hit=new AtomicBoolean();afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))NOW.set(kind.equals("BACKWARD")?began-1:kind.equals("NEGATIVE")?-1:Long.MAX_VALUE);};
        var result=send("UPDATE",body("UPDATE","invalid-time"));afterSql=null;assertTrue(hit.get());assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
    }
    @org.junit.jupiter.api.Test void firstResourceClockFailureRejectsBeforeBusinessWrite(){
        var before=snapshot();CLOCK_FAILURE=new IllegalStateException("W2_RESOURCE_CLOCK_FIRST");
        var result=send("UPDATE",body("UPDATE","first-clock"));CLOCK_FAILURE=null;
        assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"THROW","SWALLOW_AND_RECOVER"})
    void resourceClockExceptionIsStickyAfterSource(String kind){
        var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            CLOCK_FAILURE=new IllegalStateException("W2_RESOURCE_CLOCK_AFTER_SOURCE");
            if(kind.equals("SWALLOW_AND_RECOVER"))try{writer.beforeSource(()->{});fail("Must observe clock failure");}catch(BizException ex){assertEquals(3013,ex.getCode());caught.set(true);}finally{CLOCK_FAILURE=null;}
        }};
        var result=send("UPDATE",body("UPDATE","exception-clock"));afterSql=null;CLOCK_FAILURE=null;
        assertTrue(hit.get());if(kind.equals("SWALLOW_AND_RECOVER"))assertTrue(caught.get());assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());
        assertFalse(ok(send("UPDATE",body("UPDATE","exception-clock"))).path("replayed").asBoolean());
    }

    @ParameterizedTest @ValueSource(strings={"BACKWARD","NEGATIVE","MAX_PLUS_ONE","THROW"})
    void laterPermitSampleCannotBypassTheOwnerClock(String kind){
        var before=snapshot();long began=NOW.get();var hit=new AtomicBoolean();var samples=new java.util.concurrent.atomic.AtomicInteger();
        afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))CLOCK_SEQUENCE=()->{
            int n=samples.incrementAndGet();if(n==1)return began;
            if(kind.equals("THROW"))throw new IllegalStateException("W2_LATER_PERMIT_CLOCK");
            return kind.equals("BACKWARD")?began-1:kind.equals("NEGATIVE")?-1:OpeningWriterW2ClockEdgeTest.MAX_TIME+1;
        };};
        var result=send("UPDATE",body("UPDATE","later-permit-clock"));afterSql=null;CLOCK_SEQUENCE=null;
        assertTrue(hit.get());assertTrue(samples.get()>=2,"Owner's first legal sample and a later sample must both execute");
        assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
    }

    @ParameterizedTest @CsvSource({"UPDATE,BACKWARD","UPDATE,NEGATIVE","UPDATE,MAX_PLUS_ONE","UPDATE,THROW","CREATE,BACKWARD","CREATE,NEGATIVE","CREATE,MAX_PLUS_ONE","CREATE,THROW"})
    void exactPermitSamplingSiteRejectsTransientClockFault(String operation,String kind){
        var before=snapshot();long began=NOW.get();var hit=new AtomicBoolean();var badSample=new AtomicBoolean();var normalSamples=new java.util.concurrent.atomic.AtomicInteger();
        String target=operation.equals("CREATE")?"current":"recheckSealed";
        afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))CLOCK_SEQUENCE=()->{
            boolean atPermit=StackWalker.getInstance().walk(frames->frames.anyMatch(f->f.getClassName().endsWith("EntitlementAdmission$Permit")&&f.getMethodName().equals(target)));
            if(!atPermit||!badSample.compareAndSet(false,true)){normalSamples.incrementAndGet();return began;}
            if(kind.equals("THROW"))throw new IllegalStateException("W2_EXACT_PERMIT_CLOCK");
            return kind.equals("BACKWARD")?began-1:kind.equals("NEGATIVE")?-1:OpeningWriterW2ClockEdgeTest.MAX_TIME+1;
        };};
        var result=send(operation,body(operation,"exact-permit-clock"));afterSql=null;CLOCK_SEQUENCE=null;
        assertTrue(hit.get()&&badSample.get());assertTrue(normalSamples.get()>0,"A valid owner sample must precede the targeted Permit fault");
        assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
    }

}
