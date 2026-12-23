package com.dining.saas.security;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 权限校验切面。
 *
 * <p>校验逻辑（方案 9.8 铁律）：
 * <ol>
 *   <li>未登录 → 2001；</li>
 *   <li>{@code is_super=1} 的 admin 直接放行（短路，避免新增权限点时漏勾把自己卡死）；</li>
 *   <li>否则必须命中权限点。</li>
 * </ol>
 */
@Slf4j
@Aspect
@Order(1)
@Component
@lombok.RequiredArgsConstructor
public class PermissionAspect {

    private final PlatformActionAccess platformAccess;

    @Around("@annotation(rp)")
    public Object around(ProceedingJoinPoint pjp, RequirePermission rp) throws Throwable {
        CurrentUser user = UserContext.get();
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (user.getTokenType() == TokenType.PLATFORM) {
            platformAccess.read(rp.value());
            return pjp.proceed();
        }
        if (!user.hasPermission(rp.value())) {
            log.warn("forbidden: userId={}, need={}", user.getUserId(), rp.value());
            throw new BizException(ResultCode.FORBIDDEN, "没有该操作权限：" + rp.value());
        }
        return pjp.proceed();
    }
}
