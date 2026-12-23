package com.dining.saas.module.store.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.store.service.ShopViewService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端门店与菜品浏览（接口清单 M09–M11）。
 *
 * <p>走 {@code /mini/**}，JWT 必须是 {@code token_type=member}；无权限点（登录即可）。
 */
@RestController
@RequestMapping("/mini")
@RequiredArgsConstructor
public class MiniShopController {

    private final ShopViewService shopViewService;

    /** M09 门店信息（营业状态 + 营业时段 + 跨夜 isOpenNow 判断） */
    @GetMapping("/shop/{shopId}")
    public Result<ShopViewService.ShopVO> shop(@PathVariable Long shopId) {
        return Result.ok(shopViewService.shop(shopId));
    }

    /** M10 门店全菜单（分类 + 菜品 + 规格 + 售罄置灰；菜单是门店级） */
    @GetMapping("/shop/{shopId}/menu")
    public Result<ShopViewService.MenuVO> menu(@PathVariable Long shopId) {
        return Result.ok(shopViewService.menu(shopId));
    }

    /** M11 菜品详情（套餐返回 comboItems，KDS 展开的唯一依据） */
    @GetMapping("/dish/{dishId}")
    public Result<ShopViewService.DishVO> dish(@PathVariable Long dishId) {
        return Result.ok(shopViewService.dish(dishId));
    }
}
