package com.dining.saas.module.exception.service;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;

@Component
public class ExceptionStore {
    final JdbcTemplate db;final IdGenerator ids;final ObjectMapper json;final Clock clock;final TransactionTemplate tx;
    public ExceptionStore(JdbcTemplate db,IdGenerator ids,ObjectMapper json,Clock clock,PlatformTransactionManager manager){this.db=db;this.ids=ids;this.json=json;this.clock=clock;tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);}
    <T>T transaction(Supplier<T> work){return tx.execute(s->work.get());}
    LocalDateTime now(){return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")));}
    String encode(Object x){try{return json.writeValueAsString(x);}catch(Exception e){throw new IllegalStateException("Exception serialization failed",e);}}
    JsonNode tree(Object x){if(x==null)return json.nullNode();try{return json.readTree(x.toString());}catch(Exception e){throw new BizException(3014,"来源证据不可解析，请核对");}}
    String hash(Object x){try{return digest(json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsString(x));}catch(Exception e){throw new IllegalStateException(e);}}
    private String digest(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    /** Legacy identities have only two/three fixed fields. Verify every old ordering of the same values;
     * never accept an unverified old hash or rewrite its immutable event. */
    boolean legacyIdentityMatches(String persisted,Map<String,Object> identity){
        if(!identity.keySet().equals(Set.of("type","id"))&&!identity.keySet().equals(Set.of("sourceType","sourceId","sourceVersion")))return false;
        return legacyIdentityMatches(persisted,identity,new ArrayList<>(identity.keySet()),new LinkedHashMap<>());
    }
    private boolean legacyIdentityMatches(String persisted,Map<String,Object> identity,List<String> remaining,LinkedHashMap<String,Object> ordered){
        if(remaining.isEmpty())return persisted.equals(digest(encode(ordered)));
        for(String key:remaining){var rest=new ArrayList<>(remaining);rest.remove(key);ordered.put(key,identity.get(key));if(legacyIdentityMatches(persisted,identity,rest,ordered))return true;ordered.remove(key);}return false;
    }
    static long n(Map<String,Object> row,String key){Object v=row.get(key);return v==null?0:((Number)v).longValue();}
    static Long nullableId(Map<String,Object> row,String key){return row.get(key)==null?null:n(row,key);}
    static String str(Map<String,Object> row,String key){Object v=row.get(key);return v==null?null:v.toString();}
    static LocalDateTime time(Object value){if(value==null)return null;if(value instanceof java.sql.Timestamp t)return t.toLocalDateTime();if(value instanceof LocalDateTime t)return t;return LocalDateTime.parse(value.toString().replace(' ','T'));}
    Map<String,Object> one(String sql,Object...args){var rows=db.queryForList(sql,args);if(rows.isEmpty())throw new BizException(404,"对象不存在或不可访问");return rows.get(0);}
    void audit(String actorType,long actor,long merchant,String action,Long target,Object before,Object after){
        if(actorType.equals("PLATFORM"))db.update("INSERT INTO platform_operation_log(id,user_id,module,action,target_type,target_id,merchant_id,before_json,after_json) VALUES(?,?,'exception',?,'exception_case',?,?,?,?)",ids.nextId(),actor,action,target,merchant==0?null:merchant,encode(before),encode(after));
        else if(actorType.equals("ADMIN"))db.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json) VALUES(?,?,?,'exception',?,'exception_case',?,?,?)",ids.nextId(),merchant,actor,action,target,encode(before),encode(after));
    }
}
