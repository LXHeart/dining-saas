package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.ShopCalendarInput;
import com.dining.saas.module.merchant.service.ShopCalendarService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ShopCalendarHttpTest.TimeConfig.class)
class ShopCalendarHttpTest {
    static final long M=998470100,A=M+1,S=M+2,T=M+3,F=998470200;
    static final AtomicLong NOW=new AtomicLong(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
    @TestConfiguration static class TimeConfig { @Bean @Primary Clock calendarClock(){return new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}public Instant instant(){return Instant.ofEpochMilli(NOW.get());}};}}
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired ShopCalendarService service;
    Set<Long> owned=new LinkedHashSet<>();boolean limited;String permission="account:manage";
    @BeforeEach void setup(){
        NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        for(long m:List.of(M,F)){
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,m));
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",m,"CALENDAR_TEST_"+m,"日历HTTP合成"+m);owned.add(m);
            FixtureEntitlements.active(jdbc,m);FixtureActors.admin(jdbc,m,m+1);
            for(long shop:List.of(m+2,m+3)){jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status,created_at,updated_at) VALUES(?,?,?,1,1,?,?)",shop,m,"日历测试店"+shop,FixtureEntitlements.date(NOW.get()-86400000),FixtureEntitlements.date(NOW.get()-86400000));FixtureShopOpening.opened(jdbc,manager,m,shop,shop+50);}
        }
        UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){
        UserContext.clear();TenantContext.clear();
        for(long m:owned){for(String t:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",m);FixtureEntitlements.cleanup(jdbc,m);jdbc.update("DELETE FROM merchant WHERE id=?",m);}
    }
    JsonNode call(long tenant,HttpMethod method,String path,Object body){
        var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);boolean l=tenant==M && limited;
        h.setBearerAuth(jwt.generate(tenant+1,TokenType.ADMIN,tenant,!l,l?Set.of(permission):Set.of(),false,0,0));
        return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();
    }
    JsonNode call(HttpMethod method,String path,Object body){return call(M,method,path,body);}
    String path(long shop){return "/admin/shop/"+shop+"/calendar";}
    JsonNode ok(JsonNode r){assertNotNull(r);assertEquals(0,r.path("code").asInt(-1),r.toString());return r.path("data");}
    ObjectNode calendar(){var n=json.createObjectNode().put("zone","Asia/Shanghai");var w=n.putArray("weekly");for(int d=1;d<=7;d++)w.addObject().put("dayOfWeek",d).put("mode","ALL_DAY").putArray("slots");n.putArray("exceptions");return n;}
    ObjectNode body(String key,long resource,long version){var n=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("expectedResourceVersion",Long.toString(resource)).put("expectedCalendarVersion",Long.toString(version)).put("reason","明确日历测试");n.set("calendar",calendar());return n;}
    ObjectNode preview(ObjectNode body){var n=body.deepCopy();n.remove(List.of("requestId","reason"));return n;}
    JsonNode save(String key){return ok(call(HttpMethod.PUT,path(S),body(key,1,0)));}
    Map<String,Object> snapshot(){var out=new LinkedHashMap<String,Object>();for(String t:List.of("shop","business_hour","shop_calendar","shop_calendar_rule","shop_calendar_request","resource_request","shop_opening_evidence","admin_operation_log","merchant_entitlement_guard","order","payment_order","refund_order"))out.put(t,jdbc.queryForList("SELECT * FROM `"+t+"` WHERE merchant_id IN (?,?) ORDER BY "+(t.equals("merchant_entitlement_guard")?"merchant_id":"id"),M,F));return out;}
    @Test void missingReadAndPreviewAreZeroWriteAndNeverInferLegacyHours(){
        jdbc.update("INSERT INTO business_hour(id,merchant_id,shop_id,day_type,open_time,close_time,status) VALUES(?,?,?,8,'09:00','23:00',1)",M+40,M,S);
        var before=snapshot();var read=ok(call(HttpMethod.GET,path(S),null));assertEquals("UNCONFIGURED",read.path("configurationStatus").asText());assertEquals("0",read.path("calendarVersion").asText());assertTrue(read.path("calendar").isNull());assertEquals(1,read.path("legacyHours").size());
        var p=ok(call(HttpMethod.POST,path(S)+"/preview",preview(body("x",1,0))));assertTrue(p.path("valid").asBoolean());assertTrue(p.path("preview").asBoolean());assertEquals("OPEN",p.path("trading").path("scheduleState").asText());assertTrue(p.path("trading").path("businessDate").isNull());
        var live=ok(call(HttpMethod.GET,"/admin/shop/"+S+"/trading-state",null));assertEquals("SHOP_CALENDAR_UNCONFIGURED",live.path("statusReason").asText());assertFalse(live.path("canAcceptNewOrder").asBoolean());assertEquals(before,snapshot());
    }
    @Test void previewInvalidExtremeAndStaleVersionsNeverWrite(){
        var before=snapshot();var p=preview(body("x",1,0));((ObjectNode)p.path("calendar").path("weekly").get(0)).put("mode","UNKNOWN");
        var result=ok(call(HttpMethod.POST,path(S)+"/preview",p));assertFalse(result.path("valid").asBoolean());assertFalse(result.path("issues").isEmpty());assertEquals("INVALID",result.path("trading").path("scheduleState").asText());
        for(long at:List.of(Long.MIN_VALUE,Long.MAX_VALUE)){result=ok(call(HttpMethod.POST,path(S)+"/preview",preview(body("x",1,0)).put("at",at)));assertEquals("INVALID",result.path("trading").path("scheduleState").asText());assertTrue(result.path("trading").path("windowStart").isNull());}
        assertEquals(3014,call(HttpMethod.POST,path(S)+"/preview",preview(body("x",2,0))).path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void previewUsesTheSameRequestedInstantForServiceAndSchedule(){
        var before=snapshot();var p=preview(body("time",1,0));
        var notStarted=ok(call(HttpMethod.POST,path(S)+"/preview",p.put("at",FixtureEntitlements.START-1))).path("trading");assertFalse(notStarted.path("canAcceptNewOrder").asBoolean());assertEquals("NOT_STARTED",notStarted.path("statusReason").asText());assertEquals(FixtureEntitlements.START-1,notStarted.path("evaluatedAt").asLong());assertEquals("OPEN",notStarted.path("scheduleState").asText());
        var active=ok(call(HttpMethod.POST,path(S)+"/preview",p.put("at",FixtureEntitlements.END-1))).path("trading");assertTrue(active.path("canAcceptNewOrder").asBoolean());
        var ended=ok(call(HttpMethod.POST,path(S)+"/preview",p.put("at",FixtureEntitlements.END+1))).path("trading");
        assertEquals(FixtureEntitlements.END+1,ended.path("evaluatedAt").asLong());assertEquals("OPEN",ended.path("scheduleState").asText());assertFalse(ended.path("canAcceptNewOrder").asBoolean());assertEquals("RESTRICTED_NEW",ended.path("statusReason").asText());
        assertEquals(before,snapshot());assertEquals(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli(),NOW.get());
    }
    @Test void saveReceiptRecoveryAndCanonicalReplayAreAtomicAndKeepGuard(){
        var original=body("original",1,0);var calendar=(ObjectNode)original.get("calendar");var exceptions=(ArrayNode)calendar.get("exceptions");exceptions.addObject().put("date","2027-01-02").put("mode","CLOSED").putArray("slots");exceptions.addObject().put("date","2027-01-01").put("mode","CLOSED").putArray("slots");
        var first=ok(call(HttpMethod.PUT,path(S),original));assertEquals("2",first.path("resourceVersion").asText());assertEquals("1",first.path("calendarVersion").asText());assertFalse(first.path("replayed").asBoolean());
        assertEquals(1L,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Long.class,M));
        assertEquals(9,jdbc.queryForObject("SELECT COUNT(*) FROM shop_calendar_rule WHERE merchant_id=?",Integer.class,M));
        var before=snapshot();var restored=ok(call(HttpMethod.GET,path(S)+"/requests/original",null));assertEquals("SUCCEEDED",restored.path("state").asText());assertTrue(restored.path("receipt").path("replayed").asBoolean());
        var firstDate=exceptions.remove(0);exceptions.add(firstDate);assertTrue(ok(call(HttpMethod.PUT,path(S),original)).path("replayed").asBoolean());assertEquals(before,snapshot());
        assertEquals("ACTIVE",ok(call(HttpMethod.GET,path(S),null)).path("configurationStatus").asText());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND module='SHOP_CALENDAR'",Integer.class,M));
        assertEquals("NOT_FOUND",ok(call(HttpMethod.GET,path(S)+"/requests/not-found",null)).path("state").asText());
    }
    @Test void conflictingKeysAndTwoVersionsNeverOverwriteOriginal(){
        save("first");var before=snapshot();assertEquals(3014,call(HttpMethod.PUT,path(S),body("first",1,0).put("reason","different")).path("code").asInt());
        assertEquals(3014,call(HttpMethod.PUT,path(T),body("first",1,0)).path("code").asInt());assertEquals(3014,call(HttpMethod.PUT,path(S),body("stale",1,0)).path("code").asInt());assertEquals(3014,call(HttpMethod.PUT,path(S),body("stale-calendar",2,0)).path("code").asInt());assertEquals(before,snapshot());
        var second=ok(call(HttpMethod.PUT,path(S),body("second",2,1)));assertEquals("3",second.path("resourceVersion").asText());assertEquals("2",second.path("calendarVersion").asText());assertEquals("1",ok(call(HttpMethod.GET,path(S)+"/requests/first",null)).path("receipt").path("calendarVersion").asText());
    }
    ObjectNode hours(String key,long version){var n=json.createObjectNode().put("contractVersion",2).put("requestId",key).put("expectedVersion",Long.toString(version)).put("reason","旧时段维护");n.putArray("hours").addObject().put("dayType",8).put("openTime","09:00").put("closeTime","18:00");return n;}
    @Test void oldHoursReplaySurvivesCalendarButNewLegacyWritesCannotHideExceptions(){
        var old=hours("old",1);ok(call(HttpMethod.PUT,"/admin/shop/"+S+"/business-hour",old));ok(call(HttpMethod.PUT,path(S),body("calendar",2,0)));var before=snapshot();
        assertTrue(ok(call(HttpMethod.PUT,"/admin/shop/"+S+"/business-hour",old)).path("replayed").asBoolean());assertEquals(3013,call(HttpMethod.PUT,"/admin/shop/"+S+"/business-hour",hours("new",3)).path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void expiredAndArchivedShopsAllowExplicitCalendarMaintenanceWithoutEnablingSales(){
        save("first");jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);FixtureShopOpening.archive(jdbc,M,S,M+80);
        var life=jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference,archived_at,business_status FROM shop WHERE id=?",S);
        ok(call(HttpMethod.PUT,path(S),body("maintain",3,1)));assertTrue(ok(call(HttpMethod.PUT,path(S),body("first",1,0))).path("replayed").asBoolean());
        assertEquals(life,jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference,archived_at,business_status FROM shop WHERE id=?",S));var live=ok(call(HttpMethod.GET,"/admin/shop/"+S+"/trading-state",null));assertEquals("SHOP_ARCHIVED",live.path("statusReason").asText());assertFalse(live.path("canAcceptNewOrder").asBoolean());
    }
    void limit(String mode,String action){limited=true;permission=action;jdbc.update("UPDATE admin_user SET is_super=0,scope_mode=? WHERE id=?",mode,A);jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'CALENDAR_MANAGER','日历范围测试')",M+90,M);jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+91,M,A,M+90);jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",M+92,M,M+90,action);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+93,M,A,S);}
    @Test void setScopeHasRealPositiveControlThenOtherShopTenantAndRevokedScopeDeny(){
        limit("SET","account:manage");save("own");ok(call(HttpMethod.GET,path(S),null));ok(call(F,HttpMethod.PUT,path(F+2),body("foreign",1,0)));var before=snapshot();
        for(long target:List.of(T,F+2))for(HttpMethod method:List.of(HttpMethod.GET,HttpMethod.PUT,HttpMethod.POST)){String url=path(target)+(method==HttpMethod.POST?"/preview":"");assertEquals(2003,call(method,url,method==HttpMethod.GET?null:method==HttpMethod.POST?preview(body("other",1,0)):body("other",1,0)).path("code").asInt());}
        assertEquals(2003,call(HttpMethod.GET,path(F+2)+"/requests/foreign",null).path("code").asInt());assertEquals(before,snapshot());
        jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);before=snapshot();assertEquals(2003,call(HttpMethod.GET,path(S)+"/requests/own",null).path("code").asInt());assertEquals(2003,call(HttpMethod.PUT,path(S),body("own",1,0)).path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void overviewMayReadTradingButDoesNotGrantCalendarPermissions(){limit("SET","overview:view");ok(call(HttpMethod.GET,"/admin/shop/"+S+"/trading-state",null));var before=snapshot();assertEquals(2003,call(HttpMethod.GET,path(S),null).path("code").asInt());assertEquals(2003,call(HttpMethod.PUT,path(S),body("no",1,0)).path("code").asInt());assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"hash","mode","missing-rule","version","orphan-header","wrong-calendar","cross-tenant-child"})
    void corruptPersistedCalendarIsInvalidNeverPartiallyOpen(String fault){
        save("one");switch(fault){case "hash"->jdbc.update("UPDATE shop_calendar SET calendar_hash=REPEAT('a',64) WHERE merchant_id=?",M);case "mode"->jdbc.update("UPDATE shop_calendar_rule SET mode='OPEN' WHERE merchant_id=? AND rule_key='1'",M);case "missing-rule"->jdbc.update("DELETE FROM shop_calendar_rule WHERE merchant_id=? AND rule_key='1'",M);case "version"->jdbc.update("UPDATE shop_calendar SET version=0 WHERE merchant_id=?",M);case "orphan-header"->jdbc.update("DELETE FROM shop_calendar WHERE merchant_id=?",M);case "wrong-calendar"->jdbc.update("UPDATE shop_calendar_rule SET calendar_id=999 WHERE merchant_id=? AND rule_key='1'",M);case "cross-tenant-child"->jdbc.update("UPDATE shop_calendar_rule SET merchant_id=?,shop_id=? WHERE merchant_id=? AND rule_key='1'",F,F+2,M);}
        var before=snapshot();var detail=ok(call(HttpMethod.GET,path(S),null));assertEquals("INVALID",detail.path("configurationStatus").asText());assertTrue(detail.path("calendar").isNull());assertFalse(detail.path("issues").isEmpty());var state=ok(call(HttpMethod.GET,"/admin/shop/"+S+"/trading-state",null));assertEquals("SHOP_CALENDAR_INVALID",state.path("statusReason").asText());assertFalse(state.path("canAcceptNewOrder").asBoolean());assertTrue(state.path("windowStart").isNull());assertEquals(3013,call(HttpMethod.PUT,path(S),body("repair",2,1)).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"resultHash","payloadHash","inputTenant","resultVersion","resultExtra"})
    void corruptReceiptNeverLooksMissingOrWritesAgain(String fault){save("old");switch(fault){case "resultHash"->jdbc.update("UPDATE shop_calendar_request SET result_hash=REPEAT('a',64) WHERE merchant_id=?",M);case "payloadHash"->jdbc.update("UPDATE shop_calendar_request SET payload_hash=REPEAT('a',64) WHERE merchant_id=?",M);case "inputTenant"->jdbc.update("UPDATE shop_calendar_request SET input_json=JSON_SET(input_json,'$.merchantId','other') WHERE merchant_id=?",M);case "resultVersion"->jdbc.update("UPDATE shop_calendar_request SET result_json=JSON_SET(result_json,'$.calendarVersion','9') WHERE merchant_id=?",M);case "resultExtra"->jdbc.update("UPDATE shop_calendar_request SET result_json=JSON_SET(result_json,'$.unexpected',1) WHERE merchant_id=?",M);}
        var before=snapshot();assertEquals(3013,call(HttpMethod.GET,path(S)+"/requests/old",null).path("code").asInt());assertTrue(Set.of(3013,3014).contains(call(HttpMethod.PUT,path(S),body("old",1,0)).path("code").asInt()));assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"calendar","shop","actor","second-command"})
    void commitRecheckRollsBackRulesVersionsReceiptAndAudit(String fault){var before=snapshot();FixtureActors.admin(jdbc,M,A);try{assertThrows(BizException.class,()->tx().execute(t->{service.save(S,ShopCalendarInput.parse(body("rollback",1,0).toString(),false,null));switch(fault){case "calendar"->jdbc.update("UPDATE shop_calendar_rule SET mode='BAD' WHERE merchant_id=? AND rule_key='1'",M);case "shop"->jdbc.update("UPDATE shop SET resource_version=99 WHERE id=?",S);case "actor"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);case "second-command"->service.save(T,ShopCalendarInput.parse(body("second",1,0).toString(),false,null));}return null;}));}finally{UserContext.clear();TenantContext.clear();}assertEquals(before,snapshot());}
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return t;}
    @Test void simultaneousIdenticalRequestsProduceExactlyOneReceipt()throws Exception{
        var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);try{Callable<JsonNode> work=()->{assertTrue(start.await(5,TimeUnit.SECONDS));return ok(call(HttpMethod.PUT,path(S),body("race",1,0)));};var a=pool.submit(work);var b=pool.submit(work);start.countDown();var x=a.get(10,TimeUnit.SECONDS);var y=b.get(10,TimeUnit.SECONDS);assertNotEquals(x.path("replayed"),y.path("replayed"));assertEquals("1",x.path("calendarVersion").asText());assertEquals("1",y.path("calendarVersion").asText());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop_calendar_request WHERE merchant_id=?",Integer.class,M));assertEquals(2,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Integer.class,S));}finally{start.countDown();pool.shutdownNow();}}
    @Test void byteLimitAndDuplicateJsonAreHttpRejectionsWithNoWrite(){var before=snapshot();String raw=body("limit",1,0).toString();String full=raw+" ".repeat(ShopCalendarInput.MAX_BYTES-raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);assertEquals(1000,call(HttpMethod.PUT,path(S),full+" ").path("code").asInt());assertEquals(1000,call(HttpMethod.PUT,path(S),raw.replace("\"zone\":\"Asia/Shanghai\"","\"zone\":\"UTC\",\"zone\":\"Asia/Shanghai\"")).path("code").asInt());assertEquals(before,snapshot());ok(call(HttpMethod.PUT,path(S),full));}
}
