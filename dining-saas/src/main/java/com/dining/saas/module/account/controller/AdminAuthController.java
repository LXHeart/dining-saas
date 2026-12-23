package com.dining.saas.module.account.controller;

import com.dining.saas.security.MerchantAccess;

import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.account.service.AdminAuthService;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 商户后台登录（接口清单 A01–A04）。
 *
 * <p>注意 {@code @RequirePermission 在这里一个都没有} ——
 * 这些接口本身不需要权限点，只需要登录态或者干脆是白名单。
 */
@Slf4j
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminAuthController {

    private final AdminAuthService adminAuthService;
    private final AdminUserMapper adminUserMapper;
    private final MerchantMapper merchantMapper;

    public record LoginRequest(String merchantNo, String username, String password) {
    }

    /**
     * 登录。<b>必须先传 merchantNo</b> —— 因为账号唯一键是 (merchant_id, username)，
     * 同样的用户名在不同商户可以重名。
     */
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody LoginRequest req,
                                             HttpServletRequest http) {
        AdminAuthService.LoginResult r = adminAuthService.login(
                req.merchantNo(), req.username(), req.password(), http.getRemoteAddr());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", r.token());
        data.put("userId", r.user().getUserId());
        data.put("merchantId", r.user().getMerchantId());
        data.put("superAdmin", r.user().isSuperAdmin());
        // 前端据此渲染菜单 / 按钮；但服务端 @RequirePermission 才是真正的安全边界
        data.put("permissions", r.user().getPermissions());
        data.put("shopScope",r.user().getShopScope());
        // CR25-002：待开通商户受限登录 —— 前端据此直接进开通配置页，而不是渲染完整后台
        data.put("merchantStatus", r.merchantStatus());
        data.put("onboarding", r.onboarding());
        // BUG-c10-01：真实角色名给侧栏身份展示（此前前端拿不到，恒显 mock 的「超级管理员」）
        data.put("roleNames", r.roleNames());
        return Result.ok(data);
    }

    /**
     * A02 登出。无状态 JWT：服务端确认 + 写一条登出留痕，客户端随后丢弃 token。
     * 未登录调用登出没有任何意义，直接 2001。
     */
    @PostMapping("/logout")
    public Result<Void> logout(HttpServletRequest http) {
        CurrentUser cu = UserContext.get();
        if (cu == null || cu.getUserId() == null) {
            return Result.fail(ResultCode.UNAUTHORIZED);
        }
        adminAuthService.logout(http.getRemoteAddr());
        return Result.ok(null);
    }

    /**
     * A03 当前登录态。除权限重建用的字段外，附 displayName/merchantName ——
     * 侧栏身份展示属登录态的一部分（R4），否则真实模式一直显示 Mock 名字。
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        CurrentUser cu = UserContext.get();
        if (cu == null) {
            return Result.fail(ResultCode.UNAUTHORIZED);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userId", cu.getUserId());
        data.put("merchantId", cu.getMerchantId());
        data.put("superAdmin", cu.isSuperAdmin());
        data.put("permissions", cu.getPermissions());
        data.put("shopScope",cu.getShopScope());
        AdminUser u = adminUserMapper.selectById(cu.getUserId());
        data.put("displayName", u != null && u.getRealName() != null && !u.getRealName().isBlank()
                ? u.getRealName() : (u != null ? u.getUsername() : null));
        Merchant m = cu.getMerchantId() == null
                ? null : merchantMapper.selectById(cu.getMerchantId());
        if (m == null || (!MerchantAccess.permitsOrdinaryIdentity(m.getStatus())
                && !Integer.valueOf(2).equals(m.getStatus()))) return Result.fail(ResultCode.UNAUTHORIZED);
        data.put("merchantName", m.getName());
        // R-c9f：me 补 merchantStatus —— 整页刷新后 restricted 标记不再丢失（此前仅登录响应携带）；
        // 开业 / 停用后的状态变化也能随 me 补拉同步到前端
        data.put("merchantStatus", m.getStatus());
        // BUG-c10-01：与 login 同源的角色名，会话恢复（刷新）后侧栏身份展示同样有据可依
        data.put("roleNames", adminAuthService.roleNamesOf(cu.getUserId()));
        return Result.ok(data);
    }

    @PostMapping("/password/change")
    public Result<Void> changePassword(@RequestBody Map<String, String> body) {
        // 改密码属于自我操作，不做权限点校验，但必须校验登录态
        CurrentUser cu = UserContext.get();
        if (cu == null) {
            return Result.fail(2001, "未登录");
        }
        adminAuthService.changePassword(cu.getUserId(),
                body.get("oldPassword"), body.get("newPassword"));
        return Result.ok(null);
    }
}
