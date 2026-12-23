package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.mini.service.PlatformMiniapp;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.PartnerWxPayClient;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.store.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual MySQL DML/locks/transactions. Authority and remote channel are controlled adapters; no HTTP acceptance. */
class UnifiedPlatformMysqlTest {
    JdbcTemplate db; DataSourceTransactionManager manager; TransactionTemplate tx;
    ObjectMapper json=new ObjectMapper(); SecretCipher cipher=new SecretCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    ServiceProviderSettings settings; PartnerWxPayClient client; PartnerOnboardingService onboarding; ShopDesignService design;
    AtomicLong sequence=new AtomicLong(System.currentTimeMillis()*10000L); long a,b,sa,sb; String sub;
    @BeforeEach void prepare(){
        String url=Objects.requireNonNull(System.getenv("DINING_TEST_DB_URL"));
        // Both isolated cycles are registered and identity-checked by verify-backend.py.
        boolean flow=url.startsWith("jdbc:mysql://127.0.0.1:3473/audit_flow_20261208?");
        assertTrue(flow || url.startsWith("jdbc:mysql://127.0.0.1:3472/audit_unified_20261208?"));
        var ds=new DriverManagerDataSource(url,System.getenv("DINING_TEST_DB_USERNAME"),System.getenv("DINING_TEST_DB_PASSWORD"));
        db=new JdbcTemplate(ds); assertEquals(flow?"audit_flow_20261208":"audit_unified_20261208",db.queryForObject("SELECT DATABASE()",String.class)); assertEquals(flow?3473:3472,db.queryForObject("SELECT @@port",Integer.class));
        manager=new DataSourceTransactionManager(ds); tx=new TransactionTemplate(manager); tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        a=sequence.incrementAndGet();b=sequence.incrementAndGet();sa=sequence.incrementAndGet();sb=sequence.incrementAndGet();sub=Long.toString(sequence.incrementAndGet());
        db.update("INSERT INTO merchant(id,merchant_no,name) VALUES(?,?,?),(?,?,?)",a,"unified-"+a,"QA A",b,"unified-"+b,"QA B");
        db.update("INSERT INTO shop(id,merchant_id,name) VALUES(?,?,?),(?,?,?)",sa,a,"QA A shop",sb,b,"QA B shop");
        settings=new ServiceProviderSettings();settings.setEnabled(true);settings.setMchId("1900000001");settings.setAppid("wx0123456789abcdef");settings.setApiV3Key("a".repeat(32));settings.setPrivateKey("private-fixture");settings.setCertificateSerial("s");settings.setWechatPublicKey("public-fixture");settings.setWechatSerial("w");settings.setProductAuthorizations(Map.of(sub,"test-only-evidence"));
        var actor=mock(TenantActionAccess.class);client=mock(PartnerWxPayClient.class);var ids=mock(IdGenerator.class);when(ids.nextId()).thenAnswer(i->sequence.incrementAndGet());
        onboarding=new PartnerOnboardingService(db,actor,settings,new PlatformMiniapp(settings.getAppid(),"fixture",cipher),client,cipher,json,ids,manager);
        var scopes=mock(ShopScopeResolver.class);when(scopes.current()).thenAnswer(i->new ShopScope(ShopScope.Mode.SET,Set.of(TenantContext.getTenantId()==a?sa:sb),1));when(scopes.requireWrite("home:config")).thenAnswer(i->scopes.current());
        var access=mock(CatalogAccess.class);
        doAnswer(i->{ShopScope scope=i.getArgument(0);Long shop=i.getArgument(1);boolean lock=i.getArgument(2);scope.require(shop);
            if(db.queryForList("SELECT id FROM shop WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),TenantContext.getTenantId(),shop).size()!=1)throw CatalogAccess.denied();return null;
        }).when(access).shop(any(),any(),anyBoolean());
        design=new ShopDesignService(db,scopes,access,new CatalogCommandStore(db,ids),mock(ShopViewService.class),json,java.time.Clock.systemUTC());user(a);
    }
    @AfterEach void clear(){TenantContext.clear();UserContext.clear();}
    @Test void issuedPartnerCallbackTokenFitsSharedJournal(){
        String token="sp_"+"a".repeat(48);long id=sequence.incrementAndGet();
        db.update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_token,notify_type,raw_body) VALUES(?,?,?,1,'{}')",id,a,token);
        assertEquals(token,db.queryForObject("SELECT notify_token FROM wxpay_notify_log WHERE id=? AND merchant_id=?",String.class,id,a));
    }
    void user(long merchant){TenantContext.setTenantId(merchant);var u=new CurrentUser();u.setMerchantId(merchant);u.setUserId(merchant);u.setTokenType(TokenType.ADMIN);u.setPermissions(Set.of("home:config","pay:config"));UserContext.set(u);}
    void submitted(long merchant)throws Exception{
        db.update("INSERT INTO merchant_pay_onboarding(merchant_id,business_code,version,form_enc,applyment_state,credential_enc,updated_at) VALUES(?,?,1,?,'QUERY_REQUIRED',?,CURRENT_TIMESTAMP)",merchant,"unified-"+merchant,cipher.encryptString("{}"),cipher.encryptString(json.writeValueAsString(settings.credentials(cipher))));
    }
    JsonNode response(String state){return json.createObjectNode().put("applyment_id","123456").put("applyment_state",state).put("sub_mchid",sub);}
    @Test void encryptedBlobAndTenantDrafts(){
        onboarding.save(new PartnerOnboardingService.Draft(0,json.createObjectNode().put("merchantName","private-business")));
        byte[] bytes=db.queryForObject("SELECT form_enc FROM merchant_pay_onboarding WHERE merchant_id=?",byte[].class,a);
        assertFalse(new String(bytes,StandardCharsets.UTF_8).contains("private-business"));
        assertThrows(BizException.class,()->onboarding.save(new PartnerOnboardingService.Draft(0,json.createObjectNode())));
        user(b);assertEquals(0L,onboarding.read().get("version"));user(a);assertEquals("private-business",((JsonNode)onboarding.read().get("form")).path("merchantName").asText());
    }
    @Test void actualRouteShareLockAndRevocationPreserveOriginal()throws Exception{
        submitted(a);when(client.call(any(),anyString(),anyString(),isNull())).thenReturn(response("APPLYMENT_STATE_FINISHED"));assertEquals(true,onboarding.refresh().get("productReady"));
        var routes=new PartnerPayRoutes(db,settings);var config=tx.execute(s->routes.current(true));assertEquals(sub,config.getMchId());assertEquals("a".repeat(32),cipher.decryptToString(config.getApiV3KeyEnc()));
        var payment=new PaymentOrder();payment.setMerchantId(a);payment.setMchId(sub);payment.setAppid(config.getAppid());PaymentRouting.snapshot(payment,config);
        settings.setProductAuthorizations(Map.of());assertThrows(BizException.class,()->routes.current(false));assertEquals(config.getProviderRouteId(),routes.original(payment).getProviderRouteId());
        user(b);assertThrows(BizException.class,()->routes.original(payment));
    }
    @Test void concurrentSubmerchantClaimHasOnlyOneOwner()throws Exception{
        submitted(a);submitted(b);var gate=new CyclicBarrier(2);when(client.call(any(),anyString(),anyString(),isNull())).thenAnswer(i->{gate.await(5,TimeUnit.SECONDS);return response("APPLYMENT_STATE_FINISHED");});
        var pool=Executors.newFixedThreadPool(2);
        try{
            List<Future<Boolean>> outcomes=new ArrayList<>();for(long merchant:new long[]{a,b})outcomes.add(pool.submit(()->{user(merchant);try{onboarding.refresh();return true;}catch(BizException e){return false;}finally{clear();}}));
            int wins=0;for(var f:outcomes)if(f.get(10,TimeUnit.SECONDS))wins++;assertEquals(1,wins);
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM partner_pay_owner WHERE sp_mchid=? AND sub_mchid=?",Integer.class,settings.getMchId(),sub));
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM partner_pay_route WHERE sp_mchid=? AND sub_mchid=?",Integer.class,settings.getMchId(),sub));
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM merchant_pay_onboarding WHERE merchant_id IN (?,?) AND product_ready=1",Integer.class,a,b));
        }finally{pool.shutdownNow();}
    }
    @Test void lateQueryCannotOverwriteNewerIntermediateState()throws Exception{
        submitted(a);var started=new CountDownLatch(1);var release=new CountDownLatch(1);var calls=new AtomicLong();
        when(client.call(any(),anyString(),anyString(),isNull())).thenAnswer(i->{if(calls.incrementAndGet()==1){started.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));return response("APPLYMENT_STATE_AUDITING");}return response("APPLYMENT_STATE_TO_BE_SIGNED");});
        var pool=Executors.newSingleThreadExecutor();try{
            var old=pool.submit(()->{user(a);try{return onboarding.refresh();}finally{clear();}});assertTrue(started.await(5,TimeUnit.SECONDS));
            assertEquals("APPLYMENT_STATE_TO_BE_SIGNED",onboarding.refresh().get("state"));release.countDown();assertEquals("APPLYMENT_STATE_TO_BE_SIGNED",old.get(10,TimeUnit.SECONDS).get("state"));
            assertEquals(2L,onboarding.read().get("version"));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void publicationReceiptRollbackAndProductVisibility(){
        long dish=sequence.incrementAndGet();db.update("INSERT INTO dish(id,merchant_id,shop_id,name,price) VALUES(?,?,?,?,?)",dish,a,sa,"QA product",1800);db.update("INSERT INTO sku(id,merchant_id,dish_id) VALUES(?,?,?)",sequence.incrementAndGet(),a,dish);
        var body=UnifiedPlatformProtocolTest.design(json);var block=(ObjectNode)body.path("blocks").get(0);block.put("type","PRODUCTS");((ArrayNode)block.path("dishIds")).add(Long.toString(dish));
        var save=new ShopDesignService.Save(sa,0L,"save-one",body);tx.execute(s->design.save(save));assertNull(design.published(sa).design());tx.execute(s->design.save(save));
        tx.execute(s->design.publish(new ShopDesignService.Publish(sa,1L,"publish-one")));assertEquals(1,design.published(sa).products().size());assertEquals(body,design.published(sa).design());
        tx.execute(s->design.publish(new ShopDesignService.Publish(sa,1L,"publish-one")));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM shop_design_revision WHERE merchant_id=?",Integer.class,a));
        db.update("UPDATE dish SET status=0 WHERE id=?",dish);assertEquals(List.of(Long.toString(dish)),design.published(sa).invalidRefs());
        assertThrows(BizException.class,()->tx.execute(s->design.publish(new ShopDesignService.Publish(sa,1L,"reject-down"))));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM catalog_command_receipt WHERE merchant_id=? AND request_id='reject-down'",Integer.class,a));
        user(b);assertThrows(BizException.class,()->design.read(sa));assertThrows(BizException.class,()->design.request("publish-one","DECOR_PUBLISH"));
    }
    @Test void concurrentSaveVersionAndReceiptCommitOnce()throws Exception{
        var body=UnifiedPlatformProtocolTest.design(json);var gate=new CyclicBarrier(2);var pool=Executors.newFixedThreadPool(2);
        try{
            List<Future<Boolean>> results=new ArrayList<>();for(String request:List.of("save-a","save-b"))results.add(pool.submit(()->{user(a);try{gate.await(5,TimeUnit.SECONDS);tx.execute(s->design.save(new ShopDesignService.Save(sa,0L,request,body)));return true;}catch(BizException e){return false;}finally{clear();}}));
            int wins=0;for(var f:results)if(f.get(10,TimeUnit.SECONDS))wins++;assertEquals(1,wins);
            assertEquals(1L,db.queryForObject("SELECT version FROM shop_design WHERE merchant_id=? AND shop_id=?",Long.class,a,sa));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM catalog_command_receipt WHERE merchant_id=?",Integer.class,a));
        }finally{pool.shutdownNow();}
    }
}
