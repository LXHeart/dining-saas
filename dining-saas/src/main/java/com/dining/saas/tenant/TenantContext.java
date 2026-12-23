package com.dining.saas.tenant;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;

import java.util.function.Supplier;

/**
 * 租户上下文（ThreadLocal）。
 *
 * <p><b>这是整个多商家架构的命门。</b>三件事必须做对：
 * <ol>
 *   <li><b>merchant_id 只从可信 JWT 或服务端验证的入口推导，永不接受客户端 merchantId；AppID 仅标识平台应用</b>；</li>
 *   <li><b>MQ 消费与定时任务必须显式设置租户上下文</b> —— 这是多租户系统最经典的事故：
 *       定时任务遍历商户时"不带 tenant 一把梭"，会把 A 商户的数据写进 B 商户的上下文里；</li>
 *   <li>用完必须 clear()，否则线程池复用会串号。</li>
 * </ol>
 */
public final class TenantContext {

    private static final ThreadLocal<Long> TENANT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> SKIP = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private TenantContext() {
    }

    public static void setTenantId(Long merchantId) {
        TENANT.set(merchantId);
    }

    /**
     * 取租户 ID。为空时抛异常而不是返回 null —— "静默通过"就是串号的开始。
     */
    public static Long getTenantId() {
        Long id = TENANT.get();
        if (id == null) {
            throw new BizException(ResultCode.TENANT_MISSING);
        }
        return id;
    }

    /** 允许为空的读取，用于日志等非强制场景 */
    public static Long peekTenantId() {
        return TENANT.get();
    }

    public static void setSkip(boolean skip) {
        SKIP.set(skip);
    }

    public static boolean isSkip() {
        return Boolean.TRUE.equals(SKIP.get());
    }

    public static void clear() {
        TENANT.remove();
        SKIP.remove();
    }

    // ------------------------------------------------------------------
    // 以下是给 MQ / 定时任务用的显式传递工具
    // ------------------------------------------------------------------

    /**
     * 【MQ 消费端必用】绑定租户执行，结束后自动清理。
     *
     * <pre>{@code
     * rabbitListener 收到消息后：
     *   TenantContext.runWithTenant(msg.getMerchantId(), () -> orderService.handlePaid(msg));
     * }</pre>
     */
    public static void runWithTenant(Long merchantId, Runnable task) {
        Long prev = TENANT.get();
        try {
            setTenantId(merchantId);
            task.run();
        } finally {
            if (prev == null) {
                TENANT.remove();
            } else {
                TENANT.set(prev);
            }
        }
    }

    /**
     * 绑定租户执行并取返回值。回调处理要用这个 ——
     * 解密出商户号之后的所有数据库操作都必须带上租户。
     */
    public static <T> T supplyWithTenant(Long merchantId, Supplier<T> task) {
        Long prev = TENANT.get();
        try {
            setTenantId(merchantId);
            return task.get();
        } finally {
            if (prev == null) {
                TENANT.remove();
            } else {
                TENANT.set(prev);
            }
        }
    }

    /**
     * 【定时任务必用】逐商户执行。
     *
     * <p>绝不能"不带 tenant 一把梭"，必须一个商户一个商户地设置上下文。
     */
    public static void runPerTenant(Long merchantId, Runnable task) {
        runWithTenant(merchantId, task);
    }
}
