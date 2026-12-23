package com.dining.saas.module.pay.controller;

import com.dining.saas.module.pay.service.RefundNotifyService;
import com.dining.saas.module.pay.service.WxpayNotifyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信支付回调入口（接口清单 N01–N02 的公共入口）。
 *
 * <p><b>路径里必须是随机 token，不能是 merchant_id</b>（方案 8.4.3）：
 * <ul>
 *   <li>自增 ID 写进公网 URL = 告诉别人"你是第几个商户"，还能被枚举；</li>
 *   <li>而且它解决不了问题 —— 真正的难点是「解密前不知道商户号」，
 *       必须先有个东西能把商户认出来，随机串就是那个东西。</li>
 * </ul>
 *
 * <p>另外：<b>token 必须走 path 不能走 query</b>。微信回调 URL 配的是固定串，
 * 但部分代理/网关会丢 query，path 变量最稳。
 *
 * <p>本控制器下的接口<b>不走 JWT</b>（在 {@code AuthInterceptor} 白名单里），
 * 安全完全依赖验签。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class PayNotifyController {

    private final WxpayNotifyService notifyService;
    private final RefundNotifyService refundNotifyService;

    @PostMapping(path = "/pay/notify/{notifyToken}",
            consumes = MediaType.ALL_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> payNotify(
            @PathVariable String notifyToken,
            @RequestHeader(value = "Wechatpay-Serial", required = false) String serial,
            @RequestHeader(value = "Wechatpay-Signature", required = false) String signature,
            @RequestHeader(value = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "Wechatpay-Nonce", required = false) String nonce,
            @RequestBody String body) {
        return respond(notifyToken, serial, signature, timestamp, nonce, body,
                (token, headers, raw) -> {
                    WxpayNotifyService.Ack a = notifyService.handle(token, headers, raw);
                    return new AckView(a.httpStatus(), a.code(), a.message());
                });
    }

    /**
     * 退款回调（N02）。退款申请时把 {@code notify_url} 写成这个路径
     * （见 {@code RefundService}/{@code StoredValueService}），微信据此推送退款终态。
     */
    @PostMapping(path = "/pay/refund-notify/{notifyToken}",
            consumes = MediaType.ALL_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> refundNotify(
            @PathVariable String notifyToken,
            @RequestHeader(value = "Wechatpay-Serial", required = false) String serial,
            @RequestHeader(value = "Wechatpay-Signature", required = false) String signature,
            @RequestHeader(value = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "Wechatpay-Nonce", required = false) String nonce,
            @RequestBody String body) {
        return respond(notifyToken, serial, signature, timestamp, nonce, body,
                (token, headers, raw) -> {
                    RefundNotifyService.Ack a = refundNotifyService.handle(token,
                            new RefundNotifyService.NotifyHeaders(headers.serial(),
                                    headers.signature(), headers.timestamp(), headers.nonce()),
                            raw);
                    return new AckView(a.httpStatus(), a.code(), a.message());
                });
    }

    /* ==================== 公共骨架 ==================== */

    /** 两个回调服务各自定义了 Ack，这里用视图 record 归一（record 之间没有继承） */
    private record AckView(int httpStatus, String code, String message) {
    }

    private interface Handler {
        AckView handle(String token, WxpayNotifyService.NotifyHeaders h, String raw);
    }

    private ResponseEntity<Map<String, String>> respond(String notifyToken, String serial,
                                                        String signature, String timestamp,
                                                        String nonce, String body,
                                                        Handler handler) {
        // 先做一次廉价的格式校验，挡掉明显在扫接口的请求
        if (notifyToken == null || !(notifyToken.matches("[A-Za-z0-9]{16,64}")
                || notifyToken.matches("sp_[0-9a-f]{48}"))) {
            log.warn("invalid notify token format: {}", notifyToken);
            return ResponseEntity.badRequest().body(ack("FAIL", "notify_token 格式非法"));
        }
        if (serial == null || signature == null || timestamp == null || nonce == null) {
            return ResponseEntity.badRequest().body(ack("FAIL", "缺少验签请求头"));
        }

        AckView result = handler.handle(notifyToken,
                new WxpayNotifyService.NotifyHeaders(serial, signature, timestamp, nonce), body);

        return ResponseEntity.status(result.httpStatus())
                .body(ack(result.code(), result.message()));
    }

    private Map<String, String> ack(String code, String message) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        return m;
    }
}
