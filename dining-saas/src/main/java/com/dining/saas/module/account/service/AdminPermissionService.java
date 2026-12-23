package com.dining.saas.module.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.module.account.entity.AdminPermission;
import com.dining.saas.module.account.entity.AdminRolePermission;
import com.dining.saas.module.account.entity.AdminUserRole;
import com.dining.saas.module.account.mapper.AdminPermissionMapper;
import com.dining.saas.module.account.mapper.AdminRolePermissionMapper;
import com.dining.saas.module.account.mapper.AdminUserRoleMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 权限点加载。登录签发 token 与"判断是否给自己提权"共用同一套逻辑，避免两边口径不一致。
 */
@Service
@RequiredArgsConstructor
public class AdminPermissionService {

    private final AdminUserRoleMapper adminUserRoleMapper;
    private final AdminRolePermissionMapper adminRolePermissionMapper;
    private final AdminPermissionMapper adminPermissionMapper;

    /** 全部权限点 code（is_super 用） */
    public Set<String> allPermCodes() {
        return adminPermissionMapper.selectList(null).stream()
                .map(AdminPermission::getPermCode)
                .collect(Collectors.toSet());
    }

    /**
     * 加载某账号的权限点集合。
     *
     * <p><b>is_super 直接返回全部权限点</b>，而不是它勾选的那些 ——
     * 这样将来新增权限点时 admin 自动拥有，不会因为漏勾而把自己卡住。
     */
    public Set<String> loadPermissionCodes(Long userId, Long merchantId, boolean superAdmin) {
        return loadPermissionCodes(userId,merchantId,superAdmin,false);
    }
    public Set<String> loadPermissionCodes(Long userId,Long merchantId,boolean superAdmin,boolean currentRead) {
        if (superAdmin) {
            return allPermCodes();
        }
        List<Long> roleIds = adminUserRoleMapper.selectList(
                        new LambdaQueryWrapper<AdminUserRole>()
                                .eq(AdminUserRole::getMerchantId, merchantId)
                                .eq(AdminUserRole::getUserId, userId).last(currentRead,"FOR SHARE"))
                .stream().map(AdminUserRole::getRoleId).toList();

        if (roleIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> permIds = permIdsOfRoles(merchantId, roleIds,currentRead);
        if (permIds.isEmpty()) {
            return Set.of();
        }
        return adminPermissionMapper.selectBatchIds(permIds).stream()
                .map(AdminPermission::getPermCode)
                .collect(Collectors.toSet());
    }

    /** 一组角色对应的权限点 ID */
    public Set<Long> permIdsOfRoles(Long merchantId, List<Long> roleIds) {
        return permIdsOfRoles(merchantId,roleIds,false);
    }
    private Set<Long> permIdsOfRoles(Long merchantId,List<Long> roleIds,boolean currentRead) {
        if (roleIds == null || roleIds.isEmpty()) {
            return Set.of();
        }
        return adminRolePermissionMapper.selectList(
                        new LambdaQueryWrapper<AdminRolePermission>()
                                .eq(AdminRolePermission::getMerchantId, merchantId)
                                .in(AdminRolePermission::getRoleId, roleIds).last(currentRead,"FOR SHARE"))
                .stream().map(AdminRolePermission::getPermId)
                .collect(Collectors.toSet());
    }

    /** 一组权限点 ID 对应的 code */
    public Set<String> permCodesOfIds(Set<Long> permIds) {
        if (permIds == null || permIds.isEmpty()) {
            return Set.of();
        }
        return adminPermissionMapper.selectBatchIds(permIds).stream()
                .map(AdminPermission::getPermCode)
                .collect(Collectors.toSet());
    }

    /** 某账号的角色 ID */
    public List<Long> roleIdsOfUser(Long userId, Long merchantId) {
        return adminUserRoleMapper.selectList(
                        new LambdaQueryWrapper<AdminUserRole>()
                                .eq(AdminUserRole::getMerchantId, merchantId)
                                .eq(AdminUserRole::getUserId, userId))
                .stream().map(AdminUserRole::getRoleId).toList();
    }
}
