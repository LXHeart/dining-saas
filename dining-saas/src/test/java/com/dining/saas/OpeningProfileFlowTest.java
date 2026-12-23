package com.dining.saas;

import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.dining.saas.module.merchant.service.OpeningProfileService;
import com.dining.saas.module.merchant.dto.OpeningProfileInput;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@org.springframework.context.annotation.Import(OpeningProfileFlowTest.Observation.class)
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.writer-w1b-enabled=true"})
class OpeningProfileFlowTest {
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningProfileSyntheticLaunch syntheticLaunch;
    @org.junit.jupiter.api.BeforeEach void attachSyntheticDeployment(){syntheticLaunch=com.dining.saas.module.merchant.service.OpeningProfileSyntheticLaunch.attach(deploymentGate,jdbc,List.of("AdminAccountService.disable","AdminAccountService.assignRoles"));}
    @org.junit.jupiter.api.AfterEach void detachSyntheticDeployment(){if(syntheticLaunch!=null)syntheticLaunch.close();}

    static class ObservedJdbc extends JdbcTemplate {
        volatile Runnable afterProfileInsert;
        volatile java.util.function.Consumer<String> afterUpdate;
        ObservedJdbc(javax.sql.DataSource ds){super(ds);}
        @Override public int update(String sql,Object... args){int result=super.update(sql,args);var hook=afterProfileInsert;if(hook!=null&&sql.startsWith("INSERT INTO shop_opening_profile")){afterProfileInsert=null;hook.run();}var updateHook=afterUpdate;if(updateHook!=null)updateHook.accept(sql);return result;}
    }
    @org.springframework.boot.test.context.TestConfiguration static class Observation {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary ObservedJdbc observed(javax.sql.DataSource ds){return new ObservedJdbc(ds);}
    }
    @Autowired ObservedJdbc observed;
    @Autowired com.dining.saas.module.account.service.AdminAccountService accounts;
    static final long M=998481100,A=M+1,S=M+2,T=M+3,O=M+10,F=998481200;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired OpeningProfileService service;
    final Set<Long> owned=new LinkedHashSet<>();boolean limited;
    @BeforeEach void setup(){
        for(long m:List.of(M,F)){
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,m));jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",m,"OPENING_PROFILE_"+m,"开业草稿合成");owned.add(m);FixtureEntitlements.active(jdbc,m);FixtureActors.admin(jdbc,m,m+1);
            for(long s:List.of(m+2,m+3)){jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,1)",s,m,"草稿测试店"+s);FixtureShopOpening.opened(jdbc,manager,m,s,s+50);FixtureShopCalendar.set(jdbc,manager,m,s,FixtureShopCalendar.allDay());}
            FixtureActors.admin(jdbc,m,m+10);jdbc.update("UPDATE admin_user SET real_name='负责人',is_super=0,scope_mode='ALL' WHERE id=?",m+10);
        }UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){observed.afterProfileInsert=null;observed.afterUpdate=null;UserContext.clear();TenantContext.clear();for(long m:owned){for(String t:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",m);FixtureEntitlements.cleanup(jdbc,m);jdbc.update("DELETE FROM merchant WHERE id=?",m);}}
    String path(long shop){return "/admin/shop/"+shop+"/opening";}
    String token(long tenant,long actor){boolean narrow=limited&&actor==A;return jwt.generate(actor,TokenType.ADMIN,tenant,!narrow, narrow?Set.of("account:manage"):Set.of(),false,0,0);}
    JsonNode request(long tenant,long actor,String path,HttpMethod method,Object body){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(token(tenant,actor));return http.exchange(java.net.URI.create(http.getRootUri()+path),method,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    JsonNode get(String suffix){return request(M,A,path(S)+suffix,HttpMethod.GET,null);}
    ObjectNode body(String key,long version,Long owner,String mode){return json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","保存开业草稿").put("expectedProfileVersion",Long.toString(version)).set("openingOwnerId",owner==null?NullNode.instance:TextNode.valueOf(owner.toString()));}
    ObjectNode intent(String key,long v,Long owner,String mode){ObjectNode n=body(key,v,owner,mode);n.set("fulfillmentMode",mode==null?NullNode.instance:TextNode.valueOf(mode));return n;}
    JsonNode put(Object body){return request(M,A,path(S)+"/profile",HttpMethod.PUT,body);}
    JsonNode ok(JsonNode r){assertNotNull(r);assertEquals(0,r.path("code").asInt(-1),r.toString());return r.path("data");}
    int code(JsonNode r){return r.path("code").asInt();}
    JsonNode read(){return ok(get(""));}
    JsonNode item(JsonNode v,String code){for(JsonNode n:v.path("items"))if(code.equals(n.path("code").asText()))return n;throw new AssertionError(code);}
    Map<String,String> snapshot(){var out=new TreeMap<String,String>();for(String t:jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id' ORDER BY table_name",String.class)){out.put(t,jdbc.queryForList("SELECT * FROM `"+t+"` WHERE merchant_id IN (?,?)",M,F).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());}out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id IN (?,?) ORDER BY id",M,F).toString());return out;}
    void limitActor(){limited=true;jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='SET' WHERE id=?",A);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+70,M,A,S);jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'PROFILE_MANAGE','草稿管理')",M+71,M);jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+72,M,A,M+71);jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='account:manage'",M+73,M,M+71);}
    void ownerScope(String mode,long shop){jdbc.update("UPDATE admin_user SET scope_mode=? WHERE id=?",mode,O);jdbc.update("DELETE FROM admin_user_shop WHERE merchant_id=? AND user_id=?",M,O);if(mode.equals("SET"))jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+75,M,O,shop);}
    @Test void actualHttpSaveAndReadAreDistinctFromCheckQualificationAndTouchOnlyFourTables(){
        var before=snapshot();JsonNode receipt=ok(put(intent("one",0,O,"KDS")));assertEquals("1",receipt.path("resourceVersion").asText());assertTrue(receipt.path("result").path("openingOwnerName").isNull());assertFalse(receipt.path("replayed").asBoolean());
        var after=snapshot();Set<String> changed=new TreeSet<>();before.forEach((t,v)->{if(!v.equals(after.get(t)))changed.add(t);});assertEquals(Set.of("shop_opening_profile","opening_source_revision","opening_request","admin_operation_log"),changed);
        var v=read();assertEquals("负责人",v.path("profile").path("openingOwnerName").asText());assertEquals("ACTIVE",v.path("profile").path("ownerState").asText());assertEquals("PASS",item(v,"OWNER").path("live").path("result").asText());assertEquals("UNKNOWN",item(v,"FULFILLMENT_SELECTION").path("live").path("result").asText());assertTrue(item(v,"OWNER").path("repair").path("enabled").asBoolean());assertFalse(item(v,"FULFILLMENT_REAL").path("repair").path("enabled").asBoolean());
        assertEquals(List.of("READ","PROFILE_SAVE"),json.convertValue(v.path("supportedOperations"),List.class));assertEquals("UNKNOWN",v.path("localReadiness").asText());assertFalse(v.path("canStartRehearsal").asBoolean());
        for(var src:v.path("sourceVersions")){assertEquals("INCOMPLETE",src.path("coverage").asText());if(Set.of("OWNER","FULFILLMENT").contains(src.path("domain").asText()))assertEquals("1",src.path("revision").asText());else assertTrue(src.path("revision").isNull());}
        assertEquals(after,snapshot());
    }
    @Test void explicitNullAndSameValueNewIntentIncrementBothDomainsWhileReplayDoesNot(){
        var first=intent("null",0,null,null);ok(put(first));var before=snapshot();assertTrue(ok(put(first)).path("replayed").asBoolean());assertEquals(before,snapshot());
        ok(put(intent("null2",1,null,null)));assertEquals("2",read().path("profile").path("version").asText());assertEquals(List.of(2L,2L),jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? ORDER BY domain",Long.class,M));
        ok(put(intent("set",2,O,"PRINT")));ok(put(intent("back",3,null,null)));assertEquals(List.of(4L,4L),jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? ORDER BY domain",Long.class,M));
    }
    @Test void scopedManagerCanChooseAllAndMultiShopOwnerWithoutGettingAccountControl(){
        limitActor();ok(put(intent("all-owner",0,O,"KDS")));ownerScope("SET",S);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+76,M,O,T);ok(put(intent("multi-owner",1,O,"PRINT")));
        assertEquals(2003,code(request(M,A,"/admin/account/"+O+"/shop-scope",HttpMethod.GET,null)));
        var before=snapshot();var list=ok(get("/owner-options"));assertTrue(list.path("records").findValuesAsText("id").contains(Long.toString(O)));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"NONE","OTHER_SHOP","DISABLED","FOREIGN","MISSING"}) void invalidOwnerCannotChangeAnyRow(String kind){
        long owner=O;switch(kind){case "NONE"->ownerScope("NONE",S);case "OTHER_SHOP"->ownerScope("SET",T);case "DISABLED"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",O);case "FOREIGN"->owner=F+10;case "MISSING"->owner=M+99;}
        var before=snapshot();assertEquals(1000,code(put(intent("bad",0,owner,"KDS"))));assertEquals(before,snapshot());
    }
    @Test void validForeignTenantControlDoesNotAuthorizeCrossTenantOrOutOfScopeTargets(){
        ok(request(F,F+1,path(F+2)+"/profile",HttpMethod.PUT,intent("foreign",0,F+10,"KDS")));limitActor();ok(put(intent("own",0,O,"KDS")));var before=snapshot();for(long s:List.of(T,F+2,99999999L))assertEquals(2003,code(request(M,A,path(s)+"/profile",HttpMethod.PUT,intent("cross",0,O,"KDS"))));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"NO_GUARD","ENDED","PAUSED","ARCHIVED"}) void diagnosisMaintenanceDoesNotRequireSalesOrQuota(String state){
        switch(state){case "NO_GUARD"->jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);case "ENDED"->jdbc.update("UPDATE merchant_subscription SET status='ENDED' WHERE merchant_id=?",M);case "PAUSED"->jdbc.update("UPDATE shop SET business_status=0 WHERE id=?",S);case "ARCHIVED"->jdbc.update("UPDATE shop SET archived_at=NOW(3),business_status=0 WHERE id=?",S);}
        var before=snapshot();ok(put(intent("maintenance",0,O,"PRINT")));var after=snapshot();for(String table:before.keySet())if(!Set.of("shop_opening_profile","opening_source_revision","opening_request","admin_operation_log").contains(table))assertEquals(before.get(table),after.get(table),table);
    }
    @Test void oldReceiptSurvivesDeletedOwnerAndNewerProfileWithoutReturningHistoricalName(){
        var original=intent("original",0,O,"KDS");var first=ok(put(original));jdbc.update("DELETE FROM admin_user WHERE merchant_id=? AND id=?",M,O);assertEquals("INVALID",read().path("profile").path("ownerState").asText());assertTrue(read().path("profile").path("openingOwnerName").isNull());
        ok(put(intent("new",1,null,"PRINT")));var before=snapshot();var replay=ok(put(original));assertEquals("1",replay.path("resourceVersion").asText());assertEquals("ACTIVE",replay.path("result").path("ownerState").asText());assertTrue(replay.path("result").path("openingOwnerName").isNull());assertEquals(first.path("result"),replay.path("result"));assertEquals(replay,ok(get("/requests/PROFILE_SAVE/original")).path("receipt"));assertEquals(before,snapshot());
    }
    @Test void keyIsActorScopedAndSameActorDifferentShopOrBodyCannotReuseIt(){
        ok(put(intent("same",0,O,"KDS")));var before=snapshot();assertEquals(3014,code(put(intent("same",0,null,"KDS"))));assertEquals(3014,code(request(M,A,path(T)+"/profile",HttpMethod.PUT,intent("same",0,O,"KDS"))));assertEquals("NOT_FOUND",ok(request(M,A,path(T)+"/requests/PROFILE_SAVE/same",HttpMethod.GET,null)).path("state").asText());assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,M+12);UserContext.clear();TenantContext.clear();assertEquals("NOT_FOUND",ok(request(M,M+12,path(S)+"/requests/PROFILE_SAVE/same",HttpMethod.GET,null)).path("state").asText());ok(request(M,M+12,path(S)+"/profile",HttpMethod.PUT,intent("same",1,O,"PRINT")));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"input","result","hash","resource"}) void corruptReceiptFailsClosedWithoutReexecution(String field){
        var body=intent("corrupt",0,O,"KDS");ok(put(body));switch(field){case "input"->jdbc.update("UPDATE opening_request SET input_json=JSON_SET(input_json,'$.fulfillmentMode','PRINT') WHERE merchant_id=?",M);case "result"->jdbc.update("UPDATE opening_request SET result_json=JSON_SET(result_json,'$.result.openingOwnerName','hidden') WHERE merchant_id=?",M);case "hash"->jdbc.update("UPDATE opening_request SET result_hash=REPEAT('a',64) WHERE merchant_id=?",M);case "resource"->jdbc.update("UPDATE opening_request SET resource_version=9 WHERE merchant_id=?",M);}
        var before=snapshot();assertEquals(3013,code(get("/requests/PROFILE_SAVE/corrupt")));assertEquals(3013,code(put(body)));assertEquals(before,snapshot());
    }
    @Test void sourceOverflowRollsBackProfileAndReceiptAndAudit(){
        ok(put(intent("base",0,O,"KDS")));jdbc.update("UPDATE opening_source_revision SET revision=9223372036854775806 WHERE merchant_id=? AND domain='OWNER'",M);var before=snapshot();assertEquals(3014,code(put(intent("overflow",1,null,"PRINT"))));assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/PROFILE_SAVE/overflow")).path("state").asText());
    }
    @Test void missingSourceIsEstablishedOnlyByExplicitSaveAndRemainsIncomplete(){
        ok(put(intent("base",0,O,"KDS")));jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='OWNER'",M);var before=snapshot();assertTrue(read().path("sourceVersions").findValuesAsText("coverage").stream().allMatch("INCOMPLETE"::equals));assertEquals(before,snapshot());ok(put(intent("next",1,null,"KDS")));assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='OWNER'",Long.class,M));
    }
    @Test void ownerOptionsOnlySafeNamesAndLiteralKeywordWithStablePagination(){
        jdbc.update("UPDATE admin_user SET real_name='A%_!姓名' WHERE id=?",O);var before=snapshot();var options=ok(get("/owner-options?keyword=%25_!&page=1&pageSize=1"));assertEquals(1,options.path("total").asInt());assertEquals(Long.toString(O),options.path("records").get(0).path("id").asText());assertEquals(2,options.path("records").get(0).size());assertFalse(options.toString().contains("username"));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"?unknown=1","?page=1&page=2","?pageSize=101","?page=0","?page=01","?page=9223372036854775807&pageSize=100"}) void invalidOwnerQueriesAreRejected(String query){assertEquals(1000,code(get("/owner-options"+query)));}
    @ParameterizedTest @ValueSource(strings={"missing","numeric-owner","zero-owner","leading-version","enum","duplicate","trailing","unknown","empty-reason"}) void strictIntentRejectsWithoutWriting(String kind){
        var b=intent("strict",0,O,"KDS");Object raw=b;switch(kind){case "missing"->b.remove("openingOwnerId");case "numeric-owner"->b.put("openingOwnerId",O);case "zero-owner"->b.put("openingOwnerId","0");case "leading-version"->b.put("expectedProfileVersion","00");case "enum"->b.put("fulfillmentMode","AUTO");case "duplicate"->raw=b.toString().replace("\"contractVersion\":1","\"contractVersion\":1,\"contractVersion\":1");case "trailing"->raw=b+" {}";case "unknown"->b.put("tenantId",M);case "empty-reason"->b.put("reason"," ");}
        var before=snapshot();assertEquals(kind.equals("missing")?1001:1000,code(put(raw)));assertEquals(before,snapshot());
    }
    @Test void lateActorPermissionRevocationDeniesReadSaveAndOldReceipt(){limitActor();ok(put(intent("old",0,O,"KDS")));jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=?",M);var before=snapshot();assertEquals(2003,code(get("/owner-options")));assertEquals(2003,code(put(intent("new",1,O,"PRINT"))));assertEquals(2003,code(get("/requests/PROFILE_SAVE/old")));assertEquals(before,snapshot());}
    @Test void forbiddenParentStatusesAndOuterTransactionCannotWrite(){for(int status:List.of(0,2)){jdbc.update("UPDATE merchant SET status=? WHERE id=?",status,M);assertNotEquals(0,code(put(intent("bad-status",0,O,"KDS"))));}jdbc.update("UPDATE merchant SET status=1 WHERE id=?",M);FixtureActors.admin(jdbc,M,A);assertThrows(IllegalStateException.class,()->new TransactionTemplate(manager).execute(t->service.save(S,OpeningProfileInput.parse(intent("outer",0,O,"KDS").toString(),null))));}
    @Test void concurrentSameIntentAppliesOnceAndDifferentIntentsCasCompete()throws Exception{
        var pool=Executors.newFixedThreadPool(2);try{
            var start=new CountDownLatch(1);var body=intent("race",0,O,"KDS");var a=pool.submit(()->{start.await();return put(body);});var b=pool.submit(()->{start.await();return put(body);});start.countDown();var one=ok(a.get(15,TimeUnit.SECONDS));var two=ok(b.get(15,TimeUnit.SECONDS));assertNotEquals(one.path("replayed").asBoolean(),two.path("replayed").asBoolean());assertEquals("1",read().path("profile").path("version").asText());
            var second=new CountDownLatch(1);var x=pool.submit(()->{second.await();return put(intent("a",1,null,"KDS"));});var y=pool.submit(()->{second.await();return put(intent("b",1,O,"PRINT"));});second.countDown();assertEquals(Set.of(0,3014),Set.of(code(x.get(15,TimeUnit.SECONDS)),code(y.get(15,TimeUnit.SECONDS))));assertEquals("2",read().path("profile").path("version").asText());assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=?",Integer.class,M));
        }finally{pool.shutdownNow();}
    }
    void bind(){var u=new CurrentUser();u.setUserId(A);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setTokenVersion(0);u.setSuperAdmin(true);TenantContext.setTenantId(M);UserContext.set(u);}
    void awaitBlockedBy(long connection)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(System.nanoTime()<until){if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads t ON t.THREAD_ID=l.THREAD_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='merchant' AND t.PROCESSLIST_ID=?",Integer.class,connection)>0){System.out.println("B1a observed merchant lock wait, blocker="+connection);return;}Thread.sleep(10);}fail("No real merchant lock wait observed");
    }
    @ParameterizedTest @ValueSource(strings={"owner","actor"}) void revocationCommittedAheadOfWaitingSaveIsRespected(String who)throws Exception{
        if(who.equals("actor"))limitActor();var pool=Executors.newSingleThreadExecutor();var pending=new java.util.concurrent.atomic.AtomicReference<Future<JsonNode>>();
        var transaction=new TransactionTemplate(manager);transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try{transaction.execute(t->{jdbc.queryForObject("SELECT id FROM merchant WHERE id=? FOR UPDATE",Long.class,M);long connection=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);pending.set(pool.submit(()->put(intent("wait",0,O,"KDS"))));try{awaitBlockedBy(connection);}catch(Exception e){throw new RuntimeException(e);}if(who.equals("owner"))jdbc.update("UPDATE admin_user SET status=0 WHERE merchant_id=? AND id=?",M,O);else jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=?",M);return null;});
            assertEquals(who.equals("owner")?1000:2003,code(pending.get().get(10,TimeUnit.SECONDS)));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_profile WHERE merchant_id=?",Integer.class,M));
        }finally{pool.shutdownNow();}
    }
    @Test void savedProfileCommitsBeforeRealOwnerDisableThenNewReadMarksInvalid()throws Exception{
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var connection=new java.util.concurrent.atomic.AtomicLong();
        observed.afterProfileInsert=()->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("profile not released");}catch(InterruptedException e){throw new RuntimeException(e);}};
        var pool=Executors.newFixedThreadPool(2);
        try{var save=pool.submit(()->put(intent("first",0,O,"KDS")));assertTrue(held.await(5,TimeUnit.SECONDS));var disable=pool.submit(()->{bind();try{accounts.disable(O,"127.0.0.1");return true;}finally{UserContext.clear();TenantContext.clear();}});awaitBlockedBy(connection.get());release.countDown();ok(save.get(10,TimeUnit.SECONDS));assertTrue(disable.get(10,TimeUnit.SECONDS));assertEquals("INVALID",read().path("profile").path("ownerState").asText());assertEquals("1",ok(get("/requests/PROFILE_SAVE/first")).path("receipt").path("resourceVersion").asText());
        }finally{release.countDown();observed.afterProfileInsert=null;pool.shutdownNow();}
    }

    @ParameterizedTest @ValueSource(strings={"profile","source","receipt","audit","beforeCommit"})
    void injectedPostWriteFailureRollsBackEveryOwnedTableAndAllowsSameKeyRecovery(String stage){
        String prefix=switch(stage){case "profile"->"INSERT INTO shop_opening_profile";case "source"->"INSERT INTO opening_source_revision";case "receipt"->"INSERT INTO opening_request";default->"INSERT INTO admin_operation_log";};
        var fired=new java.util.concurrent.atomic.AtomicBoolean();var before=snapshot();
        observed.afterUpdate=sql->{if(sql.startsWith(prefix)&&fired.compareAndSet(false,true)){observed.afterUpdate=null;if(stage.equals("beforeCommit"))TenantContext.setTenantId(F);else throw new IllegalStateException("B1a test injected after real "+stage+" write");}};
        try{assertNotEquals(0,code(put(intent("atomic",0,O,"KDS"))));}finally{observed.afterUpdate=null;}
        assertTrue(fired.get(),"must reach the real write boundary");assertEquals(before,snapshot());
        assertEquals("NOT_FOUND",ok(get("/requests/PROFILE_SAVE/atomic")).path("state").asText());
        assertFalse(ok(put(intent("atomic",0,O,"KDS"))).path("replayed").asBoolean());
        assertEquals("1",read().path("profile").path("version").asText());
    }

}
