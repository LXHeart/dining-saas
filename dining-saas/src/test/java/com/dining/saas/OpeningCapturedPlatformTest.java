package com.dining.saas;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic LEGACY database: real HTTP/SQL, full rollback and capture timing. No production permit. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=true",
        "dining.opening.writer-w1c-enabled=true","dining.opening.writer-w2-enabled=true","dining.opening.writer-w3-enabled=true"})
class OpeningCapturedPlatformTest extends OpeningWriterW2Fixture {
    @ParameterizedTest @CsvSource({"INIT,missing","INIT,time","INIT,revision","OPEN,missing","OPEN,time","OPEN,revision",
            "DISABLE,missing","DISABLE,time","DISABLE,revision","ENABLE,missing","ENABLE,time","ENABLE,revision",
            "REJECT,missing","REJECT,time","REJECT,revision"})
    void platformCapturePrecedesActualFirstBusinessWrite(String op,String drift){
        prepare(op);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(isDml(sql)&&!sql.contains("opening_source_revision")&&hit.compareAndSet(false,true)){
            switch(drift){
                case "missing"->jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",M);
                case "time"->jdbc.update("UPDATE opening_source_revision SET updated_at=TIMESTAMPADD(MICROSECOND,1000,updated_at) WHERE merchant_id=? AND domain='SERVICE'",M);
                default->jdbc.update("UPDATE opening_source_revision SET revision=revision+1 WHERE merchant_id=? AND domain='SERVICE'",M);
            }
        }};
        var response=send(op);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"Actual first business DML was reached");
        assertAll(()->assertEquals(drift.equals("revision")?3014:3013,response.path("code").asInt(),response.toString()),()->assertEquals(before,snapshot()));
    }
    @Test void newTenantCapturesBothDomainsBeforeActualParentInsert(){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;var result=ok(send("ONBOARD"));OpeningWriterW1aTest.tracing=false;
        long tenant=result.path("id").asLong();assertTrue(tenant>0);
        int parent=-1;var sql=OpeningWriterW1aTest.SQL;
        for(int i=0;i<sql.size();i++)if(sql.get(i).startsWith("INSERT INTO merchant ")||sql.get(i).startsWith("INSERT INTO merchant(")){parent=i;break;}
        assertTrue(parent>=0);
        assertEquals(2,sql.subList(0,parent).stream().filter(q->q.startsWith("SELECT revision,updated_at ")&&q.contains("FROM opening_source_revision")&&!q.contains(" FOR ")).count());
        assertEquals(List.of("SERVICE","STAFF"),sources(tenant).stream().map(r->r.get("domain")).toList());
    }
    private void initializeExistingDefaults(){
        long shop=M+50;jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'平台捕获店',1,0)",shop,M);
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',11,NOW(3)),(?,'SHOP',?,'MENU',13,NOW(3))",M,shop,M,shop);
        ok(send("INIT"));jdbc.update("DELETE FROM member_level_config WHERE merchant_id=?",M);
    }
    @ParameterizedTest @ValueSource(strings={"STAFF","TABLE","MENU"})
    void unchangedEnabledDomainIsStillCapturedBeforeDefaultLevelInsert(String domain){
        initializeExistingDefaults();var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO member_level_config")&&hit.compareAndSet(false,true))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain=?",M,domain);};
        var response=send("INIT");OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertAll(()->assertEquals(3013,response.path("code").asInt(),response.toString()),()->assertEquals(before,snapshot()));
    }
    @Test void unchangedEnabledDomainsAreFencedWithoutAdvancing(){
        initializeExistingDefaults();var before=sources(M);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ok(send("INIT"));OpeningWriterW1aTest.tracing=false;
        var after=sources(M);for(int i=0;i<before.size();i++){var expected=new HashMap<>(before.get(i));if(expected.get("domain").equals("SERVICE"))expected.put("revision",((Number)expected.get("revision")).longValue()+1);assertEquals(expected,after.get(i));}
        var sourceLocks=OpeningWriterW1aTest.SQL.stream().filter(q->q.contains("opening_source_revision")&&q.contains(" FOR ")).toList();
        assertEquals(4,sourceLocks.size());assertEquals(3,sourceLocks.stream().filter(q->q.contains(" FOR SHARE")).count());
    }
    @Test void openCapturesServiceWithoutStaffTableOrMenu(){
        prepare("OPEN");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send("OPEN"));OpeningWriterW1aTest.tracing=false;
        var sql=OpeningWriterW1aTest.SQL;int firstDml=0;while(firstDml<sql.size()&&!isDml(sql.get(firstDml)))firstDml++;
        assertEquals(1,sql.subList(0,firstDml).stream().filter(q->q.startsWith("SELECT revision,updated_at ")&&q.contains("FROM opening_source_revision")&&!q.contains(" FOR ")).count());
        assertEquals(1,sql.stream().filter(q->q.contains("opening_source_revision")&&q.contains(" FOR ")).count());
    }
    private static boolean isDml(String sql){return sql.startsWith("INSERT ")||sql.startsWith("UPDATE ")||sql.startsWith("DELETE ");}
}
