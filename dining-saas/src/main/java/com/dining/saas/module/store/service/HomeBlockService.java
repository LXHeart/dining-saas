package com.dining.saas.module.store.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.store.dto.CouponRow;
import com.dining.saas.module.store.entity.HomeBlock;
import com.dining.saas.module.store.entity.HomeBlockItem;
import com.dining.saas.module.store.mapper.HomeBlockItemMapper;
import com.dining.saas.module.store.mapper.HomeBlockMapper;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 首页区块（M07 列表 / M08 内容项，方案 9.5「改推荐位不用发版」）。
 *
 * <p>拆成两个接口是刻意的：首页先渲染区块骨架，再懒加载内容项。
 *
 * <p><b>定时上下线</b>：{@code [start_at, end_at)} 落在当前时刻内才下发（NULL 视为不限），
 * 支持午餐时段推商务套餐这类定时运营。过期/未上线的区块在服务端就过滤掉，
 * 不是发给前端让它自己藏。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HomeBlockService {

    private final java.time.Clock clock;
    private final HomeBlockMapper blockMapper;
    private final HomeBlockItemMapper itemMapper;
    private final DishMapper dishMapper;
    private final ShopViewService shopViewService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /* ==================== 响应结构 ==================== */

    public record BlockVO(String blockId, int type, String title, int sort, Object config) {
    }

    public record ItemVO(String itemId, int refType, String refId, int sort,
                         DishSnapshot dish, CouponVO coupon) {
    }

    /** refType=1/2 的菜品快照：字段够 C 端直接渲染列表，不用逐个调 M11 */
    public record DishSnapshot(int type, String name, String imageUrl, long price, Long vipPrice,
                               boolean soldOut, int monthlySales) {
    }

    /** refType=3 的券模板快照：字段够 C 端直接渲染「领券」卡片；领取动作走券接口 */
    public record CouponVO(String name, int type, long faceValue, long thresholdAmount,
                           Long maxDiscount, Long remainQuantity) {
    }

    /* ==================== M07 区块列表 ==================== */

    public List<BlockVO> blocks(Long shopId) {
        shopViewService.requireAvailableShop(shopId);

        LocalDateTime now = LocalDateTime.now(clock.withZone(java.time.ZoneId.of("Asia/Shanghai")));
        List<HomeBlock> blocks = blockMapper.selectList(new LambdaQueryWrapper<HomeBlock>()
                .eq(HomeBlock::getShopId, shopId)
                .eq(HomeBlock::getStatus, 1)
                // 时间窗在 SQL 里过滤（吃 idx_online 索引）：NULL 视为不限
                .and(w -> w.isNull(HomeBlock::getStartAt).or().le(HomeBlock::getStartAt, now))
                .and(w -> w.isNull(HomeBlock::getEndAt).or().gt(HomeBlock::getEndAt, now))
                .orderByAsc(HomeBlock::getSort));

        return blocks.stream()
                .map(b -> new BlockVO(String.valueOf(b.getId()), nvl(b.getType()), b.getTitle(),
                        nvl(b.getSort()), parseConfig(b.getConfigJson())))
                .toList();
    }

    /* ==================== M08 区块内容项 ==================== */

    public List<ItemVO> items(Long blockId) {
        HomeBlock block = blockMapper.selectById(blockId);
        if (block == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "内容已下架");
        }
        if (!Objects.equals(block.getMerchantId(), TenantContext.getTenantId())) {
            log.error("!!! 越权访问：home_block={} 属于商户 {}, 当前商户 {}",
                    blockId, block.getMerchantId(), TenantContext.peekTenantId());
            throw new BizException(ResultCode.OVER_PERMISSION);
        }

        LocalDateTime now = LocalDateTime.now(clock.withZone(java.time.ZoneId.of("Asia/Shanghai")));
        boolean offline = !Integer.valueOf(1).equals(block.getStatus())
                || (block.getStartAt() != null && block.getStartAt().isAfter(now))
                || (block.getEndAt() != null && !now.isBefore(block.getEndAt()));
        if (offline) {
            throw new BizException(ResultCode.BIZ_ERROR, "内容已下架");
        }

        shopViewService.requireAvailableShop(block.getShopId());
        List<HomeBlockItem> items = itemMapper.selectList(new LambdaQueryWrapper<HomeBlockItem>()
                .eq(HomeBlockItem::getBlockId, blockId)
                .eq(HomeBlockItem::getStatus, 1)
                .orderByAsc(HomeBlockItem::getSort));

        Map<Long, Dish> dishes = loadDishes(items);
        Map<Long, CouponRow> coupons = loadCoupons(items);

        return items.stream()
                .map(item -> {
                    if (item.getRefType() != null && item.getRefType() == 3) {
                        CouponRow c = coupons.get(item.getRefId());
                        if (c == null) {
                            return null;   // 券不存在/停用/过期：不占版位
                        }
                        return new ItemVO(String.valueOf(item.getId()), item.getRefType(),
                                String.valueOf(item.getRefId()), nvl(item.getSort()),
                                null, toCouponVO(c));
                    }
                    Dish d = dishes.get(item.getRefId());
                    if (d == null || !Objects.equals(d.getShopId(),block.getShopId()) || !Objects.equals(d.getType(),item.getRefType()) || !Integer.valueOf(1).equals(d.getStatus())) {
                        return null;   // 已下架/已删的菜品跳过；售罄仍下发（前端置灰）
                    }
                    return new ItemVO(String.valueOf(item.getId()), nvl(item.getRefType()),
                            String.valueOf(item.getRefId()), nvl(item.getSort()),
                            toDishSnapshot(d), null);
                })
                .filter(Objects::nonNull)
                .toList();
    }

    /* ==================== helpers ==================== */

    private Map<Long, Dish> loadDishes(List<HomeBlockItem> items) {
        Set<Long> dishIds = items.stream()
                .filter(i -> i.getRefType() != null && (i.getRefType() == 1 || i.getRefType() == 2))
                .map(HomeBlockItem::getRefId)
                .collect(Collectors.toSet());
        if (dishIds.isEmpty()) {
            return Map.of();
        }
        return dishMapper.selectBatchIds(dishIds).stream()
                .collect(Collectors.toMap(Dish::getId, d -> d));
    }

    private Map<Long, CouponRow> loadCoupons(List<HomeBlockItem> items) {
        Set<Long> couponIds = items.stream()
                .filter(i -> i.getRefType() != null && i.getRefType() == 3)
                .map(HomeBlockItem::getRefId)
                .collect(Collectors.toSet());
        if (couponIds.isEmpty()) {
            return Map.of();
        }
        return itemMapper.findCouponRows(couponIds).stream()
                .collect(Collectors.toMap(CouponRow::getId, c -> c));
    }

    private DishSnapshot toDishSnapshot(Dish d) {
        Long vipPrice = null;
        if (!Integer.valueOf(2).equals(d.getType()) && d.getVipPrice() != null) {
            long vip = d.getVipPrice();
            if (vip > 0 && vip < nvl(d.getPrice())) {
                vipPrice = vip;
            }
        }
        return new DishSnapshot(nvl(d.getType()), d.getName(), d.getImageUrl(),
                nvl(d.getPrice()), vipPrice,
                Integer.valueOf(1).equals(d.getSoldOut()), nvl(d.getMonthlySales()));
    }

    private CouponVO toCouponVO(CouponRow c) {
        // total_quantity=0 表示不限量 → 剩余可领无意义，返回 null；否则 总量-已发（不为负）
        Long remain = null;
        long total = c.getTotalQuantity() == null ? 0L : c.getTotalQuantity();
        if (total > 0) {
            long issued = c.getIssuedQuantity() == null ? 0L : c.getIssuedQuantity();
            remain = Math.max(0L, total - issued);
        }
        return new CouponVO(c.getName(), nvl(c.getType()), nvl(c.getFaceValue()),
                nvl(c.getThresholdAmount()), c.getMaxDiscount(), remain);
    }

    /** config_json 原样透出为对象；运营配错 JSON 不该把首页打挂 */
    private Object parseConfig(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            log.warn("home_block.config_json 解析失败，按空处理：{}", e.getMessage());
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
