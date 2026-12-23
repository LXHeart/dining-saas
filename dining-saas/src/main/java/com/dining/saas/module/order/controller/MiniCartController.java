package com.dining.saas.module.order.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * C 端购物车算价（接口清单 M15）。
 *
 * <p>M14 预览按既有实现挂在 {@code /mini/order/preview}（路径偏差，见分册 03 附录），
 * M15 按清单路径落在 {@code /mini/cart/summary} —— 类级前缀出不了 {@code /mini/order}，
 * 所以这里单独一个控制器，计算逻辑仍全部复用 {@link OrderService}。
 */
@RestController
@RequestMapping("/mini/cart")
@RequiredArgsConstructor
public class MiniCartController {

    private final OrderService orderService;

    /**
     * 轻量算价：购物车滑动 / 增减菜时高频调用（清单 1.4「滑动即调用」）。
     * 只算价格、不查任何会员资产表；券 / 积分 / 储值的试算进确认单页走 M14。
     */
    @PostMapping("/summary")
    public Result<OrderService.SummaryResult> summary(@RequestBody SummaryRequest req) {
        return Result.ok(orderService.summary(req.items(), com.dining.saas.security.UserContext.optionalMemberId()));
    }

    /** 与 M14 请求同构，只传菜即可（规格接入后与 M14 一并扩展） */
    public record SummaryRequest(List<OrderService.Line> items) {
    }
}
