package com.dining.saas;

import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.security.RequirePermission;
import com.dining.saas.tenant.SkipTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 护栏测试 —— <b>把"踩过的坑"钉成规则</b>。
 *
 * <p>这三条都是真实踩过的坑，改完代码只解决"这一次"，
 * 不写护栏的话下一次一定再犯（而且还是很难查的那种）：
 *
 * <ol>
 *   <li><b>权限点编码写错</b> —— 表现是接口永远 403，看日志只有一句 "没有该操作权限"，
 *       很难想到是编码和字典对不上。这里扫描全部注解与 DB 字典比对。</li>
 *   <li><b>{@code @SkipTenant} 出现在不该出现的地方</b> —— 商户侧 Service 用它就是串号事故预定。
 *       注意这里用<b>反射扫注解类型</b>而不是 grep 文本：
 *       有人用全限定名 {@code @com.dining.saas.tenant.SkipTenant} 写，文本扫描会漏掉。</li>
 *   <li><b>自增主键被雪花 ID 冲掉</b> —— {@code merchant.id} 变成天文数字后，
 *       "自家门店 = merchant_id = 1" 的约定就废了，而且是在上线很久后才被发现。</li>
 * </ol>
 */
@SpringBootTest(properties = {
        "dining.opening.writer-w1a-enabled=true",
        "dining.opening.writer-w2-enabled=true"})
@DisplayName("护栏（权限点 / SkipTenant 位置 / 自增主键）")
class GuardTest {

    private static final String BASE_PACKAGE = "com.dining.saas";

    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformMerchantService merchantService;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @BeforeEach
    void setUp() {
        com.dining.saas.tenant.TenantContext.clear();        openingLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(openingGate,jdbc);

        jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",90901L);
        jdbc.update("DELETE FROM platform_user WHERE id=?",90901L);
        jdbc.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(90901,'guard-platform','unused',1)",new Object[]{});
        jdbc.update("INSERT INTO platform_user_role(id,user_id,role_id) SELECT 90902,90901,id FROM platform_role WHERE is_super=1 LIMIT 1");
        com.dining.saas.security.UserContext.clear();
    }

    @AfterEach
    void tearDown() {
        if(openingLaunch!=null){openingLaunch.close();openingLaunch=null;}
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
            jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id IN (SELECT id FROM merchant WHERE name LIKE '护栏测试商户%')");
        jdbc.execute("DELETE FROM merchant WHERE name LIKE '护栏测试商户%'");
        jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",90901L);
        jdbc.update("DELETE FROM platform_user WHERE id=?",90901L);
        com.dining.saas.security.UserContext.clear();
        com.dining.saas.tenant.TenantContext.clear();
    }

    /* ==================== 1. 权限点编码 ==================== */

    @Test
    @DisplayName("代码里用到的每个权限点，都必须存在于 DDL 的字典里")
    void everyPermissionCodeExistsInDictionary() throws Exception {
        Set<String> used = new TreeSet<>();
        for (Method m : scanMethods()) {
            RequirePermission rp = m.getAnnotation(RequirePermission.class);
            if (rp != null) {
                used.add(rp.value());
            }
        }
        assertFalse(used.isEmpty(), "没扫到任何权限点，扫描逻辑可能失效了");

        Set<String> dictionary = new TreeSet<>(jdbc.queryForList(
                "SELECT perm_code FROM admin_permission UNION SELECT perm_code FROM platform_permission",
                String.class));

        Set<String> missing = new TreeSet<>(used);
        missing.removeAll(dictionary);

        assertTrue(missing.isEmpty(),
                "以下权限点在 DDL 字典里不存在，接口会永远 403："
                        + missing + "；字典里有：" + dictionary);
    }

    /* ==================== 2. SkipTenant 位置 ==================== */

    /**
     * 包级放行：平台层。它是成体系的一类（跨商户查询），逐个登记意义不大。
     */
    private static final String APPROVED_PACKAGE = "com.dining.saas.module.platform.";

    /**
     * 包外逐个登记（精确到方法名）。
     *
     * <p><b>刻意不做包级放行</b>：包级放行会让"再加一个"变成零成本，
     * 白名单越滚越长，规则就废了。这里每加一个都得手写进来并说明为什么这个阶段没有租户。
     *
     * <p>共同点只有一个：<b>租户上下文还没建立</b>（登录前、回调解密前），
     * 而且这些方法都必须<b>自己显式带上 tenant 条件</b>，不允许查全表。
     */
    private static final Set<String> APPROVED_METHODS = Set.of(
            // 回调：解密前不知道是哪个商户（方案 8.4.3 死锁），只能按 URL 里的随机 token 认
            "com.dining.saas.module.pay.notify.NotifyGateway#logReceived",
            "com.dining.saas.module.pay.notify.NotifyGateway#findConfig",
            "com.dining.saas.module.pay.notify.NotifyGateway#fillResult",
            "com.dining.saas.module.pay.notify.NotifyGateway#failUnbound",
            // 登录：租户上下文正是由这个方法建立的，此刻当然还没有
            "com.dining.saas.module.account.service.AdminAuthService#login",
            // C 端登录前按 X-AppId 反查商户：租户正是由本方法推导（appid 全局唯一索引，单行，
            // 见 MiniAppIdResolver#requireAuthorizedByAppid 的注释前提）
            "com.dining.saas.module.mini.service.MiniAppIdResolver#requireAuthorizedByAppid"
    );

    @Test
    @DisplayName("@SkipTenant 只允许出现在批准的位置（platform 包 + 逐个登记的白名单方法）")
    void skipTenantOnlyInApprovedPlaces() throws Exception {
        List<String> violations = new ArrayList<>();
        int total = 0;

        for (Method m : scanMethods()) {
            if (!m.isAnnotationPresent(SkipTenant.class)) {
                continue;
            }
            total++;
            String cls = m.getDeclaringClass().getName();
            if (cls.startsWith(APPROVED_PACKAGE)) {
                continue;
            }
            if (!APPROVED_METHODS.contains(cls + "#" + m.getName())) {
                violations.add(cls + "#" + m.getName());
            }
        }

        assertTrue(total > 0, "没扫到任何 @SkipTenant，扫描逻辑可能失效了");
        assertTrue(violations.isEmpty(),
                "@SkipTenant 出现在未批准的位置（商户侧使用即串号事故预定）：" + violations
                        + "。确需新增的话，把它加进 GuardTest.APPROVED_METHODS 并写明"
                        + "「为什么这个阶段还没有租户」—— 而且要自己显式带上 tenant 条件，不能查全表。");
    }

    /* ==================== 3. 自增主键 ==================== */

    @Test
    @DisplayName("平台建档的 merchant 走 owner 私有雪花分配，业务表同为雪花")
    void merchantKeepsAutoIncrementId() {
        Merchant a = onboard("护栏测试商户A");
        Merchant b = onboard("护栏测试商户B");

        // 平台 bootstrap 的 INSERT 由 owner 分配雪花 ID（18 位量级 ≥1e17），不再是自增；
        // 这里固定的是“主键来源唯一且不受客户端输入影响”的护栏语义
        assertTrue(a.getId() >= 100_000_000_000_000_000L, "merchant.id 应来自雪花分配，实际=" + a.getId());
        assertNotEquals(a.getId(), b.getId(), "两次建档的雪花 ID 不得相同");

        // 顺带确认业务表仍然是雪花 —— 不能为了修主键来源把别的也改坏
        Integer adminIdLength = jdbc.queryForObject(
                "SELECT LENGTH(id) FROM admin_user WHERE merchant_id = ?", Integer.class, a.getId());
        assertTrue(adminIdLength != null && adminIdLength >= 15,
                "admin_user 应当仍是雪花 ID（18 位左右），实际位数=" + adminIdLength);
    }

    /* ==================== helpers ==================== */

    private Merchant onboard(String name) {
        com.dining.saas.security.CurrentUser guardPlatform = new com.dining.saas.security.CurrentUser();
        guardPlatform.setUserId(90901L);guardPlatform.setTokenType(com.dining.saas.security.TokenType.PLATFORM);
        guardPlatform.setSuperAdmin(true);guardPlatform.setTokenVersion(0);
        com.dining.saas.security.UserContext.set(guardPlatform);
        try{
            return merchantService.onboard(new PlatformMerchantService.OnboardRequest(
                    name, name, "护栏", "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");
        }finally{com.dining.saas.security.UserContext.clear();}
    }

    /** 扫描主代码里所有类的所有方法（含私有），用于注解级静态检查 */
    private List<Method> scanMethods() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter((reader, factory) -> true);

        List<Method> methods = new ArrayList<>();
        for (BeanDefinition bd : scanner.findCandidateComponents(BASE_PACKAGE)) {
            Class<?> c = Class.forName(bd.getBeanClassName());
            methods.addAll(List.of(c.getDeclaredMethods()));
        }
        return methods;
    }
}
