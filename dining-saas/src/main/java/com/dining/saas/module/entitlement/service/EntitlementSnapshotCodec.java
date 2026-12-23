package com.dining.saas.module.entitlement.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Canonical, versioned contract data; never fills absent prices, periods or capabilities. */
@Component
public class EntitlementSnapshotCodec {
    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public record Encoded(String json, String hash) {}

    public Encoded encode(String input) {
        try {
            JsonNode value=json.readTree(input);
            if(value==null || !value.isObject()) throw new IllegalArgumentException("object required");
            String canonical=json.writeValueAsString(sort(value));
            return new Encoded(canonical,sha256(canonical));
        } catch(Exception e) {
            throw new BizException(3013,"订阅快照格式不完整，请核对合同配置");
        }
    }

    /** Verification always returns a detached tree; callers cannot mutate stored snapshot state. */
    public JsonNode verified(String input,String expectedHash) {
        if(input==null || expectedHash==null || !expectedHash.matches("[0-9a-f]{64}")
                || !MessageDigest.isEqual(sha256(input).getBytes(StandardCharsets.US_ASCII),expectedHash.getBytes(StandardCharsets.US_ASCII)))
            throw new BizException(3019,"订阅快照校验不一致，请核对合同来源");
        Encoded encoded=encode(input);
        try {return json.readTree(encoded.json());}
        catch(Exception e) {throw new IllegalStateException(e);}
    }

    private JsonNode sort(JsonNode node) {
        if(node.isObject()) {
            ObjectNode result=json.createObjectNode();
            List<String> names=new ArrayList<>();node.fieldNames().forEachRemaining(names::add);Collections.sort(names);
            names.forEach(name->result.set(name,sort(node.get(name))));return result;
        }
        if(node.isArray()) {
            ArrayNode result=json.createArrayNode();node.forEach(value->result.add(sort(value)));return result;
        }
        return node.deepCopy();
    }

    private static String sha256(String input) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e) {throw new IllegalStateException(e);}
    }
}
