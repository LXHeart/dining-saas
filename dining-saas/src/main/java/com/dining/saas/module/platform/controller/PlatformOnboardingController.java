package com.dining.saas.module.platform.controller;

import com.dining.saas.common.Result;
import com.dining.saas.common.PageResult;
import com.dining.saas.module.platform.service.PlatformOnboardingService;
import com.dining.saas.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台运营后台 · 开通流程（接口清单 PO01–PO04，方案 17.4 的 6 步状态机）。
 *
 * <p>开通列表/详情是只读推导，推进与驳回都会改商户状态并强制留痕。
 * 步骤推不动的（第 2/3 步商户自助）Service 会直接拒绝并说明原因 ——
 * 运营在列表页看到「阻塞原因」就知道该催谁。
 */
@RestController
@RequestMapping("/platform/onboarding")
@RequiredArgsConstructor
public class PlatformOnboardingController {

    private final PlatformOnboardingService onboardingService;
    private final com.dining.saas.security.PlatformActionAccess platformAccess;

    /** PO01：开通列表（可按步骤筛选） */
    @GetMapping("/list")
    @RequirePermission("onboard:view")
    public Result<PageResult<PlatformOnboardingService.OnboardingItem>> list(
            @RequestParam(required = false) Integer step,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        platformAccess.read("onboard:view");
        return Result.ok(onboardingService.list(step, page, pageSize));
    }

    /** PO02：开通详情（当前步骤、每步状态与阻塞原因） */
    @GetMapping("/{id}")
    @RequirePermission("onboard:view")
    public Result<PlatformOnboardingService.OnboardingDetail> detail(@PathVariable Long id) {
        platformAccess.read("onboard:view");
        return Result.ok(onboardingService.detail(id));
    }

    /** PO03: the body is the immutable action confirmed by the actor. */
    @PostMapping("/{id}/advance")
    @RequirePermission("onboard:operate")
    public Result<PlatformOnboardingService.AdvanceResult> advance(@PathVariable Long id,
            @RequestBody com.dining.saas.module.platform.service.OnboardingAdvanceCommand command,
            HttpServletRequest http) {
        platformAccess.read("onboard:operate");
        return Result.ok(onboardingService.advance(id, command, ip(http)));
    }

    @GetMapping("/{id}/advance-result")
    @RequirePermission("onboard:operate")
    public Result<PlatformOnboardingService.AdvanceLookup> advanceResult(@PathVariable Long id,
            @RequestParam String requestId) {
        platformAccess.read("onboard:operate");
        return Result.ok(onboardingService.advanceResult(id, requestId));
    }

    /** Unmapped legacy Java callers also fail closed. */
    public Result<PlatformOnboardingService.OnboardingDetail> advance(Long id, HttpServletRequest http) {
        throw new com.dining.saas.common.BizException(1001, "缺少固定开通命令");
    }

    /** PO04：驳回（原因必填，商户退出开通队列但数据保留） */
    @PostMapping("/{id}/reject")
    @RequirePermission("onboard:operate")
    public Result<Void> reject(@PathVariable Long id,
                               @RequestBody ReasonBody body,
                               HttpServletRequest http) {
        platformAccess.read("onboard:operate");
        onboardingService.reject(id, body == null ? null : body.reason(), ip(http));
        return Result.ok(null);
    }

    public record ReasonBody(String reason) {
    }

    private String ip(HttpServletRequest http) {
        String x = http.getHeader("X-Forwarded-For");
        if (x != null && !x.isBlank()) {
            return x.split(",")[0].trim();
        }
        return http.getRemoteAddr();
    }
}
