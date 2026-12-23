package com.dining.saas;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class BizQaDailyHttpTest extends BizQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void bootApp()throws Exception{app=start(Map.of());}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("BIZ_DAILY_STOP",Map.of("httpPort",port,"inFlight",false));}
 @Test void unitsAndAllSetNoneUseActualHttpAndScopedRows()throws Exception{
  var f=fixture(app,"BIZ-PF01");long tenant=f.cashier().tenant(),shop=f.cashier().shop();
  var all=scoped(tenant,shop,"ALL","report:view");var set=staff(tenant,shop,"report SET","report:view");var none=scoped(tenant,shop,"NONE","report:view");String day="2026-12-03";
  for(int type=1;type<=4;type++)fresh().update("INSERT INTO daily_check_log(id,merchant_id,check_date,check_type,actual_amount,diff_amount,status) VALUES(?,?,?,?,?,?,0)",id(),tenant,day,type,type+3,type+10);
  var foreign=fixture(app,"BIZ-PF-foreign");fresh().update("INSERT INTO daily_check_log(id,merchant_id,check_date,check_type,actual_amount,diff_amount,status) VALUES(?,?,?,4,987654,0,0)",id(),foreign.cashier().tenant(),day);
  String path="/admin/daily-settle?date="+day;var report=ok(http("GET",path,all.token(),null,null));String check=report.path("checkResult").asText();
  assertTrue(check.contains("储值总分差异 11 分"),check);assertTrue(check.contains("积分总分差异 12 积分"),check);assertTrue(check.contains("冻结悬挂账户 6 个"),check);assertTrue(check.contains("微信支付通知失败 7 条"),check);assertFalse(check.contains("987654"));assertTrue(report.path("restrictedMetrics").isEmpty());
  for(var staff:List.of(set,none)){
   var limited=ok(http("GET",path,staff.token(),null,null));assertEquals("OK",limited.path("checkResult").asText());assertEquals("TENANT_DAILY_CHECK",limited.path("restrictedMetrics").get(0).asText());assertEquals(0,limited.path("orderCount").asLong());
  }
  var narrowed=ok(http("GET",path+"&shopId="+shop,all.token(),null,null));assertEquals("OK",narrowed.path("checkResult").asText());assertFalse(narrowed.path("restrictedMetrics").isEmpty());
  denied(http("GET",path,f.cashier().token(),null,null));
  event("PF_B01_SQL",fresh().queryForList("SELECT id,merchant_id,check_date,check_type,actual_amount,diff_amount,status FROM daily_check_log WHERE merchant_id=? ORDER BY check_type",tenant));
 }
}
