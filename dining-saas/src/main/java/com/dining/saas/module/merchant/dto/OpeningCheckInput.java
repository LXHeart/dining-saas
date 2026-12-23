package com.dining.saas.module.merchant.dto;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.service.ShopOpeningService.SourceVersion;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Strict complete intents. A returned source vector is a CAS precondition, never authority. */
public record OpeningCheckInput(String operation,String requestId,String reason,Long expectedProfileVersion,
        String checkCode,String reference,String note,List<SourceVersion> expectedSourceVersions) {
    private static final ObjectMapper JSON=new ObjectMapper();
    public static final List<String> CODES=List.of("SERVICE","SHOP","MENU","STAFF","TABLE_CONFIG","PAYMENT_CONFIG","FULFILLMENT_SELECTION","OWNER","APP_SUBJECT","APP_CATEGORY_TRADE","APP_PRIVACY_LOGIN","APP_AUTH_RELEASE","PAYMENT_REAL","SCAN_REAL","FULFILLMENT_REAL");
    public static final List<String> ALL=List.of("SHOP.CALENDAR","SHOP.FULFILLMENT","SHOP.MATERIAL","SHOP.MENU","SHOP.OWNER","SHOP.SHOP","SHOP.TABLE","TENANT.APP","TENANT.PAYMENT","TENANT.SERVICE","TENANT.STAFF");
    public static List<String> domains(String code){return switch(code){
        case "SERVICE"->List.of("TENANT.SERVICE");case "SHOP"->List.of("SHOP.CALENDAR","SHOP.SHOP","TENANT.SERVICE");case "MENU"->List.of("SHOP.MENU");case "STAFF"->List.of("TENANT.STAFF");case "TABLE_CONFIG"->List.of("SHOP.TABLE");case "PAYMENT_CONFIG"->List.of("TENANT.PAYMENT");case "FULFILLMENT_SELECTION"->List.of("SHOP.FULFILLMENT");case "OWNER"->List.of("SHOP.OWNER","TENANT.STAFF");
        case "APP_SUBJECT","APP_CATEGORY_TRADE","APP_PRIVACY_LOGIN","APP_AUTH_RELEASE"->List.of("SHOP.MATERIAL","TENANT.APP");case "PAYMENT_REAL"->List.of("SHOP.MATERIAL","TENANT.APP","TENANT.PAYMENT");case "SCAN_REAL"->List.of("SHOP.MATERIAL","SHOP.TABLE","TENANT.APP");case "FULFILLMENT_REAL"->List.of("SHOP.FULFILLMENT","SHOP.MATERIAL","SHOP.MENU");default->throw invalid();};}
    public static boolean external(String code){return CODES.subList(8,15).contains(code);}
    public static void fields(JsonNode n,Set<String> fields){
        if(n==null||!n.isObject())throw invalid();n.fieldNames().forEachRemaining(k->{if(!fields.contains(k))throw invalid();});
        for(String k:fields)if(!n.has(k))throw new BizException(1001,"请补齐检查或材料字段");
    }
    public static OpeningCheckInput parse(String raw,String operation,String header){
        if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>16384)throw invalid();JsonNode n;try{n=ShopResourceInput.strict(raw);}catch(RuntimeException ex){throw invalid();}
        boolean check=operation.equals("CHECK_RUN");if(!check&&!operation.equals("MATERIAL_ADD"))throw invalid();
        fields(n,check?Set.of("contractVersion","requestId","reason","expectedProfileVersion","expectedSourceVersions"):Set.of("contractVersion","requestId","reason","checkCode","reference","note","expectedSourceVersions"));
        if(!n.get("contractVersion").isIntegralNumber()||!n.get("contractVersion").canConvertToInt()||n.get("contractVersion").intValue()!=1)throw invalid();
        String key=ShopResourceInput.request(n.get("requestId"));if(header!=null&&!header.equals(key))throw invalid();String reason=text(n.get("reason"),500,false);
        Long version=null;String code=null,ref=null,note=null;
        if(check){version=ShopResourceInput.decimal(n.get("expectedProfileVersion"),false);if(version==Long.MAX_VALUE)throw invalid();}
        else {if(!n.get("checkCode").isTextual()||!external(n.get("checkCode").textValue()))throw invalid();code=n.get("checkCode").textValue();ref=text(n.get("reference"),1000,false);note=n.get("note").isNull()?null:text(n.get("note"),1000,true);}
        var sources=sources(n.get("expectedSourceVersions"));List<String> keys=sources.stream().map(s->s.scopeType()+"."+s.domain()).toList();if(!keys.equals(check?ALL:domains(code)))throw invalid();
        return new OpeningCheckInput(operation,key,reason,version,code,ref,note,sources);
    }
    public static String text(JsonNode n,int max,boolean empty){if(n==null||!n.isTextual())throw invalid();String s=n.textValue().trim();if(s.length()>max||!empty&&s.isEmpty())throw invalid();return s.isEmpty()?null:s;}
    public static List<SourceVersion> sources(JsonNode n){
        if(n==null||!n.isArray()||n.isEmpty()||n.size()>11)throw invalid();var out=new ArrayList<SourceVersion>();SourceVersion previous=null;
        for(var s:n){fields(s,Set.of("scopeType","scopeId","domain","revision","coverage"));
            if(!s.get("scopeType").isTextual()||!s.get("domain").isTextual()||!s.get("coverage").isTextual())throw invalid();String type=s.get("scopeType").textValue(),domain=s.get("domain").textValue(),coverage=s.get("coverage").textValue();
            if(!ALL.contains(type+"."+domain)||!Set.of("COMPLETE","INCOMPLETE").contains(coverage))throw invalid();String scope=Long.toString(ShopResourceInput.decimal(s.get("scopeId"),true));String revision=null;
            if(!s.get("revision").isNull()){long v=ShopResourceInput.decimal(s.get("revision"),true);if(v==Long.MAX_VALUE)throw invalid();revision=Long.toString(v);}
            var v=new SourceVersion(type,scope,domain,revision,coverage);if(previous!=null&&compare(previous,v)>=0)throw invalid();out.add(v);previous=v;
        }return List.copyOf(out);
    }
    private static int compare(SourceVersion a,SourceVersion b){int c=a.scopeType().compareTo(b.scopeType());if(c==0)c=Long.compare(Long.parseLong(a.scopeId()),Long.parseLong(b.scopeId()));if(c==0)c=a.domain().compareTo(b.domain());return c;}
    public void validateScope(long tenant,long shop){for(var s:expectedSourceVersions)if(!s.scopeId().equals(Long.toString(s.scopeType().equals("TENANT")?tenant:shop)))throw invalid();}
    public ObjectNode canonical(long tenant,long actor,long shop){
        var n=JSON.createObjectNode().put("contractVersion",1).put("merchantId",Long.toString(tenant)).put("actorType","ADMIN").put("actorId",Long.toString(actor)).put("shopId",Long.toString(shop)).put("operation",operation).put("requestId",requestId).put("reason",reason);
        if(operation.equals("CHECK_RUN"))n.put("expectedProfileVersion",Long.toString(expectedProfileVersion));else {n.put("checkCode",checkCode).put("reference",reference);n.set("note",note==null?NullNode.instance:TextNode.valueOf(note));}
        n.set("expectedSourceVersions",JSON.valueToTree(expectedSourceVersions));return n;
    }
    public String hash(long tenant,long actor,long shop){return ShopCalendarInput.hashJson(canonical(tenant,actor,shop));}
    public static BizException invalid(){return new BizException(1000,"检查或材料请求格式不正确");}
}
