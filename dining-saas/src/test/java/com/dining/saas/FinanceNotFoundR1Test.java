package com.dining.saas;

import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.mapper.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.stored.entity.*;
import com.dining.saas.module.stored.mapper.*;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Production RSA/HTTP gateway and real executor branches; persistence/transaction manager are test doubles. */
class FinanceNotFoundR1Test {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    HttpServer server; HttpWxPayGateway gateway; KeyPair platform; String key;
    final AtomicInteger status=new AtomicInteger(404), applyCalls=new AtomicInteger();
    final AtomicReference<String> mode=new AtomicReference<>("signed"),code=new AtomicReference<>("RESOURCE_NOT_EXISTS");
    final List<String> applyBodies=new ArrayList<>();
    @BeforeEach void setup() throws Exception {
        var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);platform=gen.generateKeyPair();
        key="-----BEGIN PRIVATE KEY-----\n"+Base64.getEncoder().encodeToString(gen.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        var cert=new WxpayPlatformCert();cert.setMerchantId(2L);cert.setStatus(1);
        cert.setEffectiveAt(LocalDateTime.now().minusDays(1));cert.setExpireAt(LocalDateTime.now().plusDays(1));
        cert.setCertPem("-----BEGIN PUBLIC KEY-----\n"+Base64.getEncoder().encodeToString(platform.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----");
        var certs=mock(WxpayPlatformCertMapper.class);when(certs.findBySerial("PLATFORM")).thenReturn(cert);
        gateway=new HttpWxPayGateway(json);ReflectionTestUtils.setField(gateway,"certMapper",certs);
        ReflectionTestUtils.setField(gateway,"callbackCredentials",new PaymentCallbackCredentials(null,null));
        ReflectionTestUtils.setField(gateway,"timeoutSeconds",1);
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v3/refund/domestic/refunds",exchange->{
            try {
                boolean apply="POST".equals(exchange.getRequestMethod());
                if(apply){applyCalls.incrementAndGet();applyBodies.add(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));}
                if("timeout".equals(mode.get())) {Thread.sleep(1250);exchange.close();return;}
                String body=apply?"{\"code\":\"SYSTEM_ERROR\"}":"{\"code\":\""+code.get()+"\"}";
                if(!"missing".equals(mode.get())) {
                    String ts=Long.toString(Instant.now().getEpochSecond()),nonce="nonce";
                    Signature sig=Signature.getInstance("SHA256withRSA");sig.initSign(platform.getPrivate());
                    sig.update((ts+"\n"+nonce+"\n"+body+"\n").getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseHeaders().add("Wechatpay-Serial","PLATFORM");exchange.getResponseHeaders().add("Wechatpay-Timestamp",ts);
                    exchange.getResponseHeaders().add("Wechatpay-Nonce",nonce);exchange.getResponseHeaders().add("Wechatpay-Signature",
                            "bad".equals(mode.get())?"invalid":Base64.getEncoder().encodeToString(sig.sign()));
                }
                var bytes=body.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(apply?500:status.get(),bytes.length);
                exchange.getResponseBody().write(bytes);exchange.close();
            }catch(Exception e){exchange.close();}
        });server.start();ReflectionTestUtils.setField(gateway,"host","http://127.0.0.1:"+server.getAddress().getPort());
        TenantContext.setTenantId(2L);
    }
    @AfterEach void cleanup(){TenantContext.clear();server.stop(0);}
    record Variant(int status,String code,String mode,boolean resend){}
    List<Variant> variants(){return List.of(new Variant(404,"RESOURCE_NOT_EXISTS","signed",true),
            new Variant(500,"RESOURCE_NOT_EXISTS","signed",false),new Variant(403,"RESOURCE_NOT_EXISTS","signed",false),
            new Variant(404,"OTHER","signed",false),new Variant(404,"RESOURCE_NOT_EXISTS","missing",false),
            new Variant(404,"RESOURCE_NOT_EXISTS","bad",false));}
    void select(Variant v){status.set(v.status());code.set(v.code());mode.set(v.mode());}
    @Test void signedHttpStatusExactCodeAndOriginalRequestAllRequired() {
        assertFalse(new WxPayGateway.WxPayException("RESOURCE_NOT_EXISTS","unknown").confirmedNotFound("M","R1"));
        for(var v:variants()) {
            select(v);var failure=assertThrows(WxPayGateway.WxPayException.class,()->gateway.queryRefund("M","S",key,"R1"));
            assertEquals(v.status(),failure.getHttpStatus());assertEquals(v.resend(),failure.confirmedNotFound("M","R1"),v.toString());
            assertFalse(failure.confirmedNotFound("OTHER","R1"));assertFalse(failure.confirmedNotFound("M","OTHER"));
            assertEquals("signed".equals(v.mode()),failure.isResponseVerified());
        }
        mode.set("timeout");var failure=assertThrows(WxPayGateway.WxPayException.class,()->gateway.queryRefund("M","S",key,"R1"));
        assertEquals("NETWORK_ERROR",failure.getCode());assertNull(failure.getHttpStatus());assertFalse(failure.confirmedNotFound("M","R1"));
    }
    Map<Class<?>,Object> dependencies;
    <T> T service(Class<T> type) throws Exception {
        dependencies=new HashMap<>();var tm=mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenAnswer(i->new SimpleTransactionStatus());
        dependencies.put(TransactionTemplate.class,new TransactionTemplate(tm));
        dependencies.put(ObjectMapper.class,json);dependencies.put(WxPayGateway.class,gateway);
        var ctor=type.getConstructors()[0];Object[] args=Arrays.stream(ctor.getParameterTypes())
                .map(t->dependencies.computeIfAbsent(t,FinanceNotFoundR1Test::mockClass)).toArray();
        return type.cast(ctor.newInstance(args));
    }
    static Object mockClass(Class<?> t){return mock(t);}
    <T>T dep(Class<T> t){return t.cast(dependencies.get(t));}
    void paymentConfig() {
        var cfg=new MerchantPayConfig();cfg.setMchId("M");cfg.setCertSerialNo("S");cfg.setNotifyToken("TOKEN");
        cfg.setPrivateKeyEnc(new byte[]{1});when(dep(MerchantPayConfigService.class).forOriginalPayment(any(PaymentOrder.class))).thenReturn(cfg);
        when(dep(SecretCipher.class).decryptToString(any())).thenReturn(key);
    }
    PaymentOrder payment(String no,String order) {
        var po=new PaymentOrder();po.setPaymentNo(no);po.setOrderNo(order);po.setMerchantId(2L);po.setMchId("M");
        po.setAmount(1000L);po.setWxTransactionId("T1");return po;
    }
    @Test void orderRetriesOnlyVerified404AndManualRefreshNeverApplies() throws Exception {
        var service=service(RefundService.class);paymentConfig();
        var refund=new RefundOrder();refund.setRefundNo("R1");refund.setPaymentNo("P1");refund.setOrderNo("O1");
        refund.setMerchantId(2L);refund.setStatus(0);refund.setExecutionPhase("CONFIRMED");refund.setWxpayAmount(100L);
        var mapper=dep(RefundOrderMapper.class);when(mapper.findByRefundNo("R1")).thenReturn(refund);when(mapper.lockByRefundNo("R1")).thenReturn(refund);
        when(dep(PaymentOrderMapper.class).findByPaymentNo("P1")).thenReturn(payment("P1","O1"));
        // Manual refresh rechecks the actor/object after QUERY; this transport fixture supplies a lawful binding.
        // Actual RC/live scope semantics are covered by FinanceRefreshR2Test and independent HTTP/SQL QA.
        var actor=new com.dining.saas.security.CurrentUser();actor.setUserId(9L);actor.setMerchantId(2L);
        actor.setTokenType(com.dining.saas.security.TokenType.ADMIN);actor.setPermissions(Set.of("order:refund"));
        refund.setActorId(9L);refund.setActorType("admin");
        var scope=new com.dining.saas.security.ShopScope(com.dining.saas.security.ShopScope.Mode.ALL,Set.of(),1);
        when(dep(com.dining.saas.security.ShopScopeResolver.class).requireWrite("order:refund")).thenReturn(scope);
        var order=new com.dining.saas.module.order.entity.Order();order.setMerchantId(2L);order.setOrderNo("O1");order.setShopId(7L);
        when(dep(com.dining.saas.module.order.mapper.OrderMapper.class).selectOne(any())).thenReturn(order);
        when(dep(com.dining.saas.module.order.service.SessionOrderLock.class).lock("O1")).thenReturn(order);
        when(dep(com.dining.saas.module.merchant.mapper.ShopMapper.class).selectById(7L)).thenReturn(new com.dining.saas.module.merchant.entity.Shop());
        com.dining.saas.security.UserContext.set(actor);
        try {
        for(var v:variants()) {
            select(v);int before=applyCalls.get();ReflectionTestUtils.invokeMethod(service,"reconcileExternal","R1",false);
            assertEquals(before+(v.resend()?1:0),applyCalls.get(),v.toString());assertEquals(0,refund.getStatus());
            before=applyCalls.get();ReflectionTestUtils.invokeMethod(service,"reconcileExternal","R1",true);
            assertEquals(before,applyCalls.get(),"queryOnly "+v);
        }
        assertEquals(1,applyBodies.size());var body=json.readTree(applyBodies.get(0));
        assertEquals("R1",body.path("out_refund_no").textValue());assertEquals("P1",body.path("out_trade_no").textValue());
        assertEquals(100,body.path("amount").path("refund").longValue());assertEquals(1000,body.path("amount").path("total").longValue());
        verify(mapper,never()).recordObservation(any(),any(),any(),any(),any());
        } finally { com.dining.saas.security.UserContext.clear(); }
    }
    @Test void storedExecutorUsesSameTrustedAbsencePredicateAndStableSegment() throws Exception {
        var service=service(StoredValueService.class);paymentConfig();
        var parent=new StoredRefundOrder();parent.setId(1L);parent.setMerchantId(2L);parent.setRefundNo("SR1");parent.setStatus(0);
        var seg=new StoredRefundSegment();seg.setRefundNo("SR1");seg.setSeq(1);seg.setAmount(100L);seg.setStatus(0);seg.setRechargeNo("RE1");
        var parents=dep(StoredRefundOrderMapper.class);var segments=dep(StoredRefundSegmentMapper.class);
        when(parents.findByRefundNo("SR1")).thenReturn(parent);when(parents.stuckUpperId(any())).thenReturn(1L);
        when(parents.findStuckPage(any(),eq(0L),eq(1L))).thenReturn(List.of(parent));
        when(segments.listByRefundNo("SR1")).thenReturn(List.of(seg));
        when(dep(PaymentOrderMapper.class).findByOrderNo("RE1")).thenReturn(payment("P1","RE1"));
        for(var v:variants()) {
            select(v);int before=applyCalls.get();service.retryStuckStored(LocalDateTime.now());
            assertEquals(before+(v.resend()?1:0),applyCalls.get(),v.toString());assertEquals(0,parent.getStatus());
        }
        assertEquals(1,applyBodies.size());var body=json.readTree(applyBodies.get(0));
        assertEquals("SR1-1",body.path("out_refund_no").textValue());assertEquals("P1",body.path("out_trade_no").textValue());
        assertEquals(100,body.path("amount").path("refund").longValue());assertEquals(1000,body.path("amount").path("total").longValue());
        verify(segments,never()).recordObservation(any(),anyInt(),anyInt(),any(),any(),any(),any());
    }
}
