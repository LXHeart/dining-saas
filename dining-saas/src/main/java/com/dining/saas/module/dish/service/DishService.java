package com.dining.saas.module.dish.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.dining.saas.module.dish.dto.SoldOutRequest;
import com.dining.saas.module.dish.dto.SoldOutResult;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.DishCategory;
import com.dining.saas.module.dish.entity.DishSpec;
import com.dining.saas.module.dish.entity.Sku;
import com.dining.saas.module.dish.mapper.DishCategoryMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.dish.mapper.DishSpecMapper;
import com.dining.saas.module.dish.mapper.SkuMapper;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import com.dining.saas.security.ShopScopeResolver;
import com.dining.saas.tenant.TenantContext;
import java.util.Objects;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 菜品服务（接口清单 D01–D15）。
 *
 * <p><b>改价只对新单生效</b>：订单明细存的是价格快照，
 * 所以改这里不会影响已下单的顾客 —— 避免"正在用餐被中途变价"这种体验事故。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DishService {

    private final DishMapper dishMapper;
    private final DishCategoryMapper categoryMapper;
    private final DishSpecMapper specMapper;
    private final SkuMapper skuMapper;
    private final ShopScopeResolver scopes;
    private final CatalogAccess access;
    private final com.dining.saas.module.merchant.service.OpeningMenuWriterTx menuWriter;
    private final CatalogCommandStore catalogCommands;

    /* ---------------- 分类 ---------------- */

    public List<DishCategory> categories(Long shopId) {
        return categoryMapper.selectList(scopes.requested(shopId).restrict(new LambdaQueryWrapper<DishCategory>()
                .apply("EXISTS (SELECT 1 FROM shop scope_shop WHERE scope_shop.id=dish_category.shop_id AND scope_shop.merchant_id=dish_category.merchant_id AND scope_shop.merchant_id={0})",TenantContext.getTenantId())
                .orderByAsc(DishCategory::getSort), DishCategory::getShopId));
    }

    public Long createCategory(DishCategory category) { return menuWriter.createCategory(category, this::createCategoryLegacy); }
    private Long createCategoryLegacy(DishCategory category) {
        access.shop(scopes.requireWrite("dish:price:edit"),category.getShopId(),true);
        category.setId(null); category.setMerchantId(TenantContext.getTenantId());
        category.setStatus(1);
        categoryMapper.insert(category);
        return category.getId();
    }

    /** D03：编辑分类（改名 / 排序 / 启停）。只动传入的字段，shopId 不允许改 */
    public void updateCategory(Long id, DishCategory category) { menuWriter.updateCategory(id, category, c -> updateCategoryLegacy(id, c)); }
    private void updateCategoryLegacy(Long id, DishCategory category) {
        DishCategory exist = access.category(id, scopes.requireWrite("dish:price:edit"), true);
        if(category.getShopId()!=null && !Objects.equals(category.getShopId(),exist.getShopId())) throw CatalogAccess.denied();
        DishCategory update = new DishCategory();
        update.setId(id);
        update.setName(category.getName());
        update.setSort(category.getSort());
        update.setStatus(category.getStatus());
        categoryMapper.updateById(update);
    }

    public void deleteCategory(Long id) { menuWriter.deleteCategory(id, () -> deleteCategoryLegacy(id)); }
    private void deleteCategoryLegacy(Long id) {
        access.category(id, scopes.requireWrite("dish:price:edit"), true);
        Long dishCount = dishMapper.selectCount(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getCategoryId, id));
        if (dishCount != null && dishCount > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该分类下还有菜品，不能删除");
        }
        categoryMapper.deleteById(id);
    }

    /* ---------------- 菜品 ---------------- */

    public PageResult<Dish> list(Long shopId, Long categoryId, long page, long pageSize) {
        return list(shopId, categoryId, null, null, page, pageSize);
    }

    public PageResult<Dish> list(Long shopId, Long categoryId, String keyword, String saleState,
                                 long page, long pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页参数不合法");
        }
        if (saleState != null && !saleState.isBlank()
                && !List.of("on_sale", "off_sale", "sold_out").contains(saleState)) {
            throw new BizException(ResultCode.PARAM_ERROR, "菜品销售状态不合法");
        }
        String name = keyword == null ? null : keyword.trim();
        var p = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<Dish>(page, pageSize);
        var scope = scopes.requested(shopId);
        if(categoryId!=null) {
            DishCategory category = access.category(categoryId, scope, false);
            if(shopId!=null && !Objects.equals(shopId,category.getShopId())) throw CatalogAccess.denied();
        }
        var w = scope.restrict(new LambdaQueryWrapper<Dish>(), Dish::getShopId)
                .apply("EXISTS (SELECT 1 FROM shop scope_shop WHERE scope_shop.id=dish.shop_id AND scope_shop.merchant_id=dish.merchant_id AND scope_shop.merchant_id={0})",TenantContext.getTenantId())
                .eq(categoryId != null, Dish::getCategoryId, categoryId)
                .like(name != null && !name.isEmpty(), Dish::getName, name)
                .eq("on_sale".equals(saleState), Dish::getStatus, 1)
                .eq("off_sale".equals(saleState), Dish::getStatus, 0)
                .eq("on_sale".equals(saleState) || "off_sale".equals(saleState), Dish::getSoldOut, 0)
                .eq("sold_out".equals(saleState), Dish::getSoldOut, 1)
                .orderByAsc(Dish::getSort).orderByAsc(Dish::getId);
        var res = dishMapper.selectPage(p, w);
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), res.getRecords());
    }

    /** D06：菜品详情（菜品本体 + 规格 + SKU + 当天限量），编辑页一次拉全 */
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public DishDetail detail(Long dishId) {
        Dish dish = access.dish(dishId);
        List<DishSpec> specs = specMapper.selectList(new LambdaQueryWrapper<DishSpec>()
                .eq(DishSpec::getDishId, dishId)
                .orderByAsc(DishSpec::getSpecGroup)
                .orderByAsc(DishSpec::getSort));
        List<Sku> skus = skuMapper.selectList(new LambdaQueryWrapper<Sku>()
                .eq(Sku::getDishId, dishId)
                .orderByAsc(Sku::getId));
        return new DishDetail(dish, specs, skus,catalogCommands.dishRevision(TenantContext.getTenantId(),dishId));
    }

    public record DishDetail(Dish dish, List<DishSpec> specs, List<Sku> skus,String revision) {
    }

    public com.dining.saas.module.dish.dto.DefaultSkuResult ensureDefaultSku(Long dishId) { return menuWriter.ensureDefaultSku(dishId); }

    public Long create(Dish dish) { return menuWriter.dishCreate(dish, this::createLegacy); }
    private Long createLegacy(Dish dish) {        access.shop(scopes.requireWrite("dish:price:edit"),dish.getShopId(),true);
        access.sameShopCategory(dish.getCategoryId(),dish.getShopId());
        dish.setId(null); dish.setMerchantId(TenantContext.getTenantId());
        dish.setType(dish.getType()==null?1:dish.getType());
        validateType(dish.getType());
        // 套餐不允许设会员价：套餐已是特价，再打折就是双重让利
        if (Integer.valueOf(2).equals(dish.getType()) && dish.getVipPrice() != null) {
            throw new BizException(ResultCode.BIZ_ERROR, "套餐不支持会员价");
        }
        dish.setStatus(dish.getStatus() == null ? 1 : dish.getStatus());
        dish.setSoldOut(0);
        dish.setMonthlySales(0);
        dishMapper.insert(dish);
        return dish.getId();
    }

    /** Combo false delegation enters the original legacy work directly under the single combo owner. */
    Long createDirect(Dish dish) { return createLegacy(dish); }
    void updateDirect(Dish dish) { updateLegacy(dish); }

    public void update(Dish dish) { menuWriter.dishUpdate(dish, d -> updateLegacy(d)); }
    private void updateLegacy(Dish dish) {
        Dish exist = access.writeDish(scopes.requireWrite("dish:price:edit"),dish.getId());
        if(dish.getShopId()!=null && !Objects.equals(dish.getShopId(),exist.getShopId())) throw CatalogAccess.denied();
        if(dish.getType()!=null && !Objects.equals(dish.getType(),exist.getType()))
            throw new BizException(ResultCode.PARAM_ERROR,"不能变更菜品所属门店或单品/套餐类型");
        access.sameShopCategory(dish.getCategoryId(),exist.getShopId());
        if (Integer.valueOf(2).equals(exist.getType()) && dish.getVipPrice() != null) {
            throw new BizException(ResultCode.BIZ_ERROR, "套餐不支持会员价");
        }
        Dish update=new Dish(); update.setId(exist.getId());
        update.setCategoryId(dish.getCategoryId());update.setName(dish.getName());
        update.setDescription(dish.getDescription());update.setImageUrl(dish.getImageUrl());
        update.setPrice(dish.getPrice());update.setVipPrice(dish.getVipPrice());update.setOriginPrice(dish.getOriginPrice());
        update.setUnit(dish.getUnit());update.setSort(dish.getSort());update.setStatus(dish.getStatus());
        dishMapper.updateById(update);
    }

    /** 上下架 */
    public void setStatus(Long dishId, Integer status) { menuWriter.setStatus(dishId, status, () -> setStatusLegacy(dishId, status)); }
    private void setStatusLegacy(Long dishId, Integer status) {
        access.writeDish(scopes.requireWrite("dish:price:edit"),dishId);
        if(status==null || (status!=0 && status!=1)) throw new BizException(ResultCode.PARAM_ERROR,"上下架状态不合法");
        Dish update = new Dish();
        update.setId(dishId);
        update.setStatus(status);
        dishMapper.updateById(update);
    }

    /** 售罄绝对目标；只在首次进入售罄时记录时间。 */
    public SoldOutResult setSoldOut(Long dishId, Integer soldOut) {
        SoldOutRequest.requireTarget(soldOut);
        return menuWriter.setSoldOut(dishId, soldOut, () -> setSoldOutLegacy(dishId, soldOut));
    }
    private SoldOutResult setSoldOutLegacy(Long dishId, int soldOut) {
        Dish dish = access.writeDish(scopes.requireWrite("dish:price:edit"),dishId);
        boolean changed = !Integer.valueOf(soldOut).equals(dish.getSoldOut());
        LocalDateTime at = soldOut == 0 ? null : changed ? LocalDateTime.now() : dish.getSoldOutAt();
        if (changed || (soldOut == 0 && dish.getSoldOutAt() != null)) {
            int rows = dishMapper.update(null, new LambdaUpdateWrapper<Dish>()
                    .eq(Dish::getId, dishId).eq(Dish::getMerchantId, TenantContext.getTenantId())
                    .set(Dish::getSoldOut, soldOut).set(Dish::getSoldOutAt, at));
            if (rows != 1) throw new BizException(ResultCode.BIZ_ERROR, "菜品状态写入失败，请重新查询");
        }
        return new SoldOutResult(dish.getId(), soldOut, dish.getStatus());
    }

    /**
     * 改价。这是敏感操作：写操作日志（含改前/改后值），
     * 前端还应对 >30% 的幅度做二次确认。
     */
    public void changePrice(Long dishId, Long newPrice, Long newVipPrice) { menuWriter.changePrice(dishId, newPrice, newVipPrice, () -> changePriceLegacy(dishId, newPrice, newVipPrice)); }
    private void changePriceLegacy(Long dishId, Long newPrice, Long newVipPrice) {
        Dish dish = access.writeDish(scopes.requireWrite("dish:price:edit"),dishId);
        if (newPrice == null || newPrice < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "价格不合法");
        }
        if (Integer.valueOf(2).equals(dish.getType()) && newVipPrice != null) {
            throw new BizException(ResultCode.BIZ_ERROR, "套餐不支持会员价");
        }

        log.warn("price changed: dish={} ({} -> {}), operator={}",
                dishId, dish.getPrice(), newPrice, UserContext.getUserId());

        Dish update = new Dish();
        update.setId(dishId);
        update.setPrice(newPrice);
        update.setVipPrice(newVipPrice);
        dishMapper.updateById(update);
    }

    /* ---------------- 规格 ---------------- */

    public List<DishSpec> specs(Long dishId) {
        access.dish(dishId);
        return specMapper.selectList(new LambdaQueryWrapper<DishSpec>()
                .eq(DishSpec::getDishId, dishId)
                .orderByAsc(DishSpec::getSpecGroup)
                .orderByAsc(DishSpec::getSort));
    }

    public Long addSpec(DishSpec spec) { return menuWriter.addSpec(spec, this::addSpecLegacy); }
    private Long addSpecLegacy(DishSpec spec) {
        access.writeDish(scopes.requireWrite("dish:price:edit"),spec.getDishId());
        spec.setId(null); spec.setMerchantId(TenantContext.getTenantId());
        if(spec.getPriceDelta()!=null && spec.getPriceDelta()<0) throw new BizException(ResultCode.PARAM_ERROR,"规格加价不合法");
        spec.setStatus(1);
        specMapper.insert(spec);
        return spec.getId();
    }

    /** D13：编辑规格（组 / 值 / 加价 / 排序 / 启停）。改加价只影响新单，历史订单是快照 */
    public void updateSpec(Long specId, DishSpec spec) { menuWriter.updateSpec(specId, spec, s -> updateSpecLegacy(specId, s)); }
    private void updateSpecLegacy(Long specId, DishSpec spec) {
        DishSpec exist = writeSpec(specId);
        if(spec.getDishId()!=null && !Objects.equals(spec.getDishId(),exist.getDishId())) throw CatalogAccess.denied();
        if (spec.getPriceDelta() != null && spec.getPriceDelta() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "规格加价不合法");
        }
        DishSpec update = new DishSpec();
        update.setId(specId);
        update.setSpecGroup(spec.getSpecGroup());
        update.setSpecValue(spec.getSpecValue());
        update.setPriceDelta(spec.getPriceDelta());
        update.setSort(spec.getSort());
        update.setStatus(spec.getStatus());
        specMapper.updateById(update);
    }

    public void deleteSpec(Long specId) { menuWriter.deleteSpec(specId, () -> deleteSpecLegacy(specId)); }
    private void deleteSpecLegacy(Long specId) {
        writeSpec(specId);
        specMapper.deleteById(specId);
    }

    private DishSpec writeSpec(Long id) {
        var scope=scopes.requireWrite("dish:price:edit");
        DishSpec before=specMapper.selectById(id);
        if(before==null) throw CatalogAccess.denied();
        access.writeDish(scope,before.getDishId());
        DishSpec current=specMapper.selectOne(new LambdaQueryWrapper<DishSpec>().eq(DishSpec::getId,id).last("FOR UPDATE"));
        if(current==null || !Objects.equals(current.getDishId(),before.getDishId())) throw CatalogAccess.denied();
        return current;
    }
    private void validateType(Integer type) {
        if(type==null || (type!=1 && type!=2)) throw new BizException(ResultCode.PARAM_ERROR,"菜品类型不合法");
    }
}
