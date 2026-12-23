package com.dining.saas.module.platform.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.entity.MerchantFeature;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.dining.saas.module.platform.service.PlatformAuthService;
import com.dining.saas.module.platform.service.PlatformDashboardService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.module.platform.service.PlatformPlanService;
import com.dining.saas.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台运营后台 · 商户管理（接口清单 PM01–PM10 / PO01）。
 *
 * <p>走 {@code /platform/**}，JWT 必须是 {@code token_type=platform}，
 * 由 {@code AuthInterceptor} 强制校验 —— 商户账号打不进来。
 *
 * <p>每个写操作都带 {@code @RequirePermission}，且 Service 内部强制留痕。
 */
@RestController
@RequestMapping("/platform/merchant")
@RequiredArgsConstructor
public class PlatformMerchantController {

    private final PlatformMerchantService merchantService;
    private final PlatformAuthService authService;
    private final PlatformPlanService planService;
    private final PlatformDashboardService dashboardService;

    @GetMapping("/list")
    @RequirePermission("merchant:view")
    public Result<List<Merchant>> list() {
        return Result.ok(merchantService.listAll());
    }

    @GetMapping("/stats")
    @RequirePermission("merchant:view")
    public Result<Map<String, Object>> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("activeMerchant", merchantService.countActive());
        return Result.ok(m);
    }

    @GetMapping("/{id}")
    @RequirePermission("merchant:view")
    public Result<Merchant> detail(@PathVariable Long id) {
        return Result.ok(merchantService.detail(id));
    }

    /** 开通商户（PO01）。建租户 + 建超管 + 建订阅，整体事务 */
    @PostMapping("/onboard")
    @RequirePermission("merchant:create")
    public Result<Merchant> onboard(@RequestBody PlatformMerchantService.OnboardRequest req,
                                    HttpServletRequest http) {
        return Result.ok(merchantService.onboard(req, ip(http)));
    }

    /** PM04：编辑商户基础信息。merchantNo / status / planCode 有专门端点，此处不改 */
    @PutMapping("/{id}")
    @RequirePermission("merchant:edit")
    public Result<Void> edit(@PathVariable Long id,
                             @RequestBody Merchant body,
                             HttpServletRequest http) {
        merchantService.edit(id, body, ip(http));
        return Result.ok(null);
    }

    /** PM08：功能开关（全量提交，upsert）。超套餐开开关=定制授权，强制留痕 */
    @PutMapping("/{id}/features")
    @RequirePermission("plan:edit")
    public Result<List<MerchantFeature>> updateFeatures(@PathVariable Long id,
                                                        @RequestBody FeaturesBody body,
                                                        HttpServletRequest http) {
        return Result.ok(planService.updateFeatures(id, body.features(), ip(http)));
    }

    /** PM09：单商户经营数据（GMV/订单/会员/门店/账号，只给聚合数） */
    @GetMapping("/{id}/stats")
    @RequirePermission("merchant:view")
    public Result<Map<String, Object>> merchantStats(@PathVariable Long id) {
        return Result.ok(dashboardService.merchantStats(id));
    }

    /**
     * 停用（PM05）。<b>只改状态不删数据</b> ——
     * 欠费就停用；删租户是这类系统里最难收场的操作。
     */
    @PostMapping("/{id}/disable")
    @RequirePermission("merchant:disable")
    public Result<Void> disable(@PathVariable Long id,
                                @RequestBody(required = false) ReasonBody body,
                                HttpServletRequest http) {
        merchantService.disable(id, body == null ? null : body.reason(), ip(http));
        return Result.ok(null);
    }

    @PostMapping("/{id}/enable")
    @RequirePermission("merchant:disable")
    public Result<Void> enable(@PathVariable Long id, HttpServletRequest http) {
        merchantService.enable(id, ip(http));
        return Result.ok(null);
    }

    @PostMapping("/{id}/plan")
    @RequirePermission("plan:edit")
    public Result<Void> changePlan(@PathVariable Long id,
                                   @RequestBody PlanBody body,
                                   HttpServletRequest http) {
        merchantService.changePlan(id, body.packageCode(), body.months(), ip(http));
        return Result.ok(null);
    }

    /**
     * impersonate（PM10，<b>高危</b>）。
     *
     * <p>返回的凭证带 {@code impersonate} 标记、有效期只有 60 分钟，
     * 且这次调用本身会被强制留痕。没有填原因直接拒绝 ——
     * "顺手进去看看"是最常见也最难追责的滥用方式。
     */
    @PostMapping("/{id}/impersonate")
    @RequirePermission("merchant:impersonate")
    public Result<Map<String, String>> impersonate(@PathVariable Long id,
                                                   @RequestBody ReasonBody body,
                                                   HttpServletRequest http) {
        String token = authService.impersonate(id, body.reason(), ip(http));
        Map<String, String> m = new LinkedHashMap<>();
        m.put("token", token);
        m.put("tokenType", "ADMIN_IMPERSONATE");
        m.put("expireMinutes", "60");
        return Result.ok(m);
    }

    @GetMapping("/logs")
    @RequirePermission("platform:log:view")
    public Result<List<PlatformOperationLog>> logs() {
        return Result.ok(merchantService.recentLogs(50));
    }

    public record ReasonBody(String reason) {
    }

    public record PlanBody(String packageCode, int months) {
    }

    public record FeaturesBody(List<PlatformPlanService.FeatureItem> features) {
    }

    private String ip(HttpServletRequest http) {
        String x = http.getHeader("X-Forwarded-For");
        if (x != null && !x.isBlank()) {
            return x.split(",")[0].trim();
        }
        return http.getRemoteAddr();
    }
}
