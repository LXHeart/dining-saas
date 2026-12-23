package com.dining.saas.module.account.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.account.service.AdminRoleService;
import com.dining.saas.module.account.service.AdminRoleService.RoleView;
import com.dining.saas.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 商户级角色管理（接口清单 AC07–AC11）。
 *
 * <p>这组接口改的是「权限长什么样」本身 —— 和账号管理一样，
 * 是整个后台里最不该省略服务端校验的地方，一律 {@code @RequirePermission("account:manage")}。
 *
 * <p>AC11 绑定权限点标了 ★（高危）：服务端强制写操作日志（before/after 权限集合），
 * 二次确认由前端负责。
 */
@RestController
@RequestMapping("/admin/role")
@RequiredArgsConstructor
public class AdminRoleController {

    private final AdminRoleService roleService;

    public record CreateRoleRequest(String roleCode, String name, String remark) {
    }

    public record UpdateRoleRequest(String name, String remark) {
    }

    /** AC07 角色列表（含各角色已绑定的权限点 ID） */
    @GetMapping("/list")
    @RequirePermission("account:manage")
    public Result<List<RoleView>> list() {
        return Result.ok(roleService.list());
    }

    /** AC08 新建角色 */
    @PostMapping
    @RequirePermission("account:manage")
    public Result<Long> create(@RequestBody CreateRoleRequest req, HttpServletRequest http) {
        return Result.ok(roleService.create(req.roleCode(), req.name(), req.remark(),
                http.getRemoteAddr()));
    }

    /** AC09 编辑角色（仅名称/备注；编码与 is_super 不可改） */
    @PutMapping("/{id}")
    @RequirePermission("account:manage")
    public Result<Void> update(@PathVariable Long id, @RequestBody UpdateRoleRequest req,
                               HttpServletRequest http) {
        roleService.update(id, req.name(), req.remark(), http.getRemoteAddr());
        return Result.ok(null);
    }

    /** AC10 删除角色（内置角色禁止删；仍绑定账号的角色先解绑） */
    @DeleteMapping("/{id}")
    @RequirePermission("account:manage")
    public Result<Void> delete(@PathVariable Long id, HttpServletRequest http) {
        roleService.delete(id, http.getRemoteAddr());
        return Result.ok(null);
    }

    /**
     * AC11 绑定权限点（★ 高危，全量覆盖式）。
     * 请求体即权限点 ID 数组：{@code [1,2,3]}；空数组 = 清空。
     */
    @PutMapping("/{id}/permissions")
    @RequirePermission("account:manage")
    public Result<Void> bindPermissions(@PathVariable Long id, @RequestBody List<Long> permIds,
                                        HttpServletRequest http) {
        roleService.bindPermissions(id, permIds, http.getRemoteAddr());
        return Result.ok(null);
    }
}
