package com.dining.saas.module.platform.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.platform.service.PlatformPayMaterialService;
import com.dining.saas.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequestMapping("/platform/merchant/{merchantId}/pay-materials") @RequiredArgsConstructor
public class PlatformPayMaterialController {
    private final PlatformPayMaterialService service;
    @GetMapping @RequirePermission("merchant:view")
    public Result<Map<String,Object>> read(@PathVariable long merchantId){return Result.ok(service.read(merchantId));}
    @PostMapping("/upload") @RequirePermission("merchant:edit")
    public Result<Map<String,Object>> upload(@PathVariable long merchantId,@RequestBody PlatformPayMaterialService.Upload body,HttpServletRequest request){return Result.ok(service.upload(merchantId,body,request.getRemoteAddr()));}
    @PostMapping("/remove") @RequirePermission("merchant:edit")
    public Result<Map<String,Object>> remove(@PathVariable long merchantId,@RequestBody PlatformPayMaterialService.Remove body,HttpServletRequest request){return Result.ok(service.remove(merchantId,body,request.getRemoteAddr()));}
}
