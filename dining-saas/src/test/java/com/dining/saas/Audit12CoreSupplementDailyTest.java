package com.dining.saas;

import com.dining.saas.module.job.DailyCheckJob;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class Audit12CoreSupplementDailyTest extends Audit12CoreSupplementSupport {
    static final long FAULT=891201040001L,CONTROL=891201040002L,NEGATIVE=891201040003L;
    static long seed(long m,String name)throws Exception{tenant(m,name);long n=id();fresh().update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_type,raw_body,process_status,received_at) VALUES(?,?,1,'{}',1,'2026-11-30 12:00:00')",n,m);return n;}
    static void run(DailyCheckJob job,long m){TenantContext.runPerTenant(m,()->job.runTenant(LocalDate.of(2026,12,1)));}
    static Map<String,Object> cursor(long m){return fresh().queryForMap("SELECT * FROM daily_check_notify_cursor WHERE merchant_id=?",m);}
    static List<Map<String,Object>> window(long m){return fresh().queryForList("SELECT * FROM daily_check_log WHERE merchant_id=? AND check_date='2026-11-30' AND check_type=4",m);}
    @Test void dailyPositiveThenPostwriteRollback()throws Exception{
        try(var app=boot()){
            var job=app.getBean(DailyCheckJob.class);seed(CONTROL,"daily-control");run(job,CONTROL);assertEquals(1,window(CONTROL).size());assertEquals("2026-12-01",cursor(CONTROL).get("next_date").toString());event("AD004_POSITIVE_NEW_READ",Map.of("cursor",cursor(CONTROL),"window",window(CONTROL)));
            seed(FAULT,"daily-postwrite");run(job,FAULT);
            event("AD004_FAULT_NEW_READ",Map.of("cursor",cursor(FAULT),"window",window(FAULT)));
            assertTrue(Audit12CoreSupplementProbe.SQL.toString().contains("S12_AD004_CURSOR_AFTER_LOG"),"Must reach cursor SQL trigger after real log write");
            assertEquals(0,window(FAULT).size(),"Log upsert must roll back when later cursor write fails");
            assertEquals("2026-11-30",cursor(FAULT).get("next_date").toString());assertEquals("NOTIFY_WINDOW_FAILED",cursor(FAULT).get("last_error"));
            save("checkpoint-ad004-fault",Map.of("result","PASS","triggerReachedAfterRealLog",true,"freshWindowRows",0,"nextDate","2026-11-30","lastError","NOTIFY_WINDOW_FAILED"));
        }finally{ledger();}
    }
    @Test void dailyPostwriteNegativeControl()throws Exception{
        try(var app=boot()){
            seed(NEGATIVE,"daily-no-tx-negative");run(app.getBean(DailyCheckJob.class),NEGATIVE);
            event("AD004_NEGATIVE_NEW_READ",Map.of("cursor",cursor(NEGATIVE),"window",window(NEGATIVE)));
            assertTrue(Audit12CoreSupplementProbe.SQL.toString().contains("S12_AD004_CURSOR_AFTER_LOG"));
            assertEquals(0,window(NEGATIVE).size(),"Log upsert must roll back when later cursor write fails");
        }finally{ledger();}
    }
    @Test void dailyAfterFaultRemovalCompletesOriginalWindow()throws Exception{
        TENANTS.add(FAULT);try(var app=boot()){
            assertEquals("2026-11-30",cursor(FAULT).get("next_date").toString());assertEquals(0,window(FAULT).size());
            run(app.getBean(DailyCheckJob.class),FAULT);assertEquals("2026-12-01",cursor(FAULT).get("next_date").toString());assertEquals(1,window(FAULT).size());assertNull(cursor(FAULT).get("last_error"));
            event("AD004_RECOVERY_NEW_READ",Map.of("cursor",cursor(FAULT),"window",window(FAULT)));save("checkpoint-ad004-recovery",Map.of("result","PASS","sameTenant",FAULT,"rows",1));
        }finally{ledger();}
    }
    @Test void twoRealJobsCompeteForSameCursorWindow()throws Exception{
        ExecutorService old=Executors.newSingleThreadExecutor(r->new Thread(r,"S12-old")),newer=Executors.newSingleThreadExecutor(r->new Thread(r,"S12-new"));
        try(var app=boot()){
            var job=app.getBean(DailyCheckJob.class);long control=id();seed(control,"race-control");run(job,control);assertEquals(1,window(control).size());assertEquals("2026-12-01",cursor(control).get("next_date").toString());
            long m=id();seed(m,"race-window");Audit12CoreSupplementProbe.raceTenant=m;
            var first=old.submit(()->run(job,m));var second=newer.submit(()->run(job,m));
            assertTrue(Audit12CoreSupplementProbe.firstCalculated.await(15,TimeUnit.SECONDS));
            long n=id();fresh().update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_type,raw_body,process_status,received_at) VALUES(?,?,1,'{}',2,'2026-11-30 15:00:00')",n,m);
            Audit12CoreSupplementProbe.allowNewCount.countDown();assertTrue(Audit12CoreSupplementProbe.calculated.await(15,TimeUnit.SECONDS));
            var before=cursor(m);assertEquals("2026-11-30",before.get("next_date").toString());
            // Count results 0 and 1 already exist in the real JDBC result sets. Prevent unresolved refresh from hiding a stale coverage overwrite.
            fresh().update("UPDATE wxpay_notify_log SET process_status=1 WHERE id=? AND merchant_id=?",n,m);
            Audit12CoreSupplementProbe.releaseCalculations.countDown();assertTrue(Audit12CoreSupplementProbe.firstLock.await(15,TimeUnit.SECONDS));assertTrue(Audit12CoreSupplementProbe.secondEntered.await(15,TimeUnit.SECONDS));
            // Second JDBC SELECT FOR UPDATE cannot return while first holds the actual InnoDB row lock.
            Thread.sleep(150);assertFalse(first.isDone());assertFalse(second.isDone());
            var blocked=Thread.getAllStackTraces().entrySet().stream().filter(e->e.getKey().getName().equals("S12-old")).findFirst().orElseThrow();
            var stack=Arrays.stream(blocked.getValue()).map(Object::toString).toList();assertTrue(stack.stream().anyMatch(s->s.contains("com.mysql.cj")),"Old job must be inside actual MySQL driver while winner holds cursor lock");
            event("AD005_BEFORE_RELEASE",Map.of("cursor",cursor(m),"newJobHoldsRealCursorLock",true,"oldJobEnteredDriverSelectForUpdate",true,"oldJobStack",stack));
            Audit12CoreSupplementProbe.event("RACE_RELEASE_WINNER",Map.of("tenant",m));
            Audit12CoreSupplementProbe.releaseLock.countDown();first.get(20,TimeUnit.SECONDS);second.get(20,TimeUnit.SECONDS);
            var rows=window(m);var after=cursor(m);event("AD005_FINAL_NEW_READ",Map.of("before",before,"after",after,"window",rows));
            assertEquals(1,rows.size());assertEquals(1L,((Number)rows.get(0).get("actual_amount")).longValue(),"Old count=0 must not overwrite the new count=1 window");assertEquals("2026-12-01",after.get("next_date").toString());
            long coverageWrites=Audit12CoreSupplementProbe.SQL.stream().map(Object::toString).filter(s->s.contains("SQL_ENTER")&&s.contains("INSERT INTO daily_check_log")&&s.contains("2="+m)&&s.contains("4=4")).count();assertEquals(1,coverageWrites,"Only one successful winner may persist this coverage window");
            save("checkpoint-ad005",Map.of("result","PASS","tenant",m,"coverageWrites",coverageWrites,"beforeVersion",before.get("version"),"finalVersion",after.get("version"),"scope","two actual job executions; real MySQL lock blocking; one coverage write, nextDate advances one day"));
        }finally{Audit12CoreSupplementProbe.raceTenant=-1;Audit12CoreSupplementProbe.releaseCalculations.countDown();Audit12CoreSupplementProbe.releaseLock.countDown();Audit12CoreSupplementProbe.allowNewCount.countDown();old.shutdownNow();newer.shutdownNow();ledger();}
    }
}
