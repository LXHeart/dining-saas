package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.stored.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real MySQL and HTTP. Only the external payment gateway and wall clock are controlled. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(EntitlementPaymentPreparationTest.TimeConfig.class)
class EntitlementPaymentPreparationTest {
    static final long M=998418100,B=998418200,MEMBER=M+1,OTHER=M+2,PLAN=M+3,SHOP=M+4,ORDER=M+5;
    static final long START=Instant.parse("2026-11-08T00:00:00Z").toEpochMilli(),END=START+86400000;
    static final AtomicLong NOW=new AtomicLong(START);
    static final AtomicLong COMMIT_TIME=new AtomicLong();
    static final AtomicLong INTENT_COMMIT_TIME=new AtomicLong();
    static final String APP="wx-preparation",MCH="1900000111",ORDER_NO="O-PREPARATION";
    static final String KEY_PEM=privateKey();
    @TestConfiguration static class TimeConfig {
        @Bean @Primary Clock preparationClock(){return new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}public Instant instant(){return Instant.ofEpochMilli(NOW.get());}};}
        @Bean @Primary com.dining.saas.module.pay.mapper.MerchantPayConfigMapper commitGate(
                @org.springframework.beans.factory.annotation.Qualifier("merchantPayConfigMapper") com.dining.saas.module.pay.mapper.MerchantPayConfigMapper real){
            return (com.dining.saas.module.pay.mapper.MerchantPayConfigMapper)java.lang.reflect.Proxy.newProxyInstance(real.getClass().getClassLoader(),new Class<?>[]{com.dining.saas.module.pay.mapper.MerchantPayConfigMapper.class},(p,m,a)->{
                Object value;try{value=m.invoke(real,a);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
                if(m.getName().equals("shareByMerchant")){
                    long tick=COMMIT_TIME.getAndSet(0);if(tick>0)TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                        public int getOrder(){return -100;}public void beforeCommit(boolean readOnly){NOW.set(tick);}
                    });
                }
                return value;
            });
        }
        @Bean @Primary PaymentOrderMapper intentCommitGate(@org.springframework.beans.factory.annotation.Qualifier("paymentOrderMapper") PaymentOrderMapper real){
            return (PaymentOrderMapper)java.lang.reflect.Proxy.newProxyInstance(real.getClass().getClassLoader(),new Class<?>[]{PaymentOrderMapper.class},(p,m,a)->{
                Object value;try{value=m.invoke(real,a);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
                if(m.getName().equals("insert")){long tick=INTENT_COMMIT_TIME.getAndSet(0);if(tick>0)TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                    public int getOrder(){return -100;}public void beforeCommit(boolean readOnly){NOW.set(tick);}
                });}return value;
            });
        }
    }
    @Autowired JdbcTemplate jdbc;@Autowired RechargePreparationService recharge;@Autowired PaymentService pay;
    @Autowired StoredValueService stored;@Autowired SecretCipher cipher;@Autowired PlatformTransactionManager manager;
    @Autowired PaymentOrderMapper payments;@Autowired PayConfirmTxService confirm;@Autowired TokenRevocationService revocations;
    @Autowired TestRestTemplate http;@Autowired JwtUtil jwt;
    @MockBean WxPayGateway gateway;
    @BeforeEach void seed(){
        clear();NOW.set(START);COMMIT_TIME.set(0);INTENT_COMMIT_TIME.set(0);reset(gateway);
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'PREP_A','Preparation A',1),(?,'PREP_B','Preparation B',1)",M,B);
        FixtureEntitlements.active(jdbc,M,START-1000,END,END);FixtureEntitlements.active(jdbc,B,START-1000,END,END);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,status) VALUES(?,?,'prep-member',1),(?,?,'prep-other',1),(?,?,'prep-tenant-b',1)",MEMBER,M,OTHER,M,B+1,B);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'prep-shop',1,1)",SHOP,M);
        jdbc.update("UPDATE shop SET created_at=? WHERE id=?",FixtureEntitlements.date(START-1000),SHOP);
        FixtureShopOpening.opened(jdbc,manager,M,SHOP,M+80);
        FixtureShopCalendar.set(jdbc,manager,M,SHOP,FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO stored_recharge_plan(id,merchant_id,name,recharge_amount,gift_amount,status) VALUES(?,?,'充30送5',3000,500,1)",PLAN,M);
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat',?,?,?,?,?,'preparation-notify',1)",M,M,APP,MCH,cipher.encryptString("0123456789abcdef0123456789abcdef"),cipher.encryptString(KEY_PEM),"PREP-SERIAL");
        jdbc.update("INSERT INTO `order`(id,merchant_id,shop_id,order_no,member_id,status,origin_amount,pay_amount,wxpay_amount,created_at) VALUES(?,?,?,?,?,0,3000,3000,3000,?)",ORDER,M,SHOP,ORDER_NO,MEMBER,FixtureEntitlements.date(START));
        jdbc.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,status) VALUES(?,?,?,1,3000,0)",M+6,M,ORDER);
        member(M,MEMBER);
        when(gateway.jsapiPrepay(anyString(),anyString(),anyString(),any())).thenAnswer(call->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),"network must be outside all transactions");
            var request=call.getArgument(3,WxPayGateway.JsapiOrder.class);
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE payment_no=?",Integer.class,request.outTradeNo()));
            assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM payment_admission_attempt WHERE merchant_id=?",Integer.class,M)>0);
            return "prep_"+request.outTradeNo();
        });
    }
    @AfterEach void clear(){
        UserContext.clear();TenantContext.clear();
        for(String t:List.of("shop_calendar_request","shop_calendar_rule","shop_calendar","stored_recharge_request","payment_admission_attempt","idempotent_record","idempotent_commit","stored_flow","stored_account","stored_recharge_order","payment_order","stored_recharge_plan","merchant_pay_config","order_payment","order","customer_identity","merchant_miniapp","member","shop_opening_evidence","shop"))
            jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id IN (?,?)",M,B);
        FixtureEntitlements.cleanup(jdbc,M);FixtureEntitlements.cleanup(jdbc,B);
        jdbc.update("DELETE FROM merchant WHERE id IN (?,?)",M,B);
    }
    void member(long tenant,long id){var u=new CurrentUser();u.setMerchantId(tenant);u.setUserId(id);u.setTokenType(TokenType.MEMBER);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(tenant);}
    RechargePreparationService.Request request(String key){return new RechargePreparationService.Request(2,key,PLAN);}
    RechargePreparationService.View submit(String key){return recharge.submit(request(key),key);}
    String key(){return UUID.randomUUID().toString();}
    int count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE merchant_id=?",Integer.class,M);}
    void denied(int code,Runnable action){assertEquals(code,assertThrows(BizException.class,action::run).getCode());}
    TransactionTemplate tx(){var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx;}
    static String privateKey(){try{var g=java.security.KeyPairGenerator.getInstance("RSA");g.initialize(2048);return "-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(g.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";}catch(Exception e){throw new IllegalStateException(e);}}

    @Test void expiredLeaseCannotReturnLatePaymentParametersEvenWithoutTakeover(){
        doAnswer(call->{NOW.addAndGet(60000);return "late";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        var result=submit(key());assertNull(result.paymentParameters());assertEquals("UNKNOWN",result.state());assertEquals(1,count("stored_recharge_order"));assertEquals(0,count("stored_account"));
    }
    @Test void ordinaryPaymentRechecksCurrentConfigurationAfterGateway(){
        doAnswer(call->{jdbc.update("UPDATE merchant_pay_config SET status=0 WHERE merchant_id=?",M);return "old-config";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        denied(3009,()->pay.prepay(ORDER_NO));assertEquals(1,count("payment_order"));assertEquals(0,jdbc.queryForObject("SELECT status FROM payment_order WHERE merchant_id=?",Integer.class,M));
        verify(gateway,times(1)).jsapiPrepay(anyString(),anyString(),anyString(),any());
        assertEquals(1,count("payment_admission_attempt"));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,ORDER));
    }

    @Test void originalIntentSurvivesUnknownCacheCleanupAndPlanChanges(){
        String key=key();doThrow(new WxPayGateway.WxPayException("NETWORK_ERROR","timeout")).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        var first=submit(key);assertEquals("UNKNOWN",first.state());assertTrue(first.canResume());assertNull(first.paymentParameters());assertEquals(0,count("stored_account"));
        var row=jdbc.queryForMap("SELECT * FROM stored_recharge_request WHERE merchant_id=?",M);
        var get=recharge.byRequest(key);assertEquals(first.rechargeNo(),get.rechargeNo());assertNull(get.paymentParameters());
        assertEquals(row,jdbc.queryForMap("SELECT * FROM stored_recharge_request WHERE merchant_id=?",M),"GET must not mutate journal");
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=?",M);jdbc.update("DELETE FROM idempotent_commit WHERE merchant_id=?",M);
        jdbc.update("UPDATE stored_recharge_plan SET status=0,recharge_amount=9900,gift_amount=0 WHERE id=?",PLAN);
        NOW.addAndGet(1000);doReturn("resumed").when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        var resumed=submit(key);assertEquals(first.rechargeNo(),resumed.rechargeNo());assertEquals(first.paymentNo(),resumed.paymentNo());assertEquals(first.expireAt(),resumed.expireAt());assertEquals(first.createdAt(),resumed.createdAt());
        assertEquals(3000,resumed.rechargeAmount());assertEquals(500,resumed.giftAmount());assertNotNull(resumed.paymentParameters());assertEquals("PAYMENT_PARAMETERS_PREPARED",resumed.reasonCode());assertFalse(resumed.canResume());
        assertEquals(1,count("stored_recharge_order"));assertEquals(1,count("payment_order"));assertEquals(2,count("payment_admission_attempt"));assertEquals(0,count("stored_account"));
        assertNull(recharge.byRequest(key).paymentParameters());assertNull(recharge.byOrder(first.rechargeNo()).paymentParameters());
        var requests=org.mockito.ArgumentCaptor.forClass(WxPayGateway.JsapiOrder.class);verify(gateway,times(2)).jsapiPrepay(anyString(),anyString(),anyString(),requests.capture());
        assertEquals(requests.getAllValues().get(0).outTradeNo(),requests.getAllValues().get(1).outTradeNo());assertEquals(3000,requests.getValue().amount());
    }
    @Test void sameKeyDifferentContentAndDifferentValidMemberCannotReuseIntent(){
        String key=key();var original=submit(key);
        denied(1000,()->recharge.submit(new RechargePreparationService.Request(2,key,PLAN+1),key));
        member(M,OTHER);String otherKey=key();assertNotNull(submit(otherKey).paymentParameters());
        denied(2003,()->submit(key));denied(404,()->recharge.byRequest(key));denied(404,()->recharge.byOrder(original.rechargeNo()));
        member(B,B+1);denied(404,()->recharge.byRequest(key));denied(404,()->recharge.byOrder(original.rechargeNo()));
        member(M,MEMBER);assertEquals(2,count("stored_recharge_order"));verify(gateway,times(2)).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void restrictionsDuringGatewayKeepOriginalIntentAndReturnNoSignature(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        doAnswer(c->{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            tx().execute(s->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);
                jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);return null;});return "accepted-outside-lock";
        }).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        String key=key();var v=submit(key);assertEquals("BLOCKED",v.state());assertNull(v.paymentParameters());assertFalse(v.canResume());assertEquals("PENDING",v.paymentStatus());
        assertEquals(1,count("stored_recharge_order"));assertEquals(1,count("payment_order"));assertEquals(0,count("stored_account"));assertEquals("BLOCKED",jdbc.queryForObject("SELECT preparation_state FROM stored_recharge_request WHERE merchant_id=?",String.class,M));
        var po=payments.findByPaymentNo(v.paymentNo());UserContext.clear();confirm.confirmPaidInTx(po,"wx-original");member(M,MEMBER);
        var paid=recharge.byRequest(key);assertEquals("PAID",paid.paymentStatus());assertEquals("PAYMENT_PAID",paid.reasonCode());assertEquals(3000,jdbc.queryForObject("SELECT balance FROM stored_account WHERE merchant_id=?",Long.class,M));
    }
    @Test void expiredOrMissingEntitlementDoesNotEraseHistoricalFinancialState(){
        String key=key();var v=submit(key);jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);
        assertEquals("BLOCKED",recharge.byRequest(key).state());assertFalse(recharge.byRequest(key).canResume());assertEquals(0,count("merchant_entitlement_guard"));
        UserContext.clear();confirm.confirmPaidInTx(payments.findByPaymentNo(v.paymentNo()),"wx-no-guard");member(M,MEMBER);
        assertEquals("PAID",recharge.byRequest(key).state());denied(3013,()->submit(key()));
    }
    @Test void leaseTakeoverCannotBeOverwrittenByOldWorker()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var calls=new AtomicInteger();var executor=Executors.newSingleThreadExecutor();
        doAnswer(c->{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());if(calls.incrementAndGet()==1){entered.countDown();assertTrue(release.await(8,TimeUnit.SECONDS));return "obsolete";}return "current";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        String key=key();try{
            var old=executor.submit(()->{member(M,MEMBER);try{return submit(key);}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));var during=submit(key);assertEquals("PREPARING",during.state());assertNull(during.paymentParameters());assertFalse(during.canResume());assertEquals(1,calls.get());
            NOW.addAndGet(60000);var snapshot=jdbc.queryForMap("SELECT * FROM stored_recharge_request WHERE merchant_id=?",M);
            assertEquals("UNKNOWN",recharge.byRequest(key).state());assertEquals(snapshot,jdbc.queryForMap("SELECT * FROM stored_recharge_request WHERE merchant_id=?",M));
            var newest=submit(key);assertEquals("prepay_id=current",newest.paymentParameters().pkg());release.countDown();
            var late=old.get(5,TimeUnit.SECONDS);assertNull(late.paymentParameters());assertEquals(newest.paymentNo(),late.paymentNo());
            assertEquals(2,count("payment_admission_attempt"));assertEquals(1,count("stored_recharge_order"));assertEquals(2,jdbc.queryForObject("SELECT attempt FROM stored_recharge_request WHERE merchant_id=?",Long.class,M));
        }finally{release.countDown();executor.shutdown();assertTrue(executor.awaitTermination(8,TimeUnit.SECONDS));}
    }
    @Test void twoConcurrentCallbacksDuringGatewayCreditOnlyOnce()throws Exception{
        doAnswer(c->{
            var po=payments.findByPaymentNo(c.getArgument(3,WxPayGateway.JsapiOrder.class).outTradeNo());var go=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
            try{var jobs=new ArrayList<Future<?>>();for(int i=0;i<2;i++)jobs.add(pool.submit(()->{TenantContext.setTenantId(M);try{assertTrue(go.await(5,TimeUnit.SECONDS));confirm.confirmPaidInTx(po,"wx-once");}catch(InterruptedException e){throw new IllegalStateException(e);}finally{TenantContext.clear();}}));go.countDown();for(var job:jobs)job.get(5,TimeUnit.SECONDS);}finally{pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}return "already-paid";
        }).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        var v=submit(key());assertEquals("PAID",v.state());assertNull(v.paymentParameters());assertEquals(3000,jdbc.queryForObject("SELECT balance FROM stored_account WHERE merchant_id=?",Long.class,M));assertEquals(500,jdbc.queryForObject("SELECT gift_balance FROM stored_account WHERE merchant_id=?",Long.class,M));assertEquals(2,count("stored_flow"));
    }
    @Test void financialConflictsAndRefundStatesAreReportedFromOriginalRows(){
        String key=key();var v=submit(key);jdbc.update("UPDATE stored_recharge_order SET status=1 WHERE merchant_id=?",M);
        for(int status:List.of(0,2,9)){jdbc.update("UPDATE payment_order SET status=? WHERE merchant_id=?",status,M);var r=recharge.byRequest(key);assertEquals("UNKNOWN",r.paymentStatus());assertNull(r.paymentParameters());assertFalse(r.canResume());}
        for(int status:List.of(1,3,4)){jdbc.update("UPDATE payment_order SET status=? WHERE merchant_id=?",status,M);var r=recharge.byRequest(key);assertEquals(List.of("PAID","REFUNDING","REFUNDED").get(status==1?0:status-2),r.paymentStatus());assertEquals("PAID",r.state());assertFalse(r.canResume());assertNotNull(r.reasonCode());}
        jdbc.update("UPDATE payment_order SET status=1,amount=4000 WHERE merchant_id=?",M);assertEquals("UNKNOWN",recharge.byRequest(key).paymentStatus());
        jdbc.update("DELETE FROM payment_order WHERE merchant_id=?",M);assertEquals("UNKNOWN",recharge.byRequest(key).paymentStatus());
        jdbc.update("DELETE FROM stored_recharge_order WHERE merchant_id=?",M);denied(3013,()->recharge.byRequest(key));
    }
    @Test void commitTimeLeaseExpiryRollsBackReadyAndKeepsOriginalRequest(){
        COMMIT_TIME.set(START+60000);String key=key();var v=submit(key);assertNull(v.paymentParameters());assertEquals("UNKNOWN",v.state());assertEquals("IN_FLIGHT",jdbc.queryForObject("SELECT preparation_state FROM stored_recharge_request WHERE merchant_id=?",String.class,M));assertEquals(1,count("payment_order"));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void commitTimeServiceExpiryCannotReturnRechargeOrOrderParameters(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        COMMIT_TIME.set(END);String key=key();var v=submit(key);assertEquals("BLOCKED",v.state());assertNull(v.paymentParameters());assertEquals(1,count("stored_recharge_request"));
        NOW.set(START);COMMIT_TIME.set(END);denied(3011,()->pay.prepay(ORDER_NO));assertEquals(2,count("payment_order"));
    }
    @Test void originalPaymentExpiryCannotBeExtendedByRecovery(){
        String key=key();var v=submit(key);NOW.set(v.expireAt());var expired=submit(key);assertFalse(expired.canResume());assertEquals("PAYMENT_EXPIRED",expired.reasonCode());assertEquals(v.expireAt(),expired.expireAt());assertNull(expired.paymentParameters());verify(gateway,times(1)).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    @Test void revokedMemberDuringGatewayGetsNoSignatureAndKeepsQueryableOriginal(){
        doAnswer(c->{revocations.revokeMember(MEMBER);return "old-token";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());String key=key();denied(2001,()->submit(key));assertEquals(1,count("stored_recharge_request"));
        UserContext.get().setTokenVersion(1);assertNull(recharge.byRequest(key).paymentParameters());
    }
    @Test void legacyOrderIsReadableButCannotBeConvertedIntoANewRequest(){
        String key=key();var v=submit(key);jdbc.update("DELETE FROM stored_recharge_request WHERE merchant_id=?",M);
        var old=recharge.byOrder(v.rechargeNo());assertNull(old.requestId());assertNull(old.paymentParameters());assertEquals("LEGACY_REQUEST_UNBOUND",old.reasonCode());assertFalse(old.canResume());
        denied(3013,()->stored.recharge(MEMBER,PLAN));verify(gateway,times(1)).jsapiPrepay(anyString(),anyString(),anyString(),any());
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void realHttpV2AndLegacyShapeAndReadOnlyQuery(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        String key=key();HttpHeaders h=headers(M,MEMBER);h.set("Idempotency-Key",key);
        var old=http.exchange("/mini/stored/recharge",HttpMethod.POST,new HttpEntity<>("{\"planId\":\""+PLAN+"\"}",h),JsonNode.class).getBody();assertEquals(3013,old.path("code").asInt());assertEquals(0,count("payment_order"));
        String body="{\"contractVersion\":2,\"requestId\":\""+key+"\",\"planId\":\""+PLAN+"\"}";
        var created=http.exchange("/mini/stored/recharge",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();assertEquals(0,created.path("code").asInt(),created.toString());assertTrue(created.path("data").path("paymentParameters").isObject());
        var read=http.exchange("/mini/stored/recharge/requests/"+key,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(0,read.path("code").asInt(),read.toString());assertTrue(read.path("data").path("paymentParameters").isNull());
        h.set("Idempotency-Key",key());assertEquals(1000,http.exchange("/mini/stored/recharge",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody().path("code").asInt());
        HttpHeaders other=headers(M,OTHER);var hidden=http.exchange("/mini/stored/recharge/requests/"+key,HttpMethod.GET,new HttpEntity<>(other),JsonNode.class).getBody();assertEquals(404,hidden.path("code").asInt());assertEquals(1,count("stored_recharge_order"));
    }
    HttpHeaders headers(long merchant,long member){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(member,TokenType.MEMBER,merchant,false,Set.of(),false,0,0));return h;}

    @Test void failedFirstCommitRollsBackAllFourRecordsBeforeAnyGateway(){
        var calendarBefore=jdbc.queryForList("SELECT * FROM shop_calendar WHERE merchant_id=?",M);
        var rulesBefore=jdbc.queryForList("SELECT * FROM shop_calendar_rule WHERE merchant_id=? ORDER BY id",M);
        INTENT_COMMIT_TIME.set(END);denied(3011,()->submit(key()));
        for(String table:List.of("stored_recharge_request","stored_recharge_order","payment_order","payment_admission_attempt"))assertEquals(0,count(table));
        assertEquals(calendarBefore,jdbc.queryForList("SELECT * FROM shop_calendar WHERE merchant_id=?",M));
        assertEquals(rulesBefore,jdbc.queryForList("SELECT * FROM shop_calendar_rule WHERE merchant_id=? ORDER BY id",M));
        assertEquals(0,count("shop_calendar_request"));
        verifyNoInteractions(gateway);
    }
    @Test void outerTransactionIsRejectedBeforeCreatingAnyPayment(){
        assertThrows(IllegalStateException.class,()->tx().execute(s->submit(key())));
        assertThrows(IllegalStateException.class,()->tx().execute(s->pay.prepay(ORDER_NO)));
        assertEquals(0,count("payment_order"));verifyNoInteractions(gateway);
    }
    @Test void noShopRechargeRequiresTenantCapabilityWithoutConflictingShopSource(){
        grant("SHOP_SET",false,START-1);denied(3013,()->submit(key()));assertEquals(0,count("payment_order"));
        jdbc.update("DELETE FROM merchant_entitlement_grant WHERE merchant_id=?",M);grant("TENANT",false,START-1);denied(3019,()->submit(key()));
        jdbc.update("DELETE FROM merchant_entitlement_grant WHERE merchant_id=?",M);grant("SHOP_SET",true,START-1);assertNotNull(submit(key()).paymentParameters());
    }
    @Test void futureOppositeGrantBecomingEffectiveBeforeCommitReturnsNoSignature(){
        grant("TENANT",false,START+500);COMMIT_TIME.set(START+500);String key=key();var result=submit(key);
        assertEquals("BLOCKED",result.state());assertEquals("SOURCE_CONFLICT",result.reasonCode());assertNull(result.paymentParameters());assertEquals(1,count("stored_recharge_order"));assertEquals(1,count("payment_admission_attempt"));
    }
    void grant(String scope,boolean enabled,long from){jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT','PREP-TEST','stored_card',?,?,?, ?,?,'ACTIVE',1,'fixture')",M+30,M,M,scope,scope.equals("TENANT")?"[]":"[\""+SHOP+"\"]","{\"enabled\":"+enabled+"}",FixtureEntitlements.date(from),FixtureEntitlements.date(END));}
    @ParameterizedTest @ValueSource(ints={1,3}) void customerAuthorityAndMemberBindingAreRecheckedAfterGateway(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        customer();assertNotNull(submit(key()).paymentParameters());
        doAnswer(c->{jdbc.update("UPDATE merchant_miniapp SET auth_status=0 WHERE merchant_id=?",M);return "unauthorized-app";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        String deniedKey=key();denied(2001,()->submit(deniedKey));assertEquals(2,count("stored_recharge_request"));
        jdbc.update("UPDATE merchant_miniapp SET auth_status=1 WHERE merchant_id=?",M);
        doAnswer(c->{jdbc.update("UPDATE customer_identity SET member_id=? WHERE merchant_id=?",OTHER,M);return "rebound";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        denied(2001,()->submit(key()));UserContext.get().setMemberId(OTHER);denied(404,()->recharge.byRequest(deniedKey));
    }
    void customer(){
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,X'01',1)",M,M,APP);
        jdbc.update("INSERT INTO customer_identity(id,merchant_id,appid,openid,status,token_version,member_id) VALUES(?,?,?,'prep-customer',1,0,?)",M+10,M,APP,MEMBER);
        var u=new CurrentUser();u.setUserId(M+10);u.setMerchantId(M);u.setMemberId(MEMBER);u.setAppid(APP);u.setTokenType(TokenType.CUSTOMER);u.setTokenVersion(0);UserContext.set(u);
    }
    @Test void currentActiveKeySignsAfterRotationAndCandidateVersionDoesNotChangeSubject()throws Exception{
        var generator=java.security.KeyPairGenerator.getInstance("RSA");generator.initialize(2048);var current=generator.generateKeyPair();
        String pem="-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(current.getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        doAnswer(c->{jdbc.update("UPDATE merchant_pay_config SET private_key_enc=?,active_version=2,version=3 WHERE merchant_id=?",cipher.encryptString(pem),M);return "new-active-key";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        var v=submit(key()).paymentParameters();assertNotNull(v);var signature=java.security.Signature.getInstance("SHA256withRSA");signature.initVerify(current.getPublic());
        signature.update((v.appId()+"\n"+v.timeStamp()+"\n"+v.nonceStr()+"\n"+v.pkg()+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));assertTrue(signature.verify(Base64.getDecoder().decode(v.paySign())));
        assertNotNull(pay.prepay(ORDER_NO).paySign());
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void ordinaryOrderServiceExpiryAfterGatewayPreservesOriginalPayment(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        doAnswer(c->{jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);return "late-order";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        denied(3011,()->pay.prepay(ORDER_NO));assertEquals(1,count("payment_order"));assertEquals(1,count("payment_admission_attempt"));assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,ORDER));
    }
    @Test void paymentExpiryAtFinalCommitRollsBackRechargeReady(){
        doAnswer(c->{jdbc.update("UPDATE payment_order SET expire_at=? WHERE merchant_id=?",FixtureEntitlements.date(START+1000),M);return "expires-at-commit";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        COMMIT_TIME.set(START+1000);String key=key();var v=submit(key);assertNull(v.paymentParameters());assertEquals("PAYMENT_EXPIRED",v.reasonCode());assertEquals("IN_FLIGHT",jdbc.queryForObject("SELECT preparation_state FROM stored_recharge_request WHERE merchant_id=?",String.class,M));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void httpHistoricalQueryRechecksMerchantSafetyAfterWaitingForGuard(int merchantStatus)throws Exception{
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        String key=key();var v=submit(key);UserContext.clear();confirm.confirmPaidInTx(payments.findByPaymentNo(v.paymentNo()),"wx-before-disable");member(M,MEMBER);
        var locked=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{
            var blocker=pool.submit(()->tx().execute(s->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);locked.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));
            assertTrue(locked.await(5,TimeUnit.SECONDS));
            var response=pool.submit(()->http.exchange("/mini/stored/recharge/requests/"+key,HttpMethod.GET,new HttpEntity<>(headers(M,MEMBER)),JsonNode.class).getBody());
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);boolean waiting=false;
            while(System.nanoTime()<deadline){
                int n=jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='merchant_entitlement_guard'",Integer.class);
                if(n>0){waiting=true;break;}Thread.sleep(20);
            }
            assertTrue(waiting,"real HTTP request must pass Auth and block on the guard");
            jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);release.countDown();blocker.get(5,TimeUnit.SECONDS);
            var denied=response.get(5,TimeUnit.SECONDS);assertEquals(2001,denied.path("code").asInt(),denied.toString());assertTrue(denied.path("data").isNull());
            assertEquals(1,count("stored_recharge_order"));assertEquals(3000,jdbc.queryForObject("SELECT balance FROM stored_account WHERE merchant_id=?",Long.class,M));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
    }

    @ParameterizedTest @ValueSource(strings={"GATEWAY","FINAL_COMMIT","FIRST_COMMIT"})
    void orderCalendarBoundaryRejectsSignatureAtEveryPaymentPhase(String phase){
        FixtureShopCalendar.set(jdbc,manager,M,SHOP,FixtureShopCalendar.slots("08:00","08:01",0));long boundary=START+60000;
        if(phase.equals("FIRST_COMMIT"))INTENT_COMMIT_TIME.set(boundary);
        else if(phase.equals("FINAL_COMMIT"))COMMIT_TIME.set(boundary);
        else doAnswer(c->{NOW.set(boundary);return "past-calendar-end";}).when(gateway).jsapiPrepay(anyString(),anyString(),anyString(),any());
        denied(3011,()->pay.prepay(ORDER_NO));assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,ORDER));
        if(phase.equals("FIRST_COMMIT")){assertEquals(0,count("payment_order"));assertEquals(0,count("payment_admission_attempt"));verify(gateway,never()).jsapiPrepay(anyString(),anyString(),anyString(),any());}
        else {assertEquals(1,count("payment_order"));assertEquals(1,count("payment_admission_attempt"));var original=jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M);assertEquals(0,((Number)original.get("status")).intValue());assertTrue(jdbc.queryForObject("SELECT expire_at FROM payment_order WHERE merchant_id=?",LocalDateTime.class,M).isAfter(FixtureEntitlements.date(boundary)));assertEquals(FixtureEntitlements.date(boundary),jdbc.queryForObject("SELECT admission_valid_to FROM payment_admission_attempt WHERE merchant_id=?",LocalDateTime.class,M));denied(3011,()->pay.prepay(ORDER_NO));assertEquals(original,jdbc.queryForMap("SELECT * FROM payment_order WHERE merchant_id=?",M));verify(gateway,times(1)).jsapiPrepay(anyString(),anyString(),anyString(),any());}
    }
    @Test void tenantRechargeDoesNotAcquireShopCalendarDeadline(){
        FixtureShopCalendar.set(jdbc,manager,M,SHOP,FixtureShopCalendar.slots("09:00","10:00",0));var result=submit(key());assertNotNull(result.paymentParameters());
        assertEquals(FixtureEntitlements.date(END),jdbc.queryForObject("SELECT admission_valid_to FROM payment_admission_attempt WHERE merchant_id=?",LocalDateTime.class,M));
    }
}
