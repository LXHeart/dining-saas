package com.dining.saas;
import com.dining.saas.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class AuditIntegrationRefreshTest {
 @Test void validSameActorPlanRefreshMustReachQuery()throws Exception{
  var p=AuditIntegrationAccessTest.config(true);
  try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-minimal-refresh",p))).run()){
   AuditIntegrationAccessTest.port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var j=AuditIntegrationAccessTest.fresh();long tenant=8829120601L,actor=8829120608L;
   var plan=j.queryForMap("SELECT refund_no,merchant_id,actor_id,actor_type,request_snapshot,execution_phase,status,refunded_at FROM refund_order WHERE merchant_id=? ORDER BY id DESC LIMIT 1",tenant);
   assertEquals(actor,((Number)plan.get("actor_id")).longValue());assertEquals("admin",plan.get("actor_type"));
   var before=j.queryForList("SELECT r.refund_no,r.status,r.channel_status,r.channel_result_json,r.refunded_at,a.balance,a.gift_balance FROM refund_order r JOIN stored_account a ON r.merchant_id=a.merchant_id WHERE r.merchant_id=? ORDER BY r.id",tenant);
   String token=app.getBean(JwtUtil.class).generate(actor,TokenType.ADMIN,tenant,true,Set.of("order:refund"),false,30,0);
   var response=AuditIntegrationAccessTest.http("POST","/admin/refund/"+plan.get("refund_no")+"/refresh",token,null);
   var after=j.queryForList("SELECT r.refund_no,r.status,r.channel_status,r.channel_result_json,r.refunded_at,a.balance,a.gift_balance FROM refund_order r JOIN stored_account a ON r.merchant_id=a.merchant_id WHERE r.merchant_id=? ORDER BY r.id",tenant);
   AuditIntegrationAccessTest.save("refresh-minimal",Map.of("plan",plan,"liveActor",j.queryForMap("SELECT id,merchant_id,status,token_version,scope_mode,is_super FROM admin_user WHERE id=?",actor),"response",response,"before",before,"after",after,"fundsUnchanged",before.equals(after)));
   assertEquals(before,after);assertEquals(0,response.path("code").asInt(),"Legitimate ALL same-actor HTTP refresh must query original refund");
  }
 }
}
