package com.dining.saas.module.member.service;

import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Uses the existing application scheduler; identifiers only cross the tenant boundary. */
@Component @RequiredArgsConstructor @Slf4j
public class AssetAdjustmentRecovery {
    private final JdbcTemplate jdbc;
    private final AssetAdjustmentService service;
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void resumeExecuting(){
        var pending=jdbc.queryForList("SELECT merchant_id,application_no FROM member_asset_adjustment WHERE status='EXECUTING' AND updated_at<DATE_SUB(NOW(3),INTERVAL 30 SECOND) ORDER BY updated_at,id LIMIT 50");
        for(var row:pending){long merchant=((Number)row.get("merchant_id")).longValue();String no=(String)row.get("application_no");
            try{TenantContext.runWithTenant(merchant,()->{
                jdbc.update("UPDATE member_asset_adjustment SET updated_at=NOW(3) WHERE merchant_id=? AND application_no=? AND status='EXECUTING'",merchant,no);
                service.execute(no);
            });}catch(RuntimeException e){log.warn("asset adjustment recovery deferred: merchant={}, application={}",merchant,no);}
        }
    }
}
