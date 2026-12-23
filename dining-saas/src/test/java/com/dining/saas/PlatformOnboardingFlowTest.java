package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.service.AdminAuthService;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.module.platform.service.PlatformOnboardingService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 开通流程（PO01–PO04，方案 17.4 六步状态机）—— 验证五件事：
 *
 * <ol>
 *   <li><b>步骤从既有表推导</b>（不冗余存状态）：支付配置未验证时卡在第 2 步；</li>
 *   <li><b>第 2/3 步商户自助，平台无法代推进</b> —— 支付密钥只能商户自己填；</li>
 *   <li><b>第 4 步 advance 执行默认数据初始化</b>（角色/等级规则），第 6 步置为正常；</li>
 *   <li><b>驳回必填原因</b>、只停用不删数据、强制留痕；</li>
 *   <li><b>CR25-002：待开通商户能受限登录并走通自助配置</b> —— 第 2 步要商户自己填，
 *       登录却整体拒绝 status≠1 的商户，流程就互相死锁。受限凭证只放行开通配置接口，
 *       开业后受限凭证失效、重新登录拿完整权限。</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("开通流程（六步状态机 / advance / reject / 待开通商户受限登录）")
class PlatformOnboardingFlowTest {

    private static final long PLATFORM_USER_ID = 90003L;
    private static final String ADMIN_PWD = "Admin@12345";

    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformOnboardingService onboardingService;
    @Autowired
    private PlatformMerchantService merchantService;
    @Autowired
    private AdminAuthService adminAuthService;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private Merchant merchant;

    @BeforeEach
    void setUp() {
        TenantContext.clear();        openingLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(openingGate,jdbc);

        UserContext.clear();

        jdbc.update("DELETE FROM platform_user_role WHERE user_id = ?", PLATFORM_USER_ID);
        jdbc.update("DELETE FROM platform_user WHERE id = ?", PLATFORM_USER_ID);
        jdbc.update("INSERT INTO platform_user (id, username, password_hash, real_name, status)"
                        + " VALUES (?,?,?,?,1)",
                PLATFORM_USER_ID, "onboardop", encoder.encode("Onboard@12345"), "开通运营");
        jdbc.update("INSERT INTO platform_user_role (id, user_id, role_id) VALUES (?,?,1)",
                91003L, PLATFORM_USER_ID);

        CurrentUser cu = new CurrentUser();
        cu.setUserId(PLATFORM_USER_ID);
        cu.setTokenType(TokenType.PLATFORM);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);

        merchant = merchantService.onboard(new PlatformMerchantService.OnboardRequest(
                "开通测试商户A", "A店", "张三", "admin", ADMIN_PWD, "basic", null, "DRAFT_ONLY"), "127.0.0.1");
    }

    @AfterEach
    void tearDown() {
        if(openingLaunch!=null){openingLaunch.close();openingLaunch=null;}
        Long mid = merchant == null ? null : merchant.getId();
        if (mid != null) {
            for(String t:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
                jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id = ?", mid);
            jdbc.update("DELETE FROM merchant WHERE id = ?", mid);
        }
        jdbc.update("DELETE FROM platform_operation_log WHERE user_id = ?", PLATFORM_USER_ID);
        jdbc.update("DELETE FROM platform_user_role WHERE user_id = ?", PLATFORM_USER_ID);
        jdbc.update("DELETE FROM platform_user WHERE id = ?", PLATFORM_USER_ID);
        UserContext.clear();
        TenantContext.clear();
    }

    /* ==================== PO01 / PO02 列表与详情 ==================== */

    @Test
    @DisplayName("新开通商户卡在第 2 步（支付配置未验证），列表可见且带阻塞原因")
    void newMerchantStuckAtPayConfigStep() {
        PlatformOnboardingService.OnboardingDetail d = onboardingService.detail(merchant.getId());

        assertEquals(2, d.currentStep(), "未配支付时应卡在第 2 步");
        assertFalse(d.completed());
        assertNotNull(d.blockingReason());
        assertEquals(2, d.merchantStatus(), "开通中商户 status=2 待开通");

        var firstPage = onboardingService.list(null, 1, 20);
        List<PlatformOnboardingService.OnboardingItem> list = firstPage.getRecords();
        assertEquals(1, firstPage.getPage());
        assertEquals(20, firstPage.getPageSize());
        assertTrue(firstPage.getTotal() >= list.size());
        assertTrue(list.stream().anyMatch(i -> i.merchantId().equals(merchant.getId())),
                "待开通商户必须出现在开通列表");
        assertTrue(list.stream().noneMatch(i -> i.currentStep() == 1),
                "第 1 步注册完成即结束，不可能停在 1");

        // 按步骤筛选：step=2 应包含本商户
        assertTrue(onboardingService.list(2, 1, 20).getRecords().stream()
                .anyMatch(i -> i.merchantId().equals(merchant.getId())));
        assertTrue(onboardingService.list(5, 1, 20).getRecords().stream()
                .noneMatch(i -> i.merchantId().equals(merchant.getId())));
    }

    /* ==================== PO03 advance ==================== */

    @Test
    @DisplayName("第 2/3 步是商户自助动作，平台 advance 必须拒绝并说明该谁做")
    void platformCannotAdvanceMerchantSelfSteps() {
        BizException e = assertThrows(BizException.class,
                () -> onboardingService.advance(merchant.getId(), "127.0.0.1"));
        assertTrue(e.getMessage().contains("商户"), "报错要写清楚该谁做，实际=" + e.getMessage());

        // 补齐第 2 步（支付配置已验证）后，卡点应变成第 3 步（小程序授权）
        insertPayConfig(merchant.getId(), 1);
        PlatformOnboardingService.OnboardingDetail d = onboardingService.detail(merchant.getId());
        assertEquals(3, d.currentStep());

        BizException e2 = assertThrows(BizException.class,
                () -> onboardingService.advance(merchant.getId(), "127.0.0.1"));
        assertTrue(e2.getMessage().contains("扫码"), "第 3 步的指引是去授权页扫码，实际=" + e2.getMessage());
    }

    @Test
    @DisplayName("完整链路：初始化默认数据 → 模板部署确认 → 置为正常营业")
    void advanceRunsThroughInitDeployOpen() {
        // 推进到第 4 步前置：支付已验证 + 小程序已授权
        insertPayConfig(merchant.getId(), 1);
        insertMiniapp(merchant.getId(), 1, null);
        assertEquals(4, onboardingService.detail(merchant.getId()).currentStep());

        // 第 4 步：advance 执行系统初始化
        PlatformOnboardingService.OnboardingDetail afterInit =
                onboardingService.advance(merchant.getId(), "127.0.0.1");
        assertEquals(5, afterInit.currentStep(), "初始化完成后应进入第 5 步模板部署");

        Integer levels = jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_level_config WHERE merchant_id = ? AND level = 1",
                Integer.class, merchant.getId());
        assertEquals(1, levels, "必须建出 level=1 的默认等级规则");
        Integer roles = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_role WHERE merchant_id = ? AND role_code IN ('manager','cashier')",
                Integer.class, merchant.getId());
        assertEquals(2, roles, "必须建出店长/收银员两个默认角色");

        // 第 5 步：模板未部署完不能确认
        BizException notDeployed = assertThrows(BizException.class,
                () -> onboardingService.advance(merchant.getId(), "127.0.0.1"));
        assertTrue(notDeployed.getMessage().contains("部署"), "实际=" + notDeployed.getMessage());

        // 部署完成（deployed_version 落库）后，第 6 步 advance 置为正常
        jdbc.update("UPDATE merchant_miniapp SET deployed_version = 'v1.0.0' WHERE merchant_id = ?",
                merchant.getId());
        assertEquals(6, onboardingService.detail(merchant.getId()).currentStep());

        PlatformOnboardingService.OnboardingDetail opened =
                onboardingService.advance(merchant.getId(), "127.0.0.1");
        assertTrue(opened.completed(), "第 6 步推进后开通完成");

        Integer status = jdbc.queryForObject("SELECT status FROM merchant WHERE id = ?",
                Integer.class, merchant.getId());
        assertEquals(1, status, "开业后 merchant.status=1 正常");

        // 已正常营业的商户不能再推进
        BizException done = assertThrows(BizException.class,
                () -> onboardingService.advance(merchant.getId(), "127.0.0.1"));
        assertTrue(done.getMessage().contains("正常"), "实际=" + done.getMessage());

        assertTrue(logExists("advance"), "推进必须留痕");
    }

    @Test
    @DisplayName("初始化幂等：默认数据被清掉后重推，先查后插不重复建")
    void initDefaultsIsIdempotent() {
        insertPayConfig(merchant.getId(), 1);
        insertMiniapp(merchant.getId(), 1, null);
        assertEquals(4, onboardingService.detail(merchant.getId()).currentStep());

        onboardingService.advance(merchant.getId(), "127.0.0.1"); // 第 4 步：初始化
        assertEquals(5, onboardingService.detail(merchant.getId()).currentStep());

        // 人为把等级规则清掉（角色保留），商户回到第 4 步，再推进一次
        jdbc.update("DELETE FROM member_level_config WHERE merchant_id = ?", merchant.getId());
        assertEquals(4, onboardingService.detail(merchant.getId()).currentStep());
        onboardingService.advance(merchant.getId(), "127.0.0.1");

        Integer levels = jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_level_config WHERE merchant_id = ?",
                Integer.class, merchant.getId());
        assertEquals(1, levels, "等级规则应重建且只有一条");
        Integer roles = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_role WHERE merchant_id = ?",
                Integer.class, merchant.getId());
        assertEquals(2, roles, "已存在的默认角色不应重复建");
    }

    /* ==================== PO04 reject ==================== */

    @Test
    @DisplayName("驳回必填原因；驳回只停用不删数据，且强制留痕")
    void rejectRequiresReasonAndOnlyDisables() {
        BizException e = assertThrows(BizException.class,
                () -> onboardingService.reject(merchant.getId(), "  ", "127.0.0.1"));
        assertTrue(e.getMessage().contains("原因"));

        onboardingService.reject(merchant.getId(), "资质不符，补件后重新提交", "127.0.0.1");

        Integer status = jdbc.queryForObject("SELECT status FROM merchant WHERE id = ?",
                Integer.class, merchant.getId());
        assertEquals(0, status, "驳回后 status=0 停用");

        // 数据必须全保留 —— 删租户是最难收场的操作
        Integer admins = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_user WHERE merchant_id = ?",
                Integer.class, merchant.getId());
        assertEquals(1, admins, "驳回不删账号数据");
        String remark = jdbc.queryForObject("SELECT remark FROM merchant WHERE id = ?",
                String.class, merchant.getId());
        assertTrue(remark.contains("资质不符"), "驳回原因要落 remark");

        assertTrue(logExists("reject"), "驳回必须留痕");

        // 驳回后的商户不能再推进开通流程
        BizException stopped = assertThrows(BizException.class,
                () -> onboardingService.advance(merchant.getId(), "127.0.0.1"));
        assertTrue(stopped.getMessage().contains("停用"), "实际=" + stopped.getMessage());
    }

    /* ==================== CR25-002 待开通商户受限登录 / 自助配置交接 ==================== */

    @Test
    @DisplayName("★ CR25-002：刚创建（status=2）的商户用真实管理员凭据必须能登录 —— 否则第 2 步无人能做")
    void review_pendingMerchantCanReachSelfOnboarding() {
        assertEquals(2, merchant.getStatus());
        assertDoesNotThrow(() -> adminAuthService.login(
                merchant.getMerchantNo(), "admin", ADMIN_PWD, "127.0.0.1"));
    }

    @Test
    @DisplayName("CR25-002：待开通登录是受限登录 —— 不给 super 短路，权限集只保留支付配置所需")
    void pendingMerchantLoginIsRestricted() {
        AdminAuthService.LoginResult r = loginAsMerchantAdmin();

        assertTrue(r.onboarding(), "status=2 登录结果必须标记为开通中（前端据此进配置页）");
        assertEquals(2, r.merchantStatus());
        assertEquals(merchant.getId(), r.user().getMerchantId());
        assertFalse(r.user().isSuperAdmin(),
                "受限凭证不能带 super 短路 —— 否则 @RequirePermission 对它形同虚设");
        assertEquals(Set.of("pay:config"), r.user().getPermissions(),
                "只保留支付配置接口（PC01–PC04）所需的权限点");
    }

    @Test
    @DisplayName("CR25-002：HTTP 守卫 —— 受限凭证只放行开通配置接口，其余业务接口 403（不是 401）")
    void pendingMerchantHttpGuardOnlyOpensOnboardingPaths() throws Exception {
        String token = loginAsMerchantAdmin().token();

        // 开放：登录态 / 支付配置
        // R-c9f：me 补 merchantStatus —— 整页刷新后 restricted 标记不再丢失；
        // BUG-c10-01：me 与 login 同源带 roleNames（刷新后侧栏身份展示同样有据可依）
        mockMvc.perform(get("/admin/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.merchantStatus").value(2))
                .andExpect(jsonPath("$.data.roleNames").isArray());
        mockMvc.perform(get("/admin/pay/config").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value(0));
        mockMvc.perform(get("/admin/pay/config/status").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        // 未开业前的业务接口：凭证有效但接口未开放 → 403 + 2003
        mockMvc.perform(get("/admin/shop/list").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(2003));
        // 前缀边界：/admin/me 放行不能把 /admin/member/** 一起放进来
        mockMvc.perform(get("/admin/member/list").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(2003));
    }

    @Test
    @DisplayName("★ CR25-002：完整交接 —— 商户受限登录经真实接口配好支付 → 平台推进 → 开业后受限凭证失效、重新登录拿完整权限")
    void pendingMerchantCompletesPayConfigThroughRealEntryThenOpens() throws Exception {
        String restricted = loginAsMerchantAdmin().token();

        // 第 2 步：商户自己经 PUT /admin/pay/config 填密钥（二次验证 = 登录密码），保存即验证
        Map<String, Object> body = Map.of(
                "appid", "wxappid-onboard",
                "mchId", "1900000109",
                "apiV3Key", "0123456789abcdef0123456789abcdef",
                "privateKeyPem", freshPrivateKeyPem(),
                "certSerialNo", "ONBOARDSERIAL001",
                "confirmPassword", ADMIN_PWD,
                "requestId", java.util.UUID.randomUUID().toString(), "expectedVersion",0);
        mockMvc.perform(put("/admin/pay/config")
                        .header("Authorization", "Bearer " + restricted)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value(1));

        // MockMvc 的 afterCompletion 会清掉线程上下文，平台侧操作要重新以平台账号身份执行
        asPlatformOperator();
        assertEquals(3, onboardingService.detail(merchant.getId()).currentStep(),
                "支付配置经真实入口验证通过后，开通流程应推到第 3 步");
        Integer payStatus = jdbc.queryForObject(
                "SELECT status FROM merchant_pay_config WHERE merchant_id = ? AND channel = 'wechat'",
                Integer.class, merchant.getId());
        assertEquals(1, payStatus, "商户自助保存的配置必须落库并验证通过");

        // 第 3 步仍是商户扫码（第三方平台回调，白名单），平台不能代推进
        assertThrows(BizException.class,
                () -> onboardingService.advance(merchant.getId(), "127.0.0.1"));
        // 平台能 advance 的只有第 4 步（初始化）与第 6 步（开业）—— 见类注释与服务注释；
        // 第 5 步「模板部署」是微信侧外部事件：deployed_version 落库即自动完成，没有单独的
        // 「部署确认」推进 —— 版本未落库时 advance 只会被守卫拒绝（提示等微信审核）。
        insertMiniapp(merchant.getId(), 1, null);

        onboardingService.advance(merchant.getId(), "127.0.0.1");   // 第 4 步：初始化
        BizException notDeployed = assertThrows(BizException.class,
                () -> onboardingService.advance(merchant.getId(), "127.0.0.1"));   // 第 5 步：未部署被拒
        assertTrue(notDeployed.getMessage().contains("部署"), "实际=" + notDeployed.getMessage());
        jdbc.update("UPDATE merchant_miniapp SET deployed_version = 'v1.0.0' WHERE merchant_id = ?",
                merchant.getId());
        assertEquals(6, onboardingService.detail(merchant.getId()).currentStep(),
                "版本落库后第 5 步自动完成，应直接进入第 6 步");
        PlatformOnboardingService.OnboardingDetail opened =
                onboardingService.advance(merchant.getId(), "127.0.0.1");   // 第 6 步：开业
        assertTrue(opened.completed());
        assertEquals(1, jdbc.queryForObject("SELECT status FROM merchant WHERE id = ?",
                Integer.class, merchant.getId()));

        // 开业后：开通期间的受限凭证必须立即失效（权限集已变，不能带着受限 token 继续用）
        mockMvc.perform(get("/admin/me").header("Authorization", "Bearer " + restricted))
                .andExpect(status().isUnauthorized());

        // 重新登录：完整权限，业务接口放行
        AdminAuthService.LoginResult full = loginAsMerchantAdmin();
        assertFalse(full.onboarding());
        assertEquals(1, full.merchantStatus());
        assertTrue(full.user().isSuperAdmin(), "开业后超管恢复 super 短路");
        assertTrue(full.user().getPermissions().contains("dish:view"), "开业后拿到完整权限集");
        mockMvc.perform(get("/admin/shop/list").header("Authorization", "Bearer " + full.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("CR25-002：平台 enable 提前放行同样撤销受限凭证 —— 绕过路径也不留「开业了还受限」的中间态")
    void enableRevokesRestrictedTokens() throws Exception {
        String restricted = loginAsMerchantAdmin().token();
        mockMvc.perform(get("/admin/me").header("Authorization", "Bearer " + restricted))
                .andExpect(status().isOk());

        asPlatformOperator();
        merchantService.enable(merchant.getId(), "127.0.0.1");

        mockMvc.perform(get("/admin/me").header("Authorization", "Bearer " + restricted))
                .andExpect(status().isUnauthorized());
        AdminAuthService.LoginResult full = loginAsMerchantAdmin();
        assertFalse(full.onboarding());
        assertTrue(full.user().isSuperAdmin());
    }

    @Test
    @DisplayName("B3s：安全停用拒绝登录，历史商业标记允许身份进入且不能重新开通")
    void disabledMerchantRejectedButCommercialMarkerCanLogin() throws Exception {
        jdbc.update("UPDATE merchant SET status = 0 WHERE id = ?", merchant.getId());
        assertThrows(BizException.class, this::loginAsMerchantAdmin);
        jdbc.update("UPDATE merchant SET status = 3 WHERE id = ?", merchant.getId());
        var logged=loginAsMerchantAdmin();assertFalse(logged.onboarding());assertEquals(3,logged.merchantStatus());
        mockMvc.perform(get("/admin/me").header("Authorization", "Bearer " + logged.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.merchantStatus").value(3));
        asPlatformOperator();
        var detail=onboardingService.detail(merchant.getId());assertTrue(detail.completed());assertEquals(6,detail.currentStep());
        assertThrows(BizException.class,()->onboardingService.advance(merchant.getId(),"127.0.0.1"));
        jdbc.update("UPDATE merchant SET status = 4 WHERE id = ?", merchant.getId());
        assertThrows(BizException.class, this::loginAsMerchantAdmin);
    }

    /* ==================== helpers ==================== */

    private AdminAuthService.LoginResult loginAsMerchantAdmin() {
        return adminAuthService.login(merchant.getMerchantNo(), "admin", ADMIN_PWD, "127.0.0.1");
    }

    /** MockMvc 请求结束后拦截器会清线程上下文；平台侧操作（留痕要 operator）前重新设回 */
    private void asPlatformOperator() {
        TenantContext.clear();
        CurrentUser cu = new CurrentUser();
        cu.setUserId(PLATFORM_USER_ID);
        cu.setTokenType(TokenType.PLATFORM);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);
    }

    /** 真实格式的 PKCS#8 私钥 —— Stub 网关会真的去解析它 */
    private static String freshPrivateKeyPem() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";
    }

    /** 直插支付配置（密钥列 NOT NULL，用哑元填充；本测试只关心 status） */
    private void insertPayConfig(Long merchantId, int status) {
        jdbc.update("""
                        INSERT INTO merchant_pay_config
                          (id, merchant_id, channel, appid, mch_id, api_v3_key_enc,
                           private_key_enc, cert_serial_no, notify_token, status)
                        VALUES (?,?,?,?,?,?,?,?,?,?)
                        """,
                System.nanoTime(), merchantId, "wechat", "wx-test-" + UUID.randomUUID().toString().substring(0, 8),
                "1900000109", new byte[]{1}, new byte[]{1}, "SERIAL-TEST",
                UUID.randomUUID().toString().replace("-", "").substring(0, 32), status);
    }

    /** 直插小程序授权记录（refresh_token_enc NOT NULL，哑元填充） */
    private void insertMiniapp(Long merchantId, int authStatus, String deployedVersion) {
        jdbc.update("""
                        INSERT INTO merchant_miniapp
                          (id, merchant_id, appid, refresh_token_enc, auth_status, deployed_version)
                        VALUES (?,?,?,?,?,?)
                        """,
                System.nanoTime(), merchantId, "wx-mini-" + UUID.randomUUID().toString().substring(0, 8),
                new byte[]{1}, authStatus, deployedVersion);
    }

    private boolean logExists(String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log"
                        + " WHERE user_id = ? AND module = 'onboard' AND action = ?",
                Integer.class, PLATFORM_USER_ID, action);
        return n != null && n > 0;
    }
}
