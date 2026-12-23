package com.dining.saas;

import com.dining.saas.config.ProductionDatabaseTls;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.module.pay.gateway.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Own 3471 startup; inherited fixture helpers contain no old environment connection. */
class BizQaSupport extends OptQaSupport {
 static ConfigurableApplicationContext start(Map<String,Object> extra)throws Exception {
  assertEquals(3471,OpeningProductionTestSupport.expectedPort());
  assertEquals("audit_biz_20261204",OpeningProductionTestSupport.expectedSchema());
  TIME.value=Instant.now();var p=config();byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);
  p.put("dining.order.quote-signing-key",Base64.getEncoder().encodeToString(key));
  p.put("dining.pay.wxpay-host","http://127.0.0.1:1");p.putAll(extra);
  var app=new SpringApplicationBuilder(DiningSaasApplication.class,ControlledTime.class).profiles("prod")
   .initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("biz-qa-owned-3471",p))).run();
  port=((ServletWebServerApplicationContext)app).getWebServer().getPort();
  assertInstanceOf(HttpWxPayGateway.class,app.getBean(WxPayGateway.class));
  try(var c=app.getBean(DataSource.class).getConnection()){ProductionDatabaseTls.verify(c,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
  var identity=fresh().queryForMap("SELECT @@server_uuid uuid,@@port port,@@datadir datadir,DATABASE() db,CURRENT_USER() account,@@transaction_isolation isolation_level");
  assertEquals(3471,((Number)identity.get("port")).intValue());assertEquals(OpeningProductionTestSupport.expectedUuid(),identity.get("uuid"));
  assertEquals("audit_biz_20261204",identity.get("db"));
  event("BIZ_BOOT",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"profile","prod","identity",identity,"tls","VERIFY_IDENTITY actual connection","jobs",false,"boundary","synthetic owned fixtures; loopback payment only; no WeChat login/payment","tableWriterEnabled",app.getBean(OpeningTableWriterTx.class).enabled()));
  return app;
 }
 static void denied(com.fasterxml.jackson.databind.JsonNode result){assertEquals(2003,result.path("code").asInt(),result.toString());}
 static Staff scoped(long tenant,long shop,String mode,String... permissions)throws Exception{
  var staff=staff(tenant,shop,"BIZ "+mode,permissions);fresh().update("UPDATE admin_user SET scope_mode=? WHERE id=?",mode,staff.user());return staff;
 }
 static com.fasterxml.jackson.databind.JsonNode miniUnpaid(Fixture f,List<Map<String,Object>> lines,String remark)throws Exception{
  var body=new LinkedHashMap<String,Object>();body.put("sessionNo",f.sessionNo());body.put("items",lines);body.put("usePoint",0);body.put("useStored",false);body.put("remark",remark);
  String key="biz-"+UUID.randomUUID();var preview=ok(http("POST","/mini/order/preview",f.memberToken(),body,key));body.put("quoteProof",preview.path("quote").path("proof").asText());
  return ok(http("POST","/mini/order/create",f.memberToken(),body,key));
 }
}
