package com.dining.saas.module.merchant.dto;

import com.dining.saas.common.BizException;
import com.dining.saas.module.store.service.ShopCalendarRules;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;

/** Separate durable command domain; neither v2 resource requests nor TTL idempotency. */
public record ShopCalendarInput(String requestId, long expectedResourceVersion, long expectedCalendarVersion,
                                String reason, ShopCalendarRules.Validation validation, Instant at) {
    public static final int MAX_BYTES = 128 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    public static ShopCalendarInput parse(String raw, boolean preview, String header) {
        JsonNode n;
        try {
            if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw invalid();
            n = JSON.readTree(raw);
        } catch (Exception e) { throw invalid(); }
        if (n == null || !n.isObject() || !n.path("contractVersion").isIntegralNumber() || !n.path("contractVersion").canConvertToInt() || n.path("contractVersion").intValue() != 1) throw invalid();
        Set<String> fields = preview ? Set.of("contractVersion", "expectedResourceVersion", "expectedCalendarVersion", "calendar", "at")
                : Set.of("contractVersion", "requestId", "expectedResourceVersion", "expectedCalendarVersion", "reason", "calendar");
        n.fieldNames().forEachRemaining(k -> { if (!fields.contains(k)) throw invalid(); });
        long resource = ShopResourceInput.decimal(n.get("expectedResourceVersion"), false);
        long calendar = ShopResourceInput.decimal(n.get("expectedCalendarVersion"), false);
        String key = preview ? null : ShopResourceInput.request(n.get("requestId"));
        if (header != null && !header.equals(key)) throw invalid();
        String reason = null;
        if (!preview) {
            if (!n.path("reason").isTextual()) throw invalid();
            reason = n.path("reason").textValue().trim();
            if (reason.isEmpty() || reason.length() > 500) throw invalid();
        }
        Instant at = null;
        if (n.hasNonNull("at")) {
            if (!n.get("at").isIntegralNumber() || !n.get("at").canConvertToLong()) throw invalid();
            at = Instant.ofEpochMilli(n.get("at").longValue());
        }
        var validation = ShopCalendarRules.validate(n.get("calendar"));
        if (!preview && !validation.valid()) throw new BizException(1000, "营业日历格式或时段冲突，请先预览核对");
        return new ShopCalendarInput(key, resource, calendar, reason, validation, at);
    }
    public String hash(long tenant, long actor, long shop) {
        return hashJson(canonical(tenant, actor, shop));
    }
    public static String hashJson(JsonNode value) { return ShopResourceInput.sha(sorted(value).toString()); }
    private static JsonNode sorted(JsonNode n) {
        if (n.isObject()) { var out=JSON.createObjectNode(); var keys=new java.util.TreeSet<String>(); n.fieldNames().forEachRemaining(keys::add); keys.forEach(k->out.set(k,sorted(n.get(k)))); return out; }
        if (n.isArray()) { var out=JSON.createArrayNode(); n.forEach(x->out.add(sorted(x))); return out; }
        return n;
    }
    public ObjectNode canonical(long tenant, long actor, long shop) {
        if (!validation.valid() || requestId == null) throw invalid();
        var n = JSON.createObjectNode().put("contractVersion", 1).put("operation", "CALENDAR_SAVE")
                .put("merchantId", Long.toString(tenant)).put("actorId", Long.toString(actor)).put("shopId", Long.toString(shop))
                .put("expectedResourceVersion", Long.toString(expectedResourceVersion)).put("expectedCalendarVersion", Long.toString(expectedCalendarVersion)).put("reason", reason);
        n.set("calendar", validation.calendar().json()); return n;
    }
    private static BizException invalid() { return new BizException(1000, "营业日历请求格式不正确或超过128KiB"); }
}
