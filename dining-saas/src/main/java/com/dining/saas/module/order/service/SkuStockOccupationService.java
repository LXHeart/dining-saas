package com.dining.saas.module.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.common.BusinessDate;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.order.entity.OrderSkuOccupation;
import com.dining.saas.module.order.mapper.OrderSkuOccupationMapper;
import com.dining.saas.module.dish.entity.SkuStock;
import com.dining.saas.module.dish.mapper.SkuStockMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Original occupation is the durable source: transaction writers record targets, independent recovery changes stock and actual together. */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkuStockOccupationService {

    private final SkuStockMapper skuStockMapper;
    private final OrderSkuOccupationMapper occupationMapper;
    private final IdGenerator idGenerator;
    private final com.dining.saas.module.order.mapper.OrderMapper orderMapper;
    private final Clock businessClock;

    /**
     * 建单占用一行：当天配了日限量则原子 sell + 落占用快照；未配限量直接跳过。
     * <p>快照表 uk_merchant_order_sku(order_id, sku_id) 每单每 SKU 只容一行 ——
     * 同单同 SKU 多行（如同一 SKU 配不同规格修饰）必须由调用方先按 skuId 聚合数量，
     * 每单每 SKU 只调本方法一次。
     *
     * @param qty 本 SKU 聚合后的份数（同 SKU 多行已由调用方合并）
     * @throws BizException DISH_SOLD_OUT 当日限量不足 —— 随订单事务整单回滚
     */
    public void occupy(Long merchantId, Long orderId, Long skuId, LocalDate stockDate,
                       int qty, String dishName) {
        SkuStock stock = skuStockMapper.selectOne(new LambdaQueryWrapper<SkuStock>()
                .eq(SkuStock::getSkuId, skuId)
                .eq(SkuStock::getStockDate, stockDate));
        if (stock == null) {
            return;                               // 当天没配限量 = 不限量
        }
        if (skuStockMapper.sell(skuId, stockDate, qty) == 0) {
            throw new BizException(ResultCode.DISH_SOLD_OUT,
                    dishName + " 今日限量已售完");
        }
        OrderSkuOccupation occ = new OrderSkuOccupation();
        occ.setId(idGenerator.nextId());
        occ.setMerchantId(merchantId);
        occ.setOrderId(orderId);
        occ.setSkuId(skuId);
        occ.setStockDate(stockDate);
        occ.setQty(qty);
        occ.setRefundedQty(0);
        occ.setReleaseTargetQty(0);
        occupationMapper.insert(occ);
    }

    /**
     * 待支付改单：调用方持有订单行锁，限量和占用快照与明细在同一事务提交。
     * 原 SKU 延续快照日期；新 SKU 使用上海营业日期。按 SKU 排序更新避免换菜反向锁序。
     */
    public void replacePending(Long merchantId, Long orderId, Map<Long, Integer> quantities) {
        Map<Long, OrderSkuOccupation> existing = new TreeMap<>();
        for (OrderSkuOccupation occ : occupationMapper.selectList(
                new LambdaQueryWrapper<OrderSkuOccupation>()
                        .eq(OrderSkuOccupation::getOrderId, orderId)
                        .orderByAsc(OrderSkuOccupation::getSkuId).last("FOR UPDATE"))) {
            if (nz(occ.getRefundedQty()) != 0 || nz(occ.getReleaseTargetQty()) != 0) {
                throw new BizException(ResultCode.ORDER_STATUS_INVALID, "订单已有库存退款记录，不能改单");
            }
            existing.put(occ.getSkuId(), occ);
        }
        TreeSet<Long> skuIds = new TreeSet<>(existing.keySet());
        skuIds.addAll(quantities.keySet());
        LocalDate today = BusinessDate.today(businessClock);
        for (Long skuId : skuIds) {
            OrderSkuOccupation occ = existing.get(skuId);
            int desired = quantities.getOrDefault(skuId, 0);
            if (desired < 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "菜品数量无效");
            }
            if (occ == null) {
                if (desired > 0) {
                    occupy(merchantId, orderId, skuId, today, desired, "所选规格");
                }
                continue;
            }
            int delta = desired - nz(occ.getQty());
            if (delta > 0 && skuStockMapper.sell(skuId, occ.getStockDate(), delta) == 0) {
                throw new BizException(ResultCode.DISH_SOLD_OUT, "所选规格限量不足，请减少数量");
            }
            if (delta < 0 && skuStockMapper.restock(skuId, occ.getStockDate(), -delta) == 0) {
                log.error("sku stock mismatch on edit: orderId={}, skuId={}, date={}, delta={}",
                        orderId, skuId, occ.getStockDate(), delta);
                throw new BizException(ResultCode.BIZ_ERROR, "库存占用记录不一致，改单未生效，请联系店员核对");
            }
            if (desired == 0) {
                occupationMapper.deleteById(occ.getId());
            } else if (delta != 0) {
                OrderSkuOccupation update = new OrderSkuOccupation();
                update.setId(occ.getId());
                update.setQty(desired);
                occupationMapper.updateById(update);
            }
        }
    }

    /** Caller already owns the order transaction. Target persistence must succeed or cancellation rolls back. */
    public void releaseOnCancel(Long orderId) {
        for (OrderSkuOccupation occ : lockedOccupations(orderId)) {
            validate(occ);
            setTarget(occ, nz(occ.getQty()));
        }
    }

    public record ReleaseResult(long requestedQty, long restoredQty, long pendingQty) {}

    /** Called only after the original successful refund gate, with the immutable refund item quantity. */
    public ReleaseResult releaseOnRefund(Long orderId, Long skuId, int refundedQty) {
        if (skuId == null || refundedQty <= 0) return new ReleaseResult(0, 0, 0);
        OrderSkuOccupation occ = occupationMapper.selectOne(new LambdaQueryWrapper<OrderSkuOccupation>()
                .eq(OrderSkuOccupation::getOrderId, orderId).eq(OrderSkuOccupation::getSkuId, skuId).last("FOR UPDATE"));
        if (occ == null) return new ReleaseResult(0, 0, 0);
        validate(occ);
        int target = (int) Math.min((long) nz(occ.getQty()), (long) nz(occ.getReleaseTargetQty()) + refundedQty);
        setTarget(occ, target);
        return new ReleaseResult(target, nz(occ.getRefundedQty()), target - nz(occ.getRefundedQty()));
    }

    /** Job calls through this Spring proxy: stock and actual commit together, independently of successful money facts. */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class,
            isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED,
            propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public ReleaseResult reconcileOccupation(Long orderId) {
        var order = orderMapper.lockById(orderId);
        if (order == null) throw new BizException(ResultCode.BIZ_ERROR, "库存占用原订单不存在");
        long targetTotal = 0, actualTotal = 0;
        for (OrderSkuOccupation occ : lockedOccupations(orderId)) {
            validate(occ);
            int target = nz(occ.getReleaseTargetQty()), actual = nz(occ.getRefundedQty());
            int delta = target - actual;
            if (delta != 0) {
                int updated = delta > 0 ? skuStockMapper.restock(occ.getSkuId(), occ.getStockDate(), delta)
                        : skuStockMapper.sell(occ.getSkuId(), occ.getStockDate(), -delta);
                if (updated != 1) {
                    log.error("stock reconciliation pending: merchantId={}, orderId={}, skuId={}, date={}, target={}, actual={}",
                            order.getMerchantId(), orderId, occ.getSkuId(), occ.getStockDate(), target, actual);
                    throw new BizException(ResultCode.BIZ_ERROR, "原库存未能同步，占用差额保留待重试");
                }
                if (occupationMapper.setRestored(occ.getId(), actual, target) != 1)
                    throw new BizException(ResultCode.BIZ_ERROR, "库存回补账本未能同步");
                actual = target;
            }
            targetTotal = Math.addExact(targetTotal, target); actualTotal = Math.addExact(actualTotal, actual);
        }
        return new ReleaseResult(targetTotal, actualTotal, targetTotal - actualTotal);
    }

    private List<OrderSkuOccupation> lockedOccupations(Long orderId) {
        return occupationMapper.selectList(new LambdaQueryWrapper<OrderSkuOccupation>()
                .eq(OrderSkuOccupation::getOrderId, orderId).orderByAsc(OrderSkuOccupation::getSkuId).last("FOR UPDATE"));
    }
    private void setTarget(OrderSkuOccupation occ, int target) {
        if (target == nz(occ.getReleaseTargetQty())) return;
        if (occupationMapper.setReleaseTarget(occ.getId(), nz(occ.getReleaseTargetQty()), target) != 1)
            throw new BizException(ResultCode.BIZ_ERROR, "库存释放目标未能保存");
        occ.setReleaseTargetQty(target);
    }
    private static void validate(OrderSkuOccupation occ) {
        int qty=nz(occ.getQty()), actual=nz(occ.getRefundedQty()), target=nz(occ.getReleaseTargetQty());
        if (qty < 0 || actual < 0 || actual > qty || target < 0 || target > qty)
            throw new BizException(ResultCode.BIZ_ERROR, "库存占用记录不一致，需核对");
    }
    private static int nz(Integer v) { return v == null ? 0 : v; }
}
