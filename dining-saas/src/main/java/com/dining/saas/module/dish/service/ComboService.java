package com.dining.saas.module.dish.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.mapper.ComboItemMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import com.dining.saas.security.ShopScopeResolver;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

/**
 * 套餐服务（接口清单 D16–D20）。
 *
 * <p>三条铁律（方案 9.4）：
 * <ol>
 *   <li>套餐<b>不叠加会员价</b>（vip_price 必须为空）；</li>
 *   <li>套餐<b>不可叠加优惠券</b>（由 coupon_template.exclude_combo 控制）；</li>
 *   <li>下单后<b>必须展开成子菜品推 KDS</b> —— 只显示"双人套餐 x1"厨师没法干活。</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class ComboService {

    private final ComboItemMapper comboItemMapper;
    private final DishMapper dishMapper;
    private final DishService dishService;
    private final IdGenerator idGenerator;
    private final CatalogAccess access;
    private final ShopScopeResolver scopes;
    private final com.dining.saas.module.merchant.service.OpeningMenuWriterTx menuWriter;

    public List<ComboItem> items(Long comboId) {
        Dish combo=access.dish(comboId);
        if(!Integer.valueOf(2).equals(combo.getType())) throw CatalogAccess.denied();
        List<ComboItem> items=comboItemMapper.selectList(new LambdaQueryWrapper<ComboItem>()
                .eq(ComboItem::getComboId, comboId).orderByAsc(ComboItem::getSort));
        for(ComboItem item:items) requireChild(combo,item.getDishId());
        return items;
    }

    /* ==================== D16 / D17 套餐本体 ==================== */

    /**
     * D16：建套餐 —— 就是建一条 {@code dish.type=2}，铁律校验复用 {@link DishService#create}。
     */
    public Long create(Dish combo) {
        return menuWriter.comboCreate(combo, c -> { c.setType(2); return dishService.createDirect(c); });
    }

    /** D17：编辑套餐（改价走 D11，这里改名称 / 图 / 描述等本体字段） */
    public void update(Long comboId, Dish combo) { menuWriter.comboUpdate(comboId, combo, c -> updateLegacy(comboId, c)); }
    private void updateLegacy(Long comboId, Dish combo) {
        Dish exist = access.writeDish(scopes.requireWrite("dish:price:edit"),comboId);
        if (exist == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "套餐不存在");
        }
        if (!Integer.valueOf(2).equals(exist.getType())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该菜品不是套餐，请走菜品编辑");
        }
        combo.setId(comboId);
        combo.setType(2);   // 不允许把套餐改回单品 —— combo_item 会变成孤儿数据
        dishService.updateDirect(combo);
    }

    /* ==================== D19 / D20 套餐构成 ==================== */

    /**
     * D19：添加 / 更新子菜品。同一子菜品重复提交时更新数量（upsert，吃 uk_combo_dish）。
     */
    public void addItem(Long comboId, ComboItem item) { menuWriter.comboAddItem(comboId, item, frozen -> addItemLegacy(comboId, frozen)); }
    private void addItemLegacy(Long comboId, ComboItem item) {
        item.setComboId(comboId);
        Dish combo = access.writeDish(scopes.requireWrite("dish:price:edit"),comboId);
        if (combo == null || !Integer.valueOf(2).equals(combo.getType())) {
            throw new BizException(ResultCode.BIZ_ERROR, "套餐不存在或该菜品不是套餐");
        }

        requireChild(combo,item.getDishId());

        if (item.getQty() == null || item.getQty() <= 0) {
            item.setQty(1);
        }
        if (item.getReplaceable() == null) {
            item.setReplaceable(0);
        }
        comboItemMapper.upsert(idGenerator.nextId(), TenantContext.getTenantId(),
                comboId, item.getDishId(), item.getQty(), item.getReplaceable(),
                item.getSort() == null ? 0 : item.getSort());
    }

    public void removeItem(Long itemId) { removeItem(null,itemId); }

    public void removeItem(Long expectedComboId, Long itemId) { menuWriter.comboRemoveItem(expectedComboId, itemId, () -> removeItemLegacy(expectedComboId, itemId)); }
    private void removeItemLegacy(Long expectedComboId, Long itemId) {
        var scope=scopes.requireWrite("dish:price:edit");
        ComboItem item=comboItemMapper.selectById(itemId);
        if(item==null || (expectedComboId!=null && !Objects.equals(expectedComboId,item.getComboId()))) throw CatalogAccess.denied();
        Dish combo=access.writeDish(scope,item.getComboId());
        if(!Integer.valueOf(2).equals(combo.getType())) throw CatalogAccess.denied();
        ComboItem current=comboItemMapper.selectOne(new LambdaQueryWrapper<ComboItem>().eq(ComboItem::getId,itemId).last("FOR UPDATE"));
        if(current==null || !Objects.equals(item.getComboId(),current.getComboId())) throw CatalogAccess.denied();
        requireChild(combo,current.getDishId());
        comboItemMapper.deleteById(itemId);
    }

    private void requireChild(Dish combo,Long childId) {
        Dish sub=childId==null?null:dishMapper.selectById(childId);
        if(sub==null || !Objects.equals(combo.getShopId(),sub.getShopId())) throw CatalogAccess.denied();
        if(!Integer.valueOf(1).equals(sub.getType())) throw new BizException(ResultCode.BIZ_ERROR,"套餐暂不支持嵌套子套餐");
    }

    /**
     * 展开套餐为子菜品。下单时调用它生成 KDS 明细。
     *
     * <p>返回的是"子菜品 + 数量"列表，套餐本身的价格不按子菜品累加 ——
     * 套餐有自己的价格（方案 9.4）。
     */
    public List<ComboItem> expand(Long comboId) {
        List<ComboItem> items = items(comboId);
        if (items.isEmpty()) {
            throw new BizException(ResultCode.BIZ_ERROR, "套餐尚未配置子菜品，不能售卖");
        }
        return items;
    }
}
