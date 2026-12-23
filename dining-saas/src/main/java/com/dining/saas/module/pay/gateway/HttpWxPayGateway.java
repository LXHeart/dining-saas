package com.dining.saas.module.pay.gateway;

import com.dining.saas.module.pay.crypto.WxPayRequestSigner;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 真实微信支付网关（JDK 11+ {@code HttpClient}，零新增依赖）。
 *
 * <p>目前只实现 {@code GET /v3/certificates} —— 它同时承担"验证配置"和"下载平台证书"，
 * 是开通流程里不可跳过的一步。下单/退款等接口等做到那一步时再加。
 */
/**
 * 生效条件：{@code dining.pay.gateway=http} 或<b>不配置</b>（默认走真实网关）。
 *
 * <p>两个坑，都踩过：
 * <ul>
 *   <li><b>不能用 {@code @ConditionalOnMissingBean}</b> —— 它只对自动配置类保证评估顺序，
 *       用在普通 {@code @Component} 上会出现两个实现同时注册，报 NoUniqueBeanDefinition；</li>
 *   <li><b>不能写成 {@code havingValue="stub", matchIfMissing=true}</b> ——
 *       这样在值恰好等于 stub 时<b>也成立</b>，两个实现又同时注册了。
 *       必须让两个条件互斥：一个匹配 {@code stub}，另一个匹配 {@code http}。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "dining.pay.gateway", havingValue = "http", matchIfMissing = true)
public class HttpWxPayGateway implements WxPayGateway {

    @org.springframework.beans.factory.annotation.Autowired
    private PartnerWxPayClient partner;
    @Override public String partnerPrepay(com.dining.saas.module.pay.entity.MerchantPayConfig c,JsapiOrder order){return partner.prepay(c,order);}
    @Override public RefundChannelResult partnerRefund(com.dining.saas.module.pay.entity.MerchantPayConfig c,RefundApply apply){return partner.refund(c,apply);}
    @Override public RefundChannelResult partnerQueryRefund(com.dining.saas.module.pay.entity.MerchantPayConfig c,String no){return partner.queryRefund(c,no);}

    private static final String CERT_PATH = "/v3/certificates";
    private static final String JSAPI_PATH = "/v3/pay/transactions/jsapi";
    private static final String REFUND_PATH = "/v3/refund/domestic/refunds";

    private final ObjectMapper objectMapper;
    @org.springframework.beans.factory.annotation.Autowired
    private com.dining.saas.module.pay.mapper.WxpayPlatformCertMapper certMapper;
    @org.springframework.beans.factory.annotation.Autowired
    private com.dining.saas.module.pay.service.PaymentCallbackCredentials callbackCredentials;

    @Value("${dining.pay.wxpay-host:https://api.mch.weixin.qq.com}")
    private String host;

    @Value("${dining.pay.wxpay-timeout-seconds:10}")
    private int timeoutSeconds;

    @Override
    public List<PlatformCertItem> fetchPlatformCerts(String mchId, String serialNo,
                                                     String privateKeyPem, String apiV3Key) {
        // 先在本地校验私钥能不能解析 —— 别把配置错误包装成网络错误
        WxPayRequestSigner.loadPrivateKey(privateKeyPem);

        String authorization = WxPayRequestSigner.authorization(
                mchId, serialNo, privateKeyPem, "GET", CERT_PATH, "");

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(host + CERT_PATH))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Authorization", authorization)
                .header("Accept", "application/json")
                .header("User-Agent", "dining-saas")
                .GET()
                .build();

        String body;
        int status;
        try {
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            status = resp.statusCode();
            body = resp.body();
        } catch (Exception e) {
            // 网络问题不是"配置错误"，要说清楚，否则商户会一直改配置
            throw new WxPayException("NETWORK_ERROR", "连接微信支付失败：" + e.getMessage());
        }

        if (status != 200) {
            String code = "HTTP_" + status;
            String message = body;
            try {
                JsonNode n = objectMapper.readTree(body);
                if (n.hasNonNull("code")) {
                    code = n.get("code").asText();
                }
                if (n.hasNonNull("message")) {
                    message = n.get("message").asText();
                }
            } catch (Exception ignored) {
                // 不是 JSON 就用原文，别把异常吞掉导致商户看不到原因
            }
            throw new WxPayException(code, message);
        }

        try {
            List<PlatformCertItem> out = new ArrayList<>();
            JsonNode data = objectMapper.readTree(body).path("data");
            for (JsonNode item : data) {
                JsonNode enc = item.path("encrypt_certificate");
                String pem = WxPayV3Crypto.decryptAesGcm(
                        apiV3Key,
                        enc.path("associated_data").asText("certificate"),
                        enc.path("nonce").asText(),
                        enc.path("ciphertext").asText());
                out.add(new PlatformCertItem(
                        item.path("serial_no").asText(),
                        pem,
                        parseTime(item.path("effective_time").asText(null)),
                        parseTime(item.path("expire_time").asText(null))));
            }
            if (out.isEmpty()) {
                throw new WxPayException("EMPTY_CERT", "微信未返回任何平台证书");
            }
            return out;
        } catch (WxPayException e) {
            throw e;
        } catch (Exception e) {
            // 能连上但解不开 —— 十有八九是 APIv3 密钥填错了
            throw new WxPayException("DECRYPT_ERROR",
                    "证书解密失败，多半是 APIv3 密钥填错了：" + e.getMessage());
        }
    }

    @Override
    public String jsapiPrepay(String mchId, String serialNo, String privateKeyPem, JsapiOrder order) {
        WxPayRequestSigner.loadPrivateKey(privateKeyPem);

        String body;
        try {
            com.fasterxml.jackson.databind.node.ObjectNode root = objectMapper.createObjectNode();
            root.put("appid", order.appid());
            root.put("mchid", mchId);
            root.put("description", order.description());
            root.put("out_trade_no", order.outTradeNo());
            root.put("notify_url", order.notifyUrl());
            root.putObject("amount").put("total", order.amount()).put("currency", "CNY");
            root.putObject("payer").put("openid", order.openid());
            if (order.expireAt() != null) {
                // 微信要求 RFC3339 带偏移（2018-06-08T10:34:56+08:00）；expireAt 是无时区的
                // LocalDateTime（与库内时间同源），直接用 XXX 格式化会抛
                // Unsupported field: OffsetSeconds —— 必须先挂上时区（CR23-001）。
                // 前后端处处按系统时区解释 LocalDateTime（见 PaymentService/储值过期毫秒换算），这里同口径
                root.put("time_expire",
                        order.expireAt().atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")));
            }
            body = objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new WxPayException("PARAM_ERROR", "下单报文构造失败：" + e.getMessage());
        }

        String authorization = WxPayRequestSigner.authorization(
                mchId, serialNo, privateKeyPem, "POST", JSAPI_PATH, body);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(host + JSAPI_PATH))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "dining-saas")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        String respBody;
        int status;
        try {
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            status = resp.statusCode();
            respBody = resp.body();
        } catch (Exception e) {
            throw new WxPayException("NETWORK_ERROR", "连接微信支付失败：" + e.getMessage());
        }

        if (status != 200) {
            String code = "HTTP_" + status;
            String message = respBody;
            try {
                JsonNode n = objectMapper.readTree(respBody);
                if (n.hasNonNull("code")) {
                    code = n.get("code").asText();
                }
                if (n.hasNonNull("message")) {
                    message = n.get("message").asText();
                }
            } catch (Exception ignored) {
                // 保留原文，让商户能看到真实原因
            }
            throw new WxPayException(code, message);
        }

        try {
            String prepayId = objectMapper.readTree(respBody).path("prepay_id").asText(null);
            if (prepayId == null || prepayId.isBlank()) {
                throw new WxPayException("NO_PREPAY_ID", "微信未返回 prepay_id");
            }
            return prepayId;
        } catch (WxPayException e) {
            throw e;
        } catch (Exception e) {
            throw new WxPayException("PARSE_ERROR", "解析下单结果失败：" + e.getMessage());
        }
    }

    @Override
    public RefundChannelResult refund(String mchId, String serialNo, String privateKeyPem, RefundApply apply) {
        var root = objectMapper.createObjectNode();
        root.put("out_trade_no", apply.paymentNo()); root.put("out_refund_no", apply.outRefundNo());
        if (apply.reason() != null) root.put("reason", apply.reason());
        if (apply.notifyUrl() != null) root.put("notify_url", apply.notifyUrl());
        root.putObject("amount").put("refund", apply.refund()).put("total", apply.total()).put("currency", "CNY");
        return refundRequest(mchId, serialNo, privateKeyPem, "POST", REFUND_PATH, root.toString(), RefundChannelResult.Source.APPLY, apply.outRefundNo());
    }

    @Override
    public RefundChannelResult queryRefund(String mchId, String serialNo, String privateKeyPem, String outRefundNo) {
        if (outRefundNo == null || !outRefundNo.matches("[A-Za-z0-9_-]{1,64}"))
            throw new WxPayException("PARAM_ERROR", "退款单号非法");
        return refundRequest(mchId, serialNo, privateKeyPem, "GET", REFUND_PATH + "/" + outRefundNo, "", RefundChannelResult.Source.QUERY, outRefundNo);
    }

    private RefundChannelResult refundRequest(String mchId, String serial, String key, String method,
                                              String path, String body, RefundChannelResult.Source source, String outRefundNo) {
        String authorization = WxPayRequestSigner.authorization(mchId, serial, key, method, path, body);
        var builder = HttpRequest.newBuilder(URI.create(host + path)).timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Authorization", authorization).header("Accept", "application/json")
                .header("Content-Type", "application/json").header("User-Agent", "dining-saas");
        HttpRequest request = "GET".equals(method) ? builder.GET().build()
                : builder.POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> response;
        try {
            response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(timeoutSeconds)).build()
                    .send(request, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) { throw new WxPayException("NETWORK_ERROR", "微信退款请求结果未知", null, false, source, mchId, outRefundNo); }
        try { verifyRefundResponse(response); }
        catch (WxPayException e) { throw new WxPayException(e.getCode(), e.getMessage(), response.statusCode(), false, source, mchId, outRefundNo); }
        try {
            JsonNode n = objectMapper.readTree(response.body());
            if (response.statusCode() != 200) {
                String code = n.path("code").asText("HTTP_" + response.statusCode());
                throw new WxPayException(code, "微信退款返回 " + code, response.statusCode(), true, source, mchId, outRefundNo);
            }
            return RefundChannelResult.parse(n, mchId, source);
        } catch (WxPayException e) { throw e; }
        catch (Exception e) { throw new WxPayException("PARSE_ERROR", "退款结果不可读", response.statusCode(), true, source, mchId, outRefundNo); }
    }

    private void verifyRefundResponse(HttpResponse<String> response) {
        try {
            String serial = response.headers().firstValue("Wechatpay-Serial").orElseThrow();
            String timestamp = response.headers().firstValue("Wechatpay-Timestamp").orElseThrow();
            String nonce = response.headers().firstValue("Wechatpay-Nonce").orElseThrow();
            String signature = response.headers().firstValue("Wechatpay-Signature").orElseThrow();
            var cert = certMapper.findBySerial(serial);
            long seconds = Long.parseLong(timestamp);
            if (seconds < java.time.Instant.now().getEpochSecond() - 300 || seconds > java.time.Instant.now().getEpochSecond() + 300
                    || !callbackCredentials.validAt(cert, timestamp)
                    || !WxPayV3Crypto.verifyRsa(WxPayV3Crypto.parsePem(cert.getCertPem()), signature, timestamp, nonce, response.body()))
                throw new IllegalArgumentException("invalid signature");
        } catch (RuntimeException e) { throw new WxPayException("SIGNATURE_ERROR", "微信退款应答验签失败，结果待核对"); }
    }

    private LocalDateTime parseTime(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.replace("+08:00", ""), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (Exception e) {
            return null;
        }
    }
}
