package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.store.service.ShopDesignSchema;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Private ephemeral HTTP peer with real RSA request/response signatures; never sends to WeChat. */
class UnifiedPlatformProtocolTest {
    ObjectMapper json=new ObjectMapper();SecretCipher cipher=new SecretCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    KeyPair serviceKey,wechatKey;MerchantPayConfig config;ServiceProviderSettings settings;PartnerWxPayClient client;
    HttpServer server;AtomicReference<String> path=new AtomicReference<>(),request=new AtomicReference<>(),response=new AtomicReference<>(),auth=new AtomicReference<>();boolean invalidSignature;
    @BeforeEach void prepare()throws Exception{
        var generator=KeyPairGenerator.getInstance("RSA");generator.initialize(2048);serviceKey=generator.generateKeyPair();wechatKey=generator.generateKeyPair();
        settings=new ServiceProviderSettings();settings.setEnabled(true);settings.setMchId("1900000001");settings.setAppid("wx0123456789abcdef");settings.setApiV3Key("a".repeat(32));settings.setPrivateKey(pem(serviceKey.getPrivate(),"PRIVATE KEY"));settings.setCertificateSerial("SERVICE-SERIAL");settings.setWechatSerial("PUB_KEY_ID_FIXTURE");settings.setWechatPublicKey(pem(wechatKey.getPublic(),"PUBLIC KEY"));
        config=settings.credentials(cipher);config.setMchId("1900000011");config.setMerchantId(1L);config.setProviderRouteId(91L);config.setStatus(1);config.setNotifyToken("sp_"+"a".repeat(48));
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",exchange->{try{
            path.set(exchange.getRequestURI().toString());request.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String body=response.get()==null?"{}":response.get(),timestamp=Long.toString(Instant.now().getEpochSecond()),nonce="fixture";
            exchange.getResponseHeaders().set("Wechatpay-Serial",config.getWechatSerial());exchange.getResponseHeaders().set("Wechatpay-Timestamp",timestamp);exchange.getResponseHeaders().set("Wechatpay-Nonce",nonce);exchange.getResponseHeaders().set("Wechatpay-Signature",invalidSignature?"bad":sign(wechatKey.getPrivate(),timestamp+"\n"+nonce+"\n"+body+"\n"));
            byte[] bytes=body.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        }catch(Exception failure){throw new RuntimeException(failure);}});server.start();settings.setHost("http://127.0.0.1:"+server.getAddress().getPort());client=new PartnerWxPayClient(settings,cipher,json);
    }
    @AfterEach void close(){server.stop(0);}
    @Test void callbackHttpRoutesAcceptIssuedPartnerTokensAndRetainValidation()throws Exception{
        var payments=mock(WxpayNotifyService.class);var refunds=mock(RefundNotifyService.class);
        when(payments.handle(anyString(),any(),anyString())).thenReturn(WxpayNotifyService.Ack.ok());
        when(refunds.handle(anyString(),any(),anyString())).thenReturn(RefundNotifyService.Ack.ok());
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new com.dining.saas.module.pay.controller.PayNotifyController(payments,refunds)).build();
        for(String prefix:List.of("/pay/notify/","/pay/refund-notify/")){
            for(String token:List.of(config.getNotifyToken(),"a".repeat(32))){
                mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(prefix+token)
                    .header("Wechatpay-Serial","fixture").header("Wechatpay-Signature","fixture")
                    .header("Wechatpay-Timestamp","1").header("Wechatpay-Nonce","fixture").content("{}"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
            }
            for(String token:List.of("sp_"+"a".repeat(47),"sp_"+"z".repeat(48),"other_"+"a".repeat(48))){
                mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(prefix+token).content("{}"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
            }
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(prefix+config.getNotifyToken()).content("{}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        }
        verify(payments,times(2)).handle(anyString(),any(),anyString());verify(refunds,times(2)).handle(anyString(),any(),anyString());
    }
    @Test void prepayUsesPlatformIdentityAndCorrectBeneficiaryWithValidSignature()throws Exception{
        response.set("{\"prepay_id\":\"prepay-fixture\"}");assertEquals("prepay-fixture",client.prepay(config,new WxPayGateway.JsapiOrder(config.getAppid(),"餐费","P-A","https://example.invalid/pay",1200L,"open-platform",null)));
        JsonNode body=json.readTree(request.get());assertEquals("/v3/pay/partner/transactions/jsapi",path.get());assertEquals(config.getAppid(),body.path("sp_appid").asText());assertEquals(config.getSpMchId(),body.path("sp_mchid").asText());assertEquals(config.getMchId(),body.path("sub_mchid").asText());assertEquals("open-platform",body.path("payer").path("sp_openid").asText());assertFalse(body.has("sub_appid"));
        var values=new HashMap<String,String>();var matcher=java.util.regex.Pattern.compile("([a-z_]+)=\"([^\"]+)\"").matcher(auth.get());while(matcher.find())values.put(matcher.group(1),matcher.group(2));
        assertEquals(config.getSpMchId(),values.get("mchid"));Signature verify=Signature.getInstance("SHA256withRSA");verify.initVerify(serviceKey.getPublic());verify.update(("POST\n"+path.get()+"\n"+values.get("timestamp")+"\n"+values.get("nonce_str")+"\n"+request.get()+"\n").getBytes(StandardCharsets.UTF_8));assertTrue(verify.verify(Base64.getDecoder().decode(values.get("signature"))));
        config.setMchId("1900000022");client.prepay(config,new WxPayGateway.JsapiOrder(config.getAppid(),"餐费","P-B","https://example.invalid/pay",1300L,"open-platform",null));assertEquals("1900000022",json.readTree(request.get()).path("sub_mchid").asText());
    }
    @Test void invalidOrExpiredResponsesNeverBecomeSuccess(){response.set("{\"prepay_id\":\"forged\"}");invalidSignature=true;assertThrows(WxPayGateway.WxPayException.class,()->client.prepay(config,new WxPayGateway.JsapiOrder(config.getAppid(),"x","P","https://invalid",1L,"o",null)));assertThrows(WxPayGateway.WxPayException.class,()->PartnerWxPayClient.verify(config,config.getWechatSerial(),"1","n","s","{}"));}
    @Test void refundQueryUsesOriginalSubMerchantAndRejectsOtherSub()throws Exception{
        response.set("{\"sub_mchid\":\"1900000011\",\"out_refund_no\":\"R1\",\"out_trade_no\":\"P1\",\"transaction_id\":\"T1\",\"refund_id\":\"WR1\",\"status\":\"SUCCESS\",\"success_time\":\"2026-12-08T13:00:00+08:00\",\"amount\":{\"refund\":100,\"total\":100,\"currency\":\"CNY\"}}");
        var result=client.queryRefund(config,"R1");result.requireMatch("R1","P1","T1",config.getMchId(),100,100);assertTrue(result.confirmedSuccess());assertTrue(path.get().endsWith("?sub_mchid=1900000011"));response.set(response.get().replace("1900000011","1900000022"));assertThrows(WxPayGateway.WxPayException.class,()->client.queryRefund(config,"R1"));
    }
    @Test void routeSnapshotCannotCrossModeBeneficiaryOrRoute(){var p=new PaymentOrder();p.setMchId(config.getMchId());p.setAppid(config.getAppid());PaymentRouting.snapshot(p,config);PaymentRouting.requireMatch(p,config);p.setProviderRouteId(92L);assertThrows(BizException.class,()->PaymentRouting.requireMatch(p,config));p.setProviderRouteId(91L);p.setPaymentMode(null);assertThrows(BizException.class,()->PaymentRouting.requireMatch(p,config));}
    @Test void legacyDirectDispatchAndPartnerDispatchAreSeparate(){var gateway=mock(WxPayGateway.class);var order=new WxPayGateway.JsapiOrder(config.getAppid(),"x","P","https://invalid",1L,"o",null);PaymentRouting.prepay(gateway,config,"key",order);verify(gateway).partnerPrepay(config,order);var direct=new MerchantPayConfig();direct.setMchId("1900");PaymentRouting.prepay(gateway,direct,"key",order);verify(gateway).jsapiPrepay("1900",null,"key",order);}
    @Test void callbackChecksProviderAppAndSubMerchant()throws Exception{var credentials=new PaymentCallbackCredentials(cipher,mock(com.dining.saas.module.pay.mapper.MerchantPayConfigRequestMapper.class));var body=json.createObjectNode().put("sp_mchid",config.getSpMchId()).put("sub_mchid",config.getMchId()).put("sp_appid",config.getAppid());body.putObject("payer").put("sp_openid","OPEN");var canonical=credentials.canonical(config,body,true);assertEquals(config.getMchId(),canonical.path("mchid").asText());assertEquals("OPEN",canonical.path("payer").path("openid").asText());body.put("sub_mchid","1900000022");assertThrows(IllegalStateException.class,()->credentials.canonical(config,body,true));}
    @Test void formRejectsServerOwnedFieldsAndUnsafeSignUrl(){assertThrows(BizException.class,()->PartnerApplicationForm.validate(json.createObjectNode().put("sub_mchid","1900000011"),false));assertThrows(BizException.class,()->PartnerOnboardingService.signUrl("https://pay.weixin.qq.com.evil.invalid/"));assertThrows(BizException.class,()->PartnerOnboardingService.signUrl("javascript:alert(1)"));assertEquals("https://pay.weixin.qq.com/apply/1",PartnerOnboardingService.signUrl("https://pay.weixin.qq.com/apply/1"));}
    @Test void screenshotShapeAndConditionalRequirementRemainDistinct(){
        var form=json.createObjectNode();PartnerApplicationForm.validate(form,false);PartnerApplicationForm.requireMiniProgramPics(form,false);
        assertThrows(BizException.class,()->PartnerApplicationForm.requireMiniProgramPics(form,true));
        form.putArray("miniProgramPics").add("own-image");PartnerApplicationForm.requireMiniProgramPics(form,true);
        ((ArrayNode)form.path("miniProgramPics")).add("own-image");assertThrows(BizException.class,()->PartnerApplicationForm.validate(form,false));
        form.put("miniProgramPics","not-array");assertThrows(BizException.class,()->PartnerApplicationForm.validate(form,false));
        form.putArray("miniProgramPics").add("1").add("2").add("3").add("4").add("5").add("6");assertThrows(BizException.class,()->PartnerApplicationForm.validate(form,false));
    }
    @Test void publishedSceneWithoutScreenshotsOmitsOptionalWireField(){
        var f=json.createObjectNode();
        for(String key:List.of("contactName","legalPerson","idCardName"))f.put(key,"测试法人");
        for(String key:List.of("contactEmail","licenseCopy","licenseNumber","merchantName","idCardCopy","idCardNational","idBegin","idEnd","merchantShortname","servicePhone","accountBank","bankAddressCode","accountName"))f.put(key,"test");
        f.put("subjectType","SUBJECT_TYPE_INDIVIDUAL").put("bankAccountType","BANK_ACCOUNT_TYPE_PERSONAL").put("contactPhone","13800000000").put("idCardNumber","110101199001010000").put("accountNumber","12345678");f.putArray("qualifications").add("qualification");
        settings.setSettlementId("719");settings.setQualificationType("719");
        var body=PartnerApplicationForm.build(json,f,"sp-test",settings,config);
        assertEquals(config.getAppid(),body.path("business_info").path("sales_info").path("mini_program_info").path("mini_program_appid").asText());
        assertFalse(body.path("business_info").path("sales_info").path("mini_program_info").has("mini_program_pics"));
        f.putArray("miniProgramPics").add("store-page");body=PartnerApplicationForm.build(json,f,"sp-test",settings,config);
        assertEquals("store-page",body.path("business_info").path("sales_info").path("mini_program_info").path("mini_program_pics").get(0).asText());
    }
    static ObjectNode design(ObjectMapper json){var root=json.createObjectNode().put("schemaVersion",1).put("template","bistro");root.putObject("theme").put("primary","#D44927").put("background","#F5F6F8").put("surface","#FFFFFF").put("text","#24312F").put("radius",16).put("font","sans");var b=root.putArray("blocks").addObject().put("id","a").put("type","TEXT").put("x",0).put("y",0).put("w",12).put("h",3).put("title","本店").put("text","欢迎").put("image","");b.putArray("dishIds");return root;}
    @Test void designRejectsOverlapArbitraryStyleAndOutsideGrid(){var design=design(json);assertEquals(design,ShopDesignSchema.validate(design));var overlap=design.deepCopy();((ArrayNode)overlap.path("blocks")).add(((ObjectNode)overlap.path("blocks").get(0).deepCopy()).put("id","b"));assertThrows(BizException.class,()->ShopDesignSchema.validate(overlap));((ObjectNode)design.path("theme")).put("html","<script>");assertThrows(BizException.class,()->ShopDesignSchema.validate(design));var outside=design(json);((ObjectNode)outside.path("blocks").get(0)).put("x",11);assertThrows(BizException.class,()->ShopDesignSchema.validate(outside));}
    @Test void designRejectsInjectedUrlAndNumericLongIds(){var design=design(json);var b=(ObjectNode)design.path("blocks").get(0);b.put("image","javascript:alert(1)");assertThrows(BizException.class,()->ShopDesignSchema.validate(design));b.put("image","");b.put("type","PRODUCTS");((ArrayNode)b.path("dishIds")).add(9007199254740993L);assertThrows(BizException.class,()->ShopDesignSchema.validate(design));}
    static String pem(Key key,String kind){return "-----BEGIN "+kind+"-----\n"+Base64.getEncoder().encodeToString(key.getEncoded())+"\n-----END "+kind+"-----";}
    static String sign(PrivateKey key,String body)throws Exception{var sign=Signature.getInstance("SHA256withRSA");sign.initSign(key);sign.update(body.getBytes(StandardCharsets.UTF_8));return Base64.getEncoder().encodeToString(sign.sign());}
}
