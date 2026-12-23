package com.dining.saas;

import com.dining.saas.config.ProdConfigGuard;
import com.dining.saas.config.ProductionDatabaseTls;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 生产配置守卫（R16）—— 纯单元测试，不连库不联网：
 *
 * <ol>
 *   <li>非 prod profile 不设卡（开发/测试不受影响）；</li>
 *   <li>prod + 开发默认值（内置 JWT 密钥 / 内置主密钥 / yourdomain 占位 /
 *       stub 登录网关 / stub 支付网关 / stub 小程序码网关）→ 启动失败，
 *       且失败信息列出键名但<b>不回显值</b>；</li>
 *   <li>prod + qrcode.gateway=http 但 material-page 缺配置/空 → 拒启（AD-10，
 *       第 7 项条件守卫；gateway 非 http 时不绑定该键）；</li>
 *   <li>prod + 全部合规值 → 通过。</li>
 * </ol>
 */
@DisplayName("生产配置守卫（空配置/开发默认值必须拒启）")
class ProdConfigGuardTest {

    private final MockEnvironment env = new MockEnvironment();

    private ProdConfigGuard guard() {
        return new ProdConfigGuard(env);
    }

    @Test void productionModeRequiresProdAndUnknownModesFailClosed() {
        env.setProperty("dining.opening.authorization-mode", "production");
        assertThrows(IllegalStateException.class, () -> guard().run(null));
        env.setProperty("dining.opening.authorization-mode", "typo");
        assertThrows(IllegalStateException.class, () -> guard().run(null));
        assertThrows(IllegalStateException.class, () -> guard().requireProductionConfiguration());
    }

    @Test void missingOrUnknownPayGatewayCannotPassProductionGuard() {
        env.setActiveProfiles("prod");
        for (String gateway : new String[]{"", "other", "stub"}) {
            env.setProperty("dining.pay.gateway", gateway);
            var error=assertThrows(IllegalStateException.class, () -> guard().run(null));
            assertTrue(error.getMessage().contains("dining.pay.gateway"));
        }
    }

    @Test
    @DisplayName("dev profile：开发默认值不设卡")
    void devProfileSkipsChecks() {
        env.setActiveProfiles("dev");
        env.setProperty("dining.jwt.secret", "change-me-please-32bytes-at-least-xxxxxxxx");
        env.setProperty("dining.pay.master-key", "vhCl04PTdGaBwCcBbGTnWdT0tabWRaYrTXPBnk9QoHA=");
        env.setProperty("dining.pay.public-base-url", "https://api.yourdomain.com");
        assertDoesNotThrow(() -> guard().run(null));
    }

    @Test
    @DisplayName("prod + 全部开发默认值：启动失败，逐项点名且不泄露值")
    void prodWithDevDefaultsFails() {
        env.setActiveProfiles("prod");
        env.setProperty("dining.mini.gateway", "stub");
        env.setProperty("dining.pay.gateway", "stub");
        env.setProperty("dining.qrcode.gateway", "stub");
        env.setProperty("dining.jwt.secret", "change-me-please-32bytes-at-least-xxxxxxxx");
        env.setProperty("dining.pay.master-key", "vhCl04PTdGaBwCcBbGTnWdT0tabWRaYrTXPBnk9QoHA=");
        env.setProperty("dining.pay.public-base-url", "https://api.yourdomain.com");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> guard().run(null));
        String msg = e.getMessage();
        assertTrue(msg.contains("dining.mini.gateway"), "要指明 stub 登录网关: " + msg);
        assertTrue(msg.contains("dining.pay.gateway"), "要指明 stub 支付网关: " + msg);
        assertTrue(msg.contains("dining.qrcode.gateway"), "要指明 stub 小程序码网关: " + msg);
        assertTrue(msg.contains("dining.jwt.secret"));
        assertTrue(msg.contains("dining.pay.master-key"));
        assertTrue(msg.contains("dining.pay.public-base-url"));
        // 报告不复制密钥内容
        assertFalse(msg.contains("change-me-please"));
        assertFalse(msg.contains("vhCl04PTd"));
    }

    @Test
    @DisplayName("prod + 缺配置（空值）：同样拒启")
    void prodWithMissingValuesFails() {
        env.setActiveProfiles("prod");
        env.setProperty("dining.mini.gateway", "http");
        env.setProperty("dining.pay.gateway", "http");
        // qrcode.gateway / jwt.secret / master-key / public-base-url 全缺
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> guard().run(null));
        assertTrue(e.getMessage().contains("dining.qrcode.gateway"),
                "缺配置的 stub 出码通道同样点名（假码物料风险）: " + e.getMessage());
        assertTrue(e.getMessage().contains("dining.jwt.secret"));
        assertTrue(e.getMessage().contains("dining.pay.master-key"));
        assertTrue(e.getMessage().contains("dining.pay.public-base-url"));
        // AD-10 第 7 项是条件守卫：gateway 非 http 时不绑定 material-page（失败信息聚焦根因）
        assertFalse(e.getMessage().contains("dining.qrcode.material-page"),
                "gateway 非 http 时不应点名 material-page: " + e.getMessage());
    }

    @Test
    @DisplayName("prod + qrcode.gateway=http 但 material-page 缺配置/空：拒启点名该键（AD-10）")
    void prodQrcodeHttpWithoutMaterialPageFails() {
        env.setActiveProfiles("prod");
        env.setProperty("dining.mini.gateway", "http");
        env.setProperty("dining.pay.gateway", "http");
        env.setProperty("dining.qrcode.gateway", "http");
        env.setProperty("dining.jwt.secret",
                "prod-secret-generated-by-openssl-rand-base64-32-0000000000");
        env.setProperty("dining.pay.master-key", "bmV3LW1hc3Rlci1rZXktMzItYnl0ZXMtcHJvZDEyMw==");
        env.setProperty("dining.pay.public-base-url", "https://api.realshop.cn");
        // material-page 缺配置（prod yml 的 ${DINING_QRCODE_MATERIAL_PAGE:} 空占位同为此态）

        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> guard().run(null));
        assertTrue(missing.getMessage().contains("dining.qrcode.material-page"),
                "http 态缺入口页必须启动期点名: " + missing.getMessage());

        // 显式空串/空白同判（isBlank 口径）
        env.setProperty("dining.qrcode.material-page", "  ");
        IllegalStateException blank = assertThrows(IllegalStateException.class,
                () -> guard().run(null));
        assertTrue(blank.getMessage().contains("dining.qrcode.material-page"));
    }

    @Test
    @DisplayName("prod + 短 JWT 密钥：拒启（HMAC-SHA256 硬要求 32 字节）")
    void prodWithShortJwtSecretFails() {
        env.setActiveProfiles("prod");
        env.setProperty("dining.mini.gateway", "http");
        env.setProperty("dining.pay.gateway", "http");
        env.setProperty("dining.jwt.secret", "too-short");
        env.setProperty("dining.pay.master-key", "bmV3LW1hc3Rlci1rZXktMzItYnl0ZXMtcHJvZDEyMw==");
        env.setProperty("dining.pay.public-base-url", "https://api.realshop.cn");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> guard().run(null));
        assertTrue(e.getMessage().contains("少于 32 字节"));
    }

    @Test
    @DisplayName("prod + 全部合规：通过")
    void prodWithProperValuesPasses() {
        tlsDeclarations();
        env.setActiveProfiles("prod");
        env.setProperty("dining.mini.gateway", "http");
        env.setProperty("dining.pay.gateway", "http");
        env.setProperty("dining.order.quote-signing-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        env.setProperty("dining.wx.component-gateway", "http");
        env.setProperty("dining.qrcode.gateway", "http");
        env.setProperty("dining.qrcode.material-page", "pages/table/index"); // AD-10 第 7 项
        env.setProperty("dining.jwt.secret",
                "prod-secret-generated-by-openssl-rand-base64-32-0000000000");
        env.setProperty("dining.pay.master-key", "bmV3LW1hc3Rlci1rZXktMzItYnl0ZXMtcHJvZDEyMw==");
        env.setProperty("dining.pay.public-base-url", "https://api.realshop.cn");
        assertDoesNotThrow(() -> guard().run(null));
    }

    @Test
    @DisplayName("prod + 报价签名密钥未配置、格式非法或短于 32 字节：拒启且不回显值")
    void prodRejectsInvalidQuoteSigningKey() {
        for (String key : new String[]{"", "contains-private-value", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=="}) {
            env.setActiveProfiles("prod");
            env.setProperty("dining.order.quote-signing-key", key);
            var error = assertThrows(IllegalStateException.class, () -> guard().run(null));
            assertTrue(error.getMessage().contains("dining.order.quote-signing-key"), error.getMessage());
            assertFalse(error.getMessage().contains("contains-private-value"), "密钥不得出现在启动错误中");
        }
    }

    @Test
    @DisplayName("prod + 开放平台网关缺失、stub 或未知：拒启")
    void prodRejectsNonHttpComponentGateway() {
        for (String gateway : new String[]{"", "stub", "unexpected"}) {
            env.setActiveProfiles("prod");
            env.setProperty("dining.wx.component-gateway", gateway);
            var error = assertThrows(IllegalStateException.class, () -> guard().run(null));
            assertTrue(error.getMessage().contains("dining.wx.component-gateway"), error.getMessage());
        }
    }

    private void tlsDeclarations() {
        for (var entry : java.util.Map.of("sslMode","VERIFY_IDENTITY","allowPublicKeyRetrieval","false",
                "fallbackToSystemTrustStore","false","trustCertificateKeyStoreUrl","file:/test-only/trust.p12",
                "trustCertificateKeyStoreType","PKCS12","trustCertificateKeyStorePassword","test-only").entrySet())
            env.setProperty(ProductionDatabaseTls.PREFIX+entry.getKey(),entry.getValue());
    }

    @Test void unsafeTlsDeclarationsAreRejectedWithoutValues() {
        for (var change : java.util.Map.of("sslMode","REQUIRED","allowPublicKeyRetrieval","true",
                "fallbackToSystemTrustStore","true","trustCertificateKeyStoreUrl","https://sensitive-user:secret@host/trust",
                "trustCertificateKeyStoreType","","trustCertificateKeyStorePassword","").entrySet()) {
            tlsDeclarations();env.setProperty(ProductionDatabaseTls.PREFIX+change.getKey(),change.getValue());
            assertThrows(IllegalStateException.class,()->ProductionDatabaseTls.declaredPolicy(env));
        }
        tlsDeclarations();assertDoesNotThrow(()->ProductionDatabaseTls.declaredPolicy(env));
    }
}
