package com.dining.saas.module.dish.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Catalog writes use actor -> shop -> object. Shop is the stable parent mutex
 * for categories, dishes, combo composition and home-block full replacements.
 * Callers must already hold the actor lock in an actual RC transaction. */
@Component @RequiredArgsConstructor
public class CatalogAccess {
    private final ShopMapper shops;
    private final DishMapper dishes;
    private final DishCategoryMapper categories;
    private final ShopScopeResolver scopes;

    public static BizException denied() { return new BizException(ResultCode.FORBIDDEN, "对象不存在或不在可访问门店内"); }
    public void shop(ShopScope scope, Long id, boolean lock) {
        scope.require(id);
        if (shops.selectOne(new LambdaQueryWrapper<Shop>().eq(Shop::getId,id).last(lock,"FOR UPDATE")) == null) throw denied();
    }
    public Dish dish(Long id) {
        Dish d = id == null ? null : dishes.selectById(id);
        if(d == null) throw denied();
        shop(scopes.current(),d.getShopId(),false);
        return d;
    }
    public Dish writeDish(ShopScope scope, Long id) {
        Dish before = id == null ? null : dishes.selectById(id);
        if(before == null) throw denied();
        shop(scope,before.getShopId(),true);
        Dish current = dishes.selectOne(new LambdaQueryWrapper<Dish>().eq(Dish::getId,id).last("FOR UPDATE"));
        if(current == null || !java.util.Objects.equals(before.getShopId(),current.getShopId())) throw denied();
        scope.require(current.getShopId());
        return current;
    }
    public DishCategory category(Long id, ShopScope scope, boolean write) {
        DishCategory c = id == null ? null : categories.selectById(id);
        if(c == null) throw denied();
        shop(scope,c.getShopId(),write);
        if(write) {
            DishCategory current = categories.selectOne(new LambdaQueryWrapper<DishCategory>().eq(DishCategory::getId,id).last("FOR UPDATE"));
            if(current == null || !java.util.Objects.equals(current.getShopId(),c.getShopId())) throw denied();
            c=current;
        }
        return c;
    }
    public void sameShopCategory(Long id, Long shopId) {
        if(id == null) return;
        DishCategory c=categories.selectById(id);
        if(c == null || !java.util.Objects.equals(c.getShopId(),shopId)) throw denied();
    }
}
