package com.dining.saas.module.mini.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.mini.service.MiniAuthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public login resolves the merchant from an exact entry token; refresh trusts signed tenant claims. */
@Slf4j
@RestController
@RequestMapping("/mini/auth")
@RequiredArgsConstructor
public class MiniAuthController {

    private final MiniAuthService miniAuthService;
    private final com.dining.saas.module.mini.service.CustomerIdentityService customerIdentityService;

    @org.springframework.web.bind.annotation.GetMapping("/me")
    public Result<com.dining.saas.module.mini.service.CustomerIdentityService.IdentityView> me() {
        return Result.ok(customerIdentityService.me());
    }

    public record LoginRequest(String code, String channel, String entryToken) {
    }

    public record RefreshRequest(String refreshToken) {
    }

    /**
     * M01 登录：wx.login 的 code 换 token，首次识别游客身份。
     * 头部缺失/查不到商户统一 3001 或 1001，由服务层给出给人看的提示。
     */
    @PostMapping("/login")
    public Result<MiniAuthService.LoginView> login(
            @RequestHeader(value = "X-AppId", required = false) String appId,
            @RequestBody LoginRequest req) {
        return Result.ok(miniAuthService.login(appId, req.code(), req.channel(), req.entryToken()));
    }

    /** M02 刷新 token：滚动签发，刷新边界重查会员/商户状态实现踢下线 */
    /** 退出登录（R12）：令牌版本 +1，旧凭证立即失效 */
    @PostMapping("/logout")
    public Result<Void> logout() {
        miniAuthService.logout();
        return Result.ok(null);
    }

    @PostMapping("/refresh")
    public Result<MiniAuthService.RefreshView> refresh(
            @RequestHeader(value = "X-AppId", required = false) String appId,
            @RequestBody RefreshRequest req) {
        return Result.ok(miniAuthService.refresh(appId, req.refreshToken()));
    }
}
