package com.dining.saas;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class OptQaWriterOnHttpIntegrationTest extends OptQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void startApp()throws Exception{app=start(Map.of("dining.opening.writer-w1a-enabled",true,"dining.opening.writer-w2-enabled",true));}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("WRITER_ON_STOP",Map.of("httpPort",port,"retainedDatabase",true));}
 @Test void writerOnStatusHasSameCurrentAuthorityGate()throws Exception{
  assertTrue(app.getBean(com.dining.saas.module.merchant.service.OpeningOnboardingTx.class).serviceEnabled());
  long m=OptQaPlatformHttpIntegrationTest.merchant();FixtureEntitlements.active(fresh(),m);
  var p=OptQaPlatformHttpIntegrationTest.platform(false,"merchant:disable");
  ok(http("POST","/platform/merchant/"+m+"/disable",p.token(),Map.of("reason","QA writer-on disable"),null));assertEquals(0,fresh().queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,m));
  ok(http("POST","/platform/merchant/"+m+"/enable",p.token(),Map.of(),null));assertEquals(1,fresh().queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,m));
  fresh().update("DELETE FROM platform_role_permission WHERE role_id=?",p.role());assertEquals(2003,http("POST","/platform/merchant/"+m+"/disable",p.token(),Map.of("reason","revoked writer-on"),null).path("code").asInt());assertEquals(1,fresh().queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,m));
  event("WRITER_ON_STATUS_SQL",Map.of("merchant",fresh().queryForMap("SELECT id,status FROM merchant WHERE id=?",m),"audit",fresh().queryForList("SELECT action,target_id FROM platform_operation_log WHERE merchant_id=?",m)));
 }
}
