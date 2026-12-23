package com.dining.saas;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BizQaTableDefaultHttpTest extends BizQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void bootApp()throws Exception{app=start(Map.of());assertFalse(app.getBean(com.dining.saas.module.merchant.service.OpeningTableWriterTx.class).enabled());}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("BIZ_OR01_DEFAULT_STOP",Map.of("httpPort",port,"inFlight",false));}
 static long emptyShop(long tenant,String label)throws Exception{
  long shop=id();fresh().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,?,1)",shop,tenant,label);FixtureShopOpening.created(fresh(),tenant,shop,id());event("OR01_EMPTY_SHOP_FIXTURE",Map.of("merchant",tenant,"shop",shop,"initialTableCount",fresh().queryForObject("SELECT COUNT(*) FROM dining_table WHERE shop_id=?",Integer.class,shop)));return shop;
 }
 static JsonNode list(Staff s,long shop)throws Exception{var rows=ok(http("GET","/admin/table/config/list?shopId="+shop,s.token(),null,null));BizQaTableResumeHttpTest.whitelistSorted(rows);return rows;}
 static JsonNode row(Staff s,long table)throws Exception{return java.util.stream.StreamSupport.stream(list(s,s.shop()).spliterator(),false).filter(x->x.path("tableId").asLong()==table).findFirst().orElseThrow();}
 static Map<String,Object> sql(long table){return fresh().queryForMap("SELECT id,merchant_id,shop_id,area_id,table_no,seats,status,qr_token,session_id FROM dining_table WHERE id=?",table);}
 @Test void defaultWriterEmptyShopCreateEditAndRejectedInputsAreAtomic()throws Exception{
  var f=fixture(app,"OR01-default-writer");long tenant=f.cashier().tenant(),shop=emptyShop(tenant,"OR01 empty A1");var s=staff(tenant,shop,"only configuration","account:manage");
  assertTrue(list(s,shop).isEmpty());long area=ok(http("POST","/admin/table-area",s.token(),Map.of("shopId",shop,"name","默认分支区域"),null)).asLong();
  assertTrue(ok(http("GET","/admin/table-area/list?shopId="+shop,s.token(),null,null)).toString().contains(Long.toString(area)));
  long table=ok(http("POST","/admin/table",s.token(),Map.of("shopId",shop,"areaId",area,"tableNo","  DEF-A01  ","seats",4),null)).path("tableId").asLong();
  assertEquals("DEF-A01",row(s,table).path("tableNo").asText());var before=sql(table);assertEquals("DEF-A01",before.get("table_no"));assertEquals(4,number(before,"seats"));
  event("OR01_DEFAULT_CREATE_NEW_READ",Map.of("table",table,"area",area,"sql",before,"writerEnabled",false));
  ok(http("PUT","/admin/table/"+table,s.token(),Map.of("shopId",shop,"areaId",area,"tableNo","  DEF-A02  ","seats",8,"qrToken","forged","status",3,"sessionId",123,"merchantId",123),null));
  var after=sql(table);assertEquals("DEF-A02",after.get("table_no"));assertEquals(8,number(after,"seats"));assertEquals(tenant,number(after,"merchant_id"));assertEquals(0,number(after,"status"));assertEquals(before.get("qr_token"),after.get("qr_token"));assertNull(after.get("session_id"));assertEquals("DEF-A02",row(s,table).path("tableNo").asText());assertEquals(8,row(s,table).path("seats").asInt());
  for(var input:List.of(Map.of("tableNo","   "),Map.of("seats",0),Map.of("seats",-1),Map.of("seats",2.5))){rejected(http("PUT","/admin/table/"+table,s.token(),input,null));assertEquals(after,sql(table));}
  for(var input:List.of(Map.of("shopId",shop,"tableNo","  "),Map.of("shopId",shop,"tableNo","BAD-ZERO","seats",0),Map.of("shopId",shop,"tableNo","BAD-DECIMAL","seats",1.5)))rejected(http("POST","/admin/table",s.token(),input,null));
  assertEquals(1,list(s,shop).size());
  denied(http("GET","/admin/table/list?shopId="+shop,s.token(),null,null));denied(http("POST","/admin/table/open",s.token(),Map.of("tableId",table,"peopleCount",2),"denied-open-"+id()));
  String realOrder=staffOrder(f);denied(http("POST","/admin/refund/prepare",s.token(),Map.of("orderNo",realOrder,"reason","configuration has no refund"),"denied-refund-"+id()));
  assertEquals(after,sql(table));assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM dining_session WHERE table_id=?",Integer.class,table));assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Integer.class,tenant));
  event("OR01_DEFAULT_EDIT_AND_REFUSALS_SQL",Map.of("table",table,"sql",after,"orderUntouched",order(realOrder),"newTableCount",list(s,shop).size()));
 }
 @Test void numbersAreasScopesAndOperationsOnlyRemainSeparated()throws Exception{
  var f=fixture(app,"OR01-boundaries");long tenant=f.cashier().tenant(),a=emptyShop(tenant,"OR01 A1"),b=emptyShop(tenant,"OR01 A2");var ca=staff(tenant,a,"config A1","account:manage");var cb=staff(tenant,b,"config A2","account:manage");var op=staff(tenant,a,"operate only","table:operate");
  long areaA=ok(http("POST","/admin/table-area",ca.token(),Map.of("shopId",a,"name","A1区域"),null)).asLong();long areaB=ok(http("POST","/admin/table-area",cb.token(),Map.of("shopId",b,"name","A2区域"),null)).asLong();
  long tableA=ok(http("POST","/admin/table",ca.token(),Map.of("shopId",a,"areaId",areaA,"tableNo","A01","seats",4),null)).path("tableId").asLong();
  // Owned disabled fixture only; enable/disable feature OR02 is not under test.
  fresh().update("UPDATE dining_table SET status=3 WHERE id=? AND merchant_id=?",tableA,tenant);assertEquals(3,row(ca,tableA).path("status").asInt());
  var duplicate=http("POST","/admin/table",ca.token(),Map.of("shopId",a,"areaId",areaA,"tableNo"," A01 ","seats",2),null);rejected(duplicate);assertTrue(duplicate.path("msg").asText().contains("桌号已存在"),duplicate.toString());
  long tableB=ok(http("POST","/admin/table",cb.token(),Map.of("shopId",b,"areaId",areaB,"tableNo"," A01 ","seats",2),null)).path("tableId").asLong();assertEquals("A01",row(cb,tableB).path("tableNo").asText());
  var priorA=sql(tableA);var priorB=sql(tableB);
  denied(http("POST","/admin/table",ca.token(),Map.of("shopId",a,"areaId",areaB,"tableNo","CROSS-AREA"),null));denied(http("PUT","/admin/table/"+tableA,ca.token(),Map.of("areaId",areaB,"tableNo","BAD"),null));
  denied(http("PUT","/admin/table/"+tableA,ca.token(),Map.of("shopId",b,"tableNo","BAD"),null));
  denied(http("GET","/admin/table/config/list?shopId="+b,ca.token(),null,null));denied(http("GET","/admin/table-area/list?shopId="+b,ca.token(),null,null));denied(http("PUT","/admin/table/"+tableB,ca.token(),Map.of("tableNo","BAD"),null));
  ok(http("GET","/admin/table/list?shopId="+a,op.token(),null,null));
  denied(http("GET","/admin/table/config/list?shopId="+a,op.token(),null,null));denied(http("GET","/admin/table-area/list?shopId="+a,op.token(),null,null));
  denied(http("POST","/admin/table-area",op.token(),Map.of("shopId",a,"name","DENIED"),null));denied(http("POST","/admin/table",op.token(),Map.of("shopId",a,"tableNo","DENIED"),null));denied(http("PUT","/admin/table/"+tableA,op.token(),Map.of("tableNo","BAD"),null));
  var none=scoped(tenant,a,"NONE","account:manage");denied(http("GET","/admin/table/config/list?shopId="+a,none.token(),null,null));rejected(http("GET","/admin/table/config/list",ca.token(),null,null));
  var foreign=fixture(app,"OR01-foreign");var fc=staff(foreign.cashier().tenant(),foreign.cashier().shop(),"foreign configuration","account:manage");list(fc,fc.shop());denied(http("GET","/admin/table/config/list?shopId="+a,fc.token(),null,null));var hidden=http("PUT","/admin/table/"+tableA,fc.token(),Map.of("tableNo","BAD"),null);assertEquals(3000,hidden.path("code").asInt());assertEquals("桌台不存在",hidden.path("msg").asText());
  assertEquals(priorA,sql(tableA));assertEquals(priorB,sql(tableB));assertEquals(1,list(ca,a).size());assertEquals(1,list(cb,b).size());
  // Current permission is re-read even when the token still carries its original grant.
  fresh().update("DELETE FROM admin_role_permission WHERE role_id=?",ca.role());denied(http("GET","/admin/table/config/list?shopId="+a,ca.token(),null,null));
  event("OR01_BOUNDARIES_COMMITTED_SQL",Map.of("shopA",a,"shopB",b,"tableA",priorA,"tableB",priorB,"areas",fresh().queryForList("SELECT id,merchant_id,shop_id,name FROM table_area WHERE shop_id IN (?,?) ORDER BY id",a,b),"configUserARevoked",ca.user()));
 }
 static Staff relog(long tenant,long shop,long user,long role)throws Exception{
  String password=UUID.randomUUID()+"Aa!";fresh().update("UPDATE admin_user SET password_hash=? WHERE id=? AND merchant_id=?",new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password),user,tenant);
  String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","OQ"+tenant,"username","oq"+user,"password",password),null)).path("token").asText();return new Staff(tenant,user,shop,role,token);
 }
 @Test void resumeExistingBoundaryObjectsAfterExpectedConcealmentCode()throws Exception{
  long tenant=9260707015001L,a=9260707015028L,b=9260707015030L,tableA=122322326513479680L,tableB=122322327234899968L;
  var ca=relog(tenant,a,9260707015032L,9260707015033L);var cb=relog(tenant,b,9260707015037L,9260707015038L);var fc=relog(9260707015052L,9260707015053L,9260707015079L,9260707015080L);
  var priorA=sql(tableA);var priorB=sql(tableB);assertEquals("A01",priorA.get("table_no"));assertEquals(3,number(priorA,"status"));assertEquals("A01",priorB.get("table_no"));assertEquals(0,number(priorB,"status"));
  var hidden=http("PUT","/admin/table/"+tableA,fc.token(),Map.of("tableNo","BAD"),null);assertEquals(3000,hidden.path("code").asInt());assertEquals("桌台不存在",hidden.path("msg").asText());
  assertEquals(priorA,sql(tableA));assertEquals(priorB,sql(tableB));assertEquals(1,list(ca,a).size());assertEquals(1,list(cb,b).size());
  fresh().update("DELETE FROM admin_role_permission WHERE role_id=?",ca.role());denied(http("GET","/admin/table/config/list?shopId="+a,ca.token(),null,null));
  assertEquals(priorA,sql(tableA));assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM dining_table WHERE merchant_id=? AND table_no IN ('BAD','DENIED','CROSS-AREA')",Integer.class,tenant));
  event("OR01_BOUNDARY_RESUME_PASS",Map.of("tableA",priorA,"tableB",priorB,"configUserARevoked",ca.user(),"methodCorrection","cross-tenant concealment is code3000/table missing; original requirement is refusal/no write, not mandatory2003","originalRun","default-table-http-01"));
 }
}
