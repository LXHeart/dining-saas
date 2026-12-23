package com.dining.saas;
import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.mini.service.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.store.service.*;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Private H2 persistence and real transactions. Live actor/shop resolution and remote channel are mocked. */
class UnifiedPlatformStateTest {
    JdbcTemplate db;DataSourceTransactionManager manager;TransactionTemplate tx;ObjectMapper json=new ObjectMapper();
    SecretCipher cipher=new SecretCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");ServiceProviderSettings settings;
    PartnerWxPayClient client;PartnerOnboardingService onboarding;ShopDesignService design;CatalogAccess catalog;ShopScopeResolver scopes;TenantActionAccess actor;IdGenerator ids;
    @BeforeEach void prepare(){
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");db=new JdbcTemplate(ds);manager=new DataSourceTransactionManager(ds);tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        db.execute("CREATE TABLE merchant(id BIGINT PRIMARY KEY)");db.update("INSERT INTO merchant VALUES(1),(2)");
        db.execute("CREATE TABLE merchant_pay_onboarding(merchant_id BIGINT PRIMARY KEY,business_code VARCHAR(64) UNIQUE,version BIGINT,form_enc BLOB,applyment_state VARCHAR(64),applyment_id VARCHAR(64),sub_mchid VARCHAR(32),sign_url VARCHAR(2048),feedback_json CLOB,product_ready INT DEFAULT 0,active_route_id BIGINT,credential_enc BLOB,last_error VARCHAR(128),updated_at TIMESTAMP)");
        db.execute("CREATE TABLE merchant_pay_media(merchant_id BIGINT,media_id VARCHAR(256),sha256 VARCHAR(64),created_at TIMESTAMP,PRIMARY KEY(merchant_id,media_id))");
        db.execute("CREATE TABLE partner_pay_owner(sp_mchid VARCHAR(32),sub_mchid VARCHAR(32),merchant_id BIGINT,PRIMARY KEY(sp_mchid,sub_mchid))");
        db.execute("CREATE TABLE partner_pay_route(id BIGINT PRIMARY KEY,merchant_id BIGINT,sp_mchid VARCHAR(32),sub_mchid VARCHAR(32),appid VARCHAR(32),api_v3_key_enc BLOB,private_key_enc BLOB,cert_serial VARCHAR(128),wechat_serial VARCHAR(128),wechat_public_key CLOB,notify_token VARCHAR(64) UNIQUE,created_at TIMESTAMP)");
        db.execute("CREATE TABLE shop_design(merchant_id BIGINT,shop_id BIGINT,version BIGINT,draft_json TEXT,published_json TEXT,published_version BIGINT DEFAULT 0,published_at TIMESTAMP,updated_at TIMESTAMP,PRIMARY KEY(merchant_id,shop_id))");
        db.execute("CREATE TABLE shop_design_revision(merchant_id BIGINT,shop_id BIGINT,version BIGINT,design_json TEXT,actor_id BIGINT,published_at TIMESTAMP,PRIMARY KEY(merchant_id,shop_id,version))");
        db.execute("CREATE TABLE catalog_command_receipt(id BIGINT PRIMARY KEY,merchant_id BIGINT,actor_id BIGINT,shop_id BIGINT,operation VARCHAR(32),request_id VARCHAR(64),payload_hash VARCHAR(64),resource_id BIGINT,contract_version INT,result_json TEXT,created_at TIMESTAMP,UNIQUE(merchant_id,actor_id,operation,request_id))");
        db.execute("CREATE TABLE dish(id BIGINT,merchant_id BIGINT,shop_id BIGINT,name VARCHAR(100),image_url VARCHAR(100),price BIGINT,sold_out INT,type INT,status INT)");
        db.execute("CREATE TABLE sku(id BIGINT,merchant_id BIGINT,dish_id BIGINT,status INT,price_delta BIGINT)");
        settings=new ServiceProviderSettings();settings.setEnabled(true);settings.setMchId("1900000001");settings.setAppid("wx0123456789abcdef");settings.setApiV3Key("a".repeat(32));settings.setPrivateKey("private-fixture");settings.setCertificateSerial("s");settings.setWechatPublicKey("public-fixture");settings.setWechatSerial("w");
        actor=mock(TenantActionAccess.class);client=mock(PartnerWxPayClient.class);ids=mock(IdGenerator.class);AtomicLong sequence=new AtomicLong(100);when(ids.nextId()).thenAnswer(i->sequence.incrementAndGet());
        var app=new PlatformMiniapp(settings.getAppid(),"fixture-secret",cipher);onboarding=new PartnerOnboardingService(db,actor,settings,app,client,cipher,json,ids,manager);
        catalog=mock(CatalogAccess.class);scopes=mock(ShopScopeResolver.class);when(scopes.current()).thenReturn(new ShopScope(ShopScope.Mode.ALL,Set.of(),1));when(scopes.requireWrite("home:config")).thenReturn(new ShopScope(ShopScope.Mode.ALL,Set.of(),1));
        doAnswer(i->{Long shop=i.getArgument(1);if((TenantContext.getTenantId()==1&&shop!=11)||(TenantContext.getTenantId()==2&&shop!=22))throw CatalogAccess.denied();return null;}).when(catalog).shop(any(),any(),anyBoolean());
        var view=mock(ShopViewService.class);design=new ShopDesignService(db,scopes,catalog,new CatalogCommandStore(db,ids),view,json,java.time.Clock.systemUTC());user(1);
    }
    @AfterEach void clear(){TenantContext.clear();UserContext.clear();}
    PlatformPayMaterialService platformMaterials(){
        var access=mock(PlatformActionAccess.class);when(access.lock(anyString())).thenReturn(mock(PlatformActionAccess.Locked.class));
        var logs=mock(PlatformLogService.class);when(logs.json(any())).thenAnswer(i->json.writeValueAsString(i.getArgument(0)));
        return new PlatformPayMaterialService(db,access,settings,new PlatformMiniapp(settings.getAppid(),"fixture-secret",cipher),client,cipher,json,ids,logs,manager);
    }
    @Test void platformScreenshotsPreservePrivateFormAndShareOptimisticVersion(){
        onboarding.save(new PartnerOnboardingService.Draft(0,json.createObjectNode().put("merchantName","private-name").put("accountNumber","12345678")));
        var materials=platformMaterials();when(client.upload(any(),any())).thenReturn("media-A");
        var result=materials.upload(1,new PlatformPayMaterialService.Upload(1,"iVBORw0KGgo="),"127.0.0.1");
        assertEquals(2L,result.get("version"));assertFalse(result.containsKey("form"));assertFalse(json.valueToTree(result).toString().contains("12345678"));
        var form=(JsonNode)onboarding.read().get("form");assertEquals("private-name",form.path("merchantName").asText());assertEquals("media-A",form.path("miniProgramPics").get(0).asText());
        assertThrows(BizException.class,()->onboarding.save(new PartnerOnboardingService.Draft(1,json.createObjectNode().put("merchantName","stale"))));
        assertTrue(((JsonNode)materials.read(2).get("pictures")).isEmpty());
        assertThrows(BizException.class,()->materials.remove(2,new PlatformPayMaterialService.Remove(0,"media-A"),"127.0.0.1"));
        var removed=materials.remove(1,new PlatformPayMaterialService.Remove(2,"media-A"),"127.0.0.1");assertTrue(((JsonNode)removed.get("pictures")).isEmpty());
        assertEquals("12345678",((JsonNode)onboarding.read().get("form")).path("accountNumber").asText());
    }
    @Test void platformScreenshotLateUploadCannotOverwriteMerchantSave(){
        onboarding.save(new PartnerOnboardingService.Draft(0,json.createObjectNode().put("merchantName","original")));
        var materials=platformMaterials();when(client.upload(any(),any())).thenAnswer(i->{onboarding.save(new PartnerOnboardingService.Draft(1,json.createObjectNode().put("merchantName","newer")));return "late-image";});
        assertThrows(BizException.class,()->materials.upload(1,new PlatformPayMaterialService.Upload(1,"iVBORw0KGgo="),"127.0.0.1"));
        assertEquals("newer",((JsonNode)onboarding.read().get("form")).path("merchantName").asText());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM merchant_pay_media",Integer.class));
    }
    @Test void platformUploadCapAndSubmittedStateBlockBeforeExternalCall()throws Exception{
        var form=json.createObjectNode();form.putArray("miniProgramPics").add("1").add("2").add("3").add("4").add("5");
        onboarding.save(new PartnerOnboardingService.Draft(0,form));var materials=platformMaterials();
        assertThrows(BizException.class,()->materials.upload(1,new PlatformPayMaterialService.Upload(1,"iVBORw0KGgo="),"127.0.0.1"));
        db.update("UPDATE merchant_pay_onboarding SET applyment_state='APPLYMENT_STATE_AUDITING' WHERE merchant_id=1");
        assertThrows(BizException.class,()->materials.remove(1,new PlatformPayMaterialService.Remove(1,"1"),"127.0.0.1"));verifyNoInteractions(client);
    }
    @Test void screenshotPolicyIsBoundToCurrentPlatformAppAndMerchant(){
        assertEquals(true,onboarding.read().get("miniProgramPicsRequired"));
        settings.setMiniProgramLiveEvidence(Map.of(settings.getAppid()+":1","reviewed-live-store"));
        assertEquals(false,onboarding.read().get("miniProgramPicsRequired"));user(2);assertEquals(true,onboarding.read().get("miniProgramPicsRequired"));
        user(1);settings.setAppid("wx1111111111111111");assertEquals(true,onboarding.read().get("miniProgramPicsRequired"));
    }
    void user(long merchant){TenantContext.setTenantId(merchant);var u=new CurrentUser();u.setMerchantId(merchant);u.setUserId(merchant+10);u.setTokenType(TokenType.ADMIN);u.setPermissions(Set.of("home:config","pay:config"));UserContext.set(u);}
    @Test void encryptedDraftIsIsolatedAndVersionConflictsPreserveIt(){var form=json.createObjectNode().put("merchantName","private-business");var saved=onboarding.save(new PartnerOnboardingService.Draft(0,form));assertEquals(1L,saved.get("version"));byte[] stored=db.queryForObject("SELECT form_enc FROM merchant_pay_onboarding WHERE merchant_id=1",byte[].class);assertFalse(new String(stored,StandardCharsets.UTF_8).contains("private-business"));assertThrows(BizException.class,()->onboarding.save(new PartnerOnboardingService.Draft(0,form)));user(2);assertEquals(0L,onboarding.read().get("version"));assertEquals(0,onboarding.read().get("form") instanceof JsonNode j?j.size():-1);user(1);assertEquals("private-business",((JsonNode)onboarding.read().get("form")).path("merchantName").asText());}
    @Test void impersonatedMerchantCannotReadSensitiveApplication(){UserContext.get().setTokenType(TokenType.ADMIN_IMPERSONATE);assertThrows(BizException.class,()->onboarding.read());verifyNoInteractions(client);}
    @Test void missingMediaOrPlatformPreventsSubmission(){onboarding.save(new PartnerOnboardingService.Draft(0,json.createObjectNode()));assertThrows(BizException.class,()->onboarding.submit(new PartnerOnboardingService.Version(1)));assertEquals("DRAFT",onboarding.read().get("state"));verifyNoInteractions(client);}
    void submitted()throws Exception{
        var cfg=settings.credentials(cipher);db.update("INSERT INTO merchant_pay_onboarding(merchant_id,business_code,version,form_enc,applyment_state,credential_enc,updated_at) VALUES(1,'sp-original',1,?,'QUERY_REQUIRED',?,CURRENT_TIMESTAMP)",cipher.encryptString("{}"),cipher.encryptString(json.writeValueAsString(cfg)));
    }
    JsonNode finished(String state){return json.createObjectNode().put("applyment_id","123456").put("applyment_state",state).put("sub_mchid","1900000011").put("sign_url","https://pay.weixin.qq.com/apply/1");}
    @Test void queryReusesOriginalBusinessCodeAndFinishedDoesNotImplyReady()throws Exception{
        submitted();when(client.call(any(),eq("GET"),eq("/v3/applyment4sub/applyment/business_code/sp-original"),isNull())).thenReturn(finished("APPLYMENT_STATE_FINISHED"));var result=onboarding.refresh();assertEquals(false,result.get("productReady"));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM partner_pay_route",Integer.class));
        settings.setProductAuthorizations(Map.of("1900000011","verified-product-evidence"));result=onboarding.refresh();assertEquals(true,result.get("productReady"));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM partner_pay_route",Integer.class));onboarding.refresh();assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM partner_pay_route",Integer.class));
        when(client.call(any(),eq("GET"),anyString(),isNull())).thenReturn(finished("APPLYMENT_STATE_AUDITING"));assertEquals("APPLYMENT_STATE_FINISHED",onboarding.refresh().get("state"));
    }
    @Test void failedQueryCannotTurnUnknownSubmissionIntoFailureOrNewApplication()throws Exception{submitted();when(client.call(any(),anyString(),anyString(),isNull())).thenThrow(new WxPayGateway.WxPayException("NETWORK_ERROR","offline"));assertThrows(BizException.class,()->onboarding.refresh());assertEquals("sp-original",onboarding.read().get("businessCode"));assertEquals("QUERY_REQUIRED",onboarding.read().get("state"));assertThrows(BizException.class,()->onboarding.submit(new PartnerOnboardingService.Version(1)));verify(client,times(1)).call(any(),eq("GET"),anyString(),isNull());}
    @Test void revokedProductBlocksNewPaymentsButOriginalRefundRouteRemains()throws Exception{
        submitted();settings.setProductAuthorizations(Map.of("1900000011","evidence"));when(client.call(any(),anyString(),anyString(),isNull())).thenReturn(finished("APPLYMENT_STATE_FINISHED"));onboarding.refresh();var routes=new PartnerPayRoutes(db,settings);var c=routes.current(false);var payment=new PaymentOrder();payment.setMerchantId(1L);payment.setMchId(c.getMchId());payment.setAppid(c.getAppid());PaymentRouting.snapshot(payment,c);
        settings.setProductAuthorizations(Map.of());assertThrows(BizException.class,()->routes.current(false));assertEquals(c.getProviderRouteId(),routes.original(payment).getProviderRouteId());user(2);assertThrows(BizException.class,()->routes.original(payment));
    }
    @Test void designDraftPublishIdempotencyAndCrossTenantIsolation(){
        var body=UnifiedPlatformProtocolTest.design(json);var input=new ShopDesignService.Save(11L,0L,"save-one",body);var saved=tx.execute(s->design.save(input));assertEquals(1L,((Number)saved.get("version")).longValue());assertNull(design.published(11L).design());tx.execute(s->design.save(input));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM catalog_command_receipt",Integer.class));
        tx.execute(s->design.publish(new ShopDesignService.Publish(11L,1L,"publish-one")));assertEquals(body,design.published(11L).design());tx.execute(s->design.publish(new ShopDesignService.Publish(11L,1L,"publish-one")));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM shop_design_revision",Integer.class));
        var updated=body.deepCopy();((ObjectNode)updated.path("blocks").get(0)).put("title","新版草稿");tx.execute(s->design.save(new ShopDesignService.Save(11L,1L,"save-two",updated)));assertEquals(body,design.published(11L).design());assertThrows(BizException.class,()->tx.execute(s->design.publish(new ShopDesignService.Publish(11L,1L,"publish-stale"))));
        user(2);assertNull(design.published(22L).design());assertThrows(BizException.class,()->tx.execute(s->design.save(new ShopDesignService.Save(11L,0L,"cross",body))));assertThrows(BizException.class,()->design.request("publish-one","DECOR_PUBLISH"));
    }
    @Test void unavailableOrForeignProductPreventsPublicationWithoutReplacingCurrent(){
        var body=UnifiedPlatformProtocolTest.design(json);var block=(ObjectNode)body.path("blocks").get(0);block.put("type","PRODUCTS");((ArrayNode)block.path("dishIds")).add("88");
        db.update("INSERT INTO dish VALUES(88,2,22,'foreign','',1000,0,1,1)");db.update("INSERT INTO sku VALUES(99,2,88,1,0)");tx.execute(s->design.save(new ShopDesignService.Save(11L,0L,"invalid-dish",body)));
        var result=tx.execute(s->design.preview(new ShopDesignService.Preview(11L,body)));assertEquals(List.of("88"),result.invalidRefs());assertThrows(BizException.class,()->tx.execute(s->design.publish(new ShopDesignService.Publish(11L,1L,"publish-foreign"))));assertNull(design.published(11L).design());assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM shop_design_revision",Integer.class));
    }
    @Test void reusedRequestWithDifferentPayloadIsRejected(){var body=UnifiedPlatformProtocolTest.design(json);tx.execute(s->design.save(new ShopDesignService.Save(11L,0L,"same-request",body)));((ObjectNode)body.path("blocks").get(0)).put("text","changed");assertThrows(BizException.class,()->tx.execute(s->design.save(new ShopDesignService.Save(11L,0L,"same-request",body))));}

    @Test void officialEditingStateIsAcceptedAndDoesNotActivate()throws Exception{
        submitted();when(client.call(any(),anyString(),anyString(),isNull())).thenReturn(finished("APPLYMENT_STATE_EDITTING"));
        var result=onboarding.refresh();assertEquals("APPLYMENT_STATE_EDITTING",result.get("state"));assertEquals(false,result.get("productReady"));
        assertEquals(3L,onboarding.save(new PartnerOnboardingService.Draft(2,json.createObjectNode().put("merchantName","fixed"))).get("version"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM partner_pay_route",Integer.class));
    }
}
