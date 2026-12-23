package com.dining.saas;

import com.dining.saas.module.mini.gateway.HttpWxQrCodeGateway;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.mini.gateway.WxQrCodeGateway;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HttpWxQrCodeGateway 内部逻辑定向测试（AD-07 / testing-4；AD-03 形态守卫连带补测）。
 *
 * <p>先例：HttpWxPayGatewayTest（本地 {@code com.sun.net.httpserver} 假微信 + host 注入，
 * 不起 Spring 容器）。真通道（微信官方协议、真实 5xx 形态）按契约「外部调用与证据边界」
 * 归发行前联调核验；本类只对本地受控端点验证网关<b>可观察行为</b>：
 * <ul>
 *   <li>报文构造：scene/page 服务端解析、env_version=release、check_path=true 固定；</li>
 *   <li>access_token 缓存复用、40001/42001 清缓存重取一次；token 提前 5 分钟过期；</li>
 *   <li>AD-03 形态守卫：非 2xx → IO_ERROR；2xx 非 PNG 魔数 → IO_ERROR；PNG 放行
 *       （Content-Type 不作放行依据）；token 端点非 2xx 半截响应守卫；</li>
 *   <li>asErrorJson 双判：'{' 开头解析不出 JSON 归二进制交形态守卫；</li>
 *   <li>码图缓存：同 (appid,scene,page) TTL 内复用、过期重取、512 上限不再缓存；</li>
 *   <li>CONFIG/PARAM 拒绝发生在任何 HTTP 之前；异常文本不携带 URL（AD-11c 安全约定）。</li>
 * </ul>
 */
@DisplayName("HttpWxQrCodeGateway：token 缓存/重取、形态守卫（AD-03）、码图缓存 TTL、CONFIG 拒绝（AD-07）")
class HttpWxQrCodeGatewayTest {

    private static final String APPID = "wx-qr-gw-test";
    /** 与 src/test/resources/application.yml 的 dining.pay.master-key 缺省一致（32 字节） */
    private static final String TEST_MASTER_KEY = "6MKTROqtG7KmyiJoQ722z8M23VbIhbgfyjK9UJxbW5A=";
    private static final String PAGE = "pages/table/index";

    private final ObjectMapper json = new ObjectMapper();
    private final SecretCipher cipher = new SecretCipher(TEST_MASTER_KEY);

    /** 本地假微信应答脚本：token / image 两端点各自持 Supplier（按命中序切换应答） */
    private HttpServer server;
    private final AtomicInteger tokenHits = new AtomicInteger();
    private final AtomicInteger imageHits = new AtomicInteger();
    private final List<String> imageTokens = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<String> lastImageBody = new AtomicReference<>();
    private final AtomicReference<Supplier<Reply>> tokenReply = new AtomicReference<>();
    private final AtomicReference<Supplier<Reply>> imageReply = new AtomicReference<>();

    /** 出码 HTTP 原始应答（状态码 + Content-Type + body），与网关 ImageReply 同形 */
    private record Reply(int status, String contentType, byte[] body) {
    }

    /* ==================== 夹具 ==================== */

    private void startFakeWx() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/cgi-bin/token", exchange -> {
            tokenHits.incrementAndGet();
            Reply r = tokenReply.get().get();
            byte[] body = r.body();
            exchange.getResponseHeaders().set("Content-Type", r.contentType());
            exchange.sendResponseHeaders(r.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/wxa/getwxacodeunlimit", exchange -> {
            imageHits.incrementAndGet();
            String query = exchange.getRequestURI().getQuery();
            Matcher m = Pattern.compile("access_token=([^&]+)").matcher(query == null ? "" : query);
            imageTokens.add(m.find() ? m.group(1) : "");
            InputStream in = exchange.getRequestBody();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            in.transferTo(buf);
            lastImageBody.set(buf.toString(StandardCharsets.UTF_8));
            Reply r = imageReply.get().get();
            byte[] body = r.body();
            exchange.getResponseHeaders().set("Content-Type", r.contentType());
            exchange.sendResponseHeaders(r.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    private void stopFakeWx() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private HttpWxQrCodeGateway gateway() {
        HttpWxQrCodeGateway gw = new HttpWxQrCodeGateway(new ObjectMapper(), cipher);
        ReflectionTestUtils.setField(gw, "host", "http://127.0.0.1:" + server.getAddress().getPort());
        ReflectionTestUtils.setField(gw, "timeoutSeconds", 3);
        ReflectionTestUtils.setField(gw, "materialPage", PAGE);
        return gw;
    }

    private static byte[] png() throws IOException {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, 8, 8);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private WxLoginGateway.AppCredential credential() {
        return WxLoginGateway.AppCredential.of(APPID,
                cipher.encrypt("gw-test-secret".getBytes(StandardCharsets.UTF_8)));
    }

    private static Reply jsonReply(int status, String body) {
        return new Reply(status, "application/json", body.getBytes(StandardCharsets.UTF_8));
    }

    private static Reply pngReply(byte[] png) {
        return new Reply(200, "image/png", png);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> cache(HttpWxQrCodeGateway gw, String fieldName) {
        return (Map<String, Object>) ReflectionTestUtils.getField(gw, fieldName);
    }

    private Object cachedImage(byte[] png, long expireAtMillis) throws Exception {
        Class<?> clazz = Class.forName("com.dining.saas.module.mini.gateway.HttpWxQrCodeGateway$CachedImage");
        Constructor<?> ctor = clazz.getDeclaredConstructor(byte[].class, long.class);
        ctor.setAccessible(true);
        return ctor.newInstance(png, expireAtMillis);
    }

    private String cacheKey(String scene) {
        return APPID + "|" + scene + "|" + PAGE;
    }

    /* ==================== 报文构造 + token 缓存 ==================== */

    @Test
    @DisplayName("正常出码：报文服务端固定（scene/page/env_version/check_path），token 缓存复用，码图缓存命中")
    void happyPathFixedBodyAndCaches() throws Exception {
        try {
            startFakeWx();
            byte[] png = png();
            tokenReply.set(() -> jsonReply(200, "{\"access_token\":\"tok-A\",\"expires_in\":7200}"));
            imageReply.set(() -> pngReply(png));
            HttpWxQrCodeGateway gw = gateway();

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-0001", null));
            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-0002", null), "不同 scene 不命中码图缓存");

            assertEquals(1, tokenHits.get(), "两次出码共用一次 access_token（token 缓存复用）");
            assertEquals(2, imageHits.get());
            assertEquals(List.of("tok-A", "tok-A"), imageTokens, "出码请求携带缓存 token");

            JsonNode body = json.readTree(lastImageBody.get());
            assertEquals("scene-0002", body.path("scene").asText());
            assertEquals(PAGE, body.path("page").asText(), "page=null 时回落 materialPage 服务端配置");
            assertEquals("release", body.path("env_version").asText(), "服务端固定 release，不接受客户端指定");
            assertEquals(true, body.path("check_path").asBoolean());

            // token 提前 5 分钟过期（7200-300=6900s）：读缓存条目过期时间戳做逻辑钉（辅助断言）
            Map<String, Object> tokens = cache(gw, "tokenCache");
            Object cached = tokens.get(APPID);
            java.lang.reflect.Method accessor = cached.getClass().getMethod("expireAtMillis");
            accessor.setAccessible(true); // 私有嵌套 record：访问器 public 但类私有，须显式开放
            long expireAt = (Long) accessor.invoke(cached);
            long expectFloor = System.currentTimeMillis() + 6900_000L - 5_000L;
            long expectCeil = System.currentTimeMillis() + 6900_000L + 60_000L;
            assertTrue(expireAt >= expectFloor && expireAt <= expectCeil,
                    "expires_in=7200 → 缓存过期 = now + (7200-300)s（提前 5 分钟），实际偏移 "
                            + (expireAt - System.currentTimeMillis()) + "ms");
        } finally {
            stopFakeWx();
        }
    }

    /* ==================== 40001/42001 清缓存重取一次 ==================== */

    @Test
    @DisplayName("40001 invalid credential：清 token 缓存重取一次 → 第二次出码成功（errcode 不外泄）")
    void refreshTokenOn40001() throws Exception {
        try {
            startFakeWx();
            byte[] png = png();
            tokenReply.set(() -> tokenHits.get() == 1
                    ? jsonReply(200, "{\"access_token\":\"tok-stale\",\"expires_in\":7200}")
                    : jsonReply(200, "{\"access_token\":\"tok-fresh\",\"expires_in\":7200}"));
            imageReply.set(() -> imageHits.get() == 1
                    ? jsonReply(200, "{\"errcode\":40001,\"errmsg\":\"invalid credential hint\"}")
                    : pngReply(png));
            HttpWxQrCodeGateway gw = gateway();

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-40001", null),
                    "40001 → 清缓存重取 token 后重发一次，成功返回码图");
            assertEquals(2, tokenHits.get(), "清缓存后重新换 token（恰一次重取）");
            assertEquals(2, imageHits.get());
            assertEquals(List.of("tok-stale", "tok-fresh"), imageTokens, "第二次出码携带新 token");
        } finally {
            stopFakeWx();
        }
    }

    @Test
    @DisplayName("42001 access_token expired：同款清缓存重取一次语义")
    void refreshTokenOn42001() throws Exception {
        try {
            startFakeWx();
            byte[] png = png();
            tokenReply.set(() -> tokenHits.get() == 1
                    ? jsonReply(200, "{\"access_token\":\"tok-old\",\"expires_in\":7200}")
                    : jsonReply(200, "{\"access_token\":\"tok-new\",\"expires_in\":7200}"));
            imageReply.set(() -> imageHits.get() == 1
                    ? jsonReply(200, "{\"errcode\":42001,\"errmsg\":\"access_token expired\"}")
                    : pngReply(png));
            HttpWxQrCodeGateway gw = gateway();

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-42001", null));
            assertEquals(2, tokenHits.get());
            assertEquals(List.of("tok-old", "tok-new"), imageTokens);
        } finally {
            stopFakeWx();
        }
    }

    /* ==================== AD-03 形态守卫 ==================== */

    @Test
    @DisplayName("AD-03：出码端点非 2xx（502 HTML 错误页）→ IO_ERROR，异常不携带 URL/凭据（AD-11c）")
    void non2xxImageReplyRejectedAsIoError() throws Exception {
        try {
            startFakeWx();
            tokenReply.set(() -> jsonReply(200, "{\"access_token\":\"tok-A\",\"expires_in\":7200}"));
            imageReply.set(() -> new Reply(502, "text/html",
                    "<html><body>Bad Gateway</body></html>".getBytes(StandardCharsets.UTF_8)));
            HttpWxQrCodeGateway gw = gateway();

            WxQrCodeGateway.WxQrCodeException e = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(credential(), "scene-502", null));
            assertEquals("IO_ERROR", e.getCode(), "网关/中间层 5xx 非 JSON → 通道失败（网络未知）");
            assertTrue(e.getMessage().contains("HTTP 502"), e.getMessage());
            assertFalse(e.getMessage().contains("access_token"),
                    "异常文本永不携带请求 URL（access_token 在 query 上）：" + e.getMessage());
            assertFalse(e.getMessage().contains("gw-test-secret"), "异常文本不携带凭据");
        } finally {
            stopFakeWx();
        }
    }

    @Test
    @DisplayName("AD-03/asErrorJson 双判：2xx 非 PNG（HTML 与 '{' 开头但非法 JSON）均 → IO_ERROR")
    void nonPng2xxBodyRejectedAsIoError() throws Exception {
        try {
            startFakeWx();
            tokenReply.set(() -> jsonReply(200, "{\"access_token\":\"tok-A\",\"expires_in\":7200}"));
            // 第 1 次：'<' 开头 HTML；第 2 次：'{' 开头但解析不出 JSON —— asErrorJson 双判后都交给形态守卫
            imageReply.set(() -> imageHits.get() == 1
                    ? new Reply(200, "text/html", "<html>not an image</html>".getBytes(StandardCharsets.UTF_8))
                    : new Reply(200, "application/json", "{truncated-json".getBytes(StandardCharsets.UTF_8)));
            HttpWxQrCodeGateway gw = gateway();

            WxQrCodeGateway.WxQrCodeException e1 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(credential(), "scene-html", null));
            assertEquals("IO_ERROR", e1.getCode());
            assertTrue(e1.getMessage().contains("不是有效码图"), e1.getMessage());

            WxQrCodeGateway.WxQrCodeException e2 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(credential(), "scene-badjson", null));
            assertEquals("IO_ERROR", e2.getCode(), "asErrorJson 第二判：'{' 开头解析失败 → 非错误体 → 形态守卫裁决");
            assertEquals(2, imageHits.get(), "两次都未把非码图字节当成功返回");
        } finally {
            stopFakeWx();
        }
    }

    @Test
    @DisplayName("AD-03：2xx + PNG 魔数放行（Content-Type 错标 text/html 不影响）——魔数为唯一内容指纹")
    void pngMagicPassesEvenWithWrongContentType() throws Exception {
        try {
            startFakeWx();
            byte[] png = png();
            tokenReply.set(() -> jsonReply(200, "{\"access_token\":\"tok-A\",\"expires_in\":7200}"));
            imageReply.set(() -> new Reply(200, "text/html", png));
            HttpWxQrCodeGateway gw = gateway();

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-ct", null),
                    "PNG 魔数即放行：反向代理改写 Content-Type 不产生假拒绝");
        } finally {
            stopFakeWx();
        }
    }

    @Test
    @DisplayName("AD-03 关联：token 端点非 2xx 半截响应（JSON 无 errcode）→ IO_ERROR；带 errcode JSON 沿既有语义")
    void tokenEndpointNon2xxGuards() throws Exception {
        try {
            startFakeWx();
            byte[] png = png();
            tokenReply.set(() -> tokenHits.get() == 1
                    ? jsonReply(503, "{\"message\":\"upstream down\"}")
                    : tokenHits.get() == 2
                            ? jsonReply(503, "{\"errcode\":40013,\"errmsg\":\"invalid appid\"}")
                            : jsonReply(200, "{\"access_token\":\"tok-ok\",\"expires_in\":7200}"));
            imageReply.set(() -> pngReply(png));
            HttpWxQrCodeGateway gw = gateway();

            WxQrCodeGateway.WxQrCodeException e1 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(credential(), "scene-t503", null),
                    "非 2xx + 可解析 JSON 但无 errcode → 不当成功 token 响应");
            assertEquals("IO_ERROR", e1.getCode());

            WxQrCodeGateway.WxQrCodeException e2 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(credential(), "scene-t503", null),
                    "非 2xx + errcode!=0 JSON：沿用既有 errcode 语义（诊断信息不丢）");
            assertEquals("40013", e2.getCode());

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-t503", null),
                    "token 端点恢复后重试成功");
            assertEquals(3, tokenHits.get());
        } finally {
            stopFakeWx();
        }
    }

    /* ==================== 码图缓存 TTL / 512 上限 ==================== */

    @Test
    @DisplayName("码图缓存：TTL 内同 (appid,scene,page) 复用不出网；条目过期后重新出码")
    void imageCacheReusesWithinTtlAndAfterExpiry() throws Exception {
        try {
            startFakeWx();
            byte[] png = png();
            tokenReply.set(() -> jsonReply(200, "{\"access_token\":\"tok-A\",\"expires_in\":7200}"));
            imageReply.set(() -> pngReply(png));
            HttpWxQrCodeGateway gw = gateway();

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-cache", null));
            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-cache", null), "同键复用");
            assertEquals(1, imageHits.get(), "TTL 内第二次同键出码不产生 HTTP 请求");

            // 把缓存条目改为已过期（TTL 5 分钟，不能真实等待）→ 下一次必须真实出网重取
            Map<String, Object> images = cache(gw, "imageCache");
            assertEquals(Boolean.TRUE, images.containsKey(cacheKey("scene-cache")));
            images.put(cacheKey("scene-cache"), cachedImage(png, System.currentTimeMillis() - 1000));

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-cache", null));
            assertEquals(2, imageHits.get(), "过期条目不命中 → 重新出码");
        } finally {
            stopFakeWx();
        }
    }

    @Test
    @DisplayName("码图缓存 512 上限：满载且无过期时本次出码不进缓存（防膨胀护栏）")
    void imageCacheCapStopsCachingWhenFull() throws Exception {
        try {
            startFakeWx();
            byte[] png = png();
            tokenReply.set(() -> jsonReply(200, "{\"access_token\":\"tok-A\",\"expires_in\":7200}"));
            imageReply.set(() -> pngReply(png));
            HttpWxQrCodeGateway gw = gateway();

            java.lang.reflect.Field maxField = HttpWxQrCodeGateway.class.getDeclaredField("IMAGE_CACHE_MAX");
            maxField.setAccessible(true);
            int max = (Integer) maxField.get(null);
            Map<String, Object> images = cache(gw, "imageCache");
            for (int i = 0; i < max; i++) {
                images.put("fill-" + i + "|s|p", cachedImage(png, System.currentTimeMillis() + 600_000));
            }
            assertEquals(max, images.size());

            String freshKey = cacheKey("scene-cap");
            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-cap", null));
            assertEquals(max, images.size(), "满载且无过期条目：超限键不进缓存");
            assertFalse(images.containsKey(freshKey), "新键未缓存");
            assertEquals(1, imageHits.get());

            assertArrayEquals(png, gw.getUnlimited(credential(), "scene-cap", null));
            assertEquals(2, imageHits.get(), "未缓存的键第二次仍需真实出码");
        } finally {
            stopFakeWx();
        }
    }

    /* ==================== CONFIG/PARAM 拒绝（任何 HTTP 之前） ==================== */

    @Test
    @DisplayName("CONFIG/PARAM 拒绝：空 appid / 空 scene / 缺 material-page / 缺 appSecret —— 均在出网前拒绝")
    void configRejectionsBeforeAnyHttp() throws Exception {
        byte[] configPng = png();
        try {
            startFakeWx();
            tokenReply.set(() -> jsonReply(200, "{\"access_token\":\"tok-A\",\"expires_in\":7200}"));
            imageReply.set(() -> pngReply(configPng));
            HttpWxQrCodeGateway gw = gateway();

            WxQrCodeGateway.WxQrCodeException e1 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(WxLoginGateway.AppCredential.of("", cipher.encrypt("s".getBytes())),
                            "scene-x", null));
            assertEquals("CONFIG", e1.getCode(), "appid 缺失 → CONFIG");

            WxQrCodeGateway.WxQrCodeException e2 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(credential(), "", null));
            assertEquals("PARAM_ERROR", e2.getCode(), "scene 空 → PARAM_ERROR");

            ReflectionTestUtils.setField(gw, "materialPage", "");
            WxQrCodeGateway.WxQrCodeException e3 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(credential(), "scene-x", null),
                    "page 与 material-page 均缺 → CONFIG（不猜测路径）");
            assertEquals("CONFIG", e3.getCode());
            assertTrue(e3.getMessage().contains("dining.qrcode.material-page"), e3.getMessage());

            WxQrCodeGateway.WxQrCodeException e4 = assertThrows(WxQrCodeGateway.WxQrCodeException.class,
                    () -> gw.getUnlimited(WxLoginGateway.AppCredential.of(APPID, new byte[0]), "scene-x", PAGE));
            assertEquals("CONFIG", e4.getCode(), "app_secret_enc 空 → CONFIG");

            assertEquals(0, tokenHits.get(), "拒绝全部发生在任何 HTTP 之前");
            assertEquals(0, imageHits.get());
        } finally {
            stopFakeWx();
        }
    }
}
