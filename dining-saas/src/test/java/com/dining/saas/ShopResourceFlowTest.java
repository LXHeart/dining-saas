package com.dining.saas;

import com.dining.saas.module.entitlement.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.time.*;
import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.service.ShopResourceService;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import org.springframework.context.annotation.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ShopResourceFlowTest.TimeConfig.class)
class ShopResourceFlowTest {
    static final AtomicLong NOW=new AtomicLong(Instant.parse("2026-11-08T00:00:00Z").toEpochMilli());
    @TestConfiguration static class TimeConfig {@Bean @Primary Clock resourceClock(){return new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}public Instant instant(){return Instant.ofEpochMilli(NOW.get());}};}}
    static final long M=998419100L,A=M+1;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired EntitlementSnapshotCodec codec;
    @Autowired EntitlementReader reader;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;@Autowired PlatformTransactionManager manager;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired ShopResourceService service;
    boolean owned;
    @BeforeEach void setup() throws Exception {
        NOW.set(Instant.parse("2026-11-08T00:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='TEST_SHOP_V2'",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_SHOP_V2','资源v2合成测试',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,A);UserContext.clear();TenantContext.clear();quota(2);
    }
    @AfterEach void cleanup(){
        UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String t:List.of("idempotent_commit","idempotent_record","admin_operation_log","business_hour","resource_request","shop_opening_evidence","shop","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user"))jdbc.update("DELETE FROM "+t+" WHERE merchant_id=?",M);
        FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=? AND merchant_no='TEST_SHOP_V2'",M);owned=false;
    }
    void quota(long limit)throws Exception{
        ObjectNode root=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
        ((ObjectNode)root.path("quotas").get(0)).put("mode","LIMITED").put("limit",limit);var e=codec.encode(root.toString());
        jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",e.json(),e.hash(),M);
    }
    HttpHeaders headers(){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0));return h;}
    JsonNode call(HttpMethod method,String path,Object body){return http.exchange(path,method,new HttpEntity<>(body,headers()),JsonNode.class).getBody();}
    ObjectNode create(String request){ObjectNode n=json.createObjectNode().put("contractVersion",2).put("requestId",request).put("name","测试新店").put("type",1).put("contactPhone","+86 13800000000").put("address","本地合成地址").put("reason","本地资源验证");n.putArray("businessHours").addObject().put("dayType",8).put("openTime","09:00").put("closeTime","22:00");return n;}
    JsonNode success(JsonNode response){assertNotNull(response);assertEquals(0,response.path("code").asInt(),response.toString());return response.path("data");}
    @Test void createPersistsPausedShopHoursReceiptAuditAndTrustedQuota(){
        JsonNode receipt=success(call(HttpMethod.POST,"/admin/shop",create("create-one")));long shop=receipt.path("shopId").asLong();assertTrue(shop>0);
        assertAll(()->assertEquals(2,receipt.path("contractVersion").asInt()),()->assertEquals("1",receipt.path("resourceVersion").asText()),()->assertEquals("2",receipt.path("entitlementVersion").asText()),()->assertEquals("OPENED",receipt.path("lifecycle").asText()),()->assertEquals(1,receipt.path("status").asInt()),()->assertEquals(0,receipt.path("businessStatus").asInt()),()->assertEquals(1,receipt.path("quota").path("used").asInt()),()->assertFalse(receipt.path("replayed").asBoolean()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE id=? AND merchant_id=? AND business_status=0 AND status=1 AND opened_source='RESOURCE_CREATE' AND resource_version=1",Integer.class,shop,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM business_hour WHERE merchant_id=? AND shop_id=?",Integer.class,M,shop));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=? AND actor_id=? AND resource_id=? AND operation='CREATE' AND status='SUCCEEDED'",Integer.class,M,A,shop));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND target_id=? AND module='SHOP_RESOURCE'",Integer.class,M,shop));
        assertEquals(1L,reader.read(M).view().quotas().get(0).used());
        String original=jdbc.queryForObject("SELECT result_json FROM resource_request WHERE merchant_id=? AND resource_id=?",String.class,M,shop);assertFalse(original.contains("contactPhone"));assertFalse(original.contains("replayed"));
    }

    long created(String key){return success(call(HttpMethod.POST,"/admin/shop",create(key))).path("shopId").asLong();}
    ObjectNode update(String key,String version,ObjectNode patch){ObjectNode n=json.createObjectNode().put("contractVersion",2).put("requestId",key).put("expectedVersion",version).put("reason","本地维护");n.set("patch",patch);return n;}
    ObjectNode hourInput(String key,String version){ObjectNode n=json.createObjectNode().put("contractVersion",2).put("requestId",key).put("expectedVersion",version).put("reason","时段维护");n.putArray("hours").addObject().put("dayType",9).put("openTime","22:00").put("closeTime","02:00");return n;}
    void noResources(){for(String t:List.of("shop","business_hour","resource_request","admin_operation_log"))assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM "+t+" WHERE merchant_id=?",Integer.class,M),t);assertEquals(1,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Integer.class,M));}
    @Test void sameKeyAfterQuotaFullAndContractEndedReturnsOriginalReceipt()throws Exception{
        quota(1);ObjectNode body=create("original");JsonNode first=success(call(HttpMethod.POST,"/admin/shop",body));
        jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE id=?",M);
        JsonNode replay=success(call(HttpMethod.POST,"/admin/shop",body));assertTrue(replay.path("replayed").asBoolean());ObjectNode expected=first.deepCopy();expected.put("replayed",true);assertEquals(expected,replay);
        JsonNode query=success(call(HttpMethod.GET,"/admin/shop/requests/CREATE/original",null));assertEquals(replay,query.path("receipt"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));assertEquals(2,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Integer.class,M));
        assertEquals(3011,call(HttpMethod.POST,"/admin/shop",create("new-intent")).path("code").asInt());
    }
    @Test void normalizedReplayDifferentBodyConflictAndSameBodyNewIntent(){
        ObjectNode n=create("normalized");n.put("name","  测试新店  ");JsonNode a=success(call(HttpMethod.POST,"/admin/shop",n));
        assertTrue(success(call(HttpMethod.POST,"/admin/shop",create("normalized"))).path("replayed").asBoolean());
        assertEquals(3014,call(HttpMethod.POST,"/admin/shop",create("normalized").put("name","另一个名字")).path("code").asInt());
        JsonNode b=success(call(HttpMethod.POST,"/admin/shop",create("another-intent")));assertNotEquals(a.path("shopId"),b.path("shopId"));assertEquals(2L,reader.read(M).view().quotas().get(0).used());
    }
    @ParameterizedTest @ValueSource(strings={"unknown","typeString","typeFloat","phone","missingName","missingHours","emptyHours","duplicateHours","equalHours","extraHourId","forgedStatus","versionOverflow"})
    void invalidCreateNeverWrites(String invalid){
        ObjectNode n=create("invalid");int code=1000;
        switch(invalid){case "unknown"->n.put("merchantId",M);case "typeString"->n.put("type","1");case "typeFloat"->n.put("type",1.0);case "phone"->n.put("contactPhone","abc");case "missingName"->{n.remove("name");code=1001;}case "missingHours"->{n.remove("businessHours");code=1001;}case "emptyHours"->n.putArray("businessHours");case "duplicateHours"->{ArrayNode a=(ArrayNode)n.get("businessHours");a.add(a.get(0).deepCopy());}case "equalHours"->((ObjectNode)n.path("businessHours").get(0)).put("closeTime","09:00");case "extraHourId"->((ObjectNode)n.path("businessHours").get(0)).put("id","123");case "forgedStatus"->n.put("status",1);case "versionOverflow"->{n.put("contractVersion",4294967298L);code=3013;}}
        assertEquals(code,call(HttpMethod.POST,"/admin/shop",n).path("code").asInt());noResources();
    }
    @Test void headerMismatchAndDuplicateJsonAreRejectedBeforeWrites(){
        HttpHeaders h=headers();h.set("Idempotency-Key","other");assertEquals(1000,http.exchange("/admin/shop",HttpMethod.POST,new HttpEntity<>(create("one"),h),JsonNode.class).getBody().path("code").asInt());
        String raw=create("dup").toString().replace("\"contractVersion\":2","\"contractVersion\":2,\"contractVersion\":2");assertEquals(1000,call(HttpMethod.POST,"/admin/shop",raw).path("code").asInt());noResources();
    }
    @Test void detailsPhoneAndHoursCasPreserveOriginalCreateReceipt(){
        long shop=created("created");var patch=json.createObjectNode().put("name","新名字").put("province","上海");JsonNode changed=success(call(HttpMethod.PUT,"/admin/shop/"+shop,update("edit","1",patch)));assertEquals("2",changed.path("resourceVersion").asText());
        assertTrue(success(call(HttpMethod.PUT,"/admin/shop/"+shop,update("edit","1",patch))).path("replayed").asBoolean());assertEquals(3014,call(HttpMethod.PUT,"/admin/shop/"+shop,update("stale","1",patch)).path("code").asInt());
        JsonNode detail=success(call(HttpMethod.GET,"/admin/shop/"+shop,null));assertEquals("+86 13800000000",detail.path("contactPhone").asText());assertEquals("上海",detail.path("province").asText());assertFalse(detail.has("openedReference"));
        success(call(HttpMethod.PUT,"/admin/shop/"+shop,update("clear","2",json.createObjectNode().putNull("province"))));assertTrue(success(call(HttpMethod.GET,"/admin/shop/"+shop,null)).path("province").isNull());
        JsonNode hour=success(call(HttpMethod.PUT,"/admin/shop/"+shop+"/business-hour",hourInput("hours","3")));assertEquals("4",hour.path("resourceVersion").asText());
        JsonNode hours=success(call(HttpMethod.GET,"/admin/shop/"+shop+"/business-hour",null));assertEquals("4",hours.path("resourceVersion").asText());assertEquals("02:00",hours.path("hours").get(0).path("closeTime").asText());
        var original=success(call(HttpMethod.GET,"/admin/shop/requests/CREATE/created",null)).path("receipt");assertEquals("1",original.path("resourceVersion").asText());assertEquals(1L,reader.read(M).view().quotas().get(0).used());
    }
    @Test void expiredServiceAllowsSafeStopAndHoursButNotEnable(){
        long shop=created("created");jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE id=?",M);
        success(call(HttpMethod.PUT,"/admin/shop/"+shop,update("stop","1",json.createObjectNode().put("status",0))));assertEquals(1L,reader.read(M).view().quotas().get(0).used());
        success(call(HttpMethod.PUT,"/admin/shop/"+shop+"/business-hour",hourInput("hours","2")));
        assertEquals(3011,call(HttpMethod.PUT,"/admin/shop/"+shop,update("enable","3",json.createObjectNode().put("status",1))).path("code").asInt());
    }
    @Test void unknownGuardZeroMayMaintainButNeverEnableAndMissingGuardNeverWrites(){
        long shop=M+51;jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'未核旧店',0,0)",shop,M);jdbc.update("UPDATE merchant_entitlement_guard SET version=0,current_subscription_id=NULL WHERE merchant_id=?",M);
        JsonNode receipt=success(call(HttpMethod.PUT,"/admin/shop/"+shop,update("safe","0",json.createObjectNode().put("name","原店维护"))));assertEquals("0",receipt.path("entitlementVersion").asText());assertEquals("UNVERIFIED",receipt.path("lifecycle").asText());assertTrue(receipt.path("openedAt").isNull());assertTrue(receipt.path("quota").path("used").isNull());
        assertEquals(3013,call(HttpMethod.PUT,"/admin/shop/"+shop,update("enable","1",json.createObjectNode().put("status",1))).path("code").asInt());
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);
        assertEquals(3013,call(HttpMethod.PUT,"/admin/shop/"+shop,update("noguard","1",json.createObjectNode().put("name","不能写"))).path("code").asInt());
        assertEquals("SUCCEEDED",success(call(HttpMethod.GET,"/admin/shop/requests/UPDATE/safe",null)).path("state").asText());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
    }
    @Test void corruptReceiptDoesNotBecomeNotFound(){
        created("first");jdbc.update("UPDATE resource_request SET result_hash=REPEAT('a',64) WHERE merchant_id=?",M);
        assertEquals(3013,call(HttpMethod.GET,"/admin/shop/requests/CREATE/first",null).path("code").asInt());assertEquals(3013,call(HttpMethod.POST,"/admin/shop",create("first")).path("code").asInt());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));
    }
    @Test void legacyLocatorReadsExactOldKeyWhileLegacyWritesStayClosed(){
        long shop=created("v2");String result="{\"code\":0,\"data\":\""+shop+"\"}";
        jdbc.update("INSERT INTO idempotent_record(id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES(?,? ,?,'shop:create',?,'oldhash',DATE_ADD(NOW(),INTERVAL 1 DAY))",M+80,"shop:create:"+M+":old-original",M,result);
        HttpHeaders h=headers();h.set("Idempotency-Key","old-original");JsonNode located=success(http.exchange("/admin/shop/legacy-create-result",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody());assertEquals("LOCATED",located.path("state").asText());assertEquals(Long.toString(shop),located.path("shopId").asText());
        assertEquals(3013,http.exchange("/admin/shop",HttpMethod.POST,new HttpEntity<>(Map.of("name","旧店"),h),JsonNode.class).getBody().path("code").asInt());
        assertEquals(3013,call(HttpMethod.PUT,"/admin/shop/"+shop,Map.of("name","旧编辑")).path("code").asInt());assertEquals(3013,call(HttpMethod.PUT,"/admin/shop/"+shop+"/business-hour",List.of()).path("code").asInt());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
    }
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return t;}
    @ParameterizedTest @ValueSource(strings={"source","clock","audit","shopVersion","guardVersion","actorRevoked","actorChanged","secondCommand"})
    void failuresRollBackWholeResourceIntent(String fault){
        if(fault.equals("audit"))assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND trigger_name='test_shop_v2_audit_fail'",Integer.class),"Owned root installs precise clone-only fault fixture before this run");
        try{
            if(fault.equals("audit"))assertEquals(5000,call(HttpMethod.POST,"/admin/shop",create("fail-audit")).path("code").asInt());
            else {
                FixtureActors.admin(jdbc,M,A);
                assertThrows(BizException.class,()->tx().execute(t->{JsonNode receipt=service.create(ShopResourceInput.parse(create("failure").toString(),"CREATE",null));if(fault.equals("source"))jdbc.update("UPDATE shop SET opened_reference='broken' WHERE id=?",receipt.path("shopId").asLong());else if(fault.equals("clock"))NOW.set(FixtureEntitlements.END+1);else if(fault.equals("shopVersion"))jdbc.update("UPDATE shop SET resource_version=2 WHERE id=?",receipt.path("shopId").asLong());else if(fault.equals("guardVersion"))jdbc.update("UPDATE merchant_entitlement_guard SET version=version+1 WHERE merchant_id=?",M);else if(fault.equals("actorRevoked"))jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);else if(fault.equals("actorChanged"))UserContext.get().setUserId(A+1);else service.update(receipt.path("shopId").asLong(),ShopResourceInput.parse(update("second","1",json.createObjectNode().put("name","第二命令")).toString(),"UPDATE",null));return null;}));
            }
            noResources();
        }finally{UserContext.clear();TenantContext.clear();}
    }

    void awaitLock(String table,int minimum)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);int n=0;
        do {n=jdbc.queryForObject("SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=?",Integer.class,table);if(n>=minimum){System.out.println("C2 observed real lock wait: "+table+" contenders="+n);return;}Thread.sleep(10);}while(System.nanoTime()<until);
        fail("No real lock contention on "+table+" count="+n);
    }
    void pause(CountDownLatch release){try{assertTrue(release.await(10,TimeUnit.SECONDS),"fixture release timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    @ParameterizedTest @ValueSource(strings={"different","same"})
    void actualCompetingCreateRequestsUseOneRemainingSlot(String keys)throws Exception{
        quota(1);FixtureActors.admin(jdbc,M,A+1);UserContext.clear();TenantContext.clear();ExecutorService pool=Executors.newFixedThreadPool(3);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        try{
            Future<?> holder=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            Future<JsonNode> a=pool.submit(()->call(HttpMethod.POST,"/admin/shop",create("race-a")));Future<JsonNode> b=pool.submit(()->keys.equals("same")?call(HttpMethod.POST,"/admin/shop",create("race-a")):otherActor(HttpMethod.POST,"/admin/shop",create("race-b")));
            awaitLock("merchant_entitlement_guard",2);release.countDown();holder.get(5,TimeUnit.SECONDS);JsonNode ar=a.get(5,TimeUnit.SECONDS),br=b.get(5,TimeUnit.SECONDS);
            if(keys.equals("same")){JsonNode av=success(ar),bv=success(br);assertEquals(av.path("shopId"),bv.path("shopId"));assertNotEquals(av.path("replayed").asBoolean(),bv.path("replayed").asBoolean());}
            else assertEquals(Set.of(0,3012),Set.of(ar.path("code").asInt(),br.path("code").asInt()));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));assertEquals(1L,reader.read(M).view().quotas().get(0).used());
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void independentGetSeesNotFoundDuringFirstCreateHoldingActorThenSameKeyReplays()throws Exception{
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);ObjectNode body=create("uncommitted");
        try{
            Future<JsonNode> first=pool.submit(()->{FixtureActors.admin(jdbc,M,A);try{return tx().execute(t->{JsonNode r=service.create(ShopResourceInput.parse(body.toString(),"CREATE",null));held.countDown();pause(release);return r;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(held.await(5,TimeUnit.SECONDS));long start=System.nanoTime();assertEquals("NOT_FOUND",success(call(HttpMethod.GET,"/admin/shop/requests/CREATE/uncommitted",null)).path("state").asText());assertTrue(System.nanoTime()-start<TimeUnit.SECONDS.toNanos(2));
            Future<JsonNode> retry=pool.submit(()->call(HttpMethod.POST,"/admin/shop",body));awaitLock("merchant_entitlement_guard",1);release.countDown();JsonNode original=first.get(5,TimeUnit.SECONDS),replay=success(retry.get(5,TimeUnit.SECONDS));assertEquals(original.path("shopId"),replay.path("shopId"));assertTrue(replay.path("replayed").asBoolean());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void actualDroppedHttpResponseRecoveredByGetAndOriginalKeyWithoutDuplicate()throws Exception{
        ExecutorService pool=Executors.newSingleThreadExecutor();CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);ObjectNode body=create("dropped-http");
        try{
            Future<?> holder=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            try(java.net.Socket socket=new java.net.Socket("127.0.0.1",port)){
                byte[] bytes=body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);String head="POST /admin/shop HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nContent-Type: application/json\r\nAuthorization: "+headers().getFirst("Authorization")+"\r\nContent-Length: "+bytes.length+"\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(head.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().write(bytes);socket.getOutputStream().flush();awaitLock("merchant_entitlement_guard",1);
                // Deliberately close without reading any response bytes after server reached the actual transaction.
            }
            release.countDown();holder.get(5,TimeUnit.SECONDS);long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);JsonNode recovery=null;
            do {recovery=success(call(HttpMethod.GET,"/admin/shop/requests/CREATE/dropped-http",null));if(recovery.path("state").asText().equals("SUCCEEDED"))break;Thread.sleep(10);}while(System.nanoTime()<deadline);
            assertEquals("SUCCEEDED",recovery.path("state").asText());JsonNode replay=success(call(HttpMethod.POST,"/admin/shop",body));assertEquals(recovery.path("receipt").path("shopId"),replay.path("shopId"));assertTrue(replay.path("replayed").asBoolean());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void updateAndHoursCompeteOnSameVersionOneWins()throws Exception{
        long shop=created("created");ExecutorService pool=Executors.newFixedThreadPool(3);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        try{
            Future<?> holder=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            Future<JsonNode> a=pool.submit(()->call(HttpMethod.PUT,"/admin/shop/"+shop,update("edit-race","1",json.createObjectNode().put("name","竞争名称"))));Future<JsonNode> b=pool.submit(()->call(HttpMethod.PUT,"/admin/shop/"+shop+"/business-hour",hourInput("hour-race","1")));
            awaitLock("merchant_entitlement_guard",2);release.countDown();holder.get(5,TimeUnit.SECONDS);assertEquals(Set.of(0,3014),Set.of(a.get(5,TimeUnit.SECONDS).path("code").asInt(),b.get(5,TimeUnit.SECONDS).path("code").asInt()));
            assertEquals(2,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Integer.class,shop));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));assertEquals(2,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void recoveryWaitsForMerchantRevocationThenRejectsOldActor()throws Exception{
        created("created");ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        try{
            Future<?> writer=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT status FROM merchant WHERE id=? FOR UPDATE",Integer.class,M);jdbc.update("UPDATE admin_user SET status=0,token_version=token_version+1 WHERE id=?",A);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            Future<JsonNode> read=pool.submit(()->call(HttpMethod.GET,"/admin/shop/requests/CREATE/created",null));awaitLock("merchant",1);release.countDown();writer.get(5,TimeUnit.SECONDS);assertTrue(Set.of(2001,2004).contains(read.get(5,TimeUnit.SECONDS).path("code").asInt()));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();pool.shutdownNow();}
    }
    void permissions(String mode,String permission){
        jdbc.update("UPDATE admin_user SET is_super=0,scope_mode=? WHERE id=?",mode,A);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'TEST_SHOP_MANAGER','门店读取测试')",M+90,M);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+91,M,A,M+90);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",M+92,M,M+90,permission);
    }
    JsonNode limited(HttpMethod method,String path,Object body,String permission){HttpHeaders h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,false,Set.of(permission),false,0,0));return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    @Test void accountOnlyReadsWithoutServicePermissionAndScopeAppliedBeforePagination(){
        long s1=created("one"),s2=created("two");permissions("SET","account:manage");jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+93,M,A,s1);
        JsonNode rows=success(limited(HttpMethod.GET,"/admin/shop/list?pageSize=1",null,"account:manage"));assertEquals(1,rows.path("total").asInt());assertEquals(Long.toString(s1),rows.path("records").get(0).path("id").asText());
        JsonNode q=success(limited(HttpMethod.GET,"/admin/shop/quota",null,"account:manage"));assertTrue(q.path("scopeRestricted").asBoolean());assertTrue(q.path("quota").isNull());assertTrue(q.path("entitlementVersion").isNull());
        assertEquals(2003,limited(HttpMethod.GET,"/admin/shop/"+s2,null,"account:manage").path("code").asInt());assertEquals(2003,limited(HttpMethod.GET,"/admin/shop/requests/CREATE/one",null,"account:manage").path("code").asInt());
        assertEquals(2003,limited(HttpMethod.GET,"/admin/service/entitlements",null,"account:manage").path("code").asInt());
        jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);assertEquals(0,success(limited(HttpMethod.GET,"/admin/shop/list",null,"account:manage")).path("total").asInt());assertTrue(success(limited(HttpMethod.GET,"/admin/shop/quota",null,"account:manage")).path("quota").isNull());
    }
    @Test void overviewOnlyMayReadButCannotManageQuotaOrWrite(){
        created("one");permissions("ALL","overview:view");assertEquals(1,success(limited(HttpMethod.GET,"/admin/shop/list",null,"overview:view")).path("total").asInt());assertEquals(2003,limited(HttpMethod.GET,"/admin/shop/quota",null,"overview:view").path("code").asInt());assertEquals(2003,limited(HttpMethod.POST,"/admin/shop",create("forbidden"),"overview:view").path("code").asInt());
    }
    @Test void actualLifecycleFilterRetainsUnknownAndDoesNotGuessFromBareArchivedAt(){
        long opened=created("one"),unknown=M+51;jdbc.update("INSERT INTO shop(id,merchant_id,name,archived_at) VALUES(?,?,'100%_未知',NOW())",unknown,M);
        assertEquals(1,success(call(HttpMethod.GET,"/admin/shop/list?lifecycle=OPENED&pageSize=1",null)).path("total").asInt());
        JsonNode un=success(call(HttpMethod.GET,"/admin/shop/list?lifecycle=UNVERIFIED&pageSize=1",null));assertEquals(1,un.path("total").asInt());assertEquals(Long.toString(unknown),un.path("records").get(0).path("id").asText());assertEquals(0,success(call(HttpMethod.GET,"/admin/shop/list?lifecycle=ARCHIVED",null)).path("total").asInt());
        assertTrue(success(call(HttpMethod.GET,"/admin/shop/quota",null)).path("quota").path("used").isNull());assertEquals(3013,call(HttpMethod.POST,"/admin/shop/"+opened+"/archive",Map.of()).path("code").asInt());
    }
    JsonNode otherActor(HttpMethod method,String path,Object body){HttpHeaders h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(A+1,TokenType.ADMIN,M,true,Set.of(),false,0,0));return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    @Test void separateValidActorCannotReadOthersReceiptAndMayUseSameKeyForOwnIntent(){
        long first=created("same-key");FixtureActors.admin(jdbc,M,A+1);UserContext.clear();TenantContext.clear();
        assertEquals("NOT_FOUND",success(otherActor(HttpMethod.GET,"/admin/shop/requests/CREATE/same-key",null)).path("state").asText());
        JsonNode second=success(otherActor(HttpMethod.POST,"/admin/shop",create("same-key")));assertNotEquals(Long.toString(first),second.path("shopId").asText());assertEquals(2L,reader.read(M).view().quotas().get(0).used());
    }
    @Test void sourceCorrectedDuringGuardWaitMustNotUsePreLockQuota()throws Exception{
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        try{
            Future<?> writer=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);jdbc.update("INSERT INTO shop(id,merchant_id,name,business_status,status) VALUES(?,?,'新发现未知来源',0,0)",M+51,M);jdbc.update("UPDATE merchant_entitlement_guard SET version=version+1 WHERE merchant_id=?",M);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            Future<JsonNode> create=pool.submit(()->call(HttpMethod.POST,"/admin/shop",create("stale-source")));awaitLock("merchant_entitlement_guard",1);release.countDown();writer.get(5,TimeUnit.SECONDS);assertEquals(3013,create.get(5,TimeUnit.SECONDS).path("code").asInt());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void createRechecksActorAfterGuardWaitRevocation()throws Exception{
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        try{
            Future<?> writer=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);jdbc.queryForObject("SELECT status FROM merchant WHERE id=? FOR UPDATE",Integer.class,M);jdbc.update("UPDATE admin_user SET status=0,token_version=token_version+1 WHERE id=?",A);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            Future<JsonNode> create=pool.submit(()->call(HttpMethod.POST,"/admin/shop",create("revoked")));awaitLock("merchant_entitlement_guard",1);release.countDown();writer.get(5,TimeUnit.SECONDS);assertTrue(Set.of(2001,2004).contains(create.get(5,TimeUnit.SECONDS).path("code").asInt()));noResources();
        }finally{release.countDown();pool.shutdownNow();}
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS"})
    void finalVersionMismatchRollsBackMaintenanceAndReceipt(String op){
        long shop=created("original");FixtureActors.admin(jdbc,M,A);
        assertThrows(BizException.class,()->tx().execute(t->{
            if(op.equals("UPDATE"))service.update(shop,ShopResourceInput.parse(update("rollback","1",json.createObjectNode().put("name","不可提交")).toString(),op,null));
            else service.saveHours(shop,ShopResourceInput.parse(hourInput("rollback","1").toString(),op,null));
            jdbc.update("UPDATE shop SET resource_version=3 WHERE id=?",shop);return null;
        }));
        assertEquals(1,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Integer.class,shop));
        assertEquals("测试新店",jdbc.queryForObject("SELECT name FROM shop WHERE id=?",String.class,shop));
        assertEquals("22:00",jdbc.queryForObject("SELECT close_time FROM business_hour WHERE shop_id=?",String.class,shop));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=?",Integer.class,M));
    }

    @ParameterizedTest @ValueSource(strings={"resultOperation","resultRequest","resultShop","completedColumn","statusColumn","contractColumn","resourceColumn"})
    void corruptReceiptBindingsEvenWithRecomputedHashNeverBecomeSuccess(String fault)throws Exception{
        long shop=created("original");
        ObjectNode value=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT result_json FROM resource_request WHERE merchant_id=?",String.class,M));
        switch(fault){case "resultOperation"->value.put("operation","UPDATE");case "resultRequest"->value.put("requestId","different");case "resultShop"->value.put("shopId",Long.toString(shop+1));case "completedColumn"->jdbc.update("UPDATE resource_request SET completed_at=DATE_ADD(completed_at,INTERVAL 1 SECOND) WHERE merchant_id=?",M);case "statusColumn"->jdbc.update("UPDATE resource_request SET status='UNKNOWN' WHERE merchant_id=?",M);case "contractColumn"->jdbc.update("UPDATE resource_request SET contract_version=1 WHERE merchant_id=?",M);case "resourceColumn"->{jdbc.update("INSERT INTO shop(id,merchant_id,name) VALUES(?,?,'本商户另一真实父对象')",M+51,M);jdbc.update("UPDATE resource_request SET resource_id=? WHERE merchant_id=?",M+51,M);}}
        jdbc.update("UPDATE resource_request SET result_json=?,result_hash=? WHERE merchant_id=?",value.toString(),ShopResourceInput.sha(value.toString()),M);
        assertEquals(3013,call(HttpMethod.GET,"/admin/shop/requests/CREATE/original",null).path("code").asInt());
        assertEquals(3013,call(HttpMethod.POST,"/admin/shop",create("original")).path("code").asInt());assertEquals(fault.equals("resourceColumn")?2:1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"expired","conflict"})
    void legacyExpiredOrConflictingResultsRemainUnknown(String fault){
        long first=created("first"),second=created("second");String key="shop:create:"+M+":legacy-edge";
        jdbc.update("INSERT INTO idempotent_record(id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES(?,? ,?,'shop:create',?,'oldhash',?)",M+80,key,M,"{\"code\":0,\"data\":\""+first+"\"}",FixtureEntitlements.date(fault.equals("expired")?NOW.get()-1:NOW.get()+86400000));
        if(fault.equals("conflict"))jdbc.update("INSERT INTO idempotent_commit(id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES(?,?,?,'shop:create',?,'oldhash',?)",M+81,key,M,"{\"code\":0,\"data\":\""+second+"\"}",FixtureEntitlements.date(NOW.get()+86400000));
        HttpHeaders h=headers();h.set("Idempotency-Key","legacy-edge");assertEquals("UNKNOWN",success(http.exchange("/admin/shop/legacy-create-result",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody()).path("state").asText());assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));
    }

    @ParameterizedTest @ValueSource(strings={"missingKey","missingRecord","malformed","foreignBinding","foreignShop"})
    void legacyUnverifiableCasesNeverLocateOrWrite(String fault){
        long shop=created("original");String key="shop:create:"+M+":legacy-invalid";
        if(!Set.of("missingKey","missingRecord").contains(fault))jdbc.update("INSERT INTO idempotent_record(id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES(?,?,?,'shop:create',?,'oldhash',?)",M+80,key,fault.equals("foreignBinding")?M+1000:M,fault.equals("malformed")?"{\"code\":0,\"data\":{}}": "{\"code\":0,\"data\":\""+(fault.equals("foreignShop")?M+1000:shop)+"\"}",FixtureEntitlements.date(NOW.get()+86400000));
        try{
            HttpHeaders h=headers();if(!fault.equals("missingKey"))h.set("Idempotency-Key","legacy-invalid");
            assertEquals("UNKNOWN",success(http.exchange("/admin/shop/legacy-create-result",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody()).path("state").asText());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
        }finally{jdbc.update("DELETE FROM idempotent_record WHERE id=? AND idempotent_key=?",M+80,key);}
    }

    @Test void missingResourceSchemaReturnsHttp5000AndRestoresPositiveControl(){
        created("schema-positive");
        assertEquals(3418,jdbc.queryForObject("SELECT @@port",Integer.class));
        assertEquals("/tmp/y2-DEV-SAAS-20261108-01/mysql-data/",jdbc.queryForObject("SELECT @@datadir",String.class));
        assertTrue(Set.of("dining_saas_quota_c1_fix002","dining_saas_calendar_compat001","dining_saas_opening_b1b001").contains(jdbc.queryForObject("SELECT DATABASE()",String.class)),"Fault injection is owned clone-only");
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='test_resource_request_hidden_c2012'",Integer.class));
        boolean renamed=false;
        try{
            jdbc.execute("RENAME TABLE resource_request TO test_resource_request_hidden_c2012");renamed=true;
            assertEquals(5000,call(HttpMethod.GET,"/admin/shop/requests/CREATE/schema-positive",null).path("code").asInt());
            assertEquals(5000,call(HttpMethod.GET,"/admin/shop/list",null).path("code").asInt());
        }finally{if(renamed)jdbc.execute("RENAME TABLE test_resource_request_hidden_c2012 TO resource_request");}
        assertEquals("SUCCEEDED",success(call(HttpMethod.GET,"/admin/shop/requests/CREATE/schema-positive",null)).path("state").asText());
        assertEquals(1,success(call(HttpMethod.GET,"/admin/shop/list",null)).path("total").asInt());
    }

    @Test void thirtyTwoCharacterPhoneRoundTripsAndThirtyThreeIsRejected(){
        String phone="1".repeat(32);long shop=success(call(HttpMethod.POST,"/admin/shop",create("phone32").put("contactPhone",phone))).path("shopId").asLong();
        assertEquals(phone,success(call(HttpMethod.GET,"/admin/shop/"+shop,null)).path("contactPhone").asText());
        assertEquals(1000,call(HttpMethod.POST,"/admin/shop",create("phone33").put("contactPhone",phone+"1")).path("code").asInt());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=?",Integer.class,M));
    }
    @Test void separateTenantWithValidActorHasOwnPositiveControlAndCannotReadOrWriteForeignShop(){
        long first=created("same-key"),other=M+1000,actor=other+1;boolean ours=false;
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='TEST_SHOP_V2_OTHER'",Integer.class,other));
        try{
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_SHOP_V2_OTHER','另一资源商户',1)",other);ours=true;FixtureEntitlements.active(jdbc,other);FixtureActors.admin(jdbc,other,actor);
            ObjectNode root=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,other));((ObjectNode)root.path("quotas").get(0)).put("mode","LIMITED").put("limit",2);var encoded=codec.encode(root.toString());jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",encoded.json(),encoded.hash(),other);
            HttpHeaders h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(actor,TokenType.ADMIN,other,true,Set.of(),false,0,0));
            assertEquals("NOT_FOUND",success(http.exchange("/admin/shop/requests/CREATE/same-key",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody()).path("state").asText());
            JsonNode second=success(http.exchange("/admin/shop",HttpMethod.POST,new HttpEntity<>(create("same-key"),h),JsonNode.class).getBody());assertNotEquals(Long.toString(first),second.path("shopId").asText());
            assertEquals(2003,http.exchange("/admin/shop/"+first,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody().path("code").asInt());assertEquals(2003,http.exchange("/admin/shop/"+first,HttpMethod.PUT,new HttpEntity<>(update("foreign","1",json.createObjectNode().put("name","forbidden")),h),JsonNode.class).getBody().path("code").asInt());
            JsonNode list=success(http.exchange("/admin/shop/list",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody());assertEquals(1,list.path("total").asInt());assertEquals(second.path("shopId"),list.path("records").get(0).path("id"));
            assertEquals(1L,reader.read(M).view().quotas().get(0).used());assertEquals(1L,reader.read(other).view().quotas().get(0).used());
        }catch(Exception e){throw new RuntimeException(e);}finally{UserContext.clear();TenantContext.clear();if(ours){for(String t:List.of("admin_operation_log","business_hour","resource_request","shop","admin_user"))jdbc.update("DELETE FROM "+t+" WHERE merchant_id=?",other);FixtureEntitlements.cleanup(jdbc,other);jdbc.update("DELETE FROM merchant WHERE id=? AND merchant_no='TEST_SHOP_V2_OTHER'",other);}}
    }

}
