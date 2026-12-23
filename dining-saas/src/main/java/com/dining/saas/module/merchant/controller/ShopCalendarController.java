package com.dining.saas.module.merchant.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.module.merchant.service.ShopCalendarService;
import com.dining.saas.module.store.service.ShopTradingEvaluator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/admin/shop/{id}") @RequiredArgsConstructor
public class ShopCalendarController {
    private final ShopCalendarService calendars;
    @GetMapping("/calendar") public Result<ShopCalendarService.View> get(@PathVariable String id) { return Result.ok(calendars.get(id(id))); }
    @PostMapping("/calendar/preview") public Result<ShopCalendarService.Preview> preview(@PathVariable String id,@RequestBody String raw) { return Result.ok(calendars.preview(id(id),ShopCalendarInput.parse(raw,true,null))); }
    @PutMapping("/calendar") public Result<JsonNode> save(@PathVariable String id,@RequestBody String raw,@RequestHeader(value="Idempotency-Key",required=false) String key) { return Result.ok(calendars.save(id(id),ShopCalendarInput.parse(raw,false,key))); }
    @GetMapping("/calendar/requests/{requestId}") public Result<ShopCalendarService.RequestResult> request(@PathVariable String id,@PathVariable String requestId) { return Result.ok(calendars.request(id(id),requestId)); }
    @GetMapping("/trading-state") public Result<ShopTradingEvaluator.Trading> trading(@PathVariable String id) { return Result.ok(calendars.trading(id(id))); }
    private static long id(String id) { return ShopResourceInput.decimal(TextNode.valueOf(id),true); }
}
