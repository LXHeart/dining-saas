package com.dining.saas;

import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.dining.saas.module.pay.entity.WxpayPlatformCert;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.mapper.WxpayPlatformCertMapper;
import com.dining.saas.module.pay.service.PaymentCallbackCredentials;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real loopback HTTP, real RSA, production response parser/verifier; no payment network. */
class FinanceRefundHttpTest {
    @Test void signedQueryVerifiesRequestAndResponseAndRejectsMissingOrBadSignature() throws Exception {
        KeyPairGenerator generator=KeyPairGenerator.getInstance("RSA");generator.initialize(2048);
        KeyPair merchant=generator.generateKeyPair(),platform=generator.generateKeyPair();
        String privatePem="-----BEGIN PRIVATE KEY-----\n"+Base64.getEncoder().encodeToString(merchant.getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        WxpayPlatformCert cert=new WxpayPlatformCert();cert.setMerchantId(2L);cert.setStatus(1);
        cert.setEffectiveAt(LocalDateTime.now().minusDays(1));cert.setExpireAt(LocalDateTime.now().plusDays(1));
        cert.setCertPem("-----BEGIN PUBLIC KEY-----\n"+Base64.getEncoder().encodeToString(platform.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----");
        var mapper=mock(WxpayPlatformCertMapper.class);when(mapper.findBySerial("PLATFORM")).thenReturn(cert);
        var gateway=new HttpWxPayGateway(new ObjectMapper());
        ReflectionTestUtils.setField(gateway,"certMapper",mapper);
        ReflectionTestUtils.setField(gateway,"callbackCredentials",new PaymentCallbackCredentials(null,null));
        ReflectionTestUtils.setField(gateway,"timeoutSeconds",2);
        AtomicReference<String> mode=new AtomicReference<>("signed"),authorization=new AtomicReference<>(),path=new AtomicReference<>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v3/refund/domestic/refunds",exchange->{
            try {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));path.set(exchange.getRequestURI().toString());
                String body="{\"out_refund_no\":\"R1\",\"refund_id\":\"RF1\",\"out_trade_no\":\"P1\",\"transaction_id\":\"T1\",\"status\":\"SUCCESS\",\"success_time\":\"2026-11-29T08:00:00+08:00\",\"amount\":{\"total\":1000,\"refund\":100,\"currency\":\"CNY\"}}";
                if("missing".equals(mode.get())) { }
                else {
                    String ts=Long.toString(Instant.now().getEpochSecond()),nonce="nonce";
                    Signature sig=Signature.getInstance("SHA256withRSA");sig.initSign(platform.getPrivate());
                    sig.update((ts+"\n"+nonce+"\n"+body+"\n").getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseHeaders().add("Wechatpay-Serial","PLATFORM");exchange.getResponseHeaders().add("Wechatpay-Timestamp",ts);
                    exchange.getResponseHeaders().add("Wechatpay-Nonce",nonce);exchange.getResponseHeaders().add("Wechatpay-Signature",
                            "bad".equals(mode.get())?"invalid":Base64.getEncoder().encodeToString(sig.sign()));
                }
                byte[] bytes=body.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
            } catch(Exception e) { throw new RuntimeException(e); }
        });
        server.start();TenantContext.setTenantId(2L);
        try {
            ReflectionTestUtils.setField(gateway,"host","http://127.0.0.1:"+server.getAddress().getPort());
            var r=gateway.queryRefund("M1","MERCHANT",privatePem,"R1");
            r.requireMatch("R1","P1","T1","M1",100,1000);assertTrue(r.confirmedSuccess());
            assertEquals("/v3/refund/domestic/refunds/R1",path.get());assertTrue(authorization.get().contains("mchid=\"M1\""));
            var applied=gateway.refund("M1","MERCHANT",privatePem,new WxPayGateway.RefundApply("P1","R1","reason",null,1000,100));
            assertFalse(applied.confirmedSuccess());
            for(String m:new String[]{"missing","bad"}) {
                mode.set(m);assertEquals("SIGNATURE_ERROR",assertThrows(WxPayGateway.WxPayException.class,
                        ()->gateway.queryRefund("M1","MERCHANT",privatePem,"R1")).getCode());
            }
        } finally {TenantContext.clear();server.stop(0);}
    }
    @Test void officialNotifyOmitsCurrencyButMissingAmountsRemainInvalid() throws Exception {
        var json=new ObjectMapper().readTree("{\"mchid\":\"M1\",\"out_refund_no\":\"R1\",\"refund_id\":\"RF1\",\"out_trade_no\":\"P1\",\"transaction_id\":\"T1\",\"refund_status\":\"SUCCESS\",\"success_time\":\"2026-11-29T08:00:00+08:00\",\"amount\":{\"total\":1000,\"refund\":100}}");
        var r=RefundChannelResult.parse(json,"M1",RefundChannelResult.Source.NOTIFY);r.requireMatch("R1","P1","T1","M1",100,1000);
        ((com.fasterxml.jackson.databind.node.ObjectNode)json.path("amount")).remove("total");
        var missing=RefundChannelResult.parse(json,"M1",RefundChannelResult.Source.NOTIFY);
        assertThrows(WxPayGateway.WxPayException.class,()->missing.requireMatch("R1","P1","T1","M1",100,1000));
    }
}
