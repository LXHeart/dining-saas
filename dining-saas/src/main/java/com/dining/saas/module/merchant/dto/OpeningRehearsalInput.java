package com.dining.saas.module.merchant.dto;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.service.OpeningRehearsalMachine.Action;
import com.dining.saas.module.merchant.service.OpeningRehearsalMachine.Scenario;
import com.dining.saas.module.merchant.service.ShopOpeningService.SourceVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/** Strict simulation intents. No client-controlled money, customer, outcome or formal transaction IDs. */
public record OpeningRehearsalInput(String operation, String requestId, String reason,
        Long checkRunId, Long expectedProfileVersion, List<SourceVersion> expectedSourceVersions,
        Long skuId, Long tableId, Scenario scenario, String trialNo, Long expectedVersion, Action action) {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final List<String> DOMAINS = List.of("SHOP.CALENDAR", "SHOP.FULFILLMENT", "SHOP.MENU",
            "SHOP.OWNER", "SHOP.SHOP", "SHOP.TABLE", "TENANT.SERVICE", "TENANT.STAFF");
    private static final Set<String> CREATE = Set.of("contractVersion", "requestId", "reason", "checkRunId",
            "expectedProfileVersion", "expectedSourceVersions", "skuId", "tableId", "scenario");
    private static final Set<String> STEP = Set.of("contractVersion", "requestId", "reason", "expectedVersion", "action");

    public OpeningRehearsalInput {
        if (expectedSourceVersions != null) expectedSourceVersions = List.copyOf(expectedSourceVersions);
    }

    public static OpeningRehearsalInput parse(String raw, String operation, String pathTrial, String header) {
        boolean create = "TRIAL_CREATE".equals(operation);
        if (!create && !"TRIAL_STEP".equals(operation)) throw invalid();
        if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > 16384) throw invalid();
        JsonNode n;
        try { n = ShopResourceInput.strict(raw); } catch (RuntimeException ex) { throw invalid(); }
        OpeningCheckInput.fields(n, create ? CREATE : STEP);
        if (!n.get("contractVersion").isIntegralNumber() || !n.get("contractVersion").canConvertToInt()
                || n.get("contractVersion").intValue() != 1) throw invalid();
        String key = ShopResourceInput.request(n.get("requestId"));
        if (header != null && !header.equals(key)) throw invalid();
        String reason = OpeningCheckInput.text(n.get("reason"), 500, false);
        if (create) {
            if (pathTrial != null) throw invalid();
            var vector = OpeningCheckInput.sources(n.get("expectedSourceVersions"));
            if (!vector.stream().map(s -> s.scopeType() + "." + s.domain()).toList().equals(DOMAINS)) throw invalid();
            long profile = version(n.get("expectedProfileVersion"), false);
            return new OpeningRehearsalInput(operation, key, reason, ShopResourceInput.decimal(n.get("checkRunId"), true), profile,
                    vector, ShopResourceInput.decimal(n.get("skuId"), true), ShopResourceInput.decimal(n.get("tableId"), true),
                    enumeration(n.get("scenario"), Scenario.class), null, null, null);
        }
        return new OpeningRehearsalInput(operation, key, reason, null, null, null, null, null, null,
                trial(pathTrial), version(n.get("expectedVersion"), true), enumeration(n.get("action"), Action.class));
    }

    public static String trial(String value) {
        if (value == null || !value.startsWith("TRIAL-")) throw invalid();
        long id = ShopResourceInput.decimal(TextNode.valueOf(value.substring(6)), true);
        if (!value.equals("TRIAL-" + id)) throw invalid();
        return value;
    }

    private static long version(JsonNode value, boolean positive) {
        long result = ShopResourceInput.decimal(value, positive);
        if (result == Long.MAX_VALUE) throw invalid();
        return result;
    }

    private static <E extends Enum<E>> E enumeration(JsonNode value, Class<E> type) {
        if (value == null || !value.isTextual()) throw invalid();
        try { return Enum.valueOf(type, value.textValue()); } catch (IllegalArgumentException ex) { throw invalid(); }
    }

    public void validateScope(long tenant, long shop) {
        if (expectedSourceVersions != null) for (var s : expectedSourceVersions) {
            if (!s.scopeId().equals(Long.toString(s.scopeType().equals("TENANT") ? tenant : shop))) throw invalid();
        }
    }

    public ObjectNode canonical(long tenant, long actor, long shop) {
        var n = JSON.createObjectNode().put("contractVersion", 1).put("merchantId", Long.toString(tenant))
                .put("actorType", "ADMIN").put("actorId", Long.toString(actor)).put("shopId", Long.toString(shop))
                .put("operation", operation).put("requestId", requestId).put("reason", reason);
        if (operation.equals("TRIAL_CREATE")) {
            n.put("checkRunId", Long.toString(checkRunId)).put("expectedProfileVersion", Long.toString(expectedProfileVersion));
            n.set("expectedSourceVersions", JSON.valueToTree(expectedSourceVersions));
            n.put("skuId", Long.toString(skuId)).put("tableId", Long.toString(tableId)).put("scenario", scenario.name());
        } else {
            n.put("trialNo", trialNo).put("expectedVersion", Long.toString(expectedVersion)).put("action", action.name());
        }
        return n;
    }

    public String hash(long tenant, long actor, long shop) { return ShopCalendarInput.hashJson(canonical(tenant, actor, shop)); }
    public static BizException invalid() { return new BizException(1000, "隔离演练请求格式不正确"); }
}
