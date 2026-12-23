package com.dining.saas.module.platform.wxcomponent.controller;

import com.dining.saas.module.platform.wxcomponent.service.WxComponentNotifyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第三方平台回调入口（接口清单 N03–N05，路径前缀 {@code /wx/**}）。
 *
 * <p>与支付回调（{@code /pay/**}）一样<b>不走 JWT</b>（在
 * {@code AuthInterceptor} 白名单里），安全依赖开放平台消息验签：
 * {@code msg_signature = SHA1(sort(token, timestamp, nonce, encrypt))}，
 * 验不过的一律 401 —— 这三个路径没有登录态，验签是唯一防线。
 *
 * <p>应答是纯文本 {@code success}（不是业务信封）：微信只认这个串，
 * 收不到会按指数退避重推，所以能落地的处理尽量幂等、暂处理不了的也应答 success 并留日志。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class WxComponentNotifyController {

    private final WxComponentNotifyService notifyService;

    /**
     * N03：{@code component_verify_ticket} 推送（每 10 分钟一次）。
     * 这是换取 {@code component_access_token} 的原料，收不到它，
     * 平台侧所有主动调用（换令牌、代发布…）都无法发起。
     */
    @PostMapping(path = "/wx/component/notify",
            consumes = MediaType.ALL_VALUE,
            produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> componentNotify(
            @RequestParam(value = "msg_signature", required = false) String msgSignature,
            @RequestParam(value = "timestamp", required = false) String timestamp,
            @RequestParam(value = "nonce", required = false) String nonce,
            @RequestBody(required = false) String body) {
        return respond(notifyService.handleEncryptedEvent(msgSignature, timestamp, nonce, body));
    }

    /**
     * N04：商户扫码授权后的回跳（微信侧 302 到这里）。
     * 浏览器直接访问，应答保持可读文本。
     */
    @GetMapping(path = "/wx/auth/callback", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> authCallback(
            @RequestParam(value = "auth_code", required = false) String authCode,
            @RequestParam(value = "expires_in", required = false) String expiresIn) {
        return respond(notifyService.handleAuthCallback(authCode, expiresIn));
    }

    /**
     * N05：授权事件接收（authorized / updateauthorization / unauthorized / 票据兜底），
     * 报文格式与 N03 相同（消息加解密）。
     */
    @PostMapping(path = "/wx/auth/callback",
            consumes = MediaType.ALL_VALUE,
            produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> authEvent(
            @RequestParam(value = "msg_signature", required = false) String msgSignature,
            @RequestParam(value = "timestamp", required = false) String timestamp,
            @RequestParam(value = "nonce", required = false) String nonce,
            @RequestBody(required = false) String body) {
        return respond(notifyService.handleEncryptedEvent(msgSignature, timestamp, nonce, body));
    }

    private ResponseEntity<String> respond(WxComponentNotifyService.EventResult r) {
        return ResponseEntity.status(r.httpStatus()).body(r.body());
    }
}
