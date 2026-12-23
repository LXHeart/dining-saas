package com.dining.saas;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

abstract class OpeningWriterW2CombinationCases extends OpeningWriterW2Cases {
    static final long S=M+50,T=M+51;
    void shops(boolean other){for(long shop:List.of(S,T))jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,0)",shop,M,"W2平台店"+shop);if(other)jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'其他店旧区域',0,1)",M+60,M,T);}
    @ParameterizedTest @CsvSource({"0,NONE","1,NONE","2,NONE","0,EMPTY","1,EMPTY","2,EMPTY","0,OTHER","1,OTHER","2,OTHER"})
    void initializedSourcesMatchActualParticipantsAndPreserveOtherShop(int missing,String state){
        for(int i=0;i<2-missing;i++)jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,?,0)",M+30+i,M,i==0?"manager":"cashier","旧默认角色");
        if(!state.equals("NONE"))shops(state.equals("OTHER"));
        var other=sources(N);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send("INIT"));OpeningWriterW1aTest.tracing=false;
        var expected=new ArrayList<Map<String,Object>>();if(c&&state.equals("EMPTY"))expected.add(Map.of("scope_type","SHOP","scope_id",S,"domain","TABLE","revision",1L));expected.add(Map.of("scope_type","TENANT","scope_id",M,"domain","SERVICE","revision",8L));expected.add(Map.of("scope_type","TENANT","scope_id",M,"domain","STAFF","revision",b&&missing>0?10L:9L));
        assertEquals(expected,sources(M));assertEquals(other,sources(N));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));assertEquals(state.equals("NONE")?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM table_area WHERE merchant_id=?",Integer.class,M));
        if(!state.equals("NONE"))assertEquals(state.equals("EMPTY")?S:T,jdbc.queryForObject("SELECT shop_id FROM table_area WHERE merchant_id=?",Long.class,M));
        int first=-1;for(int i=0;i<OpeningWriterW1aTest.SQL.size();i++)if(OpeningWriterW1aTest.SQL.get(i).contains("opening_source_revision")&&OpeningWriterW1aTest.SQL.get(i).contains(" FOR ")){first=i;break;}assertTrue(first>=0);for(String q:OpeningWriterW1aTest.SQL.subList(first,OpeningWriterW1aTest.SQL.size()))assertTrue(q.contains("opening_source_revision"),q);
    }
    @Test void lastParticipatingSourceFailureRollsBackEarlierSourcesAndAllBusiness(){
        shops(false);var before=snapshot();int total=1+(b?1:0)+(c?1:0);var count=new AtomicInteger();OpeningWriterW1aTest.afterSql=q->{if((q.startsWith("INSERT INTO opening_source_revision")||q.startsWith("UPDATE opening_source_revision"))&&count.incrementAndGet()==total)throw new IllegalStateException("W2_LAST_SOURCE_FAILURE");};
        assertNotEquals(0,send("INIT").path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertEquals(total,count.get());assertEquals(before,snapshot());ok(send("INIT"));
    }
}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=true","dining.opening.writer-w1c-enabled=true"})
class OpeningWriterW2CombinationsTest extends OpeningWriterW2CombinationCases {}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=true","dining.opening.writer-w1c-enabled=false"})
class OpeningWriterW2StaffOnlyTest extends OpeningWriterW2CombinationCases {}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=true"})
class OpeningWriterW2TableOnlyTest extends OpeningWriterW2CombinationCases {}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false"})
class OpeningWriterW2NoOtherTest extends OpeningWriterW2CombinationCases {}
