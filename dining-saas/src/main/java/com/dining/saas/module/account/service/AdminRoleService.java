package com.dining.saas.module.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.account.entity.AdminPermission;
import com.dining.saas.module.account.entity.AdminRole;
import com.dining.saas.module.account.entity.AdminRolePermission;
import com.dining.saas.module.account.entity.AdminUserRole;
import com.dining.saas.module.account.mapper.AdminPermissionMapper;
import com.dining.saas.module.account.mapper.AdminRoleMapper;
import com.dining.saas.module.account.mapper.AdminRolePermissionMapper;
import com.dining.saas.module.account.mapper.AdminUserRoleMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 商户级角色管理（接口清单 AC07–AC11）。
 *
 * <p>与 {@link AdminAccountService} 共用同一套铁律（方案 9.8）：
 * <ol>
 *   <li>{@code is_super=1} 的角色<b>不可删除、不可改性质</b> —— super 账号的权限来自
 *       {@link AdminPermissionService#loadPermissionCodes} 直接短路返回全部权限点，
 *       与角色绑定无关，所以也不允许给 super 角色绑权限；</li>
 *   <li><b>不能给自己提权</b>：给自己所属的角色加权限点，效果等同于给自己提权，
 *       {@link #bindPermissions} 里同样硬校验（见清单 6 章规则 2 的「修改角色/权限接口」）；</li>
 *   <li>权限校验在服务端 —— 控制器一律 {@code @RequirePermission("account:manage")}。</li>
 * </ol>
 *
 * <p>内置角色（DDL 预置的 owner/manager/cashier/waiter/kitchen）<b>禁止删除</b>，
 * 编码在创建时保留，防止商户自建同名角色绕过删除保护。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminRoleService {

    /** DDL 预置的内置角色编码（admin_role.role_code 注释）。内置角色禁止删，编码保留 */
    private static final Set<String> BUILTIN_ROLE_CODES = com.dining.saas.security.StaffMutationRules.BUILTIN_ROLES;

    private final AdminRoleMapper adminRoleMapper;
    private final com.dining.saas.module.merchant.service.OpeningStaffWriterTx staffWriter;
    private final com.dining.saas.security.AuthorizationMutationGuard scopeGuard;
    private final AdminRolePermissionMapper adminRolePermissionMapper;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final AdminPermissionMapper adminPermissionMapper;
    private final AdminPermissionService adminPermissionService;
    private final AdminAuthService adminAuthService;
    private final com.dining.saas.security.TokenRevocationService tokenRevocation;

    /** 角色视图（AC07）：带 permIds，角色管理页的编辑弹窗直接可用 */
    public record RoleView(Long id, String roleCode, String name,
                           Integer isSuper, String remark, List<Long> permIds) {
    }

    /* ==================== AC07 列表 ==================== */

    public List<RoleView> list() {
        List<AdminRole> roles = adminRoleMapper.selectList(
                new LambdaQueryWrapper<AdminRole>().orderByAsc(AdminRole::getId));
        if (roles.isEmpty()) {
            return List.of();
        }
        // 一次取全本商户的角色-权限绑定（租户条件由拦截器注入），避免逐角色 N+1
        Map<Long, List<Long>> byRole = adminRolePermissionMapper.selectList(null).stream()
                .collect(Collectors.groupingBy(AdminRolePermission::getRoleId,
                        Collectors.mapping(AdminRolePermission::getPermId, Collectors.toList())));
        return roles.stream()
                .map(r -> new RoleView(r.getId(), r.getRoleCode(), r.getName(),
                        r.getIsSuper(), r.getRemark(),
                        byRole.getOrDefault(r.getId(), List.of())))
                .toList();
    }

    /* ==================== AC08 新建 ==================== */

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public Long create(String roleCode, String name, String remark, String ip) {return staffWriter.createRole(()->createWork(roleCode,name,remark,ip));}
    private Long createWork(String roleCode, String name, String remark, String ip) {
        staffWriter.withAccountLocks(()->scopeGuard.lockAccounts(List.of()));staffWriter.authorize();
        String code = validateCode(roleCode);
        com.dining.saas.security.StaffMutationRules.customRole(code);
        if (name == null || name.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "角色名称必填");
        }
        if (name.length() > 64) {
            throw new BizException(ResultCode.PARAM_ERROR, "角色名称过长（最多 64 字）");
        }

        Long exists = adminRoleMapper.selectCount(new LambdaQueryWrapper<AdminRole>()
                .eq(AdminRole::getRoleCode, code));
        if (exists != null && exists > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "已存在同编码的角色：" + code);
        }

        AdminRole role = new AdminRole();
        // 接口创建的角色一律非 super —— super 角色只能由初始化 SQL 产生
        role.setIsSuper(0);
        role.setRoleCode(code);
        role.setName(name.trim());
        role.setRemark(remark);
        staffWriter.roleCreate(role);
        adminRoleMapper.insert(role);

        adminAuthService.log("account", "role_create", "admin_role", role.getId(),
                null, "{\"name\":\"" + esc(role.getName()) + "\"}", ip);
        log.info("role created: merchant={}, role={}, operator={}",
                TenantContext.peekTenantId(), role.getId(), UserContext.getUserId());
        return role.getId();
    }

    /* ==================== AC09 编辑 ==================== */

    /**
     * 只允许改名与备注。<b>roleCode 与 is_super 一律不可改</b>：
     * 编码是对外稳定标识，is_super 改动即是角色降级/提级，两条都走硬校验。
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void update(Long roleId, String name, String remark, String ip) {staffWriter.updateRole(roleId,()->updateWork(roleId,name,remark,ip));}
    private void updateWork(Long roleId, String name, String remark, String ip) {
        lockRoleActors(roleId);
        AdminRole role = requireRole(roleId);
        if (name == null || name.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "角色名称必填");
        }
        if (name.length() > 64) {
            throw new BizException(ResultCode.PARAM_ERROR, "角色名称过长（最多 64 字）");
        }

        String before = "{\"name\":\"" + esc(role.getName()) + "\"}";

        AdminRole up = new AdminRole();
        up.setId(roleId);
        up.setName(name.trim());
        up.setRemark(remark);
        staffWriter.roleUpdate(roleId,name.trim(),remark);
        adminRoleMapper.updateById(up);

        adminAuthService.log("account", "role_update", "admin_role", roleId,
                before, "{\"name\":\"" + esc(name.trim()) + "\"}", ip);
    }

    /* ==================== AC10 删除 ==================== */

    /**
     * 删除角色。三道闸：
     * <ol>
     *   <li>super 角色不可删（铁律 1 的角色面）；</li>
     *   <li>内置角色禁止删（清单 AC10）；</li>
     *   <li>仍绑定着账号的角色不可删 —— 强删等于静默没收这些账号的全部权限，
     *       必须先解绑（对照 S09 删除桌台前校验无进行中会话的做法）。</li>
     * </ol>
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void delete(Long roleId, String ip) {staffWriter.deleteRole(roleId,()->deleteWork(roleId,ip));}
    private void deleteWork(Long roleId, String ip) {
        lockRoleActors(roleId);
        AdminRole role = requireRole(roleId);
        com.dining.saas.security.StaffMutationRules.notSuper(role.getIsSuper(),2003,"超级管理员角色不可删除");
        com.dining.saas.security.StaffMutationRules.deletableRoleCode(role.getRoleCode(),role.getName());

        Long inUse = adminUserRoleMapper.selectCount(new LambdaQueryWrapper<AdminUserRole>()
                .eq(AdminUserRole::getRoleId, roleId));
        com.dining.saas.security.StaffMutationRules.unusedRole(inUse==null?0:inUse);

        staffWriter.roleDelete(roleId);
        adminRolePermissionMapper.delete(new LambdaQueryWrapper<AdminRolePermission>()
                .eq(AdminRolePermission::getRoleId, roleId));
        adminRoleMapper.deleteById(roleId);
        // R12：角色删除等同降权 —— 持有者旧 token 立即失效（重新登录取新权限集）
        tokenRevocation.revokeAdminsOfRole(roleId);

        adminAuthService.log("account", "role_delete", "admin_role", roleId,
                "{\"roleCode\":\"" + role.getRoleCode() + "\",\"name\":\"" + esc(role.getName()) + "\"}",
                null, ip);
        log.warn("role deleted: merchant={}, role={}, operator={}",
                TenantContext.peekTenantId(), roleId, UserContext.getUserId());
    }

    /* ==================== AC11 绑定权限点（★ 高危） ==================== */

    /**
     * 全量覆盖式绑定权限点（幂等：重复提交同一集合结果不变）。
     *
     * <p>铁律 2 在这里的形态：给自己所属的角色<b>增加</b>权限点，
     * 与给自己分配高权限角色是同一件事，必须拦。
     *
     * @param permIds 权限点字典 ID 列表（admin_permission.id）；空列表 = 清空该角色全部权限
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void bindPermissions(Long roleId, List<Long> permIds, String ip) {staffWriter.bindRolePermissions(roleId,permIds,copy->bindPermissionsWork(roleId,copy,ip));}
    private void bindPermissionsWork(Long roleId, List<Long> permIds, String ip) {
        Long merchantId = TenantContext.getTenantId();
        lockRoleActors(roleId);
        AdminRole role = requireRole(roleId);
        com.dining.saas.security.StaffMutationRules.notSuper(role.getIsSuper(),3000,"超级管理员自动拥有全部权限点，无需也不能按角色绑定");

        // 去重 + 字典校验：绑一个不存在的权限点，等于把 403 写进数据库
        Set<Long> newPermIds = permIds == null ? Set.of() : new LinkedHashSet<>(permIds);
        if (!newPermIds.isEmpty()) {
            List<Long> found = adminPermissionMapper.selectBatchIds(newPermIds).stream()
                    .map(AdminPermission::getId).toList();
            Set<Long> unknown = new TreeSet<>(newPermIds);
            unknown.removeAll(found);
            if (!unknown.isEmpty()) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "权限点不存在：" + unknown + "，请以 /admin/permission/list 返回的字典为准");
            }
        }

        List<Long> oldPermIds = new ArrayList<>(adminPermissionService.permIdsOfRoles(
                merchantId, List.of(roleId)));

        scopeGuard.requirePermissionGrant(newPermIds);
        assertNoSelfEscalation(merchantId, roleId, newPermIds);

        staffWriter.rolePermissions(roleId,newPermIds);
        // 覆盖式重绑：先删后插，重复提交同一集合结果不变
        adminRolePermissionMapper.delete(new LambdaQueryWrapper<AdminRolePermission>()
                .eq(AdminRolePermission::getRoleId, roleId));
        for (Long permId : newPermIds) {
            AdminRolePermission rp = new AdminRolePermission();
            rp.setRoleId(roleId);
            rp.setPermId(permId);
            adminRolePermissionMapper.insert(rp);
        }

        // ★ 高危操作：before/after 用 code 而不是 ID，人能直接读
        adminAuthService.log("account", "role_grant", "admin_role", roleId,
                toJson(oldPermIds), toJson(List.copyOf(newPermIds)), ip);
        // R12：权限集烧在 JWT 里，重绑后旧 token 里的权限已过期 —— 持有者全部下线重登
        tokenRevocation.revokeAdminsOfRole(roleId);
        log.info("role perms rebound: merchant={}, role={}, {} -> {}, operator={}",
                merchantId, roleId, oldPermIds, newPermIds, UserContext.getUserId());
    }

    /**
     * 铁律 2：当前登录者若持有该角色，重绑后的有效权限集合不允许超出重绑前 ——
     * 超出即为给自己提权（FORBIDDEN）。super 登录者不查角色表、天然短路。
     */
    private void assertNoSelfEscalation(Long merchantId, Long roleId, Set<Long> newPermIds) {
        Long currentUserId = UserContext.getUserId();
        if (currentUserId == null) {
            return;
        }
        List<Long> myRoles = adminPermissionService.roleIdsOfUser(currentUserId, merchantId);
        if (!myRoles.contains(roleId)) {
            return;
        }

        Set<Long> oldEffective = new HashSet<>(adminPermissionService.permIdsOfRoles(
                merchantId, myRoles));
        Set<Long> candidate = new HashSet<>(adminPermissionService.permIdsOfRoles(
                merchantId, myRoles.stream().filter(r -> !Objects.equals(r, roleId)).toList()));
        candidate.addAll(newPermIds);

        scopeGuard.requireNoPermissionGain(oldEffective,candidate);
    }

    /* ==================== helpers ==================== */

    /** 按主键查角色；租户条件由拦截器注入，跨商户的 roleId 查不到，按「不存在」处理 */
    private void lockRoleActors(Long roleId) {
        staffWriter.withAccountLocks(()->{
        scopeGuard.tenantLock();
        List<Long> affected=adminUserRoleMapper.selectList(new LambdaQueryWrapper<AdminUserRole>()
                .eq(AdminUserRole::getRoleId,roleId)).stream().map(AdminUserRole::getUserId).distinct().toList();
        return scopeGuard.lockAccounts(affected);});staffWriter.authorize();
    }

    private AdminRole requireRole(Long roleId) {
        AdminRole role = adminRoleMapper.selectById(roleId);
        if (role == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "角色不存在");
        }
        return role;
    }

    private String validateCode(String roleCode) {
        return com.dining.saas.security.StaffMutationRules.roleCode(roleCode);
    }

    /** 权限点集合 → 可读 JSON（日志用）。ID 换成 code，排查时不用再查字典 */
    private String toJson(List<Long> permIds) {
        if (permIds == null || permIds.isEmpty()) {
            return "[]";
        }
        Set<String> codes = adminPermissionService.permCodesOfIds(new HashSet<>(permIds));
        return codes.stream().sorted().collect(Collectors.joining("\", \"", "[\"", "\"]"));
    }

    /** 日志 JSON 片段转义：角色名是用户输入，带引号/换行时裸拼会让 JSON 列插入失败 */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
