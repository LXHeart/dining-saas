package com.dining.saas;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class Audit12CoreIntegrationShiftTest extends Audit12CoreIntegrationSupport {
    @Test void legitimateAllAndSetCannotWriteOrReplayOldHandover()throws Exception{
        try(var app=boot()){
            for(String scope:List.of("ALL","SET")){
                var a=actor("shift-"+scope,scope);var j=fresh();String key="Q12-old-shift-"+id();String full="shift:handover:"+a.tenant()+":"+key;
                var body=Map.of("shopId",a.shop(),"remark","Audit12 closed handover");
                j.update("INSERT INTO idempotent_record(id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES(?,?,?,'shift:handover',?,'',DATE_ADD(NOW(),INTERVAL 1 DAY))",id(),full,a.tenant(),"{\"code\":0,\"msg\":\"ok\",\"data\":{\"remark\":\"Audit12 old success\"}}");
                long secondShop=id();j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'Audit12 historical second shop',1)",secondShop,a.tenant());
                for(long shop:List.of(a.shop(),secondShop)){
                    long order=id();j.update("INSERT INTO `order`(id,merchant_id,shop_id,order_no,status,origin_amount,wxpay_amount,pay_amount,created_by,paid_at) VALUES(?,?,?,?,3,10000,10000,10000,?,'2026-11-30 12:00:00')",order,a.tenant(),shop,"Q12"+order,a.user());
                    j.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,status,paid_at) VALUES(?,?,?,1,10000,1,'2026-11-30 12:00:00')",id(),a.tenant(),order);
                }
                j.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,after_json,created_at,updated_at) VALUES(?,?,?,'shift','handover','admin_user',?,?,'2026-11-29 18:00:00','2026-11-29 18:00:00')",id(),a.tenant(),a.user(),a.user(),"{\"from\":\"2026-11-29T08:00:00\",\"to\":\"2026-11-29T18:00:00\",\"incomeTotal\":20000}");
                var before=j.queryForList("SELECT id,user_id,module,action,target_type,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? ORDER BY id",a.tenant());
                var receipts=j.queryForList("SELECT * FROM idempotent_record WHERE merchant_id=?",a.tenant());
                var paid=j.queryForList("SELECT * FROM order_payment WHERE merchant_id=?",a.tenant());
                assertEquals(2,paid.size());
                var cursor=j.queryForList("SELECT * FROM daily_check_notify_cursor WHERE merchant_id=?",a.tenant());
                var daily=ok(http("GET","/admin/daily-settle?date=2026-11-30&shopId="+a.shop(),a.token(),null,null));assertEquals(10000,daily.path("byChannel").path("wxpay").asLong());
                for(String k:List.of(key,key+"-new")){
                    var result=http("POST","/admin/shift/handover",a.token(),body,k);assertEquals(3000,result.path("code").asInt(),result.toString());assertTrue(result.path("msg").asText().contains("暂未开放"));
                }
                assertEquals(before,j.queryForList("SELECT id,user_id,module,action,target_type,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? ORDER BY id",a.tenant()));
                assertEquals(receipts,j.queryForList("SELECT * FROM idempotent_record WHERE merchant_id=?",a.tenant()));assertEquals(paid,j.queryForList("SELECT * FROM order_payment WHERE merchant_id=?",a.tenant()));assertEquals(cursor,j.queryForList("SELECT * FROM daily_check_notify_cursor WHERE merchant_id=?",a.tenant()));
                event("SHIFT_UNCHANGED_FRESH_SQL",Map.of("scope",scope,"merchant",a.tenant(),"logs",before,"receipts",receipts,"paid",paid,"cursor",cursor));
                j.update("UPDATE admin_user SET status=0,token_version=token_version+1 WHERE id=?",a.user());
                j.update("UPDATE merchant SET status=3,expire_at='2026-11-30 00:00:00' WHERE id=?",a.tenant());
                long notification=id();j.update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_type,raw_body,process_status,received_at) VALUES(?,?,1,'{}',2,'2026-11-30 12:00:00')",notification,a.tenant());
                com.dining.saas.tenant.TenantContext.runPerTenant(a.tenant(),()->app.getBean(com.dining.saas.module.job.DailyCheckJob.class).runTenant(java.time.LocalDate.of(2026,12,1)));
                assertEquals(1L,j.queryForObject("SELECT actual_amount FROM daily_check_log WHERE merchant_id=? AND check_type=4 AND check_date='2026-11-30'",Long.class,a.tenant()));
                assertEquals(2001,http("GET","/admin/daily-settle?date=2026-11-30&shopId="+a.shop(),a.token(),null,null).path("code").asInt());
                event("AFTERCARE_NO_REACTIVATION",Map.of("merchant",a.tenant(),"admin",j.queryForMap("SELECT id,status,token_version FROM admin_user WHERE id=?",a.user()),"source",notification,"logs",j.queryForList("SELECT check_type,check_date,actual_amount FROM daily_check_log WHERE merchant_id=?",a.tenant())));
            }
            save("checkpoint-shift",Map.of("result","PASS","scope","ALL and SET true JWT/permissions; daily report positive; legacy receipt/new key rejected with SQL unchanged"));
        }
    }
}
