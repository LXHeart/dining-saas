package com.dining.saas;

import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;

/** Explicit synthetic contracts for legacy positive controls; never a production fallback. */
final class FixtureEntitlements {
    static final long START=Instant.parse("2020-01-01T00:00:00Z").toEpochMilli();
    static final long END=Instant.parse("2040-01-01T00:00:00Z").toEpochMilli();
    private FixtureEntitlements(){}
    static void active(JdbcTemplate jdbc,long merchant){active(jdbc,merchant,START,END,END);}
    static void active(JdbcTemplate jdbc,long merchant,long start,long end,long grace){
        var root=new ObjectMapper().createObjectNode().put("schemaVersion",1).put("contractKind","SUBSCRIPTION").put("billingCycle","YEAR").put("sourceReference","SYNTHETIC-EXPLICIT-FIXTURE");
        root.putObject("package").put("id",Long.toString(merchant)).put("code","SYN"+merchant).put("version",1);
        root.putObject("explicitWindow").put("serviceStart",start).put("serviceEnd",end).put("graceEnd",grace).put("timeSource","EXPLICIT_CONTRACT");
        root.putArray("capabilities").addObject().put("code","stored_card").put("enabled",true).putObject("scope").put("mode","TENANT").putArray("shopIds");
        root.putArray("quotas").addObject().put("resource","SHOP").put("mode","UNCONFIGURED").putNull("limit").put("countingPolicy","OPENED_NOT_ARCHIVED");
        root.putObject("prices").put("currency","CNY").put("unit","FEN").put("source","SYNTHETIC").putNull("base").putNull("extraShop").putArray("featurePackages");
        var encoded=new EntitlementSnapshotCodec().encode(root.toString());
        jdbc.update("INSERT INTO saas_package_version(id,package_code,version,name,status,billing_cycles_json,base_prices_json,extra_shop_prices_json,feature_packages_json,capabilities_json,quotas_json,source_reference) VALUES(?,?,1,'合成合同','PUBLISHED','[\"YEAR\"]','{}','{}','[]','[]','[]','SYNTHETIC')",merchant,"SYN"+merchant);
        jdbc.update("INSERT INTO merchant_subscription_revision(id,merchant_id,subscription_no,package_version_id,snapshot_json,snapshot_hash,billing_cycle,contract_kind,service_start,service_end,grace_end,time_source,status,configuration_status,entitlement_version,source_reference) VALUES(?,?,?,?,?,?,'YEAR','SUBSCRIPTION',?,?,?,'EXPLICIT_CONTRACT','ACTIVE','READY',1,'SYNTHETIC-EXPLICIT-FIXTURE')",merchant,merchant,"SYN-"+merchant,merchant,encoded.json(),encoded.hash(),date(start),date(end),date(grace));
        jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id) VALUES(?,1,?)",merchant,merchant);
    }
    static LocalDateTime date(long millis){return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis),ZoneId.of("Asia/Shanghai"));}
    static void cleanup(JdbcTemplate jdbc,Long merchant){
        if(merchant==null)return;
        for(String table:java.util.List.of("merchant_entitlement_grant","merchant_entitlement_guard","merchant_subscription_revision"))jdbc.update("DELETE FROM "+table+" WHERE merchant_id=?",merchant);
        jdbc.update("DELETE FROM saas_package_version WHERE id=? AND source_reference='SYNTHETIC'",merchant);
    }
}
