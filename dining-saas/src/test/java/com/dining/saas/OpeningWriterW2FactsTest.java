package com.dining.saas;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2FactsTest extends OpeningWriterW2Cases {
    @ParameterizedTest @ValueSource(ints={100,1000})
    void factsCapacityIncludesEveryFutureGrantShopAndHistoricalLog(int count)throws Exception{
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);FixtureEntitlements.active(jdbc,M);
        var ids=new ArrayList<Long>();for(int i=0;i<count;i++)ids.add(M+10000+i);
        jdbc.batchUpdate("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT',?,'stored_card','TENANT','[]','{\"enabled\":true}',?,?,'ACTIVE',1,'capacity')",ids,250,(p,id)->{p.setLong(1,id);p.setLong(2,M);p.setLong(3,M);p.setString(4,"W2-CAP-"+id);p.setObject(5,FixtureEntitlements.date(OpeningWriterW1aTest.NOW.get()+1000));p.setObject(6,FixtureEntitlements.date(FixtureEntitlements.END));});
        jdbc.batchUpdate("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,0)",ids,250,(p,id)->{p.setLong(1,id);p.setLong(2,M);p.setString(3,"CAP-"+id);});
        jdbc.batchUpdate("INSERT INTO platform_operation_log(id,user_id,module,action,target_type,target_id,merchant_id,impersonate,before_json,after_json) VALUES(?,?,'capacity','historical','merchant',?,?,0,'{}','{}')",ids,250,(p,id)->{p.setLong(1,id);p.setLong(2,P);p.setLong(3,M);p.setLong(4,M);});
        var before=snapshot();var hit=new AtomicBoolean();long last=ids.get(ids.size()-1);OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true))jdbc.update("UPDATE merchant_entitlement_grant SET version=2 WHERE id=?",last);};
        assertEquals(3013,send("INIT").path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        var grants=jdbc.queryForList("SELECT * FROM merchant_entitlement_grant WHERE merchant_id=? ORDER BY id",M);var shops=jdbc.queryForList("SELECT * FROM shop WHERE merchant_id=? ORDER BY id",M);var logs=jdbc.queryForList("SELECT * FROM platform_operation_log WHERE merchant_id=? ORDER BY id",M);
        var statements=new AtomicInteger();OpeningWriterW1aTest.afterSql=q->statements.incrementAndGet();long start=System.nanoTime();ok(send("INIT"));long elapsed=(System.nanoTime()-start)/1000000;OpeningWriterW1aTest.afterSql=null;
        assertEquals(grants,jdbc.queryForList("SELECT * FROM merchant_entitlement_grant WHERE merchant_id=? ORDER BY id",M));assertEquals(shops,jdbc.queryForList("SELECT * FROM shop WHERE merchant_id=? ORDER BY id",M));assertEquals(logs,jdbc.queryForList("SELECT * FROM platform_operation_log WHERE merchant_id=? AND action='historical' ORDER BY id",M));
        assertEquals(8L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,M));
        System.out.println("W2_CAPACITY "+json.writeValueAsString(Map.of("grants",count,"shops",count,"historicalLogs",count,"capturedBytes",json.writeValueAsBytes(List.of(grants,shops,logs)).length,"statements",statements.get(),"elapsedMs",elapsed,"boundary","Local synthetic measurement; no production SLA")));
    }
    @ParameterizedTest @ValueSource(strings={"INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void managementCommandCanCrossServiceExpiryWithoutChangingContract(String op){
        prepare(op);long boundary=OpeningWriterW1aTest.NOW.get()+1000;jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);FixtureEntitlements.active(jdbc,M,FixtureEntitlements.START,boundary,boundary);
        var contracts=jdbc.queryForList("SELECT * FROM merchant_subscription_revision WHERE merchant_id=?",M);var guard=jdbc.queryForList("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=?",M);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.NOW.set(boundary-1);OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))OpeningWriterW1aTest.NOW.set(boundary);};
        ok(send(op));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(contracts,jdbc.queryForList("SELECT * FROM merchant_subscription_revision WHERE merchant_id=?",M));assertEquals(guard,jdbc.queryForList("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=?",M));
        assertEquals(8L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,M));
    }
}
