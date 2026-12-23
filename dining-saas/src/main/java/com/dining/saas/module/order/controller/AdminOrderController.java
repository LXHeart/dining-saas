package com.dining.saas.module.order.controller;

import com.dining.saas.common.Result;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 店员代客下单 / 改单 / 结账（接口清单 T07–T09）。
 *
 * <p>与 C 端 {@code MiniOrderController} 共用 {@code OrderService} 的计价与
 * 冻结-销账路径，这里是商户后台入口（{@code token_type=admin}）。
 * 结账使用独立的 {@code order:settle}，退款另行授权。
 */
@RestController
@RequestMapping("/admin/order")
@RequiredArgsConstructor
public class AdminOrderController {

    private final StaffOrderService staffOrderService;
    private final com.dining.saas.module.pay.service.PaymentAnomalyService paymentAnomalyService;

    /** T07：代客下单（落 created_by 留痕，支付走 T09） */
    @PostMapping("/create")
    @RequirePermission("table:operate")
    @Idempotent("staff:order:create")
    public Result<StaffOrderService.CreateResult> create(
            @RequestBody StaffOrderService.CreateRequest req) {
        return Result.ok(staffOrderService.create(req));
    }

    /** T08：改单（全量替换明细，仅未支付订单） */
    @PutMapping("/{id}/items")
    @RequirePermission("table:operate")
    public Result<StaffOrderService.UpdateItemsResult> updateItems(
            @PathVariable Long id, @RequestBody StaffOrderService.UpdateItemsRequest req) {
        return Result.ok(staffOrderService.updateItems(id, req));
    }

    @PostMapping("/settle-plan")
    @RequirePermission("order:settle")
    public Result<StaffOrderService.SettlePlanResult> settlePlan(@RequestBody StaffOrderService.SettlePlanRequest req) {
        return Result.ok(staffOrderService.settlePlan(req));
    }

    @GetMapping("/{orderNo}/payment-anomalies")
    // 只读共享诊断：服务层实时检查 settle 或 refund，并校验订单门店归属。
    public Result<com.dining.saas.module.pay.service.PaymentAnomalyService.Result> anomalies(@PathVariable String orderNo) {
        return Result.ok(paymentAnomalyService.list(orderNo));
    }

    /** T09：结账（组合支付，渠道合计必须等于应付） */
    @PostMapping("/settle")
    @RequirePermission("order:settle")
    @Idempotent(value = "staff:order:settle", requireKey = true)
    public Result<StaffOrderService.SettleResult> settle(
            @RequestBody StaffOrderService.SettleRequest req) {
        return Result.ok(staffOrderService.settle(req));
    }

    /** 会话账单 / 已点明细（结账页与退款页数据源）：按桌取最近一次开台会话 */
    @GetMapping("/table/{tableId}/bill")
    @RequirePermission("table:operate")
    public Result<StaffOrderService.SessionBillView> tableBill(@PathVariable Long tableId) {
        return Result.ok(staffOrderService.sessionBill(tableId));
    }
}
