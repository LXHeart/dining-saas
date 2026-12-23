package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.service.AdminAccountService;
import com.dining.saas.module.account.service.AdminRoleService;
import com.dining.saas.module.account.service.AdminRoleService.RoleView;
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

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 角色 CRUD 与权限绑定（AC07–AC11）—— 把删除保护与「不能给自己提权」钉成护栏。
 *
 * <p>与 {@link AdminAccountTest} 同一套铁律的角色面：
 * 内置角色禁止删、super 角色不可删不可绑权限、给自己持有的角色加权限点 = 提权。
 */
@SpringBootTest
@DisplayName("角色管理与权限绑定（RBAC）")
class AdminRoleTest {
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate staffGate;
    com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch staffLaunch;
    @BeforeEach void attachStaffPermit(){staffLaunch=com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch.attach(staffGate,jdbc);}
    @AfterEach void closeStaffPermit(){if(staffLaunch!=null)staffLaunch.close();}


    private static final String MERCHANT_NO = "TRBAC1";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private AdminRoleService roleService;
    @Autowired
    private AdminAccountService accountService;

    private Long merchantId;
    private Long staffId;
    private Long superRoleId;
    private Long builtinRoleId;
    private Long customRoleId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        // 常量拼 SQL，无注入面
        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '角色测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // super 角色（不可删、不可绑权限）
        superRoleId = 83001L;
        jdbc.update("INSERT INTO admin_role (id, merchant_id, role_code, name, is_super)"
                + " VALUES (?,?,?,?,1)", superRoleId, merchantId, "owner", "超级管理员");

        // 内置编码角色（禁止删）
        builtinRoleId = 83002L;
        jdbc.update("INSERT INTO admin_role (id, merchant_id, role_code, name, is_super)"
                + " VALUES (?,?,?,?,0)", builtinRoleId, merchantId, "cashier", "收银员(内置)");

        // 自定义角色（可删可改）
        customRoleId = 83003L;
        jdbc.update("INSERT INTO admin_role (id, merchant_id, role_code, name, is_super)"
                + " VALUES (?,?,?,?,0)", customRoleId, merchantId, "shift_lead", "值班主管");

        // 值班主管：dish:view(2)
        linkPerm(customRoleId, 2L);

        // 持有该角色的普通账号
        TenantContext.setTenantId(merchantId);
        FixtureActors.admin(jdbc,merchantId,999L);
        // Synthetic existing account; public account.create remains closed by STAFF admission.
        staffId = 83007L;
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode)"
                + " VALUES(?,?,'roleStaff','unused-role-test-password','小王',0,1,'NONE')", staffId, merchantId);
        jdbc.update("INSERT INTO admin_user_role (id, merchant_id, user_id, role_id)"
                        + " VALUES (?,?,?,?)",
                83004L, merchantId, staffId, customRoleId);
    }

    private void linkPerm(Long roleId, Long permId) {
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND role_id=? AND perm_id=?",
                merchantId, roleId, permId);
        jdbc.update("INSERT INTO admin_role_permission (id, merchant_id, role_id, perm_id)"
                        + " VALUES (?,?,?,?)",
                91000L + roleId * 10 + permId, merchantId, roleId, permId);
    }

    private List<Long> permIdsOf(Long roleId) {
        return jdbc.queryForList(
                "SELECT perm_id FROM admin_role_permission WHERE merchant_id=? AND role_id=?",
                Long.class, merchantId, roleId);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
        TenantContext.clear();
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user_role WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user_shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_role WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    private void loginAs(Long userId, boolean superAdmin, Set<String> perms) {
        UserContext.clear();
        if(superAdmin) {FixtureActors.admin(jdbc,merchantId,userId);return;}
        CurrentUser cu = new CurrentUser();
        cu.setUserId(userId);cu.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,userId));
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.ADMIN);
        cu.setSuperAdmin(superAdmin);
        cu.setPermissions(orEmpty(perms));
        UserContext.set(cu);
    }

    private static Set<String> orEmpty(Set<String> perms) {
        return perms == null ? Set.of() : perms;
    }

    /* ==================== AC07 / AC08 ==================== */

    @Test
    @DisplayName("新建自定义角色成功；列表带 permIds；重编码与内置编码被拒")
    void createAndList() {
        loginAs(999L, true, null);

        Long id = roleService.create("night_shift", "夜班员", "只上夜班", "127.0.0.1");
        assertNotNull(id);

        List<RoleView> views = roleService.list();
        RoleView night = views.stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow();
        assertEquals("night_shift", night.roleCode());
        assertEquals(0, night.isSuper());

        // 内置编码保留
        BizException e1 = assertThrows(BizException.class,
                () -> roleService.create("manager", "自建店长", null, "127.0.0.1"));
        assertTrue(e1.getMessage().contains("内置"), e1.getMessage());

        // 同编码重复
        BizException e2 = assertThrows(BizException.class,
                () -> roleService.create("night_shift", "又一个夜班", null, "127.0.0.1"));
        assertTrue(e2.getMessage().contains("同编码"), e2.getMessage());

        // 非法编码
        assertThrows(BizException.class,
                () -> roleService.create("Bad-Code", "非法编码", null, "127.0.0.1"));
    }

    @Test
    @DisplayName("AC07 列表能读到预置角色的权限绑定")
    void listCarriesPermBindings() {
        loginAs(999L, true, null);
        RoleView custom = roleService.list().stream()
                .filter(v -> v.id().equals(customRoleId)).findFirst().orElseThrow();
        assertEquals(List.of(2L), custom.permIds(), "预绑的 dish:view(2) 应当出现在列表里");
    }

    /* ==================== AC09 ==================== */

    @Test
    @DisplayName("编辑只改名称与备注，编码与 is_super 不随之变化")
    void updateOnlyTouchesNameAndRemark() {
        loginAs(999L, true, null);
        roleService.update(customRoleId, "值班长", "改名了", "127.0.0.1");

        String code = jdbc.queryForObject(
                "SELECT role_code FROM admin_role WHERE id = ?", String.class, customRoleId);
        Integer isSuper = jdbc.queryForObject(
                "SELECT is_super FROM admin_role WHERE id = ?", Integer.class, customRoleId);
        String name = jdbc.queryForObject(
                "SELECT name FROM admin_role WHERE id = ?", String.class, customRoleId);

        assertEquals("shift_lead", code, "编码是对外稳定标识，不允许被改名动作带走");
        assertEquals(0, isSuper);
        assertEquals("值班长", name);

        // 空名称拒绝
        assertThrows(BizException.class,
                () -> roleService.update(customRoleId, "  ", null, "127.0.0.1"));
    }

    /* ==================== AC10 ==================== */

    @Test
    @DisplayName("删除三道闸：内置角色禁删、super 角色禁删、占用中禁删；空角色可删且清绑定")
    void deleteGuards() {
        loginAs(999L, true, null);

        BizException eBuiltin = assertThrows(BizException.class,
                () -> roleService.delete(builtinRoleId, "127.0.0.1"));
        assertTrue(eBuiltin.getMessage().contains("内置"), eBuiltin.getMessage());

        BizException eSuper = assertThrows(BizException.class,
                () -> roleService.delete(superRoleId, "127.0.0.1"));
        assertTrue(eSuper.getMessage().contains("超级管理员"), eSuper.getMessage());

        BizException eInUse = assertThrows(BizException.class,
                () -> roleService.delete(customRoleId, "127.0.0.1"));
        assertTrue(eInUse.getMessage().contains("绑定"), eInUse.getMessage());

        // 解绑后可删；角色-权限绑定一并清掉
        jdbc.update("DELETE FROM admin_user_role WHERE merchant_id=? AND role_id=?",
                merchantId, customRoleId);
        linkPerm(customRoleId, 1L);
        assertDoesNotThrow(() -> roleService.delete(customRoleId, "127.0.0.1"));
        assertEquals(0, permIdsOf(customRoleId).size(), "删除角色必须连带清掉权限绑定");
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_role WHERE id = ?", Integer.class, customRoleId);
        assertEquals(0, cnt);
    }

    /* ==================== AC11 ==================== */

    @Test
    @DisplayName("绑定权限点为全量覆盖：重绑替换、空数组清空、未知权限点被拒、super 角色不可绑")
    void bindPermissionsSemantics() {
        loginAs(999L, true, null);

        roleService.bindPermissions(customRoleId, List.of(1L, 2L), "127.0.0.1");
        assertEquals(Set.of(1L, 2L), Set.copyOf(permIdsOf(customRoleId)));

        // 重复提交同一集合 → 结果不变（幂等）
        roleService.bindPermissions(customRoleId, List.of(1L, 2L), "127.0.0.1");
        assertEquals(Set.of(1L, 2L), Set.copyOf(permIdsOf(customRoleId)));

        // 重绑替换
        roleService.bindPermissions(customRoleId, List.of(2L, 3L), "127.0.0.1");
        assertEquals(Set.of(2L, 3L), Set.copyOf(permIdsOf(customRoleId)));

        // 未知权限点
        BizException eUnknown = assertThrows(BizException.class,
                () -> roleService.bindPermissions(customRoleId, List.of(2L, 9999L), "127.0.0.1"));
        assertTrue(eUnknown.getMessage().contains("9999"), eUnknown.getMessage());
        assertEquals(Set.of(2L, 3L), Set.copyOf(permIdsOf(customRoleId)), "失败的绑定不能留下半套数据");

        // 空数组清空
        roleService.bindPermissions(customRoleId, List.of(), "127.0.0.1");
        assertEquals(0, permIdsOf(customRoleId).size());

        // super 角色不可绑
        BizException eSuper = assertThrows(BizException.class,
                () -> roleService.bindPermissions(superRoleId, List.of(1L), "127.0.0.1"));
        assertTrue(eSuper.getMessage().contains("超级管理员"), eSuper.getMessage());
    }

    @Test
    @DisplayName("铁律二（角色面）：给自己持有的角色加权限点 = 给自己提权，必须拦")
    void cannotEscalateViaOwnRolePerms() {
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(83005,?,'test_grantor','Grantor')",merchantId);
        linkPerm(83005L,11L);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(83006,?,?,83005)",merchantId,staffId);
        // 员工本人（当前只有 dish:view）
        loginAs(staffId, false, Set.of("dish:view","account:manage"));

        // 给自己的角色加 report:view(10) → 提权，拒绝
        BizException e = assertThrows(BizException.class,
                () -> roleService.bindPermissions(customRoleId, List.of(2L, 10L), "127.0.0.1"));
        assertTrue(e.getMessage().contains("提权"), e.getMessage());
        assertEquals(List.of(2L), permIdsOf(customRoleId), "被拦下的绑定不能落库");

        // 平级重绑（集合不变）与缩权（清空）都放行
        assertDoesNotThrow(() ->
                roleService.bindPermissions(customRoleId, List.of(2L), "127.0.0.1"));
        loginAs(staffId,false,Set.of("dish:view","account:manage"));
        assertDoesNotThrow(() ->
                roleService.bindPermissions(customRoleId, List.of(), "127.0.0.1"));

        // 别人（超管）来扩权则允许
        loginAs(888L, true, null);
        assertDoesNotThrow(() ->
                roleService.bindPermissions(customRoleId, List.of(2L, 10L), "127.0.0.1"));
    }

    /* ==================== AC01 / AC03（随本域修的账号面） ==================== */

    @Test
    @DisplayName("AC01 列表视图不含 passwordHash；AC03 改姓名保留明确范围，null 不升权")
    void accountListSafeViewAndUpdate() {
        loginAs(999L, true, null);

        var page = accountService.list(1, 20);
        assertFalse(page.getRecords().isEmpty());
        // 视图结构上就没有 passwordHash —— 哈希同属密钥类信息，不进任何响应
        assertTrue(java.util.Arrays.stream(
                        com.dining.saas.module.account.service.AdminAccountService.AccountView.class
                                .getRecordComponents())
                .noneMatch(c -> c.getName().toLowerCase().contains("password")),
                "账号视图不允许出现密码类字段");
        var me = page.getRecords().stream()
                .filter(v -> v.id().equals(staffId)).findFirst().orElseThrow();
        assertTrue(me.roleIds().contains(customRoleId), "列表应当带出账号的角色绑定");

        // Profile edits preserve explicit scope; legacy shopId cannot silently rewrite authorization.
        assertThrows(BizException.class,()->accountService.update(staffId,"老王",666L,"127.0.0.1"));
        accountService.update(staffId,"老王",null,"127.0.0.1");
        assertEquals("老王",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,staffId));
        assertEquals("NONE",jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,staffId));

        // 空姓名拒绝
        assertThrows(BizException.class,
                () -> accountService.update(staffId, "", null, "127.0.0.1"));
    }
}
