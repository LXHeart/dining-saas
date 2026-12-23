package com.dining.saas;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BizQaTableHttpTest extends BizQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void bootApp()throws Exception{app=start(Map.of("dining.opening.writer-w1c-enabled",true));}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("BIZ_STOP",Map.of("httpPort",port,"ownRecords","retained for audit","inFlight",false));}
 @Test void configurationOnlyPublicWriteAndNewRead()throws Exception{
  var f=fixture(app,"BIZ-OR01-minimal");var s=staff(f.cashier().tenant(),f.cashier().shop(),"only configuration","account:manage");
  assertTrue(app.getBean(com.dining.saas.module.merchant.service.OpeningTableWriterTx.class).enabled());
  long area=ok(http("POST","/admin/table-area",s.token(),Map.of("shopId",s.shop(),"name","QA区域"),null)).asLong();
  var created=ok(http("POST","/admin/table",s.token(),Map.of("shopId",s.shop(),"areaId",area,"tableNo","  QA-A01  ","seats",6),null));long table=created.path("tableId").asLong();
  assertEquals("QA-A01",created.path("tableNo").asText());
  var rows=ok(http("GET","/admin/table/config/list?shopId="+s.shop(),s.token(),null,null));
  var row=java.util.stream.StreamSupport.stream(rows.spliterator(),false).filter(x->x.path("tableId").asLong()==table).findFirst().orElseThrow();
  var keys=new HashSet<String>();row.fieldNames().forEachRemaining(keys::add);assertEquals(Set.of("tableId","shopId","areaId","tableNo","seats","status"),keys);
  assertEquals("QA-A01",row.path("tableNo").asText());assertEquals(6,row.path("seats").asInt());
  var sql=fresh().queryForMap("SELECT id,merchant_id,shop_id,area_id,table_no,seats,status FROM dining_table WHERE id=?",table);assertEquals("QA-A01",sql.get("table_no"));
  event("OR01_FIRST_COMMIT_NEW_READ",Map.of("admin",s.user(),"area",area,"table",table,"sql",sql,"writerFrozenPlan","enabled writer compares exact normalized projection before commit"));
 }
}
