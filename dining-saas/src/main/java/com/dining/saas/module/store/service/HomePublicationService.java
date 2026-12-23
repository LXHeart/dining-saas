package com.dining.saas.module.store.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.store.dto.HomePublicationInput;
import com.dining.saas.module.store.entity.*;
import com.dining.saas.module.store.mapper.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.*;

/** IF10: actor -> shop -> block; block/items/receipt commit as one RC transaction. */
@Service @RequiredArgsConstructor
public class HomePublicationService {
    private final HomeBlockMapper blocks;
    private final HomeBlockItemMapper items;
    private final DishMapper dishes;
    private final SkuMapper skus;
    private final ShopScopeResolver scopes;
    private final CatalogAccess access;
    private final CatalogCommandStore receipts;
    private final JdbcTemplate jdbc;
    private final IdGenerator ids;
    private final Clock clock;
    public record AdminItem(String itemId,int refType,String refId,int sort,HomeBlockService.DishSnapshot dish,
                            HomeBlockService.CouponVO coupon,boolean available,String reason) {}
    public record Content(HomeBlock block,List<AdminItem> items,String revision) {}
    public record RenderModel(HomeBlockService.BlockVO block,List<HomeBlockService.ItemVO> items) {}
    public record InvalidRef(String refId,String reason) {}
    public record Preview(RenderModel renderModel,List<InvalidRef> invalidRefs,String serverTime) {}

    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Content content(Long id){
        var scope=scopes.requireWrite("home:config");var block=blocks.selectById(id);if(block==null)throw CatalogAccess.denied();
        access.shop(scope,block.getShopId(),true);block=locked(id,block.getShopId());
        var refs=items.selectList(new LambdaQueryWrapper<HomeBlockItem>().eq(HomeBlockItem::getBlockId,id).orderByAsc(HomeBlockItem::getSort).orderByAsc(HomeBlockItem::getId));
        var rows=new ArrayList<AdminItem>();for(var ref:refs){var value=inspect(ref.getRefId(),block.getShopId());boolean available=value.available()&&Objects.equals(ref.getRefType(),1)&&Objects.equals(ref.getStatus(),1);
            rows.add(new AdminItem(ref.getId().toString(),ref.getRefType(),ref.getRefId().toString(),ref.getSort(),value.dish(),null,available,available?null:value.reason()==null?"引用已停用或类型不匹配":value.reason()));}
        return new Content(block,List.copyOf(rows),revision(id));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Preview preview(HomePublicationInput input){
        access.shop(scopes.requireWrite("home:config"),input.shopId(),true);
        if(input.blockId()!=null)locked(input.blockId(),input.shopId());return render(input);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> publish(HomePublicationInput input){
        long tenant=TenantContext.getTenantId(),actor=UserContext.getUserId();access.shop(scopes.requireWrite("home:config"),input.shopId(),true);
        String hash=CatalogCommandStore.hash(input);var prior=receipts.find(tenant,actor,"HOME_PUBLISH",input.requestId());
        if(prior!=null){if(prior.shopId()!=input.shopId())throw CatalogAccess.denied();return receipts.same(prior,hash);}
        long id=input.blockId()==null?ids.nextId():input.blockId();
        if(input.blockId()!=null){locked(id,input.shopId());if(!Objects.equals(revision(id),input.expectedRevision()))throw new BizException(3000,"CATALOG_VERSION_CONFLICT：区块已变化，请重新读取");}
        var preview=render(input);if(!preview.invalidRefs().isEmpty())throw new BizException(3000,"存在不可发布的菜品引用，请预览并修正");
        if(input.blockId()==null){
            var block=new HomeBlock();block.setId(id);block.setMerchantId(tenant);block.setShopId(input.shopId());block.setType(3);block.setTitle(input.title());block.setSort(input.sort());block.setStatus(input.status());block.setStartAt(input.startAt());block.setEndAt(input.endAt());block.setConfigJson("{}");blocks.insert(block);
        }else if(jdbc.update("UPDATE home_block SET title=?,sort=?,status=?,start_at=?,end_at=?,config_json='{}' WHERE merchant_id=? AND id=? AND shop_id=? AND type=3",input.title(),input.sort(),input.status(),input.startAt(),input.endAt(),tenant,id,input.shopId())!=1)throw new BizException(3000,"区块提交冲突");
        items.delete(new LambdaQueryWrapper<HomeBlockItem>().eq(HomeBlockItem::getBlockId,id));int order=0;
        for(long dish:input.dishIds()){var item=new HomeBlockItem();item.setId(ids.nextId());item.setMerchantId(tenant);item.setBlockId(id);item.setRefType(1);item.setRefId(dish);item.setSort(order++);item.setStatus(1);items.insert(item);}
        var now=now();var result=new LinkedHashMap<String,Object>();result.put("requestId",input.requestId());result.put("operation","HOME_PUBLISH");result.put("blockId",Long.toString(id));result.put("shopId",input.shopId().toString());result.put("revision",revision(id));result.put("status",input.status());result.put("online",input.status()==1&&(input.startAt()==null||!now.isBefore(input.startAt()))&&(input.endAt()==null||now.isBefore(input.endAt())));result.put("publishedAt",now.atOffset(ZoneOffset.ofHours(8)).toString());
        receipts.insert(tenant,actor,input.shopId(),"HOME_PUBLISH",input.requestId(),hash,id,result,now);return result;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> request(String requestId){var scope=scopes.requireWrite("home:config");var result=receipts.find(TenantContext.getTenantId(),UserContext.getUserId(),"HOME_PUBLISH",requestId);if(result==null)throw new BizException(404,"未找到已提交结果，请核对原请求");access.shop(scope,result.shopId(),false);return result.result();}
    private HomeBlock locked(long id,long shop){var block=blocks.selectOne(new LambdaQueryWrapper<HomeBlock>().eq(HomeBlock::getId,id).last("FOR UPDATE"));if(block==null||!Objects.equals(block.getShopId(),shop))throw CatalogAccess.denied();if(!Objects.equals(block.getType(),3))throw new BizException(1000,"此发布入口只支持商品推荐区块");return block;}
    private String revision(long id){long tenant=TenantContext.getTenantId();var values=new TreeMap<String,Object>();values.put("block",receipts.rows("SELECT id,shop_id,type,title,sort,status,start_at,end_at,config_json FROM home_block WHERE merchant_id=? AND id=?",tenant,id));values.put("items",receipts.rows("SELECT id,ref_type,ref_id,sort,status FROM home_block_item WHERE merchant_id=? AND block_id=? ORDER BY sort,id",tenant,id));return CatalogCommandStore.hash(values);}
    private Preview render(HomePublicationInput input){var visible=new ArrayList<HomeBlockService.ItemVO>();var invalid=new ArrayList<InvalidRef>();int order=0;for(long id:input.dishIds()){var value=inspect(id,input.shopId());if(!value.available())invalid.add(new InvalidRef(Long.toString(id),value.reason()));else visible.add(new HomeBlockService.ItemVO(null,1,Long.toString(id),order,value.dish(),null));order++;}
        return new Preview(new RenderModel(new HomeBlockService.BlockVO(input.blockId()==null?null:input.blockId().toString(),3,input.title(),input.sort(),Map.of()),List.copyOf(visible)),List.copyOf(invalid),now().atOffset(ZoneOffset.ofHours(8)).toString());}
    private record ItemState(HomeBlockService.DishSnapshot dish,boolean available,String reason) {}
    private ItemState inspect(long id,long shop){var d=dishes.selectById(id);if(d==null||!Objects.equals(d.getShopId(),shop))return new ItemState(null,false,"引用不存在或不在当前门店");
        boolean available=Objects.equals(d.getType(),1)&&Objects.equals(d.getStatus(),1)&&d.getPrice()!=null&&d.getPrice()>=0;
        if(available)available=skus.selectList(new LambdaQueryWrapper<Sku>().eq(Sku::getDishId,id).eq(Sku::getStatus,1)).stream().anyMatch(sku->validPrice(d,sku));
        var snapshot=new HomeBlockService.DishSnapshot(d.getType(),d.getName(),d.getImageUrl(),d.getPrice()==null?0:d.getPrice(),d.getVipPrice(),Objects.equals(d.getSoldOut(),1),d.getMonthlySales()==null?0:d.getMonthlySales());return new ItemState(snapshot,available,available?null:"菜品已下架或没有可售规格");}
    private static boolean validPrice(Dish dish,Sku sku){try{long delta=sku.getPriceDelta()==null?0:sku.getPriceDelta();return delta>=0&&Math.addExact(dish.getPrice(),delta)>0&&(dish.getVipPrice()==null||dish.getVipPrice()>0&&dish.getVipPrice()<dish.getPrice()&&Math.addExact(dish.getVipPrice(),delta)>0);}catch(ArithmeticException e){return false;}}
    private LocalDateTime now(){return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")));}
}
