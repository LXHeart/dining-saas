package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.service.AdminAccountService;
import com.dining.saas.module.account.service.AdminAuthService;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 账号与权限 —— 验证方案 9.8 的三条铁律确实被强制执行。
 */
@SpringBootTest
@DisplayName("账号与权限（RBAC）")
class AdminAccountTest {
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate staffGate;
    com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch staffLaunch;
    @BeforeEach void attachStaffPermit(){staffLaunch=com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch.attach(staffGate,jdbc);}
    @AfterEach void closeStaffPermit(){if(staffLaunch!=null)staffLaunch.close();}


    private static final String MERCHANT_NO = "T0001";
    private static final String PWD = "Admin@12345";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private AdminAccountService accountService;
    @Autowired
    private AdminAuthService authService;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    private Long merchantId;
    private Long superUserId;
    private Long cashierRoleId;
    private Long managerRoleId;
    private Long otherMerchantId;

    // Explicit fixture only: the public create action remains closed by STAFF admission.
    private Long fixtureStaff(long id, long tenant, String username, String name) {
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode)"
                        + " VALUES(?,?,?,?,?,0,1,'NONE')",
                id, tenant, username, encoder.encode("Staff@12345"), name);
        return id;
    }

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        // 测试数据是本类里的常量，直接拼进 SQL，不存在注入风险
        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', 'RBAC测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // 超级管理员
        superUserId = 81001L;
        jdbc.update("INSERT INTO admin_user (id, merchant_id, username, password_hash, is_super, status, scope_mode)"
                        + " VALUES (?,?,?,?,1,1,'ALL')",
                superUserId, merchantId, "admin", encoder.encode(PWD));

        // 两个角色：店长（权限多）、收银员（权限少）
        managerRoleId = 82001L;
        cashierRoleId = 82002L;
        jdbc.update("INSERT INTO admin_role (id, merchant_id, role_code, name, is_super)"
                + " VALUES (?,?,?,?,0)", managerRoleId, merchantId, "manager", "店长");
        jdbc.update("INSERT INTO admin_role (id, merchant_id, role_code, name, is_super)"
                + " VALUES (?,?,?,?,0)", cashierRoleId, merchantId, "cashier", "收银员");

        // admin_permission 是 DDL 初始化的全局字典，直接用
        // 店长：overview:view(1) + dish:view(2) + dish:price:edit(3)
        linkPerm(managerRoleId, 1L);
        linkPerm(managerRoleId, 2L);
        linkPerm(managerRoleId, 3L);
        // 收银员：只有 dish:view(2)
        linkPerm(cashierRoleId, 2L);

        TenantContext.setTenantId(merchantId);
        // 建号 / 分配角色会写操作日志（user_id NOT NULL）——默认以超管身份执行
        CurrentUser su = new CurrentUser();
        su.setUserId(superUserId);su.setTokenVersion(0);
        su.setMerchantId(merchantId);
        su.setTokenType(TokenType.ADMIN);
        su.setSuperAdmin(true);
        UserContext.set(su);
    }

    private void linkPerm(Long roleId, Long permId) {
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND role_id=? AND perm_id=?",
                merchantId, roleId, permId);
        jdbc.update("INSERT INTO admin_role_permission (id, merchant_id, role_id, perm_id)"
                        + " VALUES (?,?,?,?)",
                90000L + roleId * 10 + permId, merchantId, roleId, permId);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
        TenantContext.clear();
        // assignRoles/disable 等高危操作现在会写 admin_operation_log，一并清掉避免留孤儿行
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user_role WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user_shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_role WHERE merchant_id = ?", merchantId);
        FixtureEntitlements.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        if (otherMerchantId != null) {
            jdbc.update("DELETE FROM admin_user WHERE merchant_id = ?", otherMerchantId);
            jdbc.update("DELETE FROM merchant WHERE id = ?", otherMerchantId);
        }
    }

    @Test
    @DisplayName("超级管理员登录后自动拥有全部权限点")
    void superAdminGetsAllPermissions() {
        AdminAuthService.LoginResult r = authService.login(MERCHANT_NO, "admin", PWD, "127.0.0.1");

        assertTrue(r.user().isSuperAdmin());
        assertEquals(merchantId, r.user().getMerchantId());
        assertEquals(TokenType.ADMIN, r.user().getTokenType());
        Set<String> expected = Set.of("overview:view", "dish:view", "dish:price:edit", "home:config",
                "table:operate", "order:refund", "kitchen:view", "member:view", "stored:refund",
                "report:view", "account:manage", "kitchen:cancel", "report:export", "pay:config",
                "member:asset:view", "audit:tenant:view", "service:view");
        assertEquals(expected, Set.copyOf(jdbc.queryForList("SELECT perm_code FROM admin_permission", String.class)),
                "当前 DDL 字典必须与正式权限集合一致");
        assertEquals(expected, r.user().getPermissions(), "超管应获得当前全部权限，不能遗漏新增动作或混入未知动作");
        assertTrue(r.user().getPermissions().contains("dish:price:edit"));
        assertTrue(r.user().getPermissions().contains("kitchen:cancel"), "super 短路逻辑应自动拥有新增的 K09 取消票权限");
        assertNotNull(r.token());
        // BUG-c10-01：超管按建模没有角色行，roleNames 为空表（前端据此显示「超级管理员」）
        assertTrue(r.roleNames().isEmpty(), "超管无 admin_user_role 行，roleNames 应为空，实际=" + r.roleNames());
    }

    @Test
    @DisplayName("错商户号 / 错密码都必须登录失败")
    void loginRejectsBadCredential() {
        assertThrows(BizException.class,
                () -> authService.login("不存在的商户", "admin", PWD, "127.0.0.1"));
        assertThrows(BizException.class,
                () -> authService.login(MERCHANT_NO, "admin", "wrong-password", "127.0.0.1"));
        assertThrows(BizException.class,
                () -> authService.login(MERCHANT_NO, " nobody", PWD, "127.0.0.1"));
    }

    @Test
    @DisplayName("普通账号只拿到所属角色的权限点，不多给")
    void normalUserGetsRolePermissionsOnly() {
        Long staffId = fixtureStaff(81002L, merchantId, "staff1", "小张");
        accountService.assignRoles(staffId, List.of(cashierRoleId), "127.0.0.1");

        // 清理登录态后再以该账号登录
        UserContext.clear();
        TenantContext.clear();
        AdminAuthService.LoginResult r = authService.login(MERCHANT_NO, "staff1", "Staff@12345", "1.1.1.1");

        assertEquals(Set.of("dish:view"), r.user().getPermissions(),
                "收银员应当只有 dish:view，多给就是越权风险");
        assertFalse(r.user().isSuperAdmin());
        // BUG-c10-01：角色名随登录返回 —— 此前前端拿不到真实角色名，侧栏恒显 mock 的「超级管理员」
        assertEquals(List.of("收银员"), r.roleNames(),
                "staff1 只挂收银员角色，roleNames 应为 [收银员]，实际=" + r.roleNames());
    }

    @Test
    @DisplayName("铁律一：超级管理员不可禁用、不可删除")
    void superAdminCannotBeDisabledOrDeleted() {
        BizException e1 = assertThrows(BizException.class, () -> accountService.disable(superUserId, "127.0.0.1"));
        assertTrue(e1.getMessage().contains("超级管理员"), "提示要说清楚原因: " + e1.getMessage());

        BizException e2 = assertThrows(BizException.class, () -> accountService.delete(superUserId));
        assertTrue(e2.getMessage().contains("超级管理员"));

        // 确认数据没被改动
        Integer status = jdbc.queryForObject(
                "SELECT status FROM admin_user WHERE id = ?", Integer.class, superUserId);
        assertEquals(1, status, "超级管理员的状态不应被改变");
    }

    @Test
    @DisplayName("铁律二：子账号不能给自己提权")
    void cannotEscalateOwnPrivilege() {
        linkPerm(cashierRoleId,11L);
        Long staffId = fixtureStaff(81002L, merchantId, "staff2", "小李");
        // setUp 已以超管身份执行：首次分配角色也必须有操作人（user_id NOT NULL）
        accountService.assignRoles(staffId, List.of(cashierRoleId), "127.0.0.1");

        // 模拟该员工自己登录后的操作上下文
        CurrentUser cu = new CurrentUser();
        cu.setUserId(staffId);cu.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,staffId));
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.ADMIN);
        cu.setPermissions(Set.of("dish:view","account:manage"));
        UserContext.set(cu);

        // 试图把店长角色（权限更多）分配给自己 —— 必须被拦下
        BizException e = assertThrows(BizException.class,
                () -> accountService.assignRoles(staffId, List.of(managerRoleId), "127.0.0.1"));
        assertTrue(e.getMessage().contains("提权"), "提示要说明是提权被拦: " + e.getMessage());

        // 平级或降权调整应当放行
        assertDoesNotThrow(() -> accountService.assignRoles(staffId, List.of(cashierRoleId), "127.0.0.1"));

        // 由别人（超管）来提权则是允许的
        CurrentUser admin = new CurrentUser();
        admin.setUserId(superUserId);admin.setTokenType(TokenType.ADMIN);admin.setTokenVersion(0);
        admin.setMerchantId(merchantId);
        admin.setSuperAdmin(true);
        UserContext.set(admin);
        assertDoesNotThrow(() -> accountService.assignRoles(staffId, List.of(managerRoleId), "127.0.0.1"));
    }

    @Test
    @DisplayName("数据库约束：同一商户内账号名不可重复，跨商户可以重名")
    void usernameUniquePerMerchant() {
        fixtureStaff(81002L, merchantId, "sameName", "甲");
        assertThrows(DuplicateKeyException.class,
                () -> fixtureStaff(81003L, merchantId, "sameName", "乙"));
        jdbc.update("INSERT INTO merchant(merchant_no,name,status) VALUES('T0001_OTHER','唯一键合成控制',1)");
        otherMerchantId = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no='T0001_OTHER'", Long.class);
        assertDoesNotThrow(() -> fixtureStaff(81003L, otherMerchantId, "sameName", "丙"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND username='sameName'", Integer.class, merchantId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND username='sameName'", Integer.class, otherMerchantId));
    }

    @Test
    @DisplayName("创建账号仍受未配置的员工额度阻断，失败不落账号、授权或日志")
    void createRemainsClosedWithoutStaffQuota() {
        FixtureEntitlements.active(jdbc, merchantId);
        var before = new java.util.TreeMap<String, Object>();
        for (String table : List.of("admin_user", "admin_user_shop", "admin_user_role", "admin_operation_log", "opening_source_revision"))
            before.put(table, jdbc.queryForList("SELECT * FROM " + table + " WHERE merchant_id=?", merchantId));
        BizException e = assertThrows(BizException.class,
                () -> accountService.create("newStaff", "Staff@12345", "不应创建", null));
        assertEquals(3013, e.getCode());
        assertTrue(e.getMessage().contains("资源计数"), e.getMessage());
        for (var entry : before.entrySet())
            assertEquals(entry.getValue(), jdbc.queryForList("SELECT * FROM " + entry.getKey() + " WHERE merchant_id=?", merchantId), entry.getKey());
    }
}
