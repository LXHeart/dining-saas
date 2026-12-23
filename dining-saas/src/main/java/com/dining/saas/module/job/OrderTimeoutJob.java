package com.dining.saas.module.job;

import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.OrderSkuOccupationMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.SkuStockOccupationService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.List;

/** Finite keyset scans. Each order/recovery crosses its own transaction proxy and cannot starve later rows. */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTimeoutJob {
    private static final int PAGE_SIZE = 100;
    private final PlatformMerchantService platformMerchantService;
    private final OrderMapper orderMapper;
    private final OrderService orderService;
    private final OrderSkuOccupationMapper occupations;
    private final SkuStockOccupationService stockRecovery;

    @Scheduled(cron = "0 * * * * ?")
    public void run() {
        List<Long> merchants = platformMerchantService.merchantIdsWithPendingSettlement();
        for (Long merchantId : merchants) {
            TenantContext.runWithTenant(merchantId, () -> {
                try { cancelExpired(); }
                catch (Exception e) { log.error("order timeout scan failed: merchantId={}", merchantId, e); }
                try { reconcilePending(); }
                catch (Exception e) { log.error("stock recovery scan failed: merchantId={}", merchantId, e); }
            });
        }
    }

    private void cancelExpired() {
        Long highWater = orderMapper.pendingHighWater();
        if (highWater == null) return;
        long afterId = 0;
        int cancelled = 0, notPending = 0, notExpired = 0, failed = 0;
        while (afterId < highWater) {
            List<Order> page = orderMapper.pendingPage(afterId, highWater, PAGE_SIZE);
            if (page.isEmpty()) break;
            for (Order order : page) {
                afterId = order.getId();
                try {
                    switch (orderService.cancelIfExpired(order.getOrderNo())) {
                        case CANCELLED -> cancelled++;
                        case NOT_PENDING -> notPending++;
                        case NOT_EXPIRED -> notExpired++;
                    }
                } catch (Exception e) {
                    failed++;
                    log.error("order timeout failed: merchantId={}, orderNo={}", TenantContext.getTenantId(), order.getOrderNo(), e);
                }
            }
        }
        log.info("order timeout scanned: merchantId={}, cancelled={}, notPending={}, notExpired={}, failed={}",
                TenantContext.getTenantId(), cancelled, notPending, notExpired, failed);
    }

    private void reconcilePending() {
        Long highWater = occupations.pendingHighWater();
        if (highWater == null) return;
        long afterId = 0;
        while (afterId < highWater) {
            List<Long> page = occupations.pendingOrderPage(afterId, highWater, PAGE_SIZE);
            if (page.isEmpty()) break;
            for (Long orderId : page) {
                afterId = orderId;
                try { stockRecovery.reconcileOccupation(orderId); }
                catch (Exception e) { log.error("stock recovery pending: merchantId={}, orderId={}", TenantContext.getTenantId(), orderId, e); }
            }
        }
    }
}
