package com.dining.saas.module.entitlement.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.module.entitlement.service.EntitlementQueryService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
public class EntitlementController {
    private final EntitlementQueryService service;
    @GetMapping("/admin/service/entitlements") @RequirePermission("service:view")
    public Result<EntitlementView> admin(){return Result.ok(service.admin());}
    @GetMapping("/platform/merchant/{id}/entitlements") @RequirePermission("merchant:view")
    public Result<EntitlementView> platform(@PathVariable long id){return Result.ok(service.platform(id));}
    @GetMapping("/mini/service/status")
    public Result<EntitlementView.MiniStatus> mini(){return Result.ok(service.mini());}
}
