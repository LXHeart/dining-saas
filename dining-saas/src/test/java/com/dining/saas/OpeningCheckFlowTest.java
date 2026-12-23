package com.dining.saas;

import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.dining.saas.module.merchant.service.OpeningProfileService;
import com.dining.saas.module.merchant.service.OpeningSourceTx;
import com.dining.saas.module.merchant.dto.OpeningProfileInput;
import com.dining.saas.module.merchant.dto.OpeningCheckInput;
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

@org.springframework.context.annotation.Import(OpeningCheckFlowTest.Observation.class)
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
abstract class OpeningCheckFlowFixture {
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch syntheticLaunch;
    @org.junit.jupiter.api.BeforeEach void attachSyntheticDeployment(){syntheticLaunch=com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,java.util.List.of("OpeningProfileService.save"),com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.PROFILE_HISTORY);}
    @org.junit.jupiter.api.AfterEach void detachSyntheticDeployment(){if(syntheticLaunch!=null)syntheticLaunch.close();}

    static class ObservedJdbc extends JdbcTemplate {
        volatile Runnable afterProfileInsert;
        volatile java.util.function.Consumer<String> afterUpdate;
        volatile java.util.function.BiConsumer<String,Object[]> afterQuery;
        @Override public <T> java.util.List<T> query(String sql,org.springframework.jdbc.core.RowMapper<T> mapper,Object... args){var result=super.query(sql,mapper,args);var hook=afterQuery;if(hook!=null)hook.accept(sql,args);return result;}
        ObservedJdbc(javax.sql.DataSource ds){super(ds);}
        @Override public int update(String sql,Object... args){int result=super.update(sql,args);var hook=afterProfileInsert;if(hook!=null&&sql.startsWith("INSERT INTO shop_opening_profile")){afterProfileInsert=null;hook.run();}var updateHook=afterUpdate;if(updateHook!=null)updateHook.accept(sql);return result;}
    }
    @org.springframework.boot.test.context.TestConfiguration static class Observation {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary java.time.Clock checkClock(){return new java.time.Clock(){public java.time.ZoneId getZone(){return java.time.ZoneId.of("Asia/Shanghai");}public java.time.Clock withZone(java.time.ZoneId zone){return this;}public java.time.Instant instant(){var fixed=CHECK_TIME.get();return fixed==null?java.time.Instant.now():fixed;}};}
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary ObservedJdbc observed(javax.sql.DataSource ds){return new ObservedJdbc(ds);}
    }
    @Autowired ObservedJdbc observed;
    @Autowired OpeningSourceTx sources;
    @Autowired com.dining.saas.module.account.service.AdminAccountService accounts;
    static final java.util.concurrent.atomic.AtomicReference<java.time.Instant> CHECK_TIME=new java.util.concurrent.atomic.AtomicReference<>();
    static final long M=Long.getLong("dining.test.opening-check-tenant",998482100L),A=M+1,S=M+2,T=M+3,O=M+10,F=Long.getLong("dining.test.opening-check-other-tenant",998482200L);
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired OpeningProfileService service;
    final Set<Long> owned=new LinkedHashSet<>();boolean limited;
    @BeforeEach void setup(){
        for(long m:List.of(M,F)){
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,m));jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",m,"OPENING_CHECK_"+m,"开业草稿合成");owned.add(m);FixtureEntitlements.active(jdbc,m);FixtureActors.admin(jdbc,m,m+1);
            for(long s:List.of(m+2,m+3)){jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,1)",s,m,"草稿测试店"+s);FixtureShopOpening.opened(jdbc,manager,m,s,s+50);FixtureShopCalendar.set(jdbc,manager,m,s,FixtureShopCalendar.allDay());}
            FixtureActors.admin(jdbc,m,m+10);jdbc.update("UPDATE admin_user SET real_name='负责人',is_super=0,scope_mode='ALL' WHERE id=?",m+10);
        }UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){CHECK_TIME.set(null);observed.afterProfileInsert=null;observed.afterUpdate=null;observed.afterQuery=null;UserContext.clear();TenantContext.clear();for(long m:owned){for(String t:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",m);FixtureEntitlements.cleanup(jdbc,m);jdbc.update("DELETE FROM merchant WHERE id=?",m);}}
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
    JsonNode post(String suffix,Object body){return request(M,A,path(S)+suffix,HttpMethod.POST,body);}
    ObjectNode check(String key){var view=read();return json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","记录本地检查").put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());}
    ObjectNode material(String key,String code){var view=read();var n=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","记录脱敏引用").put("checkCode",code).put("reference","材料编号 TEST-001").putNull("note");var sources=json.createArrayNode();for(var src:view.path("sourceVersions"))if(OpeningCheckInput.domains(code).contains(src.path("scopeType").asText()+"."+src.path("domain").asText()))sources.add(src.deepCopy());n.set("expectedSourceVersions",sources);return n;}
    void seedSources(){for(String d:OpeningCheckInput.ALL){var p=d.split("\\.");jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,?,?,?,1,NOW(3))",M,p[0],p[0].equals("TENANT")?M:S,p[1]);}}
    void awaitSourceWait(long connection)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(System.nanoTime()<until){if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads t ON t.THREAD_ID=l.THREAD_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='opening_source_revision' AND t.PROCESSLIST_ID=?",Integer.class,connection)>0){System.out.println("B1b observed real source lock wait blocker="+connection);return;}Thread.sleep(10);}fail("No actual source lock wait");}

    TransactionTemplate sourceTransaction(){var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);return tx;}
}

/** Shared tracked contract; concrete suites opt into these cases explicitly. */
abstract class OpeningCheckFlowCases extends OpeningCheckFlowFixture {
    @Test void actualHttpCheckPersistsOneUnknownSnapshotAndAllReadsAreSideEffectFree(){
        var body=check("check-one");var before=snapshot();var receipt=ok(post("/checks",body));var run=receipt.path("result");assertEquals(15,run.path("items").size());assertEquals("0",run.path("profileVersion").asText());assertEquals("opening-local-v1",run.path("checkerVersion").asText());
        for(var i:run.path("items")){assertEquals("UNKNOWN",i.path("evaluation").path("result").asText());assertEquals("WRITER_UNCOVERED",i.path("evaluation").path("sourceState").asText());assertEquals(run.path("checkedAt"),i.path("evaluation").path("evaluatedAt"));}
        var after=snapshot();var changed=new TreeSet<String>();before.forEach((k,v)->{if(!v.equals(after.get(k)))changed.add(k);});assertEquals(Set.of("shop_opening_check_run","opening_request","admin_operation_log"),changed);
        var view=read();assertEquals(run.path("id"),view.path("latestRunId"));assertEquals(4,view.path("supportedOperations").size());assertEquals("UNKNOWN",view.path("localReadiness").asText());assertFalse(view.path("canStartRehearsal").asBoolean());for(var i:view.path("items")){assertEquals(run.path("id"),i.path("last").path("runId"));assertEquals("STALE",i.path("effectiveState").asText());}
        var page=ok(get("/checks?pageSize=1"));assertEquals(1,page.path("total").asInt());assertEquals(15,page.path("records").get(0).path("unknownCount").asInt());assertEquals(run,ok(get("/checks/"+run.path("id").asText())).path("run"));assertTrue(ok(post("/checks",body)).path("replayed").asBoolean());assertEquals(run,ok(get("/requests/CHECK_RUN/check-one")).path("receipt").path("result"));assertEquals(after,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"APP_SUBJECT","APP_CATEGORY_TRADE","APP_PRIVACY_LOGIN","APP_AUTH_RELEASE","PAYMENT_REAL","SCAN_REAL","FULFILLMENT_REAL"}) void materialOnlyAppendsPendingAndOneSourceThenReplays(String checkCode){
        var body=material("material",checkCode);body.put("reference","  脱敏引用 <b>plain</b>  ").put("note","  ");var before=snapshot();var receipt=ok(post("/materials",body));var m=receipt.path("result");assertEquals("PENDING",m.path("status").asText());assertEquals("脱敏引用 <b>plain</b>",m.path("reference").asText());assertTrue(m.path("note").isNull());assertEquals("1",m.path("sourceVersions").get(OpeningCheckInput.domains(checkCode).indexOf("SHOP.MATERIAL")).path("revision").asText());
        var after=snapshot();var changed=new TreeSet<String>();before.forEach((k,v)->{if(!v.equals(after.get(k)))changed.add(k);});assertEquals(Set.of("shop_opening_material","opening_source_revision","opening_request","admin_operation_log"),changed);
        assertEquals(m,ok(get("/materials?checkCode="+checkCode)).path("records").get(0));assertEquals(m,ok(get("/requests/MATERIAL_ADD/material")).path("receipt").path("result"));assertTrue(ok(post("/materials",body)).path("replayed").asBoolean());var live=item(read(),checkCode).path("live");assertEquals("UNKNOWN",live.path("result").asText());assertEquals("MATERIAL_ONLY",live.path("evidenceLevel").asText());assertEquals(m.path("id"),live.path("material").path("id"));assertEquals(after,snapshot());
        ok(post("/materials",material("new-key",checkCode)));assertEquals(2,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='MATERIAL'",Integer.class,M));assertEquals(2,ok(get("/materials")).path("total").asInt());
    }
    @Test void originalRunAndReceiptSurviveProfileAndMaterialChangesAndOlderDetailUsesItsOwnRun(){
        var body=check("old");var original=ok(post("/checks",body));ok(put(intent("profile",0,O,"KDS")));ok(post("/materials",material("proof","APP_SUBJECT")));var latest=ok(post("/checks",check("new")));var before=snapshot();assertEquals(original.path("result"),ok(post("/checks",body)).path("result"));
        var detail=ok(get("/checks/"+original.path("resourceId").asText()));for(var i:detail.path("current"))assertEquals(original.path("resourceId"),i.path("last").path("runId"));assertEquals(latest.path("resourceId"),read().path("latestRunId"));
        assertFalse(item(read(),"TABLE_CONFIG").path("invalidationReasons").toString().contains("SOURCE_CHANGED"));assertEquals(before,snapshot());
        assertEquals(3014,code(post("/checks",((ObjectNode)body.deepCopy()).put("requestId","stale"))));assertEquals(before,snapshot());
    }
    @Test void materialSourceConflictKeepsOriginalPendingIntentWithoutAnyHalfWrite(){var body=material("late","SCAN_REAL");ok(post("/materials",material("first","APP_SUBJECT")));var before=snapshot();assertEquals(3014,code(post("/materials",body)));assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/MATERIAL_ADD/late")).path("state").asText());}
    @ParameterizedTest @ValueSource(strings={"missing","number","zero-revision","max-revision","leading","unsorted","duplicate","extra-source","missing-source","other-tenant","other-shop","wrong-domain","coverage","unknown-field","duplicate-json","trailing-json"}) void malformedSourceInputsCannotWrite(String kind){
        var body=check("malformed");var sources=(ArrayNode)body.get("expectedSourceVersions");var first=(ObjectNode)sources.get(0);Object raw=body;int expected=1000;
        switch(kind){case "missing"-> {body.remove("reason");expected=1001;}case "number"->first.put("scopeId",S);case "zero-revision"->first.put("revision","0");case "max-revision"->first.put("revision",Long.toString(Long.MAX_VALUE));case "leading"->first.put("scopeId","0"+S);case "unsorted"->{var x=sources.remove(0);sources.add(x);}case "duplicate"->sources.set(1,sources.get(0).deepCopy());case "extra-source"->sources.add(sources.get(0).deepCopy());case "missing-source"->sources.remove(0);case "other-tenant"->((ObjectNode)sources.get(7)).put("scopeId",Long.toString(F));case "other-shop"->first.put("scopeId",Long.toString(T));case "wrong-domain"->first.put("domain","APP");case "coverage"->{first.put("coverage","COMPLETE");expected=3014;}case "unknown-field"->body.put("result","PASS");case "duplicate-json"->raw=body.toString().replace("\"contractVersion\":1","\"contractVersion\":1,\"contractVersion\":1");case "trailing-json"->raw=body+" {}";}
        var before=snapshot();assertEquals(expected,code(post("/checks",raw)));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"missing-note","status","local-code","empty-reference","oversize-note","numeric-reference","missing-material-source"}) void materialShapeIsStrict(String kind){var b=material("bad","APP_SUBJECT");int expected=1000;switch(kind){case "missing-note"->{b.remove("note");expected=1001;}case "status"->b.put("status","VERIFIED");case "local-code"->b.put("checkCode","OWNER");case "empty-reference"->b.put("reference"," ");case "oversize-note"->b.put("note","x".repeat(1001));case "numeric-reference"->b.put("reference",123);case "missing-material-source"->((ArrayNode)b.get("expectedSourceVersions")).remove(0);}var before=snapshot();assertEquals(expected,code(post("/materials",b)));assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"/checks?x=1","/checks?page=1&page=2","/checks?pageSize=101","/checks?page=01","/checks?page=9223372036854775807&pageSize=100","/materials?checkCode=","/materials?checkCode=OWNER","/materials?checkCode=APP_SUBJECT&checkCode=SCAN_REAL","/checks/01","/requests/CHECK_RUN/bad!"}) void readQueryShapesAreStrict(String suffix){assertEquals(1000,code(get(suffix)));}
    @Test void crossTenantScopedAndRevokedActorCannotReadOrReplay(){
        var b=check("own");var original=ok(post("/checks",b));limitActor();var before=snapshot();for(long shop:List.of(T,F+2,99999999L))assertEquals(2003,code(request(M,A,path(shop)+"/checks",HttpMethod.GET,null)));assertEquals(2003,code(request(F,F+1,path(F+2)+"/checks/"+original.path("resourceId").asText(),HttpMethod.GET,null)));assertEquals("NOT_FOUND",ok(request(M,A,path(S)+"/requests/CHECK_RUN/no-key",HttpMethod.GET,null)).path("state").asText());assertEquals(before,snapshot());
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=?",M);before=snapshot();assertEquals(2003,code(get("/requests/CHECK_RUN/own")));assertEquals(2003,code(post("/checks",b)));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"NO_GUARD","ENDED","PAUSED","ARCHIVED"}) void checkingIsAvailableForMaintenanceEvenWhenSalesAreRestricted(String state){switch(state){case "NO_GUARD"->jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);case "ENDED"->jdbc.update("UPDATE merchant_subscription SET status='ENDED' WHERE merchant_id=?",M);case "PAUSED"->jdbc.update("UPDATE shop SET business_status=0 WHERE id=?",S);case "ARCHIVED"->jdbc.update("UPDATE shop SET archived_at=NOW(3),business_status=0 WHERE id=?",S);}ok(post("/checks",check("maintain")));}
    @ParameterizedTest @ValueSource(strings={"run-hash","run-actor","input-hashes","run-item","request-hash","request-input","request-resource"}) void corruptedImmutableCheckNeverReexecutes(String kind){var b=check("corrupt");ok(post("/checks",b));switch(kind){case "run-hash"->jdbc.update("UPDATE shop_opening_check_run SET result_hash=REPEAT('a',64) WHERE merchant_id=?",M);case "run-actor"->jdbc.update("UPDATE shop_opening_check_run SET actor_id=actor_id+1 WHERE merchant_id=?",M);case "input-hashes"->jdbc.update("UPDATE shop_opening_check_run SET input_hashes_json=JSON_ARRAY() WHERE merchant_id=?",M);case "run-item"->jdbc.update("UPDATE shop_opening_check_run SET results_json=JSON_SET(results_json,'$[0].evaluation.result','PASS') WHERE merchant_id=?",M);case "request-hash"->jdbc.update("UPDATE opening_request SET result_hash=REPEAT('a',64) WHERE merchant_id=?",M);case "request-input"->jdbc.update("UPDATE opening_request SET input_json=JSON_SET(input_json,'$.reason','tampered') WHERE merchant_id=?",M);case "request-resource"->jdbc.update("UPDATE opening_request SET resource_id='1' WHERE merchant_id=?",M);}var before=snapshot();assertEquals(3013,code(get("/checks")));assertEquals(3013,code(get("")));assertEquals(3013,code(get("/requests/CHECK_RUN/corrupt")));assertEquals(3013,code(post("/checks",b)));assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"text","status","source","request","actor"}) void corruptedMaterialIsNotDisplayedOrReexecuted(String kind){var b=material("bad-proof","APP_SUBJECT");ok(post("/materials",b));switch(kind){case "text"->jdbc.update("UPDATE shop_opening_material SET reference_text='changed' WHERE merchant_id=?",M);case "status"->jdbc.update("UPDATE shop_opening_material SET status='VERIFIED' WHERE merchant_id=?",M);case "source"->jdbc.update("UPDATE shop_opening_material SET source_versions_json=JSON_ARRAY() WHERE merchant_id=?",M);case "request"->jdbc.update("UPDATE opening_request SET result_hash=REPEAT('a',64) WHERE merchant_id=?",M);case "actor"->jdbc.update("UPDATE shop_opening_material SET actor_id=actor_id+1 WHERE merchant_id=?",M);}var before=snapshot();assertEquals(3013,code(get("/materials")));assertEquals(3013,code(get("")));assertEquals(3013,code(post("/materials",b)));assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"check-run","check-request","check-audit","check-context","material-source","material-row","material-request","material-audit","material-context"}) void actualPostWriteFailureRollsBackEveryTableAndSameKeyCanRecover(String kind){
        boolean check=kind.startsWith("check-");var b=check?check("atomic"):material("atomic","APP_SUBJECT");String route=check?"/checks":"/materials",operation=check?"CHECK_RUN":"MATERIAL_ADD";String sql=kind.endsWith("run")?"INSERT INTO shop_opening_check_run":kind.endsWith("source")?"INSERT INTO opening_source_revision":kind.endsWith("row")?"INSERT INTO shop_opening_material":kind.endsWith("request")?"INSERT INTO opening_request":"INSERT INTO admin_operation_log";var hit=new java.util.concurrent.atomic.AtomicBoolean();var before=snapshot();
        observed.afterUpdate=q->{if(q.startsWith(sql)&&hit.compareAndSet(false,true)){if(kind.endsWith("context"))TenantContext.setTenantId(F);else throw new IllegalStateException("AFTER_REAL_WRITE_"+kind);}};
        assertNotEquals(0,code(post(route,b)));observed.afterUpdate=null;assertTrue(hit.get());assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/"+operation+"/atomic")).path("state").asText());assertFalse(ok(post(route,b)).path("replayed").asBoolean());
    }
    @Test void concurrentOriginalKeyWritesOnceAndMaterialCasSerializesDifferentKeys()throws Exception{var pool=Executors.newFixedThreadPool(2);try{var b=check("race");var start=new CountDownLatch(1);var a=pool.submit(()->{start.await();return post("/checks",b);});var c=pool.submit(()->{start.await();return post("/checks",b);});start.countDown();var one=ok(a.get(15,TimeUnit.SECONDS));var two=ok(c.get(15,TimeUnit.SECONDS));assertNotEquals(one.path("replayed").asBoolean(),two.path("replayed").asBoolean());assertEquals(1,ok(get("/checks")).path("total").asInt());
        var m=material("a","APP_SUBJECT");var n=m.deepCopy().put("requestId","b");var gate=new CountDownLatch(1);var x=pool.submit(()->{gate.await();return post("/materials",m);});var y=pool.submit(()->{gate.await();return post("/materials",n);});gate.countDown();assertEquals(Set.of(0,3014),Set.of(code(x.get(15,TimeUnit.SECONDS)),code(y.get(15,TimeUnit.SECONDS))));assertEquals(1,ok(get("/materials")).path("total").asInt());
    }finally{pool.shutdownNow();}}
    @Test void originalKeyConflictAcrossShopAndActorHasSafeNotFound(){jdbc.update("UPDATE admin_user SET is_super=1 WHERE id=?",O);var b=check("key");ok(post("/checks",b));var other=b.deepCopy();var v=ok(request(M,A,path(T),HttpMethod.GET,null));other.set("expectedSourceVersions",v.path("sourceVersions"));var before=snapshot();assertEquals(3014,code(request(M,A,path(T)+"/checks",HttpMethod.POST,other)));assertEquals("NOT_FOUND",ok(request(M,A,path(T)+"/requests/CHECK_RUN/key",HttpMethod.GET,null)).path("state").asText());assertEquals("NOT_FOUND",ok(request(M,O,path(S)+"/requests/CHECK_RUN/key",HttpMethod.GET,null)).path("state").asText());assertEquals(before,snapshot());}
    @Test void sourceChangeBetweenV0AndV1RefusesCheckWithoutAddingAnyRecord()throws Exception{
        seedSources();var body=check("between");var worker=Executors.newSingleThreadExecutor();var hit=new java.util.concurrent.atomic.AtomicBoolean();
        observed.afterQuery=(q,args)->{if(q.startsWith("SELECT revision FROM opening_source_revision")&&args.length==4&&"STAFF".equals(args[3])&&hit.compareAndSet(false,true)){try{worker.submit(()->jdbc.update("UPDATE opening_source_revision SET revision=2 WHERE merchant_id=? AND domain='MENU'",M)).get(5,TimeUnit.SECONDS);}catch(Exception e){throw new RuntimeException(e);}}};
        try{assertEquals(3014,code(post("/checks",body)));assertTrue(hit.get());assertEquals(0,ok(get("/checks")).path("total").asInt());assertEquals(2,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",Integer.class,M));assertEquals("NOT_FOUND",ok(get("/requests/CHECK_RUN/between")).path("state").asText());}finally{observed.afterQuery=null;worker.shutdownNow();}
    }
    @Test void sourceWriterCommitsWhileCheckWaitsAtTailThenCheckRejectsV2()throws Exception{
        seedSources();var body=check("tail");var worker=Executors.newSingleThreadExecutor();var pending=new java.util.concurrent.atomic.AtomicReference<Future<JsonNode>>();var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try{tx.execute(t->{jdbc.update("UPDATE opening_source_revision SET revision=2 WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='MENU'",M,S);long connection=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);pending.set(worker.submit(()->post("/checks",body)));try{awaitSourceWait(connection);}catch(Exception e){throw new RuntimeException(e);}return null;});assertEquals(3014,code(pending.get().get(10,TimeUnit.SECONDS)));assertEquals(0,ok(get("/checks")).path("total").asInt());assertEquals("NOT_FOUND",ok(get("/requests/CHECK_RUN/tail")).path("state").asText());}finally{worker.shutdownNow();}
    }
    @Test void checkSourceShareLockCommitsOldSnapshotBeforeWaitingWriterAdvances()throws Exception{
        seedSources();var body=check("held");var reached=new CountDownLatch(1);var release=new CountDownLatch(1);var connection=new java.util.concurrent.atomic.AtomicLong();var workers=Executors.newFixedThreadPool(2);
        observed.afterQuery=(q,args)->{if(q.startsWith("SELECT revision")&&q.contains("FROM opening_source_revision")&&q.contains("FOR SHARE")&&"STAFF".equals(args[3])){observed.afterQuery=null;connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));reached.countDown();try{if(!release.await(8,TimeUnit.SECONDS))throw new AssertionError("source holder not released");}catch(InterruptedException e){throw new RuntimeException(e);}}};
        try{var check=workers.submit(()->post("/checks",body));assertTrue(reached.await(5,TimeUnit.SECONDS));var writer=workers.submit(()->jdbc.update("UPDATE opening_source_revision SET revision=2 WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='MENU'",M,S));awaitSourceWait(connection.get());release.countDown();var original=ok(check.get(10,TimeUnit.SECONDS));assertEquals(1,writer.get(10,TimeUnit.SECONDS));var menu=item(read(),"MENU");assertEquals("STALE",menu.path("effectiveState").asText());assertTrue(menu.path("invalidationReasons").toString().contains("SOURCE_CHANGED"));assertEquals("1",original.path("result").path("sourceVersions").get(3).path("revision").asText());assertEquals("2",menu.path("live").path("sourceVersions").get(0).path("revision").asText());}finally{release.countDown();observed.afterQuery=null;workers.shutdownNow();}
    }
    @Test void materialExistingSourceUpdateFailureRollsBackAndSameOriginalCanRecover(){
        ok(post("/materials",material("first","APP_SUBJECT")));var b=material("next","APP_SUBJECT");var before=snapshot();var hit=new java.util.concurrent.atomic.AtomicBoolean();observed.afterUpdate=q->{if(q.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("AFTER_REAL_MATERIAL_UPDATE");};
        assertNotEquals(0,code(post("/materials",b)));observed.afterUpdate=null;assertTrue(hit.get());assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/MATERIAL_ADD/next")).path("state").asText());ok(post("/materials",b));assertEquals(2,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='MATERIAL'",Integer.class,M));
    }
    @Test void materialPersistentUpperBoundaryRefusesWithoutChangingRows(){
        jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,'MATERIAL',9223372036854775806,NOW(3))",M,S);var b=material("max","APP_SUBJECT");var before=snapshot();assertEquals(3014,code(post("/materials",b)));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"PROFILE_SAVE","CHECK_RUN","MATERIAL_ADD"}) void damagedPayloadHashIsCorruptionForBothGetAndOriginalReplay(String operation){
        ObjectNode b=operation.equals("PROFILE_SAVE")?intent("payload",0,O,"KDS"):operation.equals("CHECK_RUN")?check("payload"):material("payload","APP_SUBJECT");String suffix=operation.equals("PROFILE_SAVE")?"/profile":operation.equals("CHECK_RUN")?"/checks":"/materials";HttpMethod method=operation.equals("PROFILE_SAVE")?HttpMethod.PUT:HttpMethod.POST;
        ok(request(M,A,path(S)+suffix,method,b));jdbc.update("UPDATE opening_request SET payload_hash=REPEAT('a',64) WHERE merchant_id=? AND operation=? AND request_id='payload'",M,operation);var before=snapshot();assertEquals(3013,code(get("/requests/"+operation+"/payload")));assertEquals(3013,code(request(M,A,path(S)+suffix,method,b)));assertEquals(before,snapshot());
    }
    @Test void deletingHistoricalActorDoesNotEraseImmutableRunOrMaterialForCurrentAuthorizedManager(){
        var original=ok(post("/checks",check("history")));var material=ok(post("/materials",material("history","APP_SUBJECT")));jdbc.update("UPDATE admin_user SET is_super=1 WHERE id=?",O);jdbc.update("DELETE FROM admin_user WHERE merchant_id=? AND id=?",M,A);var before=snapshot();
        assertEquals(original.path("result"),ok(request(M,O,path(S)+"/checks/"+original.path("resourceId").asText(),HttpMethod.GET,null)).path("run"));assertEquals(material.path("result"),ok(request(M,O,path(S)+"/materials",HttpMethod.GET,null)).path("records").get(0));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"check-list","check-detail","material-list","check-save","material-save","check-receipt","material-receipt"}) void scopedManagerCanUseEachOpeningRouteWithinAssignedShop(String route){
        var cb=check("scoped-check");var cr=ok(post("/checks",cb));var mb=material("scoped-material","APP_SUBJECT");ok(post("/materials",mb));limitActor();var before=snapshot();
        JsonNode result=switch(route){
            case "check-list" -> get("/checks");case "check-detail" -> get("/checks/"+cr.path("resourceId").asText());case "material-list" -> get("/materials");
            case "check-save" -> post("/checks",cb);case "material-save" -> post("/materials",mb);case "check-receipt" -> get("/requests/CHECK_RUN/scoped-check");default -> get("/requests/MATERIAL_ADD/scoped-material");
        };ok(result);assertEquals(before,snapshot());
        jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);before=snapshot();assertEquals(2003,code(get("/checks")));assertEquals(2003,code(get("/checks/"+cr.path("resourceId").asText())));assertEquals(2003,code(get("/materials")));assertEquals(2003,code(post("/checks",cb)));assertEquals(2003,code(post("/materials",mb)));assertEquals(before,snapshot());
    }
    @Test void scopedManagerCreatesNewCheckAndMaterialButCannotUseAnotherShop(){
        limitActor();var cr=ok(post("/checks",check("set-new-check")));var mr=ok(post("/materials",material("set-new-material","APP_SUBJECT")));assertEquals(1,ok(get("/checks")).path("total").asInt());assertEquals(1,ok(get("/materials")).path("total").asInt());
        var before=snapshot();for(long shop:List.of(T,F+2)){
            assertEquals(2003,code(request(M,A,path(shop)+"/checks/"+cr.path("resourceId").asText(),HttpMethod.GET,null)));
            assertEquals(2003,code(request(M,A,path(shop)+"/materials",HttpMethod.GET,null)));
            assertEquals(2003,code(request(M,A,path(shop)+"/checks",HttpMethod.POST,check("foreign-check"))));
            assertEquals(2003,code(request(M,A,path(shop)+"/materials",HttpMethod.POST,material("foreign-material","APP_SUBJECT"))));
        }assertEquals(before,snapshot());assertEquals("PENDING",mr.path("result").path("status").asText());
    }
    @Test void savedRunExpiresExactlyAtServiceBoundaryWithoutMutatingOriginal(){
        long boundary=java.time.Instant.parse("2026-11-09T04:00:00Z").toEpochMilli();FixtureEntitlements.cleanup(jdbc,M);FixtureEntitlements.active(jdbc,M,FixtureEntitlements.START,boundary,boundary);
        CHECK_TIME.set(java.time.Instant.ofEpochMilli(boundary-1));var b=check("boundary");var saved=ok(post("/checks",b));var run=saved.path("result");var before=snapshot();var original=run.path("items").get(0).path("evaluation");assertEquals(boundary,original.path("validUntil").asLong());assertFalse(item(read(),"SERVICE").path("invalidationReasons").toString().contains("TIME_BOUNDARY_REACHED"));
        CHECK_TIME.set(java.time.Instant.ofEpochMilli(boundary));var current=item(read(),"SERVICE");assertTrue(current.path("invalidationReasons").toString().contains("TIME_BOUNDARY_REACHED"));assertEquals("STALE",current.path("effectiveState").asText());assertEquals("UNKNOWN",current.path("effectiveResult").asText());assertEquals(original,current.path("last").path("original"));
        assertEquals(run,ok(get("/checks/"+run.path("id").asText())).path("run"));assertEquals(run,ok(get("/requests/CHECK_RUN/boundary")).path("receipt").path("result"));assertEquals(run,ok(post("/checks",b)).path("result"));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"FULFILLMENT:0","FULFILLMENT:-1","FULFILLMENT:9223372036854775807","OWNER:0","OWNER:-1","OWNER:9223372036854775807","OWNER:9223372036854775806","FULFILLMENT:9223372036854775806"}) void profileSourceCorruptionAndExhaustionHaveDistinctErrors(String example){
        var old=intent("profile-original",0,O,"KDS");var original=ok(put(old));var parts=example.split(":");long revision=Long.parseLong(parts[1]);jdbc.update("UPDATE opening_source_revision SET revision=? WHERE merchant_id=? AND domain=?",revision,M,parts[0]);var before=snapshot();
        assertEquals(original.path("result"),ok(put(old)).path("result"));assertEquals(original.path("result"),ok(get("/requests/PROFILE_SAVE/profile-original")).path("receipt").path("result"));assertEquals(revision==Long.MAX_VALUE-1?3014:3013,code(put(intent("profile-next",1,O,"PRINT"))));assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/PROFILE_SAVE/profile-next")).path("state").asText());
    }
    @Test void sourceTailDeduplicatesSortsAndLocksAllBeforeAdvancing(){
        TenantContext.setTenantId(M);var locks=new ArrayList<String>();var writing=new java.util.concurrent.atomic.AtomicBoolean();
        observed.afterQuery=(q,args)->{if(q.startsWith("SELECT revision FROM opening_source_revision")&&q.contains("FOR ")){assertFalse(writing.get());locks.add(args[1]+"."+args[3]+(q.endsWith("FOR UPDATE")?":X":":S"));}};
        observed.afterUpdate=q->{if(q.startsWith("INSERT INTO opening_source_revision"))writing.set(true);};
        var result=sourceTransaction().execute(t->{var p=sources.plan(M);assertSame(p,sources.plan(M));p.fence(sources.read(M,S,List.of("TENANT.APP","SHOP.OWNER"),true));p.advance(OpeningSourceTx.Key.shop(M,S,"OWNER")).advance(OpeningSourceTx.Key.shop(M,S,"FULFILLMENT")).advance(OpeningSourceTx.Key.shop(M,S,"OWNER"));return p.finish(1794189600000L);});observed.afterQuery=null;observed.afterUpdate=null;
        assertEquals(List.of("SHOP.FULFILLMENT:X","SHOP.OWNER:X","TENANT.APP:S"),locks);assertEquals(3,result.before().size());assertTrue(result.before().stream().allMatch(v->v.revision()==null));assertEquals(List.of("1","1"),result.after().stream().filter(v->v.revision()!=null).map(v->v.revision()).toList());assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"missing-finish","twice","late-key","late-read","mixed-tenant"}) void invalidSourceLifecycleRollsBackEvenWhenInnerErrorIsCaught(String mode){
        TenantContext.setTenantId(M);var before=snapshot();assertThrows(IllegalStateException.class,()->sourceTransaction().execute(t->{jdbc.update("UPDATE shop SET name='rollback-marker' WHERE merchant_id=? AND id=?",M,S);var p=sources.plan(M).advance(OpeningSourceTx.Key.shop(M,S,"OWNER"));if(mode.equals("missing-finish"))return null;p.finish(1794189600000L);
            assertThrows(IllegalStateException.class,()->{switch(mode){case "twice"->p.finish(1794189600000L);case "late-key"->p.advance(OpeningSourceTx.Key.shop(M,S,"MATERIAL"));case "late-read"->sources.read(M,S,List.of("SHOP.OWNER"),true);default->sources.plan(F);}});return null;}));assertEquals(before,snapshot());
        sourceTransaction().execute(t->{sources.plan(M).advance(OpeningSourceTx.Key.shop(M,S,"OWNER")).finish(1794189600000L);return null;});assertEquals(1,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='OWNER'",Integer.class,M));
    }
    @Test void sourcePlanRejectsNonRcReadOnlyAndMissingTransaction(){
        TenantContext.setTenantId(M);assertThrows(IllegalStateException.class,()->sources.plan(M));for(int isolation:List.of(TransactionDefinition.ISOLATION_REPEATABLE_READ,TransactionDefinition.ISOLATION_SERIALIZABLE)){var tx=sourceTransaction();tx.setIsolationLevel(isolation);assertThrows(IllegalStateException.class,()->tx.execute(t->sources.plan(M)));}var tx=sourceTransaction();tx.setReadOnly(true);assertThrows(IllegalStateException.class,()->tx.execute(t->sources.plan(M)));
    }
    @Test void sourcePlanSuspendsAndResumesWithActualJdbcTransactions(){
        TenantContext.setTenantId(M);var outer=sourceTransaction();var inner=sourceTransaction();var held=new java.util.concurrent.atomic.AtomicReference<OpeningSourceTx.Plan>();
        outer.execute(t->{var p=sources.plan(M).advance(OpeningSourceTx.Key.shop(M,S,"OWNER"));held.set(p);inner.execute(x->{var q=sources.plan(M);assertNotSame(p,q);q.advance(OpeningSourceTx.Key.shop(M,T,"MATERIAL")).finish(1794189600000L);return null;});assertSame(p,sources.plan(M));p.finish(1794189600000L);return null;});
        assertThrows(IllegalStateException.class,()->held.get().finish(1794189600000L));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"missing-existing","appeared","different"}) void sourceFenceDistinguishesLostPersistentRowFromOrdinaryChange(String mode){
        seedSources();var vector=sources.read(M,S,List.of("SHOP.MENU"),true);if(mode.equals("appeared")){jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",M);vector=sources.read(M,S,List.of("SHOP.MENU"),true);jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,'MENU',1,NOW(3))",M,S);}else if(mode.equals("missing-existing"))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",M);else jdbc.update("UPDATE opening_source_revision SET revision=2 WHERE merchant_id=? AND domain='MENU'",M);
        TenantContext.setTenantId(M);var before=snapshot();var expected=vector;var error=assertThrows(com.dining.saas.common.BizException.class,()->sourceTransaction().execute(t->sources.plan(M).fence(expected).finish(1794189600000L)));assertEquals(mode.equals("missing-existing")?3013:3014,error.getCode());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"first","second"}) void bothProfileSourceWritesParticipateInAtomicRollback(String point){
        ok(put(intent("seed",0,O,"KDS")));var before=snapshot();var count=new java.util.concurrent.atomic.AtomicInteger();int failAt=point.equals("first")?1:2;observed.afterUpdate=q->{if(q.startsWith("UPDATE opening_source_revision")&&count.incrementAndGet()==failAt)throw new IllegalStateException("AFTER_SOURCE_"+point);};assertNotEquals(0,code(put(intent("fail",1,O,"PRINT"))));observed.afterUpdate=null;assertEquals(failAt,count.get());assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/PROFILE_SAVE/fail")).path("state").asText());ok(put(intent("fail",1,O,"PRINT")));assertEquals(List.of(2L,2L),jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? ORDER BY domain",Long.class,M));
    }
    @Test void observedOpeningRowMapperReadsStopAtSourceTail(){
        for(String operation:List.of("PROFILE_SAVE","CHECK_RUN","MATERIAL_ADD")){var b=operation.equals("PROFILE_SAVE")?intent("tail-profile",0,O,"KDS"):operation.equals("CHECK_RUN")?check("tail-check"):material("tail-material","APP_SUBJECT");var started=new java.util.concurrent.atomic.AtomicBoolean();var forbidden=new ArrayList<String>();observed.afterQuery=(q,args)->{if(q.startsWith("SELECT revision")&&q.contains("FROM opening_source_revision")){if(q.contains("FOR "))started.set(true);}else if(started.get())forbidden.add(q);};
            try{ok(operation.equals("PROFILE_SAVE")?put(b):post(operation.equals("CHECK_RUN")?"/checks":"/materials",b));}finally{observed.afterQuery=null;}assertTrue(started.get());assertTrue(forbidden.isEmpty(),forbidden.toString());
        }
    }
    @ParameterizedTest @ValueSource(strings={"PROFILE_SAVE","CHECK_RUN","MATERIAL_ADD"}) void identityDriftAtCommitKeepsUnauthorizedErrorAfterSourceIntegration(String operation){
        var b=operation.equals("PROFILE_SAVE")?intent("drift",0,O,"KDS"):operation.equals("CHECK_RUN")?check("drift"):material("drift","APP_SUBJECT");var before=snapshot();observed.afterUpdate=q->{if(q.startsWith("INSERT INTO admin_operation_log"))TenantContext.setTenantId(F);};
        try{assertEquals(2001,code(operation.equals("PROFILE_SAVE")?put(b):post(operation.equals("CHECK_RUN")?"/checks":"/materials",b)));}finally{observed.afterUpdate=null;}assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/"+operation+"/drift")).path("state").asText());ok(operation.equals("PROFILE_SAVE")?put(b):post(operation.equals("CHECK_RUN")?"/checks":"/materials",b));
    }
    @ParameterizedTest @ValueSource(strings={"facts","item-only","v1","v2"}) void disappearingKnownSourceAfterV0IsCorruptionRatherThanOrdinaryCas(String point){
        seedSources();var b=check("lost-after-v0");var before=snapshot();before.remove("opening_source_revision");var hit=new java.util.concurrent.atomic.AtomicBoolean();var written=new java.util.concurrent.atomic.AtomicBoolean();var staff=new java.util.concurrent.atomic.AtomicInteger();var menu=new java.util.concurrent.atomic.AtomicInteger();var worker=Executors.newSingleThreadExecutor();
        observed.afterUpdate=q->{if(q.startsWith("INSERT INTO admin_operation_log"))written.set(true);};
        observed.afterQuery=(q,args)->{if(args.length!=4)return;
            boolean finalCapture=point.equals("v2")&&written.get()&&q.startsWith("SELECT revision,updated_at FROM opening_source_revision")&&!q.contains("FOR ");
            if(!finalCapture&&!q.startsWith("SELECT revision FROM opening_source_revision"))return;
            int n="STAFF".equals(args[3])?staff.incrementAndGet():0;int m="MENU".equals(args[3])?menu.incrementAndGet():0;
            boolean remove=point.equals("v2")?finalCapture&&"STAFF".equals(args[3])&&!hit.get():point.equals("item-only")?m==1:n==(point.equals("facts")?1:4);boolean restore=point.equals("item-only")&&m==2;
            if(remove||restore){try{worker.submit(()->{if(remove){jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",M);hit.set(true);}else jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,'MENU',1,NOW(3))",M,S);}).get(5,TimeUnit.SECONDS);}catch(Exception e){throw new RuntimeException(e);}}};
        try{var response=post("/checks",b);assertAll(()->assertTrue(hit.get(),"the source loss must actually be injected"),()->assertEquals(3013,code(response)));}finally{observed.afterQuery=null;observed.afterUpdate=null;worker.shutdownNow();}var after=snapshot();after.remove("opening_source_revision");assertEquals(before,after);assertEquals(point.equals("item-only")?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",Integer.class,M));assertEquals(0,ok(get("/checks")).path("total").asInt());assertEquals("NOT_FOUND",ok(get("/requests/CHECK_RUN/lost-after-v0")).path("state").asText());
    }
    @ParameterizedTest @ValueSource(ints={1,2}) void disappearingMaterialSourceAfterV0NeverCreatesAReplacementRow(int point){
        seedSources();var b=material("lost-material","APP_SUBJECT");var before=snapshot();before.remove("opening_source_revision");var count=new java.util.concurrent.atomic.AtomicInteger();var worker=Executors.newSingleThreadExecutor();
        observed.afterQuery=(q,args)->{if(q.startsWith("SELECT revision FROM opening_source_revision")&&args.length==4&&"APP".equals(args[3])&&count.incrementAndGet()==point){try{worker.submit(()->jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='MATERIAL'",M)).get(5,TimeUnit.SECONDS);}catch(Exception e){throw new RuntimeException(e);}}};
        try{assertEquals(3013,code(post("/materials",b)));assertTrue(count.get()>=point);}finally{observed.afterQuery=null;worker.shutdownNow();}var after=snapshot();after.remove("opening_source_revision");assertEquals(before,after);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_material WHERE merchant_id=?",Integer.class,M));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=? AND domain='MATERIAL'",Integer.class,M));assertEquals("NOT_FOUND",ok(get("/requests/MATERIAL_ADD/lost-material")).path("state").asText());
    }
    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"}) void clientClaimOfDeletedSourceIsOnlyAnOrdinaryCasMismatch(String operation){
        seedSources();var b=operation.equals("CHECK_RUN")?check("client-old"):material("client-old","APP_SUBJECT");jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='MATERIAL'",M);var before=snapshot();assertEquals(3014,code(post(operation.equals("CHECK_RUN")?"/checks":"/materials",b)));assertEquals(before,snapshot());assertEquals("NOT_FOUND",ok(get("/requests/"+operation+"/client-old")).path("state").asText());
    }
}

class OpeningCheckFlowTest extends OpeningCheckFlowCases {}
