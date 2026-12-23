package com.dining.saas.module.merchant.dto;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/** A complete profile intent, including explicit nulls. Never a patch or a check result. */
public record OpeningProfileInput(String requestId,String reason,long expectedProfileVersion,Long openingOwnerId,String fulfillmentMode) {
    private static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> FIELDS=Set.of("contractVersion","requestId","reason","expectedProfileVersion","openingOwnerId","fulfillmentMode");
    public static OpeningProfileInput parse(String raw,String header) {
        JsonNode n;
        try {if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>8192)throw invalid();n=JSON.readTree(raw);}catch(Exception ex){throw invalid();}
        if(n==null||!n.isObject())throw invalid();
        n.fieldNames().forEachRemaining(k->{if(!FIELDS.contains(k))throw invalid();});
        for(String field:FIELDS)if(!n.has(field))throw new BizException(1001,"请补齐开业资料字段；清空请明确选择未设置");
        if(!n.get("contractVersion").isIntegralNumber()||!n.get("contractVersion").canConvertToInt()||n.get("contractVersion").intValue()!=1)throw invalid();
        String key=ShopResourceInput.request(n.get("requestId"));if(header!=null&&!header.equals(key))throw invalid();
        if(!n.get("reason").isTextual())throw invalid();String reason=n.get("reason").textValue().trim();if(reason.isEmpty()||reason.length()>500)throw invalid();
        long version=ShopResourceInput.decimal(n.get("expectedProfileVersion"),false);if(version==Long.MAX_VALUE)throw invalid();
        Long owner=n.get("openingOwnerId").isNull()?null:ShopResourceInput.decimal(n.get("openingOwnerId"),true);
        JsonNode mode=n.get("fulfillmentMode");if(!mode.isNull()&&(!mode.isTextual()||!Set.of("KDS","PRINT").contains(mode.textValue())))throw invalid();
        return new OpeningProfileInput(key,reason,version,owner,mode.isNull()?null:mode.textValue());
    }
    public ObjectNode canonical(long tenant,long actor,long shop) {
        ObjectNode n=JSON.createObjectNode().put("contractVersion",1).put("merchantId",Long.toString(tenant)).put("actorType","ADMIN")
                .put("actorId",Long.toString(actor)).put("shopId",Long.toString(shop)).put("operation","PROFILE_SAVE").put("requestId",requestId)
                .put("reason",reason).put("expectedProfileVersion",Long.toString(expectedProfileVersion));
        n.set("openingOwnerId",openingOwnerId==null?NullNode.instance:TextNode.valueOf(openingOwnerId.toString()));
        n.set("fulfillmentMode",fulfillmentMode==null?NullNode.instance:TextNode.valueOf(fulfillmentMode));return n;
    }
    public String hash(long tenant,long actor,long shop){return ShopCalendarInput.hashJson(canonical(tenant,actor,shop));}
    /** Services also accept typed callers; the public record constructor must not bypass HTTP constraints. */
    public static void validate(OpeningProfileInput value){
        if(value==null)throw invalid();
        ObjectNode n=JSON.createObjectNode().put("contractVersion",1).put("requestId",value.requestId).put("reason",value.reason)
                .put("expectedProfileVersion",Long.toString(value.expectedProfileVersion));
        n.set("openingOwnerId",value.openingOwnerId==null?NullNode.instance:TextNode.valueOf(value.openingOwnerId.toString()));
        n.set("fulfillmentMode",value.fulfillmentMode==null?NullNode.instance:TextNode.valueOf(value.fulfillmentMode));
        if(!parse(n.toString(),null).equals(value))throw invalid();
    }
    private static BizException invalid(){return new BizException(1000,"开业资料请求格式不正确或超过8KiB");}
}
