package com.dining.saas.module.store.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.module.marketing.mapper.CouponTemplateMapper;
import com.dining.saas.module.store.entity.HomeBlock;
import com.dining.saas.module.store.entity.HomeBlockItem;
import com.dining.saas.module.store.mapper.HomeBlockItemMapper;
import com.dining.saas.module.store.mapper.HomeBlockMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 首页区块 · 商户端配置（接口清单 H01–H07）—— <b>改推荐位不用发版</b>。
 *
 * <p>C 端下发（M07/M08，{@link HomeBlockService}）只出<b>当前时刻在线</b>的区块；
 * 管理端这里则要看到全部（含停用 / 未上线 / 已过期），并能编排：
 * 定时上下线（H02 的 {@code startAt}/{@code endAt}，NULL=不限）、
 * 全量设置内容（H05）、上下移排序（H06，手机端拖拽的降级方案）、启停（H07）。
 *
 * <p>区块类型（DDL {@code home_block.type}）：
 * 1 banner 2 套餐轮播 3 菜品推荐 4 领券 5 储值入口。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminHomeBlockService {

    /** 区块类型合法值（DDL home_block.type） */
    private static final Set<Integer> BLOCK_TYPES = Set.of(1, 2, 3, 4, 5);

    /** 内容引用类型（DDL home_block_item.ref_type）：1菜品 2套餐 3券模板 */
    private static final Set<Integer> REF_TYPES = Set.of(1, 2, 3);

    private final java.time.Clock clock;
    private final HomeBlockMapper blockMapper;
    private final HomeBlockItemMapper itemMapper;
    private final DishMapper dishMapper;
    private final CouponTemplateMapper couponTemplateMapper;
    private final IdGenerator idGenerator;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final com.dining.saas.module.dish.service.CatalogAccess access;

    /* ==================== H01 列表 ==================== */

    /** 管理端区块视图：含 C 端不关心的配置原文与当前在线状态 */
    public record BlockAdminVO(Long id, Long shopId, Integer type, String title, Integer sort,
                               Integer status, LocalDateTime startAt, LocalDateTime endAt,
                               String configJson, long itemCount, boolean online) {
    }

    /** 管理端要看到全部区块（含停用），并标注"此刻是否在线" */
    public List<BlockAdminVO> blocks(Long shopId) {
        LocalDateTime now = LocalDateTime.now(clock.withZone(java.time.ZoneId.of("Asia/Shanghai")));
        return blockMapper.selectList(scopes.requested(shopId).restrict(new LambdaQueryWrapper<HomeBlock>()
                        .apply("EXISTS (SELECT 1 FROM shop scope_shop WHERE scope_shop.id=home_block.shop_id AND scope_shop.merchant_id=home_block.merchant_id AND scope_shop.merchant_id={0})",TenantContext.getTenantId())
                        .orderByAsc(HomeBlock::getSort).orderByAsc(HomeBlock::getId),HomeBlock::getShopId))
                .stream()
                .map(b -> new BlockAdminVO(b.getId(), b.getShopId(), b.getType(), b.getTitle(),
                        b.getSort(), b.getStatus(), b.getStartAt(), b.getEndAt(),
                        b.getConfigJson(), itemCount(b.getId()),
                        Integer.valueOf(1).equals(b.getStatus())
                                && (b.getStartAt() == null || !b.getStartAt().isAfter(now))
                                && (b.getEndAt() == null || now.isBefore(b.getEndAt()))))
                .toList();
    }

    private long itemCount(Long blockId) {
        Long c = itemMapper.selectCount(new LambdaQueryWrapper<HomeBlockItem>()
                .eq(HomeBlockItem::getBlockId, blockId));
        return c == null ? 0 : c;
    }

    /* ==================== H02 新建 ==================== */

    /**
     * 新建区块（含定时上下线）。{@code startAt}/{@code endAt} 为 NULL 表示不限；
     * 两者都给时必须 {@code startAt <= endAt}。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Long create(HomeBlock block) {
        access.shop(scopes.requireWrite("home:config"),block.getShopId(),true);
        validateType(block.getType());
        validateTimeWindow(block.getStartAt(), block.getEndAt());

        block.setId(idGenerator.nextId());
        block.setMerchantId(TenantContext.getTenantId());
        block.setStatus(block.getStatus() == null ? 1 : block.getStatus());
        block.setSort(block.getSort() == null ? 0 : block.getSort());
        blockMapper.insert(block);
        log.info("home block created: shop={}, type={}, operator={}",
                block.getShopId(), block.getType(), UserContext.getUserId());
        return block.getId();
    }

    /* ==================== H03 编辑 ==================== */

    /** 编辑区块。shopId 不允许改（区块是门店资产），改门店等于偷别家的版位 */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void update(Long id, HomeBlock input) {
        HomeBlock exist = lockBlock(id);
        if(input.getShopId()!=null && !Objects.equals(input.getShopId(),exist.getShopId()))
            throw com.dining.saas.module.dish.service.CatalogAccess.denied();
        validateType(input.getType() == null ? exist.getType() : input.getType());
        // Partial updates retain omitted columns; validate the state that will persist.
        validateTimeWindow(input.getStartAt()==null?exist.getStartAt():input.getStartAt(),
                input.getEndAt()==null?exist.getEndAt():input.getEndAt());

        HomeBlock update = new HomeBlock();
        update.setId(id);
        update.setType(input.getType());
        update.setTitle(input.getTitle());
        update.setSort(input.getSort());
        update.setStatus(input.getStatus());
        update.setStartAt(input.getStartAt());
        update.setEndAt(input.getEndAt());
        update.setConfigJson(input.getConfigJson());
        blockMapper.updateById(update);
    }

    /* ==================== H04 删除 ==================== */

    /** 删除区块：连同内容项一起删（区块没了，内容项留着就是孤儿数据） */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void delete(Long id) {
        lockBlock(id);
        itemMapper.delete(new LambdaQueryWrapper<HomeBlockItem>()
                .eq(HomeBlockItem::getBlockId, id));
        blockMapper.deleteById(id);
        log.info("home block deleted: block={}, operator={}",
                id, UserContext.getUserId());
    }

    /* ==================== H05 设置内容 ==================== */

    /** 内容项输入：refType 1菜品 2套餐 3券模板 */
    public record ItemInput(Integer refType, Long refId, Integer sort) {
    }

    /**
     * 全量设置区块内容：先清空旧项再按提交顺序写入。
     *
     * <p>运营在配置页看到的就是"这个区块里有什么"的完整列表，
     * 保存时整表提交 —— 增量同步要前端自己算 diff，必错，不做。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void setItems(Long blockId, List<ItemInput> items) {
        HomeBlock block=lockBlock(blockId);
        if (items != null) {
            validateRefs(items,block.getShopId());
        }
        itemMapper.delete(new LambdaQueryWrapper<HomeBlockItem>()
                .eq(HomeBlockItem::getBlockId, blockId));
        if (items == null || items.isEmpty()) {
            return;   // 清空也是合法操作（比如把领券区临时腾空）
        }
        int sort = 0;
        for (ItemInput in : items) {
            HomeBlockItem item = new HomeBlockItem();
            item.setId(idGenerator.nextId());
            item.setMerchantId(TenantContext.getTenantId());
            item.setBlockId(blockId);
            item.setRefType(in.refType());
            item.setRefId(in.refId());
            item.setSort(in.sort() == null ? sort : in.sort());
            item.setStatus(1);
            itemMapper.insert(item);
            sort++;
        }
    }

    /** 引用必须真实存在且属于本租户（selectBatchIds 已被租户拦截器过滤） */
    private void validateRefs(List<ItemInput> items,Long shopId) {
        if(items.stream().anyMatch(i->i==null || i.refId()==null)) throw new BizException(ResultCode.PARAM_ERROR,"内容引用不能为空");
        Set<Integer> badTypes = items.stream()
                .map(ItemInput::refType)
                .filter(t -> t == null || !REF_TYPES.contains(t))
                .collect(Collectors.toSet());
        if (!badTypes.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "内容类型不合法：" + badTypes);
        }

        Set<Long> dishIds = items.stream()
                .filter(i -> i.refType() == 1 || i.refType() == 2)
                .map(ItemInput::refId)
                .collect(Collectors.toSet());
        if (!dishIds.isEmpty()) {
            List<Dish> dishes=dishMapper.selectBatchIds(dishIds);
            if(dishes.size()!=dishIds.size() || dishes.stream().anyMatch(d->!Objects.equals(d.getShopId(),shopId)))
                throw com.dining.saas.module.dish.service.CatalogAccess.denied();
            var byId=dishes.stream().collect(Collectors.toMap(Dish::getId,d->d));
            for(ItemInput item:items) if(item.refType()==1 || item.refType()==2)
                if(!Objects.equals(item.refType(),byId.get(item.refId()).getType()))
                    throw new BizException(ResultCode.PARAM_ERROR,"内容引用类型与菜品不一致");
            Set<Long> found = dishes.stream().map(Dish::getId).collect(Collectors.toSet());
            dishIds.removeAll(found);
            if (!dishIds.isEmpty()) {
                throw new BizException(ResultCode.BIZ_ERROR, "以下菜品/套餐不存在：" + dishIds);
            }
        }

        Set<Long> couponIds = items.stream()
                .filter(i -> i.refType() == 3)
                .map(ItemInput::refId)
                .collect(Collectors.toSet());
        if (!couponIds.isEmpty()) {
            Set<Long> found = couponTemplateMapper.selectBatchIds(couponIds).stream()
                    .map(CouponTemplate::getId).collect(Collectors.toSet());
            couponIds.removeAll(found);
            if (!couponIds.isEmpty()) {
                throw new BizException(ResultCode.BIZ_ERROR, "以下券模板不存在：" + couponIds);
            }
        }
    }

    /* ==================== H06 排序（↑↓） ==================== */

    /**
     * 上移 / 下移一位 —— <b>手机端拖拽的降级方案</b>（清单 H06 原文）。
     *
     * <p>与"相邻区块交换 sort 值"而不是"sort±1"：sort 允许重复也允许跳号，
     * 按位置互换才符合店员在屏幕上看到的顺序。已在顶端 / 底端时拒绝（无事发生）。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<BlockAdminVO> move(Long id, String direction) {
        HomeBlock block = lockBlock(id);
        boolean up = "up".equals(direction);
        boolean down = "down".equals(direction);
        if (!up && !down) {
            throw new BizException(ResultCode.PARAM_ERROR, "direction 只能是 up 或 down");
        }

        List<HomeBlock> list = blockMapper.selectList(new LambdaQueryWrapper<HomeBlock>()
                .eq(HomeBlock::getShopId, block.getShopId())
                .orderByAsc(HomeBlock::getSort)
                .orderByAsc(HomeBlock::getId));   // sort 相同时按 id 稳定排序

        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getId().equals(id)) {
                idx = i;
                break;
            }
        }
        int swapWith = up ? idx - 1 : idx + 1;
        if (swapWith < 0 || swapWith >= list.size()) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    up ? "已经在最顶部了" : "已经在最底部了");
        }

        // Defaults and manual edits may produce equal sort values. Normalize the
        // actual desired order under the shop mutex so a successful move is visible.
        java.util.Collections.swap(list,idx,swapWith);
        for(int i=0;i<list.size();i++) updateSort(list.get(i).getId(),i);
        return blocks(block.getShopId());
    }

    private void updateSort(Long blockId, Integer sort) {
        HomeBlock up = new HomeBlock();
        up.setId(blockId);
        up.setSort(sort);
        blockMapper.updateById(up);
    }

    /* ==================== H07 启停 ==================== */

    /** 启停：停用的区块 C 端立即不可见（M07 按 status=1 过滤），不用等定时窗口 */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void setStatus(Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException(ResultCode.PARAM_ERROR, "status 只能是 0 或 1");
        }
        lockBlock(id);
        HomeBlock update = new HomeBlock();
        update.setId(id);
        update.setStatus(status);
        blockMapper.updateById(update);
    }

    /* ==================== helpers ==================== */

    private HomeBlock lockBlock(Long id) {
        var scope=scopes.requireWrite("home:config");
        HomeBlock before=blockMapper.selectById(id);
        if(before==null) throw com.dining.saas.module.dish.service.CatalogAccess.denied();
        // Stable shop parent serializes full replacement and moves, including empty sets.
        access.shop(scope,before.getShopId(),true);
        HomeBlock block=blockMapper.selectOne(new LambdaQueryWrapper<HomeBlock>().eq(HomeBlock::getId,id).last("FOR UPDATE"));
        if(block==null || !Objects.equals(before.getShopId(),block.getShopId()))
            throw com.dining.saas.module.dish.service.CatalogAccess.denied();
        return block;
    }

    private void validateType(Integer type) {
        if (type == null || !BLOCK_TYPES.contains(type)) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "区块类型不合法，只能是 1banner/2套餐轮播/3菜品推荐/4领券/5储值入口");
        }
    }

    private void validateTimeWindow(LocalDateTime startAt, LocalDateTime endAt) {
        if (startAt != null && endAt != null && startAt.isAfter(endAt)) {
            throw new BizException(ResultCode.PARAM_ERROR, "定时上线时间不能晚于下线时间");
        }
    }
}
