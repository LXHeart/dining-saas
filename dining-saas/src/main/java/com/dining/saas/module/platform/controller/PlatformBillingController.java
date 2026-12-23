package com.dining.saas.module.platform.controller;

import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.module.platform.entity.PlatformBill;
import com.dining.saas.module.platform.service.PlatformBillingService;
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
 * 平台运营后台 · 账单（接口清单 PB01–PB03）。
 *
 * <p>PB02 / PB03 是 ★ 高危：出账与收款直接影响应收报表，
 * 全部强制留痕（{@code platform_operation_log}，module=bill）。
 * PB02 幂等：同月重复请求返回首次结果；库层 {@code uk_merchant_month} 兜底。
 */
@RestController
@RequestMapping("/platform/bill")
@RequiredArgsConstructor
public class PlatformBillingController {

    private final PlatformBillingService billingService;

    /** PB01：账单列表（按账期 / 商户 / 状态过滤，分页） */
    @GetMapping("/list")
    @RequirePermission("bill:view")
    public Result<PageResult<PlatformBill>> list(
            @RequestParam(required = false) String month,
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(billingService.list(month, merchantId, status, page, pageSize));
    }

    /**
     * PB02 ★：按月生成账单（幂等）。
     *
     * <p>重复请求（同月）会命中幂等直接返回首次结果；
     * 半途失败下次重跑只补没出过账的商户。
     */
    @PostMapping("/generate")
    @RequirePermission("bill:operate")
    public Result<PlatformBillingService.GenerateResult> generate(
            @RequestBody GenerateBody body, HttpServletRequest http) {
        return Result.ok(billingService.generate(body.month(), ip(http)));
    }

    /** PB03 ★：标记收款（线下对公到账后确认）。重复标记会被拒绝 */
    @PostMapping("/{id}/paid")
    @RequirePermission("bill:operate")
    public Result<PlatformBill> markPaid(@PathVariable Long id,
                                         @RequestBody(required = false) RemarkBody body,
                                         HttpServletRequest http) {
        return Result.ok(billingService.markPaid(id, body == null ? null : body.remark(), ip(http)));
    }

    public record GenerateBody(String month) {
    }

    public record RemarkBody(String remark) {
    }

    private String ip(HttpServletRequest http) {
        String x = http.getHeader("X-Forwarded-For");
        if (x != null && !x.isBlank()) {
            return x.split(",")[0].trim();
        }
        return http.getRemoteAddr();
    }
}
