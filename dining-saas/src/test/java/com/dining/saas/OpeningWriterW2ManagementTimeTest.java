package com.dining.saas;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2ManagementTimeTest extends OpeningWriterW2Cases {
    static Stream<Arguments> managementTimes(){return List.of("INIT","OPEN","DISABLE","ENABLE","REJECT").stream().flatMap(op->List.of("END","GRACE").stream().flatMap(boundary->Stream.of(-1,0,1).map(offset->Arguments.of(op,boundary,offset))));}
    @ParameterizedTest @MethodSource("managementTimes")
    void administrativeCommandsRetainTheirOwnPostconditionsAcrossTime(String op,String kind,int offset){
        prepare(op);long boundary=OpeningWriterW1aTest.NOW.get()+1000;
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);
        FixtureEntitlements.active(jdbc,M,FixtureEntitlements.START,kind.equals("END")?boundary:boundary-1000,kind.equals("END")?boundary+100000:boundary);
        var contracts=jdbc.queryForList("SELECT * FROM merchant_subscription_revision WHERE merchant_id=?",M);
        var guard=jdbc.queryForList("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=?",M);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.NOW.set(boundary-2);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))OpeningWriterW1aTest.NOW.set(boundary+offset);};
        var response=ok(send(op));OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());
        int status=switch(op){case "INIT"->2;case "OPEN","ENABLE"->1;default->0;};
        assertEquals(status,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        if(op.equals("INIT")||op.equals("OPEN")){
            assertEquals(M,response.path("merchantId").asLong());assertEquals(status,response.path("merchantStatus").asInt());
            assertEquals(op.equals("INIT")?5:6,response.path("currentStep").asInt());assertEquals(6,response.path("steps").size());
        }else assertTrue(response.isNull());
        assertEquals(contracts,jdbc.queryForList("SELECT * FROM merchant_subscription_revision WHERE merchant_id=?",M));assertEquals(guard,jdbc.queryForList("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=?",M));
        assertEquals(8L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,M));
        // The source tail contract anchors at the source lock segment (capture reads precede the work by design); same anchor as the green sibling tail assertion.
        int first=-1;for(int i=0;i<OpeningWriterW1aTest.SQL.size();i++)if(OpeningWriterW1aTest.SQL.get(i).contains("opening_source_revision")&&OpeningWriterW1aTest.SQL.get(i).contains(" FOR ")){first=i;break;}assertTrue(first>=0);for(String q:OpeningWriterW1aTest.SQL.subList(first,OpeningWriterW1aTest.SQL.size()))assertTrue(q.contains("opening_source_revision"),q);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE merchant_id=?",Integer.class,M));
    }

    static Stream<Arguments> invalidClockCases(){return List.of("INIT","OPEN","DISABLE","ENABLE","REJECT").stream().flatMap(op->Stream.of("BACKWARD","NEGATIVE","OVERFLOW").map(kind->Arguments.of(op,kind)));}
    @ParameterizedTest @MethodSource("invalidClockCases")
    void invalidClockAfterActualSourceWriteCannotCreateSuccessfulManagementResult(String op,String kind){
        prepare(op);long began=OpeningWriterW1aTest.NOW.get();var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))OpeningWriterW1aTest.NOW.set(kind.equals("BACKWARD")?began-1:kind.equals("NEGATIVE")?-1:Long.MAX_VALUE);};
        var response=send(op);OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get(),"Must execute source SQL before changing clock");
        assertEquals(3013,response.path("code").asInt(),response.toString());assertEquals(before,snapshot());
    }
}
