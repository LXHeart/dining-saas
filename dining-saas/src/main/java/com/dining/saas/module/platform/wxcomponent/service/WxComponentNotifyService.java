package com.dining.saas.module.platform.wxcomponent.service;

import com.dining.saas.module.merchant.service.OpeningAcceptanceTicketObserver;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.platform.wxcomponent.gateway.WxComponentGateway;
import com.dining.saas.module.platform.wxcomponent.mapper.WxComponentAuthMapper;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 第三方平台回调处理（接口清单 N03–N05）。
 *
 * <p>这三个入口都<b>没有租户上下文</b>：推送方是微信开放平台，定位商户
 * 只能靠报文里的 {@code appid}（全局唯一索引 {@code uk_appid} 精确反查）。
 * {@code @SkipTenant} 落在 platform 包下 —— 这正是 GuardTest 批准的平台层位置，
 * 每条跳过租户的语句都带着自己的显式条件，没有全表操作。
 *
 * <p>安全模型与支付回调一致：<b>验签是唯一凭证</b>（SHA1 字典序验签 + AES-256-CBC 解密），
 * 验签不过的推送一律拒绝。解密时还要校验 receiveid（在
 * {@code WxComponentCrypto#decrypt} 里）—— 防止别家开放平台的推送被重放到这里。
 *
 * <p>三个事件各自的落点：
 * <ul>
 *   <li><b>N03 {@code POST /wx/component/notify}</b>：{@code component_verify_ticket}
 *       每 10 分钟推一次，存入网关（换 {@code component_access_token} 的原料）；</li>
 *   <li><b>N04 {@code GET /wx/auth/callback}</b>：商户扫码授权回跳，拿
 *       {@code auth_code} 换 {@code authorizer_refresh_token}（只给一次，立即加密落库）；</li>
 *   <li><b>N05 {@code POST /wx/auth/callback}</b>：授权事件推送 ——
 *       {@code authorized}/{@code updateauthorization} 换令牌落库、
 *       {@code unauthorized} 置授权失效。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WxComponentNotifyService {

    private final WxComponentGateway gateway;
    private final WxComponentAuthMapper authMapper;
    private final SecretCipher secretCipher;
    @Autowired(required = false)
    private OpeningAcceptanceTicketObserver ticketObserver;

    /** 处理结果：HTTP 状态 + 应答体（回调不走业务信封） */
    public record EventResult(int httpStatus, String body) {
        public static EventResult ok() {
            return new EventResult(200, "success");
        }

        public static EventResult bad(int status, String msg) {
            return new EventResult(status, msg);
        }
    }

    /* ==================== N03 / N05：加密事件推送 ==================== */

    /**
     * 处理加密推送（N03 票据推送、N05 授权事件，报文格式相同）。
     *
     * <p>{@code @SkipTenant} 挂在入口方法上：验签解密本身不碰库，
     * 真正需要跳过租户的是里面的按 appid 落库（无租户上下文可用）。
     *
     * @param msgSignature query 参数 {@code msg_signature}
     * @param body         XML 报文，形如 {@code <xml><Encrypt>…</Encrypt></xml>}
     */
    @SkipTenant("第三方平台回调：推送无租户上下文，落库按 appid 全局唯一索引定位")
    public EventResult handleEncryptedEvent(String msgSignature, String timestamp,
                                            String nonce, String body) {
        String encrypt = xmlField(body, "Encrypt");
        if (encrypt == null || encrypt.isBlank()) {
            log.warn("component push without Encrypt field");
            return EventResult.bad(400, "fail: 报文缺少 Encrypt");
        }
        if (!gateway.verifySignature(msgSignature, timestamp, nonce, encrypt)) {
            log.warn("component push signature verify failed");
            return EventResult.bad(401, "fail: 验签失败");
        }

        String plainXml;
        try {
            plainXml = gateway.decryptMessage(encrypt);
        } catch (Exception e) {
            log.warn("component push decrypt failed");
            return EventResult.bad(500, "fail: 解密失败");
        }

        Map<String, String> f = xmlFields(plainXml);
        String infoType = f.get("InfoType");
        if (OpeningAcceptanceTicketObserver.EVENT.equals(infoType)) {
            if (ticketObserver != null) {
                ticketObserver.observe(gateway, f.get("ObservationId"), f.get("ComponentVerifyTicket"));
            }
            return EventResult.ok();
        }
        log.info("component event: type={}, authorizer={}", infoType, f.get("AuthorizerAppid"));

        if (infoType == null) {
            return EventResult.ok();   // 认不出的消息也应答 success，止住微信的重推
        }
        switch (infoType) {
            case "component_verify_ticket" -> {
                // N03：票据是换 component_access_token 的原料，缺失时换令牌会显式失败
                String ticket = f.get("ComponentVerifyTicket");
                if (ticket != null && !ticket.isBlank()) {
                    gateway.saveTicket(ticket);
                }
            }
            case "authorized", "updateauthorization" -> {
                // 代授权场景（无扫码回跳）：授权码在推送里，与 N04 同一条换令牌链路。
                // 换令牌失败只记日志仍应答 success —— 授权码 10 分钟过期，
                // 重推也换不回来，正确姿势是让商户重新授权（fail_reason 可从日志追）
                try {
                    saveAuthTokenByCode(f.get("AuthorizationCode"));
                } catch (Exception e) {
                    log.error("exchange auth token from event failed, appid={}",
                            f.get("AuthorizerAppid"), e);
                }
            }
            case "unauthorized" -> {
                // 商户在小程序后台解除了授权：token 立即失效，代开发功能对这家停摆
                String appid = f.get("AuthorizerAppid");
                if (appid != null && authMapper.markUnauthorized(appid) == 0) {
                    log.warn("unauthorized push for unknown appid: {}", appid);
                }
            }
            default -> log.info("ignored component event type: {}", infoType);
        }
        return EventResult.ok();
    }

    /* ==================== N04：授权回跳 ==================== */

    /**
     * 商户扫码授权后的回跳（GET）。{@code auth_code} 只在回跳参数里出现一次，
     * 换到的 {@code authorizer_refresh_token} 更是只给一次 —— 必须当场落库。
     */
    @SkipTenant("授权回调：此刻只有 appid 可定位商户（uk_appid 全局唯一索引）")
    public EventResult handleAuthCallback(String authCode, String expiresIn) {
        if (authCode == null || authCode.isBlank()) {
            return EventResult.bad(400, "缺少 auth_code，请从授权页重新进入");
        }
        try {
            int saved = saveAuthTokenByCode(authCode);
            if (saved == 0) {
                return EventResult.bad(404,
                        "授权成功，但该小程序未登记到任何商户，请先在商户后台绑定 appid");
            }
            return EventResult.ok();
        } catch (Exception e) {
            log.error("auth callback failed, authCode={}", authCode, e);
            return EventResult.bad(500, "换取授权令牌失败：" + e.getMessage());
        }
    }

    /* ==================== helpers ==================== */

    /**
     * 换令牌并落库（单条原子 UPDATE，无需事务包裹；换令牌是外部调用，
     * 包进事务反而会把网络耗时算进持锁时间）。返回影响行数：0 = 该 appid 未登记。
     */
    private int saveAuthTokenByCode(String authCode) {
        if (authCode == null || authCode.isBlank()) {
            log.warn("authorized event without AuthorizationCode");
            return 0;
        }
        WxComponentGateway.AuthToken t = gateway.exchangeAuthToken(authCode);
        byte[] tokenEnc = secretCipher.encryptString(t.authorizerRefreshToken());
        int n = authMapper.saveAuthToken(t.appid(), tokenEnc);
        if (n == 0) {
            log.warn("authorized appid not registered to any merchant: {}", t.appid());
        } else {
            log.info("miniapp authorized: appid={}", t.appid());
        }
        return n;
    }

    /* ==================== XML 解析（防 XXE） ==================== */

    private String xmlField(String xml, String tag) {
        return xmlFields(xml).get(tag);
    }

    private Map<String, String> xmlFields(String xml) {
        Map<String, String> out = new HashMap<>();
        if (xml == null || xml.isBlank()) {
            return out;
        }
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            // 回调是外部输入：禁 DTD 与外部实体，防 XXE
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = dbf.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            var doc = builder.parse(new InputSource(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));
            var children = doc.getDocumentElement().getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                var n = children.item(i);
                if (n.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE) {
                    out.put(n.getNodeName(), n.getTextContent());
                }
            }
        } catch (Exception e) {
            log.warn("component push XML parse failed");
        }
        return out;
    }
}
