package com.dining.saas.module.order.controller;

import com.dining.saas.common.Result;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 退款（接口清单 T10）。
 *
 * <p>{@code order:refund} 在 DDL 里是 {@code is_danger=1} 的高危权限点 ——
 * 退款直接动钱，不能随角色一把梭给出去。
 *
 * <p>R03：高危资金操作强制请求幂等键 —— 网络重试回放首次结果；
 * 幂等键同时透传给 {@link RefundService#apply} 派生稳定退款单号（R04），
 * 进程崩溃后重发也能找回同一张退款单。
 */
@RestController
@RequestMapping("/admin/refund")
@RequiredArgsConstructor
public class AdminRefundController {

    private final RefundService refundService;

    @GetMapping("/system/{refundNo}")
    @RequirePermission("order:refund")
    public Result<java.util.Map<String,Object>> systemGet(@PathVariable String refundNo,
            @RequestParam java.util.Map<String,String> query) {
        requireNoQuery(query);
        return Result.ok(refundService.getSystemPlan(refundNo));
    }

    @PostMapping("/system/{refundNo}/refresh")
    @RequirePermission("order:refund")
    public Result<java.util.Map<String,Object>> systemRefresh(@PathVariable String refundNo,
            @RequestBody(required = false) JsonNode body, @RequestParam java.util.Map<String,String> query) {
        requireNoQuery(query);
        if (body != null && (!body.isObject() || !body.isEmpty())) throw systemBodyError();
        return Result.ok(refundService.refreshSystemPlan(refundNo));
    }

    @PostMapping("/system/{refundNo}/recover")
    @RequirePermission("order:refund")
    public Result<java.util.Map<String,Object>> systemRecover(@PathVariable String refundNo,
            @RequestBody JsonNode body, @RequestParam java.util.Map<String,String> query) {
        requireNoQuery(query);
        if (body == null || !body.isObject() || body.size() != 1 || !body.has("planVersion")
                || !body.path("planVersion").isIntegralNumber() || !body.path("planVersion").canConvertToInt()
                || body.path("planVersion").intValue() <= 0) throw systemBodyError();
        return Result.ok(refundService.recoverSystemPlan(refundNo, body.path("planVersion").intValue()));
    }

    private static void requireNoQuery(java.util.Map<String,String> query) {
        if (query != null && !query.isEmpty()) throw systemBodyError();
    }

    private static BizException systemBodyError() {
        return new BizException(ResultCode.PARAM_ERROR, "系统退款只允许原退款号和恢复时的计划版本");
    }

    /**
     * 按桌退款预览（R1-残2，只读）：金额 / 可退上限 / 渠道分摊 / 跨单分组全由服务端算，
     * 页面只展示（§5.4「UI 不自己算钱」）。分摊与受理同一套 allocate，预览即到账。
     */
    @PostMapping("/preview")
    @RequirePermission("order:refund")
    public Result<RefundService.TablePreviewResult> preview(
            @RequestBody RefundService.TablePreviewRequest req) {
        return Result.ok(refundService.previewTable(req));
    }

    @PostMapping("/apply")
    @RequirePermission("order:refund")
    public Result<RefundService.RefundResult> apply(
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            @RequestBody RefundService.RefundRequest req) {
        return Result.ok(refundService.apply(req, idemKey));
    }

    @PostMapping("/prepare")
    @RequirePermission("order:refund")
    public Result<RefundService.RefundPlanView> prepare(
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            @RequestBody RefundService.RefundRequest req) {
        return Result.ok(refundService.preparePlan(req, idemKey));
    }

    @PostMapping("/{refundNo}/start")
    @RequirePermission("order:refund")
    public Result<RefundService.RefundPlanView> start(@PathVariable String refundNo,
                                                       @RequestBody PlanVersionBody body) {
        return Result.ok(refundService.startPlan(refundNo, body.planVersion()));
    }

    @PostMapping("/{refundNo}/confirm")
    @RequirePermission("order:refund")
    public Result<RefundService.RefundPlanView> confirm(@PathVariable String refundNo,
                                                         @RequestBody ConfirmBody body) {
        return Result.ok(refundService.confirmPlan(refundNo, body.planVersion(),
                body.confirmedCashAmount(), body.cashRefundConfirmed()));
    }

    @PostMapping("/{refundNo}/cancel")
    @RequirePermission("order:refund")
    public Result<RefundService.RefundPlanView> cancel(@PathVariable String refundNo,
                                                        @RequestBody CancelBody body) {
        return Result.ok(refundService.cancelPlan(refundNo, body.planVersion(),
                Boolean.TRUE.equals(body.cashNotDeliveredConfirmed())));
    }

    @PostMapping("/{refundNo}/refresh")
    @RequirePermission("order:refund")
    public Result<RefundService.RefundPlanView> refresh(@PathVariable String refundNo) {
        return Result.ok(refundService.refreshPlan(refundNo));
    }

    @GetMapping("/{refundNo}")
    @RequirePermission("order:refund")
    public Result<RefundService.RefundPlanView> get(@PathVariable String refundNo) {
        return Result.ok(refundService.getPlan(refundNo));
    }

    @GetMapping("/plans")
    @RequirePermission("order:refund")
    public Result<com.dining.saas.common.PageResult<RefundService.RefundPlanView>> plans(
            @RequestParam(required = false) String phase,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(refundService.listPlans(phase, page, pageSize));
    }

    public record PlanVersionBody(int planVersion) {}
    public record ConfirmBody(int planVersion, Long confirmedCashAmount, Boolean cashRefundConfirmed) {}
    public record CancelBody(int planVersion, Boolean cashNotDeliveredConfirmed) {}
}
