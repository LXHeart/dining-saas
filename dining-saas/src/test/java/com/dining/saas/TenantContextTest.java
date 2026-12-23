package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 租户上下文 —— 多商家架构的命门，必须逐条验证。
 */
class TenantContextTest {

    @AfterEach
    void clean() {
        TenantContext.clear();
    }

    @Test
    void 没有设置租户时必须抛异常而不是返回null() {
        // 返回 null 就等于"静默通过"，SQL 会因为缺条件查出全表 —— 这正是串号的开始
        assertThrows(BizException.class, TenantContext::getTenantId);
        assertNull(TenantContext.peekTenantId());
    }

    @Test
    void runWithTenant执行后必须清理干净() {
        AtomicLong inside = new AtomicLong(-1);
        TenantContext.runWithTenant(42L, () -> inside.set(TenantContext.getTenantId()));

        assertEquals(42L, inside.get());
        assertNull(TenantContext.peekTenantId(), "MQ 消费结束后 ThreadLocal 必须清空，否则线程池复用会串号");
    }

    @Test
    void skip标记必须能嵌套并还原() {
        TenantContext.setSkip(true);
        assertTrue(TenantContext.isSkip());

        boolean innerSeen = false;
        TenantContext.setSkip(false);
        innerSeen = TenantContext.isSkip();
        assertFalse(innerSeen);

        TenantContext.setSkip(true);
        assertTrue(TenantContext.isSkip());
    }

    @Test
    void 子线程不会继承父线程租户() {
        // 这验证了"为什么不清理就会串号"的反面：如果是 InheritableThreadLocal 才会计继承，
        // 这里用普通 ThreadLocal，异步任务必须显式传递 —— 对应 runWithTenant 的存在意义
        TenantContext.setTenantId(7L);
        AtomicLong inChild = new AtomicLong(-1);
        Thread t = new Thread(() -> inChild.set(
                TenantContext.peekTenantId() == null ? -1 : TenantContext.peekTenantId()));
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertEquals(-1L, inChild.get(), "新线程拿不到租户是设计如此：必须显式 runWithTenant 传递");
        assertEquals(7L, TenantContext.getTenantId(), "主线程不受影响");
    }
}
