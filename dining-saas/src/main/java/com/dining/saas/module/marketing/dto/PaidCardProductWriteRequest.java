package com.dining.saas.module.marketing.dto;

import com.dining.saas.module.marketing.entity.PaidCardProduct;
import com.dining.saas.security.MerchantConfigurationRequest;
import lombok.Getter;
import lombok.Setter;

/** Merchant-editable fields only; identity, counters and audit timestamps are server-owned. */
@Getter
@Setter
public class PaidCardProductWriteRequest extends MerchantConfigurationRequest {
    private String name;
    private Long priceAmount;
    private Integer validDays;
    private String benefitsJson;
    private Integer status;

    public PaidCardProduct toEntity() {
        PaidCardProduct entity = new PaidCardProduct();
        entity.setName(name);
        entity.setPriceAmount(priceAmount);
        entity.setValidDays(validDays);
        entity.setBenefitsJson(benefitsJson);
        entity.setStatus(status);
        return entity;
    }

    /** Rebuild Java service inputs using the same explicit business-field whitelist. */
    public static PaidCardProduct copyBusinessFields(PaidCardProduct source) {
        PaidCardProductWriteRequest request = new PaidCardProductWriteRequest();
        request.setName(source.getName());
        request.setPriceAmount(source.getPriceAmount());
        request.setValidDays(source.getValidDays());
        request.setBenefitsJson(source.getBenefitsJson());
        request.setStatus(source.getStatus());
        return request.toEntity();
    }
}
