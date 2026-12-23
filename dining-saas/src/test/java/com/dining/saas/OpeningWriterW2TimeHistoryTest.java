package com.dining.saas;

import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.*;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2TimeHistoryTest extends OpeningCheckFlowCases {
    /** Platform commands and the shop projection command in this class need their entries inside the single installed synthetic session. */
    @Override @org.junit.jupiter.api.BeforeEach void attachSyntheticDeployment(){
        syntheticLaunch=com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,
                java.util.List.of("OpeningProfileService.save","PlatformMerchantService.disable","PlatformMerchantService.enable","PlatformOnboardingService.advance","PlatformOnboardingService.reject","ShopResourceService.update"),
                java.util.List.of("OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save","ShopResourceService.request#UPDATE","ShopResourceService.update"));}
    void window(long start,long end,long grace) throws Exception {
        var raw=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
        ((ObjectNode)raw.get("explicitWindow")).put("serviceStart",start).put("serviceEnd",end).put("graceEnd",grace);
        var encoded=new EntitlementSnapshotCodec().encode(raw.toString());
        jdbc.update("UPDATE merchant_subscription_revision SET service_start=?,service_end=?,grace_end=?,snapshot_json=?,snapshot_hash=? WHERE id=?",FixtureEntitlements.date(start),FixtureEntitlements.date(end),FixtureEntitlements.date(grace),encoded.json(),encoded.hash(),M);
    }
    void grant(long from,long to){
        jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT','W2-BOUNDARY','stored_card','TENANT','[]','{\"enabled\":false}',?,?,'ACTIVE',1,'local boundary')",M+90,M,M,FixtureEntitlements.date(from),FixtureEntitlements.date(to));
    }
    @ParameterizedTest @CsvSource({"START,-1","START,0","START,1","END,-1","END,0","END,1","GRACE,-1","GRACE,0","GRACE,1","FROM,-1","FROM,0","FROM,1","TO,-1","TO,0","TO,1"})
    void eachTimeBoundaryProjectsStalenessWithoutChangingOriginalHistory(String kind,int offset)throws Exception{
        long boundary=System.currentTimeMillis()+10000;
        switch(kind){
            case "START"->window(boundary,boundary+100000,boundary+200000);
            case "END"->window(boundary-100000,boundary,boundary+100000);
            case "GRACE"->window(boundary-200000,boundary-100000,boundary);
            case "FROM"->{window(boundary-100000,boundary+200000,boundary+300000);grant(boundary,boundary+100000);}
            default->{window(boundary-200000,boundary+100000,boundary+200000);grant(boundary-100000,boundary);}
        }
        CHECK_TIME.set(Instant.ofEpochMilli(boundary-2));var intent=check("time-boundary");var run=ok(post("/checks",intent)).path("result");
        JsonNode original=null;for(var i:run.path("items"))if(i.path("code").asText().equals("SERVICE"))original=i.path("evaluation");assertNotNull(original);
        assertEquals(boundary,original.path("validUntil").asLong());var before=snapshot();
        CHECK_TIME.set(Instant.ofEpochMilli(boundary+offset));var current=item(read(),"SERVICE");
        assertEquals(offset>=0,current.path("invalidationReasons").toString().contains("TIME_BOUNDARY_REACHED"));
        assertEquals("STALE",current.path("effectiveState").asText());assertEquals("UNKNOWN",current.path("effectiveResult").asText());
        assertTrue(current.path("invalidationReasons").toString().contains("WRITER_UNCOVERED"));assertEquals(original,current.path("last").path("original"));
        assertEquals(run,ok(get("/checks/"+run.path("id").asText())).path("run"));
        assertEquals(run,ok(get("/requests/CHECK_RUN/time-boundary")).path("receipt").path("result"));
        assertEquals(run,ok(post("/checks",intent)).path("result"));assertEquals(run.path("id"),ok(get("/checks")).path("records").get(0).path("id"));
        assertEquals(before,snapshot(),"Natural time and historical reads must not change any tenant row or source revision");
    }
    @Override String token(long tenant,long actor){
        boolean narrow=limited&&actor==A;
        return jwt.generate(actor,TokenType.ADMIN,tenant,!narrow,narrow?Set.of("account:manage"):Set.of(),false,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,actor),jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Integer.class,actor));
    }
    @ParameterizedTest @ValueSource(strings={"SERVICE","SHOP"})
    void platformServiceChangeInvalidatesBothTenantShopsAndPreservesOriginalReceipts(String domain) {
        long actor=M+92,role=M+93;
        jdbc.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,'w2-history-platform','unused',1)",actor);
        jdbc.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,'W2_HISTORY_PLATFORM','local history',1)",role);
        jdbc.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",M+94,actor,role);
        try {
            var saved=new LinkedHashMap<Long,JsonNode>();var intents=new LinkedHashMap<Long,ObjectNode>();
            for(long shop:List.of(S,T,F+2)){
                long tenant=shop==F+2?F:M;var view=ok(request(tenant,tenant+1,path(shop),HttpMethod.GET,null));
                var b=json.createObjectNode().put("contractVersion",1).put("requestId","w2-service-history-"+shop).put("reason","SERVICE history projection").put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());
                intents.put(shop,(ObjectNode)b);saved.put(shop,ok(request(tenant,tenant+1,path(shop)+"/checks",HttpMethod.POST,b)).path("result"));
            }
            var immutable=jdbc.queryForList("SELECT * FROM shop_opening_check_run WHERE merchant_id IN (?,?) ORDER BY id",M,F);
            var receipts=jdbc.queryForList("SELECT * FROM opening_request WHERE merchant_id IN (?,?) ORDER BY id",M,F);
            var foreign=jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",F);
            var h=new HttpHeaders();h.setBearerAuth(jwt.generate(actor,TokenType.PLATFORM,null,true,Set.of(),false,0,0));
            if(domain.equals("SERVICE")){
                ok(http.exchange("/platform/merchant/"+M+"/enable",HttpMethod.POST,new HttpEntity<>(null,h),JsonNode.class).getBody());
                assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND domain='SERVICE'",Long.class,M));
            }else{
                var update=json.createObjectNode().put("contractVersion",2).put("requestId","w2-shop-history-update").put("reason","Single shop projection").put("expectedVersion",jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,S).toString());
                update.putObject("patch").put("name","W2 renamed shop");ok(request(M,A,"/admin/shop/"+S,HttpMethod.PUT,update));
                assertEquals(List.of(Map.of("scope_type","SHOP","scope_id",S,"domain","SHOP","revision",1L)),jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",M));
            }
            var before=snapshot();
            for(long shop:saved.keySet()){
                long tenant=shop==F+2?F:M;var view=ok(request(tenant,tenant+1,path(shop),HttpMethod.GET,null));
                for(String code:List.of("SERVICE","SHOP"))assertEquals(domain.equals("SERVICE")?tenant==M:shop==S&&code.equals("SHOP"),item(view,code).path("invalidationReasons").toString().contains("SOURCE_CHANGED"));
                var run=saved.get(shop);assertEquals(run,ok(request(tenant,tenant+1,path(shop)+"/checks/"+run.path("id").asText(),HttpMethod.GET,null)).path("run"));
                assertEquals(run,ok(request(tenant,tenant+1,path(shop)+"/requests/CHECK_RUN/w2-service-history-"+shop,HttpMethod.GET,null)).path("receipt").path("result"));
                assertEquals(run,ok(request(tenant,tenant+1,path(shop)+"/checks",HttpMethod.POST,intents.get(shop))).path("result"));
                assertEquals(run.path("id"),ok(request(tenant,tenant+1,path(shop)+"/checks",HttpMethod.GET,null)).path("records").get(0).path("id"));
                for(String code:List.of("SERVICE","SHOP"))assertEquals(run.path("id"),item(view,code).path("last").path("runId"));
                assertFalse(item(view,"MENU").path("invalidationReasons").toString().contains("SOURCE_CHANGED"));
                if(domain.equals("SERVICE")?tenant==M:shop==S)assertEquals(3014,request(tenant,tenant+1,path(shop)+"/checks",HttpMethod.POST,intents.get(shop).deepCopy().put("requestId","stale-new-"+shop)).path("code").asInt());
            }
            assertEquals(before,snapshot());assertEquals(immutable,jdbc.queryForList("SELECT * FROM shop_opening_check_run WHERE merchant_id IN (?,?) ORDER BY id",M,F));assertEquals(receipts,jdbc.queryForList("SELECT * FROM opening_request WHERE merchant_id IN (?,?) ORDER BY id",M,F));assertEquals(foreign,jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",F));
        } finally {jdbc.update("DELETE FROM platform_operation_log WHERE user_id=?",actor);jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",actor);jdbc.update("DELETE FROM platform_role WHERE id=?",role);jdbc.update("DELETE FROM platform_user WHERE id=?",actor);}
    }

    @Test void allCurrentActiveBoundariesRotateAtExactMillisecondsAndReadsNeverWrite()throws Exception{
        long base=System.currentTimeMillis()+10000;window(base+1001,base+4004,base+6006);
        grant(base+2002,base+5005);
        for(int n=1;n<=3;n++)jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT',?,'stored_card','TENANT','[]','{\"enabled\":false}',?,?,?,1,'local min boundary')",M+90+n,M,n==3?F:M,"BOUNDARY-"+n,FixtureEntitlements.date(base+(n==1?3003:100)),FixtureEntitlements.date(base+(n==1?7007:900)),n==2?"DRAFT":"ACTIVE");
        var before=snapshot();long[] at={0,1001,2002,3003,4004,5005,6006,7007};
        for(int i=0;i<at.length;i++){
            long now=base+at[i];CHECK_TIME.set(Instant.ofEpochMilli(now));var view=read();assertEquals(now,view.path("evaluatedAt").asLong());
            for(var item:view.path("items"))assertEquals(now,item.path("live").path("evaluatedAt").asLong());
            var next=item(view,"SERVICE").path("live").path("validUntil");if(i+1<at.length)assertEquals(base+at[i+1],next.asLong());else assertTrue(next.isNull());
        }
        assertEquals(before,snapshot());
    }
    void awaitSourceWait()throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        do {if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='opening_source_revision'",Integer.class)>0){System.out.println("W2 check observed actual source lock wait");return;}Thread.sleep(10);}while(System.nanoTime()<until);
        fail("Check did not reach source lock wait");
    }
    @ParameterizedTest @ValueSource(ints={0,1})
    void checkWaitingAcrossTimeBoundaryRemainsOriginalObservationAndImmediatelyProjectsStale(int offset)throws Exception{
        // The writer commit fence is the SERVICE validUntil: the mid-wait clock jump must stay strictly below it, because a command whose
        // sampled clock reaches its fence while waiting on locks refuses to commit; the validity boundary itself is crossed after completion.
        long boundary=System.currentTimeMillis()+10000;window(boundary-100000,boundary+offset+1,boundary+100000);CHECK_TIME.set(Instant.ofEpochMilli(boundary-1));
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'SERVICE',3,NOW(3))",M,M);var intent=check("wait-time");var initial=snapshot();
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try {
            var blocker=pool.submit(()->{var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx.execute(status->{jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND domain='SERVICE' FOR UPDATE",Long.class,M);held.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;});});
            assertTrue(held.await(5,TimeUnit.SECONDS));var response=pool.submit(()->post("/checks",intent));awaitSourceWait();CHECK_TIME.set(Instant.ofEpochMilli(boundary+offset));release.countDown();blocker.get(5,TimeUnit.SECONDS);
            var run=ok(response.get(5,TimeUnit.SECONDS)).path("result");assertEquals(boundary-1,run.path("checkedAt").asLong());assertEquals(intent.path("expectedSourceVersions"),run.path("sourceVersions"));
            for(var i:run.path("items")){assertEquals(boundary-1,i.path("evaluation").path("evaluatedAt").asLong());if(i.path("code").asText().equals("SERVICE"))assertEquals(boundary+offset+1,i.path("evaluation").path("validUntil").asLong());}
            var before=snapshot();var changed=new TreeSet<String>();initial.forEach((k,v)->{if(!v.equals(before.get(k)))changed.add(k);});assertEquals(Set.of("shop_opening_check_run","opening_request","admin_operation_log"),changed);
            CHECK_TIME.set(Instant.ofEpochMilli(boundary+offset+1));
            assertTrue(item(read(),"SERVICE").path("invalidationReasons").toString().contains("TIME_BOUNDARY_REACHED"));assertEquals(run,ok(post("/checks",intent)).path("result"));assertEquals(run,ok(get("/checks/"+run.path("id").asText())).path("run"));assertEquals(before,snapshot());
            assertEquals(3L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,M));
        } finally {release.countDown();pool.shutdownNow();}
    }
}
