package com.dining.saas.module.mini.gateway;

import com.dining.saas.module.pay.crypto.SecretCipher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 真实小程序码网关（直连模式）：显式配 {@code dining.qrcode.gateway=http} 时生效，
 * 默认仍是 stub —— 见 {@code QrCodeGatewayConfig}。生产 profile 由 {@code ProdConfigGuard}
 * 强制必须配 http，缺配置启动失败（stub 物料=可印刷的假码，不允许静默顶上）。
 *
 * <p>协议：微信官方 {@code POST /wxa/getwxacodeunlimit}，{@code scene=qrToken}、
 * {@code page} 从服务端配置（{@code dining.qrcode.material-page}）解析，
 * {@code env_version=release}、{@code check_path=true} —— 一律服务端固定，
 * <b>不接受客户端指定</b>（契约 IF-SF-018 同款措辞）。出码参数约束引用需求侧已核
 * 官方快照（O05/O07/O08）；真实适配联调前须按契约「外部调用与证据边界」节重新核验
 * 目标应用与当前官方协议。
 *
 * <p>凭据与缓存复用 {@code HttpWxLoginGateway} 先例：appSecret AES-GCM 密文传入、
 * 解密只在网关内部发生、明文不出网关；access_token 内存缓存（提前 5 分钟过期），
 * 40001/42001 失效清缓存重取一次。限频护栏：同 (appid, scene, page) 短 TTL 进程内
 * 缓存复用码图字节（不落库），配合调用方逐桌串行 + 200 桌上限。
 *
 * <p>响应形态守卫（AD-03 / correct-03）：出码成功只接受 <b>2xx + PNG 魔数</b> 的
 * 二进制响应；非 2xx、或 body 不是 JSON 错误体也不是 PNG 的（如网关/中间层 5xx
 * HTML 错误页）一律归一为 {@code WxQrCodeException("IO_ERROR")} —— 即契约
 * IF-SF-018-A 第 6 步的「通道失败（网络未知类）」，杜绝 HTML 被当码图字节包装成
 * 假 dataURL 返回。
 *
 * <p>安全约定（AD-11 / security-02 固化）：本类的异常文本与日志<b>永不携带请求
 * URL</b> —— access_token 与 appSecret 以 URL query 传输（微信官方协议形态，
 * security-03 已裁定无替代），进日志即等同凭据落盘；日志只允许 appid 与 scene
 * 前 6 位。改动本类时不得把 URL/凭据放进任何 log/异常消息。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "dining.qrcode.gateway", havingValue = "http")
public class HttpWxQrCodeGateway implements WxQrCodeGateway {

    /** 码图进程内缓存条目 TTL：短窗口复用（同一批重复点击/重试场景），不落库 */
    private static final long IMAGE_TTL_MILLIS = 5 * 60 * 1000L;
    /** 缓存上限（条）：防御性边界，超限先清过期，仍满则本次不缓存 */
    private static final int IMAGE_CACHE_MAX = 512;
    /** PNG 文件魔数（8 字节）：成功码图内容的指纹，形态守卫的唯一权威判据（AD-03） */
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private final ObjectMapper objectMapper;
    private final SecretCipher secretCipher;
    private final HttpClient httpClient;

    @Value("${dining.wx.api-host:https://api.weixin.qq.com}")
    private String host;

    @Value("${dining.wx.timeout-seconds:10}")
    private int timeoutSeconds;

    /** 桌码入口页路径（服务端配置解析；缺省为空 → http 态出码按配置缺失拒绝，不猜测路径） */
    @Value("${dining.qrcode.material-page:}")
    private String materialPage;

    /** access_token 内存缓存：appid → (token, 过期时间戳)，先例同 HttpWxLoginGateway */
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();

    /** 码图缓存：(appid|scene|page) → (png, 过期时间戳) —— 限频护栏的进程内实现 */
    private final Map<String, CachedImage> imageCache = new ConcurrentHashMap<>();

    private record CachedToken(String token, long expireAtMillis) {
        boolean fresh() {
            return System.currentTimeMillis() < expireAtMillis;
        }
    }

    private record CachedImage(byte[] png, long expireAtMillis) {
        boolean fresh() {
            return System.currentTimeMillis() < expireAtMillis;
        }
    }

    /** 出码 HTTP 原始响应（形态守卫的输入）：状态码 + Content-Type + 响应体，URL 不入此结构 */
    private record ImageReply(int status, String contentType, byte[] body) {
    }

    public HttpWxQrCodeGateway(ObjectMapper objectMapper, SecretCipher secretCipher) {
        this.objectMapper = objectMapper;
        this.secretCipher = secretCipher;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public byte[] getUnlimited(WxLoginGateway.AppCredential app, String scene, String page) {
        if (app == null || app.appid() == null || app.appid().isBlank()) {
            throw new WxQrCodeException("CONFIG", "商户小程序凭证缺失（appid），无法代生成桌码");
        }
        if (scene == null || scene.isBlank()) {
            throw new WxQrCodeException("PARAM_ERROR", "scene 不能为空");
        }
        String effectivePage = page != null && !page.isBlank() ? page : materialPage;
        if (effectivePage == null || effectivePage.isBlank()) {
            throw new WxQrCodeException("CONFIG",
                    "桌码入口页路径未配置（dining.qrcode.material-page），无法代生成桌码");
        }
        String cacheKey = app.appid() + "|" + scene + "|" + effectivePage;
        CachedImage cached = imageCache.get(cacheKey);
        if (cached != null && cached.fresh()) {
            return cached.png();
        }
        byte[] png = requestImage(app, scene, effectivePage);
        if (imageCache.size() >= IMAGE_CACHE_MAX) {
            imageCache.values().removeIf(c -> !c.fresh());
        }
        if (imageCache.size() < IMAGE_CACHE_MAX) {
            imageCache.put(cacheKey, new CachedImage(png,
                    System.currentTimeMillis() + IMAGE_TTL_MILLIS));
        }
        return png;
    }

    private byte[] requestImage(WxLoginGateway.AppCredential app, String scene, String page) {
        decryptSecret(app); // 配置缺失在这里就炸，而不是等 access_token 换完才发现
        ObjectNode body = objectMapper.createObjectNode();
        body.put("scene", scene);
        body.put("page", page);
        body.put("env_version", "release"); // 服务端固定 release，不接受客户端指定
        body.put("check_path", true);
        String accessToken = accessTokenOf(app);
        ImageReply reply = postImage(accessToken, body);
        JsonNode err = asErrorJson(reply.body());
        if (err != null) {
            int errcode = err.path("errcode").asInt(0);
            if (errcode == 40001 || errcode == 42001) {
                // token 失效：清缓存重取一次，仍失败就按微信给的错误上抛
                tokenCache.remove(app.appid());
                accessToken = accessTokenOf(app);
                reply = postImage(accessToken, body);
                err = asErrorJson(reply.body());
            }
            if (err != null) {
                int code = err.path("errcode").asInt(0);
                String errmsg = err.path("errmsg").asText("小程序码生成失败");
                log.warn("wxacode getUnlimited rejected: appid={}, scene={}..., errcode={}, errmsg={}",
                        app.appid(), scene.substring(0, Math.min(6, scene.length())), code, errmsg);
                throw new WxQrCodeException(String.valueOf(code), errmsg);
            }
        }
        requireImageShape(reply, app.appid(), scene);
        return reply.body();
    }

    /**
     * 出码响应形态守卫（AD-03 / correct-03）：单桌端点对返回字节不做二次解析、直接包
     * dataURL，这里必须把住「成功 = 2xx + PNG 二进制」——否则网关/中间层 5xx 的 HTML
     * 错误页会被当码图字节返回假 dataURL（契约 IF-SF-018-A 第 6 步：通道失败 → 3018）。
     *
     * <p>判据顺序：JSON 错误体已在 {@link #requestImage} 按 errcode 处理（含 40001/42001
     * 重取）；此处非 2xx → 「网络未知」通道失败；2xx 但 body 缺 PNG 魔数 → 同样按通道
     * 失败。Content-Type 只作为失败诊断信息记日志、不作为放行依据——反向代理/网关层
     * 可能改写或丢失它，魔数才是内容指纹；微信该接口成功响应固定为 image/png。
     */
    private void requireImageShape(ImageReply reply, String appid, String scene) {
        if (reply.status() < 200 || reply.status() >= 300) {
            log.warn("wxacode non-2xx reply: appid={}, scene={}..., status={}, contentType={}",
                    appid, scene.substring(0, Math.min(6, scene.length())),
                    reply.status(), reply.contentType());
            throw new WxQrCodeException("IO_ERROR",
                    "微信小程序码接口返回 HTTP " + reply.status() + "（通道失败，网络未知）");
        }
        byte[] body = reply.body();
        if (body == null || body.length < PNG_MAGIC.length || !startsWith(body, PNG_MAGIC)) {
            log.warn("wxacode non-image reply: appid={}, scene={}..., status={}, contentType={}, bytes={}",
                    appid, scene.substring(0, Math.min(6, scene.length())),
                    reply.status(), reply.contentType(), body == null ? 0 : body.length);
            throw new WxQrCodeException("IO_ERROR",
                    "微信小程序码接口响应不是有效码图（通道失败，网络未知）");
        }
    }

    private static boolean startsWith(byte[] body, byte[] prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if (body[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** appid+secret 换 access_token，带内存缓存（先例同 HttpWxLoginGateway） */
    private String accessTokenOf(WxLoginGateway.AppCredential app) {
        CachedToken cached = tokenCache.get(app.appid());
        if (cached != null && cached.fresh()) {
            return cached.token();
        }
        String secret = decryptSecret(app);
        JsonNode resp = get(host + "/cgi-bin/token?grant_type=client_credential"
                + "&appid=" + enc(app.appid()) + "&secret=" + enc(secret));
        int errcode = resp.path("errcode").asInt(0);
        if (errcode != 0) {
            throw new WxQrCodeException(String.valueOf(errcode),
                    resp.path("errmsg").asText("微信 access_token 获取失败"));
        }
        String token = resp.path("access_token").asText(null);
        int expiresIn = resp.path("expires_in").asInt(7200);
        if (token == null || token.isBlank()) {
            throw new WxQrCodeException("NO_TOKEN", "微信未返回 access_token");
        }
        // 提前 5 分钟过期，留出时钟偏差与请求在途时间
        long ttlMillis = Math.max(60, expiresIn - 300) * 1000L;
        tokenCache.put(app.appid(), new CachedToken(token,
                System.currentTimeMillis() + ttlMillis));
        return token;
    }

    private String decryptSecret(WxLoginGateway.AppCredential app) {
        if (app.appSecretEnc() == null || app.appSecretEnc().length == 0) {
            throw new WxQrCodeException("CONFIG", "商户小程序未配置 appSecret（app_secret_enc），"
                    + "无法代生成桌码：appid=" + app.appid());
        }
        try {
            return secretCipher.decryptToString(app.appSecretEnc());
        } catch (RuntimeException e) {
            throw new WxQrCodeException("CONFIG", "appSecret 解密失败，无法代生成桌码");
        }
    }

    /**
     * 出码响应区分：成功是二进制 PNG（魔数守卫见 {@link #requireImageShape}）；
     * 失败是 JSON（errcode/errmsg）。此处以首字节 '{' 粗判后解析——
     * 非 '{' 开头的一律交由形态守卫裁决（correct-10(a) 口径修正：Content-Type
     * 不参与此判定，只进失败诊断日志）。
     */
    private JsonNode asErrorJson(byte[] body) {
        if (body == null || body.length == 0 || body[0] != '{') {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            return null; // 以 '{' 开头但解析不出 JSON：按二进制处理，交给调用方报错
        }
    }

    private JsonNode get(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString());
            JsonNode parsed = objectMapper.readTree(response.body());
            // AD-03 关联：token 端点同样按状态码守卫。HTML 等非 JSON 体在 readTree
            // 就会失败落 IO_ERROR（既有）；这里补住「非 2xx 却回了可解析 JSON 且无
            // errcode」的中间层半截响应——不把这种残缺产物当成功 token 响应。
            if ((response.statusCode() < 200 || response.statusCode() >= 300)
                    && parsed.path("errcode").asInt(0) == 0) {
                throw new WxQrCodeException("IO_ERROR",
                        "调用微信接口失败（HTTP " + response.statusCode() + "，网络未知）");
            }
            return parsed;
        } catch (WxQrCodeException e) {
            throw e;
        } catch (Exception e) {
            throw new WxQrCodeException("IO_ERROR", "调用微信小程序码接口失败（网络未知）");
        }
    }

    /**
     * 出码 POST：返回完整 {@link ImageReply}（状态码/Content-Type/body 三元组），
     * 形态判定统一交给 {@link #requireImageShape}。URL 在本方法内拼装、不外泄——
     * 含 access_token 的请求 URL 永不进日志与异常文本（AD-11/security-02 固化）。
     */
    private ImageReply postImage(String accessToken, ObjectNode body) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(host + "/wxa/getwxacodeunlimit?access_token=" + accessToken))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            body.toString(), java.nio.charset.StandardCharsets.UTF_8))
                    .build();
            HttpResponse<byte[]> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofByteArray());
            return new ImageReply(response.statusCode(),
                    response.headers().firstValue("Content-Type").orElse(""),
                    response.body());
        } catch (WxQrCodeException e) {
            throw e;
        } catch (Exception e) {
            throw new WxQrCodeException("IO_ERROR", "调用微信小程序码接口失败（网络未知）");
        }
    }

    private static String enc(String v) {
        return java.net.URLEncoder.encode(v == null ? "" : v, java.nio.charset.StandardCharsets.UTF_8);
    }
}
