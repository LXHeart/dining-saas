package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.service.OpeningOnboardingTx;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Real owner/SQL tests. The controllable Clock is the only fault boundary. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2ClockEdgeTest extends OpeningWriterW2Fixture {
    // Explicit UTC instant of Shanghai 9999-12-31 23:59:59.999; independent of production MAX expression.
    static final long MAX_TIME=Instant.parse("9999-12-31T15:59:59.999Z").toEpochMilli();
    @Autowired OpeningOnboardingTx owner;
    private boolean source(String q,String op){return q.startsWith((op.equals("ONBOARD")?"INSERT INTO":"UPDATE")+" opening_source_revision");}
    @ParameterizedTest @ValueSource(strings={"ONBOARD","INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void firstClockSampleFailureRejectsBeforeBusinessWrite(String op){
        prepare(op);var before=snapshot();OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("W2_CLOCK_FIRST_SAMPLE");
        var result=send(op);OpeningWriterW1aTest.CLOCK_FAILURE=null;
        assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE name=?",Integer.class,NAME));
    }
    @ParameterizedTest @ValueSource(strings={"ONBOARD","INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void thrownClockAfterSourceRollsBackAllBusinessIncludingBootstrap(String op){
        prepare(op);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(source(q,op)&&hit.compareAndSet(false,true)){if(op.equals("ONBOARD"))captureNewTenant();OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("W2_CLOCK_AFTER_SOURCE");}};
        var result=send(op);OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;
        assertTrue(hit.get());assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());attemptedTenants.forEach(this::assertTenantAbsent);
    }
    @ParameterizedTest @ValueSource(strings={"BACKWARD","NEGATIVE","MAX_PLUS_ONE"})
    void bootstrapBadClockAfterSourceLeavesNoOrphan(String kind){
        long began=OpeningWriterW1aTest.NOW.get();var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(source(q,"ONBOARD")&&hit.compareAndSet(false,true)){captureNewTenant();OpeningWriterW1aTest.NOW.set(kind.equals("BACKWARD")?began-1:kind.equals("NEGATIVE")?-1:MAX_TIME+1);}};
        var result=send("ONBOARD");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(3013,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());assertEquals(1,attemptedTenants.size());attemptedTenants.forEach(this::assertTenantAbsent);
    }
    @ParameterizedTest @ValueSource(strings={"ONBOARD","INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void maximumRepresentableInstantRemainsValidForManagement(String op){
        prepare(op);var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(source(q,op)&&hit.compareAndSet(false,true))OpeningWriterW1aTest.NOW.set(MAX_TIME);};
        var result=ok(send(op));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());
        long tenant=op.equals("ONBOARD")?result.path("id").asLong():M;
        assertEquals(op.equals("ONBOARD")?1L:8L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,tenant));
    }
    @Test void exactOneMillisecondBeyondMaximumRejectsManagement(){
        prepare("DISABLE");var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(source(q,"DISABLE")&&hit.compareAndSet(false,true))OpeningWriterW1aTest.NOW.set(MAX_TIME+1);};
        var result=send("DISABLE");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void swallowedClockFailureStaysRejectedAfterClockRecovers(){
        prepare("DISABLE");var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(source(q,"DISABLE")&&hit.compareAndSet(false,true)){
            OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("W2_CLOCK_SWALLOWED");
            try{owner.planOpen();fail("Clock failure must be observed inside the bound owner");}catch(BizException ex){assertEquals(3013,ex.getCode());caught.set(true);}finally{OpeningWriterW1aTest.CLOCK_FAILURE=null;}
        }};
        var result=send("DISABLE");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get()&&caught.get());assertEquals(3013,result.path("code").asInt());assertEquals(before,snapshot());ok(send("DISABLE"));
    }
}
