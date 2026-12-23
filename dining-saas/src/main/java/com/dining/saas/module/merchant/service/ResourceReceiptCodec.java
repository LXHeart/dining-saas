package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import java.util.*;

/** Validate immutable historical receipts; current opening-source checks stay in ShopQuotaReader. */
@Component
public class ResourceReceiptCodec {
    public ObjectNode verify(String raw,String hash,String operation,String request,long shop,long completed){
        try{
            need(hash!=null && hash.matches("[0-9a-f]{64}") && ShopResourceInput.sha(raw).equals(hash));JsonNode n=ShopResourceInput.strict(raw);
            keys(n,"contractVersion","operation","requestId","shopId","resourceVersion","entitlementVersion","lifecycle","openedAt","archivedAt","status","businessStatus","quota","completedAt");
            need(number(n,"contractVersion")==2 && operation.equals(text(n,"operation")) && request.equals(text(n,"requestId")) && shop==ShopResourceInput.decimal(n.get("shopId"),true));
            long version=ShopResourceInput.decimal(n.get("resourceVersion"),true);ShopResourceInput.decimal(n.get("entitlementVersion"),false);
            String life=text(n,"lifecycle");need(Set.of("OPENED","ARCHIVED","UNVERIFIED").contains(life));Long opened=nullable(n,"openedAt"),archived=nullable(n,"archivedAt");
            if(life.equals("OPENED"))need(opened!=null && archived==null);
            if(life.equals("ARCHIVED"))need(opened!=null && archived!=null && archived>=opened);
            need(number(n,"completedAt")==completed && (opened==null || completed>=opened) && (archived==null || completed>=archived));
            need(Set.of(0L,1L).contains(number(n,"status")) && Set.of(0L,1L).contains(number(n,"businessStatus")));
            if(operation.equals("CREATE"))need(version==1 && life.equals("OPENED") && number(n,"status")==1 && number(n,"businessStatus")==0);
            if(operation.equals("ARCHIVE"))need(version>=2 && life.equals("ARCHIVED") && number(n,"businessStatus")==0 && Objects.equals(archived,completed));
            if(operation.equals("RESTORE"))need(version>=3 && life.equals("OPENED") && archived==null && number(n,"businessStatus")==0);
            JsonNode q=n.get("quota");keys(q,"resource","mode","limit","used","overLimit","countingPolicy","countingStatus");
            need("SHOP".equals(text(q,"resource")) && "OPENED_NOT_ARCHIVED".equals(text(q,"countingPolicy")));String mode=text(q,"mode"),count=text(q,"countingStatus");
            need(Set.of("LIMITED","UNLIMITED","DISABLED","UNCONFIGURED").contains(mode));Long limit=nullable(q,"limit"),used=nullable(q,"used"),over=nullable(q,"overLimit");
            need(mode.equals("LIMITED")?limit!=null:mode.equals("DISABLED")?limit==null||limit==0:limit==null);
            need(Set.of("AVAILABLE","UNAVAILABLE").contains(count));
            if(count.equals("UNAVAILABLE"))need(used==null && over==null);else {need(used!=null);Long expected=switch(mode){case "LIMITED"->Math.max(used-limit,0);case "UNLIMITED"->0L;default->null;};need(Objects.equals(expected,over));}
            return (ObjectNode)n;
        }catch(Exception e){throw new BizException(3013,"原资源回执待核对，请勿新建替代申请");}
    }
    private static void keys(JsonNode n,String... k){need(n!=null && n.isObject());Set<String>s=new HashSet<>();n.fieldNames().forEachRemaining(s::add);need(s.equals(Set.of(k)));}
    private static String text(JsonNode n,String k){JsonNode v=n.get(k);need(v!=null && v.isTextual());return v.textValue();}
    private static long number(JsonNode n,String k){JsonNode v=n.get(k);need(v!=null && v.isIntegralNumber() && v.canConvertToLong() && v.longValue()>=0);return v.longValue();}
    private static Long nullable(JsonNode n,String k){JsonNode v=n.get(k);need(v!=null);return v.isNull()?null:number(n,k);}
    private static void need(boolean value){if(!value)throw new IllegalArgumentException();}
}
