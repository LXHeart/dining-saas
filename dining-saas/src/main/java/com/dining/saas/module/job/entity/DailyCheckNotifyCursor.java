package com.dining.saas.module.job.entity;

import lombok.Data;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** One durable coverage and unresolved-source scan cursor per tenant; never a financial balance. */
@Data
public class DailyCheckNotifyCursor {
    private Long merchantId;
    private LocalDate firstDate;
    private LocalDate nextDate;
    private Long version;
    private LocalDateTime lastAttemptAt;
    private LocalDateTime lastSuccessAt;
    private String lastError;
    private LocalDateTime unresolvedAfterTime;
    private Long unresolvedAfterId;
    private LocalDateTime unresolvedPassTo;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
