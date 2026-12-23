package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;

/** Caller already owns guard, merchant, actor and shop locks. All historical orders are included. */
@Component @RequiredArgsConstructor
public class ShopArchiveParents {
    private final JdbcTemplate jdbc;
    private static final List<String> TABLES=List.of("dining_table","dining_session","order");
    private static final int MAX_PARENTS=20000;
    public record Locked(long tenant,long shop,Map<String,List<Long>> ids){}
    public Locked lock(long tenant,long shop){
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                ||!Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),TransactionDefinition.ISOLATION_READ_COMMITTED))
            throw new IllegalStateException("Archive parents require the resource RC transaction");
        Map<String,List<Long>> ids=new LinkedHashMap<>();
        for(String table:TABLES)ids.put(table,candidates(table,tenant,shop));
        if(ids.values().stream().mapToLong(List::size).sum()>MAX_PARENTS)throw pending();
        for(String table:TABLES)for(long id:ids.get(table)){
            var row=jdbc.queryForList("SELECT shop_id FROM `"+table+"` WHERE merchant_id=? AND id=? FOR UPDATE",Long.class,tenant,id);
            if(row.size()!=1||row.get(0)==null||row.get(0)!=shop)throw pending();
        }
        var locked=new Locked(tenant,shop,Collections.unmodifiableMap(ids));assertUnchanged(locked);return locked;
    }
    public void assertUnchanged(Locked locked){for(String table:TABLES)if(!locked.ids().get(table).equals(candidates(table,locked.tenant(),locked.shop())))throw pending();}
    private List<Long> candidates(String table,long tenant,long shop){
        var result=jdbc.queryForList("SELECT id FROM `"+table+"` WHERE merchant_id=? AND shop_id=? ORDER BY id LIMIT "+(MAX_PARENTS+1),Long.class,tenant,shop);
        if(result.size()>MAX_PARENTS)throw pending();return List.copyOf(result);
    }
    private static BizException pending(){return new BizException(3013,"门店业务集合已变化或超出单次核验范围，请重新核对待办");}
}
