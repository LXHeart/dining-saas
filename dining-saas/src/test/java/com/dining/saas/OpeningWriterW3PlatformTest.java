package com.dining.saas;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Platform INIT is one owner even when several opening-source participants are active. */
abstract class OpeningWriterW3PlatformCases extends OpeningWriterW2Fixture {
    static final long S=M+50,T=M+51;
    @org.springframework.beans.factory.annotation.Value("${dining.opening.writer-w2-enabled:false}") boolean serviceEnabled;
    void shops(){for(long id:List.of(S,T))jdbc.update("INSERT INTO shop(id,merchant_id,name) VALUES(?,?,'W3 platform shop')",id,M);}
    List<Map<String,Object>> expected(boolean category,boolean table){
        var rows=new ArrayList<Map<String,Object>>();
        if(category)rows.add(Map.of("scope_type","SHOP","scope_id",S,"domain","MENU","revision",1L));
        if(table&&c)rows.add(Map.of("scope_type","SHOP","scope_id",S,"domain","TABLE","revision",1L));
        rows.add(Map.of("scope_type","TENANT","scope_id",M,"domain","SERVICE","revision",serviceEnabled?8L:7L));
        rows.add(Map.of("scope_type","TENANT","scope_id",M,"domain","STAFF","revision",b?10L:9L));return rows;
    }
    @ParameterizedTest @ValueSource(strings={"NONE","EMPTY","FIRST","OTHER"})
    void menuTracksOnlyTheActuallyInsertedDefaultCategory(String state){
        if(!state.equals("NONE"))shops();
        if(state.equals("FIRST")||state.equals("OTHER"))jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name) VALUES(?,?,?,'Existing')",M+60,M,state.equals("FIRST")?S:T);
        var other=sources(N);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send("INIT"));OpeningWriterW1aTest.tracing=false;
        assertEquals(expected(state.equals("EMPTY"),!state.equals("NONE")),sources(M));assertEquals(other,sources(N));
        assertEquals(state.equals("NONE")?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM dish_category WHERE merchant_id=?",Integer.class,M));
        if(state.equals("EMPTY"))assertEquals(S,jdbc.queryForObject("SELECT shop_id FROM dish_category WHERE merchant_id=?",Long.class,M));
        var sql=OpeningWriterW1aTest.SQL;int first=-1;for(int i=0;i<sql.size();i++)if(sql.get(i).contains("opening_source_revision")&&sql.get(i).contains(" FOR ")){first=i;break;}
        if(!state.equals("NONE")||b||serviceEnabled){assertTrue(first>=0);for(String q:sql.subList(first,sql.size()))assertTrue(q.contains("opening_source_revision"),q);}
        else assertEquals(-1,first);
    }
    @Test void lastCombinedSourceFailureRollsBackAllParticipants(){
        shops();var before=snapshot();int total=1+(b?1:0)+(c?1:0)+(serviceEnabled?1:0);var count=new AtomicInteger();
        OpeningWriterW1aTest.afterSql=q->{if((q.startsWith("INSERT INTO opening_source_revision")||q.startsWith("UPDATE opening_source_revision"))&&count.incrementAndGet()==total)throw new IllegalStateException("W3_LAST_SOURCE_FAILURE");};
        assertNotEquals(0,send("INIT").path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertEquals(total,count.get());assertEquals(before,snapshot());
        ok(send("INIT"));assertEquals(expected(true,true),sources(M));
    }
    @Test void openingAnInitializedMerchantDoesNotAdvanceMenu(){
        shops();prepare("OPEN");ok(send("OPEN"));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",Integer.class,M));
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=true","dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=true","dining.opening.writer-w1c-enabled=true"})
class OpeningWriterW3PlatformTest extends OpeningWriterW3PlatformCases {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=true","dining.opening.writer-w2-enabled=false","dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false"})
class OpeningWriterW3PlatformOnlyTest extends OpeningWriterW3PlatformCases {}
