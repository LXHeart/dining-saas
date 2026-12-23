package com.dining.saas.module.mini.controller;
import com.dining.saas.common.Result;
import com.dining.saas.module.mini.service.ShopEntryService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/admin/shop") @RequiredArgsConstructor
public class AdminShopEntryController {
    private final ShopEntryService entries;
    @PostMapping("/{shopId}/entry") @RequirePermission("home:config")
    public Result<ShopEntryService.Material> issue(@PathVariable long shopId){return Result.ok(entries.issue(shopId,false));}
    @PostMapping("/{shopId}/entry/rotate") @RequirePermission("home:config")
    public Result<ShopEntryService.Material> rotate(@PathVariable long shopId){return Result.ok(entries.issue(shopId,true));}
}
