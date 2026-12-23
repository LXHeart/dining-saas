package com.dining.saas.module.report.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.job.entity.DailyCheckLog;
import com.dining.saas.module.report.service.AdminReportService;
import com.dining.saas.security.RequirePermission;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 报表与对账（接口清单 R01–R06）。
 *
 * <p>权限差异照抄清单：<b>R01 用 {@code overview:view}，其余用 {@code report:view}</b>；
 * R06 手动重跑为 ★ 高危（覆盖当日对账结论），除二次确认外还做了 10 分钟限流。
 *
 * <p>R02 的导出走文件流（{@code export=csv}），不再套 JSON 信封；
 * 未传 export 时为普通分页查询。
 */
@RestController
@RequestMapping("/admin/report")
@RequiredArgsConstructor
public class AdminReportController {

    private final AdminReportService reportService;

    /** R01 经营概览（四卡 + 趋势 + TOP5） */
    @GetMapping("/overview")
    @RequirePermission("overview:view")
    public Result<AdminReportService.OverviewResult> overview(
            @RequestParam(required = false) String date,
            @RequestParam(required = false) Long shopId,
            @RequestParam(required = false) Integer trendDays,
            @RequestParam(required = false) Integer rangeDays) {
        return Result.ok(reportService.overview(date, shopId, trendDays, rangeDays));
    }

    /** R02 订单报表：缺省分页；export=csv 时导出文件流 */
    @GetMapping("/order")
    @RequirePermission("report:view")
    public Object order(@RequestParam String dateStart,
                        @RequestParam String dateEnd,
                        @RequestParam(required = false) Long shopId,
                        @RequestParam(required = false) Integer status,
                        @RequestParam(required = false) String orderNo,
                        @RequestParam(defaultValue = "1") long page,
                        @RequestParam(defaultValue = "20") long pageSize,
                        @RequestParam(required = false) String export,
                        HttpServletResponse response) throws IOException {
        if (export == null || export.isBlank()) {
            return Result.ok(reportService.orderReport(
                    dateStart, dateEnd, shopId, status, orderNo, page, pageSize));
        }
        if (!"csv".equals(export)) {
            // xlsx 需要引入 POI 依赖（pom 为共享文件，走 sharedRequests），先只支持 csv
            throw new BizException(ResultCode.PARAM_ERROR, "导出格式暂只支持 csv");
        }
        var csv = reportService.orderReportCsv(dateStart, dateEnd, shopId, status, orderNo);
        byte[] bytes = csv.content().getBytes(StandardCharsets.UTF_8);
        reportService.verifyExport(csv);
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition",
                "attachment; filename=order-report-" + dateStart + "-" + dateEnd + ".csv");
        response.getOutputStream().write(bytes);
        return null;   // 已直接写响应体
    }

    /** R03 菜品销量排行（缺省净销量口径） */
    @GetMapping("/dish")
    @RequirePermission("report:view")
    public Result<List<AdminReportService.DishRankItem>> dish(
            @RequestParam String dateStart,
            @RequestParam String dateEnd,
            @RequestParam(required = false) Long shopId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Boolean net) {
        return Result.ok(reportService.dishRank(dateStart, dateEnd, shopId, limit, net));
    }

    /** R04 会员消费报表 */
    @GetMapping("/member")
    @RequirePermission("report:view")
    public Result<?> member(@RequestParam String dateStart,
                            @RequestParam String dateEnd,
                            @RequestParam(required = false) Long shopId,
                            @RequestParam(required = false) String orderBy,
                            @RequestParam(defaultValue = "1") long page,
                            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(reportService.memberReport(dateStart, dateEnd, shopId, orderBy, page, pageSize));
    }

    /** R05 日结对账结果（缺省最近 7 天） */
    @GetMapping("/check")
    @RequirePermission("report:view")
    public Result<List<DailyCheckLog>> check(
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String dateStart,
            @RequestParam(required = false) String dateEnd,
            @RequestParam(required = false) Integer checkType,
            @RequestParam(required = false) Integer status) {
        return Result.ok(reportService.checkLogs(date, dateStart, dateEnd, checkType, status));
    }

    /** Automatic notification coverage; ALL scope, no client tenant or cursor mutation. */
    @GetMapping("/check/progress")
    @RequirePermission("report:view")
    public Result<com.dining.saas.module.job.DailyCheckJob.NotifyProgress> progress() {
        return Result.ok(reportService.checkProgress());
    }

    /** R06 手动重跑对账 ★（confirm=true 必传；结果 upsert 覆盖当日结论） */
    @PostMapping("/check/rerun")
    @RequirePermission("report:view")
    public Result<AdminReportService.RerunResult> rerun(
            @RequestBody AdminReportService.RerunRequest request) {
        return Result.ok(reportService.rerun(request));
    }
}
