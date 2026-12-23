package com.dining.saas.module.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.WxpayPlatformCert;
import com.dining.saas.module.pay.mapper.MerchantPayConfigMapper;
import com.dining.saas.module.pay.mapper.WxpayPlatformCertMapper;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 定时任务三：证书到期告警。
 *
 * <p><b>这是"某天突然全部下单失败"的唯一提前预警。</b>
 * 商户 API 证书有效期 5 年，到期那天所有商户同时收不进钱，
 * 而这件事在发生之前不会有任何征兆 —— 只有这个任务会告诉你。
 *
 * <p>两类证书都要看：
 * <ul>
 *   <li><b>商户 API 证书</b>（{@code merchant_pay_config.cert_expire_at}）：过期就不能下单；</li>
 *   <li><b>微信支付平台证书</b>（{@code wxpay_platform_cert.expire_at}）：过期就不能验签，
 *       回调会全部失败 —— 表现为"顾客付了钱，订单一直是待支付"。</li>
 * </ul>
 * 只盯第一类是不够的，第二类失效时支付链路看起来是好的。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CertExpireJob {

    /** 提前 30 天开始告警，给商户留出重新上传证书的时间 */
    private static final int WARN_DAYS = 30;

    private final PlatformMerchantService platformMerchantService;
    private final MerchantPayConfigMapper payConfigMapper;
    private final WxpayPlatformCertMapper platformCertMapper;

    /** 每天上午 9 点 */
    @Scheduled(cron = "0 0 9 * * ?")
    public void run() {
        LocalDateTime deadline = LocalDateTime.now().plusDays(WARN_DAYS);
        int warned = 0;
        for (Long merchantId : platformMerchantService.activeMerchantIds()) {
            try {
                warned += TenantContext.supplyWithTenant(merchantId, () -> checkOne(deadline));
            } catch (Exception e) {
                log.error("★ cert expire check failed for merchantId={}", merchantId, e);
            }
        }
        if (warned > 0) {
            log.error("★ {} merchant cert(s) expiring within {} days", warned, WARN_DAYS);
        }
    }

    private int checkOne(LocalDateTime deadline) {
        Long merchantId = TenantContext.getTenantId();
        int n = 0;

        MerchantPayConfig cfg = payConfigMapper.findByMerchant(merchantId);
        if (cfg != null && cfg.getCertExpireAt() != null && cfg.getCertExpireAt().isBefore(deadline)) {
            log.error("★ merchant api cert expiring: merchantId={}, mchId={}, expireAt={}",
                    merchantId, cfg.getMchId(), cfg.getCertExpireAt());
            n++;
        }

        List<WxpayPlatformCert> certs = platformCertMapper.selectList(
                new LambdaQueryWrapper<WxpayPlatformCert>().eq(WxpayPlatformCert::getStatus, 1));
        for (WxpayPlatformCert c : certs) {
            if (c.getExpireAt() != null && c.getExpireAt().isBefore(deadline)) {
                log.error("★ wxpay platform cert expiring: merchantId={}, serial={}, expireAt={}",
                        merchantId, c.getSerialNo(), c.getExpireAt());
                n++;
            }
        }
        return n;
    }
}
