package com.dining.saas;

import com.dining.saas.config.ProductionDatabaseTls;
import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.module.pay.gateway.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Independent Clock boundary only; no replacement of business/auth/transaction/persistence. */
class BizQaArchSupport extends BizQaSupport {
 static final ProbeClock CLOCK=new ProbeClock();
 static final class ProbeClock extends Clock {
  volatile Instant fixed=Instant.parse("2026-12-03T16:30:00Z");
  final List<String> reads=Collections.synchronizedList(new ArrayList<>());
  public ZoneId getZone(){return ZoneOffset.UTC;}
  public Clock withZone(ZoneId zone){
   return new Clock(){public ZoneId getZone(){return zone;}public Clock withZone(ZoneId z){return ProbeClock.this.withZone(z);}public Instant instant(){return ProbeClock.this.instant();}};
  }
  public Instant instant(){
   var trace=StackWalker.getInstance().walk(s->s.filter(f->f.getClassName().startsWith("com.dining.saas.")&&!f.getClassName().startsWith(BizQaArchSupport.class.getName())).limit(6).map(f->f.getClassName()+"#"+f.getMethodName()).toList());
   reads.add(String.join(" > ",trace));return fixed;
  }
  void reset(String instant){fixed=Instant.parse(instant);reads.clear();}
  List<String> dateReads(String consumer){synchronized(reads){return reads.stream().filter(x->x.contains("BusinessDate#today")&&x.contains(consumer)).toList();}}
 }
 @TestConfiguration(proxyBeanMethods=false) static class QaClockConfig {@Bean @Primary Clock bizQaClock(){return CLOCK;}}
 static ConfigurableApplicationContext startArch()throws Exception {
  assertEquals(3471,OpeningProductionTestSupport.expectedPort());assertEquals("audit_biz_20261204",OpeningProductionTestSupport.expectedSchema());
  var p=config();byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);p.put("dining.order.quote-signing-key",Base64.getEncoder().encodeToString(key));p.put("dining.pay.wxpay-host","http://127.0.0.1:1");
  var app=new SpringApplicationBuilder(DiningSaasApplication.class,QaClockConfig.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("biz-qa-architecture-3471",p))).run();
  port=((ServletWebServerApplicationContext)app).getWebServer().getPort();assertInstanceOf(HttpWxPayGateway.class,app.getBean(WxPayGateway.class));
  try(var c=app.getBean(DataSource.class).getConnection()){ProductionDatabaseTls.verify(c,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
  var identity=fresh().queryForMap("SELECT @@server_uuid uuid,@@port port,@@datadir datadir,DATABASE() db,CURRENT_USER() account,@@session.time_zone session_zone");
  assertEquals(3471,number(identity,"port"));assertEquals(OpeningProductionTestSupport.expectedUuid(),identity.get("uuid"));assertEquals("audit_biz_20261204",identity.get("db"));
  for(Class<?> type:List.of(com.dining.saas.module.dish.controller.SkuController.class,com.dining.saas.module.order.service.OrderService.class,com.dining.saas.module.order.service.SkuStockOccupationService.class)){Object target=AopTestUtils.getUltimateTargetObject(app.getBean(type));assertSame(CLOCK,ReflectionTestUtils.getField(target,"businessClock"));}
  assertSame(CLOCK,app.getBean(Clock.class));
  event("ARCH_BOOT",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"profile","prod","identity",identity,"tls","VERIFY_IDENTITY","jvmZone",ZoneId.systemDefault().toString(),"fixedInstant",CLOCK.fixed.toString(),"clockZone",CLOCK.getZone().toString(),"productionConsumersSamePrimaryClock",List.of("SkuController","OrderService","SkuStockOccupationService"),"boundary","Clock test-only; real domain/auth/HTTP/SQL; synthetic fixtures; jobs off"));return app;
 }
 static void dateConsumed(String consumer)throws Exception {var reads=CLOCK.dateReads(consumer);assertFalse(reads.isEmpty(),"actual consumer must use injected Clock: "+consumer);event("CLOCK_CONSUMER",Map.of("consumer",consumer,"fixedInstant",CLOCK.fixed.toString(),"jvmZone",ZoneId.systemDefault().toString(),"dateReads",reads));}
 static List<Map<String,Object>> stockSql(long tenant){return fresh().queryForList("SELECT sku_id,CAST(stock_date AS CHAR) stock_date,total_qty,sold_qty,version FROM sku_stock WHERE merchant_id=? ORDER BY sku_id,stock_date",tenant);}
 static List<Map<String,Object>> occupationSql(long tenant){return fresh().queryForList("SELECT order_id,sku_id,CAST(stock_date AS CHAR) stock_date,qty,refunded_qty,release_target_qty FROM order_sku_occupation WHERE merchant_id=? ORDER BY order_id,sku_id",tenant);}
}
