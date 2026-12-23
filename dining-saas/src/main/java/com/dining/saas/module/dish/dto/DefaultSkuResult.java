package com.dining.saas.module.dish.dto;

/** A committed configuration result, not a replayable request receipt. */
public record DefaultSkuResult(String dishId, String shopId, String skuId,
        String specSignature, String skuCode, int priceDelta, int status, boolean created) {}
