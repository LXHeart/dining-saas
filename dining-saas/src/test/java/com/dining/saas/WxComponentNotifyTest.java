package com.dining.saas;

import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.platform.wxcomponent.crypto.WxComponentCrypto;
import com.dining.saas.module.platform.wxcomponent.gateway.StubWxComponentGateway;
import com.dining.saas.module.platform.wxcomponent.gateway.WxComponentGateway;
import com.dining.saas.module.platform.wxcomponent.service.WxComponentNotifyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第三方平台回调（N03–N05）—— 验签 / 票据落存 / 授权令牌交换落库。
 *
 * <p>三个入口都没有登录态，<b>验签是唯一凭证</b>：SHA1 字典序签名 + AES-256-CBC
 * 解密，全部用真实算法构造报文（密钥在测试属性里给出，stub 网关不依赖真实网络）。
 *
 * <p>authorizer_refresh_token 是全库最敏感的凭证（只给一次）：
 * 换到后必须立即加密落库、且任何查询都不把它带进内存 ——
 * {@code merchant_miniapp} 的读取方（mini 模块）刻意不映射这一列。
 *
 * <p><b>夹具隔离</b>：本套件注册的授权方 appid 每个 JVM 运行唯一（后缀取纳秒时间戳），
 * 不与 E2E 种子预留行（.e2e/stack/seed-platform.sql 的 uk_appid='wx-stub-authorizer'，
 * id 991111，N04 小程序占位硬条件）撞键；配套用本类内 @Primary stub 网关替身把
 * 换令牌应答的 authorizer appid 指向同一唯一值（main stub 固定返回
 * {@code StubWxComponentGateway.STUB_AUTHORIZER_APPID}）。验签/解密仍是真实算法。
 */
@SpringBootTest(properties = {
        "dining.wx.component-app-id=wx-component-test",
        "dining.wx.component-token=test-token-01",
        // 43 位 EncodingAESKey（补 = 后 Base64 解出 32 字节 AES key）
        "dining.wx.component-aes-key=abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG"
})
@Import(WxComponentNotifyTest.IsolatedStubGatewayConfig.class)
@DisplayName("第三方平台回调（验签 / 票据 / 授权令牌 / 解除授权）")
class WxComponentNotifyTest {

    private static final String MERCHANT_NO = "T0011";
    private static final String COMPONENT_APPID = "wx-component-test";
    private static final String TOKEN = "test-token-01";
    private static final String AES_KEY = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG";
    /** 每 JVM 运行唯一：避开种子库 uk_appid 预留行（wx-stub-authorizer, id 991111），也对本套件
     *  历史崩溃残留免疫；同一运行内 7 个用例共享同一常量。 */
    private static final String AUTHORIZER_APPID =
            "wx-stub-authorizer-" + Long.toHexString(java.lang.System.nanoTime() & 0xffffffffffffL);

    private static final long MINIAPP_ID = 84001L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private WxComponentGateway gateway;
    @Autowired
    private WxComponentNotifyService notifyService;
    @Autowired
    private SecretCipher secretCipher;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        com.dining.saas.tenant.TenantContext.clear();
        com.dining.saas.security.UserContext.clear();
        // gateway 是单例 bean，票据会跨用例残留 —— 每个用例从干净状态开始
        gateway.saveTicket(null);

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '开放平台回调测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // 幂等预清理：仅清本运行唯一 appid 的历史残留（不触种子行），再插本用侧行
        jdbc.update("DELETE FROM merchant_miniapp WHERE appid = ?", AUTHORIZER_APPID);
        jdbc.update("INSERT INTO merchant_miniapp (id, merchant_id, appid, refresh_token_enc, auth_status)"
                        + " VALUES (?,?,?,?,0)",
                MINIAPP_ID, merchantId, AUTHORIZER_APPID, new byte[]{1});
    }

    @AfterEach
    void tearDown() {
        com.dining.saas.tenant.TenantContext.clear();
        com.dining.saas.security.UserContext.clear();
        jdbc.update("DELETE FROM merchant_miniapp WHERE id = ?", MINIAPP_ID);
        jdbc.update("DELETE FROM merchant_miniapp WHERE appid = ?", AUTHORIZER_APPID);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /**
     * stub 网关替身：换令牌应答的 authorizer appid 指向本运行唯一 {@link #AUTHORIZER_APPID}。
     * main 的 {@link StubWxComponentGateway} 固定返回 wx-stub-authorizer（E2E 种子预留值），
     * 在共享种子库上与本套件登记行撞 uk_appid —— 只在测试树内替换出网应答值，
     * 验签/解密/票据仍走真实算法与原 stub 逻辑。
     */
    @TestConfiguration
    static class IsolatedStubGatewayConfig {
        @Bean
        @Primary
        WxComponentGateway isolatedStubGateway(
                @Value("${dining.wx.component-app-id}") String componentAppId,
                @Value("${dining.wx.component-token}") String token,
                @Value("${dining.wx.component-aes-key}") String encodingAesKey) {
            return new StubWxComponentGateway(componentAppId, token, encodingAesKey) {
                @Override
                public WxComponentGateway.AuthToken exchangeAuthToken(String authCode) {
                    WxComponentGateway.AuthToken stub = super.exchangeAuthToken(authCode);
                    return new WxComponentGateway.AuthToken(AUTHORIZER_APPID, stub.authorizerRefreshToken());
                }
            };
        }
    }

    /* ==================== N03 票据推送 ==================== */

    @Test
    @DisplayName("component_verify_ticket 推送：验签解密通过后票据落存（换令牌的原料）")
    void ticketPushStored() {
        String ticket = "ticket@@@eXlKZUtJQm9LdQ2RSUNBQVBGSDEyMzQ1";
        String plain = "<xml><AppId>" + COMPONENT_APPID + "</AppId>"
                + "<CreateTime>" + ts() + "</CreateTime>"
                + "<InfoType>component_verify_ticket</InfoType>"
                + "<ComponentVerifyTicket>" + ticket + "</ComponentVerifyTicket></xml>";

        WxComponentNotifyService.EventResult r = push(plain, true);

        assertEquals(200, r.httpStatus(), r.body());
        assertEquals("success", r.body(), "微信只认明文 success，收到别的会一直重推");
        assertEquals(ticket, gateway.currentTicket(), "票据必须可读取（换 component_access_token 用）");
    }

    @Test
    @DisplayName("验签失败必须拒绝 —— 这三个入口没有登录态，验签是唯一凭证")
    void badSignatureRejected() {
        String plain = "<xml><AppId>" + COMPONENT_APPID + "</AppId>"
                + "<InfoType>component_verify_ticket</InfoType>"
                + "<ComponentVerifyTicket>ticket@@@bad</ComponentVerifyTicket></xml>";

        WxComponentNotifyService.EventResult r = push(plain, false);

        assertEquals(401, r.httpStatus());
        assertTrue(r.body().contains("验签失败"));
        assertNull(gateway.currentTicket(), "验签不过的推送一个字节都不能采信");
    }

    @Test
    @DisplayName("密钥不对（解密失败）必须 5xx —— 让微信重推，票据不能落错")
    void decryptFailureRejected() {
        // 用另一把 43 位 AES key 加密：验签（token 层）可通过，但解密层必须拦下
        String plain = "<xml><AppId>" + COMPONENT_APPID + "</AppId>"
                + "<InfoType>component_verify_ticket</InfoType>"
                + "<ComponentVerifyTicket>ticket@@@wrongkey</ComponentVerifyTicket></xml>";
        String foreignEncrypt = WxComponentCrypto.encrypt(
                "0123456789012345678901234567890123456789012", plain, COMPONENT_APPID);
        String sig = WxComponentCrypto.signature(TOKEN, ts(), "nonce-01", foreignEncrypt);

        WxComponentNotifyService.EventResult r = notifyService.handleEncryptedEvent(
                sig, ts(), "nonce-01", wrap(foreignEncrypt));

        assertEquals(500, r.httpStatus());
        assertNull(gateway.currentTicket());
    }

    /* ==================== N04 授权回跳 ==================== */

    @Test
    @DisplayName("授权回跳：auth_code 换令牌成功 → 加密落库、置已授权")
    void authCallbackStoresEncryptedToken() {
        WxComponentNotifyService.EventResult r = notifyService.handleAuthCallback(
                "auth-code-1", "600");

        assertEquals(200, r.httpStatus(), r.body());

        Integer authStatus = jdbc.queryForObject(
                "SELECT auth_status FROM merchant_miniapp WHERE id = ?",
                Integer.class, MINIAPP_ID);
        assertEquals(1, authStatus, "授权成功必须置 auth_status=1");

        byte[] enc = jdbc.queryForObject(
                "SELECT refresh_token_enc FROM merchant_miniapp WHERE id = ?",
                byte[].class, MINIAPP_ID);
        assertNotNull(enc, "refresh_token 必须落库 —— 只给一次，丢了只能重新授权");
        assertEquals("stub-refresh-token-auth-code-1",
                secretCipher.decryptToString(enc), "落库必须是密文可逆出原值");
    }

    @Test
    @DisplayName("授权回跳但 appid 未登记任何商户 → 404 提示先绑定，不静默丢弃")
    void authCallbackUnknownAppid() {
        jdbc.update("DELETE FROM merchant_miniapp WHERE id = ?", MINIAPP_ID);

        WxComponentNotifyService.EventResult r = notifyService.handleAuthCallback(
                "auth-code-2", "600");

        assertEquals(404, r.httpStatus());
        assertTrue(r.body().contains("绑定"), "提示要告诉商户下一步做什么");
    }

    /* ==================== N05 授权事件 ==================== */

    @Test
    @DisplayName("unauthorized 事件 → 授权失效（auth_status=2），代开发功能对这家停摆")
    void unauthorizedEventMarksInvalid() {
        jdbc.update("UPDATE merchant_miniapp SET auth_status = 1 WHERE id = ?", MINIAPP_ID);

        String plain = "<xml><AppId>" + COMPONENT_APPID + "</AppId>"
                + "<CreateTime>" + ts() + "</CreateTime>"
                + "<InfoType>unauthorized</InfoType>"
                + "<AuthorizerAppid>" + AUTHORIZER_APPID + "</AuthorizerAppid></xml>";

        WxComponentNotifyService.EventResult r = push(plain, true);

        assertEquals(200, r.httpStatus());
        Integer authStatus = jdbc.queryForObject(
                "SELECT auth_status FROM merchant_miniapp WHERE id = ?",
                Integer.class, MINIAPP_ID);
        assertEquals(2, authStatus);
    }

    @Test
    @DisplayName("authorized 事件（代授权，无扫码回跳）→ 与 N04 同一条换令牌链路")
    void authorizedEventExchangesToken() {
        String plain = "<xml><AppId>" + COMPONENT_APPID + "</AppId>"
                + "<CreateTime>" + ts() + "</CreateTime>"
                + "<InfoType>authorized</InfoType>"
                + "<AuthorizerAppid>" + AUTHORIZER_APPID + "</AuthorizerAppid>"
                + "<AuthorizationCode>auth-code-from-event</AuthorizationCode></xml>";

        WxComponentNotifyService.EventResult r = push(plain, true);

        assertEquals(200, r.httpStatus(), r.body());
        Integer authStatus = jdbc.queryForObject(
                "SELECT auth_status FROM merchant_miniapp WHERE id = ?",
                Integer.class, MINIAPP_ID);
        assertEquals(1, authStatus);
        byte[] enc = jdbc.queryForObject(
                "SELECT refresh_token_enc FROM merchant_miniapp WHERE id = ?",
                byte[].class, MINIAPP_ID);
        assertEquals("stub-refresh-token-auth-code-from-event",
                secretCipher.decryptToString(enc));
    }

    /* ==================== helpers ==================== */

    /** 构造一条完整的加密推送并调 service（goodSig=false 时故意给错签名） */
    private WxComponentNotifyService.EventResult push(String plainXml, boolean goodSig) {
        String encrypt = WxComponentCrypto.encrypt(AES_KEY, plainXml, COMPONENT_APPID);
        String sig = goodSig
                ? WxComponentCrypto.signature(TOKEN, ts(), "nonce-01", encrypt)
                : "0000000000000000000000000000000000000000";
        return notifyService.handleEncryptedEvent(
                sig, ts(), "nonce-01", wrap(encrypt));
    }

    /** 验签带 ±300s 时间窗（防重放），固定时间戳会超窗 —— 一律取当前秒 */
    private String ts() {
        return String.valueOf(java.time.Instant.now().getEpochSecond());
    }

    private String wrap(String encrypt) {
        return "<xml><ToUserName><![CDATA[" + COMPONENT_APPID + "]]></ToUserName>"
                + "<Encrypt><![CDATA[" + encrypt + "]]></Encrypt></xml>";
    }
}
