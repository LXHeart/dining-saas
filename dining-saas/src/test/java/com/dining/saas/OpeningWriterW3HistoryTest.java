package com.dining.saas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w3-enabled=true"})
@org.springframework.context.annotation.Import(OpeningWriterW3HistoryTest.SqlObservation.class)
class OpeningWriterW3HistoryTest extends OpeningCheckFlowCases {
    @org.springframework.boot.test.context.TestConfiguration static class SqlObservation {
        @org.springframework.context.annotation.Bean static org.springframework.beans.factory.config.BeanPostProcessor historyDataSource(){return OpeningWriterW1aTest.Observation.observedDataSource();}
    }
    @org.junit.jupiter.api.BeforeEach @org.junit.jupiter.api.AfterEach void clearSqlObservation(){OpeningWriterW1aTest.afterSql=null;}
    @org.springframework.beans.factory.annotation.Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch menuLaunch;
    @org.junit.jupiter.api.BeforeEach void attachMenuLaunch(){
        if(syntheticLaunch!=null){syntheticLaunch.close();syntheticLaunch=null;}
        var extra=new java.util.ArrayList<>(com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.ENTRY_SCOPE);extra.add("OpeningProfileService.save");
        menuLaunch=com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,extra,com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.PROFILE_HISTORY);}
    @org.junit.jupiter.api.AfterEach void detachMenuLaunch(){
        if(menuLaunch!=null){menuLaunch.close();menuLaunch=null;}
        if(syntheticLaunch==null)syntheticLaunch=com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,java.util.List.of("OpeningProfileService.save"),com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.PROFILE_HISTORY);}
    static final long DISH=M+80,CATEGORY=M+81;
    void menu(){jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name) VALUES(?,?,?,'W3 history')",CATEGORY,M,S);jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price) VALUES(?,?,?,?,'W3 history dish',1,100)",DISH,M,S,CATEGORY);}
    JsonNode price(){return request(M,A,"/admin/dish/"+DISH+"/price",HttpMethod.PUT,Map.of("price",200));}
    @Test void menuChangeInvalidatesOnlyItsShopAndLeavesOriginalRunsAndReceiptsUntouched(){
        menu();var saved=new LinkedHashMap<Long,JsonNode>();var intents=new LinkedHashMap<Long,ObjectNode>();
        for(long shop:List.of(S,T,F+2)){
            long tenant=shop==F+2?F:M;var view=ok(request(tenant,tenant+1,path(shop),HttpMethod.GET,null));
            ObjectNode body=json.createObjectNode().put("contractVersion",1).put("requestId","w3-history-"+shop).put("reason","MENU history isolation").put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());
            intents.put(shop,body);saved.put(shop,ok(request(tenant,tenant+1,path(shop)+"/checks",HttpMethod.POST,body)).path("result"));
        }
        var immutable=jdbc.queryForList("SELECT * FROM shop_opening_check_run WHERE merchant_id IN (?,?) ORDER BY id",M,F);var receipts=jdbc.queryForList("SELECT * FROM opening_request WHERE merchant_id IN (?,?) ORDER BY id",M,F);
        var foreign=jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",F);ok(price());var before=snapshot();
        for(long shop:saved.keySet()){
            long tenant=shop==F+2?F:M;var view=ok(request(tenant,tenant+1,path(shop),HttpMethod.GET,null));
            for(var item:view.path("items")){String code=item.path("code").asText();assertEquals(shop==S&&Set.of("MENU","FULFILLMENT_REAL").contains(code),item.path("invalidationReasons").toString().contains("SOURCE_CHANGED"),shop+":"+code);}
            var run=saved.get(shop);assertEquals(run,ok(request(tenant,tenant+1,path(shop)+"/checks/"+run.path("id").asText(),HttpMethod.GET,null)).path("run"));
            assertEquals(run,ok(request(tenant,tenant+1,path(shop)+"/requests/CHECK_RUN/w3-history-"+shop,HttpMethod.GET,null)).path("receipt").path("result"));
            assertEquals(run,ok(request(tenant,tenant+1,path(shop)+"/checks",HttpMethod.POST,intents.get(shop))).path("result"));
            assertEquals(run.path("id"),ok(request(tenant,tenant+1,path(shop)+"/checks",HttpMethod.GET,null)).path("records").get(0).path("id"));
        }
        assertEquals(3014,request(M,A,path(S)+"/checks",HttpMethod.POST,intents.get(S).deepCopy().put("requestId","stale-w3-new")).path("code").asInt());
        assertEquals(before,snapshot());assertEquals(immutable,jdbc.queryForList("SELECT * FROM shop_opening_check_run WHERE merchant_id IN (?,?) ORDER BY id",M,F));assertEquals(receipts,jdbc.queryForList("SELECT * FROM opening_request WHERE merchant_id IN (?,?) ORDER BY id",M,F));assertEquals(foreign,jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",F));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void checkAndMenuWriterSerializeOnActualMerchantRow(boolean writerFirst)throws Exception{
        menu();var intent=check("w3-concurrent-check");var held=new CountDownLatch(1);var release=new CountDownLatch(1);var hit=new AtomicBoolean();var blocker=new AtomicLong();
        // MENU-TEST-001: the CHECK owner and the MENU writer take the merchant row with the same current statement
        // (OpeningCheckService / OpeningMenuWriterTx); the command submitted first is the one that holds it.
        OpeningWriterW1aTest.afterSql=q->{String target="SELECT id,status FROM merchant WHERE id=? FOR UPDATE";
            if(q.equals(target)&&hit.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<JsonNode> writing,checking;
            if(writerFirst){writing=pool.submit(this::price);assertTrue(held.await(5,TimeUnit.SECONDS));checking=pool.submit(()->post("/checks",intent));}
            else{checking=pool.submit(()->post("/checks",intent));assertTrue(held.await(5,TimeUnit.SECONDS));writing=pool.submit(this::price);}
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(writing.isDone());assertFalse(checking.isDone());release.countDown();ok(writing.get(5,TimeUnit.SECONDS));var result=checking.get(5,TimeUnit.SECONDS);OpeningWriterW1aTest.afterSql=null;
            if(writerFirst){assertEquals(3014,result.path("code").asInt());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=?",Integer.class,M));}
            else{var run=ok(result).path("result");assertEquals(intent.path("expectedSourceVersions"),run.path("sourceVersions"));assertEquals(run,ok(get("/checks/"+run.path("id").asText())).path("run"));assertTrue(item(read(),"MENU").path("invalidationReasons").toString().contains("SOURCE_CHANGED"));}
            assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",Long.class,M));
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
}
