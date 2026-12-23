package com.dining.saas.module.dish.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.service.ComboService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 套餐（接口清单 D16–D20，路径以清单 /admin/combo 为准）。
 *
 * <p>套餐本体就是 {@code dish.type=2} 的一条记录 —— 不拆表，
 * 因为套餐在很多场景下就是"一个菜品"（可被首页区块引用、可被下单）。
 *
 * <p>套餐三条铁律（方案 9.4）：
 * 不叠加会员价（{@code vip_price} 必须为空）、不可叠加券、
 * 下单后必须展开成子菜品推 KDS（{@code ComboService#expand}）。
 */
@RestController
@RequestMapping("/admin/combo")
@RequiredArgsConstructor
public class ComboController {

    private final ComboService comboService;

    /** D16：建套餐（强制 type=2；带 vip_price 直接拒绝） */
    @PostMapping
    @RequirePermission("dish:price:edit")
    public Result<Long> create(@RequestBody Dish combo) {
        return Result.ok(comboService.create(combo));
    }

    /** D17：编辑套餐本体（改价走 D11） */
    @PutMapping("/{id}")
    @RequirePermission("dish:price:edit")
    public Result<Void> update(@PathVariable Long id, @RequestBody Dish combo) {
        comboService.update(id, combo);
        return Result.ok(null);
    }

    /** D18：套餐构成 */
    @GetMapping("/{id}/items")
    @RequirePermission("dish:view")
    public Result<List<ComboItem>> items(@PathVariable Long id) {
        return Result.ok(comboService.items(id));
    }

    /** D19：添加 / 更新子菜品（同一子菜品重复提交 = 更新数量，upsert） */
    @PostMapping("/{id}/items")
    @RequirePermission("dish:price:edit")
    public Result<Void> addItem(@PathVariable Long id, @RequestBody ComboItem item) {
        comboService.addItem(id, item);
        return Result.ok(null);
    }

    /** D20：移除子菜品 */
    @DeleteMapping("/{id}/item/{itemId}")
    @RequirePermission("dish:price:edit")
    public Result<Void> removeItem(@PathVariable Long id, @PathVariable Long itemId) {
        comboService.removeItem(id,itemId);
        return Result.ok(null);
    }
}
