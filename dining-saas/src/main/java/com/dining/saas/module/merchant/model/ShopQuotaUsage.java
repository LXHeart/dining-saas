package com.dining.saas.module.merchant.model;

import java.util.List;
import java.util.Map;

/** Complete tenant inventory; unavailable never exposes a partial count as the tenant total. */
public record ShopQuotaUsage(Long used, String countingStatus, List<String> reasonCodes,
        Map<Long,String> lifecycles) {
    public ShopQuotaUsage {reasonCodes=List.copyOf(reasonCodes);lifecycles=Map.copyOf(lifecycles);}
}
