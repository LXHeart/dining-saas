package com.dining.saas.module.entitlement.service;

import com.dining.saas.module.merchant.service.ShopQuotaReader;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.Set;

/** Fresh shop facts under the caller's tenant guard; no nested transaction or business-row locks. */
@Component @RequiredArgsConstructor
public class ShopSaleEligibility {
    private final JdbcTemplate jdbc;
    private final ShopQuotaReader sources;
    private static final Set<String> SALES=Set.of("ORDER_CREATE","ORDER_PREPAY","ORDER_SETTLE","ORDER_MODIFY_NEW","TABLE_OPEN");
    public static boolean applies(Long shop,String action){return shop!=null && SALES.contains(action);}
    public record State(String lifecycle,Integer status,Integer businessStatus,EntitlementEvaluator.Decision decision){}
    public State read(long tenant,long shop,boolean guardPresent,boolean enable){
        var rows=jdbc.query("SELECT status,business_status FROM shop WHERE merchant_id=? AND id=?",
                (r,n)->new Integer[]{r.getObject(1,Integer.class),r.getObject(2,Integer.class)},tenant,shop);
        if(rows.size()!=1)return new State("UNVERIFIED",null,null,deny(3011,"SHOP_UNAVAILABLE"));
        var row=rows.get(0);
        String life=guardPresent?sources.read(tenant,true).lifecycles().getOrDefault(shop,"UNVERIFIED"):"UNVERIFIED";
        EntitlementEvaluator.Decision d;
        if("ARCHIVED".equals(life))d=deny(3011,"SHOP_ARCHIVED");
        else if(!"OPENED".equals(life))d=deny(3013,"SHOP_SOURCE_UNVERIFIED");
        else if(!binary(row[0]) || !binary(row[1]))d=deny(3013,"SHOP_STATE_UNVERIFIED");
        else if(!enable && row[0]!=1)d=deny(3011,"SHOP_DISABLED");
        else if(!enable && row[1]!=1)d=deny(3011,"SHOP_PAUSED");
        else d=new EntitlementEvaluator.Decision(true,0,null);
        return new State(life,row[0],row[1],d);
    }
    private static boolean binary(Integer value){return value!=null && (value==0 || value==1);}
    private static EntitlementEvaluator.Decision deny(int code,String reason){return new EntitlementEvaluator.Decision(false,code,reason);}
}
