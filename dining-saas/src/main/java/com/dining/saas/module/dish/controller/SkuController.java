package com.dining.saas.module.dish.controller;

import com.dining.saas.common.Result;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.common.BusinessDate;
import com.dining.saas.module.dish.service.SkuStockService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.Clock;

/**
 * SKU 日限量（接口清单 D15）。
 *
 * <p>全店估清走 K07（{@code dish.sold_out}），这里管<b>精确限量</b>：
 * "小龙虾每天 50 份"，卖完自动售罄。设置走乐观锁 ——
 * 两个店员同时改同一天的量，后提交的会被要求刷新重试。
 */
@RestController
@RequestMapping("/admin/sku")
@RequiredArgsConstructor
public class SkuController {

    private final SkuStockService skuStockService;
    private final Clock businessClock;

    /** 设置请求：version 是读详情时拿到的版本号，首次设置（无记录）不传 */
    public record StockRequest(
            @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = StrictStockInteger.class) Integer totalQty,
            @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = StrictStockInteger.class) Integer version) {
    }

    /** Keep the existing integer/string/null binding, but never truncate a decimal stock quantity or version. */
    public static class StrictStockInteger extends com.fasterxml.jackson.databind.JsonDeserializer<Integer> {
        private static final com.fasterxml.jackson.databind.deser.std.NumberDeserializers.IntegerDeserializer DEFAULT =
                new com.fasterxml.jackson.databind.deser.std.NumberDeserializers.IntegerDeserializer(Integer.class, null);

        @Override
        public Integer deserialize(com.fasterxml.jackson.core.JsonParser parser,
                                   com.fasterxml.jackson.databind.DeserializationContext context) throws java.io.IOException {
            if (parser.currentToken() == com.fasterxml.jackson.core.JsonToken.VALUE_NUMBER_FLOAT)
                throw com.fasterxml.jackson.databind.exc.InvalidFormatException.from(parser,
                        "限量和版本必须为整数", parser.getDecimalValue(), Integer.class);
            return DEFAULT.deserialize(parser, context);
        }
    }

    /** IF-BIZ-STOCK-01: read the authoritative date/version without requiring write permission. */
    @GetMapping("/{id}/stock")
    @RequirePermission("dish:view")
    public Result<SkuStockService.StockView> stock(@PathVariable("id") Long skuId,
                                                  @RequestParam(required = false) LocalDate stockDate) {
        LocalDate date = stockDate == null ? BusinessDate.today(businessClock) : stockDate;
        return Result.ok(skuStockService.view(skuId, date));
    }

    /** D15：设置日限量（乐观锁）。不传 stockDate 默认今天 */
    @PutMapping("/{id}/stock")
    @RequirePermission("dish:price:edit")
    public Result<SkuStockService.StockView> setStock(@PathVariable("id") Long skuId,
                                                      @RequestParam(required = false) LocalDate stockDate,
                                                      @RequestBody StockRequest req) {
        if (req == null) throw new BizException(ResultCode.PARAM_MISSING, "缺少限量设置");
        LocalDate date = stockDate == null ? BusinessDate.today(businessClock) : stockDate;
        return Result.ok(skuStockService.setTotal(skuId, date, req.totalQty(), req.version()));
    }
}
