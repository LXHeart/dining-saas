package com.dining.saas.module.platform.wxcomponent.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 真实开放平台网关（显式配 {@code dining.wx.component-gateway=http} 时生效，
 * 不配置时默认 stub —— 见 {@code WxComponentGatewayConfig}：开放平台凭证默认没有配置，
 * 默认出网只会换来一片超时日志）。
 *
 * <p>两步换令牌（开放平台代授权流程）：
 * <ol>
 *   <li>{@code POST /cgi-bin/component/api_component_token} ——
 *       用 {@code component_verify_ticket}（N03 每 10 分钟推一次）换
 *       {@code component_access_token}；</li>
 *   <li>{@code POST /cgi-bin/component/api_query_auth} —— 用授权码换
 *       授权方的 {@code authorizer_refresh_token}（只给一次）。</li>
 * </ol>
 * 条件装配与 {@code HttpWxPayGateway} 的写法相同（无 {@code matchIfMissing}，
 * 由对侧 stub 实现兜底默认），但默认方向相反：支付默认 http，开放平台默认 stub。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "dining.wx.component-gateway",
        havingValue = "http")
public class HttpWxComponentGateway extends BaseWxComponentGateway {

    private final ObjectMapper objectMapper;

    @Value("${dining.wx.api-host:https://api.weixin.qq.com}")
    private String host;

    @Value("${dining.wx.component-secret:}")
    private String componentSecret;

    @Value("${dining.wx.timeout-seconds:10}")
    private int timeoutSeconds;

    public HttpWxComponentGateway(
            @Value("${dining.wx.component-app-id:}") String componentAppId,
            @Value("${dining.wx.component-token:}") String token,
            @Value("${dining.wx.component-aes-key:}") String encodingAesKey,
            ObjectMapper objectMapper) {
        super(componentAppId, token, encodingAesKey);
        this.objectMapper = objectMapper;
    }

    @Override
    public AuthToken exchangeAuthToken(String authCode) {
        try {
            String accessToken = componentAccessToken();
            ObjectNode body = objectMapper.createObjectNode();
            body.put("component_appid", componentAppId());
            body.put("authorization_code", authCode);

            JsonNode resp = post("/cgi-bin/component/api_query_auth?component_access_token="
                    + accessToken, body);
            JsonNode info = resp.path("authorization_info");
            String appid = info.path("authorizer_appid").asText(null);
            String refreshToken = info.path("authorizer_refresh_token").asText(null);
            if (appid == null || appid.isBlank() || refreshToken == null || refreshToken.isBlank()) {
                throw new IllegalStateException("开放平台未返回授权令牌: " + resp);
            }
            return new AuthToken(appid, refreshToken);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("换取授权令牌失败: " + e.getMessage(), e);
        }
    }

    /* ==================== helpers ==================== */

    private String componentAccessToken() throws Exception {
        String ticket = currentTicket();
        if (ticket == null || ticket.isBlank()) {
            throw new IllegalStateException("component_verify_ticket 尚未收到（N03 推送），"
                    + "无法换取 component_access_token；票据为内存态，重启后等下一次推送自愈");
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("component_appid", componentAppId());
        body.put("component_appsecret", componentSecret);
        body.put("component_verify_ticket", ticket);

        JsonNode resp = post("/cgi-bin/component/api_component_token", body);
        String token = resp.path("component_access_token").asText(null);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("换取 component_access_token 失败: " + resp);
        }
        return token;
    }

    private JsonNode post(String path, ObjectNode body) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(host + path))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("开放平台 HTTP " + resp.statusCode());
        }
        return objectMapper.readTree(resp.body());
    }
}
