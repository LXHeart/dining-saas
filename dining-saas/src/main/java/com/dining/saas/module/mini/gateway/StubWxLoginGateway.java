package com.dining.saas.module.mini.gateway;

import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 测试用的假登录网关（{@code dining.mini.gateway} 未配置或配 {@code stub} 时启用）。
 *
 * <p><b>为什么要有它</b>：登录注册、code 失效、刷新踢下线这些分支
 * 如果只能靠真调微信来测，那就永远没人测（参考 {@code StubWxPayGateway}）。
 *
 * <p>它不会"一律成功"，也不会随机：
 * <ol>
 *   <li>{@link #FAIL_CODE} 按真实微信那样抛 {@code WxLoginException}，覆盖失败分支；</li>
 *   <li>openid 由 {@code sha256(appid:code)} 派生 —— <b>同一 code 永远换出同一 openid</b>，
 *       测试可以稳定复现"老会员再登录"；code 以 {@code union-} 开头时额外返回 unionid，
 *       覆盖"unionid 若返回则入库"的规则；</li>
 *   <li>手机号约定：{@code pc_13800006299} 直接给出 13800006299，
 *       其余合法 code 返回固定号 13800006299。</li>
 * </ol>
 */
@Slf4j
public class StubWxLoginGateway implements WxLoginGateway {

    /** 约定的失败 code，用于测试错误分支（对应微信 40029/40163） */
    public static final String FAIL_CODE = "stub-fail-code";

    /** 未指定手机号时 stub 返回的固定号码 */
    public static final String DEFAULT_PHONE = "13800006299";

    @Override
    public Session code2Session(AppCredential app, String code) {
        String appid = app == null ? null : app.appid();
        if (code == null || code.isBlank()) {
            throw new WxLoginException("PARAM_ERROR", "code 不能为空");
        }
        if (FAIL_CODE.equals(code)) {
            throw new WxLoginException("40029", "code 无效或已被使用");
        }
        String seed = (appid == null ? "" : appid) + ":" + code;
        String hash = sha256Hex(seed);
        String openid = "o" + hash.substring(0, 24);
        // 覆盖"unionid 若返回则入库"：code 以 union- 开头时模拟已绑定开放平台
        String unionid = code.startsWith("union-") ? "u" + sha256Hex(seed).substring(24, 40) : null;
        log.info("stub code2Session: appid={}, openid={}", appid, openid);
        return new Session(openid, unionid);
    }

    @Override
    public String getPhoneNumber(AppCredential app, String code) {
        if (code == null || code.isBlank()) {
            throw new WxLoginException("PARAM_ERROR", "phoneCode 不能为空");
        }
        if (FAIL_CODE.equals(code)) {
            throw new WxLoginException("40029", "code 已被使用");
        }
        if (code.startsWith("pc_") && code.length() == "pc_".length() + 11) {
            return code.substring(3);
        }
        log.info("stub getPhoneNumber: appid={}", app == null ? null : app.appid());
        return DEFAULT_PHONE;
    }

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
