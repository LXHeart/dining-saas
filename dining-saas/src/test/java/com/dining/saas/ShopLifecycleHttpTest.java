package com.dining.saas;

import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.dining.saas.module.merchant.service.ShopResourceService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class ShopLifecycleHttpTest {
    static final long M=998464100,A=M+1,S=M+2;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired ShopResourceService resources;
    @Autowired com.dining.saas.module.table.service.TableService tables;
    @Autowired com.dining.saas.module.store.service.TableSessionService sessions;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    boolean owned;
    @BeforeEach void setup()throws Exception{
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='ARCHIVE_HTTP_TEST'",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'ARCHIVE_HTTP_TEST','生命周期HTTP合成测试',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,A);FixtureActors.admin(jdbc,M,A+50);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'HTTP门店',1,0)",S,M);
        FixtureShopOpening.opened(jdbc,manager,M,S,M+80);FixtureShopCalendar.set(jdbc,manager,M,S,FixtureShopCalendar.allDay());quota(1);UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String table:List.of("idempotent_commit","idempotent_record","dining_session_participant","dining_session","dining_table","member","resource_request","admin_operation_log","business_hour","shop_opening_evidence","shop","admin_user_role","admin_user_shop","admin_user"))jdbc.update("DELETE FROM "+table+" WHERE merchant_id=?",M);
        FixtureShopCalendar.cleanup(jdbc,M);FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=?",M);
    }
    void quota(int limit)throws Exception{
        var root=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE merchant_id=?",String.class,M));
        ((ObjectNode)root.path("quotas").get(0)).put("mode","LIMITED").put("limit",limit);var e=new EntitlementSnapshotCodec().encode(root.toString());
        jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE merchant_id=?",e.json(),e.hash(),M);
    }
    HttpHeaders headers(long actor){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(actor,TokenType.ADMIN,M,true,Set.of(),false,0,0));return h;}
    JsonNode call(HttpMethod method,String path,Object body){return http.exchange(path,method,new HttpEntity<>(body,headers(A)),JsonNode.class).getBody();}
    JsonNode ok(JsonNode value){assertEquals(0,value.path("code").asInt(),value.toString());return value.path("data");}
    String path(String op){return "/admin/shop/"+S+"/"+op.toLowerCase(Locale.ROOT);}
    ObjectNode body(String key,long version){return json.createObjectNode().put("contractVersion",2).put("requestId",key).put("expectedVersion",Long.toString(version)).put("reason","真实HTTP本地验证");}
    JsonNode result(String op,String key){return ok(call(HttpMethod.GET,"/admin/shop/requests/"+op+"/"+key,null));}
    long initial(String op){if(op.equals("RESTORE")){ok(call(HttpMethod.POST,path("ARCHIVE"),body("initial",1)));return 2;}return 1;}
    long count(){return jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Long.class,M);}
    Map<String,Object> snapshot(){Map<String,Object> all=new TreeMap<>();for(String table:List.of("shop","shop_opening_evidence","resource_request","admin_operation_log","merchant_entitlement_guard"))all.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id=? ORDER BY "+(table.equals("merchant_entitlement_guard")?"merchant_id":"id"),M));return all;}
    TransactionTemplate tx(){var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);return tx;}
    void pause(CountDownLatch release){try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    void waits(int minimum)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        do{int n=jdbc.queryForObject("SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='merchant_entitlement_guard'",Integer.class);
            if(n>=minimum){System.out.println("C3 HTTP observed guard contenders="+n);return;}Thread.sleep(10);
        }while(System.nanoTime()<end);fail("Missing actual guard contention");
    }
    @ParameterizedTest @ValueSource(strings={"ARCHIVE","RESTORE"})
    void actualTenSecondGuardTimeoutRollsBackAndOriginalRequestCanRecover(String op)throws Exception{
        long version=initial(op),base=count();var before=snapshot();var request=body("real-timeout",version);
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);var holderConnection=new java.util.concurrent.atomic.AtomicLong();
        try{
            var holder=pool.submit(()->{var transaction=tx();transaction.setTimeout(30);return transaction.execute(t->{
                holderConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));
                jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();
                try{assertTrue(release.await(25,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return null;
            });});
            assertTrue(held.await(5,TimeUnit.SECONDS));long start=System.nanoTime();
            var blocked=pool.submit(()->call(HttpMethod.POST,path(op),request));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);boolean observed=false;
            while(System.nanoTime()<until){var waits=jdbc.queryForList("SELECT rt.PROCESSLIST_ID waiter,bt.PROCESSLIST_ID holder,r.LOCK_DATA FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=r.THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=b.THREAD_ID WHERE r.OBJECT_SCHEMA=DATABASE() AND r.OBJECT_NAME='merchant_entitlement_guard' AND bt.PROCESSLIST_ID=?",holderConnection.get());
                if(!waits.isEmpty()){System.out.println("C3 timeout exact holder "+op+" "+waits);observed=true;break;}Thread.sleep(10);
            }
            assertTrue(observed);var failed=blocked.get(16,TimeUnit.SECONDS);long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            System.out.println("C3 actual guard timeout "+op+" elapsedMs="+elapsed+" code="+failed.path("code").asInt());
            assertEquals(5000,failed.path("code").asInt(),failed.toString());assertTrue(elapsed>=8000&&elapsed<16000,"real 10-second statement deadline, elapsed="+elapsed);
            assertEquals(before,snapshot());release.countDown();holder.get(5,TimeUnit.SECONDS);
            assertEquals("NOT_FOUND",result(op,"real-timeout").path("state").asText());
            assertFalse(ok(call(HttpMethod.POST,path(op),request)).path("replayed").asBoolean());
            assertTrue(ok(call(HttpMethod.POST,path(op),request)).path("replayed").asBoolean());
            assertEquals(base+1,count());assertEquals(version+1,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,S));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @Test void actualHttpLifecycleReceiptsAndOriginalKeysRemainConsistent(){
        var before=jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference FROM shop WHERE id=?",S);
        JsonNode archived=ok(call(HttpMethod.POST,path("ARCHIVE"),body("close",1)));
        assertEquals("ARCHIVED",archived.path("lifecycle").asText());assertEquals(0,archived.path("quota").path("used").asLong());assertEquals("SUCCEEDED",result("ARCHIVE","close").path("state").asText());
        assertTrue(ok(call(HttpMethod.GET,"/admin/shop/options",null)).toString().contains(Long.toString(S)));
        assertEquals("ARCHIVED",ok(call(HttpMethod.GET,"/admin/shop/"+S,null)).path("lifecycle").asText());
        JsonNode restored=ok(call(HttpMethod.POST,path("RESTORE"),body("reopen",2)));
        assertEquals("OPENED",restored.path("lifecycle").asText());assertEquals(0,restored.path("businessStatus").asInt());assertEquals(1,restored.path("quota").path("used").asLong());
        assertTrue(ok(call(HttpMethod.POST,path("ARCHIVE"),body("close",1))).path("replayed").asBoolean());
        assertEquals(before,jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference FROM shop WHERE id=?",S));assertEquals(2,count());
        var other=http.exchange("/admin/shop/requests/ARCHIVE/close",HttpMethod.GET,new HttpEntity<>(headers(A+50)),JsonNode.class).getBody();
        assertEquals("NOT_FOUND",ok(other).path("state").asText());
    }
    @ParameterizedTest @CsvSource({"legacy,3013","future,3013","numeric,1000","extra,1000","header,1000","duplicate,1000","negative,1000","reason,1001","request,1000","overflow,1000"})
    void strictHttpShapeRejectsBeforeWriting(String fault,int expected){
        var value=body("strict",1);var h=headers(A);String raw;
        switch(fault){case "legacy"->value.remove("contractVersion");case "future"->value.put("contractVersion",3);case "numeric"->value.put("expectedVersion",1);case "extra"->value.put("merchantId",M);case "header"->h.set("Idempotency-Key","other");case "negative"->value.put("expectedVersion","-1");case "reason"->value.remove("reason");case "request"->value.put("requestId","x".repeat(65));case "overflow"->value.put("expectedVersion","9223372036854775808");}
        raw=fault.equals("duplicate")?value.toString().replace("\"contractVersion\":2","\"contractVersion\":2,\"contractVersion\":2"):value.toString();
        var before=snapshot();for(String op:List.of("ARCHIVE","RESTORE"))assertEquals(expected,http.exchange(path(op),HttpMethod.POST,new HttpEntity<>(raw,h),JsonNode.class).getBody().path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"SET","NONE","permission","foreign","source"})
    void httpChecksCurrentPermissionsAndParent(String fault){
        if(Set.of("SET","NONE").contains(fault))jdbc.update("UPDATE admin_user SET scope_mode=? WHERE id=?",fault,A);
        if(fault.equals("permission"))jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);
        if(fault.equals("source"))jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);
        var before=snapshot();String target=fault.equals("foreign")?"/admin/shop/1001/archive":path("ARCHIVE");
        assertEquals(fault.equals("source")?3013:2003,call(HttpMethod.POST,target,body("denied",1)).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @CsvSource({"ARCHIVE,true","ARCHIVE,false","RESTORE,true","RESTORE,false"})
    void actualSimultaneousSameOrDifferentKeysCommitOnce(String op,boolean same)throws Exception{
        long version=initial(op),base=count();var pool=Executors.newFixedThreadPool(3);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var holder=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            var first=pool.submit(()->call(HttpMethod.POST,path(op),body("race",version)));var second=pool.submit(()->call(HttpMethod.POST,path(op),body(same?"race":"different",version)));
            waits(2);release.countDown();holder.get(5,TimeUnit.SECONDS);var a=first.get(5,TimeUnit.SECONDS);var b=second.get(5,TimeUnit.SECONDS);
            if(same){var ar=ok(a);var br=ok(b);assertEquals(ar.path("completedAt"),br.path("completedAt"));assertNotEquals(ar.path("replayed"),br.path("replayed"));}
            else assertEquals(Set.of(0,3014),Set.of(a.path("code").asInt(),b.path("code").asInt()));
            assertEquals(base+1,count());assertEquals(version+1,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,S));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(strings={"ARCHIVE","RESTORE"})
    void droppedRealHttpResponseRecoversOnlyOriginalReceipt(String op)throws Exception{
        long version=initial(op),base=count();var value=body("response-lost",version);var pool=Executors.newSingleThreadExecutor();var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var holder=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            try(var socket=new java.net.Socket("127.0.0.1",port)){
                byte[] bytes=value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                String head="POST "+path(op)+" HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nContent-Type: application/json\r\nAuthorization: "+headers(A).getFirst("Authorization")+"\r\nIdempotency-Key: response-lost\r\nContent-Length: "+bytes.length+"\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(head.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().write(bytes);socket.getOutputStream().flush();waits(1);
            }
            release.countDown();holder.get(5,TimeUnit.SECONDS);JsonNode recovered=null;long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            do{recovered=result(op,"response-lost");if(recovered.path("state").asText().equals("SUCCEEDED"))break;Thread.sleep(10);}while(System.nanoTime()<end);
            assertEquals("SUCCEEDED",recovered.path("state").asText());assertEquals(base+1,count());var replay=ok(call(HttpMethod.POST,path(op),value));assertTrue(replay.path("replayed").asBoolean());assertEquals(recovered.path("receipt").path("completedAt"),replay.path("completedAt"));assertEquals(base+1,count());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(strings={"ARCHIVE","RESTORE"})
    void recoveryGetDoesNotWaitForUncommittedIntentOrResubmit(String op)throws Exception{
        long version=initial(op),base=count();var value=body("uncommitted",version);var pool=Executors.newSingleThreadExecutor();var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var first=pool.submit(()->{FixtureActors.admin(jdbc,M,A);try{return tx().execute(t->{var input=ShopResourceInput.parse(value.toString(),op,null);var r=op.equals("ARCHIVE")?resources.archive(S,input):resources.restore(S,input);held.countDown();pause(release);return r;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(held.await(5,TimeUnit.SECONDS));long start=System.nanoTime();assertEquals("NOT_FOUND",result(op,"uncommitted").path("state").asText());assertTrue(System.nanoTime()-start<TimeUnit.SECONDS.toNanos(2));assertEquals(base,count());
            release.countDown();var committed=first.get(5,TimeUnit.SECONDS);assertEquals(committed.path("completedAt"),result(op,"uncommitted").path("receipt").path("completedAt"));assertEquals(base+1,count());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    ObjectNode createBody(){var value=json.createObjectNode().put("contractVersion",2).put("requestId","last-slot").put("reason","末额度竞争").put("name","竞争新门店").put("type",1).put("contactPhone","13800000000").put("address","合成本地地址");value.putArray("businessHours").addObject().put("dayType",8).put("openTime","09:00").put("closeTime","20:00");return value;}
    @Test void restoreAndCreateCompeteForOnlyReleasedSlot()throws Exception{
        initial("RESTORE");var pool=Executors.newFixedThreadPool(3);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var holder=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();pause(release);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            var restore=pool.submit(()->call(HttpMethod.POST,path("RESTORE"),body("last-slot",2)));var create=pool.submit(()->call(HttpMethod.POST,"/admin/shop",createBody()));
            waits(2);release.countDown();holder.get(5,TimeUnit.SECONDS);assertEquals(Set.of(0,3012),Set.of(restore.get(5,TimeUnit.SECONDS).path("code").asInt(),create.get(5,TimeUnit.SECONDS).path("code").asInt()));
            assertEquals(2,count());assertEquals(1,ok(call(HttpMethod.GET,"/admin/shop/quota",null)).path("quota").path("used").asLong());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @Test void newCreateWaitsForArchiveCommitBeforeConsumingReleasedQuota()throws Exception{
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var archive=pool.submit(()->{FixtureActors.admin(jdbc,M,A);try{return tx().execute(t->{var r=resources.archive(S,ShopResourceInput.parse(body("release-slot",1).toString(),"ARCHIVE",null));held.countDown();pause(release);return r;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(held.await(5,TimeUnit.SECONDS));var create=pool.submit(()->call(HttpMethod.POST,"/admin/shop",createBody()));waits(1);assertEquals(0,count());
            release.countDown();assertEquals("ARCHIVED",archive.get(5,TimeUnit.SECONDS).path("lifecycle").asText());assertEquals("OPENED",ok(create.get(5,TimeUnit.SECONDS)).path("lifecycle").asText());
            assertEquals(2,count());assertEquals(1,ok(call(HttpMethod.GET,"/admin/shop/quota",null)).path("quota").path("used").asLong());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }

    void waitsForHolder(long holder)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        do{
            var rows=jdbc.queryForList("SELECT w.REQUESTING_ENGINE_LOCK_ID,w.BLOCKING_ENGINE_LOCK_ID,r.LOCK_DATA,b.PROCESSLIST_ID AS blocker,q.PROCESSLIST_ID AS waiter FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.threads b ON b.THREAD_ID=w.BLOCKING_THREAD_ID JOIN performance_schema.threads q ON q.THREAD_ID=w.REQUESTING_THREAD_ID WHERE r.OBJECT_SCHEMA=DATABASE() AND r.OBJECT_NAME='merchant_entitlement_guard' AND b.PROCESSLIST_ID=?",holder);
            if(!rows.isEmpty()){assertTrue(rows.stream().anyMatch(row->Objects.toString(row.get("LOCK_DATA"),"").contains(Long.toString(M))));System.out.println("C3 exact guard holder/waiter: "+rows);return;}
            Thread.sleep(10);
        }while(System.nanoTime()<end);fail("No guard wait for exact holder "+holder);
    }
    void revoke(String change){switch(change){
        case "scope"->jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
        case "permission"->jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);
        case "token"->jdbc.update("UPDATE admin_user SET token_version=token_version+1 WHERE id=?",A);
        default->throw new IllegalArgumentException(change);
    }}
    @ParameterizedTest @CsvSource({"ARCHIVE,scope","ARCHIVE,permission","ARCHIVE,token","RESTORE,scope","RESTORE,permission","RESTORE,token"})
    void httpGuardWaitRechecksCurrentAuthorizationBeforeAnyLifecycleWrite(String op,String change)throws Exception{
        long version=initial(op);var before=snapshot();var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);var connection=new java.util.concurrent.atomic.AtomicLong();
        try{
            var holder=pool.submit(()->tx().execute(t->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();pause(release);return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));var request=pool.submit(()->call(HttpMethod.POST,path(op),body("wait-revoked",version)));waitsForHolder(connection.get());
            revoke(change);release.countDown();holder.get(5,TimeUnit.SECONDS);
            assertEquals(change.equals("token")?2001:2003,request.get(5,TimeUnit.SECONDS).path("code").asInt());assertEquals(before,snapshot());
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @CsvSource({"ARCHIVE,scope","ARCHIVE,permission","ARCHIVE,token","RESTORE,scope","RESTORE,permission","RESTORE,token"})
    void originalSuccessGetAndPostBothRequireCurrentAuthorization(String op,String change){
        long version=initial(op);var input=body("original-revoked",version);ok(call(HttpMethod.POST,path(op),input));var before=snapshot();revoke(change);
        int code=change.equals("token")?2001:2003;
        assertEquals(code,call(HttpMethod.GET,"/admin/shop/requests/"+op+"/original-revoked",null).path("code").asInt());
        assertEquals(code,call(HttpMethod.POST,path(op),input).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @CsvSource({"ARCHIVE,hash","ARCHIVE,lifecycle","RESTORE,hash","RESTORE,lifecycle"})
    void corruptedOriginalLifecycleReceiptCannotBecomeSuccessOrNotFound(String op,String corruption)throws Exception{
        long version=initial(op);var input=body("corrupt-original",version);ok(call(HttpMethod.POST,path(op),input));
        if(corruption.equals("hash"))jdbc.update("UPDATE resource_request SET result_hash=REPEAT('a',64) WHERE merchant_id=? AND request_id='corrupt-original'",M);
        else{
            var value=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT result_json FROM resource_request WHERE merchant_id=? AND request_id='corrupt-original'",String.class,M));
            value.put("lifecycle",op.equals("ARCHIVE")?"OPENED":"ARCHIVED");
            jdbc.update("UPDATE resource_request SET result_json=?,result_hash=? WHERE merchant_id=? AND request_id='corrupt-original'",value.toString(),ShopResourceInput.sha(value.toString()),M);
        }
        var before=snapshot();assertEquals(3013,call(HttpMethod.GET,"/admin/shop/requests/"+op+"/corrupt-original",null).path("code").asInt());assertEquals(3013,call(HttpMethod.POST,path(op),input).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"ARCHIVE","RESTORE"})
    void originalKeyCannotChangeReasonOrUseAnotherRealParent(String op){
        long version=initial(op);var input=body("same-original",version);ok(call(HttpMethod.POST,path(op),input));
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'同主体另一门店',1,0)",S+100,M);
        var before=snapshot();assertEquals(3014,call(HttpMethod.POST,path(op),input.deepCopy().put("reason","更换原因")).path("code").asInt());
        assertEquals(3014,call(HttpMethod.POST,"/admin/shop/"+(S+100)+"/"+op.toLowerCase(Locale.ROOT),input).path("code").asInt());assertEquals(before,snapshot());
    }
    JsonNode newBusinessHttp(String action){
        if(action.equals("open"))return call(HttpMethod.POST,"/admin/table/open",Map.of("tableId",Long.toString(M+70),"peopleCount",2));
        var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(M+60,TokenType.MEMBER,M,false,Set.of(),false,0,0));
        return http.exchange("/mini/table/bind",HttpMethod.POST,new HttpEntity<>(Map.of("qrToken","c3-guard-new"),h),JsonNode.class).getBody();
    }
    @ParameterizedTest @CsvSource({"open,true","open,false","bind,true","bind,false"})
    void actualArchiveAndNewBusinessSerializeInBothGuardDirections(String action,boolean archiveFirst)throws Exception{
        jdbc.update("UPDATE shop SET business_status=1 WHERE id=?",S);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,'G1','c3-guard-new',0)",M+70,M,S);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,'c3-guard-member','本地合成顾客',1)",M+60,M);
        var opening=jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference FROM shop WHERE id=?",S);
        var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);var connection=new java.util.concurrent.atomic.AtomicLong();
        try{
            var first=pool.submit(()->{
                if(archiveFirst||action.equals("open"))FixtureActors.admin(jdbc,M,A);else{var u=new CurrentUser();u.setUserId(M+60);u.setMerchantId(M);u.setTokenType(TokenType.MEMBER);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);}
                try{return tx().execute(t->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));
                    if(archiveFirst)resources.archive(S,ShopResourceInput.parse(body("guard-archive",1).toString(),"ARCHIVE",null));
                    else if(action.equals("open"))tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(M+70,2));else sessions.bind("c3-guard-new");
                    held.countDown();pause(release);return true;});
                }finally{UserContext.clear();TenantContext.clear();}
            });
            assertTrue(held.await(5,TimeUnit.SECONDS));var second=pool.submit(()->archiveFirst?newBusinessHttp(action):call(HttpMethod.POST,path("ARCHIVE"),body("guard-archive",1)));waitsForHolder(connection.get());
            assertEquals(0,count());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE merchant_id=?",Integer.class,M));
            release.countDown();assertTrue(first.get(5,TimeUnit.SECONDS));assertEquals(archiveFirst?3011:3013,second.get(5,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(archiveFirst?1:0,count());assertEquals(archiveFirst?2:1,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Long.class,M));
            assertEquals(archiveFirst?"ARCHIVED":"OPENED",ok(call(HttpMethod.GET,"/admin/shop/"+S,null)).path("lifecycle").asText());
            assertEquals(archiveFirst?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE merchant_id=?",Integer.class,M));
            assertEquals(archiveFirst?0:1,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,M+70));
            assertEquals(!archiveFirst&&action.equals("bind")?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session_participant WHERE merchant_id=?",Integer.class,M));
            assertEquals(opening,jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference FROM shop WHERE id=?",S));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
}
