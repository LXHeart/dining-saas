package com.dining.saas;
import com.dining.saas.module.job.DailyCheckJob;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class Audit12CoreIntegrationDailyTest extends Audit12CoreIntegrationSupport {
    static long tenant(String label,int status)throws Exception{
        long m=id();fresh().update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,?)",m,"Q12"+m,"Audit12-daily-"+label,status);event("DAILY_FIXTURE",Map.of("tenant",m,"label",label,"status",status));return m;
    }
    static long notify(long m,String time,int status){long n=id();fresh().update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_type,raw_body,process_status,received_at) VALUES(?,?,1,'{}',?,?)",n,m,status,time);return n;}
    static void run(DailyCheckJob job,long m){TenantContext.runPerTenant(m,()->job.runTenant(LocalDate.of(2026,12,1)));}
    static Map<String,Object> cursor(long m){return fresh().queryForMap("SELECT * FROM daily_check_notify_cursor WHERE merchant_id=?",m);}
    static List<Map<String,Object>> logs(long m){return fresh().queryForList("SELECT check_date,check_type,actual_amount,status,detail_json,checked_at,window_from,window_to FROM daily_check_log WHERE merchant_id=? ORDER BY check_date,check_type",m);}
    @Test void realWindowsCatchupManualAndFairBatches()throws Exception{
        try(var app=boot()){
            var job=app.getBean(DailyCheckJob.class);var a=actor("daily-http","ALL");
            for(String t:List.of("03:09:00","03:11:00","12:00:00"))notify(a.tenant(),"2026-11-30 "+t,2);
            notify(a.tenant(),"2026-12-01 00:00:00",2);
            run(job,a.tenant());assertEquals("2026-12-01",cursor(a.tenant()).get("next_date").toString());
            assertEquals(3L,fresh().queryForObject("SELECT actual_amount FROM daily_check_log WHERE merchant_id=? AND check_date='2026-11-30' AND check_type=4",Long.class,a.tenant()));
            assertEquals(2,fresh().queryForObject("SELECT COUNT(*) FROM daily_check_log WHERE merchant_id=? AND check_date='2026-12-01' AND check_type IN(1,3)",Integer.class,a.tenant()));
            ok(http("GET","/admin/report/check/progress",a.token(),null,null));
            var before=cursor(a.tenant());ok(http("POST","/admin/report/check/rerun",a.token(),Map.of("date","2026-11-30","checkTypes",List.of(4),"confirm",true),"Q12-manual-"+id()));assertEquals(before,cursor(a.tenant()));
            run(job,a.tenant());assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM daily_check_log WHERE merchant_id=? AND check_date='2026-11-30' AND check_type=4",Integer.class,a.tenant()));
            event("DAILY_YESTERDAY_MANUAL",Map.of("merchant",a.tenant(),"cursor",cursor(a.tenant()),"logs",logs(a.tenant())));
            long three=tenant("three-day",1);for(int i=3;i>0;i--)notify(three,LocalDate.of(2026,12,1).minusDays(i)+" 12:00:00",1);run(job,three);
            assertEquals(3,fresh().queryForObject("SELECT COUNT(*) FROM daily_check_log WHERE merchant_id=? AND check_type=4",Integer.class,three));assertEquals("2026-12-01",cursor(three).get("next_date").toString());
            long fifty=tenant("fifty-day",1);for(int i=50;i>0;i--)notify(fifty,LocalDate.of(2026,12,1).minusDays(i)+" 12:00:00",1);run(job,fifty);
            assertEquals(31,fresh().queryForObject("SELECT COUNT(*) FROM daily_check_log WHERE merchant_id=? AND check_type=4",Integer.class,fifty));assertEquals("2026-11-12",cursor(fifty).get("next_date").toString());event("DAILY_50_FIRST31",Map.of("merchant",fifty,"cursor",cursor(fifty),"logs",logs(fifty)));
            run(job,fifty);assertEquals(50,fresh().queryForObject("SELECT COUNT(*) FROM daily_check_log WHERE merchant_id=? AND check_type=4",Integer.class,fifty));assertEquals("2026-12-01",cursor(fifty).get("next_date").toString());
            event("DAILY_50_NEXT19",Map.of("merchant",fifty,"cursor",cursor(fifty),"logs",logs(fifty)));
            long tail=tenant("unresolved205",0);List<Long> ids=new ArrayList<>();for(int i=0;i<205;i++)ids.add(notify(tail,"2026-11-30 12:00:00",2));run(job,tail);
            assertEquals(ids.get(199),((Number)cursor(tail).get("unresolved_after_id")).longValue());event("UNRESOLVED_FIRST200",Map.of("merchant",tail,"cursor",cursor(tail),"logs",logs(tail)));
            run(job,tail);assertNull(cursor(tail).get("unresolved_after_id"));String detail=fresh().queryForObject("SELECT detail_json FROM daily_check_log WHERE merchant_id=? AND check_date='2026-11-30' AND check_type=4",String.class,tail);assertTrue(detail.contains(ids.get(204).toString()));event("UNRESOLVED_TAIL5",Map.of("merchant",tail,"cursor",cursor(tail),"logs",logs(tail)));
            long asset=tenant("expired-frozen",3);fresh().update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,frozen_principal,frozen_gift,status,updated_at) VALUES(?,?,?,500,0,100,0,1,'2026-11-30 00:00:00')",id(),asset,id());
            List<Long> many=new ArrayList<>();for(int i=0;i<105;i++)many.add(tenant("fair-"+i,1));
            long beforeCount=fresh().queryForObject("SELECT COUNT(*) FROM daily_check_notify_cursor",Long.class);TIME.value=Instant.parse("2026-12-01T04:00:01Z");job.run();
            long afterFirst=fresh().queryForObject("SELECT COUNT(*) FROM daily_check_notify_cursor",Long.class);assertTrue(afterFirst-beforeCount<=100);
            assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM daily_check_notify_cursor WHERE merchant_id=?",Integer.class,many.get(104)));TIME.value=Instant.parse("2026-12-01T04:00:02Z");job.run();
            assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM daily_check_notify_cursor WHERE merchant_id=?",Integer.class,many.get(104)));assertEquals("2026-12-01",cursor(asset).get("next_date").toString());
            assertEquals(1L,fresh().queryForObject("SELECT actual_amount FROM daily_check_log WHERE merchant_id=? AND check_type=3 AND check_date='2026-12-01'",Long.class,asset));
            event("FAIR_BATCH_AND_STOPPED_ASSETS",Map.of("firstBatchNewCursors",afterFirst-beforeCount,"lastTenant",many.get(104),"lastCursor",cursor(many.get(104)),"stoppedAssetTenant",asset,"stoppedLogs",logs(asset)));
            event("EXPLAIN",Map.of("countWindow",fresh().queryForList("EXPLAIN SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=? AND process_status=2 AND received_at>='2026-11-30' AND received_at<'2026-12-01'",tail),"tailPage",fresh().queryForList("EXPLAIN SELECT id,received_at FROM wxpay_notify_log WHERE merchant_id=? AND process_status=2 AND received_at<'2026-12-01' ORDER BY received_at,id LIMIT 200",tail)));
            save("checkpoint-daily",Map.of("result","PASS","scope","actual scheduled job entry and MySQL; three yesterday times; 3-day catchup; 50 days 31+19; manual no cursor advance; duplicate upsert; 105 tenants tail; 205 unresolved tail; stopped nonzero/frozen assets; EXPLAIN","restartAndFailedWindow","NOT-RUN"));
        }
    }
}
