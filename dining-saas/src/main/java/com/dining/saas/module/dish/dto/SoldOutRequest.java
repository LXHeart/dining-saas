package com.dining.saas.module.dish.dto;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;

/** Strict target command: Jackson must not coerce strings/fractions into state values. */
public record SoldOutRequest(Integer soldOut) {
    public SoldOutRequest {
        requireTarget(soldOut);
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static SoldOutRequest from(JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 1 || !body.has("soldOut")) {
            throw invalid();
        }
        JsonNode target = body.get("soldOut");
        if (!target.isIntegralNumber() || !target.canConvertToInt()) throw invalid();
        return new SoldOutRequest(target.intValue());
    }

    public static int requireTarget(Integer target) {
        if (target == null || (target != 0 && target != 1)) throw invalid();
        return target;
    }

    private static BizException invalid() {
        return new BizException(ResultCode.PARAM_ERROR, "售罄目标必须为整数 0 或 1");
    }
}
