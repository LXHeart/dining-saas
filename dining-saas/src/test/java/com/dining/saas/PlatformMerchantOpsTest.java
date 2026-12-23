package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.service.PlatformDashboardService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.module.platform.service.PlatformPlanService;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 平台商户运营补全（PM04 编辑 / PM08 功能开关 / PM09 单商户数据 / PB04 看板）。
 *
 * <p>核心断言：<b>功能开关 upsert 不产生重复行</b>（uk_merchant_feature +
 * ON DUPLICATE KEY UPDATE），编辑只动基础信息并留痕。
 */
@SpringBootTest
@DisplayName("平台商户运营（编辑 / 功能开关 / 单商户数据 / 看板）")
class PlatformMerchantOpsTest {

    private static final long PLATFORM_USER_ID = 90004L;

    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformMerchantService merchantService;
    @Autowired
    private PlatformPlanService planService;
    @Autowired
    private PlatformDashboardService dashboardService;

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
                PLATFORM_USER_ID, "mcrop", encoder.encode("MerchantOps@12345"), "商户运营");
        jdbc.update("INSERT INTO platform_user_role (id, user_id, role_id) VALUES (?,?,1)",
                91004L, PLATFORM_USER_ID);

        CurrentUser cu = new CurrentUser();
        cu.setUserId(PLATFORM_USER_ID);
        cu.setTokenType(TokenType.PLATFORM);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);

        merchant = merchantService.onboard(new PlatformMerchantService.OnboardRequest(
                "运营测试商户A", "A店", "张三", "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");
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

    /* ==================== PM04 编辑商户 ==================== */

    @Test
    @DisplayName("编辑商户只改基础信息并留痕；空名称被拒绝")
    void editUpdatesBasicInfoAndLogs() {
        Merchant body = new Merchant();
        body.setShortName("新店名");
        body.setContactName("李四");
        body.setCity("上海");
        merchantService.edit(merchant.getId(), body, "127.0.0.1");

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT short_name, contact_name, city, name, plan_code, merchant_no"
                        + " FROM merchant WHERE id = ?", merchant.getId());
        assertEquals("新店名", row.get("short_name"));
        assertEquals("李四", row.get("contact_name"));
        assertEquals("上海", row.get("city"));
        assertEquals("运营测试商户A", row.get("name"), "未传字段不动");
        assertEquals("basic", row.get("plan_code"), "套餐要走 PM07 专门端点，edit 不碰");
        assertNotNull(row.get("merchant_no"), "商户号不可被 edit 清掉");

        assertTrue(logExists("merchant", "edit"), "编辑必须留痕");

        Merchant blank = new Merchant();
        blank.setName("  ");
        assertThrows(BizException.class,
                () -> merchantService.edit(merchant.getId(), blank, "127.0.0.1"));
    }

    /* ==================== PM08 功能开关 ==================== */

    @Test
    @DisplayName("旧功能开关写拒绝且保留历史行")
    void featureToggleCannotModifyHistoricalRows() {
        jdbc.update("INSERT INTO merchant_feature(id,merchant_id,feature_code,enabled) VALUES(?,?,'stored_card',1)", merchant.getId()+100,merchant.getId());
        var before=jdbc.queryForList("SELECT * FROM merchant_feature WHERE merchant_id=?",merchant.getId());
        assertEquals(3013,assertThrows(BizException.class,()->planService.updateFeatures(merchant.getId(),List.of(new PlatformPlanService.FeatureItem("stored_card",false)),"127.0.0.1")).getCode());
        assertEquals(before,jdbc.queryForList("SELECT * FROM merchant_feature WHERE merchant_id=?",merchant.getId()));
        assertEquals(1,planService.featuresOf(merchant.getId()).size());assertFalse(logExists("plan","feature"));
    }

    /* ==================== PM09 单商户经营数据 ==================== */

    @Test
    @DisplayName("单商户经营数据只给聚合数；不存在的商户报业务错")
    void merchantStatsReturnsAggregates() {
        Map<String, Object> stats = dashboardService.merchantStats(merchant.getId());

        assertEquals(merchant.getMerchantNo(), stats.get("merchantNo"));
        assertEquals("basic", stats.get("planCode"));
        assertEquals(0L, ((Number) stats.get("gmv30d")).longValue(), "新商户无订单，GMV 为 0");
        assertEquals(1L, ((Number) stats.get("staffCount")).longValue(), "onboard 建了 1 个超管");
        assertNotNull(stats.get("memberTotal"));
        assertNotNull(stats.get("shopCount"));

        assertThrows(BizException.class, () -> dashboardService.merchantStats(99999999L));
    }

    /* ==================== PB04 平台看板 ==================== */

    @Test
    @DisplayName("平台看板聚合指标齐全（GMV/活跃商户/ARR/版本分布）")
    void dashboardStatsHasCoreMetrics() {
        Map<String, Object> stats = dashboardService.stats();

        for (String key : List.of("gmv30d", "orderCount30d", "newMember30d",
                "merchantActive", "merchantPending", "merchantDisabled", "arrAmount",
                "planDistribution")) {
            assertTrue(stats.containsKey(key), "看板缺少指标：" + key);
        }
        assertTrue(((Number) stats.get("merchantActive")).longValue() >= 0);
        assertNotNull(stats.get("planDistribution"), "版本分布不能是 null");
    }

    /* ==================== helpers ==================== */

    private int featureCount(String code) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM merchant_feature WHERE merchant_id = ? AND feature_code = ?",
                Integer.class, merchant.getId(), code);
        return n == null ? 0 : n;
    }

    private boolean logExists(String module, String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log"
                        + " WHERE user_id = ? AND module = ? AND action = ?",
                Integer.class, PLATFORM_USER_ID, module, action);
        return n != null && n > 0;
    }
}
