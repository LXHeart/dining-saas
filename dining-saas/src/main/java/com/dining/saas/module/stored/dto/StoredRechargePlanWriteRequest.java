package com.dining.saas.module.stored.dto;

import com.dining.saas.module.stored.entity.StoredRechargePlan;
import com.dining.saas.security.MerchantConfigurationRequest;
import lombok.Getter;
import lombok.Setter;

/** Merchant-editable fields only; identity, counters and audit timestamps are server-owned. */
@Getter
@Setter
public class StoredRechargePlanWriteRequest extends MerchantConfigurationRequest {
    private String name;
    private Long rechargeAmount;
    private Long giftAmount;
    private Integer sort;
    private Integer status;

    public StoredRechargePlan toEntity() {
        StoredRechargePlan entity = new StoredRechargePlan();
        entity.setName(name);
        entity.setRechargeAmount(rechargeAmount);
        entity.setGiftAmount(giftAmount);
        entity.setSort(sort);
        entity.setStatus(status);
        return entity;
    }

    /** Rebuild Java service inputs using the same explicit business-field whitelist. */
    public static StoredRechargePlan copyBusinessFields(StoredRechargePlan source) {
        StoredRechargePlanWriteRequest request = new StoredRechargePlanWriteRequest();
        request.setName(source.getName());
        request.setRechargeAmount(source.getRechargeAmount());
        request.setGiftAmount(source.getGiftAmount());
        request.setSort(source.getSort());
        request.setStatus(source.getStatus());
        return request.toEntity();
    }
}
