package com.dining.saas.module.marketing.dto;

import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.security.MerchantConfigurationRequest;
import lombok.Getter;
import lombok.Setter;
import java.time.LocalDateTime;

/** Merchant-editable fields only; identity, counters and audit timestamps are server-owned. */
@Getter
@Setter
public class CouponTemplateWriteRequest extends MerchantConfigurationRequest {
    private String name;
    private Integer type;
    private Long faceValue;
    private Long thresholdAmount;
    private Long maxDiscount;
    private Integer scopeType;
    private String scopeIdsJson;
    private Integer excludeCombo;
    private Integer validType;
    private Integer validDays;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private Integer receiveLimit;
    private Integer totalQuantity;
    private Integer stackable;
    private Integer status;

    public CouponTemplate toEntity() {
        CouponTemplate entity = new CouponTemplate();
        entity.setName(name);
        entity.setType(type);
        entity.setFaceValue(faceValue);
        entity.setThresholdAmount(thresholdAmount);
        entity.setMaxDiscount(maxDiscount);
        entity.setScopeType(scopeType);
        entity.setScopeIdsJson(scopeIdsJson);
        entity.setExcludeCombo(excludeCombo);
        entity.setValidType(validType);
        entity.setValidDays(validDays);
        entity.setStartAt(startAt);
        entity.setEndAt(endAt);
        entity.setReceiveLimit(receiveLimit);
        entity.setTotalQuantity(totalQuantity);
        entity.setStackable(stackable);
        entity.setStatus(status);
        return entity;
    }

    /** Rebuild Java service inputs using the same explicit business-field whitelist. */
    public static CouponTemplate copyBusinessFields(CouponTemplate source) {
        CouponTemplateWriteRequest request = new CouponTemplateWriteRequest();
        request.setName(source.getName());
        request.setType(source.getType());
        request.setFaceValue(source.getFaceValue());
        request.setThresholdAmount(source.getThresholdAmount());
        request.setMaxDiscount(source.getMaxDiscount());
        request.setScopeType(source.getScopeType());
        request.setScopeIdsJson(source.getScopeIdsJson());
        request.setExcludeCombo(source.getExcludeCombo());
        request.setValidType(source.getValidType());
        request.setValidDays(source.getValidDays());
        request.setStartAt(source.getStartAt());
        request.setEndAt(source.getEndAt());
        request.setReceiveLimit(source.getReceiveLimit());
        request.setTotalQuantity(source.getTotalQuantity());
        request.setStackable(source.getStackable());
        request.setStatus(source.getStatus());
        return request.toEntity();
    }
}
