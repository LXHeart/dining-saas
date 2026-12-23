package com.dining.saas.module.mini.gateway;

import com.dining.saas.module.pay.crypto.SecretCipher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 真实登录网关（直连模式，R11）：显式配 {@code dining.mini.gateway=http} 时生效，
 * 缺配置不注册任何登录网关，开发/离线测试须显式选择 stub（见 {@code MiniGatewayConfig}）。
 * 生产 profile 由 {@code ProdConfigGuard} 强制必须配 http，不允许静默退到假网关。
 *
 * <p>两个接口走的都是微信官方直连协议（appid + appSecret，Secret 以
 * AES-GCM 密文存在 {@code merchant_miniapp.app_secret_enc}，调用前解密、用完即弃）：
 * <ol>
 *   <li>{@code GET /sns/jscode2session} —— wx.login 的 code 换 openid；
 *       code 一次性，重复/无效由微信侧返回 40029/40163 拒绝，
 *       「同一真实用户不同 code → 同一 openid → 同一会员」由微信保证；</li>
 *   <li>{@code POST /wxa/business/getuserphonenumber} —— 手机号快速验证 code
 *       换号码，需要先用 appid+secret 换 {@code access_token}（内存缓存，
 *       提前 5 分钟过期；40001/42001 失效即清缓存重取一次）。</li>
 * </ol>
 *
 * <p>第三方平台代开发模式下（authorizer_access_token 换取链路）同一接口签名
 * 换 {@code component_access_token} 版本的 URL 即可，调用方不用改。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "dining.mini.gateway", havingValue = "http")
public class HttpWxLoginGateway implements WxLoginGateway {

    private final ObjectMapper objectMapper;
    private final SecretCipher secretCipher;
    private final HttpClient httpClient;

    @Value("${dining.wx.api-host:https://api.weixin.qq.com}")
    private String host;

    @Value("${dining.wx.timeout-seconds:10}")
    private int timeoutSeconds;

    /** access_token 内存缓存：appid → (token, 过期时间戳)。单机足够；多实例各自缓存，靠提前过期收敛 */
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();

    private record CachedToken(String token, long expireAtMillis) {
        boolean fresh() {
            return System.currentTimeMillis() < expireAtMillis;
        }
    }

    public HttpWxLoginGateway(ObjectMapper objectMapper, SecretCipher secretCipher) {
        this.objectMapper = objectMapper;
        this.secretCipher = secretCipher;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public Session code2Session(AppCredential app, String code) {
        if (code == null || code.isBlank()) {
            throw new WxLoginException("PARAM_ERROR", "code 不能为空");
        }
        String secret = decryptSecret(app);
        String url = host + "/sns/jscode2session"
                + "?appid=" + enc(app.appid())
                + "&secret=" + enc(secret)
                + "&js_code=" + enc(code)
                + "&grant_type=authorization_code";
        JsonNode resp = get(url);
        requireOk(resp, "code2Session");
        String openid = resp.path("openid").asText(null);
        if (openid == null || openid.isBlank()) {
            // 微信没报错却没给 openid：按配置问题处理，不能拿空 openid 去注册会员
            throw new IllegalStateException("code2Session 未返回 openid: " + resp);
        }
        String unionid = resp.path("unionid").asText(null);
        log.info("code2Session ok: appid={}, openid={}..., unionid={}",
                app.appid(), openid.substring(0, Math.min(6, openid.length())),
                unionid != null);
        return new Session(openid, unionid);
    }

    @Override
    public String getPhoneNumber(AppCredential app, String code) {
        if (code == null || code.isBlank()) {
            throw new WxLoginException("PARAM_ERROR", "phoneCode 不能为空");
        }
        decryptSecret(app); // 配置缺失在这里就炸，而不是等 access_token 换完才发现
        String accessToken = accessTokenOf(app);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("code", code);
        JsonNode resp = post(host + "/wxa/business/getuserphonenumber?access_token="
                + enc(accessToken), body);
        int errcode = resp.path("errcode").asInt(0);
        if (errcode == 40001 || errcode == 42001) {
            // token 失效：清缓存重取一次，仍失败就按微信给的错误上抛
            tokenCache.remove(app.appid());
            accessToken = accessTokenOf(app);
            resp = post(host + "/wxa/business/getuserphonenumber?access_token="
                    + enc(accessToken), body);
            errcode = resp.path("errcode").asInt(0);
        }
        if (errcode != 0) {
            throw new WxLoginException(String.valueOf(errcode),
                    resp.path("errmsg").asText("手机号换取失败"));
        }
        JsonNode phoneInfo = resp.path("phone_info");
        String phone = phoneInfo.path("purePhoneNumber").asText(null);
        if (phone == null || phone.isBlank()) {
            phone = phoneInfo.path("phoneNumber").asText(null);
        }
        if (phone == null || phone.isBlank()) {
            throw new WxLoginException("NO_PHONE", "微信未返回手机号");
        }
        return phone;
    }

    /** appid+secret 换 access_token，带内存缓存（微信侧每日获取次数有限额） */
    private String accessTokenOf(AppCredential app) {
        CachedToken cached = tokenCache.get(app.appid());
        if (cached != null && cached.fresh()) {
            return cached.token();
        }
        String secret = decryptSecret(app);
        JsonNode resp = get(host + "/cgi-bin/token?grant_type=client_credential"
                + "&appid=" + enc(app.appid()) + "&secret=" + enc(secret));
        requireOk(resp, "token");
        String token = resp.path("access_token").asText(null);
        int expiresIn = resp.path("expires_in").asInt(7200);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("微信未返回 access_token: " + resp);
        }
        // 提前 5 分钟过期，留出时钟偏差与请求在途时间
        long ttlMillis = Math.max(60, expiresIn - 300) * 1000L;
        tokenCache.put(app.appid(), new CachedToken(token,
                System.currentTimeMillis() + ttlMillis));
        return token;
    }

    private String decryptSecret(AppCredential app) {
        if (app.appSecretEnc() == null || app.appSecretEnc().length == 0) {
            throw new IllegalStateException("商户小程序未配置 appSecret（app_secret_enc），"
                    + "无法调用微信登录接口：appid=" + app.appid());
        }
        return secretCipher.decryptToString(app.appSecretEnc());
    }

    private void requireOk(JsonNode resp, String scene) {
        int errcode = resp.path("errcode").asInt(0);
        if (errcode != 0) {
            String errmsg = resp.path("errmsg").asText("微信接口失败");
            log.warn("wx api rejected: scene={}, errcode={}, errmsg={}", scene, errcode, errmsg);
            throw new WxLoginException(String.valueOf(errcode), errmsg);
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
            return objectMapper.readTree(response.body());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用微信接口失败: " + e.getMessage(), e);
        }
    }

    private JsonNode post(String url, ObjectNode body) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString());
            return objectMapper.readTree(response.body());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用微信接口失败: " + e.getMessage(), e);
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }
}
