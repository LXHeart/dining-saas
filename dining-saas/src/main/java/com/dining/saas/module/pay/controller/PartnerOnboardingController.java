package com.dining.saas.module.pay.controller;
import com.dining.saas.common.Result;
import com.dining.saas.module.pay.service.PartnerOnboardingService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequestMapping("/admin/pay/onboarding") @RequiredArgsConstructor
public class PartnerOnboardingController {
    private final PartnerOnboardingService service;
    @GetMapping @RequirePermission("pay:config") public Result<Map<String,Object>> read(){return Result.ok(service.read());}
    @PutMapping @RequirePermission("pay:config") public Result<Map<String,Object>> save(@RequestBody PartnerOnboardingService.Draft input){return Result.ok(service.save(input));}
    @PostMapping("/submit") @RequirePermission("pay:config") public Result<Map<String,Object>> submit(@RequestBody PartnerOnboardingService.Version input){return Result.ok(service.submit(input));}
    @PostMapping("/refresh") @RequirePermission("pay:config") public Result<Map<String,Object>> refresh(){return Result.ok(service.refresh());}
    @PostMapping("/media") @RequirePermission("pay:config") public Result<Map<String,String>> media(@RequestBody PartnerOnboardingService.Upload input){return Result.ok(service.upload(input));}
}
