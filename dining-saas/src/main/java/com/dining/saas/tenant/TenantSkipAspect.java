package com.dining.saas.tenant;

import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 处理 {@link SkipTenant}：方法执行期间关闭租户注入，结束后恢复原值。
 *
 * <p>用 {@code prev} 而不是直接置 false，是为了支持嵌套调用（平台 Service 里调另一个平台 Service）。
 */
@Slf4j
@Aspect
@Order(0)
@Component
public class TenantSkipAspect {

    @Around("@annotation(skipTenant)")
    public Object around(ProceedingJoinPoint pjp, SkipTenant skipTenant) throws Throwable {
        boolean prev = TenantContext.isSkip();
        TenantContext.setSkip(true);
        if (log.isDebugEnabled()) {
            log.debug("skip tenant: {} ({})", pjp.getSignature().toShortString(), skipTenant.value());
        }
        try {
            return pjp.proceed();
        } finally {
            TenantContext.setSkip(prev);
        }
    }
}
