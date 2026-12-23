package com.dining.saas.module.account.controller;

import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.module.account.service.AdminAccountService;
import com.dining.saas.module.account.service.AdminAccountService.AccountView;
import com.dining.saas.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 账号管理（接口清单 AC01–AC06）。
 *
 * <p>每个接口都带 {@code @RequirePermission("account:manage")} ——
 * 这是整个后台里<b>最不该省略校验</b>的一组接口：
 * 一旦子账号能改别人的权限，权限体系就等于不存在了。
 *
 * <p>角色 CRUD（AC07–AC11）在 {@link AdminRoleController}，
 * 权限点字典（AC12）在 {@link AdminPermissionController} —— 路径按清单分别为
 * {@code /admin/role/**} 与 {@code /admin/permission/**}。
 */
@RestController
@RequestMapping("/admin/account")
@RequiredArgsConstructor
public class AdminAccountController {

    private final AdminAccountService accountService;
    private final com.dining.saas.module.account.service.AdminShopScopeService shopScopes;

    @GetMapping("/{id}/shop-scope") @RequirePermission("account:manage")
    public Result<com.dining.saas.security.ShopScope> shopScope(@PathVariable Long id) {return Result.ok(shopScopes.get(id));}
    @PutMapping("/{id}/shop-scope") @RequirePermission("account:manage")
    public Result<com.dining.saas.security.ShopScope> updateShopScope(@PathVariable Long id,
            @RequestBody com.dining.saas.module.account.service.AdminShopScopeService.Update req,HttpServletRequest http) {
        return Result.ok(shopScopes.update(id,req,http.getRemoteAddr()));
    }

    public record CreateRequest(String username, String password, String realName, Long shopId) {
    }

    public record UpdateRequest(String realName, Long shopId) {
    }

    public record ResetPwdRequest(String newPassword) {
    }

    @GetMapping("/list")
    @RequirePermission("account:manage")
    public Result<PageResult<AccountView>> list(@RequestParam(defaultValue = "1") long page,
                                                @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(accountService.list(page, pageSize));
    }

    @PostMapping
    @RequirePermission("account:manage")
    public Result<Long> create(@RequestBody CreateRequest req) {
        return Result.ok(accountService.create(
                req.username(), req.password(), req.realName(), req.shopId()));
    }

    /** 编辑档案。门店范围必须通过版本化shop-scope接口修改，空shopId不扩大权限。 */
    @PutMapping("/{id}")
    @RequirePermission("account:manage")
    public Result<Void> update(@PathVariable Long id, @RequestBody UpdateRequest req,
                               HttpServletRequest http) {
        accountService.update(id, req.realName(), req.shopId(), http.getRemoteAddr());
        return Result.ok(null);
    }

    @PostMapping("/{id}/disable")
    @RequirePermission("account:manage")
    public Result<Void> disable(@PathVariable Long id, HttpServletRequest http) {
        accountService.disable(id, http.getRemoteAddr());
        return Result.ok(null);
    }

    @DeleteMapping("/{id}")
    @RequirePermission("account:manage")
    public Result<Void> delete(@PathVariable Long id) {
        accountService.delete(id);
        return Result.ok(null);
    }

    @PostMapping("/{id}/reset-pwd")
    @RequirePermission("account:manage")
    public Result<Void> resetPassword(@PathVariable Long id, @RequestBody ResetPwdRequest req,
                                      HttpServletRequest http) {
        accountService.resetPassword(id, req.newPassword(), http.getRemoteAddr());
        return Result.ok(null);
    }

    @PutMapping("/{id}/roles")
    @RequirePermission("account:manage")
    public Result<Void> assignRoles(@PathVariable Long id, @RequestBody List<Long> roleIds,
                                    HttpServletRequest http) {
        accountService.assignRoles(id, roleIds, http.getRemoteAddr());
        return Result.ok(null);
    }
}
