package com.dining.saas;

import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.dining.saas.module.merchant.service.ShopOpeningService;
import com.fasterxml.jackson.databind.*;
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
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({ShopOpeningReadTest.TimeConfig.class,ShopOpeningReadTest.ReadObservation.class})
class ShopOpeningReadTest {
    static final long M=998480100,A=M+1,S=M+2,T=M+3,F=998480200;
    static final long INITIAL=Instant.parse("2026-11-09T02:00:00Z").toEpochMilli();
    static final AtomicLong NOW=new AtomicLong(INITIAL),CALLS=new AtomicLong();
    @TestConfiguration static class TimeConfig { @Bean @Primary Clock openingClock(){return new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}public Instant instant(){CALLS.incrementAndGet();return Instant.ofEpochMilli(NOW.get());}};}}
    static class ObservedJdbc extends JdbcTemplate {
        volatile boolean observe=false,failPayment=false;
        volatile Runnable afterDishRead;
        final Set<Long> connections=java.util.concurrent.ConcurrentHashMap.newKeySet();
        final Set<Integer> isolations=java.util.concurrent.ConcurrentHashMap.newKeySet();
        ObservedJdbc(javax.sql.DataSource dataSource){super(dataSource);}
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args){
            if(observe&&org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()){
                isolations.add(org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
                connections.add(queryForObject("SELECT CONNECTION_ID()",Long.class));
            }
            if(failPayment&&sql.contains("FROM merchant_pay_config"))throw new org.springframework.dao.DataAccessResourceFailureException("opening-test-database-read-failure");
            var result=super.queryForList(sql,args);var hook=afterDishRead;
            if(hook!=null&&sql.contains("SELECT d.id,d.name,d.type,d.price")){afterDishRead=null;hook.run();}
            return result;
        }
    }
    @TestConfiguration static class ReadObservation { @Bean @Primary ObservedJdbc openingObservedJdbc(javax.sql.DataSource ds){return new ObservedJdbc(ds);} }
    @Autowired ObservedJdbc observed;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired ShopOpeningService service;
    Set<Long> owned=new LinkedHashSet<>();boolean limited;Set<String> permissions=Set.of("account:manage");
    @BeforeEach void setup(){
        NOW.set(INITIAL);for(long m:List.of(M,F)){
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,m));
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",m,"OPENING_B0_"+m,"开业只读合成"+m);owned.add(m);
            FixtureEntitlements.active(jdbc,m);FixtureActors.admin(jdbc,m,m+1);
            for(long s:List.of(m+2,m+3)){
                jdbc.update("INSERT INTO shop(id,merchant_id,name,address,contact_phone_enc,status,business_status) VALUES(?,?,?,'只读测试地址','PRIVATE_PHONE_SENTINEL',1,1)",s,m,"开业测试店"+s);
                FixtureShopOpening.opened(jdbc,manager,m,s,s+50);FixtureShopCalendar.set(jdbc,manager,m,s,FixtureShopCalendar.allDay());
            }
            jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'测试单品',1,1200,1,0)",m+20,m,m+2);
            jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'',0,1)",m+21,m,m+20);
            jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,'A01',?,0)",m+22,m,m+2,"PRIVATE_QR_SENTINEL_"+m);
        }
        UserContext.clear();TenantContext.clear();CALLS.set(0);
    }
    @AfterEach void cleanup(){UserContext.clear();TenantContext.clear();for(long m:owned){for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",m);FixtureEntitlements.cleanup(jdbc,m);jdbc.update("DELETE FROM merchant WHERE id=?",m);}}
    String path(long s){return "/admin/shop/"+s+"/opening";}
    JsonNode call(long tenant,String path,Object body){var headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);boolean l=tenant==M&&limited;headers.setBearerAuth(jwt.generate(tenant+1,TokenType.ADMIN,tenant,!l,l?permissions:Set.of(),false,0,0));return http.exchange(path,HttpMethod.GET,new HttpEntity<>(body,headers),JsonNode.class).getBody();}
    JsonNode call(){return call(M,path(S),null);}
    JsonNode ok(JsonNode r){assertNotNull(r);assertEquals(0,r.path("code").asInt(-1),r.toString());return r.path("data");}
    JsonNode item(JsonNode v,String code){for(var x:v.path("items"))if(code.equals(x.path("code").asText()))return x;fail("missing "+code);return null;}
    String state(JsonNode v,String code){return item(v,code).path("live").path("result").asText();}
    JsonNode snapshot(){var data=new TreeMap<String,Object>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id' ORDER BY table_name",String.class)){var rows=jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id IN (?,?)",M,F);var encoded=rows.stream().map(r->json.valueToTree(r).toString()).sorted().toList();data.put(table,encoded);}data.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id IN (?,?) ORDER BY id",M,F));return json.valueToTree(data);}
    void limit(String mode){limited=true;jdbc.update("UPDATE admin_user SET is_super=0,scope_mode=? WHERE id=?",mode,A);jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'OPENING_READER','只读检查')",M+70,M);jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+71,M,A,M+70);jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='account:manage'",M+72,M,M+70);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+73,M,A,S);}
    void pay(String source){jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status,verified_at,cert_expire_at,version,active_version,validation_source) VALUES(?,?,'PRIVATE_APP_SENTINEL','PRIVATE_MCH_SENTINEL','PRIVATE_KEY_SENTINEL','PRIVATE_PEM_SENTINEL','PRIVATE_SERIAL_SENTINEL',?,1,?,?,1,1,?)",M+30,M,"PRIVATE_NOTIFY_"+M,LocalDateTime.ofInstant(Instant.ofEpochMilli(INITIAL-1000),ZoneId.of("Asia/Shanghai")),LocalDateTime.ofInstant(Instant.ofEpochMilli(INITIAL+60000),ZoneId.of("Asia/Shanghai")),source);}
    @Test void actualHttpSnapshotIsZeroWriteAndNeverBecomesSavedQualification(){
        pay("STUB");var before=snapshot();var v=ok(call());assertEquals(before,snapshot());assertEquals(15,v.path("items").size());
        for(String c:List.of("SERVICE","SHOP","MENU","STAFF","TABLE_CONFIG","PAYMENT_CONFIG"))assertEquals("PASS",state(v,c),c);
        for(String c:List.of("OWNER","FULFILLMENT_SELECTION"))assertEquals("FAIL",state(v,c));
        assertEquals("UNKNOWN",v.path("localReadiness").asText());assertEquals("NOT_VERIFIED",v.path("realReadiness").asText());assertFalse(v.path("canStartRehearsal").asBoolean());assertEquals("0",v.path("profile").path("version").asText());assertTrue(v.path("latestRunId").isNull());assertEquals(List.of("READ"),json.convertValue(v.path("supportedOperations"),List.class));
        for(var i:v.path("items")){assertTrue(i.path("last").isNull());assertEquals("UNKNOWN",i.path("effectiveResult").asText());assertEquals("UNCHECKED",i.path("effectiveState").asText());assertEquals(INITIAL,i.path("live").path("evaluatedAt").asLong());assertTrue(i.path("live").path("material").isNull());}
        for(var s:v.path("sourceVersions")){assertTrue(s.path("revision").isNull());assertEquals("INCOMPLETE",s.path("coverage").asText());}
        assertEquals("UNKNOWN",state(v,"PAYMENT_REAL"));assertFalse(v.toString().contains("PRIVATE_"));assertFalse(v.toString().contains("password"));assertFalse(v.toString().contains("notify_token"));
    }
    @Test void oneClockAtCertificateAndServiceBoundariesAndPausedShopStillDiagnosable(){
        pay("WECHAT_CERTIFICATE");CALLS.set(0);FixtureActors.admin(jdbc,M,A);CALLS.set(0);var v=json.valueToTree(service.get(S));assertEquals(1,CALLS.get());assertEquals(INITIAL+60000,item(v,"PAYMENT_CONFIG").path("live").path("validUntil").asLong());
        NOW.set(INITIAL+60000);assertEquals("UNKNOWN",state(json.valueToTree(service.get(S)),"PAYMENT_CONFIG"));
        NOW.set(FixtureEntitlements.END);v=json.valueToTree(service.get(S));assertEquals("FAIL",state(v,"SERVICE"));assertFalse(v.path("trading").path("canAcceptNewOrder").asBoolean());assertEquals(FixtureEntitlements.END,v.path("trading").path("evaluatedAt").asLong());
        NOW.set(INITIAL);jdbc.update("UPDATE shop SET business_status=0 WHERE id=?",S);v=json.valueToTree(service.get(S));assertEquals("PASS",state(v,"SHOP"));assertEquals("SHOP_PAUSED",v.path("trading").path("statusReason").asText());
    }
    @Test void missingConfigurationsDoNotLazilyWriteOrInferApproval(){
        FixtureShopCalendar.cleanup(jdbc,M);jdbc.update("DELETE FROM sku WHERE merchant_id=?",M);jdbc.update("DELETE FROM dish WHERE merchant_id=?",M);jdbc.update("DELETE FROM dining_table WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);
        var before=snapshot();var v=ok(call());assertEquals(before,snapshot());assertEquals("UNKNOWN",state(v,"SERVICE"));assertEquals("FAIL",state(v,"SHOP"));assertEquals("FAIL",state(v,"MENU"));assertEquals("FAIL",state(v,"TABLE_CONFIG"));assertEquals("UNKNOWN",state(v,"PAYMENT_CONFIG"));
    }
    @Test void setScopeHasOwnAndForeignPositiveControlsThenCrossScopeAndRevocationDeny(){
        limit("SET");ok(call());ok(call(F,path(F+2),null));var before=snapshot();for(long id:List.of(T,F+2,999999999L))assertEquals(2003,call(M,path(id),null).path("code").asInt());assertEquals(before,snapshot());
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=?",M);before=snapshot();assertEquals(2003,call().path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void noneScopeIsNotInferredFromLegacyNullShopId(){limit("NONE");assertEquals(2003,call().path("code").asInt());}
    @Test void repairPermissionsDoNotInheritAccountManagementAndMissingTargetsAreDisabled(){limit("SET");var v=ok(call());assertTrue(item(v,"SHOP").path("repair").path("enabled").asBoolean());for(String c:List.of("SERVICE","PAYMENT_CONFIG")){assertFalse(item(v,c).path("repair").path("enabled").asBoolean());assertEquals("TARGET_PERMISSION_REQUIRED",item(v,c).path("repair").path("disabledReason").asText());}for(String c:List.of("OWNER","FULFILLMENT_SELECTION","MENU","TABLE_CONFIG"))assertEquals("TARGET_NOT_IMPLEMENTED",item(v,c).path("repair").path("disabledReason").asText());}
    @ParameterizedTest @ValueSource(strings={"0","01","-1","9223372036854775808","abc"})
    void rejectsInvalidIds(String id){var before=snapshot();assertEquals(1000,call(M,"/admin/shop/"+id+"/opening",null).path("code").asInt());assertEquals(before,snapshot());}
    @Test void rejectsQueryAndBodyAndUnauthenticated(){assertEquals(1000,call(M,path(S)+"?shopId="+T,null).path("code").asInt());assertEquals(1000,call(M,path(S),"{}").path("code").asInt());assertEquals(2001,http.getForObject(path(S),JsonNode.class).path("code").asInt());}
    @Test void onboardingRemainsRestricted(){jdbc.update("UPDATE merchant SET status=2 WHERE id=?",M);assertNotEquals(0,call().path("code").asInt());}
    @ParameterizedTest @ValueSource(strings={"missing-sku","signature","spec"})
    void unprovenSkuStructureIsUnknown(String fault){switch(fault){case "missing-sku"->jdbc.update("DELETE FROM sku WHERE merchant_id=?",M);case "signature"->jdbc.update("UPDATE sku SET spec_signature='unfrozen-format' WHERE merchant_id=?",M);case "spec"->jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,price_delta,status) VALUES(?,?,?,'口味','微辣',10,1)",M+24,M,M+20);}var before=snapshot();assertEquals("UNKNOWN",state(ok(call()),"MENU"));assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"negative-price","overflow","orphan-category","foreign-category","inactive-sku","bad-status","empty-combo","bad-combo","cross-shop-combo","nested-combo"})
    void definiteBadMenuCannotBeMaskedByAHealthyDish(String fault){
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'正常对照菜',1,1000,1,0)",M+25,M,S);jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,status) VALUES(?,?,?,1)",M+26,M,M+25);
        switch(fault){case "negative-price"->jdbc.update("UPDATE dish SET price=-1 WHERE id=?",M+20);case "overflow"->jdbc.update("UPDATE sku SET price_delta=9223372036854775807 WHERE id=?",M+21);case "orphan-category"->jdbc.update("UPDATE dish SET category_id=12345 WHERE id=?",M+20);case "foreign-category"->{jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name) VALUES(?,?,?,'他店分类')",F+28,F,F+2);jdbc.update("UPDATE dish SET category_id=? WHERE id=?",F+28,M+20);}case "inactive-sku"->jdbc.update("UPDATE sku SET status=0 WHERE id=?",M+21);case "bad-status"->jdbc.update("UPDATE dish SET status=8 WHERE id=?",M+20);default->{jdbc.update("UPDATE dish SET type=2 WHERE id=?",M+20);if(!fault.equals("empty-combo")){long child=M+25;if(fault.equals("cross-shop-combo"))jdbc.update("UPDATE dish SET shop_id=? WHERE id=?",T,child);if(fault.equals("nested-combo"))jdbc.update("UPDATE dish SET type=2 WHERE id=?",child);jdbc.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty) VALUES(?,?,?,?,?)",M+27,M,M+20,child,fault.equals("bad-combo")?0:1);}}}
        var before=snapshot();assertEquals("FAIL",state(ok(call()),"MENU"));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"empty-qr","missing-area","foreign-area","invalid-status"})
    void tableConfigurationDoesNotClaimRealScan(String fault){switch(fault){case "empty-qr"->jdbc.update("UPDATE dining_table SET qr_token='' WHERE id=?",M+22);case "missing-area"->jdbc.update("UPDATE dining_table SET area_id=123456 WHERE id=?",M+22);case "foreign-area"->{jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name) VALUES(?,?,?,'他店区')",F+29,F,F+2);jdbc.update("UPDATE dining_table SET area_id=? WHERE id=?",F+29,M+22);}case "invalid-status"->jdbc.update("UPDATE dining_table SET status=8 WHERE id=?",M+22);}assertEquals("FAIL",state(ok(call()),"TABLE_CONFIG"));assertEquals("UNKNOWN",state(ok(call()),"SCAN_REAL"));}
    @ParameterizedTest @ValueSource(strings={"legacy","version","fields","future-verified","expired"})
    void paymentCannotTurnUnverifiedMetadataGreen(String fault){pay(fault.equals("legacy")?"LEGACY_UNVERIFIED":"STUB");switch(fault){case "version"->jdbc.update("UPDATE merchant_pay_config SET active_version=2 WHERE merchant_id=?",M);case "fields"->jdbc.update("UPDATE merchant_pay_config SET private_key_enc='' WHERE merchant_id=?",M);case "future-verified"->jdbc.update("UPDATE merchant_pay_config SET verified_at='2099-01-01' WHERE merchant_id=?",M);case "expired"->NOW.set(INITIAL+60000);}var v=ok(call());assertEquals(Set.of("version","fields").contains(fault)?"FAIL":"UNKNOWN",state(v,"PAYMENT_CONFIG"));assertEquals("UNKNOWN",state(v,"PAYMENT_REAL"));}
    @Test void cannotInheritAnOuterBusinessTransaction(){FixtureActors.admin(jdbc,M,A);assertThrows(IllegalStateException.class,()->new TransactionTemplate(manager).execute(tx->service.get(S)));}
    @Test void knownSpecOverflowMustFailEvenWhenMappingIsUnverified(){
        jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,price_delta,status) VALUES(?,?,?,'口味','超限',9223372036854775807,1)",M+24,M,M+20);
        var v=ok(call());assertEquals("FAIL",state(v,"MENU"));
        assertTrue(item(v,"MENU").path("live").path("facts").findValues("value").stream().anyMatch(n->n.isIntegralNumber()&&n.asLong()>0));
    }
    @Test void futureGrantStartExpiresTheLiveReadBeforeContractEnd(){
        jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason,created_by) VALUES(?,?,?,'GIFT','opening-boundary','stored_card','TENANT','[]','{\"enabled\":true}',?,?,'ACTIVE',1,'合成边界验证',1)",M+31,M,M,FixtureEntitlements.date(INITIAL+30000),FixtureEntitlements.date(INITIAL+90000));
        var v=ok(call());assertEquals(INITIAL+30000,item(v,"SERVICE").path("live").path("validUntil").asLong());
    }

    @Test void actualConfigurationReadsShareOneRepeatableReadConnection(){
        observed.connections.clear();observed.isolations.clear();observed.observe=true;
        try {ok(call());assertEquals(Set.of(TransactionDefinition.ISOLATION_REPEATABLE_READ),observed.isolations);assertEquals(1,observed.connections.size());}
        finally {observed.observe=false;}
    }
    @Test void databaseReadFailureReturns5000WithoutAnUnknownSuccess(){
        var before=snapshot();observed.failPayment=true;
        try {var response=call();assertEquals(5000,response.path("code").asInt());assertTrue(response.path("data").isNull()||response.path("data").isMissingNode());}
        finally {observed.failPayment=false;}
        assertEquals(before,snapshot());ok(call());
    }
    @Test void concurrentMenuChangeCannotMixOldDishWithNewSkuInOneSnapshot()throws Exception{
        var reached=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        observed.afterDishRead=()->{reached.countDown();try{if(!release.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("snapshot release timeout");}catch(InterruptedException e){throw new RuntimeException(e);}};
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            var read=executor.submit(()->ok(call()));assertTrue(reached.await(5,java.util.concurrent.TimeUnit.SECONDS));
            jdbc.update("UPDATE sku SET price_delta=9223372036854775807 WHERE id=?",M+21);release.countDown();
            assertEquals("PASS",state(read.get(5,java.util.concurrent.TimeUnit.SECONDS),"MENU"));
            assertEquals("FAIL",state(ok(call()),"MENU"));
        }finally{release.countDown();observed.afterDishRead=null;executor.shutdownNow();}
    }
    @Test void orphanRoleCannotMasqueradeAsReadableStaffAuthorization(){limit("SET");ok(call());jdbc.update("DELETE FROM admin_role WHERE merchant_id=?",M);assertEquals("UNKNOWN",state(ok(call()),"STAFF"));}
    @ParameterizedTest @ValueSource(strings={"ADMIN_IMPERSONATE","PLATFORM","CUSTOMER","MEMBER"})
    void serviceRejectsEveryNonAdminPrincipalBeforeReading(String type){FixtureActors.admin(jdbc,M,A);UserContext.get().setTokenType(TokenType.valueOf(type));var before=snapshot();var failure=assertThrows(com.dining.saas.common.BizException.class,()->service.get(S));assertEquals(before,snapshot());}

    @Test void combinedSpecOverflowMustFailEvenWhenEverySingleAdditionIsSafe(){
        for(int i=0;i<2;i++)jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,price_delta,status) VALUES(?,?,?,?,?,4503599627370000,1)",M+24+i,M,M+20,"组"+i,"项"+i);
        assertEquals("FAIL",state(ok(call()),"MENU"));
    }
    @Test void noSkuDoesNotHideKnownSpecOverflow(){
        jdbc.update("DELETE FROM sku WHERE merchant_id=?",M);
        jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,price_delta,status) VALUES(?,?,?,'组','项',9223372036854775807,1)",M+24,M,M+20);
        assertEquals("FAIL",state(ok(call()),"MENU"));
    }

}
