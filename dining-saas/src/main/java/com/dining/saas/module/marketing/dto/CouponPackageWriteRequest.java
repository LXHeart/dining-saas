package com.dining.saas.module.marketing.dto;

import com.dining.saas.module.marketing.entity.CouponPackage;
import com.dining.saas.security.MerchantConfigurationRequest;
import lombok.Getter;
import lombok.Setter;

/** Merchant-editable fields only; identity, counters and audit timestamps are server-owned. */
@Getter
@Setter
public class CouponPackageWriteRequest extends MerchantConfigurationRequest {
    private String name;
    private String itemsJson;
    private Long priceAmount;
    private Integer status;

    public CouponPackage toEntity() {
        CouponPackage entity = new CouponPackage();
        entity.setName(name);
        entity.setItemsJson(itemsJson);
        entity.setPriceAmount(priceAmount);
        entity.setStatus(status);
        return entity;
    }

    /** Rebuild Java service inputs using the same explicit business-field whitelist. */
    public static CouponPackage copyBusinessFields(CouponPackage source) {
        CouponPackageWriteRequest request = new CouponPackageWriteRequest();
        request.setName(source.getName());
        request.setItemsJson(source.getItemsJson());
        request.setPriceAmount(source.getPriceAmount());
        request.setStatus(source.getStatus());
        return request.toEntity();
    }
}
