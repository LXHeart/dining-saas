package com.dining.saas.module.merchant.controller;

import com.dining.saas.common.*;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.dining.saas.module.merchant.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/** IF010-C: v2 owns durable receipts, separate from the legacy generic idempotency cache. */
@RestController @RequestMapping("/admin/shop") @RequiredArgsConstructor
public class ShopController {
    private final ShopService shops;
    private final ShopResourceService resources;
    @GetMapping("/options") public Result<List<ShopService.Option>> options(){return Result.ok(shops.options());}
    @GetMapping("/list") public Result<PageResult<ShopResourceService.View>> list(@RequestParam(defaultValue="1") long page,@RequestParam(defaultValue="20") long pageSize,@RequestParam(defaultValue="ALL") String lifecycle,@RequestParam(required=false) String keyword){return Result.ok(resources.list(page,pageSize,lifecycle,keyword));}
    @GetMapping("/{id}") public Result<ShopResourceService.View> detail(@PathVariable String id){return Result.ok(resources.detail(id(id)));}
    @GetMapping("/quota") public Result<ShopResourceService.QuotaView> quota(){return Result.ok(resources.quota());}
    @PostMapping public Result<JsonNode> create(@RequestBody String raw,@RequestHeader(value="Idempotency-Key",required=false) String key){return Result.ok(resources.create(ShopResourceInput.parse(raw,"CREATE",key)));}
    @PutMapping("/{id}") public Result<JsonNode> update(@PathVariable String id,@RequestBody String raw,@RequestHeader(value="Idempotency-Key",required=false) String key){return Result.ok(resources.update(id(id),ShopResourceInput.parse(raw,"UPDATE",key)));}
    @GetMapping("/{id}/business-hour") public Result<ShopResourceService.HoursView> hours(@PathVariable String id){return Result.ok(resources.hours(id(id)));}
    @PutMapping("/{id}/business-hour") public Result<JsonNode> saveHours(@PathVariable String id,@RequestBody String raw,@RequestHeader(value="Idempotency-Key",required=false) String key){return Result.ok(resources.saveHours(id(id),ShopResourceInput.parse(raw,"HOURS",key)));}
    @GetMapping("/requests/{operation}/{requestId}") public Result<ShopResourceService.RequestResult> request(@PathVariable String operation,@PathVariable String requestId){return Result.ok(resources.request(operation,requestId));}
    @GetMapping("/legacy-create-result") public Result<ShopResourceService.LegacyResult> legacy(@RequestHeader(value="Idempotency-Key",required=false) String key){return Result.ok(resources.legacy(key));}
    @GetMapping("/{id}/archive-preview") public Result<ShopResourceService.ArchivePreview> archivePreview(@PathVariable String id){return Result.ok(resources.archivePreview(id(id)));}
    @PostMapping("/{id}/archive") public Result<JsonNode> archive(@PathVariable String id,@RequestBody String raw,@RequestHeader(value="Idempotency-Key",required=false) String key){return Result.ok(resources.archive(id(id),ShopResourceInput.parse(raw,"ARCHIVE",key)));}
    @PostMapping("/{id}/restore") public Result<JsonNode> restore(@PathVariable String id,@RequestBody String raw,@RequestHeader(value="Idempotency-Key",required=false) String key){return Result.ok(resources.restore(id(id),ShopResourceInput.parse(raw,"RESTORE",key)));}
    private static long id(String id){return ShopResourceInput.decimal(TextNode.valueOf(id),true);}
}
