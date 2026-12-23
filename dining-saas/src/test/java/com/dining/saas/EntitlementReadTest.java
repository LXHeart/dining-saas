package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.module.entitlement.service.*;
import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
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
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(EntitlementReadTest.TimeConfig.class)
class EntitlementReadTest {
    static final long M=998416100L,B=998416200L,STAFF=M+1,NONE=M+2,ROLE=M+3,SHOP=M+11,SHOP2=M+12,PKG=M+51,SUB=M+61,PLAT=M+71,PROLE=M+72,MEMBER=M+81;
    static final long START=Instant.parse("2026-11-01T00:00:00Z").toEpochMilli(),END=Instant.parse("2026-12-01T00:00:00Z").toEpochMilli(),GRACE=Instant.parse("2026-12-08T00:00:00Z").toEpochMilli();
    static final AtomicLong NOW=new AtomicLong(START+1000);
    @TestConfiguration static class TimeConfig {
        @Bean @Primary Clock fixedEntitlementClock(){return new Clock(){
            public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}
            public Instant instant(){return Instant.ofEpochMilli(NOW.get());}};}
    }
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired EntitlementSnapshotCodec codec;
    @Autowired EntitlementReader reader;@Autowired EntitlementQueryService queries;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;@Autowired PlatformTransactionManager manager;
    @BeforeEach void setup(){
        clear();NOW.set(START+1000);
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'SF_ENT_A','权益测试A',1),(?,'SF_ENT_B','权益测试B',1)",M,B);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'东店',1),(?,?,'西店',1)",SHOP,M,SHOP2,M);
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'ent-service','unused',0,1,'NONE'),(?,?,'ent-none','unused',0,1,'NONE')",STAFF,M,NONE,M);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'ENT_SERVICE','Service')",ROLE,M);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",ROLE+1,M,STAFF,ROLE);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,17)",ROLE+2,M,ROLE);
        jdbc.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,'ent-platform','unused',1)",PLAT);
        jdbc.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,'ent-view','查看',0)",PROLE);
        jdbc.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",PROLE+1,PLAT,PROLE);
        jdbc.update("INSERT INTO platform_role_permission(id,role_id,perm_id) SELECT ?,?,id FROM platform_permission WHERE perm_code='merchant:view'",PROLE+2,PROLE);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,'ent-old-member','顾客',1)",MEMBER,M);
        jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version) VALUES(?,0),(?,0)",M,B);
        jdbc.update("INSERT INTO saas_package_version(id,package_code,version,name,status,billing_cycles_json,base_prices_json,extra_shop_prices_json,feature_packages_json,capabilities_json,quotas_json,source_reference) VALUES(?,'TEST_ENT',1,'测试合同','PUBLISHED','[\"MONTH\"]','{}','{}','[]','[]','[]','SYNTHETIC')",PKG);
        jdbc.update("INSERT INTO saas_package(id,package_code,name,max_shop) VALUES(?,'TEST_ENT','合成旧模板',1)",PKG);
        install(M,SUB,base());
    }
    @AfterEach void clear(){
        UserContext.clear();TenantContext.clear();
        for(String table:List.of("resource_request","shop_opening_evidence","merchant_entitlement_grant","merchant_entitlement_guard","merchant_subscription_revision","customer_identity","merchant_miniapp","admin_user_role","admin_role_permission","admin_role","admin_user","member","shop","merchant"))
            jdbc.update("DELETE FROM "+table+" WHERE "+(table.equals("merchant")?"id":"merchant_id")+" IN (?,?)",M,B);
        jdbc.update("DELETE FROM saas_package_version WHERE id=?",PKG);
        jdbc.update("DELETE FROM saas_package WHERE id=?",PKG);
        jdbc.update("DELETE FROM platform_role_permission WHERE role_id=?",PROLE);jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",PLAT);
        jdbc.update("DELETE FROM platform_role WHERE id=?",PROLE);jdbc.update("DELETE FROM platform_user WHERE id=?",PLAT);
    }
    ObjectNode base(){
        ObjectNode root=json.createObjectNode().put("schemaVersion",1).put("contractKind","SUBSCRIPTION").put("billingCycle","MONTH").put("sourceReference","SYNTHETIC-EXPLICIT-CONTRACT");
        root.putObject("package").put("id",Long.toString(PKG)).put("code","TEST_ENT").put("version",1);
        root.putObject("explicitWindow").put("serviceStart",START).put("serviceEnd",END).put("graceEnd",GRACE).put("timeSource","EXPLICIT_CONTRACT");
        var cap=root.putArray("capabilities").addObject().put("code","stored_card").put("enabled",true);cap.putObject("scope").put("mode","TENANT").putArray("shopIds");
        root.putArray("quotas").addObject().put("resource","SHOP").put("mode","UNCONFIGURED").putNull("limit").put("countingPolicy","OPENED_NOT_ARCHIVED");
        root.putObject("prices").put("currency","CNY").put("unit","FEN").put("source","EXPLICIT_CONTRACT").putNull("base").putNull("extraShop").putArray("featurePackages");return root;
    }
    LocalDateTime date(long epoch){return LocalDateTime.ofInstant(Instant.ofEpochMilli(epoch),ZoneId.of("Asia/Shanghai"));}
    TransactionTemplate tx(){TransactionTemplate tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx;}
    void install(long tenant,long id,ObjectNode root){
        var encoded=codec.encode(root.toString());
        tx().execute(status->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,tenant);
            jdbc.update("INSERT INTO merchant_subscription_revision(id,merchant_id,subscription_no,package_version_id,snapshot_json,snapshot_hash,billing_cycle,contract_kind,service_start,service_end,grace_end,time_source,status,configuration_status,entitlement_version,source_reference) VALUES(?,?,?,?,?,?,'MONTH',?,?,?,?, 'EXPLICIT_CONTRACT','ACTIVE','READY',1,'SYNTHETIC-EXPLICIT-CONTRACT')",
                id,tenant,"SYN-"+id,PKG,encoded.json(),encoded.hash(),root.path("contractKind").asText(),date(START),date(END),date(GRACE));
            jdbc.update("UPDATE merchant_entitlement_guard SET current_subscription_id=?,version=version+1 WHERE merchant_id=?",id,tenant);return null;});
    }
    void replaceSnapshot(ObjectNode value){var encoded=codec.encode(value.toString());jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",encoded.json(),encoded.hash(),SUB);}
    void grant(long id,boolean enabled,String mode,String shops,long from,long to){
        jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT',?,'stored_card',?,?,?,?,?,'ACTIVE',1,'合成测试')",id,M,SUB,"SYN-GIFT-"+id,mode,shops,"{\"enabled\":"+enabled+"}",date(from),date(to));
    }
    CurrentUser actor(long id){CurrentUser u=new CurrentUser();u.setUserId(id);u.setTokenType(TokenType.ADMIN);u.setMerchantId(M);u.setTokenVersion(0);u.setPermissions(Set.of("service:view"));UserContext.set(u);TenantContext.setTenantId(M);return u;}
    HttpHeaders headers(long id,TokenType type,Long merchant,Set<String> perms){HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(id,type,merchant,false,perms,false,0,0));return h;}
    JsonNode get(String path,HttpHeaders headers){try{return json.readTree(http.exchange(path,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());}catch(Exception e){throw new IllegalStateException(e);}}
    JsonNode post(String path,HttpHeaders headers,Object body){return http.exchange(path,HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class).getBody();}

    @Test void statusThreeActualHttpLoginMeCustomerAndLegacyRefreshKeepSafetyBoundaries(){
        String password="Local-b3s-entry-2026!",appId="wx-b3s-entry-test";
        jdbc.update("UPDATE admin_user SET password_hash=? WHERE id=?",new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password),STAFF);
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,'local-stub-only',1)",M+90,M,appId);
        jdbc.update("UPDATE merchant SET status=3 WHERE id=?",M);
        HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);
        var admin=post("/admin/login",headers,Map.of("merchantNo","SF_ENT_A","username","ent-service","password",password));
        assertEquals(0,admin.path("code").asInt(),admin.toString());assertEquals(3,admin.path("data").path("merchantStatus").asInt());assertFalse(admin.path("data").path("onboarding").asBoolean());
        var auth=new HttpHeaders();auth.setBearerAuth(admin.path("data").path("token").asText());
        assertEquals(3,get("/admin/me",auth).path("data").path("merchantStatus").asInt());
        assertEquals(0,get("/admin/service/entitlements",auth).path("code").asInt());
        headers.set("X-AppId",appId);
        var login=post("/mini/auth/login",headers,Map.of("code","b3s-customer-code"));assertEquals(0,login.path("code").asInt(),login.toString());
        auth=new HttpHeaders();auth.set("X-AppId",appId);auth.setBearerAuth(login.path("data").path("token").asText());
        var me=get("/mini/auth/me",auth);assertEquals(0,me.path("code").asInt());assertEquals("GUEST",me.path("data").path("identityType").asText());
        assertEquals(0,get("/mini/service/status",auth).path("code").asInt());
        String customerRefresh=login.path("data").path("refreshToken").asText();
        assertEquals(0,post("/mini/auth/refresh",headers,Map.of("refreshToken",customerRefresh)).path("code").asInt());
        String legacyRefresh="rt_"+jwt.generate(MEMBER,TokenType.MEMBER,M,false,Set.of(),false,60,0,JwtUtil.Purpose.REFRESH);
        assertEquals(0,post("/mini/auth/refresh",headers,Map.of("refreshToken",legacyRefresh)).path("code").asInt());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM member WHERE merchant_id=?",Integer.class,M),"guest login must not enrol a member");
        for(int safetyState:new int[]{0,2,4}){
            jdbc.update("UPDATE merchant SET status=? WHERE id=?",safetyState,M);
            assertNotEquals(0,post("/mini/auth/login",headers,Map.of("code","b3s-denied")).path("code").asInt());
            assertNotEquals(0,post("/mini/auth/refresh",headers,Map.of("refreshToken",customerRefresh)).path("code").asInt());
            assertNotEquals(0,post("/mini/auth/refresh",headers,Map.of("refreshToken",legacyRefresh)).path("code").asInt());
        }
        jdbc.update("UPDATE merchant SET status=3 WHERE id=?",M);
        jdbc.update("UPDATE merchant_miniapp SET auth_status=0 WHERE merchant_id=?",M);
        assertNotEquals(0,post("/mini/auth/refresh",headers,Map.of("refreshToken",customerRefresh)).path("code").asInt());
        assertNotEquals(0,get("/mini/service/status",auth).path("code").asInt());
    }
    @Test void directAdminProjectionChecksDatabaseAndPreservesNarrowContext(){
        var u=actor(STAFF);u.setShopScope(new ShopScope(ShopScope.Mode.ALL,Set.of(),0));
        assertEquals("SYN-"+SUB,queries.admin().subscriptionNo());assertEquals(ShopScope.Mode.NONE,u.getShopScope().mode());
        jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",STAFF);
        assertEquals(2001,assertThrows(BizException.class,queries::admin).getCode());
    }
    @Test void sourceChangeIsVisibleOnNextReadWithoutCacheInvalidationEvent(){
        assertTrue(reader.read(M).action(SHOP,"stored_card").allowed());
        tx().execute(s->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);
            grant(M+91,false,"TENANT","[]",START,END);jdbc.update("UPDATE merchant_entitlement_guard SET version=2 WHERE merchant_id=?",M);return null;});
        assertEquals(3019,reader.read(M).action(SHOP,"stored_card").errorCode());
        tx().execute(s->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);
            jdbc.update("UPDATE merchant_entitlement_grant SET status='REVOKED',version=2 WHERE id=?",M+91);jdbc.update("UPDATE merchant_entitlement_guard SET version=3 WHERE merchant_id=?",M);return null;});
        var fresh=reader.read(M);assertEquals("3",fresh.view().entitlementVersion());assertTrue(fresh.action(SHOP,"stored_card").allowed());
    }
    @Test void unknownCountingPolicyAndUnlimitedAreDistinct(){
        var root=base();var quota=(ObjectNode)root.path("quotas").get(0);quota.put("mode","UNLIMITED");replaceSnapshot(root);
        assertEquals("UNLIMITED",reader.read(M).view().quotas().get(0).mode());
        quota.put("resource","STAFF").put("countingPolicy","GUESSED_COUNT");replaceSnapshot(root);
        var q=reader.read(M).view().quotas().get(0);assertEquals("UNCONFIGURED",q.mode());assertNull(q.used());assertNull(q.countingPolicy());
    }
    @Test void customerProjectionRevalidatesTheAuthorizedApplication(){
        long customer=M+82,app=M+83;String appid="wxEntitlementTest";
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,X'01',1)",app,M,appid);
        jdbc.update("INSERT INTO customer_identity(id,merchant_id,appid,openid,status,token_version) VALUES(?,?,?,'ent-customer',1,0)",customer,M,appid);
        try {
            String token=jwt.generate(customer,TokenType.CUSTOMER,M,false,Set.of(),false,0,0,JwtUtil.Purpose.ACCESS,appid);var h=new HttpHeaders();h.setBearerAuth(token);
            assertEquals(0,get("/mini/service/status",h).path("code").asInt());
            jdbc.update("UPDATE merchant_miniapp SET auth_status=2 WHERE id=?",app);
            assertNotEquals(0,get("/mini/service/status",h).path("code").asInt());
        }finally{jdbc.update("DELETE FROM customer_identity WHERE id=?",customer);jdbc.update("DELETE FROM merchant_miniapp WHERE id=?",app);}
    }
    @Test void startEndGraceHaveExactHalfOpenMillisecondBoundaries(){
        long[] times={START-1,START,START+1,END-1,END,END+1,GRACE-1,GRACE,GRACE+1};
        String[] states={"NOT_STARTED","ACTIVE","ACTIVE","ACTIVE","GRACE","GRACE","GRACE","RESTRICTED_NEW","RESTRICTED_NEW"};
        for(int i=0;i<times.length;i++){NOW.set(times[i]);var e=reader.read(M);assertEquals(states[i],e.view().serviceState());assertEquals(i>=1&&i<=6,e.action(SHOP,"ORDER_CREATE").allowed());assertEquals(times[i],e.view().evaluatedAt());}
    }

    @Test void explicitTrialAndUnavailableFactsCannotBeRevivedByTime(){
        var root=base();root.put("contractKind","TRIAL");replaceSnapshot(root);jdbc.update("UPDATE merchant_subscription_revision SET contract_kind='TRIAL' WHERE id=?",SUB);
        long[] points={START-1,START,START+1,END-1,END,END+1,GRACE-1,GRACE,GRACE+1};
        String[] expected={"NOT_STARTED","TRIAL","TRIAL","TRIAL","GRACE","GRACE","GRACE","RESTRICTED_NEW","RESTRICTED_NEW"};
        for(int i=0;i<points.length;i++){NOW.set(points[i]);assertEquals(expected[i],reader.read(M).view().serviceState());}
        for(String state:List.of("CANCELLED","ENDED")){
            jdbc.update("UPDATE merchant_subscription_revision SET status=? WHERE id=?",state,SUB);
            for(long t:points){NOW.set(t);assertEquals("RESTRICTED_NEW",reader.read(M).view().serviceState());assertFalse(reader.read(M).action(SHOP,"ORDER_CREATE").allowed());}
        }
        jdbc.update("UPDATE merchant_subscription_revision SET status='ACTIVE' WHERE id=?",SUB);jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
        for(long t:points){NOW.set(t);assertFalse(reader.read(M).action(SHOP,"ORDER_CREATE").allowed());}
        jdbc.update("UPDATE merchant SET status=1 WHERE id=?",M);jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);
        for(long t:points){NOW.set(t);assertEquals("UNCONFIGURED",reader.read(M).view().serviceState());assertFalse(reader.read(M).action(SHOP,"ORDER_CREATE").allowed());}
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant_entitlement_guard WHERE merchant_id=?",Integer.class,M));
    }
    @Test void trialRequiresExplicitKindAndAllMissingQuotaValuesStayNull(){
        var root=base();root.put("contractKind","TRIAL");replaceSnapshot(root);jdbc.update("UPDATE merchant_subscription_revision SET contract_kind='TRIAL' WHERE id=?",SUB);
        var v=reader.read(M).view();assertEquals("TRIAL",v.serviceState());var q=v.quotas().get(0);assertAll(()->assertNull(q.limit()),()->assertNull(q.used()),()->assertNull(q.overLimit()),()->assertEquals("UNAVAILABLE",q.countingStatus()));
    }
    @Test void noGuardOrPointerNeverFallsBackToLegacyExpireAt(){
        jdbc.update("UPDATE merchant SET expire_at='2099-12-31' WHERE id=?",B);
        assertEquals("UNCONFIGURED",reader.read(B).view().serviceState());jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",B);
        var view=reader.read(B).view();assertNull(view.entitlementVersion());assertNull(view.serviceEnd());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant_entitlement_guard WHERE merchant_id=?",Integer.class,B));
    }
    @Test void crossTenantPointerIsNotUsedEvenWithSkipTenantFlag(){
        jdbc.update("UPDATE merchant_entitlement_guard SET current_subscription_id=?,version=1 WHERE merchant_id=?",SUB,B);TenantContext.setSkip(true);TenantContext.setTenantId(M);
        assertEquals("UNCONFIGURED",reader.read(B).view().serviceState());assertEquals("ACTIVE",reader.read(M).view().serviceState());assertTrue(TenantContext.isSkip());assertEquals(M,TenantContext.getTenantId());
    }
    @Test void distinctExplicitContractsDoNotLeakAcrossTenants(){
        ObjectNode root=base();((ObjectNode)root.path("capabilities").get(0)).put("enabled",false);install(B,SUB+100,root);
        assertTrue(reader.read(M).action(SHOP,"stored_card").allowed());assertFalse(reader.read(B).action(null,"stored_card").allowed());assertEquals("SYN-"+(SUB+100),reader.read(B).view().subscriptionNo());
    }
    @Test void invalidHashSchemaWindowAndForeignScopeNeverGrantAccess(){
        jdbc.update("UPDATE merchant_subscription_revision SET snapshot_hash=REPEAT('0',64) WHERE id=?",SUB);assertEquals("SNAPSHOT_HASH_MISMATCH",reader.read(M).view().reasonCodes().get(0));
        var root=base();root.put("schemaVersion",2);replaceSnapshot(root);assertEquals(3013,reader.read(M).action(SHOP,"ORDER_CREATE").errorCode());
        replaceSnapshot(base());jdbc.update("UPDATE merchant_subscription_revision SET service_end=service_start-INTERVAL 1 DAY WHERE id=?",SUB);assertFalse(reader.read(M).mini().canCreateOrder());
        jdbc.update("UPDATE merchant_subscription_revision SET service_end=? WHERE id=?",date(END),SUB);root=base();((ObjectNode)root.path("capabilities").get(0)).putObject("scope").put("mode","SHOP_SET").putArray("shopIds").add(Long.toString(SHOP+100));replaceSnapshot(root);
        assertEquals("FOREIGN_SHOP_SCOPE",reader.read(M).view().reasonCodes().get(0));
    }
    @Test void ambiguousEnabledTypesAndMissingIntervalAreUnconfigured(){
        ObjectNode root=base();((ObjectNode)root.path("capabilities").get(0)).put("enabled","true");replaceSnapshot(root);assertFalse(reader.read(M).mini().canCreateOrder());
        replaceSnapshot(base());jdbc.update("UPDATE merchant_subscription_revision SET service_start=NULL WHERE id=?",SUB);assertEquals("UNCONFIGURED",reader.read(M).view().serviceState());
    }
    @Test void terminatedContractSourcesRemainHistoricalInsteadOfConflicting(){
        grant(M+91,false,"TENANT","[]",START,END);
        for(String state:List.of("CANCELLED","ENDED")){
            jdbc.update("UPDATE merchant_subscription_revision SET status=? WHERE id=?",state,SUB);
            var e=reader.read(M);assertEquals("RESTRICTED_NEW",e.view().serviceState());assertEquals("READY",e.view().configurationStatus());
            assertFalse(e.action(SHOP,"ORDER_CREATE").allowed());assertTrue(e.mini().aftercareAvailable());
        }
    }
    @Test void futureContractDoesNotConflictUntilItsOwnEffectiveStart(){
        grant(M+91,false,"TENANT","[]",START-86400000,END);NOW.set(START-1);
        var before=reader.read(M);assertEquals("NOT_STARTED",before.view().serviceState());assertEquals("READY",before.view().configurationStatus());
        NOW.set(START);assertEquals("CONFLICT",reader.read(M).view().configurationStatus());
    }
    @Test void giftExpirationAndConflictsAffectOnlyRelevantCapability(){
        grant(M+91,false,"TENANT","[]",START+1000,START+2000);
        NOW.set(START+999);assertTrue(reader.read(M).action(SHOP,"stored_card").allowed());NOW.set(START+1000);
        var e=reader.read(M);assertEquals(3019,e.action(SHOP,"stored_card").errorCode());assertTrue(e.action(SHOP,"ORDER_CREATE").allowed());assertEquals("CONFLICT",e.view().configurationStatus());
        NOW.set(START+1001);assertEquals(3019,reader.read(M).action(SHOP,"stored_card").errorCode());
        NOW.set(START+1999);assertEquals(3019,reader.read(M).action(SHOP,"stored_card").errorCode());NOW.set(START+2000);assertTrue(reader.read(M).action(SHOP,"stored_card").allowed());
        NOW.set(START+2001);assertTrue(reader.read(M).action(SHOP,"stored_card").allowed());
    }
    @Test void unknownGrantStatusCannotSilentlyInheritContractAllow(){
        grant(M+91,false,"TENANT","[]",START,END);
        for(String status:List.of("DRAFT","REVOKED","EXPIRED")){
            jdbc.update("UPDATE merchant_entitlement_grant SET status=? WHERE id=?",status,M+91);
            assertTrue(reader.read(M).action(null,"STORED_RECHARGE").allowed(),status);
        }
        jdbc.update("UPDATE merchant_entitlement_grant SET status='ACTVE' WHERE id=?",M+91);
        var e=reader.read(M);
        assertAll(
            ()->assertEquals(3013,e.action(null,"STORED_RECHARGE").errorCode()),
            ()->assertEquals("INCOMPLETE",e.view().configurationStatus()),
            ()->assertTrue(e.view().reasonCodes().contains("INVALID_GRANT:stored_card")),
            ()->assertTrue(e.action(SHOP,"ORDER_CREATE").allowed()),
            ()->assertTrue(e.mini().aftercareAvailable()),
            ()->assertTrue(e.view().allowedAftercareActions().contains("REFUND")));
    }
    @Test void tenantActionCannotIgnoreAnOppositeShopScopedSource(){
        grant(M+91,false,"SHOP_SET","[\""+SHOP+"\"]",START,END);
        assertEquals(3019,reader.read(M).action(SHOP,"stored_card").errorCode());
        assertTrue(reader.read(M).action(SHOP2,"stored_card").allowed());
        var aggregate=reader.read(M).action(null,"stored_card");assertFalse(aggregate.allowed());assertEquals("SHOP_CONTEXT_REQUIRED",aggregate.reason());
    }
    @Test void oppositeValuesInDifferentShopsRequireContextButAreNotConflict(){
        var root=base();((ObjectNode)root.path("capabilities").get(0)).putObject("scope").put("mode","SHOP_SET").putArray("shopIds").add(Long.toString(SHOP));replaceSnapshot(root);
        grant(M+91,false,"SHOP_SET","[\""+SHOP2+"\"]",START,END);
        var e=reader.read(M);assertEquals("READY",e.view().configurationStatus());assertTrue(e.action(SHOP,"stored_card").allowed());assertEquals(3011,e.action(SHOP2,"stored_card").errorCode());
        var cap=e.view().capabilities().stream().filter(c->c.code().equals("stored_card")).findFirst().orElseThrow();assertNull(cap.scope());assertEquals("SHOP_CONTEXT_REQUIRED",cap.reason());assertEquals(2,cap.sources().size());
    }
    @Test void sameValueSourcesMergeAndUnknownCodeNeverEnablesAnAction(){
        grant(M+91,true,"SHOP_SET","[\""+SHOP+"\"]",START,END);assertTrue(reader.read(M).action(SHOP,"stored_card").allowed());assertTrue(reader.read(M).action(null,"stored_card").allowed());
        var root=base();root.withArray("capabilities").addObject().put("code","stored_cadr").put("enabled",true).putObject("scope").put("mode","TENANT").putArray("shopIds");replaceSnapshot(root);
        var e=reader.read(M);assertEquals(3013,e.action(SHOP,"stored_cadr").errorCode());assertTrue(e.action(SHOP,"ORDER_CREATE").allowed());assertTrue(e.action(SHOP,"stored_card").allowed());
    }
    @Test void readsAndLegacyTemplateEditsDoNotMutateContractOrFinancialFacts(){
        Map<String,String> before=new HashMap<>();for(String t:List.of("merchant_entitlement_guard","merchant_subscription_revision","merchant_entitlement_grant","stored_account","order_payment","refund_order"))before.put(t,jdbc.queryForList("SELECT * FROM "+t+" WHERE merchant_id=?",M).toString());
        String hash=reader.read(M).view().snapshotHash();jdbc.update("UPDATE saas_package SET max_shop=max_shop+1 WHERE package_code='TEST_ENT'");
        try{for(int i=0;i<3;i++)assertEquals(hash,reader.read(M).view().snapshotHash());}finally{jdbc.update("UPDATE saas_package SET max_shop=max_shop-1 WHERE package_code='TEST_ENT'");}
        before.forEach((t,v)->assertEquals(v,jdbc.queryForList("SELECT * FROM "+t+" WHERE merchant_id=?",M).toString(),t));
    }
    @Test void adminNoneNeedsExplicitLiveActionAndTenantParameterCannotChangeAuthority(){
        var h=headers(STAFF,TokenType.ADMIN,M,Set.of("service:view"));var r=get("/admin/service/entitlements?merchantId="+B,h);assertEquals(0,r.path("code").asInt());assertEquals("SYN-"+SUB,r.path("data").path("subscriptionNo").asText());
        assertEquals(2003,get("/admin/service/entitlements",headers(NONE,TokenType.ADMIN,M,Set.of("service:view"))).path("code").asInt());
        jdbc.update("DELETE FROM admin_role_permission WHERE role_id=?",ROLE);assertEquals(2003,get("/admin/service/entitlements",h).path("code").asInt());
    }
    @Test void platformUsesLiveRoleAndCannotBorrowAdminIdentity(){
        var h=headers(PLAT,TokenType.PLATFORM,null,Set.of("merchant:view"));assertEquals(0,get("/platform/merchant/"+M+"/entitlements",h).path("code").asInt());
        jdbc.update("DELETE FROM platform_role_permission WHERE role_id=?",PROLE);assertEquals(2003,get("/platform/merchant/"+M+"/entitlements",h).path("code").asInt());
        assertNotEquals(0,get("/platform/merchant/"+M+"/entitlements",headers(STAFF,TokenType.ADMIN,M,Set.of("merchant:view"))).path("code").asInt());
    }
    @Test void miniProjectionHasOnlyFourSafeFieldsAndRejectsRevokedMember(){
        var h=headers(MEMBER,TokenType.MEMBER,M,Set.of());var r=get("/mini/service/status",h);assertEquals(0,r.path("code").asInt());
        Set<String> fields=new HashSet<>();r.path("data").fieldNames().forEachRemaining(fields::add);assertEquals(Set.of("canCreateOrder","reason","canViewOwnOrders","aftercareAvailable"),fields);assertTrue(r.path("data").path("canCreateOrder").asBoolean());
        NOW.set(GRACE);r=get("/mini/service/status",h);assertFalse(r.path("data").path("canCreateOrder").asBoolean());assertTrue(r.path("data").path("aftercareAvailable").asBoolean());
        jdbc.update("UPDATE member SET status=0 WHERE id=?",MEMBER);assertNotEquals(0,get("/mini/service/status",h).path("code").asInt());
    }
    @Test void statusThreeUsesLiveContractAndSafetyStatesStillDenyHttp(){
        var mini=headers(MEMBER,TokenType.MEMBER,M,Set.of());
        var admin=headers(STAFF,TokenType.ADMIN,M,Set.of("service:view"));
        var platform=headers(PLAT,TokenType.PLATFORM,null,Set.of("merchant:view"));
        jdbc.update("UPDATE merchant SET status=3 WHERE id=?",M);
        assertTrue(reader.read(M).mini().canCreateOrder());
        assertEquals(0,get("/mini/service/status",mini).path("code").asInt());
        assertEquals("ACTIVE",get("/admin/service/entitlements",admin).path("data").path("serviceState").asText());
        assertEquals("ACTIVE",get("/platform/merchant/"+M+"/entitlements",platform).path("data").path("serviceState").asText());
        for(int state:new int[]{1,3}){
            jdbc.update("UPDATE merchant SET status=? WHERE id=?",state,M);NOW.set(GRACE);
            var restricted=get("/mini/service/status",mini);assertEquals(0,restricted.path("code").asInt());
            assertFalse(restricted.path("data").path("canCreateOrder").asBoolean());
            assertTrue(restricted.path("data").path("canViewOwnOrders").asBoolean());
            assertEquals("RESTRICTED_NEW",get("/admin/service/entitlements",admin).path("data").path("serviceState").asText());
        }
        jdbc.update("UPDATE merchant_entitlement_guard SET current_subscription_id=NULL WHERE merchant_id=?",M);
        assertEquals("UNCONFIGURED",get("/admin/service/entitlements",admin).path("data").path("serviceState").asText());
        assertFalse(get("/mini/service/status",mini).path("data").path("canCreateOrder").asBoolean());
        for(int state:new int[]{0,2,4}){
            jdbc.update("UPDATE merchant SET status=? WHERE id=?",state,M);
            assertNotEquals(0,get("/mini/service/status",mini).path("code").asInt());
            assertNotEquals(0,get("/admin/service/entitlements",admin).path("code").asInt());
            assertFalse(reader.read(M).mini().canCreateOrder());assertTrue(reader.read(M).view().allowedAftercareActions().isEmpty());
        }
    }
    @Test void readerWaitsForGuardAndNeverMixesOldPointerWithNewGrant()throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch locked=new CountDownLatch(1),release=new CountDownLatch(1);
        try{
            Future<?> writer=pool.submit(()->tx().execute(s->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);
                grant(M+91,false,"TENANT","[]",START,END);jdbc.update("UPDATE merchant_entitlement_guard SET version=2 WHERE merchant_id=?",M);locked.countDown();await(release);return null;}));
            assertTrue(locked.await(5,TimeUnit.SECONDS));Future<?> read=pool.submit(()->reader.read(M));assertThrows(TimeoutException.class,()->read.get(200,TimeUnit.MILLISECONDS));release.countDown();writer.get(5,TimeUnit.SECONDS);
            var e=(EntitlementEvaluator.Evaluation)read.get(5,TimeUnit.SECONDS);assertEquals("2",e.view().entitlementVersion());assertEquals(3019,e.action(SHOP,"stored_card").errorCode());
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void rollbackUnderGuardLeavesPreviousHashVersionAndDecision(){
        var before=reader.read(M).view();assertThrows(IllegalStateException.class,()->tx().execute(s->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);grant(M+91,false,"TENANT","[]",START,END);jdbc.update("UPDATE merchant_entitlement_guard SET version=2 WHERE merchant_id=?",M);throw new IllegalStateException("abort");}));
        var after=reader.read(M);assertEquals(before.snapshotHash(),after.view().snapshotHash());assertEquals(before.entitlementVersion(),after.view().entitlementVersion());assertTrue(after.action(SHOP,"stored_card").allowed());
    }
    static void await(CountDownLatch latch){try{if(!latch.await(5,TimeUnit.SECONDS))throw new AssertionError("latch timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}

    @Test void trustedShopUsageHasSameRealHttpProjectionWithCurrentPermissions(){
        tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);FixtureShopOpening.legacy(jdbc,M,SHOP,M+1001);FixtureShopOpening.legacy(jdbc,M,SHOP2,M+1002);jdbc.update("UPDATE shop SET status=0,business_status=0 WHERE id=?",SHOP2);return null;});
        var root=base();((ObjectNode)root.path("quotas").get(0)).put("mode","LIMITED").put("limit",1);replaceSnapshot(root);
        var admin=headers(STAFF,TokenType.ADMIN,M,Set.of("service:view"));var platform=headers(PLAT,TokenType.PLATFORM,null,Set.of("merchant:view"));
        var a=get("/admin/service/entitlements",admin);var p=get("/platform/merchant/"+M+"/entitlements",platform);
        assertEquals(0,a.path("code").asInt());assertEquals(0,p.path("code").asInt());var quota=a.path("data").path("quotas").get(0);
        assertEquals(quota,p.path("data").path("quotas").get(0));assertEquals(2,quota.path("used").asLong());assertEquals(1,quota.path("overLimit").asLong());assertEquals("AVAILABLE",quota.path("countingStatus").asText());
        var mini=get("/mini/service/status",headers(MEMBER,TokenType.MEMBER,M,Set.of()));assertEquals(0,mini.path("code").asInt());assertEquals(4,mini.path("data").size());assertFalse(mini.path("data").has("quotas"));
        jdbc.update("DELETE FROM admin_role_permission WHERE role_id=?",ROLE);assertEquals(2003,get("/admin/service/entitlements",admin).path("code").asInt());
        jdbc.update("DELETE FROM platform_role_permission WHERE role_id=?",PROLE);assertEquals(2003,get("/platform/merchant/"+M+"/entitlements",platform).path("code").asInt());
    }
}
