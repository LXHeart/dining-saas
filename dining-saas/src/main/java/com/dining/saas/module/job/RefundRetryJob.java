package com.dining.saas.module.job;

import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 定时任务：卡壳退款补跑（R04 / R02，储值退款 v4.0.4 同入扫描）。
 *
 * <p>三类单据会停在 status=0（处理中）：
 * <ol>
 *   <li>外部微信退款已受理，但本地动账（completeRefund 事务 B）前进程崩溃 ——
 *       微信侧钱已经退了，本地必须补完成，否则会员资产与渠道资金背离；</li>
 *   <li>已取消订单的迟到支付补偿单（R02）—— 预占后等待本任务执行外部退款；</li>
 *   <li>储值余额退款（三段式）：本地已扣本金，外部按段受理结果不确定
 *       （超时 = 可能已受理）—— 以同 out_refund_no 幂等重发对账后补完成。</li>
 * </ol>
 *
 * <p>补跑全部走既有幂等闸门：外部受理用稳定单号（微信按单号幂等），
 * 完成走条件更新 —— 重试一百次效果相同。
 * 逐商户执行、单户失败不拖垮全局（与 {@link OrderTimeoutJob} 同款纪律）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundRetryJob {

    /** 处理中超过这么多分钟仍未完成的单子才补跑 —— 给同步路径留足时间 */
    private static final int STUCK_MINUTES = 2;

    private final PlatformMerchantService platformMerchantService;
    private final RefundService refundService;
    private final StoredValueService storedValueService;
    private final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();

    /** 每分钟扫一次 */
    @Scheduled(cron = "30 * * * * ?")
    public void run() {
        if (!running.compareAndSet(false, true)) return;
        try { runPass(); }
        finally { running.set(false); }
    }

    private void runPass() {
        // CR25-010：按「有处理中退款 / 补偿单」枚举租户而不是只看 status=1 —— 商户停用后
        // 微信侧已受理的退款仍要本地补完成、迟到支付补偿仍要原路退回，资金义务不随停用消失
        List<Long> merchantIds = platformMerchantService.merchantIdsWithPendingSettlement();
        refundService.retainRetryTenants(merchantIds);
        storedValueService.retainRetryTenants(merchantIds);
        LocalDateTime before = LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).minusMinutes(STUCK_MINUTES);
        int total = 0;
        for (Long merchantId : merchantIds) {
            try {
                total += TenantContext.supplyWithTenant(merchantId,
                        () -> {
                            try { refundService.retryStuck(before); }
                            catch (Exception e) { log.error("order refund scan failed for merchantId={}", merchantId, e); }
                            try { storedValueService.retryStuckStored(before); }
                            catch (Exception e) { log.error("stored refund scan failed for merchantId={}", merchantId, e); }
                            return 0;
                        });
            } catch (Exception e) {
                log.error("★ refund retry job failed for merchantId={}", merchantId, e);
            }
        }
        if (total > 0) {
            log.info("refund retry job done: merchants={}, handled={}", merchantIds.size(), total);
        }
    }
}
