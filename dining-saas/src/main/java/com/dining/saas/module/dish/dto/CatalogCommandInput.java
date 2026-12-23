package com.dining.saas.module.dish.dto;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.Set;

/** IF09: a closed input shape; client fields never become entity/system fields. */
public final class CatalogCommandInput {
    private CatalogCommandInput() {}
    public record Category(String requestId, Long shopId, String name, Integer sort) {}
    public record DishPublish(String requestId, Long dishId, String expectedRevision, Long shopId,
                              Long categoryId, String name, String description, String imageUrl,
                              Long price, Long vipPrice, Long originPrice, String unit, Integer sort, Integer status) {}
    public static Category category(JsonNode body, String key) {
        fields(body, Set.of("requestId","shopId","name","sort"));
        return new Category(request(body,key), id(body,"shopId",true), text(body,"name",64,true), integer(body,"sort"));
    }
    public static DishPublish publish(JsonNode body, String key) {
        fields(body, Set.of("requestId","dishId","expectedRevision","shopId","categoryId","name","description","imageUrl","price","vipPrice","originPrice","unit","sort","status"));
        Long id=id(body,"dishId",false); String revision=text(body,"expectedRevision",64,false);
        if (id!=null && (revision==null || !revision.matches("[a-f0-9]{64}")) || id==null && revision!=null) throw invalid("expectedRevision");
        Long price=money(body,"price",true), vip=money(body,"vipPrice",false), origin=money(body,"originPrice",false);
        if(vip!=null && vip>=price)throw invalid("vipPrice");
        String image=text(body,"imageUrl",500,false);
        if(image!=null&&!image.isEmpty())try {var u=URI.create(image);if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null)throw invalid("imageUrl");}catch(IllegalArgumentException e){throw invalid("imageUrl");}
        Integer status=integer(body,"status");if(status!=0&&status!=1)throw invalid("status");
        return new DishPublish(request(body,key),id,revision,id(body,"shopId",true),id(body,"categoryId",true),text(body,"name",128,true),text(body,"description",500,false),image,price,vip,origin,text(body,"unit",16,true),integer(body,"sort"),status);
    }
    public static void fields(JsonNode body,Set<String> names){if(body==null||!body.isObject())throw invalid("body");body.fieldNames().forEachRemaining(n->{if(!names.contains(n))throw invalid(n);});}
    public static String request(JsonNode body,String key){String value=text(body,"requestId",64,true);if(!value.matches("[A-Za-z0-9_-]{1,64}")||!value.equals(key))throw invalid("requestId/Idempotency-Key");return value;}
    public static String text(JsonNode body,String name,int max,boolean required){JsonNode v=body.get(name);if(v==null||v.isNull()){if(required)throw invalid(name);return null;}if(!v.isTextual())throw invalid(name);String s=v.textValue().trim();if(s.codePointCount(0,s.length())>max||required&&s.isEmpty())throw invalid(name);return s;}
    public static Long id(JsonNode body,String name,boolean required){JsonNode v=body.get(name);if(v==null||v.isNull()){if(required)throw invalid(name);return null;}String s=v.isIntegralNumber()||v.isTextual()?v.asText():"";try{if(!s.matches("[1-9][0-9]*"))throw invalid(name);return Long.valueOf(s);}catch(NumberFormatException e){throw invalid(name);}}
    public static Integer integer(JsonNode body,String name){JsonNode v=body.get(name);if(v==null||!v.isIntegralNumber()||!v.canConvertToInt())throw invalid(name);return v.intValue();}
    public static Long money(JsonNode body,String name,boolean required){JsonNode v=body.get(name);if(v==null||v.isNull()){if(required)throw invalid(name);return null;}if(!v.isIntegralNumber()||!v.canConvertToLong()||v.longValue()<0)throw invalid(name);return v.longValue();}
    public static BizException invalid(String field){return new BizException(1000,"参数不合法："+field);}
}
