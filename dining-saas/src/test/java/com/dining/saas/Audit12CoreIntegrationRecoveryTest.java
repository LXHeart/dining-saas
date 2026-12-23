package com.dining.saas;
import com.dining.saas.module.job.DailyCheckJob;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class Audit12CoreIntegrationRecoveryTest extends Audit12CoreIntegrationSupport {
    static final long M=891201020001L;
    static List<Map<String,Object>> rows(){return fresh().queryForList("SELECT * FROM daily_check_log WHERE merchant_id=? AND check_type=4 ORDER BY check_date",M);}
    static Map<String,Object> cursor(){return fresh().queryForMap("SELECT * FROM daily_check_notify_cursor WHERE merchant_id=?",M);}
    @Test void firstJvmSecondWindowDatabaseFailureDoesNotSkip()throws Exception{
        try(var app=boot()){
            var j=fresh();assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
            event("FAULT_FIXTURE_INTENT",Map.of("merchant",M,"sourceDays",List.of("2026-11-28","2026-11-29","2026-11-30"),"faultOwner","root","fault","exact BEFORE INSERT daily_check_log trigger for 11-29/type4/this merchant"));
            j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'Audit12-window-recovery',1)",M,"Q12"+M);
            for(int d=28;d<=30;d++)j.update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_type,raw_body,process_status,received_at) VALUES(?,?,1,'{}',1,?)",id(),M,"2026-11-"+d+" 12:00:00");
            TenantContext.runPerTenant(M,()->app.getBean(DailyCheckJob.class).runTenant(LocalDate.of(2026,12,1)));
            event("FAULT_FIRST_JVM_NEW_SQL",Map.of("pid",ProcessHandle.current().pid(),"cursor",cursor(),"rows",rows()));
            assertEquals(1,rows().size());assertEquals("2026-11-28",rows().get(0).get("check_date").toString());assertEquals("2026-11-29",cursor().get("next_date").toString());assertEquals("NOTIFY_WINDOW_FAILED",cursor().get("last_error"));
            save("checkpoint-failed-window",Map.of("result","PASS","merchant",M,"pid",ProcessHandle.current().pid(),"nextDate","2026-11-29","recovery","NOT-RUN until root removes exact trigger and JVM exits"));
        }
    }
    @Test void restartedJvmReadsPersistentCursorAndCompletes()throws Exception{
        try(var app=boot()){
            var before=cursor();assertEquals("2026-11-29",before.get("next_date").toString());assertEquals(1,rows().size());event("RESTART_BEFORE_RUN",Map.of("pid",ProcessHandle.current().pid(),"cursor",before,"rows",rows()));
            TenantContext.runPerTenant(M,()->app.getBean(DailyCheckJob.class).runTenant(LocalDate.of(2026,12,1)));
            assertEquals(3,rows().size());assertEquals("2026-12-01",cursor().get("next_date").toString());assertNull(cursor().get("last_error"));
            TenantContext.runPerTenant(M,()->app.getBean(DailyCheckJob.class).runTenant(LocalDate.of(2026,12,1)));assertEquals(3,rows().size());
            event("RESTART_AFTER_RUN_NEW_SQL",Map.of("pid",ProcessHandle.current().pid(),"cursor",cursor(),"rows",rows()));save("checkpoint-restart",Map.of("result","PASS","merchant",M,"pid",ProcessHandle.current().pid(),"scope","New JVM read persisted nextDate then exactly completed missing windows and repeat no duplicates"));
        }
    }
}
