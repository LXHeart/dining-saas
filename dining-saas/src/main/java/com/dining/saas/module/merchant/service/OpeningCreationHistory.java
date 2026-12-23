package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import org.springframework.jdbc.core.JdbcTemplate;

/** Fixed legacy schema evidence only. Absence is not a deployment permit or proof of never-registered history. */
final class OpeningCreationHistory {
    /** Loaded-schema path. Callers must retain the same plan for their source/commit memory checks. */
    static void tenant(JdbcTemplate jdbc,long tenant,OpeningCreationAccess.Plan plan){execute(jdbc,tenant,null,plan);}
    static void shop(JdbcTemplate jdbc,long tenant,long shop,OpeningCreationAccess.Plan plan){execute(jdbc,tenant,shop,plan);}
    private static void execute(JdbcTemplate jdbc,long tenant,Long shop,OpeningCreationAccess.Plan plan){
        if(plan==null)throw OpeningLocalBootstrapProtocol.untrusted();
        try{
            for(var query:plan.begin(jdbc,tenant,shop)){
                plan.check();Object[] args=switch(query.arguments()){
                    case "TENANT"->new Object[]{tenant};case "SHOP"->new Object[]{shop};case "TENANT_SHOP"->new Object[]{tenant,shop};
                    default->throw OpeningLocalBootstrapProtocol.protocol();
                };
                if(query.result().equals("COUNT"))absent(jdbc,query.sql(),args);
                else if(query.result().equals("IDEMPOTENT_SHOP_RESULT")){
                    for(String raw:jdbc.queryForList(query.sql(),String.class,args))oldShop(raw,shop);
                }else throw OpeningLocalBootstrapProtocol.protocol();
                plan.check();
            }
            plan.finish();
        }catch(RuntimeException e){plan.failed();if(e instanceof org.springframework.dao.DataAccessException)throw OpeningLocalBootstrapProtocol.untrusted();throw e;}
    }
    private static void oldShop(String raw,long shop){
        var result=ShopResourceInput.strict(raw);var value=result.get("data");
        if(!result.path("code").isIntegralNumber())throw corrupt();
        if(result.path("code").intValue()!=0)return;
        long previous=value!=null&&value.isIntegralNumber()&&value.canConvertToLong()?value.longValue():ShopResourceInput.decimal(value,true);
        if(previous<=0||previous==shop)throw corrupt();
    }
    private static void absent(JdbcTemplate jdbc,String sql,Object...args){if(jdbc.queryForObject(sql,Long.class,args)!=0)throw corrupt();}
    private static BizException corrupt(){return new BizException(3013,"新建标识已有对象或历史依据，请保留原记录");}
    private OpeningCreationHistory(){}
}
