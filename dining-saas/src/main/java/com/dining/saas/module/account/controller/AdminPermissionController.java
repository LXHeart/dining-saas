package com.dining.saas.module.account.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.Result;
import com.dining.saas.module.account.entity.AdminPermission;
import com.dining.saas.module.account.mapper.AdminPermissionMapper;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 权限点字典（接口清单 AC12）。
 *
 * <p>{@code admin_permission} 是<b>系统级只读字典</b>（不带 merchant_id，
 * 已登记在 {@code MybatisPlusConfig} 的租户忽略名单里）——
 * 这里只读不写，新增权限点只能走 DDL 变更，防止商户自造权限点绕过 {@code GuardTest} 的字典校验。
 */
@RestController
@RequestMapping("/admin/permission")
@RequiredArgsConstructor
public class AdminPermissionController {

    private final AdminPermissionMapper permissionMapper;

    @GetMapping("/list")
    @RequirePermission("account:manage")
    public Result<List<AdminPermission>> list() {
        return Result.ok(permissionMapper.selectList(
                new LambdaQueryWrapper<AdminPermission>().orderByAsc(AdminPermission::getSort)));
    }
}
