package com.dining.saas.module.member.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.member.service.MemberAssetFlowService;
import com.dining.saas.module.member.service.MemberAssetFlowService.*;
import com.dining.saas.module.mini.service.MiniAppIdResolver;
import com.dining.saas.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor
public class MemberAssetFlowController {
    private final MemberAssetFlowService service;
    private final MiniAppIdResolver appIds;
    @GetMapping("/mini/member/asset-flows")
    public Result<AssetFlowPage> mini(@RequestParam Map<String,String> query,@RequestHeader(value="X-AppId",required=false)String appId){
        appIds.assertMatch(appId);return Result.ok(service.page(UserContext.requireMemberId(),false,Query.parse(query)));
    }
    @GetMapping("/mini/member/asset-flows/{kind}/{flowId}/source")
    public Result<SourceView> miniSource(@PathVariable Kind kind,@PathVariable Long flowId,@RequestHeader(value="X-AppId",required=false)String appId){
        appIds.assertMatch(appId);return Result.ok(service.source(UserContext.requireMemberId(),false,kind,flowId));
    }
    @GetMapping("/admin/member/{id}/asset-flows") @RequirePermission("member:asset:view")
    public Result<AssetFlowPage> admin(@PathVariable Long id,@RequestParam Map<String,String> query){return Result.ok(service.page(id,true,Query.parse(query)));}
    @GetMapping("/admin/member/{id}/asset-flows/{kind}/{flowId}/source") @RequirePermission("member:asset:view")
    public Result<SourceView> adminSource(@PathVariable Long id,@PathVariable Kind kind,@PathVariable Long flowId){return Result.ok(service.source(id,true,kind,flowId));}
}
