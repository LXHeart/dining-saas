package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.service.PlatformAuthService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 平台层（方案 9.10）—— 验证三件事：
 *
 * <ol>
 *   <li><b>平台账号不属于任何商户</b>（merchantId 必须是 null）；</li>
 *   <li><b>开通商户会连带建出超管账号</b>，缺了商户就永远登不进去；</li>
 *   <li><b>impersonate 强制留痕</b>，且凭证自带标记、有效期短。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("平台层（登录 / 开通 / 停用 / impersonate）")
class PlatformAdminTest {

    private static final String USERNAME = "plat";
    private static final String PWD = "Plat@12345";

    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformAuthService authService;
    @Autowired
    private PlatformMerchantService merchantService;
    @Autowired
    private JwtUtil jwtUtil;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private Long platformUserId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();        openingLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(openingGate,jdbc);

        UserContext.clear();

        platformUserId = 90001L;
        jdbc.update("DELETE FROM platform_user_role WHERE user_id = ?", platformUserId);
        jdbc.update("DELETE FROM platform_user WHERE id = ?", platformUserId);
        jdbc.update("INSERT INTO platform_user (id, username, password_hash, real_name, status)"
                        + " VALUES (?,?,?,?,1)",
                platformUserId, USERNAME, encoder.encode(PWD), "平台管理员");
        // DDL 已初始化 platform_role(1)=platform_admin(is_super=1) 及其全部权限点
        jdbc.update("INSERT INTO platform_user_role (id, user_id, role_id) VALUES (?,?,1)",
                91001L, platformUserId);

        // 模拟平台账号已登录 —— 留痕要记操作人，真实链路里由 AuthInterceptor 写入
        CurrentUser cu = new CurrentUser();
        cu.setUserId(platformUserId);
        cu.setTokenType(TokenType.PLATFORM);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);
    }

    @AfterEach
    void tearDown() {
        if(openingLaunch!=null){openingLaunch.close();openingLaunch=null;}
        jdbc.update("DELETE FROM platform_operation_log WHERE user_id = ?", platformUserId);
        for(String t:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
            jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id IN (SELECT id FROM merchant WHERE name LIKE '平台测试商户%')");
        jdbc.execute("DELETE FROM merchant WHERE name LIKE '平台测试商户%'");

        jdbc.update("DELETE FROM platform_user_role WHERE user_id = ?", platformUserId);
        jdbc.update("DELETE FROM platform_user WHERE id = ?", platformUserId);
        UserContext.clear();
        TenantContext.clear();
    }

    /* ==================== 登录 ==================== */

    @Test
    @DisplayName("平台账号登录后 merchantId 必须是 null —— 它不属于任何商户")
    void platformUserHasNoMerchant() {
        PlatformAuthService.LoginResult r = authService.login(USERNAME, PWD, "127.0.0.1");

        assertEquals(TokenType.PLATFORM, r.user().getTokenType());
        assertNull(r.user().getMerchantId(), "平台账号带上了 merchantId 就能直接进商户后台，这是越权");
        assertTrue(r.user().isSuperAdmin());
        assertEquals(11, r.user().getPermissions().size(), "DDL 初始化了 11 个平台权限点");
        assertTrue(r.user().getPermissions().contains("merchant:impersonate"));

        Claims c = jwtUtil.parse(r.token());
        assertEquals("PLATFORM", c.get("tt"));
        assertNull(c.get("mid"), "token 里也不能带商户号");
    }

    @Test
    @DisplayName("错密码 / 不存在的账号都登录失败")
    void badCredentialRejected() {
        assertThrows(BizException.class,
                () -> authService.login(USERNAME, "wrong-password", "127.0.0.1"));
        assertThrows(BizException.class,
                () -> authService.login("nobody", PWD, "127.0.0.1"));
    }

    /* ==================== 开通 ==================== */

    @Test
    @DisplayName("开通商户必须连带建出超级管理员，否则商户永远登不进去")
    void onboardCreatesTenantWithSuperAdmin() {
        Merchant m = merchantService.onboard(
                new PlatformMerchantService.OnboardRequest("平台测试商户A", "A店", "张三",
                        "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");

        assertNotNull(m.getId());
        // 平台 bootstrap 的 merchant 主键由 owner 私有雪花分配（18 位量级 ≥1e17），不再是自增；
        // 固定“主键来源唯一且不受客户端输入影响”的护栏语义，见 GuardTest
        assertTrue(m.getId() >= 100_000_000_000_000_000L, "merchant.id 应来自雪花分配，实际=" + m.getId());

        Integer superCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_user WHERE merchant_id = ? AND is_super = 1",
                Integer.class, m.getId());
        assertEquals(1, superCount, "开通后必须有一个超管账号");

        assertEquals(2, m.getStatus(), "未配支付前应是待开通，不能放进来接单");

        assertTrue(logExists("create"), "开通必须留痕");
    }

    @Test
    @DisplayName("商户号不能递增 —— 那等于告诉别人你有多少商户")
    void merchantNoIsNotSequential() {
        Merchant a = merchantService.onboard(
                new PlatformMerchantService.OnboardRequest("平台测试商户B", "B店", "李四",
                        "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");
        Merchant b = merchantService.onboard(
                new PlatformMerchantService.OnboardRequest("平台测试商户C", "C店", "王五",
                        "admin", "Admin@12345", "pro", null, "DRAFT_ONLY"), "127.0.0.1");

        assertNotEquals(a.getMerchantNo(), b.getMerchantNo());
        assertFalse(a.getMerchantNo().matches("T0*1") && b.getMerchantNo().matches("T0*2"),
                "商户号不能是 T0001/T0002 这种递增形式");
        assertTrue(a.getMerchantNo().length() >= 8);
    }

    /* ==================== 停用 ==================== */

    @Test
    @DisplayName("停用商户只改状态不删数据，且必须留痕")
    void disableOnlyChangesStatus() {
        Merchant m = merchantService.onboard(
                new PlatformMerchantService.OnboardRequest("平台测试商户D", "D店", "赵六",
                        "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");

        merchantService.disable(m.getId(), "欠费", "127.0.0.1");

        Integer status = jdbc.queryForObject("SELECT status FROM merchant WHERE id = ?",
                Integer.class, m.getId());
        assertEquals(0, status, "应变为停用");
        assertTrue(logExists("disable"), "停用必须留痕");

        // 数据还在 —— 删租户是最难收场的操作
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_user WHERE merchant_id = ?", Integer.class, m.getId()));
    }

    /* ==================== impersonate ==================== */

    @Test
    @DisplayName("impersonate 必须填原因 —— '顺手进去看看'是最难追责的滥用")
    void impersonateRequiresReason() {
        CurrentUser cu = new CurrentUser();
        cu.setUserId(platformUserId);
        cu.setTokenType(TokenType.PLATFORM);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);

        Merchant m = merchantService.onboard(
                new PlatformMerchantService.OnboardRequest("平台测试商户E", "E店", "孙七",
                        "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");

        BizException e = assertThrows(BizException.class,
                () -> authService.impersonate(m.getId(), "  ", "127.0.0.1"));
        assertTrue(e.getMessage().contains("原因"));
    }

    @Test
    @DisplayName("impersonate 的凭证自带标记、有效期 60 分钟，且强制留痕")
    void impersonateTokenIsMarkedAndLogged() {
        CurrentUser cu = new CurrentUser();
        cu.setUserId(platformUserId);
        cu.setTokenType(TokenType.PLATFORM);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);

        Merchant m = merchantService.onboard(
                new PlatformMerchantService.OnboardRequest("平台测试商户F", "F店", "周八",
                        "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");

        String token = authService.impersonate(m.getId(), "商户反馈下单失败，协助排查", "127.0.0.1");

        Claims c = jwtUtil.parse(token);
        assertEquals("ADMIN_IMPERSONATE", c.get("tt"));
        assertEquals("true", String.valueOf(c.get("imp")));
        assertEquals(String.valueOf(m.getId()), String.valueOf(c.get("mid")));

        // 有效期必须是 60 分钟，不能跟普通登录一样 1440
        long minutes = (c.getExpiration().getTime() - c.getIssuedAt().getTime()) / 60_000;
        assertEquals(60, minutes, "impersonate 凭证必须短有效期，把风险窗口压到最小");

        Integer logged = jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log"
                + " WHERE action = 'impersonate' AND merchant_id = ? AND impersonate = 1",
                Integer.class, m.getId());
        assertEquals(1, logged, "impersonate 必须留痕且标记 impersonate=1");
    }

    @Test
    @DisplayName("非平台账号不能 impersonate")
    void nonPlatformUserCannotImpersonate() {
        CurrentUser cu = new CurrentUser();
        cu.setUserId(1L);
        cu.setTokenType(TokenType.ADMIN);
        cu.setMerchantId(1L);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);

        assertThrows(BizException.class, () -> authService.impersonate(1L, "试试", "127.0.0.1"));
    }

    /* ==================== 跨商户 ==================== */

    @Test
    @DisplayName("平台层能跨商户看到所有商户（@SkipTenant 的合法用途）")
    void platformSeesAllMerchants() {
        merchantService.onboard(new PlatformMerchantService.OnboardRequest("平台测试商户G", "G店", "吴九",
                "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");

        List<Merchant> all = merchantService.listAll();
        long onboarded = all.stream().filter(m -> m.getName().startsWith("平台测试商户")).count();
        assertTrue(onboarded >= 1);
        assertTrue(merchantService.countActive() >= 1);
    }

    private boolean logExists(String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log"
                + " WHERE user_id = ? AND action = ?", Integer.class, platformUserId, action);
        return n != null && n > 0;
    }
}
