package com.dining.saas.module.kitchen.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.kitchen.entity.KitchenOrder;
import com.dining.saas.module.kitchen.entity.KitchenOrderItem;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 后厨 KDS（接口清单 K01–K09）。
 *
 * <p>权限点大部分是 {@code kitchen:view}，例外三个：
 * <ul>
 *   <li>K05 退菜 —— 会真的退钱，必须 {@code order:refund}；</li>
 *   <li>K07 估清 —— 会影响 C 端售卖，归 {@code dish:price:edit}；</li>
 *   <li>K09 取消票 —— 打破「已付必做」不变量必须留人负责，单独 {@code kitchen:cancel}。</li>
 * </ul>
 * 「后厨不该有退款权限」是刻意的设计：退菜要退钱，退钱就得有收银权限。
 */
@RestController
@RequestMapping("/admin/kitchen")
@RequiredArgsConstructor
public class AdminKitchenController {

    private final KitchenService kitchenService;

    /** K01 待制作 / 制作中列表 */
    @GetMapping("/orders")
    @RequirePermission("kitchen:view")
    public Result<List<KitchenOrder>> orders(@RequestParam(required = false) Long shopId) {
        return Result.ok(kitchenService.pendingList(shopId));
    }

    @GetMapping("/order/{id}")
    @RequirePermission("kitchen:view")
    public Result<KitchenService.TicketSnapshot> snapshot(@PathVariable Long id,
                                                         @RequestParam(required = false) Long shopId) {
        return Result.ok(kitchenService.snapshot(id, shopId));
    }

    @GetMapping("/order/{id}/items")
    @RequirePermission("kitchen:view")
    public Result<List<KitchenOrderItem>> items(@PathVariable Long id) {
        return Result.ok(kitchenService.items(id));
    }

    /** K02 接单 */
    @PostMapping("/order/{id}/accept")
    @RequirePermission("kitchen:view")
    public Result<Map<String, Object>> accept(@PathVariable Long id) {
        kitchenService.accept(id);
        return Result.ok(Map.of("id", id));
    }

    /** K03 整单完成 */
    @PostMapping("/order/{id}/finish")
    @RequirePermission("kitchen:view")
    public Result<Map<String, Object>> finish(@PathVariable Long id) {
        kitchenService.finishOrder(id);
        return Result.ok(Map.of("id", id));
    }

    /** K04 划菜 */
    @PostMapping("/item/{id}/finish")
    @RequirePermission("kitchen:view")
    public Result<Map<String, Object>> finishItem(@PathVariable Long id) {
        kitchenService.finishItem(id);
        return Result.ok(Map.of("id", id));
    }

    /**
     * K05 退菜 —— 触发退款流程，需要收银权限。
     *
     * <p>传的是<b>厨房行</b>的 id 和份数，不是订单行：后厨看到的是展开后的子菜品，
     * 让他去换算订单行是不现实的。
     */
    @PostMapping("/item/{id}/refund")
    @RequirePermission("order:refund")
    public Result<com.dining.saas.module.order.service.RefundService.RefundPlanView> refundItem(@PathVariable Long id,
                                                              @RequestHeader(value="Idempotency-Key", required=false) String idemKey,
                                                              @RequestBody(required = false) RefundBody body) {
        Integer qty = body == null ? null : body.qty();
        String reason = body == null ? null : body.reason();
        return Result.ok(kitchenService.refundItem(id, qty, reason, idemKey));
    }

    /**
     * K06 断线补偿 —— 防丢单的最后一道防线。
     *
     * <p>WebSocket 断线期间的单子靠它补拉，前端重连后必须无条件调一次。
     */
    @GetMapping("/compensate")
    @RequirePermission("kitchen:view")
    public Result<List<KitchenOrder>> compensate(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            LocalDateTime since,
            @RequestParam(required = false) Long shopId) {
        return Result.ok(kitchenService.compensate(since, shopId));
    }

    /** K07 一键估清 */
    @PostMapping("/dish/sold-out")
    @RequirePermission("dish:price:edit")
    public Result<Map<String, Object>> soldOut(@RequestBody SoldOutBody body) {
        if(body.dishId()==null||body.soldOut()==null)
            throw new com.dining.saas.common.BizException(com.dining.saas.common.ResultCode.PARAM_ERROR,"菜品与售罄目标必填");
        kitchenService.setSoldOut(body.dishId(), body.soldOut());
        return Result.ok(Map.of("dishId", body.dishId()));
    }

    /**
     * K09 取消厨房票 —— 看板卫生工具（W-OBS-03 收尾）：仅「待接单」的票可整票取消，
     * 必选原因、落操作人与审计日志；<b>不触发任何退款、不改任何对账口径、不可逆</b>。
     *
     * <p>顾客反悔要退钱走既有整单退款（自动撤票），不在这里；制作中的票也拒绝 ——
     * 已开始制作的收尾走退菜。硬校验只有 status=0 一条，其余警示由前端弹窗软护栏承担。
     */
    @PostMapping("/order/{id}/cancel")
    @RequirePermission("kitchen:cancel")
    public Result<Map<String, Object>> cancel(@PathVariable Long id,
                                              @RequestBody(required = false) CancelBody body) {
        Integer reason = body == null ? null : body.reason();
        String remark = body == null ? null : body.remark();
        kitchenService.cancelManually(id, reason, remark);
        return Result.ok(Map.of("id", id));
    }

    public record RefundBody(Integer qty, String reason) {
    }

    public record SoldOutBody(Long dishId, Boolean soldOut) {
    }

    /** reason：1重复推票 2测试·联调单 3其他（备注必填）；remark ≤200 字 */
    public record CancelBody(Integer reason, String remark) {
    }
}
