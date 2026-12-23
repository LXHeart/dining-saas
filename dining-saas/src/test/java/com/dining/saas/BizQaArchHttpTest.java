package com.dining.saas;

import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BizQaArchHttpTest extends BizQaArchSupport {
 static ConfigurableApplicationContext app;static TimeZone oldZone;
 @BeforeAll static void bootArchApp()throws Exception {oldZone=TimeZone.getDefault();TimeZone.setDefault(TimeZone.getTimeZone("UTC"));app=startArch();assertEquals(ZoneId.of("UTC"),ZoneId.systemDefault());}
 @AfterAll static void stop()throws Exception {try{if(app!=null)app.close();}finally{TimeZone.setDefault(oldZone);event("ARCH_STOP",Map.of("httpPort",port,"restoredJvmZone",ZoneId.systemDefault().toString(),"databaseRetained",true));}}
 static String stock(long sku){return "/admin/sku/"+sku+"/stock";}
 static Map<String,Object> miniBody(Fixture f){var b=new LinkedHashMap<String,Object>();b.put("sessionNo",f.sessionNo());b.put("items",List.of(line(f.dishA(),f.skuA(),1)));b.put("usePoint",0);b.put("useStored",false);return b;}
 static JsonNode miniAttempt(Fixture f)throws Exception {var b=miniBody(f);String key="arch-mini-"+id();var quote=ok(http("POST","/mini/order/preview",f.memberToken(),b,key));assertFalse(quote.path("quote").path("proof").asText().isBlank());b.put("quoteProof",quote.path("quote").path("proof").asText());CLOCK.reads.clear();return http("POST","/mini/order/create",f.memberToken(),b,key);}
 static void noOrder(Fixture f){assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,f.cashier().tenant()));assertTrue(occupationSql(f.cashier().tenant()).isEmpty());}
 @Test @Order(1) void utcFixedClockZeroPositiveAndFutureAreActuallyConsumed()throws Exception {
  for(String[] input:List.of(new String[]{"2026-12-03T16:30:00Z","2026-12-04","2026-12-03","2026-12-05"},new String[]{"2026-12-04T16:30:00Z","2026-12-05","2026-12-04","2026-12-06"})){
   CLOCK.reset(input[0]);var f=fixture(app,"ARCH UTC "+input[1]);var w=staff(f.cashier().tenant(),f.cashier().shop(),"stock writer","dish:view","dish:price:edit");long tenant=f.cashier().tenant();String p=stock(f.skuA());
   var empty=ok(http("GET",p,w.token(),null,null));assertEquals(input[1],empty.path("stockDate").asText());assertTrue(empty.path("totalQty").isNull());dateConsumed("SkuController#stock");
   var zero=ok(http("PUT",p,w.token(),Map.of("totalQty",0),null));assertEquals(input[1],zero.path("stockDate").asText());
   ok(http("PUT",p+"?stockDate="+input[3],w.token(),Map.of("totalQty",8),null));assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM sku_stock WHERE sku_id=? AND stock_date=?",Integer.class,f.skuA(),input[2]));
   var mini=miniAttempt(f);assertEquals(3014,mini.path("code").asInt(),mini.toString());assertEquals("QUOTE_UNAVAILABLE",mini.path("data").path("reason").asText());dateConsumed("OrderService#createMini");noOrder(f);
   CLOCK.reads.clear();var staff=http("POST","/admin/order/create",f.cashier().token(),Map.of("sessionNo",f.sessionNo(),"items",List.of(line(f.dishA(),f.skuA(),1))),"arch-staff-zero-"+id());rejected(staff);assertTrue(staff.path("msg").asText().contains("限量"),staff.toString());dateConsumed("OrderService#create");noOrder(f);
   event("ARCH_ZERO_FUTURE_SQL",Map.of("fixture",tenant,"expectedShanghaiDay",input[1],"stocks",stockSql(tenant),"occupations",occupationSql(tenant),"orderCount",0));
   var current=ok(http("GET",p,w.token(),null,null));ok(http("PUT",p,w.token(),Map.of("totalQty",2,"version",current.path("version").asInt()),null));
   String miniNo=ok(miniAttempt(f)).path("orderNo").asText();assertFalse(miniNo.isBlank());dateConsumed("OrderService#createMini");CLOCK.reads.clear();String staffNo=staffOrder(f);dateConsumed("OrderService#create");
   var occ=occupationSql(tenant);assertEquals(2,occ.size());assertTrue(occ.stream().allMatch(x->input[1].equals(x.get("stock_date"))));assertEquals(2,ok(http("GET",p,w.token(),null,null)).path("soldQty").asInt());assertEquals(0,ok(http("GET",p+"?stockDate="+input[3],w.token(),null,null)).path("soldQty").asInt());
   var third=miniAttempt(f);assertEquals("QUOTE_UNAVAILABLE",third.path("data").path("reason").asText());assertEquals(2,fresh().queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,tenant));
   event("ARCH_POSITIVE_SQL",Map.of("fixture",tenant,"expectedShanghaiDay",input[1],"miniOrder",miniNo,"staffOrder",staffNo,"stocks",stockSql(tenant),"occupations",occ));
   ok(http("POST","/mini/order/"+miniNo+"/cancel",f.memberToken(),Map.of(),null));long oid=number(order(miniNo),"id");com.dining.saas.tenant.TenantContext.setTenantId(tenant);try{app.getBean(com.dining.saas.module.order.service.SkuStockOccupationService.class).reconcileOccupation(oid);}finally{com.dining.saas.tenant.TenantContext.clear();}
   assertEquals(1,ok(http("GET",p,w.token(),null,null)).path("soldQty").asInt());assertEquals(0,ok(http("GET",p+"?stockDate="+input[3],w.token(),null,null)).path("soldQty").asInt());event("ARCH_CANCEL_ORIGINAL_SQL",Map.of("fixture",tenant,"order",miniNo,"stocks",stockSql(tenant),"occupations",occupationSql(tenant)));
  }
 }
 @Test @Order(2) void editKeepsOldOccupationDayAndNewSkuUsesShanghaiDay()throws Exception {
  CLOCK.reset("2026-12-03T16:30:00Z");var f=fixture(app,"ARCH UTC edit");long tenant=f.cashier().tenant();var w=staff(tenant,f.cashier().shop(),"edit stock","dish:view","dish:price:edit");
  ok(http("PUT",stock(f.skuA()),w.token(),Map.of("totalQty",5),null));String no=staffOrder(f);long oid=number(order(no),"id");
  CLOCK.reset("2026-12-04T16:30:00Z");ok(http("PUT",stock(f.skuA()),w.token(),Map.of("totalQty",0),null));ok(http("PUT",stock(f.skuB()),w.token(),Map.of("totalQty",1),null));CLOCK.reads.clear();
  ok(http("PUT","/admin/order/"+oid+"/items",f.cashier().token(),Map.of("items",List.of(line(f.dishA(),f.skuA(),2),line(f.dishB(),f.skuB(),1))),null));dateConsumed("SkuStockOccupationService#replacePending");
  var occ=occupationSql(tenant);assertEquals(2,occ.size());var a=occ.stream().filter(x->number(x,"sku_id")==f.skuA()).findFirst().orElseThrow();var b=occ.stream().filter(x->number(x,"sku_id")==f.skuB()).findFirst().orElseThrow();assertEquals("2026-12-04",a.get("stock_date"));assertEquals(2,number(a,"qty"));assertEquals("2026-12-05",b.get("stock_date"));assertEquals(1,number(b,"qty"));assertEquals(0,ok(http("GET",stock(f.skuA()),w.token(),null,null)).path("soldQty").asInt());
  event("ARCH_EDIT_ORIGINAL_AND_NEW_DAY_SQL",Map.of("fixture",tenant,"order",no,"stocks",stockSql(tenant),"occupations",occ));
 }
 @Test @Order(3) void bothHttpTransactionsEnterObservedLockChain()throws Exception {
  CLOCK.reset("2026-12-03T16:30:00Z");var f=fixture(app,"ARCH observed contention");long tenant=f.cashier().tenant();var a=staff(tenant,f.cashier().shop(),"writer A","dish:view","dish:price:edit");var b=staff(tenant,f.cashier().shop(),"writer B","dish:view","dish:price:edit");String path=stock(f.skuA())+"?stockDate=2026-12-06";var pool=Executors.newFixedThreadPool(2);
  try(var lock=com.dining.saas.module.merchant.service.OpeningProductionTestSupport.source().getConnection()){
   lock.setAutoCommit(false);try(var q=lock.prepareStatement("SELECT id FROM sku WHERE id=? FOR UPDATE")){q.setLong(1,f.skuA());q.executeQuery().close();}
   long observer;try(var s=lock.createStatement();var r=s.executeQuery("SELECT CONNECTION_ID()")){r.next();observer=r.getLong(1);}
   var first=pool.submit(()->http("PUT",path,a.token(),Map.of("totalQty",2),null));String firstWait=awaitLocks(f.skuA(),f.cashier().shop(),false);event("ARCH_FIRST_SKU_WAIT",Map.of("observerConnection",observer,"locks",firstWait));
   var second=pool.submit(()->http("PUT",path,b.token(),Map.of("totalQty",3),null));String chain=awaitLocks(f.skuA(),f.cashier().shop(),true);event("ARCH_TWO_TRANSACTION_LOCK_CHAIN",Map.of("observerConnection",observer,"locks",chain,"processlist",fresh().queryForList("SHOW FULL PROCESSLIST")));lock.commit();
   var x=first.get(20,TimeUnit.SECONDS);var y=second.get(20,TimeUnit.SECONDS);assertEquals(1,(x.path("code").asInt()==0?1:0)+(y.path("code").asInt()==0?1:0));var winner=x.path("code").asInt()==0?x:y;var loser=x.path("code").asInt()==0?y:x;assertTrue(loser.path("msg").asText().contains("过期"),loser.toString());assertEquals(winner.path("data"),ok(http("GET",path,a.token(),null,null)));assertEquals(1,stockSql(tenant).size());event("ARCH_LOCK_COMMIT",Map.of("winner",winner,"loser",loser,"stocks",stockSql(tenant)));
  }finally{pool.shutdownNow();}
 }
 static String awaitLocks(long sku,long shop,boolean both)throws Exception {
  String sql="SELECT rt.PROCESSLIST_ID,bt.PROCESSLIST_ID,r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_DATA,r.LOCK_MODE,r.LOCK_STATUS,w.REQUESTING_ENGINE_TRANSACTION_ID,w.BLOCKING_ENGINE_TRANSACTION_ID FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=r.THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=b.THREAD_ID WHERE r.OBJECT_SCHEMA='audit_biz_20261204' AND r.OBJECT_NAME IN ('sku','shop') ORDER BY r.OBJECT_NAME";
  long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(9);String value="";
  do{
   var process=new ProcessBuilder("/opt/homebrew/bin/mysql","--defaults-extra-file="+Objects.requireNonNull(System.getenv("BIZ_QA_OBSERVER_CNF")),"--protocol=SOCKET","--socket="+Objects.requireNonNull(System.getenv("BIZ_QA_OBSERVER_SOCKET")),"-N","-B","-e",sql).start();value=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);String err=new String(process.getErrorStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,process.waitFor(),"read-only lock observer failed: "+err);
   var rows=value.lines().map(s->s.split("\t")).toList();var aw=rows.stream().filter(r->r.length>=9&&r[2].equals("sku")&&r[4].equals(Long.toString(sku))&&r[6].equals("WAITING")).findFirst();if(aw.isPresent()&&(!both||rows.stream().anyMatch(r->r.length>=9&&r[2].equals("shop")&&r[4].equals(Long.toString(shop))&&r[6].equals("WAITING")&&r[1].equals(aw.get()[0])&&!r[0].equals(aw.get()[0]))))return value;
  }while(System.nanoTime()<deadline);
  event("ARCH_LOCK_OBSERVATION_FAILED",Map.of("last",value,"expectedSku",sku,"expectedShop",shop,"both",both));fail("both actual transactions did not reach required lock barrier");return value;
 }
 @Test @Order(4) void areaRawStringAndOriginalAreaReadOnly()throws Exception {
  CLOCK.reset("2026-12-03T16:30:00Z");var f=fixture(app,"ARCH S06 raw");var c=staff(f.cashier().tenant(),f.cashier().shop(),"only config","account:manage");
  var body=Map.of("shopId",Long.toString(c.shop()),"name","架构原始响应区域");String request=JSON.writeValueAsString(body);var response=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/admin/table-area")).header("Authorization","Bearer "+c.token()).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(request)).build(),HttpResponse.BodyHandlers.ofByteArray());
  Files.write(OUT.resolve("s06-create-response.raw.json"),response.body());assertEquals(200,response.statusCode());var result=JSON.readTree(response.body());var area=ok(result);assertTrue(area.isTextual());String id=area.asText();assertTrue(new java.math.BigInteger(id).compareTo(new java.math.BigInteger("9007199254740991"))>0);assertEquals(id,fresh().queryForObject("SELECT CAST(id AS CHAR) FROM table_area WHERE merchant_id=? AND name=?",String.class,c.tenant(),body.get("name")));
  var groups=ok(http("GET","/admin/table-area/list?shopId="+c.shop(),c.token(),null,null));assertTrue(java.util.stream.StreamSupport.stream(groups.spliterator(),false).anyMatch(x->x.path("id").isTextual()&&x.path("id").asText().equals(id)));
  var original=fresh().queryForMap("SELECT CAST(id AS CHAR) id,merchant_id,shop_id,name FROM table_area WHERE id=122324323148984320");assertEquals("浏览器区域",original.get("name"));
  event("ARCH_S06_RAW_STRING_SQL",Map.of("httpStatus",response.statusCode(),"request",body,"response",result,"newArea",id,"oldAreaReadOnly",original,"rawFile","s06-create-response.raw.json","browserAdapter","NOT-RUN until frontend freeze"));
 }
}
