package com.dining.saas.module.dish.controller;

import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.DishCategory;
import com.dining.saas.module.dish.entity.DishSpec;
import com.dining.saas.module.dish.dto.SoldOutRequest;
import com.dining.saas.module.dish.dto.SoldOutResult;
import com.dining.saas.module.dish.service.ComboService;
import com.dining.saas.module.dish.service.DishService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 菜品 / 套餐 / 规格（接口清单 D01–D20）。
 *
 * <p>权限划分：<b>查看</b>用 {@code dish:view}，<b>改动</b>用 {@code dish:price:edit}。
 * 改价与售罄单独走敏感权限点，这样能把"收银员只看不改"配出来。
 */
@RestController
@RequestMapping("/admin/dish")
@RequiredArgsConstructor
public class DishController {

    private final DishService dishService;
    private final ComboService comboService;
    private final com.dining.saas.module.dish.service.CatalogPublicationService publication;

    public record PriceRequest(Long price, Long vipPrice) {
    }

    @PostMapping("/category/commands")
    @RequirePermission("dish:price:edit")
    public Result<Map<String,Object>> createCategoryCommand(@RequestBody com.fasterxml.jackson.databind.JsonNode body,
            @RequestHeader(value="Idempotency-Key",required=false) String key){
        return Result.ok(publication.createCategory(com.dining.saas.module.dish.dto.CatalogCommandInput.category(body,key)));
    }
    @PostMapping("/publish")
    @RequirePermission("dish:price:edit")
    public Result<Map<String,Object>> publish(@RequestBody com.fasterxml.jackson.databind.JsonNode body,
            @RequestHeader(value="Idempotency-Key",required=false) String key){
        return Result.ok(publication.publish(com.dining.saas.module.dish.dto.CatalogCommandInput.publish(body,key)));
    }
    @GetMapping("/requests/{operation}/{requestId}")
    @RequirePermission("dish:price:edit")
    public Result<Map<String,Object>> request(@PathVariable String operation,@PathVariable String requestId){
        return Result.ok(publication.request(operation,requestId));
    }

    /* ---------------- 分类 ---------------- */

    @GetMapping("/category/list")
    @RequirePermission("dish:view")
    public Result<List<DishCategory>> categories(@RequestParam(required=false) Long shopId) {
        return Result.ok(dishService.categories(shopId));
    }

    @PostMapping("/category")
    @RequirePermission("dish:price:edit")
    public Result<Long> createCategory(@RequestBody DishCategory category) {
        return Result.ok(dishService.createCategory(category));
    }

    /** D03：编辑分类（改名 / 排序 / 启停） */
    @PutMapping("/category/{id}")
    @RequirePermission("dish:price:edit")
    public Result<Void> updateCategory(@PathVariable Long id, @RequestBody DishCategory category) {
        dishService.updateCategory(id, category);
        return Result.ok(null);
    }

    @DeleteMapping("/category/{id}")
    @RequirePermission("dish:price:edit")
    public Result<Void> deleteCategory(@PathVariable Long id) {
        dishService.deleteCategory(id);
        return Result.ok(null);
    }

    /* ---------------- 菜品 ---------------- */

    @GetMapping("/list")
    @RequirePermission("dish:view")
    public Result<PageResult<Dish>> list(@RequestParam(required = false) Long shopId,
                                         @RequestParam(required = false) Long categoryId,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(required = false) String saleState,
                                         @RequestParam(defaultValue = "1") long page,
                                         @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(dishService.list(shopId, categoryId, keyword, saleState, page, pageSize));
    }

    /** D06：菜品详情（含规格、SKU），编辑页一次拉全 */
    @GetMapping("/{id}")
    @RequirePermission("dish:view")
    public Result<DishService.DishDetail> detail(@PathVariable Long id) {
        return Result.ok(dishService.detail(id));
    }

    @PutMapping("/{id}/default-sku")
    @RequirePermission("dish:price:edit")
    public Result<com.dining.saas.module.dish.dto.DefaultSkuResult> ensureDefaultSku(
            @PathVariable String id, jakarta.servlet.http.HttpServletRequest request) throws java.io.IOException {
        // Validate this command before Spring's general body converters see an invalid media type.
        com.dining.saas.module.dish.dto.DefaultSkuInput.requireJson(request.getContentType());
        byte[] bytes = request.getInputStream().readNBytes(16385);
        long dishId = com.dining.saas.module.dish.dto.DefaultSkuInput.parse(
                id, new String(bytes, java.nio.charset.StandardCharsets.UTF_8),
                request.getQueryString(), request.getHeader("Idempotency-Key") != null);
        return Result.ok(dishService.ensureDefaultSku(dishId));
    }

    @PostMapping
    @RequirePermission("dish:price:edit")
    public Result<Long> create(@RequestBody Dish dish) {
        return Result.ok(dishService.create(dish));
    }

    @PutMapping("/{id}")
    @RequirePermission("dish:price:edit")
    public Result<Void> update(@PathVariable Long id, @RequestBody Dish dish) {
        dish.setId(id);
        dishService.update(dish);
        return Result.ok(null);
    }

    @PostMapping("/{id}/status")
    @RequirePermission("dish:price:edit")
    public Result<Void> setStatus(@PathVariable Long id, @RequestBody Map<String, Integer> body) {
        dishService.setStatus(id, body.get("status"));
        return Result.ok(null);
    }

    /** 设置绝对售罄目标；重试同一目标不会反向翻转。 */
    @PostMapping("/{id}/sold-out")
    @RequirePermission("dish:price:edit")
    public Result<SoldOutResult> setSoldOut(@PathVariable Long id, @RequestBody SoldOutRequest body) {
        return Result.ok(dishService.setSoldOut(id, body.soldOut()));
    }

    /** 改价：敏感操作，后端记日志，前端对 >30% 幅度二次确认 */
    @PutMapping("/{id}/price")
    @RequirePermission("dish:price:edit")
    public Result<Void> changePrice(@PathVariable Long id, @RequestBody PriceRequest req) {
        dishService.changePrice(id, req.price(), req.vipPrice());
        return Result.ok(null);
    }

    /* ---------------- 规格 ---------------- */

    @GetMapping("/{id}/spec")
    @RequirePermission("dish:view")
    public Result<List<DishSpec>> specs(@PathVariable Long id) {
        return Result.ok(dishService.specs(id));
    }

    @PostMapping("/{id}/spec")
    @RequirePermission("dish:price:edit")
    public Result<Long> addSpec(@PathVariable Long id, @RequestBody DishSpec spec) {
        if(spec.getDishId()!=null && !java.util.Objects.equals(id,spec.getDishId()))
            throw new com.dining.saas.common.BizException(com.dining.saas.common.ResultCode.PARAM_ERROR,"规格与路径菜品不一致");
        spec.setDishId(id);
        return Result.ok(dishService.addSpec(spec));
    }

    /** D13：编辑规格（改加价只影响新单 —— order_item 存的是快照） */
    @PutMapping("/spec/{specId}")
    @RequirePermission("dish:price:edit")
    public Result<Void> updateSpec(@PathVariable Long specId, @RequestBody DishSpec spec) {
        dishService.updateSpec(specId, spec);
        return Result.ok(null);
    }

    @DeleteMapping("/spec/{specId}")
    @RequirePermission("dish:price:edit")
    public Result<Void> deleteSpec(@PathVariable Long specId) {
        dishService.deleteSpec(specId);
        return Result.ok(null);
    }

    /* ---------------- 套餐 ----------------
     * ⚠️ 路径偏差：清单 D18–D20 的路径是 /admin/combo/**（见 ComboController，以清单为准）。
     * 下面三个旧路径保留给已上线的调用方，行为与 ComboController 完全一致（同一 Service）。 */

    @GetMapping("/combo/{id}/items")
    @RequirePermission("dish:view")
    public Result<List<ComboItem>> comboItems(@PathVariable Long id) {
        return Result.ok(comboService.items(id));
    }

    @PostMapping("/combo/{id}/items")
    @RequirePermission("dish:price:edit")
    public Result<Void> addComboItem(@PathVariable Long id, @RequestBody ComboItem item) {
        comboService.addItem(id, item);
        return Result.ok(null);
    }

    @DeleteMapping("/combo/item/{itemId}")
    @RequirePermission("dish:price:edit")
    public Result<Void> removeComboItem(@PathVariable Long itemId) {
        comboService.removeItem(itemId);
        return Result.ok(null);
    }
}
