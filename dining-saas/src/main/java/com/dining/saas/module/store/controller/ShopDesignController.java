package com.dining.saas.module.store.controller;
import com.dining.saas.common.Result;
import com.dining.saas.module.store.service.ShopDesignService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor
public class ShopDesignController {
    private final ShopDesignService service;
    @GetMapping("/admin/shop-design") @RequirePermission("home:config") public Result<Map<String,Object>> read(@RequestParam Long shopId){return Result.ok(service.read(shopId));}
    @PutMapping("/admin/shop-design") @RequirePermission("home:config") public Result<Map<String,Object>> save(@RequestBody ShopDesignService.Save input){return Result.ok(service.save(input));}
    @PostMapping("/admin/shop-design/preview") @RequirePermission("home:config") public Result<ShopDesignService.Render> preview(@RequestBody ShopDesignService.Preview input){return Result.ok(service.preview(input));}
    @PostMapping("/admin/shop-design/publish") @RequirePermission("home:config") public Result<Map<String,Object>> publish(@RequestBody ShopDesignService.Publish input){return Result.ok(service.publish(input));}
    @GetMapping("/admin/shop-design/requests/{id}") @RequirePermission("home:config") public Result<Map<String,Object>> request(@PathVariable String id,@RequestParam String operation){return Result.ok(service.request(id,operation));}
    @GetMapping("/mini/home/design") public Result<ShopDesignService.Render> published(@RequestParam Long shopId){return Result.ok(service.published(shopId));}
}
