package com.dining.saas.module.report.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.report.service.DailySettleService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 日结报表（接口清单 T13）。
 *
 * <p>守恒校验结果（{@code checkResult}）直接给人看：{@code OK} 或具体差异描述，
 * 并把 {@code daily_check_log} 里该日的不平记录一并并入。
 */
@RestController
@RequiredArgsConstructor
public class AdminDailySettleController {

    private final DailySettleService dailySettleService;

    /** T13：日结报表（date 缺省今天；shopId 缺省全部门店） */
    @GetMapping("/admin/daily-settle")
    @RequirePermission("report:view")
    public Result<DailySettleService.ReportResult> report(
            @RequestParam(required = false) String date,
            @RequestParam(required = false) Long shopId) {
        return Result.ok(dailySettleService.report(date, shopId));
    }
}
