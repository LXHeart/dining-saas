package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.dto.DefaultSkuResult;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class DefaultSkuTest extends OpeningWriterW3Fixture {
    @Autowired TestRestTemplate http;
    @Autowired JwtUtil jwt;
    @BeforeEach void defaultable() {
        jdbc.update("DELETE FROM dish_spec WHERE merchant_id=?",M);
        jdbc.update("DELETE FROM sku WHERE merchant_id=?",M);
    }
    String path(){return "/admin/dish/"+DISH+"/default-sku";}
    JsonNode call(String path,String body,String header,boolean imp) {
        var h=new HttpHeaders();h.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),imp,0,0));h.setContentType(MediaType.APPLICATION_JSON);
        if(header!=null)h.set("Idempotency-Key",header);
        var r=http.exchange(java.net.URI.create(http.getRootUri()+path),HttpMethod.PUT,new HttpEntity<>(body,h),JsonNode.class);
        assertEquals(HttpStatus.OK,r.getStatusCode());assertNotNull(r.getBody());return r.getBody();
    }
    void unchangedExcept(Map<String,String> before,String... excluded) {
        var after=snapshot();for(String name:excluded){before.remove(name);after.remove(name);}assertEquals(before,after);
    }
    @Test void realHttpCreatesThenReusesExactRowWithoutTouchingOtherFacts() {
        var before=snapshot();var first=call(path(),"{}",null,false);assertEquals(0,first.path("code").asInt(),first.toString());var result=first.path("data");
        assertEquals(Set.of("dishId","shopId","skuId","specSignature","skuCode","priceDelta","status","created"),fieldNames(result));
        assertEquals(Long.toString(DISH),result.path("dishId").asText());assertEquals(Long.toString(S),result.path("shopId").asText());assertTrue(result.path("skuId").isTextual());
        assertEquals("",result.path("specSignature").asText());assertTrue(result.path("skuCode").isNull());assertTrue(result.path("priceDelta").isIntegralNumber());assertEquals(0,result.path("priceDelta").asInt());assertEquals(1,result.path("status").asInt());assertTrue(result.path("created").asBoolean());
        var rows=jdbc.queryForList("SELECT * FROM sku WHERE merchant_id=?",M);assertEquals(1,rows.size());assertEquals(Long.parseLong(result.path("skuId").asText()),rows.get(0).get("id"));
        var second=call(path(),"{}",null,false);assertEquals(0,second.path("code").asInt());assertEquals(result.path("skuId"),second.path("data").path("skuId"));assertFalse(second.path("data").path("created").asBoolean());
        assertEquals(rows,jdbc.queryForList("SELECT * FROM sku WHERE merchant_id=?",M));assertEquals(Map.of("SHOP:"+S+":MENU",2L),sources());unchangedExcept(before,"sku","opening_source_revision");
    }
    private Set<String> fieldNames(JsonNode node){var keys=new HashSet<String>();node.fieldNames().forEachRemaining(keys::add);return keys;}
    @ParameterizedTest @NullSource @ValueSource(strings={"","  ORIGINAL  ","内部编码"})
    void existingCodeAndTimestampsArePreserved(String code) {
        jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,sku_code,created_at,updated_at) VALUES(?,?,?,'',?,'2020-01-02 03:04:05.006','2020-02-03 04:05:06.007')",SKU,M,DISH,code);
        var before=snapshot();var result=dishes.ensureDefaultSku(DISH);assertEquals(new DefaultSkuResult(""+DISH,""+S,""+SKU,"",code,0,1,false),result);unchangedExcept(before,"opening_source_revision");
    }
    @ParameterizedTest @ValueSource(strings={"ACTIVE_SPEC","INVALID_SPEC","COMBO","BAD_TYPE","COMPLEX","WHITESPACE","DISABLED_SKU","BAD_STATUS","DELTA","MULTIPLE","FOREIGN_SKU","FOREIGN_SPEC"})
    void unsupportedTargetsRejectWithoutRepair(String kind) {
        switch(kind) {
            case "ACTIVE_SPEC","INVALID_SPEC","FOREIGN_SPEC" -> jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,status) VALUES(?,?,?,'Size','Small',?)",SPEC,kind.equals("FOREIGN_SPEC")?OTHER:M,DISH,kind.equals("INVALID_SPEC")?2:1);
            case "COMBO","BAD_TYPE" -> jdbc.update("UPDATE dish SET type=? WHERE id=?",kind.equals("COMBO")?2:3,DISH);
            default -> {
                jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,?,?,?)",SKU,kind.equals("FOREIGN_SKU")?OTHER:M,DISH,kind.equals("COMPLEX")?"size=small":kind.equals("WHITESPACE")?" ":"",kind.equals("DELTA")?1:0,kind.equals("DISABLED_SKU")?0:kind.equals("BAD_STATUS")?2:1);
                if(kind.equals("MULTIPLE"))jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature) VALUES(?,?,?,'large')",SKU+1,M,DISH);
            }
        }
        var before=snapshot();assertEquals(3013,assertThrows(BizException.class,()->dishes.ensureDefaultSku(DISH)).getCode());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"DISABLED_SPEC","ZERO_PRICE","BAD_PRICE","OFF_SHELF","SOLD_OUT"})
    void configurationDoesNotInventSalesEligibility(String kind) {
        switch(kind) {
            case "DISABLED_SPEC" -> jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,status) VALUES(?,?,?,'Old','Old',0)",SPEC,M,DISH);
            case "ZERO_PRICE","BAD_PRICE" -> jdbc.update("UPDATE dish SET price=? WHERE id=?",kind.equals("ZERO_PRICE")?0:-1,DISH);
            case "OFF_SHELF" -> jdbc.update("UPDATE dish SET status=0 WHERE id=?",DISH);
            default -> jdbc.update("UPDATE dish SET sold_out=1 WHERE id=?",DISH);
        }
        var before=snapshot();assertTrue(dishes.ensureDefaultSku(DISH).created());unchangedExcept(before,"sku","opening_source_revision");
    }
    @ParameterizedTest @NullSource @ValueSource(strings={""," ","null","[]","1","\"x\"","{\"requestId\":\"key\"}","{\"priceDelta\":0}","{\"merchantId\":1}","{\"x\":1,\"x\":2}","{} {}"})
    void malformedHttpBodyCannotWrite(String body) {
        var before=snapshot();assertEquals(body==null||body.isEmpty()?1001:1000,call(path(),body,null,false).path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void queryKeyAndLargeBodyAreRejected() {
        var before=snapshot();assertEquals(1000,call(path()+"?x=1","{}",null,false).path("code").asInt());
        assertEquals(1000,call(path(),"{}","local-key",false).path("code").asInt());assertEquals(1000,call(path()," ".repeat(16384)+"{}",null,false).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"application/*","*/*","text/plain","broken","application/problem+json"})
    void nonJsonContentTypeCannotWrite(String type) throws Exception {
        var before=snapshot();var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(http.getRootUri()+path()))
                .header("Authorization","Bearer "+jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0))
                .header("Content-Type",type).PUT(java.net.http.HttpRequest.BodyPublishers.ofString("{}")).build();
        {
            var client=java.net.http.HttpClient.newHttpClient();
            var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertAll(() -> assertEquals(1000,json.readTree(response.body()).path("code").asInt(),response.body()),
                    () -> assertEquals(before,snapshot()));
        }
    }
    @ParameterizedTest @ValueSource(strings={"application/json; charset=UTF-8","Application/JSON"})
    void exactJsonMediaTypeAllowsConfiguration(String type) throws Exception {
        var before=snapshot();
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(http.getRootUri()+path()))
                .header("Authorization","Bearer "+jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0))
                .header("Content-Type",type).PUT(java.net.http.HttpRequest.BodyPublishers.ofString("{}")).build();
        var response=java.net.http.HttpClient.newHttpClient().send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(0,json.readTree(response.body()).path("code").asInt(),response.body());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM sku WHERE dish_id=?",Integer.class,DISH));
        assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());unchangedExcept(before,"sku","opening_source_revision");
    }
    @ParameterizedTest @ValueSource(strings={"0","-1","01","1.0","+1","9223372036854775808"})
    void pathIdsAreStrict(String id) {var before=snapshot();assertEquals(1000,call("/admin/dish/"+id+"/default-sku","{}",null,false).path("code").asInt());assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"NONE","OTHER_SHOP","READ_ONLY","IMPERSONATE","FOREIGN_DISH"})
    void realAuthorizationPrecedesConfiguration(String mode) {
        String url=path();
        if(mode.equals("NONE"))jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
        if(mode.equals("OTHER_SHOP")){jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",A+100,M,A,T);}
        if(mode.equals("READ_ONLY"))jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);
        if(mode.equals("FOREIGN_DISH")){jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price) VALUES(?,?,?,'Foreign',1,100)",DISH+100,OTHER,F);url="/admin/dish/"+(DISH+100)+"/default-sku";}
        var before=snapshot();int code=call(url,"{}",null,mode.equals("IMPERSONATE")).path("code").asInt();assertEquals(mode.equals("IMPERSONATE")?2001:2003,code);assertEquals(before,snapshot());
    }
    @Test void selectedActualParentIsAllowedAndOrdinaryCreateStillHasNoSku() {
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",A+100,M,A,S);
        assertEquals(0,call(path(),"{}",null,false).path("code").asInt());long id=dishes.create(input());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM sku WHERE dish_id=?",Integer.class,id));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void sourceFailureRollsBackCreateOrReuse(boolean reuse) {
        if(reuse)dishes.ensureDefaultSku(DISH);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.contains("opening_source_revision")&&(q.startsWith("INSERT")||q.startsWith("UPDATE"))&&hit.compareAndSet(false,true))throw new IllegalStateException("SKU_SOURCE_FAILURE");};
        assertThrows(RuntimeException.class,()->dishes.ensureDefaultSku(DISH));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());assertEquals(!reuse,dishes.ensureDefaultSku(DISH).created());
    }
    @ParameterizedTest @ValueSource(longs={-1,0,Long.MAX_VALUE-1,Long.MAX_VALUE})
    void badOrExhaustedMenuRollsBackInsertedSku(long revision) {
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'MENU',?,NOW(3))",M,S,revision);var before=snapshot();
        assertEquals(revision==Long.MAX_VALUE-1?3014:3013,assertThrows(BizException.class,()->dishes.ensureDefaultSku(DISH)).getCode());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"SKU","DISH","SPEC","PARENT","AUTHORIZATION"})
    void freshProjectionRejectsUnplannedWrites(String kind) {
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO sku(")&&hit.compareAndSet(false,true))switch(kind){
            case "SKU" -> jdbc.update("UPDATE sku SET sku_code='unexpected' WHERE dish_id=?",DISH);
            case "DISH" -> jdbc.update("UPDATE dish SET price=999 WHERE id=?",DISH);
            case "SPEC" -> jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value) VALUES(?,?,?,'Bad','Bad')",SPEC,M,DISH);
            case "PARENT" -> jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",OTHER,S);
            default -> jdbc.update("UPDATE admin_user SET authorization_version=authorization_version+1 WHERE id=?",A);
        }};
        assertThrows(BizException.class,()->dishes.ensureDefaultSku(DISH));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"BACKWARD","THROW","NESTED"})
    void sourceTailFaultOrCaughtNestedWriteCannotCommit(String kind) {
        var before=snapshot();var hit=new AtomicBoolean();long began=OpeningWriterW1aTest.NOW.get();OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            if(kind.equals("NESTED"))assertThrows(IllegalStateException.class,()->dishes.ensureDefaultSku(DISH));
            else if(kind.equals("THROW"))OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("CLOCK_FAIL");else OpeningWriterW1aTest.NOW.set(began-1);
        }};
        assertThrows(RuntimeException.class,()->dishes.ensureDefaultSku(DISH));OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.NOW.set(began);assertTrue(hit.get());assertEquals(before,snapshot());assertTrue(dishes.ensureDefaultSku(DISH).created());
    }
    @Test void tailHasOnlySourceSqlAndOuterTransactionIsRejected() {
        var before=snapshot();new TransactionTemplate(manager).execute(tx->{assertThrows(IllegalStateException.class,()->dishes.ensureDefaultSku(DISH));return null;});assertEquals(before,snapshot());
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;dishes.ensureDefaultSku(DISH);OpeningWriterW1aTest.tracing=false;
        // MENU-TEST-002: the tracked menu writer captures the source row mid-business with a
        // lockless SELECT (captureLegacy -> sourceRow(key,"")), then finishes business SQL and
        // only then takes the source lock and writes the tail. Anchor the tail-purity
        // invariant at the first LOCKED source statement (" FOR "), the same heuristic the
        // accepted menu-writer invariant uses (OpeningWriterW3Test.sourceLocksAreAfterAllBusinessAndAuthoritySql).
        var sql=OpeningWriterW1aTest.SQL;int first=-1;for(int i=0;i<sql.size();i++)if(sql.get(i).contains("opening_source_revision")&&sql.get(i).contains(" FOR ")){first=i;break;}assertTrue(first>=0);
        for(String q:sql.subList(first,sql.size()))assertTrue(q.contains("opening_source_revision"),q);
    }
    DefaultSkuResult concurrentWrite(){var u=new CurrentUser();u.setUserId(A);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(true);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);try{return dishes.ensureDefaultSku(DISH);}finally{UserContext.clear();TenantContext.clear();}}
    @Test void twoCommandsActuallyWaitAndReuseOneId() throws Exception {
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var hit=new AtomicBoolean();var pool=Executors.newFixedThreadPool(2);
        OpeningWriterW1aTest.afterSql=q->{if(q.contains("FROM merchant WHERE id=? FOR UPDATE")&&hit.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        try {var first=pool.submit(this::concurrentWrite);assertTrue(held.await(5,TimeUnit.SECONDS));var second=pool.submit(this::concurrentWrite);FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(second.isDone());release.countDown();
            var a=first.get(5,TimeUnit.SECONDS);var b=second.get(5,TimeUnit.SECONDS);assertTrue(a.created());assertFalse(b.created());assertEquals(a.skuId(),b.skuId());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM sku WHERE dish_id=?",Integer.class,DISH));assertEquals(Map.of("SHOP:"+S+":MENU",2L),sources());
        } finally {release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));OpeningWriterW1aTest.afterSql=null;}
    }

    /** MENU-AD003: entry #12 ensureDefaultSku honors the deployment gate before any write. */
    @Test void missingDeploymentRejectsDefaultSkuBeforeAnyWrite() {
        closeLaunch();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(BizException.class,()->dishes.ensureDefaultSku(DISH));OpeningWriterW1aTest.tracing=false;
        assertEquals(3013,failure.getCode(),failure.toString());
        assertEquals(before,snapshot());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml),"missing deployment must precede DML");
    }

    /** MENU-AD003: a revoked write lease stops the default-sku command with zero DML. */
    @Test void revokedWriteLeaseStopsDefaultSku() {
        syntheticLaunch.revokeWrite();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(BizException.class,()->dishes.ensureDefaultSku(DISH));OpeningWriterW1aTest.tracing=false;
        assertEquals(3013,failure.getCode(),failure.toString());
        assertEquals(before,snapshot());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml),"revoked lease must precede DML");
    }
}

@SpringBootTest(properties={"dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class DefaultSkuDisabledTest extends OpeningWriterW3Fixture {
    @Test void newCommandHasNoLegacyFallback() {
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertEquals(3013,assertThrows(BizException.class,()->dishes.ensureDefaultSku(DISH)).getCode());OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")||q.startsWith("INSERT INTO sku")));assertEquals(before,snapshot());
    }
}
