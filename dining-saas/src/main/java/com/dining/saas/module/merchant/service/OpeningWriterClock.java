package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.store.service.ShopCalendarRules;
import java.time.Clock;
import java.time.LocalDateTime;

/** In-memory transaction clock fence. Natural expiry remains an admission concern. */
final class OpeningWriterClock {
    private static final long MAX = LocalDateTime.of(9999,12,31,23,59,59,999000000)
            .atZone(ShopCalendarRules.ZONE).toInstant().toEpochMilli();
    private final Clock clock;
    private long last = -1;
    private boolean failed;
    OpeningWriterClock(Clock clock) { this.clock = clock; now(); }
    long now() {
        if (failed) throw invalid();
        final long current;
        try { current = clock.millis(); }
        catch (RuntimeException error) { failed = true; throw invalid(); }
        if (current < 0 || current > MAX || current < last) { failed = true; throw invalid(); }
        last = current;
        return current;
    }
    private static BizException invalid() { return new BizException(3013,"写入时钟异常，请核对时间后保留原申请重试"); }
}
