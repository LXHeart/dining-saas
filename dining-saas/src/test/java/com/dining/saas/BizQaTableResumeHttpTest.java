package com.dining.saas;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BizQaTableResumeHttpTest extends BizQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void bootApp()throws Exception{app=start(Map.of("dining.opening.writer-w1c-enabled",true));}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("BIZ_OR01_RESUME_STOP",Map.of("httpPort",port,"inFlight",false));}
 static void whitelistSorted(JsonNode list){
  assertTrue(list.isArray());long last=0;
  for(var row:list){var keys=new HashSet<String>();row.fieldNames().forEachRemaining(keys::add);assertEquals(Set.of("tableId","shopId","areaId","tableNo","seats","status"),keys);assertTrue(row.path("tableId").asLong()>last);last=row.path("tableId").asLong();}
 }
 @Test void originalFailedAccountReadsOriginalCommittedTable()throws Exception{
  long tenant=9259305852001L,shop=9259305852002L,user=9259305852028L,table=122316437958127616L,area=122316437702275072L;
  var j=fresh();var identity=j.queryForMap("SELECT id,merchant_id,username,status,scope_mode,is_super FROM admin_user WHERE id=?",user);assertEquals(tenant,number(identity,"merchant_id"));assertEquals("SET",identity.get("scope_mode"));assertEquals(0,number(identity,"is_super"));
  var grants=j.queryForList("SELECT p.perm_code FROM admin_permission p JOIN admin_role_permission rp ON rp.perm_id=p.id JOIN admin_user_role ur ON ur.role_id=rp.role_id WHERE ur.user_id=?",String.class,user);assertEquals(List.of("account:manage"),grants);
  var before=j.queryForMap("SELECT id,merchant_id,shop_id,area_id,table_no,seats,status,qr_token,session_id FROM dining_table WHERE id=?",table);assertEquals(shop,number(before,"shop_id"));assertEquals(area,number(before,"area_id"));
  String pw=UUID.randomUUID()+"Aa!";j.update("UPDATE admin_user SET password_hash=? WHERE id=? AND merchant_id=?",new BCryptPasswordEncoder().encode(pw),user,tenant);
  event("OR01_ORIGINAL_ACCOUNT_REAUTH",Map.of("identity",identity,"grants",grants,"fixtureMaintenance","original ephemeral password was not persisted; rotated owned fixture password only; no scope/grant/status change","table",table));
  String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","OQ"+tenant,"username",identity.get("username"),"password",pw),null)).path("token").asText();assertFalse(token.isBlank());
  var rows=ok(http("GET","/admin/table/config/list?shopId="+shop,token,null,null));whitelistSorted(rows);
  var read=java.util.stream.StreamSupport.stream(rows.spliterator(),false).filter(x->x.path("tableId").asLong()==table).findFirst().orElseThrow();
  assertEquals("QA-A01",read.path("tableNo").asText());assertEquals(6,read.path("seats").asInt());assertEquals(area,read.path("areaId").asLong());assertEquals(shop,read.path("shopId").asLong());
  assertEquals(rows,ok(http("GET","/admin/table/config/list?shopId="+shop,token,null,null)));
  var areas=ok(http("GET","/admin/table-area/list?shopId="+shop,token,null,null));assertTrue(java.util.stream.StreamSupport.stream(areas.spliterator(),false).anyMatch(x->x.path("id").asLong()==area));
  assertEquals(before,j.queryForMap("SELECT id,merchant_id,shop_id,area_id,table_no,seats,status,qr_token,session_id FROM dining_table WHERE id=?",table));
  assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM dining_table WHERE merchant_id=? AND shop_id=? AND table_no='QA-A01'",Integer.class,tenant,shop));
  event("OR01_ORIGINAL_FAILURE_REGRESSION_PASS",Map.of("user",user,"table",table,"response",read,"unchangedSql",before,"tableCount",rows.size(),"writerEnabled",app.getBean(com.dining.saas.module.merchant.service.OpeningTableWriterTx.class).enabled()));
 }
}
