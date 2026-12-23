package com.dining.saas.module.merchant.dto;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Strict v2 boundary; omitted patch fields are never normalized into explicit null. */
public record ShopResourceInput(String requestId,Long expectedVersion,ObjectNode input) {
    private static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    public static final Set<String> OPERATIONS=Set.of("CREATE","UPDATE","HOURS","ARCHIVE","RESTORE");
    public static ShopResourceInput parse(String raw,String operation,String header){
        JsonNode parsed;
        try{parsed=JSON.readTree(raw);}catch(Exception e){throw invalid("请求格式不正确");}
        if(parsed==null || !parsed.isObject() || !parsed.path("contractVersion").isIntegralNumber() || !parsed.path("contractVersion").canConvertToInt() || parsed.path("contractVersion").intValue()!=2)
            throw new BizException(3013,"旧门店写入方式已停用，请先核对原请求");
        ObjectNode n=(ObjectNode)parsed;boolean create=operation.equals("CREATE");
        fields(n,create?Set.of("contractVersion","requestId","name","type","contactPhone","province","city","address","businessHours","reason"):operation.equals("UPDATE")?Set.of("contractVersion","requestId","expectedVersion","reason","patch"):operation.equals("HOURS")?Set.of("contractVersion","requestId","expectedVersion","reason","hours"):Set.of("contractVersion","requestId","expectedVersion","reason"));
        String request=request(n.get("requestId"));if(header!=null && !header.equals(request))throw invalid("请求头与原申请标识不一致");
        Long version=create?null:decimal(n.get("expectedVersion"),false);ObjectNode input=JSON.createObjectNode();input.put("reason",text(n.get("reason"),1,500,false));
        if(create){
            for(String field:List.of("name","type","contactPhone","province","city","address"))input.set(field,value(field,n.get(field)));
            input.set("businessHours",hours(n.get("businessHours")));
        }else if(operation.equals("UPDATE")){
            JsonNode patch=n.get("patch");if(patch==null || !patch.isObject() || patch.isEmpty())throw invalid("请填写要变更的内容");
            fields(patch,Set.of("name","type","contactPhone","province","city","address","status","businessStatus"));ObjectNode normalized=input.putObject("patch");
            patch.fieldNames().forEachRemaining(k->normalized.set(k,value(k,patch.get(k))));
            if(normalized.path("status").asInt(-1)==0 && normalized.path("businessStatus").asInt(-1)==1)throw invalid("停用门店不能同时要求接单");
        }else if(operation.equals("HOURS"))input.set("hours",hours(n.get("hours")));
        return new ShopResourceInput(request,version,input);
    }
    private static JsonNode value(String k,JsonNode v){
        if(k.equals("type") || k.equals("status") || k.equals("businessStatus")){
            int min=k.equals("type")?1:0,max=k.equals("type")?2:1;
            if(v==null)throw missing();
            if(v==null || !v.isIntegralNumber() || !v.canConvertToInt() || v.intValue()<min || v.intValue()>max)throw invalid("门店类型或状态不正确");return IntNode.valueOf(v.intValue());
        }
        boolean nullable=k.equals("province") || k.equals("city");int max=k.equals("name")?128:k.equals("address")?255:32;
        String s=text(v,nullable?0:1,max,nullable);if(s==null)return NullNode.instance;
        if(k.equals("contactPhone") && (!s.matches("\\+?[0-9 ()-]+") || !s.matches(".*[0-9].*")))throw invalid("联系电话格式不正确");return TextNode.valueOf(s);
    }
    private static ArrayNode hours(JsonNode n){
        if(n==null)throw missing();
        if(!n.isArray() || n.isEmpty() || n.size()>128)throw invalid("营业时段需要1至128项");var result=JSON.createArrayNode();Set<String> seen=new HashSet<>();
        for(JsonNode v:n){fields(v,Set.of("dayType","openTime","closeTime"));JsonNode day=v.get("dayType");
            if(day==null || !day.isIntegralNumber() || !day.canConvertToInt() || day.intValue()<1 || day.intValue()>9)throw invalid("营业日期类型不正确");
            String open=text(v.get("openTime"),5,5,false),close=text(v.get("closeTime"),5,5,false);
            if(!open.matches("([01][0-9]|2[0-3]):[0-5][0-9]") || !close.matches("([01][0-9]|2[0-3]):[0-5][0-9]") || open.equals(close))throw invalid("营业时段格式不正确");
            if(!seen.add(day.intValue()+"/"+open+"/"+close))throw invalid("营业时段重复");result.addObject().put("dayType",day.intValue()).put("openTime",open).put("closeTime",close);
        }return result;
    }
    public String hash(long tenant,long actor,String operation,Long shop){
        ObjectNode n=JSON.createObjectNode().put("contractVersion",2).put("merchantId",Long.toString(tenant)).put("actorType","ADMIN").put("actorId",Long.toString(actor)).put("operation",operation);
        if(shop==null)n.putNull("shopId");else n.put("shopId",shop.toString());if(expectedVersion==null)n.putNull("expectedVersion");else n.put("expectedVersion",expectedVersion.toString());n.set("input",input);return sha(canonical(n).toString());
    }
    private static JsonNode canonical(JsonNode n){
        if(n.isObject()){ObjectNode out=JSON.createObjectNode();List<String> keys=new ArrayList<>();n.fieldNames().forEachRemaining(keys::add);Collections.sort(keys);for(String k:keys)out.set(k,canonical(n.get(k)));return out;}
        if(n.isArray()){ArrayNode out=JSON.createArrayNode();n.forEach(x->out.add(canonical(x)));return out;}return n;
    }
    public static JsonNode strict(String raw){try{return JSON.readTree(raw);}catch(Exception e){throw new BizException(3013,"原资源回执待核对");}}
    public static String sha(String raw){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    public static long decimal(JsonNode n,boolean positive){
        if(n==null)throw missing();
        if(!n.isTextual() || !n.textValue().matches(positive?"[1-9][0-9]{0,18}":"(?:0|[1-9][0-9]{0,18})"))throw invalid("版本或标识格式不正确");try{return Long.parseLong(n.textValue());}catch(NumberFormatException e){throw invalid("版本或标识超出范围");}
    }
    public static String request(JsonNode n){if(n==null)throw missing();if(!n.isTextual() || !n.textValue().matches("[A-Za-z0-9_-]{1,64}"))throw invalid("原申请标识不正确");return n.textValue();}
    private static String text(JsonNode n,int min,int max,boolean nullable){if(n==null){if(nullable)return null;throw missing();}if(n.isNull()){if(nullable)return null;throw invalid("必填内容不可为空");}if(!n.isTextual())throw invalid("字段类型不正确");String s=n.textValue().trim();if(s.length()<min || s.length()>max)throw invalid("内容长度不正确");return s;}
    private static void fields(JsonNode n,Set<String> allowed){if(n==null || !n.isObject())throw invalid("字段格式不正确");n.fieldNames().forEachRemaining(k->{if(!allowed.contains(k))throw invalid("包含不支持的字段");});}
    private static BizException missing(){return new BizException(1001,"缺少必填内容");}
    private static BizException invalid(String message){return new BizException(1000,message);}
}
