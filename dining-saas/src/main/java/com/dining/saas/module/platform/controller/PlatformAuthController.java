package com.dining.saas.module.platform.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.platform.service.PlatformAuthService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台层登录（接口清单 PL01 / PL02）。
 *
 * <p>与 {@code /admin/login} 是<b>两个完全不同的入口</b>：
 * 平台账号在 {@code platform_user}，商户账号在 {@code admin_user}，
 * 两套表的用户名可以重名，但登录出来拿到的 token_type 完全不同。
 */
@RestController
@RequestMapping("/platform")
@RequiredArgsConstructor
public class PlatformAuthController {

    private final PlatformAuthService authService;
    private final com.dining.saas.security.PlatformActionAccess access;

    public record LoginRequest(String username, String password) {
    }

    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody LoginRequest req,
                                             jakarta.servlet.http.HttpServletRequest http) {
        PlatformAuthService.LoginResult r =
                authService.login(req.username(), req.password(), clientIp(http));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", r.token());
        data.put("tokenType", r.user().getTokenType().name());
        data.put("userId", r.user().getUserId());
        data.put("superAdmin", r.user().isSuperAdmin());
        data.put("permissions", r.user().getPermissions());
        // ★ platform 账号的 merchantId 必须为空 —— 它不属于任何商户
        data.put("merchantId", null);
        return Result.ok(data);
    }

    @GetMapping("/me")
    public Result<CurrentUser> me() {
        return Result.ok(access.current());
    }

    private String clientIp(jakarta.servlet.http.HttpServletRequest http) {
        String x = http.getHeader("X-Forwarded-For");
        if (x != null && !x.isBlank()) {
            return x.split(",")[0].trim();
        }
        return http.getRemoteAddr();
    }
}
