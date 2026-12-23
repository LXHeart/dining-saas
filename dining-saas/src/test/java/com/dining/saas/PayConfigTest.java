package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.pay.gateway.StubWxPayGateway;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 支付配置（PC01–PC04）—— 验证方案 8.4.1 的四条铁律真的被执行：
 *
 * <ol>
 *   <li><b>加密入库</b>：库里存的是密文，不是明文密钥；</li>
 *   <li><b>永不回显</b>：VO 里没有任何密钥字段，商户号也只露前 2 后 2；</li>
 *   <li><b>按商户隔离</b>：换一个租户上下文就查不到；</li>
 *   <li><b>改前二次验证</b>：不输密码改不动。</li>
 * </ol>
 *
 * <p>另加两条硬要求：<b>保存后必须立即验证</b>（否则"能下单但收不到款"），
 * 以及<b>有效的新旧证书按序列号并存</b>。
 */
@SpringBootTest
@DisplayName("支付配置（加密入库 / 永不回显 / 二次验证 / 保存即验证）")
class PayConfigTest {

    private static final String MERCHANT_NO = "T0004";
    private static final String PWD = "Admin@12345";
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";   // 32 位
    private static final String SERIAL = "5157F09EFDC096DE15EBE81A47057A72";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MerchantPayConfigService configService;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    private Long merchantId;
    private Long adminId;
    private String privateKeyPem;

    @BeforeEach
    void setUp() throws Exception {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '支付配置测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        TenantContext.setTenantId(merchantId);

        adminId = 88001L;
        jdbc.update("INSERT INTO admin_user (id, merchant_id, username, password_hash, is_super, status)"
                        + " VALUES (?,?,?,?,1,1)",
                adminId, merchantId, "admin", encoder.encode(PWD));

        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        privateKeyPem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";

        CurrentUser cu = new CurrentUser();
        cu.setUserId(adminId);
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.ADMIN);
        cu.setSuperAdmin(true);
        cu.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,adminId));
        UserContext.set(cu);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM wxpay_platform_cert WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config_request WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 保存即验证 ==================== */

    @Test
    @DisplayName("保存后自动验证：status=1 + 平台证书入库 + notify_url 可回显")
    void saveThenAutoVerify() {
        MerchantPayConfigService.PayConfigVO vo = configService.saveConfig(
                saveRequest("wxappid0001", "1900000109",
                        API_V3_KEY, privateKeyPem, SERIAL, PWD));

        assertEquals(1, vo.status(), "保存后应自动验证通过");
        assertNull(vo.failReason());
        assertNotNull(vo.verifiedAt());
        assertEquals("19******09", vo.mchIdMasked(), "商户号必须脱敏（只留前 2 后 2）");
        assertTrue(vo.notifyUrl().endsWith("/pay/notify/" + tokenInDb()),
                "notify_url 要能直接给商户填到微信商户平台");

        Integer certs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id = ? AND status = 1",
                Integer.class, merchantId);
        assertEquals(1, certs, "验证成功后必须把平台证书写进库 —— 回调验签要用");
    }

    @Test
    @DisplayName("验证失败要把微信的错误码原样记下来 —— 商户得拿着它去改")
    void verifyFailureKeepsWechatErrorCode() {
        MerchantPayConfigService.PayConfigVO vo = configService.saveConfig(
                saveRequest("wxappid0001",
                        StubWxPayGateway.FAIL_MCH_ID, API_V3_KEY, privateKeyPem, SERIAL, PWD));

        assertEquals(2, vo.status(), "验证失败不能置为已验证");
        assertNotNull(vo.failReason());
        assertTrue(vo.failReason().contains("APPID_MCHID_NOT_MATCH"),
                "错误码要原样回显，否则商户不知道去哪改: " + vo.failReason());

        // 失败时不能留下可用证书
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id = ? AND status = 1",
                Integer.class, merchantId).intValue());

        assertThrows(BizException.class, () -> configService.requirePayable(),
                "未验证通过的配置不允许下单");
    }

    /* ==================== 永不回显 ==================== */

    @Test
    @DisplayName("响应里绝不能出现密钥：VO 只有布尔位，库里存的是密文")
    void secretsNeverEchoed() {
        MerchantPayConfigService.PayConfigVO vo = configService.saveConfig(
                saveRequest("wxappid0001", "1900000109",
                        API_V3_KEY, privateKeyPem, SERIAL, PWD));

        String dumped = vo.toString();
        assertFalse(dumped.contains(API_V3_KEY), "APIv3 密钥不能出现在响应里");
        assertFalse(dumped.contains("BEGIN PRIVATE KEY"), "私钥不能出现在响应里");
        assertTrue(vo.apiV3KeySet() && vo.privateKeySet(), "只回显是否已配置的布尔位");

        // 库里必须是密文，不能是明文
        byte[] stored = jdbc.queryForObject(
                "SELECT api_v3_key_enc FROM merchant_pay_config WHERE merchant_id = ?",
                byte[].class, merchantId);
        assertNotNull(stored);
        String asText = new String(stored, StandardCharsets.ISO_8859_1);
        assertFalse(asText.contains(API_V3_KEY), "数据库里存的是密文，不能出现明文密钥");
    }

    /* ==================== 二次验证 ==================== */

    @Test
    @DisplayName("改支付配置必须再输一次密码 —— 这是资金级操作")
    void secondFactorRequired() {
        assertThrows(BizException.class, () -> configService.saveConfig(
                saveRequest("wxappid0001", "1900000109",
                        API_V3_KEY, privateKeyPem, SERIAL, null)),
                "不填密码必须拒绝");

        assertThrows(BizException.class, () -> configService.saveConfig(
                saveRequest("wxappid0001", "1900000109",
                        API_V3_KEY, privateKeyPem, SERIAL, "wrong-password")),
                "密码错误必须拒绝");

        // 拒绝后配置不该被写进去
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM merchant_pay_config WHERE merchant_id = ?",
                Integer.class, merchantId).intValue());
    }

    /* ==================== 参数校验 ==================== */

    @Test
    @DisplayName("APIv3 密钥必须是 32 位 —— 少了微信那边会报解密失败，早点拦")
    void apiV3KeyMustBe32Chars() {
        BizException e = assertThrows(BizException.class, () -> configService.saveConfig(
                saveRequest("wxappid0001", "1900000109",
                        "tooshort", privateKeyPem, SERIAL, PWD)));
        assertTrue(e.getMessage().contains("32"));
    }

    /* ==================== 证书轮换 ==================== */

    @Test
    @DisplayName("重新验证同一张证书不能报错 —— 否则商户一点“重新验证”就 500")
    void reVerifySameCertIsIdempotent() {
        configService.saveConfig(saveRequest(
                "wxappid0001", "1900000109", API_V3_KEY, privateKeyPem, SERIAL, PWD));
        assertDoesNotThrow(() -> configService.verify(new MerchantPayConfigService.VerifyRequest(java.util.UUID.randomUUID().toString(),configService.getConfig().version())));

        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id = ?",
                Integer.class, merchantId);
        assertEquals(1, total, "同一张证书重复拉取不该堆出多条记录");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id = ? AND status = 1",
                Integer.class, merchantId).intValue());
    }

    @Test
    @DisplayName("证书轮换保留仍有效的旧序列号以处理在途回调")
    void certRotationKeepsValidOldOnes() {
        configService.saveConfig(saveRequest(
                "wxappid0001", "1900000109", API_V3_KEY, privateKeyPem, "SERIAL-A", PWD));
        // 商户换了 API 证书 → 微信返回新的序列号
        configService.saveConfig(saveRequest(
                "wxappid0001", "1900000109", API_V3_KEY, privateKeyPem, "SERIAL-B", PWD));

        Integer active = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id = ? AND status = 1",
                Integer.class, merchantId);
        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wxpay_platform_cert WHERE merchant_id = ?",
                Integer.class, merchantId);

        assertEquals(2, active, "仍有效的原序列号必须保留");
        assertEquals(2, total, "新旧有效证书都保留");
    }

    /* ==================== 租户隔离 ==================== */

    @Test
    @DisplayName("换一个商户查不到别人的支付配置")
    void configIsTenantIsolated() {
        configService.saveConfig(saveRequest(
                "wxappid0001", "1900000109", API_V3_KEY, privateKeyPem, SERIAL, PWD));
        assertTrue(configService.getConfig().apiV3KeySet());

        // 切到另一个商户
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('T0004B', '另一家店', 1)");
        Long other = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = 'T0004B'", Long.class);
        try {
            TenantContext.setTenantId(other);
            assertThrows(BizException.class, () -> configService.getConfig(), "不能仅切换tenant冒用原actor");
            FixtureActors.admin(jdbc,other,88002L);
            assertFalse(configService.getConfig().apiV3KeySet(),
                    "A 商户绝不能看到 B 商户是否配置了密钥");
        } finally {
            jdbc.update("DELETE FROM admin_user WHERE merchant_id=?",other);
            jdbc.execute("DELETE FROM merchant WHERE merchant_no = 'T0004B'");
        }
    }

    private MerchantPayConfigService.SaveRequest saveRequest(String app,String mch,String key,String pem,String serial,String pwd) {
        return new MerchantPayConfigService.SaveRequest(app,mch,key,pem,serial,pwd,java.util.UUID.randomUUID().toString(),configService.getConfig().version());
    }

    private String tokenInDb() {
        return jdbc.queryForObject(
                "SELECT notify_token FROM merchant_pay_config WHERE merchant_id = ?",
                String.class, merchantId);
    }
}
