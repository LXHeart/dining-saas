package com.dining.saas.common;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** The stock business day is independent of the host and injected clock zones. */
public final class BusinessDate {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private BusinessDate() {}

    public static LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(SHANGHAI));
    }
}
