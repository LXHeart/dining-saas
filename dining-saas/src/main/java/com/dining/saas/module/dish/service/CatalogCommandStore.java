package com.dining.saas.module.dish.service;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

/** Only successful CATEGORY_CREATE/DISH_PUBLISH/HOME_PUBLISH receipts, in their business transaction. */
@Component
public class CatalogCommandStore {
    private static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    public static final Set<String> OPERATIONS=Set.of("CATEGORY_CREATE","DISH_PUBLISH","HOME_PUBLISH","DECOR_SAVE","DECOR_PUBLISH");
    private final JdbcTemplate jdbc; private final IdGenerator ids;
    public CatalogCommandStore(JdbcTemplate jdbc,IdGenerator ids){this.jdbc=jdbc;this.ids=ids;}
    public record Receipt(long shopId,long resourceId,String payloadHash,Map<String,Object> result) {}
    public Receipt find(long tenant,long actor,String operation,String requestId){
        if(!OPERATIONS.contains(operation)||requestId==null||!requestId.matches("[A-Za-z0-9_-]{1,64}"))throw new BizException(1000,"请求标识不合法");
        var rows=jdbc.query("SELECT shop_id,resource_id,payload_hash,result_json FROM catalog_command_receipt WHERE merchant_id=? AND actor_id=? AND operation=? AND request_id=?",(r,n)->new Receipt(r.getLong(1),r.getLong(2),r.getString(3),read(r.getString(4))),tenant,actor,operation,requestId);
        return rows.isEmpty()?null:rows.get(0);
    }
    public Map<String,Object> same(Receipt old,String hash){if(!old.payloadHash.equals(hash))throw new BizException(1000,"同一请求标识不能用于不同内容");return old.result;}
    public void insert(long tenant,long actor,long shop,String operation,String request,String hash,long resource,Map<String,Object> result,LocalDateTime now){
        if(!TransactionSynchronizationManager.isActualTransactionActive()||!OPERATIONS.contains(operation))throw new IllegalStateException("Catalog receipt requires its business transaction");
        if(jdbc.update("INSERT INTO catalog_command_receipt(id,merchant_id,actor_id,shop_id,operation,request_id,payload_hash,resource_id,contract_version,result_json,created_at) VALUES(?,?,?,?,?,?,?,?,1,?,?)",ids.nextId(),tenant,actor,shop,operation,request,hash,resource,json(result),now)!=1)throw new IllegalStateException("Catalog receipt not written");
    }
    public String dishRevision(long tenant,long id){
        var values=new TreeMap<String,Object>();
        values.put("dish",rows("SELECT id,merchant_id,shop_id,category_id,name,type,description,image_url,price,vip_price,origin_price,unit,sort,status,sold_out,sold_out_at FROM dish WHERE merchant_id=? AND id=?",tenant,id));
        values.put("specs",rows("SELECT id,spec_group,spec_value,price_delta,sort,status FROM dish_spec WHERE merchant_id=? AND dish_id=? ORDER BY id",tenant,id));
        values.put("skus",rows("SELECT id,spec_signature,sku_code,price_delta,status FROM sku WHERE merchant_id=? AND dish_id=? ORDER BY id",tenant,id));
        values.put("items",rows("SELECT id,dish_id,qty,replaceable,sort FROM combo_item WHERE merchant_id=? AND combo_id=? ORDER BY id",tenant,id));
        return hash(values);
    }
    public List<Map<String,Object>> rows(String sql,Object...args){var result=new ArrayList<Map<String,Object>>();for(var r:jdbc.queryForList(sql,args)){var row=new TreeMap<String,Object>();r.forEach((k,v)->row.put(k,v instanceof Number n?n.longValue():v instanceof java.sql.Timestamp t?t.toLocalDateTime().toString():v));result.add(row);}return result;}
    public static String hash(Object value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json(value).getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException("Catalog digest unavailable",e);}}
    public static String json(Object value){try{return JSON.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException("Catalog serialization failed",e);}}
    @SuppressWarnings("unchecked") private static Map<String,Object> read(String value){try{return JSON.readValue(value,Map.class);}catch(Exception e){throw new IllegalStateException("Invalid catalog receipt",e);}}
}
