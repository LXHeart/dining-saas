package com.dining.saas.module.store.service;
import com.dining.saas.common.*;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class ShopDesignService {
    private final JdbcTemplate db;
    private final ShopScopeResolver scopes;
    private final CatalogAccess access;
    private final CatalogCommandStore receipts;
    private final ShopViewService shops;
    private final ObjectMapper json;
    private final Clock clock;
    public record Save(Long shopId,Long expectedVersion,String requestId,JsonNode design) {}
    public record Publish(Long shopId,Long expectedVersion,String requestId) {}
    public record Preview(Long shopId,JsonNode design) {}
    public record Render(JsonNode design,Map<String,Object> products,List<String> invalidRefs) {}
    public Map<String,Object> read(Long shop){access.shop(scopes.current(),shop,false);if(!UserContext.get().hasPermission("home:config"))throw CatalogAccess.denied();return state(shop);}
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> save(Save input){
        if(input==null)throw invalid();validate(input.shopId(),input.expectedVersion());
        var design=ShopDesignSchema.validate(input.design());authorize(input.shopId());
        String hash=CatalogCommandStore.hash(input);var prior=receipts.find(tenant(),UserContext.getUserId(),"DECOR_SAVE",input.requestId());if(prior!=null)return receipts.same(prior,hash);
        var r=row(input.shopId());requireVersion(r,input.expectedVersion());
        if(r==null)db.update("INSERT INTO shop_design(merchant_id,shop_id,version,draft_json,updated_at) VALUES(?,?,1,?,?)",tenant(),input.shopId(),design.toString(),now());
        else db.update("UPDATE shop_design SET version=version+1,draft_json=?,updated_at=? WHERE merchant_id=? AND shop_id=?",design.toString(),now(),tenant(),input.shopId());
        var result=state(input.shopId());receipt("DECOR_SAVE",input.requestId(),hash,input.shopId(),result);return result;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Render preview(Preview input){if(input==null||input.shopId()==null)throw invalid();authorize(input.shopId());return render(input.shopId(),ShopDesignSchema.validate(input.design()));}
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> publish(Publish input){
        if(input==null)throw invalid();validate(input.shopId(),input.expectedVersion());authorize(input.shopId());
        String hash=CatalogCommandStore.hash(input);var prior=receipts.find(tenant(),UserContext.getUserId(),"DECOR_PUBLISH",input.requestId());if(prior!=null)return receipts.same(prior,hash);
        var r=row(input.shopId());requireVersion(r,input.expectedVersion());if(r==null)throw new BizException(1000,"请先保存装修草稿");
        var design=ShopDesignSchema.validate(parse((String)r.get("draft_json")));if(!render(input.shopId(),design).invalidRefs().isEmpty())throw new BizException(1000,"推荐商品已下架或不属于本店，请预览并修正");
        db.update("UPDATE shop_design SET published_json=draft_json,published_version=version,published_at=?,updated_at=? WHERE merchant_id=? AND shop_id=?",now(),now(),tenant(),input.shopId());
        // Exact revision is retained for rollback and disputes; publishing the same revision is harmless.
        if(db.queryForObject("SELECT COUNT(*) FROM shop_design_revision WHERE merchant_id=? AND shop_id=? AND version=?",Long.class,tenant(),input.shopId(),input.expectedVersion())==0)
            db.update("INSERT INTO shop_design_revision(merchant_id,shop_id,version,design_json,actor_id,published_at) VALUES(?,?,?,?,?,?)",tenant(),input.shopId(),input.expectedVersion(),design.toString(),UserContext.getUserId(),now());
        var result=state(input.shopId());receipt("DECOR_PUBLISH",input.requestId(),hash,input.shopId(),result);return result;
    }
    public Map<String,Object> request(String requestId,String operation){
        if(!Set.of("DECOR_SAVE","DECOR_PUBLISH").contains(operation))throw invalid();
        if(!UserContext.get().hasPermission("home:config"))throw CatalogAccess.denied();
        var prior=receipts.find(tenant(),UserContext.getUserId(),operation,requestId);if(prior==null)throw new BizException(404,"未找到已提交结果，可使用原请求重试");access.shop(scopes.current(),prior.shopId(),false);return prior.result();
    }
    public Render published(Long shop){shops.requireAvailableShop(shop);var r=row(shop);return r==null||r.get("published_json")==null?new Render(null,Map.of(),List.of()):render(shop,parse((String)r.get("published_json")));}
    private Render render(Long shop,JsonNode design){
        Map<String,Object> products=new LinkedHashMap<>();List<String> invalid=new ArrayList<>();
        for(var block:design.path("blocks"))for(var ref:block.path("dishIds")){
            String id=ref.asText();if(products.containsKey(id)||invalid.contains(id))continue;
            var rows=db.queryForList("SELECT d.id,d.name,d.image_url,d.price,d.sold_out,d.type FROM dish d WHERE d.merchant_id=? AND d.shop_id=? AND d.id=? AND d.status=1 AND d.type=1 AND d.price>=0 AND EXISTS(SELECT 1 FROM sku s WHERE s.merchant_id=d.merchant_id AND s.dish_id=d.id AND s.status=1 AND d.price+COALESCE(s.price_delta,0)>0)",tenant(),shop,id);
            if(rows.size()!=1){invalid.add(id);continue;}
            var p=rows.get(0);var value=new LinkedHashMap<String,Object>();value.put("dishId",id);value.put("name",p.get("name"));value.put("imageUrl",p.get("image_url"));value.put("price",p.get("price"));value.put("soldOut",((Number)p.get("sold_out")).intValue()==1);products.put(id,value);
        }
        return new Render(design,products,invalid);
    }
    private void authorize(Long shop){access.shop(scopes.requireWrite("home:config"),shop,true);}
    private void validate(Long shop,Long version){if(shop==null||shop<=0||version==null||version<0||version==Long.MAX_VALUE)throw invalid();}
    private void requireVersion(Map<String,Object> row,long expected){if((row==null?0:((Number)row.get("version")).longValue())!=expected)throw new BizException(3014,"装修版本已更新，请读取最新草稿再保存");}
    private Map<String,Object> state(Long shop){var r=row(shop);var state=new LinkedHashMap<String,Object>();state.put("shopId",shop.toString());state.put("version",r==null?0:r.get("version"));state.put("publishedVersion",r==null?0:r.get("published_version"));state.put("design",r==null?null:parse((String)r.get("draft_json")));return state;}
    private Map<String,Object> row(Long shop){var rows=db.queryForList("SELECT * FROM shop_design WHERE merchant_id=? AND shop_id=?",tenant(),shop);return rows.isEmpty()?null:rows.get(0);}
    private void receipt(String op,String request,String hash,long shop,Map<String,Object> result){receipts.insert(tenant(),UserContext.getUserId(),shop,op,request,hash,shop,result,now());}
    private JsonNode parse(String text){try{return json.readTree(text);}catch(Exception e){throw new IllegalStateException("Stored shop design is invalid",e);}}
    private long tenant(){return TenantContext.getTenantId();}
    private LocalDateTime now(){return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")));}
    private static BizException invalid(){return new BizException(1000,"请提供有效门店、版本和装修内容");}
}
