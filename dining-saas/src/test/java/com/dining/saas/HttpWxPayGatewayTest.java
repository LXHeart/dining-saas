package com.dining.saas;

import com.dining.saas.module.pay.gateway.HttpWxPayGateway;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 HTTP 网关的报文构造（CR23-001 回归）。
 *
 * <p>三个支付入口（订单支付 / 储值充值 / 付费卡）都把非空 {@code expireAt}
 * 传进 {@code jsapiPrepay} —— LocalDateTime 直接用带偏移的 {@code XXX} 格式化
 * 会抛 {@code Unsupported field: OffsetSeconds}，被包装成 PARAM_ERROR 后
 * 真实网关在<b>发请求之前</b>就失败。Stub 不执行这段格式化，所以只有对着
 * 真实网关类 + 本地应答端点才测得出来。
 */
@DisplayName("真实网关报文构造（time_expire 时区 / 报文可达）")
class HttpWxPayGatewayTest {

    private static String freshPem() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getEncoder().encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";
    }

    @Test
    @DisplayName("带到期时间的预支付报文能构造并送达 —— time_expire 必须是带偏移的 RFC3339")
    void realPrepayCanSerializeExpiry() throws Exception {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        var server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/pay/transactions/jsapi", exchange -> {
            InputStream in = exchange.getRequestBody();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            in.transferTo(buf);
            capturedBody.set(buf.toString(StandardCharsets.UTF_8));
            byte[] resp = "{\"prepay_id\":\"test-prepay\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        try {
            HttpWxPayGateway gateway = new HttpWxPayGateway(new ObjectMapper());
            ReflectionTestUtils.setField(gateway, "host",
                    "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(gateway, "timeoutSeconds", 2);

            String prepayId = assertDoesNotThrow(() -> gateway.jsapiPrepay(
                    "test-mch", "test-serial", freshPem(),
                    new WxPayGateway.JsapiOrder("test-app", "测试订单", "P-CR23-001",
                            "https://example.test/pay/notify/tok", 100, "test-openid",
                            LocalDateTime.now().plusMinutes(15))));

            assertEquals("test-prepay", prepayId);
            String body = capturedBody.get();
            assertNotNull(body, "请求必须真的发出去");
            // 到期时间带时区偏移（Asia/Shanghai 环境为 +08:00），形如 2026-10-23T12:00:00+08:00
            assertTrue(body.matches("(?s).*\"time_expire\":\"\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}[+-]\\d{2}:\\d{2}\".*"),
                    "time_expire 应为 RFC3339 带偏移格式，实际报文：" + body);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("无到期时间不写 time_expire，报文其余字段不受影响")
    void realPrepayWithoutExpiryOmitsField() throws Exception {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        var server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/pay/transactions/jsapi", exchange -> {
            InputStream in = exchange.getRequestBody();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            in.transferTo(buf);
            capturedBody.set(buf.toString(StandardCharsets.UTF_8));
            byte[] resp = "{\"prepay_id\":\"test-prepay-2\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        try {
            HttpWxPayGateway gateway = new HttpWxPayGateway(new ObjectMapper());
            ReflectionTestUtils.setField(gateway, "host",
                    "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(gateway, "timeoutSeconds", 2);

            String prepayId = gateway.jsapiPrepay("test-mch", "test-serial", freshPem(),
                    new WxPayGateway.JsapiOrder("test-app", "测试订单", "P-CR23-001-B",
                            "https://example.test/pay/notify/tok", 100, "test-openid", null));

            assertEquals("test-prepay-2", prepayId);
            assertFalse(capturedBody.get().contains("time_expire"),
                    "无到期时间不应携带 time_expire");
        } finally {
            server.stop(0);
        }
    }
}
