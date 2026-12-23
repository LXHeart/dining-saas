package com.dining.saas.module.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.entity.AdminUserRole;
import com.dining.saas.module.account.mapper.AdminRoleMapper;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.account.mapper.AdminUserRoleMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商户子账号管理（接口清单 AC01–AC06）。
 *
 * <p><b>三条铁律必须在这里硬校验</b>（方案 9.8）：
 * <ol>
 *   <li>admin（is_super=1）<b>不可删除、不可禁用、不可降级</b> —— 防止把自己锁死在系统外；</li>
 *   <li><b>子账号不能给自己提权</b>：改自己的角色时，若权限集合变大了直接拒绝；</li>
 *   <li>权限校验在服务端 —— 由 {@code @RequirePermission} 保证，前端隐藏只是体验。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAccountService {

    private final com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    private final com.dining.saas.module.merchant.service.OpeningStaffWriterTx staffWriter;
    private final AdminUserMapper adminUserMapper;
    private final com.dining.saas.security.AuthorizationMutationGuard scopeGuard;
    private final com.dining.saas.security.ShopScopeResolver scopeResolver;
    private final AdminShopScopeService shopScopes;
    private final com.dining.saas.module.account.mapper.AdminUserShopMapper scopeLinks;
    private final com.dining.saas.security.TokenRevocationService tokenRevocation;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final AdminRoleMapper adminRoleMapper;
    private final AdminPermissionService adminPermissionService;
    private final AdminAuthService adminAuthService;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * 账号视图（AC01）：<b>刻意不含 passwordHash</b> —— 哈希也属于密钥类信息，不进任何响应；
     * 带 roleIds，分配角色的弹窗直接可用。
     */
    public record AccountView(Long id, String username, String realName, Long shopId,
                              Integer isSuper, Integer status, LocalDateTime lastLoginAt,
                              List<Long> roleIds, com.dining.saas.security.ShopScope shopScope) {
    }

    public PageResult<AccountView> list(long page, long pageSize) {
        var p = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<AdminUser>(page, pageSize);
        var query=new LambdaQueryWrapper<AdminUser>().orderByAsc(AdminUser::getId);
        var scope=scopeResolver.current();
        if(scope.mode()==com.dining.saas.security.ShopScope.Mode.NONE) query.eq(AdminUser::getScopeMode,"NONE");
        else if(scope.mode()==com.dining.saas.security.ShopScope.Mode.SET) {
            // IDs come only from the verified numeric DB scope; both page and count receive the same predicate.
            String ids=scope.shopIds().stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
            query.apply("(scope_mode='NONE' OR (scope_mode='SET' AND NOT EXISTS (SELECT 1 FROM admin_user_shop s WHERE s.merchant_id=admin_user.merchant_id AND s.user_id=admin_user.id AND s.shop_id NOT IN ("+ids+"))))");
        }
        var res = adminUserMapper.selectPage(p,query);

        // 本商户全部账号-角色绑定（租户条件由拦截器注入），按账号分组，避免逐账号 N+1
        Map<Long, List<Long>> rolesByUser = adminUserRoleMapper.selectList(null).stream()
                .collect(Collectors.groupingBy(AdminUserRole::getUserId,
                        Collectors.mapping(AdminUserRole::getRoleId, Collectors.toList())));

        List<AccountView> views = res.getRecords().stream()
                .map(u -> new AccountView(u.getId(), u.getUsername(), u.getRealName(),
                        u.getShopId(), u.getIsSuper(), u.getStatus(), u.getLastLoginAt(),
                        rolesByUser.getOrDefault(u.getId(), List.of()),scopeResolver.of(u)))
                .toList();
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), views);
    }

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public Long create(String username, String rawPassword, String realName, Long shopId) {return staffWriter.closedAccountCreate(()->createWork(username,rawPassword,realName,shopId));}
    private Long createWork(String username, String rawPassword, String realName, Long shopId) {
        var permit=admission.beginExclusive();
        scopeGuard.lockAccounts(List.of());
        permit.requireResource("STAFF");
        Long merchantId = TenantContext.getTenantId();

        Long exists = adminUserMapper.selectCount(new LambdaQueryWrapper<AdminUser>()
                .eq(AdminUser::getMerchantId, merchantId)
                .eq(AdminUser::getUsername, username));
        if (exists != null && exists > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该商户下已存在同名账号");
        }

        AdminUser user = new AdminUser();
        // 子账号一律非超管；超级管理员只能由初始化 SQL 或平台开通流程创建
        user.setIsSuper(0);
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setRealName(realName);
        user.setShopId(shopId);
        user.setStatus(1);
        shopScopes.initialize(user,shopId);
        adminUserMapper.insert(user);
        if(shopId!=null) shopScopes.insert(user.getId(),shopId);
        return user.getId();
    }

    /** 铁律 1：超级管理员不可禁用（★ 高危操作，写留痕） */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void disable(Long userId, String ip) {staffWriter.disableAccount(userId,()->disableWork(userId,ip));}
    private void disableWork(Long userId, String ip) {
        AdminUser user = requireUser(userId);
        assertNotSuper(user, "超级管理员不可禁用");

        AdminUser update = new AdminUser();
        update.setId(userId);
        update.setStatus(0);
        staffWriter.accountDisable(userId);
        adminUserMapper.updateById(update);
        // R12：停用即时生效 —— bump 令牌版本，在线旧 token 立刻 401
        tokenRevocation.revokeAdmin(userId);

        adminAuthService.log("account", "disable", "admin_user", userId,
                "{\"status\":1}", "{\"status\":0}", ip);
    }

    /** 铁律 1：超级管理员不可删除 */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void delete(Long userId) {staffWriter.deleteAccount(userId,()->deleteWork(userId));}
    private void deleteWork(Long userId) {
        AdminUser user = requireUser(userId);
        assertNotSuper(user, "超级管理员不可删除");

        staffWriter.accountDelete(userId);
        adminUserRoleMapper.delete(new LambdaQueryWrapper<AdminUserRole>()
                .eq(AdminUserRole::getUserId, userId));
        scopeLinks.delete(new LambdaQueryWrapper<com.dining.saas.module.account.entity.AdminUserShop>().eq(com.dining.saas.module.account.entity.AdminUserShop::getUserId,userId));
        adminUserMapper.deleteById(userId);
        // R12：删除即吊销 —— 在线 token 立即失效
        tokenRevocation.revokeAdmin(userId);
    }

    /** AC03 编辑账号（含限定门店）。用户名/密码/is_super/status 不走这里（各有专门端点或不可改）。 */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void update(Long userId, String realName, Long shopId, String ip) {staffWriter.updateAccount(userId,()->updateWork(userId,realName,shopId,ip));}
    private void updateWork(Long userId, String realName, Long shopId, String ip) {
        AdminUser user = requireUser(userId);
        if (realName == null || realName.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "姓名必填");
        }
        if (realName.length() > 64) {
            throw new BizException(ResultCode.PARAM_ERROR, "姓名过长（最多 64 字）");
        }

        String before = "{\"realName\":\"" + esc(user.getRealName()) + "\",\"shopId\":"
                + (user.getShopId() == null ? "null" : user.getShopId()) + "}";

        if(shopId!=null && !Objects.equals(shopId,user.getShopId()))
            throw new BizException(ResultCode.PARAM_ERROR,"请通过门店授权入口修改范围，不能用旧单店字段覆盖");
        staffWriter.accountUpdate(userId,realName.trim());
        // Legacy profile update never changes explicit shop scopes.
        adminUserMapper.update(null, new LambdaUpdateWrapper<AdminUser>()
                .eq(AdminUser::getId, userId)
                .set(AdminUser::getRealName, realName.trim())
                .set(AdminUser::getShopId, user.getShopId()));

        String after = "{\"realName\":\"" + esc(realName.trim()) + "\",\"shopId\":"
                + (user.getShopId() == null ? "null" : user.getShopId()) + "}";
        adminAuthService.log("account", "update", "admin_user", userId, before, after, ip);
    }

    /** 重置密码（★ 高危操作，写留痕；哈希本身绝不进日志） */
    @org.springframework.transaction.annotation.Transactional(rollbackFor=Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void resetPassword(Long userId, String newPassword, String ip) {
        scopeGuard.requireCredentialControl(requireUser(userId));
        if (newPassword == null || newPassword.length() < 8) {
            throw new BizException(ResultCode.PARAM_ERROR, "密码至少 8 位");
        }
        AdminUser update = new AdminUser();
        update.setId(userId);
        update.setPasswordHash(passwordEncoder.encode(newPassword));
        adminUserMapper.updateById(update);
        // R12：改密后旧会话全部失效（含本人在其他设备的登录）
        tokenRevocation.revokeAdmin(userId);

        adminAuthService.log("account", "reset_pwd", "admin_user", userId,
                null, "{\"reset\":true}", ip);
    }

    /**
     * 分配角色（★ 高危操作，写留痕）。
     *
     * <p>铁律 1：超级管理员的角色不可变更（变更即等于降级）。<br>
     * 铁律 2：给自己改角色时，若新权限集合超出旧集合 —— 即提权 —— 直接拒绝。
     */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void assignRoles(Long userId, List<Long> roleIds, String ip) {staffWriter.assignAccountRoles(userId,roleIds,copy->assignRolesWork(userId,copy,ip));}
    private void assignRolesWork(Long userId, List<Long> roleIds, String ip) {
        Long merchantId = TenantContext.getTenantId();
        AdminUser user = requireUser(userId);
        assertNotSuper(user, "超级管理员的角色不可变更（不可降级）");

        // 角色必须属于本商户（selectBatchIds 的租户条件由拦截器注入），
        // 否则会出现「指向别家角色的脏绑定」—— 权限上占不到便宜，但数据是错的
        if (roleIds != null && !roleIds.isEmpty()) {
            Set<Long> distinct = new HashSet<>(roleIds);
            int found = adminRoleMapper.selectBatchIds(distinct).size();
            if (found != distinct.size()) {
                throw new BizException(ResultCode.BIZ_ERROR,
                        "部分角色不存在或不属于当前商户，请刷新角色列表后重试");
            }
        }

        Set<Long> newPermIds = new HashSet<>(
                adminPermissionService.permIdsOfRoles(merchantId, roleIds));
        Set<Long> oldPermIds = new HashSet<>(adminPermissionService.permIdsOfRoles(
                merchantId, adminPermissionService.roleIdsOfUser(userId, merchantId)));

        scopeGuard.requirePermissionGrant(newPermIds);
        Long currentUserId = UserContext.getUserId();
        if (Objects.equals(currentUserId, userId)) {
            scopeGuard.requireNoPermissionGain(oldPermIds,newPermIds);
        }

        List<Long> before = adminPermissionService.roleIdsOfUser(userId, merchantId);
        staffWriter.accountRoles(userId,roleIds);

        adminUserRoleMapper.delete(new LambdaQueryWrapper<AdminUserRole>()
                .eq(AdminUserRole::getUserId, userId));

        if (roleIds != null) {
            for (Long roleId : roleIds) {
                AdminUserRole ur = new AdminUserRole();
                ur.setUserId(userId);
                ur.setRoleId(roleId);
                adminUserRoleMapper.insert(ur);
            }
        }

        adminAuthService.log("account", "assign_roles", "admin_user", userId,
                before == null ? "[]" : before.toString(), roleIds == null ? "[]" : roleIds.toString(), ip);

        // R12：目标用户权限集已变，旧 token 里烧的权限作废
        tokenRevocation.revokeAdmin(userId);
    }

    private AdminUser requireUser(Long userId) {
        AdminUser user = (staffWriter.active()?staffWriter.withAccountLocks(()->scopeGuard.lockAccounts(List.of(userId))):scopeGuard.lockAccounts(List.of(userId))).get(userId);
        if (user == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "账号不存在");
        }
        if(staffWriter.active())staffWriter.authorize();
        return user;
    }

    private void assertNotSuper(AdminUser user, String message) {
        com.dining.saas.security.StaffMutationRules.notSuper(user.getIsSuper(),ResultCode.FORBIDDEN.getCode(),message);
    }

    /** 日志 JSON 片段转义：姓名是用户输入，带引号/换行时裸拼会让 JSON 列插入失败 */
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
