package com.dining.saas;

import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real local HTTP + MySQL. Only external WeChat gateways use the existing stub. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.pay.require-config-on-order=false"})
@org.springframework.context.annotation.Import(SaasCustomerSessionHttpTest.GateConfig.class)
class SaasCustomerSessionHttpTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        FixtureGateway fixtureGateway() {return new FixtureGateway();}
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        PausingSessionAccess pausingSessionAccess(com.dining.saas.module.table.mapper.SessionParticipantMapper participants,
                ShopScopeResolver scopes) {return new PausingSessionAccess(participants,scopes);}
    }
    static class PausingSessionAccess extends com.dining.saas.module.table.service.SessionAccessService {
        volatile Long target;volatile CountDownLatch entered,release;
        final java.util.concurrent.atomic.AtomicBoolean once=new java.util.concurrent.atomic.AtomicBoolean(false);
        PausingSessionAccess(com.dining.saas.module.table.mapper.SessionParticipantMapper participants,
                ShopScopeResolver scopes) {super(participants,scopes);}
        @Override public void requireBound(Long sessionId) {
            if(Objects.equals(target,sessionId) && once.compareAndSet(true,false)) {
                entered.countDown();
                try {assertTrue(release.await(5,TimeUnit.SECONDS));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }
            super.requireBound(sessionId);
        }
    }
    static class FixtureGateway extends com.dining.saas.module.mini.gateway.StubWxLoginGateway {
        final java.util.concurrent.atomic.AtomicInteger phoneCalls=new java.util.concurrent.atomic.AtomicInteger();
        volatile CountDownLatch entered,release;
        @Override public String getPhoneNumber(com.dining.saas.module.mini.gateway.WxLoginGateway.AppCredential app,String code) {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),"Phone gateway must run outside DB transaction");
            phoneCalls.incrementAndGet();
            if("fixture-timeout".equals(code)) throw new IllegalStateException("fixture external timeout");
            if("fixture-hold".equals(code)) {
                entered.countDown();try {if(!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("fixture hold timed out");}
                catch(InterruptedException e) {Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }
            return super.getPhoneNumber(app,code);
        }
    }
    @Autowired PausingSessionAccess accessSpy;
    volatile CountDownLatch accessEntered,accessRelease;
    @Autowired FixtureGateway gateway;
    @Autowired TokenRevocationService revocations;
    @Autowired com.dining.saas.module.pay.mapper.PaymentOrderMapper payments;
    @Autowired com.dining.saas.module.pay.service.PayConfirmTxService confirmations;
    @Autowired com.dining.saas.module.table.service.TableService tables;

    static final String CONSENT_HASH="1bf67331f3ffe50f396d74ea2321b2f115f9b2f63b8d8217b954620d7ee87d1a";
    static final String APP="wx-saas-foundation-fixture";
    static final long SHOP=994801, TABLE=994802, DISH=994803, ADMIN=994804;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired SecretCipher cipher;
    @Autowired JwtUtil jwt;
    @Autowired ObjectMapper json;
    Long tenant;

    @BeforeEach void setup() {
        TenantContext.clear();UserContext.clear();
        gateway.phoneCalls.set(0);
        jdbc.update("INSERT INTO merchant (merchant_no,name,status) VALUES ('SF_HTTP','隔离基础测试',1)");
        tenant=jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no='SF_HTTP'",Long.class);
        jdbc.update("INSERT INTO merchant_membership_policy(id,merchant_id,consent_version,consent_text,enabled) VALUES(994899,?,'fixture-v1','Local test fixture only',1)",tenant);
        jdbc.update("INSERT INTO merchant_miniapp (id,merchant_id,appid,refresh_token_enc,auth_status) VALUES (994800,?,?,?,1)",tenant,APP,cipher.encryptString("fixture-only"));
        jdbc.update("INSERT INTO shop (id,merchant_id,name,business_status,status) VALUES (?,?,'A店',1,1)",SHOP,tenant);
        jdbc.update("INSERT INTO dining_table (id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES (?,?,?,'A01',4,'sf_table_a',0)",TABLE,tenant,SHOP);
        jdbc.update("INSERT INTO dish (id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES (?,?,?,'测试餐品',1,2500,1,0)",DISH,tenant,SHOP);
        jdbc.update("INSERT INTO admin_user (id,merchant_id,shop_id,username,password_hash,is_super,status,token_version) VALUES (?,?,?,'sf_staff','unused',0,1,0)",ADMIN,tenant,SHOP);
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",ADMIN);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(994805,?,?,?)",tenant,ADMIN,SHOP);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(994806,?,'sf_table_staff','Table staff')",tenant);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(994807,?,?,994806)",tenant,ADMIN);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(994808,?,994806,5)",tenant);
    }
    @AfterEach void cleanup() {
        TenantContext.clear();UserContext.clear();
        if (gateway.release!=null) gateway.release.countDown();
        if (accessRelease!=null) accessRelease.countDown();
        if(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_name='sf_fixture_member_fail'",Integer.class)>0)
            jdbc.execute("ALTER TABLE member DROP CHECK sf_fixture_member_fail");
        if (tenant==null) return;
        for (String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class)) {
            jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",tenant);
        }
        jdbc.update("DELETE FROM merchant WHERE id=?",tenant);
    }
    JsonNode call(HttpMethod method,String path,String token,Object body) {
        HttpHeaders h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.set("X-AppId",APP);
        if (token!=null) h.setBearerAuth(token);
        if (body instanceof Map<?,?> m && m.containsKey("requestId")) h.set("Idempotency-Key",String.valueOf(m.get("requestId")));
        else if (method==HttpMethod.POST && path.contains("/order/")) h.set("Idempotency-Key",UUID.randomUUID().toString());
        return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();
    }
    JsonNode ok(JsonNode n) {assertNotNull(n);assertEquals(0,n.path("code").asInt(-1),n.toString());return n.path("data");}
    JsonNode login(String code) {return ok(call(HttpMethod.POST,"/mini/auth/login",null,Map.of("code",code)));}
    String bind(String token) {return ok(call(HttpMethod.POST,"/mini/table/bind",token,Map.of("qrToken","sf_table_a"))).path("sessionNo").asText();}
    Map<String,Object> people(int n,long v,String id) {return Map.of("peopleCount",n,"expectedVersion",v,"requestId",id);}
    JsonNode save(String token,String session,Object body) {return call(HttpMethod.PUT,"/mini/session/"+session+"/people",token,body);}
    long count(String table) {return jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE merchant_id=?",Long.class,tenant);}
    JsonNode order(String token,String session) {
        return ok(call(HttpMethod.POST,"/mini/order/create",token,Map.of("sessionNo",session,"memberId",999999,
                "items",List.of(Map.of("dishId",DISH,"qty",1)),"usePoint",0,"useStored",false)));
    }

    @Test void silentLoginCreatesCustomerOnlyAndRefreshLogoutAreAppBound() {
        JsonNode a=login("guest-a"), again=login("guest-a");String token=a.path("token").asText();
        assertEquals("GUEST",a.path("identityType").asText());assertTrue(a.path("memberId").isNull());
        assertEquals(a.path("customerId"),again.path("customerId"));assertEquals(1,count("customer_identity"));assertEquals(0,count("member"));
        assertEquals("GUEST",ok(call(HttpMethod.GET,"/mini/auth/me",token,null)).path("identityType").asText());
        assertEquals(3016,call(HttpMethod.GET,"/mini/member/profile",token,null).path("code").asInt());
        JsonNode refreshed=ok(call(HttpMethod.POST,"/mini/auth/refresh",null,Map.of("refreshToken",a.path("refreshToken").asText())));
        assertEquals("customer",refreshed.path("tokenType").asText());
        assertNotEquals(0,call(HttpMethod.POST,"/mini/auth/refresh",null,Map.of("refreshToken","rt_"+token)).path("code").asInt());
        HttpHeaders wrong=new HttpHeaders();wrong.setBearerAuth(token);wrong.set("X-AppId","another-app");
        assertEquals(403,http.exchange("/mini/auth/me",HttpMethod.GET,new HttpEntity<>(wrong),JsonNode.class).getStatusCode().value());
        ok(call(HttpMethod.POST,"/mini/auth/logout",token,Map.of()));
        assertNotEquals(0,call(HttpMethod.GET,"/mini/auth/me",token,null).path("code").asInt());
        assertNotEquals(0,call(HttpMethod.POST,"/mini/auth/refresh",null,Map.of("refreshToken",a.path("refreshToken").asText())).path("code").asInt());
    }

    @Test void sameTableOnlyShowsOwnOrdersAndNeverFrozenTableTotals() {
        JsonNode a=login("a"),b=login("b");String ta=a.path("token").asText(),tb=b.path("token").asText(),s=bind(ta);
        assertNotEquals(0,call(HttpMethod.GET,"/mini/session/"+s,tb,null).path("code").asInt());
        assertEquals(s,bind(tb));assertEquals(1,count("dining_session"));
        JsonNode oa=order(ta,s),ob=order(tb,s);String no=oa.path("orderNo").asText();
        assertTrue(oa.path("memberId").isNull());assertEquals(a.path("customerId").asText(),oa.path("customerId").asText());
        JsonNode own=ok(call(HttpMethod.GET,"/mini/session/"+s,ta,null));
        assertEquals(1,own.path("orders").size());assertEquals(no,own.path("orders").get(0).path("orderNo").asText());assertEquals(2500,own.path("totalAmount").asLong());
        assertEquals(1,ok(call(HttpMethod.GET,"/mini/order/list",ta,null)).path("records").size());
        assertEquals(2500,ok(call(HttpMethod.POST,"/mini/table/bind",ta,Map.of("qrToken","sf_table_a"))).path("totalAmount").asLong());
        for (String endpoint:List.of("/mini/order/"+no,"/mini/order/"+no+"/pay-status"))
            assertNotEquals(0,call(HttpMethod.GET,endpoint,tb,null).path("code").asInt());
        for (String action:List.of("cancel","prepay","add-dish"))
            assertNotEquals(0,call(HttpMethod.POST,"/mini/order/"+no+"/"+action,tb,Map.of("items",List.of(Map.of("dishId",DISH,"qty",1)))).path("code").asInt());
        jdbc.update("UPDATE dining_session SET status=2,total_amount=7777 WHERE session_no=? AND merchant_id=?",s,tenant);
        JsonNode closed=ok(call(HttpMethod.GET,"/mini/session/"+s,ta,null));assertEquals(2500,closed.path("totalAmount").asLong());assertEquals(1,closed.path("orders").size());
        assertFalse(closed.toString().contains(ob.path("orderNo").asText()));
    }

    @Test void peopleSavePersistsConflictsAndOriginalRequestRecovers() {
        String a=login("a").path("token").asText(),b=login("b").path("token").asText(),s=bind(a);bind(b);
        JsonNode saved=ok(save(a,s,people(3,0,"first")));assertEquals(1,saved.path("peopleVersion").asLong());
        assertEquals(3,ok(call(HttpMethod.GET,"/mini/session/"+s,b,null)).path("peopleCount").asInt());
        assertEquals(3014,save(b,s,people(4,0,"stale")).path("code").asInt());
        ok(save(b,s,people(5,1,"second")));
        assertEquals(1,ok(save(a,s,people(3,0,"first"))).path("peopleVersion").asLong());
        assertEquals(5,jdbc.queryForObject("SELECT people_count FROM dining_session WHERE merchant_id=?",Integer.class,tenant));
        assertNotEquals(0,save(a,s,people(6,0,"first")).path("code").asInt());
        assertEquals(3,ok(call(HttpMethod.GET,"/mini/session/"+s+"/people-requests/first",a,null)).path("peopleCount").asInt());
        assertNotEquals(0,call(HttpMethod.GET,"/mini/session/"+s+"/people-requests/first",b,null).path("code").asInt());
        assertEquals(0,count("kitchen_order"));assertEquals(0,count("order"));
    }

    @Test void invalidPeopleAndClosedSessionNeverWriteOrReopen() {
        String token=login("a").path("token").asText(),s=bind(token);
        for (Object n:List.of(0,100,2.5,"3")) {
            assertEquals(1000,save(token,s,Map.of("peopleCount",n,"expectedVersion",0,"requestId","invalid")).path("code").asInt());
        }
        assertNotEquals(0,save(token,s,Map.of("expectedVersion",0,"requestId","empty")).path("code").asInt());
        assertNull(jdbc.queryForObject("SELECT people_count FROM dining_session WHERE merchant_id=?",Integer.class,tenant));
        jdbc.update("UPDATE dining_session SET status=2 WHERE merchant_id=?",tenant);
        jdbc.update("UPDATE dining_table SET session_id=NULL,status=0 WHERE id=?",TABLE);
        assertEquals(3015,save(token,s,people(4,0,"closed")).path("code").asInt());assertEquals(1,count("dining_session"));
    }

    @Test void parallelBindingAndVersionUpdatesHaveSingleWinner() throws Exception {
        String a=login("a").path("token").asText(),b=login("b").path("token").asText();
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start=new CountDownLatch(1);
            Future<String> fa=pool.submit(()->{start.await();return bind(a);});Future<String> fb=pool.submit(()->{start.await();return bind(b);});start.countDown();
            String s=fa.get(15,TimeUnit.SECONDS);assertEquals(s,fb.get(15,TimeUnit.SECONDS));assertEquals(1,count("dining_session"));
            CountDownLatch update=new CountDownLatch(1);
            Future<JsonNode> ua=pool.submit(()->{update.await();return save(a,s,people(3,0,"ca"));});
            Future<JsonNode> ub=pool.submit(()->{update.await();return save(b,s,people(4,0,"cb"));});update.countDown();
            List<Integer> codes=List.of(ua.get(15,TimeUnit.SECONDS).path("code").asInt(),ub.get(15,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(1,codes.stream().filter(c->c==0).count());assertEquals(1,codes.stream().filter(c->c==3014).count());
            assertEquals(1,count("dining_session_people_request"));
        } finally {pool.shutdownNow();}
    }

    @Test void explicitJoinPreservesGuestOrdersAndRefusesPhoneConflicts() {
        String a=login("a").path("token").asText(),b=login("b").path("token").asText(),s=bind(a);
        JsonNode old=order(a,s);String no=old.path("orderNo").asText();
        Map<String,Object> req=Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","join-a");
        JsonNode joined=ok(call(HttpMethod.POST,"/mini/member/join",a,req));assertEquals("MEMBER",joined.path("identityType").asText());assertEquals(1,count("member"));
        assertEquals(joined,ok(call(HttpMethod.POST,"/mini/member/join",a,req)));assertEquals(1,count("member"));
        assertEquals("MEMBER",ok(call(HttpMethod.GET,"/mini/auth/me",a,null)).path("identityType").asText());
        assertEquals(no,ok(call(HttpMethod.GET,"/mini/order/"+no,a,null)).path("orderNo").asText());
        assertNull(jdbc.queryForObject("SELECT member_id FROM `order` WHERE order_no=?",Long.class,no));
        assertNotEquals(0,call(HttpMethod.POST,"/mini/member/join",b,Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","join-b")).path("code").asInt());
        assertEquals("GUEST",ok(call(HttpMethod.GET,"/mini/auth/me",b,null)).path("identityType").asText());assertEquals(1,count("member"));
    }

    @Test void staffPeopleUpdateRequiresActualShopScope() {
        String a=login("a").path("token").asText(),s=bind(a);
        String staff=jwt.generate(ADMIN,TokenType.ADMIN,tenant,false,Set.of("table:operate"),false,0,0);
        ok(call(HttpMethod.PUT,"/admin/table/session/"+s+"/people",staff,people(5,0,"staff-ok")));
        assertEquals(5,ok(call(HttpMethod.GET,"/mini/session/"+s,a,null)).path("peopleCount").asInt());
        jdbc.update("UPDATE admin_user SET scope_mode='NONE',token_version=token_version+1,authorization_version=authorization_version+1 WHERE id=?",ADMIN);
        assertNotEquals(0,call(HttpMethod.PUT,"/admin/table/session/"+s+"/people",staff,people(6,1,"wrong-shop")).path("code").asInt());
        assertEquals(5,jdbc.queryForObject("SELECT people_count FROM dining_session WHERE merchant_id=?",Integer.class,tenant));
    }

    @Test void unboundGuestCannotOrderByGuessedSessionOrForgedIds() {
        String a=login("a").path("token").asText(),b=login("b").path("token").asText(),s=bind(a);
        Long sid=jdbc.queryForObject("SELECT id FROM dining_session WHERE merchant_id=?",Long.class,tenant);
        for (Map<String,Object> locator:List.of(Map.<String,Object>of("sessionNo",s),Map.<String,Object>of("shopId",SHOP,"tableId",TABLE,"sessionId",sid))) {
            Map<String,Object> body=new HashMap<>(locator);body.put("items",List.of(Map.of("dishId",DISH,"qty",1)));
            assertNotEquals(0,call(HttpMethod.POST,"/mini/order/create",b,body).path("code").asInt());
        }
        assertEquals(0,count("order"));
        assertEquals(3016,call(HttpMethod.POST,"/mini/order/preview",a,Map.of("sessionNo",s,"memberId",994999,"useStored",true,"items",List.of(Map.of("dishId",DISH,"qty",1)))).path("code").asInt());
    }
    @Test void joinReceiptRejectsChangedInputAndWrongActor() {
        String a=login("a").path("token").asText(),b=login("b").path("token").asText();
        Map<String,Object> request=Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","join-idem");
        ok(call(HttpMethod.POST,"/mini/member/join",a,request));
        ok(call(HttpMethod.POST,"/mini/member/join",a,request));
        assertEquals(1,gateway.phoneCalls.get());
        assertEquals(1000,call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","changed","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","join-idem")).path("code").asInt());
        assertEquals("SUCCEEDED",ok(call(HttpMethod.GET,"/mini/member/join-requests/join-idem",a,null)).path("status").asText());
        assertNotEquals(0,call(HttpMethod.GET,"/mini/member/join-requests/join-idem",b,null).path("code").asInt());
        assertNotEquals(0,call(HttpMethod.POST,"/mini/member/join-requests/join-idem/resume",b,Map.of()).path("code").asInt());
        HttpHeaders headers=new HttpHeaders();headers.setBearerAuth(a);headers.set("X-AppId",APP);headers.set("Idempotency-Key","different");
        assertEquals(1000,http.postForObject("/mini/member/join",new HttpEntity<>(request,headers),JsonNode.class).path("code").asInt());
    }

    @Test void verifiedPhoneSurvivesBusinessRollbackAndResumesWithoutGateway() {
        String a=login("resume").path("token").asText();
        jdbc.execute("ALTER TABLE member ADD CONSTRAINT sf_fixture_member_fail CHECK (merchant_id <> "+tenant+")");
        JsonNode failed=call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","recover"));
        assertTrue(failed.path("code").asInt()>=5000,failed.toString());
        assertEquals(0,count("member"));
        assertEquals("VERIFIED",ok(call(HttpMethod.GET,"/mini/member/join-requests/recover",a,null)).path("status").asText());
        jdbc.execute("ALTER TABLE member DROP CHECK sf_fixture_member_fail");
        ok(call(HttpMethod.POST,"/mini/member/join-requests/recover/resume",a,Map.of()));
        assertEquals(1,count("member"));assertEquals(1,gateway.phoneCalls.get());
        assertFalse(jdbc.queryForObject("SELECT request_hash FROM member_join_request WHERE merchant_id=?",String.class,tenant).contains("pc_"));
    }

    @Test void changedConsentReleasesVerifiedRequestAndAllowsNewExplicitJoin() {
        String a=login("consent").path("token").asText();
        jdbc.execute("ALTER TABLE member ADD CONSTRAINT sf_fixture_member_fail CHECK (merchant_id <> "+tenant+")");
        call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","old-consent"));
        jdbc.execute("ALTER TABLE member DROP CHECK sf_fixture_member_fail");
        jdbc.update("UPDATE member_join_request SET consent_version='expired-fixture' WHERE merchant_id=?",tenant);
        assertEquals(3014,call(HttpMethod.POST,"/mini/member/join-requests/old-consent/resume",a,Map.of()).path("code").asInt());
        JsonNode receipt=ok(call(HttpMethod.GET,"/mini/member/join-requests/old-consent",a,null));
        assertEquals("FAILED",receipt.path("status").asText());assertEquals("CONSENT_CHANGED",receipt.path("reason").asText());
        assertNull(jdbc.queryForObject("SELECT phone_enc FROM member_join_request WHERE merchant_id=?",byte[].class,tenant));
        ok(call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","new-consent")));
        assertEquals(1,count("member"));
    }

    @Test void unknownPhoneVerificationNeverConsumesOriginalCodeTwice() {
        String a=login("timeout").path("token").asText();
        Map<String,Object> request=Map.of("phoneCode","fixture-timeout","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","timeout");
        assertEquals(3018,call(HttpMethod.POST,"/mini/member/join",a,request).path("code").asInt());
        assertEquals(3018,call(HttpMethod.POST,"/mini/member/join",a,request).path("code").asInt());
        assertEquals("UNKNOWN",ok(call(HttpMethod.GET,"/mini/member/join-requests/timeout",a,null)).path("status").asText());
        assertEquals(1,gateway.phoneCalls.get());assertEquals(0,count("member"));
        ok(call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","authorized-again")));
        assertEquals(1,count("member"));
    }

    @Test void blockedPhoneGatewayDoesNotBlockMerchantLoginOrPermitParallelJoin() throws Exception {
        String a=login("hold").path("token").asText();gateway.entered=new CountDownLatch(1);gateway.release=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Future<JsonNode> pending=pool.submit(()->call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","fixture-hold","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","held")));
            assertTrue(gateway.entered.await(5,TimeUnit.SECONDS));
            Future<JsonNode> other=pool.submit(()->login("another-customer"));
            assertEquals("GUEST",other.get(2,TimeUnit.SECONDS).path("identityType").asText());
            assertEquals(3018,call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","second" )).path("code").asInt());
            gateway.release.countDown();ok(pending.get(5,TimeUnit.SECONDS));assertEquals(1,count("member"));
        } finally {gateway.release.countDown();pool.shutdownNow();}
    }

    @Test void linkedMemberRevocationInvalidatesCustomerAccessAndRefreshEvenAfterUnfreeze() {
        JsonNode identity=login("revoke");String token=identity.path("token").asText();
        Long member=Long.valueOf(ok(call(HttpMethod.POST,"/mini/member/join",token,Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","join-revoke"))).path("memberId").asText());
        TenantContext.setTenantId(tenant);
        try {revocations.revokeMember(member);} finally {TenantContext.clear();}
        jdbc.update("UPDATE member SET status=1 WHERE id=?",member);
        assertNotEquals(0,call(HttpMethod.GET,"/mini/auth/me",token,null).path("code").asInt());
        assertNotEquals(0,call(HttpMethod.POST,"/mini/auth/refresh",null,Map.of("refreshToken",identity.path("refreshToken").asText())).path("code").asInt());
        assertEquals("MEMBER",login("revoke").path("identityType").asText());
    }

    @Test void closedSessionCannotTransferAndPeopleRaceWithMergeRemainsConsistent() throws Exception {
        String a=login("merge").path("token").asText(),s=bind(a);
        long other=TABLE+10;
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES (?,?,?,'A02',4,'sf_table_b',0)",other,tenant,SHOP);
        String target=ok(call(HttpMethod.POST,"/mini/table/bind",a,Map.of("qrToken","sf_table_b"))).path("sessionNo").asText();
        String staff=jwt.generate(ADMIN,TokenType.ADMIN,tenant,false,Set.of("table:operate"),false,0,0);
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
        try {
            Future<JsonNode> edit=pool.submit(()->{start.await();return save(a,s,people(4,0,"merge-race"));});
            Future<JsonNode> merge=pool.submit(()->{start.await();return call(HttpMethod.POST,"/admin/table/merge",staff,Map.of("sourceSessionNo",s,"targetSessionNo",target));});
            start.countDown();JsonNode saved=edit.get(5,TimeUnit.SECONDS);ok(merge.get(5,TimeUnit.SECONDS));
            assertTrue(List.of(0,3015).contains(saved.path("code").asInt()),saved.toString());
            assertEquals(4,jdbc.queryForObject("SELECT status FROM dining_session WHERE session_no=? AND merchant_id=?",Integer.class,s,tenant));
            assertEquals(0,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,TABLE));
        } finally {pool.shutdownNow();}
        JsonNode transfer=call(HttpMethod.POST,"/admin/table/transfer",staff,Map.of("sessionNo",s,"targetTableId",TABLE));
        assertNotEquals(0,transfer.path("code").asInt());
        assertNull(jdbc.queryForObject("SELECT session_id FROM dining_table WHERE id=?",Long.class,TABLE));
    }

    @Test void unprovenOrDifferentAppLegacyMemberCannotBeClaimedByOpenidAlone() {
        String code="same-string";
        var identity=gateway.code2Session(com.dining.saas.module.mini.gateway.WxLoginGateway.AppCredential.of(APP,null),code);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,identity_appid,status) VALUES(994820,?,?,NULL,1)",tenant,identity.openid());
        JsonNode a=login(code);assertEquals("GUEST",a.path("identityType").asText());
        assertNull(jdbc.queryForObject("SELECT member_id FROM customer_identity WHERE merchant_id=?",Long.class,tenant));
        String otherApp="wx-second-valid-app";
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(994821,?,?,?,1)",tenant,otherApp,cipher.encryptString("fixture"));
        String bCode="legacy-in-other-app";
        String bOpenid=gateway.code2Session(com.dining.saas.module.mini.gateway.WxLoginGateway.AppCredential.of(otherApp,null),bCode).openid();
        jdbc.update("INSERT INTO member(id,merchant_id,openid,identity_appid,status) VALUES(994822,?,?,?,1)",tenant,bOpenid,APP);
        HttpHeaders headers=new HttpHeaders();headers.set("X-AppId",otherApp);
        JsonNode b=ok(http.postForObject("/mini/auth/login",new HttpEntity<>(Map.of("code",bCode),headers),JsonNode.class));
        assertEquals("GUEST",b.path("identityType").asText());
        assertEquals(2,count("member"));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM customer_identity WHERE merchant_id=? AND member_id IS NOT NULL",Integer.class,tenant));
        assertEquals(3017,call(HttpMethod.POST,"/mini/member/join",a.path("token").asText(),Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","unproven" )).path("code").asInt());
        assertEquals("IDENTITY_REVIEW_REQUIRED",ok(call(HttpMethod.GET,"/mini/member/join-requests/unproven",a.path("token").asText(),null)).path("reason").asText());
    }

    @Test void foreignTenantCustomerCannotReadBindOrChangeSession() {
        String a=login("tenant-a").path("token").asText(),s=bind(a);
        jdbc.update("INSERT INTO merchant(merchant_no,name,status) VALUES('SF_HTTP_B','B商户',1)");
        Long foreign=jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no='SF_HTTP_B'",Long.class);
        String appB="wx-foreign-tenant-app";
        try {
            jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(994830,?,?,?,1)",foreign,appB,cipher.encryptString("fixture"));
            HttpHeaders headers=new HttpHeaders();headers.set("X-AppId",appB);
            JsonNode b=ok(http.postForObject("/mini/auth/login",new HttpEntity<>(Map.of("code","b"),headers),JsonNode.class));
            headers.setBearerAuth(b.path("token").asText());
            assertNotEquals(0,http.exchange("/mini/session/"+s,HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getBody().path("code").asInt());
            assertNotEquals(0,http.postForObject("/mini/table/bind",new HttpEntity<>(Map.of("qrToken","sf_table_a"),headers),JsonNode.class).path("code").asInt());
            assertNotEquals(0,http.exchange("/mini/session/"+s+"/people",HttpMethod.PUT,new HttpEntity<>(people(9,0,"foreign"),headers),JsonNode.class).getBody().path("code").asInt());
            assertNull(jdbc.queryForObject("SELECT people_count FROM dining_session WHERE merchant_id=?",Integer.class,tenant));
        } finally {
            jdbc.update("DELETE FROM customer_identity WHERE merchant_id=?",foreign);jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id=?",foreign);jdbc.update("DELETE FROM merchant WHERE id=?",foreign);
        }
    }

    @Test void guestPrepayAndStubConfirmationKeepOwnershipWithoutMemberAssets() throws Exception {
        String a=login("payer").path("token").asText(),b=login("other").path("token").asText(),s=bind(a);
        var generator=java.security.KeyPairGenerator.getInstance("RSA");generator.initialize(2048);
        String pem="-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,"\n".getBytes()).encodeToString(generator.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(994840,?,'wechat',?,'1900000109',?,?,'SF_SERIAL','sf_fixture_notify_token',1)",tenant,APP,cipher.encryptString("0123456789abcdef0123456789abcdef"),cipher.encryptString(pem));
        String no=order(a,s).path("orderNo").asText();
        JsonNode prepay=ok(call(HttpMethod.POST,"/mini/order/"+no+"/prepay",a,Map.of()));assertEquals(APP,prepay.path("appId").asText());
        assertEquals(prepay.path("paymentNo"),ok(call(HttpMethod.POST,"/mini/order/"+no+"/prepay",a,Map.of())).path("paymentNo"));
        assertNotEquals(0,call(HttpMethod.POST,"/mini/order/"+no+"/prepay",b,Map.of()).path("code").asInt());
        TenantContext.setTenantId(tenant);
        try {
            var payment=payments.findByOrderNo(no);
            assertEquals(com.dining.saas.module.pay.service.PayConfirmTxService.Outcome.CONFIRMED,confirmations.confirmPaidInTx(payment,"sf_stub_tx"));
            assertEquals(com.dining.saas.module.pay.service.PayConfirmTxService.Outcome.DUPLICATE,confirmations.confirmPaidInTx(payment,"sf_stub_tx"));
        } finally {TenantContext.clear();}
        assertEquals(1,count("kitchen_order"));assertEquals(0,count("member"));assertEquals(0,count("point_flow"));assertEquals(0,count("stored_flow"));
        assertNotEquals(0,ok(call(HttpMethod.GET,"/mini/order/"+no,a,null)).path("status").asInt());
        jdbc.update("UPDATE merchant_pay_config SET appid='wx-other-payment-app' WHERE merchant_id=?",tenant);
        String no2=order(a,s).path("orderNo").asText();
        assertNotEquals(0,call(HttpMethod.POST,"/mini/order/"+no2+"/prepay",a,Map.of()).path("code").asInt());
        assertEquals(1,count("payment_order"));
    }

    @Test void missingOrChangedMerchantPolicyNeverReusesOldConsent() {
        String token=login("policy").path("token").asText();
        JsonNode original=ok(call(HttpMethod.GET,"/mini/auth/me",token,null));assertTrue(original.path("membershipAvailable").asBoolean());assertEquals(CONSENT_HASH,original.path("consentHash").asText());
        jdbc.update("UPDATE merchant_membership_policy SET enabled=0 WHERE merchant_id=?",tenant);
        assertFalse(ok(call(HttpMethod.GET,"/mini/auth/me",token,null)).path("membershipAvailable").asBoolean());
        Map<String,Object> request=Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","policy");
        assertEquals(3013,call(HttpMethod.POST,"/mini/member/join",token,request).path("code").asInt());
        jdbc.update("UPDATE merchant_membership_policy SET enabled=1,consent_text='Changed fixture text' WHERE merchant_id=?",tenant);
        assertEquals(3014,call(HttpMethod.POST,"/mini/member/join",token,request).path("code").asInt());
        assertEquals(0,gateway.phoneCalls.get());assertEquals(0,count("member"));
        assertNotNull(bind(token));
    }

    @Test void successfulJoinReplaySurvivesLaterPolicyChanges() {
        String token=login("policy-replay").path("token").asText();
        Map<String,Object> request=Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","joined-before-change");
        JsonNode joined=ok(call(HttpMethod.POST,"/mini/member/join",token,request));
        jdbc.update("UPDATE merchant_membership_policy SET enabled=0,consent_version='v2',consent_text='Updated text' WHERE merchant_id=?",tenant);
        assertEquals(joined,ok(call(HttpMethod.POST,"/mini/member/join",token,request)));
        assertEquals(1,gateway.phoneCalls.get());assertEquals(1,count("member"));
    }

    @Test void legacyOpenidMustMatchExactlyEvenWhenOldColumnIsCaseInsensitive() {
        String code="case-sensitive-legacy";
        String openid=gateway.code2Session(com.dining.saas.module.mini.gateway.WxLoginGateway.AppCredential.of(APP,null),code).openid();
        String different=openid.toUpperCase(java.util.Locale.ROOT);assertNotEquals(openid,different);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,identity_appid,status) VALUES(994850,?,?,?,1)",tenant,different,APP);
        JsonNode identity=login(code);assertEquals("GUEST",identity.path("identityType").asText());
        assertNull(jdbc.queryForObject("SELECT member_id FROM customer_identity WHERE merchant_id=?",Long.class,tenant));
        assertEquals(different,jdbc.queryForObject("SELECT openid FROM member WHERE id=994850",String.class));
    }

    @Test void merchantPoliciesAreIsolatedAndMissingPolicyDoesNotBorrowAnotherTenant() {
        String a=login("policy-a").path("token").asText();
        jdbc.update("INSERT INTO merchant(merchant_no,name,status) VALUES('SF_POLICY_B','B商户协议测试',1)");
        Long b=jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no='SF_POLICY_B'",Long.class);
        String appB="wx-policy-isolation-b";
        try {
            jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(994860,?,?,?,1)",b,appB,cipher.encryptString("fixture"));
            jdbc.update("INSERT INTO merchant_membership_policy(id,merchant_id,consent_version,consent_text,enabled) VALUES(994861,?,'fixture-v1','Tenant B distinct test policy',1)",b);
            HttpHeaders headers=new HttpHeaders();headers.set("X-AppId",appB);
            JsonNode identity=ok(http.postForObject("/mini/auth/login",new HttpEntity<>(Map.of("code","policy-b"),headers),JsonNode.class));
            headers.setBearerAuth(identity.path("token").asText());
            JsonNode meB=ok(http.exchange("/mini/auth/me",HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getBody());
            assertEquals("Tenant B distinct test policy",meB.path("consentText").asText());assertNotEquals(CONSENT_HASH,meB.path("consentHash").asText());
            assertEquals("Local test fixture only",ok(call(HttpMethod.GET,"/mini/auth/me",a,null)).path("consentText").asText());
            headers.set("Idempotency-Key","policy-cross-tenant");
            Map<String,Object> body=Map.of("phoneCode","pc_13800009948","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","policy-cross-tenant");
            assertEquals(3014,http.postForObject("/mini/member/join",new HttpEntity<>(body,headers),JsonNode.class).path("code").asInt());
            jdbc.update("DELETE FROM merchant_membership_policy WHERE merchant_id=?",b);
            JsonNode missing=ok(http.exchange("/mini/auth/me",HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getBody());
            assertFalse(missing.path("membershipAvailable").asBoolean());assertEquals("",missing.path("consentText").asText());
            assertEquals(3013,http.postForObject("/mini/member/join",new HttpEntity<>(body,headers),JsonNode.class).path("code").asInt());
            assertEquals(0,gateway.phoneCalls.get());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM member WHERE merchant_id=?",Integer.class,b));
            assertTrue(ok(call(HttpMethod.GET,"/mini/auth/me",a,null)).path("membershipAvailable").asBoolean());
        } finally {
            for(String table:List.of("member_join_request","customer_identity","merchant_membership_policy","merchant_miniapp")) jdbc.update("DELETE FROM "+table+" WHERE merchant_id=?",b);
            jdbc.update("DELETE FROM merchant WHERE id=?",b);
        }
    }

    @Test void expiredPhoneWorkerCannotCommitAfterReplacementJoinSucceeds() throws Exception {
        String a=login("expired-worker").path("token").asText();
        gateway.entered=new CountDownLatch(1);gateway.release=new CountDownLatch(1);
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try {
            Future<JsonNode> old=pool.submit(()->call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","fixture-hold","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","old-worker")));
            assertTrue(gateway.entered.await(5,TimeUnit.SECONDS));
            jdbc.update("UPDATE member_join_request SET lease_until=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE merchant_id=? AND request_id='old-worker'",tenant);
            JsonNode joined=ok(call(HttpMethod.POST,"/mini/member/join",a,Map.of("phoneCode","pc_13800009951","consentVersion","fixture-v1","consentHash",CONSENT_HASH,"requestId","replacement-worker")));
            gateway.release.countDown();assertEquals(3018,old.get(5,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(1,count("member"));assertEquals(joined.path("memberId").asText(),ok(call(HttpMethod.GET,"/mini/auth/me",a,null)).path("memberId").asText());
            assertEquals("UNKNOWN",jdbc.queryForObject("SELECT status FROM member_join_request WHERE merchant_id=? AND request_id='old-worker'",String.class,tenant));
            assertNull(jdbc.queryForObject("SELECT phone_enc FROM member_join_request WHERE merchant_id=? AND request_id='old-worker'",byte[].class,tenant));
            assertEquals("13800009951",cipher.decryptToString(jdbc.queryForObject("SELECT phone_enc FROM member WHERE merchant_id=?",byte[].class,tenant)));
        } finally {gateway.release.countDown();pool.shutdownNow();}
    }

    void pauseNextBoundCheck(long sessionId) {
        accessEntered=new CountDownLatch(1);accessRelease=new CountDownLatch(1);
        accessSpy.target=sessionId;accessSpy.entered=accessEntered;accessSpy.release=accessRelease;accessSpy.once.set(true);
    }

    @Test void stalePeopleReadCannotWriteAfterTransferCommits() throws Exception {
        String a=login("held-transfer").path("token").asText(),session=bind(a);
        Long sid=jdbc.queryForObject("SELECT id FROM dining_session WHERE merchant_id=?",Long.class,tenant);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(994870,?,?,'A02',4,'sf_held_target',0)",tenant,SHOP);
        pauseNextBoundCheck(sid);ExecutorService pool=Executors.newSingleThreadExecutor();
        try {
            Future<JsonNode> update=pool.submit(()->save(a,session,people(6,0,"stale-transfer")));
            assertTrue(accessEntered.await(5,TimeUnit.SECONDS));
            String staff=jwt.generate(ADMIN,TokenType.ADMIN,tenant,false,Set.of("table:operate"),false,0,0);
            ok(call(HttpMethod.POST,"/admin/table/transfer",staff,Map.of("sessionNo",session,"targetTableId",994870)));
            accessRelease.countDown();assertEquals(3015,update.get(5,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(994870L,jdbc.queryForObject("SELECT table_id FROM dining_session WHERE id=?",Long.class,sid));
            assertNull(jdbc.queryForObject("SELECT people_count FROM dining_session WHERE id=?",Integer.class,sid));
            assertEquals(0,count("dining_session_people_request"));
        } finally {accessRelease.countDown();pool.shutdownNow();}
    }

    @Test void stalePeopleReadCannotPolluteNextSessionAfterCloseAndReopen() throws Exception {
        String a=login("held-close").path("token").asText(),session=bind(a);
        Long sid=jdbc.queryForObject("SELECT id FROM dining_session WHERE merchant_id=?",Long.class,tenant);
        pauseNextBoundCheck(sid);ExecutorService pool=Executors.newSingleThreadExecutor();
        try {
            Future<JsonNode> update=pool.submit(()->save(a,session,people(7,0,"stale-close")));
            assertTrue(accessEntered.await(5,TimeUnit.SECONDS));
            String staff=jwt.generate(ADMIN,TokenType.ADMIN,tenant,false,Set.of("table:operate"),false,0,0);
            ok(call(HttpMethod.POST,"/admin/table/close",staff,Map.of("tableId",TABLE)));
            String next=bind(a);assertNotEquals(session,next);
            accessRelease.countDown();assertEquals(3015,update.get(5,TimeUnit.SECONDS).path("code").asInt());
            assertNull(jdbc.queryForObject("SELECT people_count FROM dining_session WHERE merchant_id=? AND session_no=?",Integer.class,tenant,next));
            assertEquals(0,count("dining_session_people_request"));
            assertEquals(2,count("dining_session"));
        } finally {accessRelease.countDown();pool.shutdownNow();}
    }

}
