package com.dining.saas.module.store.dto;

import com.dining.saas.module.dish.dto.CatalogCommandInput;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import static com.dining.saas.module.dish.dto.CatalogCommandInput.*;

/** IF10 supports one typed recommendation block, not arbitrary config JSON. */
public record HomePublicationInput(String requestId,Long blockId,String expectedRevision,Long shopId,String title,
        Integer sort,Integer status,LocalDateTime startAt,LocalDateTime endAt,List<Long> dishIds) {
    public static HomePublicationInput parse(JsonNode body,String key,boolean publish){
        var fields=new HashSet<>(Set.of("blockId","shopId","title","sort","status","startAt","endAt","items"));
        if(publish)fields.addAll(Set.of("requestId","expectedRevision"));fields(body,fields);
        String request=publish?request(body,key):null;Long block=id(body,"blockId",false);
        String revision=publish?text(body,"expectedRevision",64,false):null;
        if(publish&&(block!=null&&(revision==null||!revision.matches("[a-f0-9]{64}"))||block==null&&revision!=null))throw invalid("expectedRevision");
        int status=integer(body,"status");if(status!=0&&status!=1)throw invalid("status");
        LocalDateTime start=time(body,"startAt"),end=time(body,"endAt");if(start!=null&&end!=null&&!start.isBefore(end))throw invalid("startAt/endAt");
        JsonNode items=body.get("items");if(items==null||!items.isArray()||items.isEmpty()||items.size()>50)throw invalid("items");
        var ids=new ArrayList<Long>();var unique=new HashSet<Long>();for(var item:items){fields(item,Set.of("dishId"));Long value=id(item,"dishId",true);if(!unique.add(value))throw invalid("重复dishId");ids.add(value);}
        return new HomePublicationInput(request,block,revision,id(body,"shopId",true),text(body,"title",64,true),integer(body,"sort"),status,start,end,List.copyOf(ids));
    }
    private static LocalDateTime time(JsonNode body,String name){String value=text(body,name,64,false);if(value==null)return null;try{var parsed=OffsetDateTime.parse(value);if(parsed.getNano()%1_000_000!=0)throw CatalogCommandInput.invalid(name+"只支持毫秒精度");return parsed.atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDateTime();}catch(Exception e){throw CatalogCommandInput.invalid(name);}}
}
