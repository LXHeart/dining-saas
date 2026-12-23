package com.dining.saas.module.dish.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.Sku;
import com.dining.saas.module.dish.entity.SkuStock;
import com.dining.saas.module.dish.mapper.SkuMapper;
import com.dining.saas.module.dish.mapper.SkuStockMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

/**
 * SKU 日限量（接口清单 D15）。
 *
 * <p>全店估清（{@code dish.sold_out}）是"今天全不要了"；
 * 日限量是"小龙虾每天 50 份"—— 精确、按天、卖完自动置灰。
 *
 * <p><b>乐观锁</b>：改限量必须带读详情时拿到的 {@code version}。
 * 两个店员同时改，后提交的一方会被告知"数据已过期"，
 * 而不是默默把先提交的改动盖掉（盖掉的直接后果是限量数字与实际售卖对不上）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkuStockService {

    private final SkuMapper skuMapper;
    private final SkuStockMapper stockMapper;
    private final IdGenerator idGenerator;
    private final CatalogAccess access;
    private final com.dining.saas.security.ShopScopeResolver scopes;

    /** 设置结果：给前端回填下一轮提交要用的 version */
    public record StockView(Long skuId, LocalDate stockDate, Integer totalQty,
                            Integer soldQty, Integer version) {
    }

    /**
     * 设置 / 修改某 SKU 某天的限量。
     *
     * @param version 读详情时拿到的版本号；记录不存在时传 null（首次设置）
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor=Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public StockView setTotal(Long skuId, LocalDate stockDate, Integer totalQty, Integer version) {
        var scope=scopes.requireWrite("dish:price:edit");
        // sku 必须存在且属于本租户（selectById 已被租户拦截器过滤，查不到即拒绝）
        Sku sku = skuMapper.selectById(skuId);
        if (sku == null) {
            throw CatalogAccess.denied();
        }
        access.writeDish(scope,sku.getDishId());
        Sku current=skuMapper.selectOne(new LambdaQueryWrapper<Sku>().eq(Sku::getId,skuId).last("FOR UPDATE"));
        if(current==null || !java.util.Objects.equals(current.getDishId(),sku.getDishId())) throw CatalogAccess.denied();
        if (totalQty == null || totalQty < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "限量不合法");
        }

        SkuStock exist = stockMapper.selectOne(new LambdaQueryWrapper<SkuStock>()
                .eq(SkuStock::getSkuId, skuId)
                .eq(SkuStock::getStockDate, stockDate));

        if (exist == null) {
            if (version != null) {
                throw new BizException(ResultCode.BIZ_ERROR,
                        "该 SKU 当天还没有限量记录，请刷新后重试");
            }
            // 首次设置前已持同一 SKU 行锁；第二位设置者新读到记录后必须按已有 version 校验。
            stockMapper.insertTotal(idGenerator.nextId(), TenantContext.getTenantId(),
                    skuId, stockDate, totalQty);
            log.info("sku stock created: sku={}, date={}, total={}, operator={}",
                    skuId, stockDate, totalQty, UserContext.getUserId());
        } else {
            // 修改：乐观锁 —— version 不匹配 = 别人改过 / 已有售卖推进，拒绝本次提交
            if (version == null || !version.equals(exist.getVersion())) {
                throw new BizException(ResultCode.BIZ_ERROR,
                        "限量数据已过期（当前 version=" + exist.getVersion() + "），请刷新后重试");
            }
            if (stockMapper.updateTotalWithVersion(skuId, stockDate, totalQty, version) == 0) {
                throw new BizException(ResultCode.BIZ_ERROR, "限量数据已被他人修改，请刷新后重试");
            }
            log.info("sku stock changed: sku={}, date={}, total={} -> {}, operator={}",
                    skuId, stockDate, exist.getTotalQty(), totalQty,
                    UserContext.getUserId());
        }
        return view(skuId, stockDate);
    }

    /** 读当前限量（D06 详情与前端刷新用） */
    public StockView view(Long skuId, LocalDate stockDate) {
        Sku sku=skuMapper.selectById(skuId);
        if(sku==null) throw CatalogAccess.denied();
        access.dish(sku.getDishId());
        SkuStock s = stockMapper.selectOne(new LambdaQueryWrapper<SkuStock>()
                .eq(SkuStock::getSkuId, skuId)
                .eq(SkuStock::getStockDate, stockDate));
        if (s == null) {
            return new StockView(skuId, stockDate, null, 0, null);
        }
        return new StockView(skuId, s.getStockDate(), s.getTotalQty(),
                s.getSoldQty() == null ? 0 : s.getSoldQty(), s.getVersion());
    }
}
