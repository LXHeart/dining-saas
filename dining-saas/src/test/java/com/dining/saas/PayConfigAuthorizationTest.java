package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.mapper.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.lang.reflect.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PayConfigAuthorizationTest.Gates.class)
class PayConfigAuthorizationTest {
    static final long M=9998100,ROOT=9998101,STAFF=9998102,ROLE=9998103;
    static final String PWD="Pay-local-2026!",KEY="0123456789abcdef0123456789abcdef",KEY2="abcdef0123456789abcdef0123456789",KEY3="fedcba9876543210fedcba9876543210";
    static final ZoneId Z=ZoneId.of("Asia/Shanghai");
    static volatile CountDownLatch entered,release;
    static final AtomicBoolean block=new AtomicBoolean(),failUpsert=new AtomicBoolean(),futureOnly=new AtomicBoolean();
    static final AtomicInteger calls=new AtomicInteger();
    static final AtomicBoolean shortCertificate=new AtomicBoolean(),signalFinalWrite=new AtomicBoolean();
    static volatile CountDownLatch finalWrite;
    static volatile LocalDateTime lastExpiry;
    static final AtomicReference<String> failCode=new AtomicReference<>();
    static final Map<String,KeyPair> pairs=new ConcurrentHashMap<>();
    @TestConfiguration static class Gates {
        @Bean @Primary TenantActionAccess observedAccess(ShopScopeResolver scopes){return new TenantActionAccess(scopes){
            @Override public void write(String permission){if(signalFinalWrite.compareAndSet(true,false))finalWrite.countDown();super.write(permission);}
        };}
        @Bean @Primary WxPayGateway controlledGateway(){return new StubWxPayGateway(){
            @Override public List<PlatformCertItem> fetchPlatformCerts(String mch,String serial,String pem,String key){
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),"gateway must execute outside DB transaction");calls.incrementAndGet();
                WxPayRequestSigner.loadPrivateKey(pem);
                String failure=failCode.getAndSet(null);if(failure!=null)throw new WxPayException(failure,"LEAK "+key+" "+pem+" "+PWD);
                var kp=pairs.computeIfAbsent(serial,k->keyPair());
                lastExpiry=LocalDateTime.now(Z).plusSeconds(shortCertificate.getAndSet(false)?3:2592000);
                var result=List.of(new PlatformCertItem(serial,publicPem(kp),LocalDateTime.now(Z).plusDays(futureOnly.getAndSet(false)?1:-1),lastExpiry));
                if(block.compareAndSet(true,false)){entered.countDown();try{assertTrue(release.await(15,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}}
                return result;
            }
        };}
        @Bean @Primary WxpayPlatformCertMapper checkedCertMapper(@Qualifier("wxpayPlatformCertMapper") WxpayPlatformCertMapper actual){
            return (WxpayPlatformCertMapper)Proxy.newProxyInstance(WxpayPlatformCertMapper.class.getClassLoader(),new Class[]{WxpayPlatformCertMapper.class},(p,m,a)->{
                try{Object result=m.invoke(actual,a);if(m.getName().equals("upsert")&&failUpsert.compareAndSet(true,false))throw new IllegalStateException("injected after real certificate upsert");return result;}
                catch(InvocationTargetException e){throw e.getCause();}
            });
        }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired javax.sql.DataSource datasource;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired MerchantPayConfigService config;
    @Autowired PaymentCallbackCredentials callback;
    @Autowired MerchantPayConfigMapper configs;
    @Autowired WxpayPlatformCertMapper certs;
    @Autowired WxpayNotifyService payNotify;
    @Autowired RefundNotifyService refundNotify;
    String privatePem;
    @BeforeEach void seed(){
        clear();calls.set(0);failCode.set(null);block.set(false);failUpsert.set(false);pairs.clear();privatePem=privatePem(keyPair());
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'PAY_SCOPE','Payment scope',1)",M);
        String hash=new BCryptPasswordEncoder().encode(PWD);
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'pay_owner',?,1,1,'ALL'),(?,?,'pay_staff',?,0,1,'SET')",ROOT,M,hash,STAFF,M,hash);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'pay_role','Payment config')",ROLE,M);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",ROLE+1,M,STAFF,ROLE);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='pay:config'",ROLE+2,M,ROLE);
    }
    @AfterEach void cleanup(){block.set(false);failUpsert.set(false);failCode.set(null);if(release!=null)release.countDown();clear();}
    void clear(){UserContext.clear();TenantContext.clear();for(String t:List.of("wxpay_notify_log","merchant_pay_config_request","merchant_pay_config","wxpay_platform_cert","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user"))jdbc.update("DELETE FROM "+t+" WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    static KeyPair keyPair(){try{var g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);return g.generateKeyPair();}catch(Exception e){throw new IllegalStateException(e);}}
    static String privatePem(KeyPair kp){return "-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(kp.getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";}
    static String publicPem(KeyPair kp){return "-----BEGIN PUBLIC KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(kp.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----";}
    void actor(long who){TenantContext.setTenantId(M);var u=new CurrentUser();u.setUserId(who);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(who==ROOT);u.setPermissions(Set.of("pay:config","account:manage"));u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,who));UserContext.set(u);}
    HttpHeaders headers(long who){actor(who);var h=new HttpHeaders();h.setBearerAuth(jwt.generate(who,TokenType.ADMIN,M,who==ROOT,Set.of("pay:config","account:manage"),false,0,UserContext.get().getTokenVersion()));h.setContentType(MediaType.APPLICATION_JSON);return h;}
    JsonNode send(HttpHeaders h,HttpMethod method,String path,Object body){try{return json.readTree(http.exchange(path,method,new HttpEntity<>(body,h),String.class).getBody());}catch(Exception e){throw new IllegalStateException(e);}}
    MerchantPayConfigService.SaveRequest save(String id,long v,String key,String serial){return new MerchantPayConfigService.SaveRequest("wxPayScope","1900008100",key,privatePem,serial,PWD,id,v);}
    JsonNode save(HttpHeaders h,MerchantPayConfigService.SaveRequest r){return send(h,HttpMethod.PUT,"/admin/pay/config",r);}
    JsonNode status(HttpHeaders h){return send(h,HttpMethod.GET,"/admin/pay/config",null);}
    void ok(JsonNode n){assertEquals(0,n.path("code").asInt(),n.toString());}
    void gate(){entered=new CountDownLatch(1);release=new CountDownLatch(1);block.set(true);}
    void prime(){ok(save(headers(ROOT),save("initial",0,KEY,"CERT0")));}
    String token(){return jdbc.queryForObject("SELECT notify_token FROM merchant_pay_config WHERE merchant_id=?",String.class,M);}
    long number(String column){return jdbc.queryForObject("SELECT "+column+" FROM merchant_pay_config WHERE merchant_id=?",Long.class,M);}
    String state(String id){return jdbc.queryForObject("SELECT state FROM merchant_pay_config_request WHERE merchant_id=? AND request_id=?",String.class,M,id);}
    void shutdown(ExecutorService pool)throws Exception{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}

    @Test void explicitTenantActionAllowsSetAndNoneButAccountManagementDoesNot(){
        jdbc.update("UPDATE admin_role_permission SET perm_id=(SELECT id FROM admin_permission WHERE perm_code='account:manage') WHERE merchant_id=?",M);
        var h=headers(STAFF);assertEquals(2003,status(h).path("code").asInt());assertEquals(2003,save(h,save("denied",0,KEY,"CERT0")).path("code").asInt());assertEquals(0,calls.get());
        jdbc.update("UPDATE admin_role_permission SET perm_id=(SELECT id FROM admin_permission WHERE perm_code='pay:config') WHERE merchant_id=?",M);
        ok(save(h,save("allowed",0,KEY,"CERT0")));jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",STAFF);
        ok(status(h));ok(send(h,HttpMethod.POST,"/admin/pay/config/verify",new MerchantPayConfigService.VerifyRequest("none-verify",1L)));
        assertEquals(2,number("active_version"));assertEquals(2003,send(h,HttpMethod.GET,"/admin/table/list",null).path("code").asInt());
    }
    @Test void futureOnlyCertificatesCannotActivateFirstConfiguration(){
        futureOnly.set(true);var r=save(headers(ROOT),save("future",0,KEY,"FUTURE"));ok(r);assertEquals("FAILED",r.at("/data/operation/state").asText());assertEquals(0,number("active_version"));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id=?",Integer.class,M));
    }
    @Test void certificateExpiryWhileWaitingForFinalActorLockCannotActivate()throws Exception {
        prime();var h=headers(STAFF);gate();shortCertificate.set(true);var pool=Executors.newSingleThreadExecutor();
        try{var a=pool.submit(()->save(h,save("expiry",1,KEY2,"SHORT")));assertTrue(entered.await(10,TimeUnit.SECONDS));
            try(var connection=datasource.getConnection()){
                connection.setAutoCommit(false);
                try(var lock=connection.prepareStatement("SELECT id FROM admin_user WHERE id=? FOR UPDATE")){lock.setLong(1,STAFF);lock.executeQuery().close();}
                finalWrite=new CountDownLatch(1);signalFinalWrite.set(true);release.countDown();assertTrue(finalWrite.await(3,TimeUnit.SECONDS));
                assertTrue(lastExpiry.isAfter(LocalDateTime.now(Z)),"certificate still valid before actual actor lock wait");
                while(LocalDateTime.now(Z).isBefore(lastExpiry.plusNanos(50000000)))Thread.sleep(20);
                assertFalse(a.isDone(),"final transaction is waiting on the real actor row");connection.commit();
            }
            var result=a.get(10,TimeUnit.SECONDS);ok(result);assertEquals("FAILED",result.at("/data/operation/state").asText());assertEquals(1,number("active_version"));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id=? AND serial_no='SHORT'",Integer.class,M));
        }finally{signalFinalWrite.set(false);shortCertificate.set(false);shutdown(pool);}
    }
    @Test void pendingOrdinaryAccountDoesNotAcquirePaymentAction(){
        jdbc.update("UPDATE merchant SET status=2 WHERE id=?",M);
        jdbc.update("UPDATE admin_role_permission SET perm_id=(SELECT id FROM admin_permission WHERE perm_code='account:manage') WHERE merchant_id=?",M);
        var response=send(new HttpHeaders(),HttpMethod.POST,"/admin/login",Map.of("merchantNo","PAY_SCOPE","username","pay_staff","password",PWD));ok(response);
        assertEquals(0,response.path("data").path("permissions").size());
        HttpHeaders h=new HttpHeaders();h.setBearerAuth(response.path("data").path("token").asText());
        assertEquals(2003,status(h).path("code").asInt());
    }
    @Test void repeatedRequestDoesNotRunGatewayAndDifferentPayloadOrStaleVersionFails()throws Exception{
        var h=headers(STAFF);var req=save("same",0,KEY,"CERT0");gate();var pool=Executors.newSingleThreadExecutor();
        try{var a=pool.submit(()->save(h,req));assertTrue(entered.await(10,TimeUnit.SECONDS));
            var replay=save(h,req);ok(replay);assertEquals("VERIFYING",replay.at("/data/operation/state").asText());assertEquals(1,calls.get());
            assertEquals(3014,save(h,save("same",0,KEY2,"CERT0")).path("code").asInt());
            assertEquals(3014,save(headers(ROOT),save("competitor",0,KEY,"CERTB")).path("code").asInt());
            release.countDown();ok(a.get(10,TimeUnit.SECONDS));ok(save(h,req));assertEquals(1,calls.get());assertEquals(1,number("active_version"));
        }finally{shutdown(pool);}
    }
    @Test void revocationCommitsWhileGatewayWaitsAndPreventsActivation()throws Exception{
        prime();String token=token();var h=headers(STAFF);gate();var pool=Executors.newSingleThreadExecutor();
        try{var a=pool.submit(()->save(h,save("revoked",1,KEY2,"CERTA")));assertTrue(entered.await(10,TimeUnit.SECONDS));
            // This actual DB write must finish while the HTTP request is still inside the gateway gate.
            jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=?",M);assertFalse(a.isDone());release.countDown();
            assertEquals(2003,a.get(10,TimeUnit.SECONDS).path("code").asInt());assertEquals("DENIED",state("revoked"));
            assertEquals(1,number("active_version"));assertEquals(token,token());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id=?",Integer.class,M));
            assertEquals(2003,send(h,HttpMethod.GET,"/admin/pay/config/requests/revoked?operation=SAVE",null).path("code").asInt());
        }finally{shutdown(pool);}
    }
    @Test void newAcceptedVersionWinsOverLateWorker()throws Exception{
        prime();var h=headers(STAFF);gate();var pool=Executors.newSingleThreadExecutor();
        try{var a=pool.submit(()->save(h,save("old",1,KEY2,"CERTA")));assertTrue(entered.await(10,TimeUnit.SECONDS));
            ok(save(headers(ROOT),save("new",2,KEY3,"CERTB")));release.countDown();var old=a.get(10,TimeUnit.SECONDS);ok(old);
            assertEquals("STALE",old.at("/data/operation/state").asText());assertEquals(3,number("active_version"));assertEquals("CERTB",status(headers(ROOT)).at("/data/certSerialNo").asText());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id=? AND serial_no='CERTA'",Integer.class,M));
        }finally{shutdown(pool);}
    }
    @Test void unknownQueriesDoNotRunAndExplicitResumeUsesOriginalCandidate(){
        prime();failCode.set("NETWORK_ERROR");var h=headers(STAFF);var req=save("unknown",1,KEY2,"CERT1");var unknown=save(h,req);ok(unknown);
        assertEquals("UNKNOWN",unknown.at("/data/operation/state").asText());assertEquals(1,number("active_version"));int prior=calls.get();
        ok(send(h,HttpMethod.GET,"/admin/pay/config/requests/unknown?operation=SAVE",null));assertEquals(prior,calls.get());
        assertEquals(404,send(headers(ROOT),HttpMethod.GET,"/admin/pay/config/requests/unknown?operation=SAVE",null).path("code").asInt());
        var resumed=send(h,HttpMethod.POST,"/admin/pay/config/requests/unknown/resume",new MerchantPayConfigService.ResumeRequest("SAVE",PWD));ok(resumed);
        assertEquals("SUCCEEDED",resumed.at("/data/operation/state").asText());assertEquals(2,resumed.at("/data/operation/attempt").asInt());
        ok(save(h,req));assertEquals(prior+1,calls.get());assertEquals(2,number("active_version"));
    }
    @Test void expiredLeaseCanBeReclaimedAndOldOwnerCannotOverwriteNewReceipt()throws Exception{
        prime();var h=headers(STAFF);gate();var pool=Executors.newSingleThreadExecutor();
        try{var a=pool.submit(()->save(h,save("lease",1,KEY2,"CERT1")));assertTrue(entered.await(10,TimeUnit.SECONDS));
            var live=send(h,HttpMethod.POST,"/admin/pay/config/requests/lease/resume",new MerchantPayConfigService.ResumeRequest("SAVE",PWD));ok(live);assertEquals(1,live.at("/data/operation/attempt").asInt());
            jdbc.update("UPDATE merchant_pay_config_request SET lease_until=? WHERE merchant_id=? AND request_id='lease'",LocalDateTime.now(Z).minusMinutes(1),M);
            assertTrue(send(h,HttpMethod.GET,"/admin/pay/config/requests/lease?operation=SAVE",null).at("/data/operation/canResume").asBoolean());
            var recovered=send(h,HttpMethod.POST,"/admin/pay/config/requests/lease/resume",new MerchantPayConfigService.ResumeRequest("SAVE",PWD));ok(recovered);assertEquals(2,recovered.at("/data/operation/attempt").asInt());
            release.countDown();ok(a.get(10,TimeUnit.SECONDS));assertEquals("SUCCEEDED",state("lease"));assertEquals(2,number("active_version"));assertEquals(3,calls.get());
        }finally{shutdown(pool);}
    }
    @Test void postUpsertFailureRollsBackEverythingAndCanRecover(){
        prime();actor(STAFF);failUpsert.set(true);
        assertThrows(IllegalStateException.class,()->config.saveConfig(save("txfail",1,KEY2,"CERT1")));
        assertEquals("UNKNOWN",state("txfail"));assertEquals(1,number("active_version"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant_pay_config_request WHERE merchant_id=? AND previous_api_v3_key_enc IS NOT NULL",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='config_succeeded' AND after_json LIKE '%txfail%'",Integer.class,M));
        var result=config.resume("txfail",new MerchantPayConfigService.ResumeRequest("SAVE",PWD));assertEquals("SUCCEEDED",result.operation().state());assertEquals(2,number("active_version"));
    }
    @Test void legacyFailureTextCannotLeakThroughGetOrStatus(){
        prime();jdbc.update("UPDATE merchant_pay_config SET status=2,validation_source='LEGACY_UNVERIFIED',fail_reason=? WHERE merchant_id=?",KEY+" BEGIN PRIVATE KEY "+PWD,M);
        for(String path:List.of("/admin/pay/config","/admin/pay/config/status")){var r=send(headers(ROOT),HttpMethod.GET,path,null);ok(r);assertFalse(r.toString().contains(KEY));assertFalse(r.toString().contains("BEGIN PRIVATE KEY"));assertFalse(r.toString().contains(PWD));}
    }
    @Test void failedCandidateKeepsActiveAndNoUntrustedTextLeaks(){
        prime();failCode.set("SECRET_UPSTREAM");var response=save(headers(STAFF),save("fail",1,KEY2,"CERT1"));ok(response);
        assertEquals("FAILED",response.at("/data/operation/state").asText());assertEquals("PROVIDER_ERROR",response.at("/data/operation/reasonCode").asText());assertEquals(1,number("active_version"));
        String audit=jdbc.queryForList("SELECT after_json FROM admin_operation_log WHERE merchant_id=?",String.class,M).toString();
        for(String secret:List.of(KEY2,"BEGIN PRIVATE KEY",PWD,"SECRET_UPSTREAM")){assertFalse(response.toString().contains(secret));assertFalse(audit.contains(secret));}
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant_pay_config_request WHERE merchant_id=? AND request_id='fail' AND (candidate_api_v3_key_enc IS NOT NULL OR candidate_private_key_enc IS NOT NULL)",Integer.class,M));
    }
    @Test void subjectReplacementIsClosedAndSuccessfulHistoricalKeysSurviveTwoRotations()throws Exception{
        prime();var h=headers(ROOT);var bad=new MerchantPayConfigService.SaveRequest("wxOther","1900008100",KEY2,privatePem,"CERT1",PWD,"other",1L);
        assertEquals(3013,save(h,bad).path("code").asInt());assertEquals(1,number("version"));String notifyToken=token();
        ok(save(h,save("rotate1",1,KEY2,"CERT1")));ok(save(h,save("rotate2",2,KEY3,"CERT2")));assertEquals(notifyToken,token());
        actor(ROOT);var cfg=configs.findByMerchant(M);String nonce="0123456789ab";String plain="{\"mchid\":\"1900008100\"}";
        assertEquals(plain,callback.decrypt(cfg,"test",nonce,WxPayV3Crypto.encryptAesGcm(KEY,"test",nonce,plain)));
        assertEquals(plain,callback.decrypt(cfg,"test",nonce,WxPayV3Crypto.encryptAesGcm(KEY2,"test",nonce,plain)));
        failCode.set("SIGN_ERROR");ok(save(h,save("failed-key",3,"notacceptedkey012345678901234567","BAD")));actor(ROOT);
        assertThrows(IllegalStateException.class,()->callback.decrypt(configs.findByMerchant(M),"test",nonce,WxPayV3Crypto.encryptAesGcm("notacceptedkey012345678901234567","test",nonce,plain)));
        // The real notification endpoints verify the retained original certificate and decrypt the oldest key.
        String raw=json.writeValueAsString(Map.of("id","late-rotation","event_type","UNSUPPORTED.TEST","resource",Map.of("associated_data","test","nonce",nonce,"ciphertext",WxPayV3Crypto.encryptAesGcm(KEY,"test",nonce,plain))));
        String ts=Long.toString(System.currentTimeMillis()/1000),signNonce="signature-nonce";Signature sig=Signature.getInstance("SHA256withRSA");sig.initSign(pairs.get("CERT0").getPrivate());sig.update((ts+"\n"+signNonce+"\n"+raw+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));String signature=Base64.getEncoder().encodeToString(sig.sign());
        assertEquals(200,payNotify.handle(notifyToken,new WxpayNotifyService.NotifyHeaders("CERT0",signature,ts,signNonce),raw).httpStatus());
        actor(ROOT);var oldCert=certs.findBySerial("CERT0");assertTrue(callback.validAt(oldCert,ts));oldCert.setExpireAt(LocalDateTime.now(Z).minusMinutes(1));assertFalse(callback.validAt(oldCert,ts));oldCert.setEffectiveAt(null);assertFalse(callback.validAt(oldCert,ts));
    }
}
