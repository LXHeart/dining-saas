package com.dining.saas.security;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.JsonNode;

/** Local strict binding for merchant configuration, independent of Jackson's global unknown-field setting. */
public abstract class MerchantConfigurationRequest {
    @JsonAnySetter
    public final void rejectUnknownField(String field, JsonNode value) {
        throw new IllegalArgumentException("该配置接口不接受字段：" + field);
    }
}
