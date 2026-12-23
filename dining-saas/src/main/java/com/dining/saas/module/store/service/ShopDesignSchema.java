package com.dining.saas.module.store.service;
import com.dining.saas.common.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** A twelve-column bounded canvas; only known text, image and product fields may reach clients. */
public final class ShopDesignSchema {
    private ShopDesignSchema(){}
    public static JsonNode validate(JsonNode root){
        keys(root,Set.of("schemaVersion","template","theme","blocks"));
        integer(root,"schemaVersion",1,1);text(root,"template",40);
        JsonNode theme=root.path("theme");keys(theme,Set.of("primary","background","surface","text","radius","font"));
        for(String key:List.of("primary","background","surface","text"))if(!text(theme,key,7).matches("#[0-9a-fA-F]{6}"))throw invalid("主题颜色无效");
        integer(theme,"radius",0,28);if(!Set.of("sans","serif").contains(text(theme,"font",10)))throw invalid("字体无效");
        var blocks=root.path("blocks");if(!blocks.isArray()||blocks.isEmpty()||blocks.size()>40)throw invalid("画布需要1至40个组件");
        Set<String> ids=new HashSet<>();List<int[]> occupied=new ArrayList<>();
        for(var b:blocks){
            keys(b,Set.of("id","type","x","y","w","h","title","text","image","dishIds"));
            String id=text(b,"id",64);if(!id.matches("[A-Za-z0-9_-]{1,64}")||!ids.add(id))throw invalid("组件标识重复或无效");
            String type=text(b,"type",20);if(!Set.of("BANNER","TEXT","NOTICE","PRODUCTS","SPACER").contains(type))throw invalid("组件类型不受支持");
            int x=integer(b,"x",0,11),y=integer(b,"y",0,180),w=integer(b,"w",1,12),h=integer(b,"h",1,24);
            if(x+w>12||y+h>200)throw invalid("组件超出画布");
            for(int[] old:occupied)if(x<old[0]+old[2]&&x+w>old[0]&&y<old[1]+old[3]&&y+h>old[1])throw invalid("组件重叠，请调整位置");
            occupied.add(new int[]{x,y,w,h});text(b,"title",80);text(b,"text",1500);
            String image=text(b,"image",2048);if(!image.isEmpty()){
                try{var uri=java.net.URI.create(image);if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)throw invalid("图片需使用HTTPS地址");}catch(IllegalArgumentException e){throw invalid("图片地址无效");}
            }
            var dishes=b.path("dishIds");if(!dishes.isArray()||dishes.size()>12)throw invalid("每个推荐组件最多12个商品");
            Set<String> unique=new HashSet<>();for(var dish:dishes)if(!dish.isTextual()||!dish.asText().matches("[1-9][0-9]{0,18}")||!unique.add(dish.asText()))throw invalid("商品编号无效或重复");
            if(!type.equals("PRODUCTS")&&!dishes.isEmpty())throw invalid("仅推荐组件可关联商品");
        }
        if(root.toString().length()>90000)throw invalid("装修内容过大");return root.deepCopy();
    }
    private static void keys(JsonNode n,Set<String> allowed){if(!n.isObject())throw invalid("装修格式无效");n.fieldNames().forEachRemaining(k->{if(!allowed.contains(k))throw invalid("不支持的装修字段："+k);});}
    private static int integer(JsonNode n,String key,int min,int max){var v=n.path(key);if(!v.isIntegralNumber()||!v.canConvertToInt()||v.intValue()<min||v.intValue()>max)throw invalid("装修尺寸或版本无效："+key);return v.intValue();}
    private static String text(JsonNode n,String key,int max){var v=n.path(key);if(!v.isTextual()||v.asText().length()>max)throw invalid("装修文字格式无效："+key);return v.asText();}
    private static BizException invalid(String text){return new BizException(ResultCode.PARAM_ERROR,text);}
}
