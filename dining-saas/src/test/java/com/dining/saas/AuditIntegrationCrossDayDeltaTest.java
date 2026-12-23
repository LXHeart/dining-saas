package com.dining.saas;
import com.dining.saas.module.report.mapper.*;
import com.dining.saas.module.platform.mapper.PlatformStatsMapper;
import com.dining.saas.module.stored.mapper.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import java.security.*;import java.time.*;import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.AuditIntegrationFinanceTest.*;
import static com.dining.saas.AuditIntegrationDeltaSupport.*;
class AuditIntegrationCrossDayDeltaTest {
 @Test void twoSuccessfulStoredSegmentsKeepOwnDatesParentMaximumAndReportObservation()throws Exception{
  var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();var gateway=AuditIntegrationR2Support.server();var p=AuditIntegrationAccessTest.config(true);p.put("dining.pay.wxpay-host","http://127.0.0.1:"+gateway.getAddress().getPort());
  try(var ctx=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-delta-dates",p))).run()){
   app=ctx;port=((ServletWebServerApplicationContext)ctx).getWebServer().getPort();seed();var j=fresh();j.update("UPDATE stored_account SET balance=0,gift_balance=0 WHERE id=?",AC);recharge(100,T+30);recharge(200,T+31);String no=stored(300,UUID.randomUUID().toString());String earlier="2026-11-28T23:59:30+08:00",later="2026-11-29T00:01:30+08:00";
   assertEquals(200,notifyAt(no+"-2",200,later).statusCode());assertEquals(0,j.queryForObject("SELECT status FROM stored_refund_order WHERE refund_no=?",Integer.class,no));assertNull(j.queryForObject("SELECT refunded_at FROM stored_refund_order WHERE refund_no=?",LocalDateTime.class,no));assertEquals(200,notifyAt(no+"-1",100,earlier).statusCode());
   var segments=j.queryForList("SELECT seq,amount,status,channel_confirmed_at,channel_result_json FROM stored_refund_segment WHERE merchant_id=? AND refund_no=? ORDER BY seq",T,no);assertEquals(LocalDateTime.of(2026,11,28,23,59,30),segments.get(0).get("channel_confirmed_at"));assertEquals(LocalDateTime.of(2026,11,29,0,1,30),segments.get(1).get("channel_confirmed_at"));assertEquals(1,j.queryForObject("SELECT status FROM stored_refund_order WHERE refund_no=?",Integer.class,no));assertEquals(LocalDateTime.of(2026,11,29,0,1,30),j.queryForObject("SELECT refunded_at FROM stored_refund_order WHERE refund_no=?",LocalDateTime.class,no));assertEquals(300,j.queryForObject("SELECT SUM(refunded_amount) FROM stored_recharge_order WHERE merchant_id=?",Integer.class,T));
   var done=AuditIntegrationExtraFinanceTest.segmentState(no);assertEquals(200,notifyAt(no+"-1",100,earlier).statusCode());assertEquals(200,notifyAt(no+"-2",200,later).statusCode());assertEquals(done,AuditIntegrationExtraFinanceTest.segmentState(no));assertEquals(segments,j.queryForList("SELECT seq,amount,status,channel_confirmed_at,channel_result_json FROM stored_refund_segment WHERE merchant_id=? AND refund_no=? ORDER BY seq",T,no));ev("DELTA_TWO_SUCCESS_OWN_TIMES_PARENT_MAX_DUPLICATE",Map.of("segments",segments,"financialState",done));
   admin();var scope=new ReportScope(T,new ShopScope(ShopScope.Mode.ALL,Set.of(),0),U,0,TokenType.ADMIN);var windows=new ArrayList<Object>();for(int day:List.of(28,29)){var from=LocalDateTime.of(2026,11,day,0,0);var to=from.plusDays(1);long expect=day==28?100:200;Long actual=j.queryForObject("SELECT COALESCE(SUM(amount),0) FROM stored_refund_segment WHERE merchant_id=? AND status=1 AND channel_confirmed_at>=? AND channel_confirmed_at<?",Long.class,T,from,to);assertEquals(expect,actual);var merchant=ctx.getBean(AdminReportMapper.class).dayOrderStat(from,to,scope);var platform=ctx.getBean(PlatformStatsMapper.class).gmvBetween(from,to,T);var refund=ctx.getBean(DailySettleMapper.class).refundStat(from,to,scope);windows.add(Map.of("day",day,"storedSegmentSqlCashOut",actual,"merchantOrderNet",merchant.getPayAmount(),"platformOrderNet",platform.getGmv(),"dailyOrderRefund",refund.getRefundAmount()));}
   ev("DELTA_REPORT_SCOPE_OBSERVATION_NOT_ACCEPTANCE",windows);AuditIntegrationAccessTest.save("delta-dates-result",Map.of("result","PASS_TIMES_REPORT_SCOPE_PENDING","tenant",T,"storedRefund",no,"windows",windows,"checks",List.of("two actual signed SUCCESS dates100/200","later success arrives first and parent remains pending","parent max only when both success","each segment JSON and dates unchanged on duplicates","actual mapper report outputs observed but GMV versus stored liability cashflow scope requires contract ruling")));
  }finally{UserContext.clear();TenantContext.clear();gateway.stop(0);ev("DELTA_DATES_STOP",Map.of("retained",true));}
 }
}
