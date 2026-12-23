package com.dining.saas.module.platform.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.platform.service.PlatformDashboardService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 平台运营后台 · 数据看板（接口清单 PB04）。
 *
 * <p>GMV 口径与商户端报表同源（净营业额，剔除已退款，按 paid_at）。
 * 看板只读、只给聚合数，不涉及留痕。
 */
@RestController
@RequestMapping("/platform/dashboard")
@RequiredArgsConstructor
public class PlatformDashboardController {

    private final PlatformDashboardService dashboardService;

    /** PB04：平台看板（GMV / 活跃商户 / ARR / 版本分布） */
    @GetMapping("/stats")
    @RequirePermission("merchant:view")
    public Result<Map<String, Object>> stats() {
        return Result.ok(dashboardService.stats());
    }
}
