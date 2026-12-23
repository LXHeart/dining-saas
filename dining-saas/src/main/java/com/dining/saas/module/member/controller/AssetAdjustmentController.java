package com.dining.saas.module.member.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.member.dto.AssetAdjustmentInput;
import com.dining.saas.module.member.service.AssetAdjustmentService;
import com.dining.saas.security.RequirePermission;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor @RequestMapping("/admin/member")
public class AssetAdjustmentController {
    private final AssetAdjustmentService service;
    @GetMapping("/asset-adjustment-policy") @RequirePermission("member:asset:view")
    public Result<Map<String,Object>> policy(){return Result.ok(service.policy());}
    @PutMapping("/asset-adjustment-policy") @RequirePermission("account:manage")
    public Result<Map<String,Object>> savePolicy(@RequestBody JsonNode body){return Result.ok(service.savePolicy(AssetAdjustmentInput.policy(body)));}
    @PostMapping("/{id}/asset-adjustments/preview") @RequirePermission("member:asset:adjust")
    public Result<Map<String,Object>> preview(@PathVariable long id,@RequestBody JsonNode body){return Result.ok(service.preview(id,AssetAdjustmentInput.preview(body)));}
    @PostMapping("/{id}/asset-adjustments") @RequirePermission("member:asset:adjust")
    public Result<Map<String,Object>> create(@PathVariable long id,@RequestBody JsonNode body,@RequestHeader(value="Idempotency-Key",required=false)String key){return Result.ok(service.create(id,AssetAdjustmentInput.create(body,key,false)));}
    @GetMapping("/asset-adjustments") @RequirePermission("member:asset:view")
    public Result<Map<String,Object>> list(@RequestParam(required=false)String status,@RequestParam(required=false)String kind,@RequestParam(required=false)Long memberId,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize){return Result.ok(service.list(status,kind,memberId,page,pageSize));}
    @GetMapping("/asset-adjustments/{no}") @RequirePermission("member:asset:view")
    public Result<Map<String,Object>> detail(@PathVariable String no){return Result.ok(service.get(no));}
    @GetMapping("/asset-adjustment-requests/{requestId}") @RequirePermission("member:asset:adjust")
    public Result<Map<String,Object>> request(@PathVariable String requestId){return Result.ok(service.request(requestId));}
    @PostMapping("/asset-adjustments/{no}/review") @RequirePermission("member:asset:review")
    public Result<Map<String,Object>> review(@PathVariable String no,@RequestBody JsonNode body,@RequestHeader(value="Idempotency-Key",required=false)String key){return Result.ok(service.review(no,AssetAdjustmentInput.review(body,key)));}
    @PostMapping("/asset-adjustments/{no}/cancel") @RequirePermission("member:asset:adjust")
    public Result<Map<String,Object>> cancel(@PathVariable String no,@RequestBody JsonNode body){return Result.ok(service.cancel(no,AssetAdjustmentInput.action(body,"cancel")));}
    @PostMapping("/asset-adjustments/{no}/revise") @RequirePermission("member:asset:adjust")
    public Result<Map<String,Object>> revise(@PathVariable String no,@RequestBody JsonNode body){return Result.ok(service.revise(no,AssetAdjustmentInput.create(body,null,true)));}
    @PostMapping("/asset-adjustments/{no}/resume") @RequirePermission("member:asset:review")
    public Result<Map<String,Object>> resume(@PathVariable String no,@RequestBody JsonNode body){return Result.ok(service.resume(no,AssetAdjustmentInput.action(body,"resume")));}
}
