package com.dining.saas.module.store.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.DishCategory;
import com.dining.saas.module.dish.entity.DishSpec;
import com.dining.saas.module.dish.mapper.ComboItemMapper;
import com.dining.saas.module.dish.mapper.DishCategoryMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.dish.mapper.DishSpecMapper;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.store.dto.ShopRow;
import com.dining.saas.module.store.entity.BusinessHour;
import com.dining.saas.module.store.mapper.BusinessHourMapper;
import com.dining.saas.module.store.mapper.ShopViewMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * C 端门店浏览（M09 门店信息 / M10 全菜单 / M11 菜品详情）。
 *
 * <p>菜单是<b>门店级</b>的（价格与售罄按门店存），会员池才是商户级 ——
 * 所以 shopId 是这三个接口的必经参数。售罄菜品<b>仍下发</b>（soldOut=true 供置灰），
 * 真正拦截在结算/下单（3002）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShopViewService {

    private final ShopViewMapper shopViewMapper;
    private final BusinessHourMapper businessHourMapper;
    private final DishCategoryMapper categoryMapper;
    private final DishMapper dishMapper;
    private final DishSpecMapper specMapper;
    private final com.dining.saas.module.dish.mapper.SkuMapper skuMapper;
    private final ComboItemMapper comboItemMapper;
    private final SecretCipher secretCipher;
    private final com.dining.saas.module.entitlement.service.EntitlementReader entitlements;

    /* ==================== 响应结构 ==================== */

    public record ShopVO(String shopId, String name, int type, String contactPhone,
                         String province, String city, String address,
                         Integer businessStatus, boolean isOpenNow, List<HourVO> businessHours,
                         String lifecycle,String statusReason,boolean canAcceptNewOrder,
                         int tradingContractVersion,String calendarVersion,String calendarStatus,String scheduleState,String scheduleDate,
                         String businessDate,String businessDayStatus,String zone,long evaluatedAt,Long nextBoundaryAt) {
    }

    public record HourVO(int dayType, String openTime, String closeTime) {
    }

    public record MenuVO(String shopId, List<CategoryVO> categories, List<MenuDishVO> dishes) {
    }

    public record CategoryVO(String categoryId, String name, int sort) {
    }

    public record MenuDishVO(String dishId, String categoryId, String name, int type,
                             String imageUrl, long price, Long vipPrice, Long originPrice,
                             String unit, int monthlySales, boolean soldOut, List<SpecVO> specs, List<SkuVO> skus, String defaultSkuId) {
    }

    public record SkuVO(String skuId, String name, long priceDelta, Integer status) {}

    public record SpecVO(String specGroup, String specValue, long priceDelta, String specId) {
    }

    private SpecVO toSpecVO(DishSpec spec) {
        return new SpecVO(spec.getSpecGroup(), spec.getSpecValue(), nvl(spec.getPriceDelta()),
                String.valueOf(spec.getId()));
    }

    public record DishVO(String dishId, String name, int type, String description, String imageUrl,
                         long price, Long vipPrice, Long originPrice, String unit,
                         int monthlySales, boolean soldOut, List<SpecVO> specs,
                         List<ComboItemVO> comboItems, List<SkuVO> skus, String defaultSkuId) {
    }

    /** type=2 套餐时返回；type=1 恒为 null */
    public record ComboItemVO(String dishId, String name, String imageUrl,
                              int qty, boolean replaceable, int sort) {
    }

    /* ==================== M09 门店信息 ==================== */

    public ShopVO shop(Long shopId) {
        if(shopId==null)throw new BizException(ResultCode.PARAM_MISSING,"缺少门店参数");
        return entitlements.readShop(TenantContext.getTenantId(),shopId,availability -> projectShop(shopId,availability));
    }

    private ShopVO projectShop(Long shopId,com.dining.saas.module.entitlement.service.EntitlementReader.ShopStatus availability) {
        ShopRow shop = requireExistingShop(shopId);

        List<BusinessHour> hours = businessHourMapper.selectList(
                new LambdaQueryWrapper<BusinessHour>()
                        .eq(BusinessHour::getShopId, shopId)
                        .eq(BusinessHour::getStatus, 1)
                        .orderByAsc(BusinessHour::getDayType)
                        .orderByAsc(BusinessHour::getOpenTime));

        var trading=availability.trading();

        return new ShopVO(String.valueOf(shop.getId()), shop.getName(),
                shop.getType() == null ? 1 : shop.getType(),
                decryptPhone(shop.getContactPhoneEnc()),
                shop.getProvince(), shop.getCity(), shop.getAddress(),
                availability.businessStatus(),
                "OPEN".equals(trading.scheduleState()),
                hours.stream().map(h -> new HourVO(h.getDayType(), h.getOpenTime(), h.getCloseTime()))
                        .toList(),availability.lifecycle(),availability.statusReason(),availability.canAcceptNewOrder(),
                trading.tradingContractVersion(),trading.calendarVersion(),trading.calendarStatus(),trading.scheduleState(),trading.scheduleDate(),
                trading.businessDate(),trading.businessDayStatus(),trading.zone(),trading.evaluatedAt(),trading.nextBoundaryAt());
    }

    /* ==================== M10 全菜单 ==================== */

    public MenuVO menu(Long shopId) {
        requireAvailableShop(shopId);

        List<CategoryVO> categories = categoryMapper.selectList(
                        new LambdaQueryWrapper<DishCategory>()
                                .eq(DishCategory::getShopId, shopId)
                                .eq(DishCategory::getStatus, 1)
                                .orderByAsc(DishCategory::getSort))
                .stream().map(c -> new CategoryVO(String.valueOf(c.getId()), c.getName(), nvl(c.getSort())))
                .toList();

        // 仅上架菜品；售罄的仍返回（前端置灰），下单时才拦
        List<Dish> dishes = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getShopId, shopId)
                .eq(Dish::getStatus, 1)
                .orderByAsc(Dish::getSort));

        Map<Long, List<DishSpec>> specsByDish = loadSpecs(
                dishes.stream().map(Dish::getId).toList());

        Map<Long, List<SkuVO>> skusByDish = loadSkus(dishes.stream().map(Dish::getId).toList());
        List<MenuDishVO> rows = dishes.stream().map(d -> new MenuDishVO(
                String.valueOf(d.getId()),
                d.getCategoryId() == null ? null : String.valueOf(d.getCategoryId()),
                d.getName(), nvl(d.getType()), d.getImageUrl(), nvl(d.getPrice()),
                effectiveVipPrice(d), d.getOriginPrice(), d.getUnit(),
                nvl(d.getMonthlySales()), isSoldOut(d),
                specsByDish.getOrDefault(d.getId(), List.of()).stream()
                        .map(this::toSpecVO)
                        .toList(), skusByDish.getOrDefault(d.getId(), List.of()),
                defaultSkuId(skusByDish.getOrDefault(d.getId(), List.of()))))
                .toList();

        return new MenuVO(String.valueOf(shopId), categories, rows);
    }

    /* ==================== M11 菜品详情 ==================== */

    public DishVO dish(Long dishId) {
        Dish d = dishMapper.selectById(dishId);
        if (d == null) {
            // 跨商户的 dishId 被租户拦截器过滤后同样是 null —— 不区分提示，避免探测
            throw new BizException(ResultCode.BIZ_ERROR, "菜品不存在");
        }
        if (!Objects.equals(d.getMerchantId(), TenantContext.getTenantId())) {
            log.error("!!! 越权访问：dish={} 属于商户 {}, 当前商户 {}",
                    dishId, d.getMerchantId(), TenantContext.peekTenantId());
            throw new BizException(ResultCode.OVER_PERMISSION);
        }
        if (!Integer.valueOf(1).equals(d.getStatus())) {
            throw new BizException(ResultCode.DISH_OFF_SHELF);
        }

        Map<Long, List<DishSpec>> specsByDish = loadSpecs(List.of(d.getId()));

        // 套餐展开 comboItems —— 下单后 KDS 按它拆子菜品，这是后厨能干活的唯一依据
        List<ComboItemVO> comboItems = null;
        if (Integer.valueOf(2).equals(d.getType())) {
            List<ComboItem> subs = comboItemMapper.selectList(new LambdaQueryWrapper<ComboItem>()
                    .eq(ComboItem::getComboId, d.getId())
                    .orderByAsc(ComboItem::getSort));
            Map<Long, Dish> subDishes = subs.isEmpty() ? Map.of()
                    : dishMapper.selectBatchIds(subs.stream().map(ComboItem::getDishId).toList())
                            .stream().collect(Collectors.toMap(Dish::getId, x -> x));
            comboItems = subs.stream().map(sub -> {
                Dish sd = subDishes.get(sub.getDishId());
                return new ComboItemVO(String.valueOf(sub.getDishId()),
                        sd == null ? "" : sd.getName(),
                        sd == null ? null : sd.getImageUrl(),
                        nvl(sub.getQty()),
                        Integer.valueOf(1).equals(sub.getReplaceable()),
                        nvl(sub.getSort()));
            }).toList();
        }

        List<SkuVO> skus = loadSkus(List.of(d.getId())).getOrDefault(d.getId(), List.of());
        return new DishVO(String.valueOf(d.getId()), d.getName(), nvl(d.getType()),
                d.getDescription(), d.getImageUrl(), nvl(d.getPrice()),
                effectiveVipPrice(d), d.getOriginPrice(), d.getUnit(),
                nvl(d.getMonthlySales()), isSoldOut(d),
                specsByDish.getOrDefault(d.getId(), List.of()).stream()
                        .map(this::toSpecVO)
                        .toList(),
                comboItems, skus, defaultSkuId(skus));
    }

    /* ==================== 公共校验（M07 复用） ==================== */

    /**
     * 门店存在、属于当前租户、未停用。任何一步不满足都按 3000 拒绝。
     */
    public ShopRow requireAvailableShop(Long shopId) {
        ShopRow shop=requireExistingShop(shopId);
        if (!Integer.valueOf(1).equals(shop.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "门店不存在或已停用");
        }
        return shop;
    }

    private ShopRow requireExistingShop(Long shopId) {
        if (shopId == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少门店参数");
        }
        ShopRow shop = shopViewMapper.findById(shopId);
        if (shop == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "门店不存在或已停用");
        }
        // 越权兜底：拦截器已注入条件，这里是防"raw SQL 绕过插件"的最后一道防线
        if (!Objects.equals(shop.getMerchantId(), TenantContext.getTenantId())) {
            log.error("!!! 越权访问：shop={} 属于商户 {}, 当前商户 {}",
                    shopId, shop.getMerchantId(), TenantContext.peekTenantId());
            throw new BizException(ResultCode.OVER_PERMISSION);
        }
        return shop;
    }

    /* ==================== helpers ==================== */

    private Map<Long, List<DishSpec>> loadSpecs(List<Long> dishIds) {
        if (dishIds.isEmpty()) {
            return Map.of();
        }
        return specMapper.selectList(new LambdaQueryWrapper<DishSpec>()
                        .in(DishSpec::getDishId, dishIds)
                        .eq(DishSpec::getStatus, 1)
                        .orderByAsc(DishSpec::getSort))
                .stream().collect(Collectors.groupingBy(DishSpec::getDishId));
    }

    private Map<Long, List<SkuVO>> loadSkus(List<Long> dishIds) {
        if (dishIds.isEmpty()) return Map.of();
        return skuMapper.selectList(new LambdaQueryWrapper<com.dining.saas.module.dish.entity.Sku>()
                .eq(com.dining.saas.module.dish.entity.Sku::getMerchantId, TenantContext.getTenantId())
                .in(com.dining.saas.module.dish.entity.Sku::getDishId, dishIds)
                .orderByAsc(com.dining.saas.module.dish.entity.Sku::getId)).stream()
                .collect(Collectors.groupingBy(com.dining.saas.module.dish.entity.Sku::getDishId,
                        Collectors.mapping(s -> new SkuVO(String.valueOf(s.getId()),
                                s.getSpecSignature() == null || s.getSpecSignature().isBlank() ? "标准份" : s.getSpecSignature(),
                                nvl(s.getPriceDelta()), s.getStatus()), Collectors.toList())));
    }

    private String defaultSkuId(List<SkuVO> skus) {
        return skus.size() == 1 && Integer.valueOf(1).equals(skus.get(0).status()) ? skus.get(0).skuId() : null;
    }

    /**
     * 对外展示的会员价：<b>套餐恒为空</b>（套餐已是特价，不叠加会员价）；
     * 单品也只在「有效」（&gt;0 且低于售价）时才展示 —— 否则会出现"会员价 0 元"
     * 或"会员价比原价贵"的页面事故。与结算引擎的有效性口径一致。
     */
    private Long effectiveVipPrice(Dish d) {
        if (Integer.valueOf(2).equals(d.getType()) || d.getVipPrice() == null) {
            return null;
        }
        long vip = d.getVipPrice();
        return vip > 0 && vip < nvl(d.getPrice()) ? vip : null;
    }

    private boolean isSoldOut(Dish d) {
        return Integer.valueOf(1).equals(d.getSoldOut());
    }

    /** 联系电话解密：密文列解开后展示；解不开返回 null，不让一个电话挡住门店页 */
    private String decryptPhone(byte[] enc) {
        if (enc == null || enc.length == 0) {
            return null;
        }
        try {
            return secretCipher.decryptToString(enc);
        } catch (Exception e) {
            log.warn("contact_phone_enc 解密失败，按未配置处理：{}", e.getMessage());
            return null;
        }
    }

    private int nvl(Integer v) {
        return v == null ? 0 : v;
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
