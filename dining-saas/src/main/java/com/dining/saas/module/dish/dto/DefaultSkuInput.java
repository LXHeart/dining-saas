package com.dining.saas.module.dish.dto;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;

/** This configuration command has no request key and accepts no client configuration. */
public final class DefaultSkuInput {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private DefaultSkuInput() {}

    public static void requireJson(String contentType) {
        if (contentType == null) throw invalid();
        try {
            var type = org.springframework.http.MediaType.parseMediaType(contentType);
            if (!"application".equalsIgnoreCase(type.getType()) || !"json".equalsIgnoreCase(type.getSubtype()))
                throw invalid();
        } catch (IllegalArgumentException e) { throw invalid(); }
    }

    public static long parse(String id, String body, String query, boolean hasKey) {
        if (query != null || hasKey) throw invalid();
        if (id == null || !id.matches("[1-9][0-9]{0,18}")) throw invalid();
        final long dishId;
        try { dishId = Long.parseLong(id); }
        catch (NumberFormatException e) { throw invalid(); }
        if (body == null || body.isEmpty()) throw new BizException(1001, "请提交标准份配置请求");
        if (body.getBytes(StandardCharsets.UTF_8).length > 16384) throw invalid();
        try {
            var node = JSON.readTree(body);
            if (node == null || !node.isObject() || !node.isEmpty()) throw invalid();
        } catch (java.io.IOException e) { throw invalid(); }
        return dishId;
    }
    private static BizException invalid() { return new BizException(1000, "标准份配置仅接受空对象，不接受请求标识或配置字段"); }
}
