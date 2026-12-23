package com.dining.saas;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class BizQaStockHttpTest extends BizQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void bootApp()throws Exception{app=start(Map.of());}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("BIZ_STOCK_STOP",Map.of("httpPort",port,"inFlight",false));}
 @Test void stockGetPutNewReadBindingAndAuthority()throws Exception{
  var f=fixture(app,"BIZ-CM07-bind");var r=staff(f.cashier().tenant(),f.cashier().shop(),"stock reader","dish:view");var w=staff(f.cashier().tenant(),f.cashier().shop(),"stock writer","dish:view","dish:price:edit");
  String day=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(),path="/admin/sku/"+f.skuA()+"/stock?stockDate="+day;
  var unset=ok(http("GET",path,r.token(),null,null));assertTrue(unset.path("totalQty").isNull());assertTrue(unset.path("version").isNull());assertEquals(0,unset.path("soldQty").asInt());
  assertEquals(day,ok(http("GET","/admin/sku/"+f.skuA()+"/stock",r.token(),null,null)).path("stockDate").asText());
  assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM sku_stock WHERE sku_id=?",Integer.class,f.skuA()));
  denied(http("PUT",path,r.token(),Map.of("totalQty",2),null));
  var written=ok(http("PUT",path,w.token(),Map.of("totalQty",2),null));int version=written.path("version").asInt();
  var read=ok(http("GET",path,r.token(),null,null));assertEquals(written,read);assertEquals(2,read.path("totalQty").asInt());
  var update=ok(http("PUT",path,w.token(),Map.of("totalQty",3,"version",version),null));
  var stale=http("PUT",path,w.token(),Map.of("totalQty",99,"version",version),null);assertTrue(stale.path("msg").asText().contains("过期"),stale.toString());rejected(stale);
  for(var input:List.of(Map.of("totalQty",1.5,"version",update.path("version").asInt()),Map.of("totalQty",8,"version",0.1)))assertEquals(1000,http("PUT",path,w.token(),input,null).path("code").asInt());
  assertEquals(update,ok(http("GET",path,r.token(),null,null)));
  long otherShop=id();fresh().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'BIZ scope other',1)",otherShop,f.cashier().tenant());var o=staff(f.cashier().tenant(),otherShop,"other shop","dish:view","dish:price:edit");
  denied(http("GET",path,o.token(),null,null));denied(http("PUT",path,o.token(),Map.of("totalQty",88,"version",update.path("version").asInt()),null));
  var foreign=fixture(app,"BIZ-stock-foreign");var fw=staff(foreign.cashier().tenant(),foreign.cashier().shop(),"foreign stock","dish:view","dish:price:edit");
  ok(http("GET","/admin/sku/"+foreign.skuA()+"/stock",fw.token(),null,null));denied(http("GET",path,fw.token(),null,null));denied(http("PUT",path,fw.token(),Map.of("totalQty",77),null));
  ok(http("PUT",path,w.token(),Map.of("totalQty",0,"version",update.path("version").asInt()),null));assertEquals(0,ok(http("GET",path,r.token(),null,null)).path("totalQty").asInt());
  event("CM07_BINDING_SCOPE_SQL",fresh().queryForList("SELECT sku_id,stock_date,total_qty,sold_qty,version FROM sku_stock WHERE sku_id=?",f.skuA()));
 }
 @Test void actualOrderOccupationStopsNewOrderAndCancelReturnsOriginalDay()throws Exception{
  var f=fixture(app,"BIZ-CM07-order");var w=staff(f.cashier().tenant(),f.cashier().shop(),"stock writer","dish:view","dish:price:edit");
  String path="/admin/sku/"+f.skuA()+"/stock";ok(http("PUT",path,w.token(),Map.of("totalQty",1),null));
  String no=miniUnpaid(f,List.of(line(f.dishA(),f.skuA(),1)),"库存QA").path("orderNo").asText();long oid=number(order(no),"id");
  var occupied=ok(http("GET",path,w.token(),null,null));assertEquals(1,occupied.path("soldQty").asInt());
  ok(http("PUT",path,w.token(),Map.of("totalQty",0,"version",occupied.path("version").asInt()),null));
  var refusal=http("POST","/admin/order/create",f.cashier().token(),Map.of("sessionNo",f.sessionNo(),"items",List.of(line(f.dishA(),f.skuA(),1))),"insufficient-"+id());rejected(refusal);assertTrue(refusal.path("msg").asText().contains("限量"),refusal.toString());
  assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,f.cashier().tenant()));
  assertEquals(1,fresh().queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=?",Integer.class,f.skuA()));
  // Controlled historical precondition: move only this owned order's occupation and stock to yesterday.
  var yesterday=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1);fresh().update("UPDATE sku_stock SET stock_date=? WHERE sku_id=?",yesterday,f.skuA());fresh().update("UPDATE order_sku_occupation SET stock_date=? WHERE order_id=?",yesterday,oid);
  ok(http("PUT",path,w.token(),Map.of("totalQty",7),null));
  event("CM07_ORIGINAL_DAY_PRECONDITION",Map.of("kind","synthetic previous-day occupation, not actual midnight wait","order",no,"occupation",fresh().queryForList("SELECT order_id,sku_id,stock_date,qty,refunded_qty,release_target_qty FROM order_sku_occupation WHERE order_id=?",oid)));
  ok(http("POST","/mini/order/"+no+"/cancel",f.memberToken(),Map.of(),null));
  reconcile(f.cashier().tenant(),oid);
  assertEquals(0,fresh().queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=? AND stock_date=?",Integer.class,f.skuA(),yesterday));
  assertEquals(7,ok(http("GET",path,w.token(),null,null)).path("totalQty").asInt());assertEquals(0,ok(http("GET",path,w.token(),null,null)).path("soldQty").asInt());
  event("CM07_ORDER_CANCEL_SQL",Map.of("order",order(no),"stock",fresh().queryForList("SELECT sku_id,stock_date,total_qty,sold_qty,version FROM sku_stock WHERE sku_id=? ORDER BY stock_date",f.skuA()),"occupation",fresh().queryForList("SELECT order_id,sku_id,stock_date,qty,refunded_qty,release_target_qty FROM order_sku_occupation WHERE order_id=?",oid)));
 }
 static void reconcile(long tenant,long order){
  com.dining.saas.tenant.TenantContext.setTenantId(tenant);
  try{app.getBean(com.dining.saas.module.order.service.SkuStockOccupationService.class).reconcileOccupation(order);}finally{com.dining.saas.tenant.TenantContext.clear();}
 }
 @Test void resumeOriginalCancelledOccupation()throws Exception{
  String no="O122317459061436416";var original=order(no);long oid=number(original,"id"),tenant=number(original,"merchant_id");assertEquals(9259532941192L,tenant);
  assertEquals(4,number(original,"status"));var before=fresh().queryForMap("SELECT sku_id,stock_date,qty,refunded_qty,release_target_qty FROM order_sku_occupation WHERE order_id=?",oid);assertEquals(1,number(before,"release_target_qty"));
  event("CM07_RESUME_BEFORE",Map.of("order",original,"occupation",before,"method","exact owned production recovery consumer; global job remains disabled"));
  reconcile(tenant,oid);var stock=fresh().queryForList("SELECT sku_id,stock_date,total_qty,sold_qty,version FROM sku_stock WHERE sku_id=? ORDER BY stock_date",number(before,"sku_id"));
  assertEquals(2,stock.size());assertEquals(0,number(stock.get(0),"sold_qty"));assertEquals(7,number(stock.get(1),"total_qty"));assertEquals(0,number(stock.get(1),"sold_qty"));
  var restored=fresh().queryForMap("SELECT order_id,sku_id,stock_date,qty,refunded_qty,release_target_qty FROM order_sku_occupation WHERE order_id=?",oid);assertEquals(1,number(restored,"refunded_qty"));
  reconcile(tenant,oid);assertEquals(stock,fresh().queryForList("SELECT sku_id,stock_date,total_qty,sold_qty,version FROM sku_stock WHERE sku_id=? ORDER BY stock_date",number(before,"sku_id")));
  event("CM07_RESUMED_ORIGINAL_COMMIT",Map.of("stock",stock,"occupation",restored,"duplicateRecovery","no second stock mutation"));
 }
 @Test void firstSettingRaceCommitsExactlyOneVersion()throws Exception{
  var f=fixture(app,"BIZ-CM07-first-race");var a=staff(f.cashier().tenant(),f.cashier().shop(),"writer A","dish:view","dish:price:edit");var b=staff(f.cashier().tenant(),f.cashier().shop(),"writer B","dish:view","dish:price:edit");
  String path="/admin/sku/"+f.skuA()+"/stock?stockDate="+LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);var pool=Executors.newFixedThreadPool(2);
  try(var lock=com.dining.saas.module.merchant.service.OpeningProductionTestSupport.source().getConnection()){
   lock.setAutoCommit(false);try(var q=lock.prepareStatement("SELECT id FROM sku WHERE id=? FOR UPDATE")){q.setLong(1,f.skuA());q.executeQuery().close();}
   var first=pool.submit(()->http("PUT",path,a.token(),Map.of("totalQty",2),null));var second=pool.submit(()->http("PUT",path,b.token(),Map.of("totalQty",3),null));
   List<Map<String,Object>> waits=List.of();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
   while(System.nanoTime()<deadline){waits=fresh().queryForList("SHOW FULL PROCESSLIST").stream().filter(x->x.get("Info")!=null&&x.get("Info").toString().contains(Long.toString(f.skuA()))&&!x.get("Info").toString().equals("SHOW FULL PROCESSLIST")).toList();if(!waits.isEmpty())break;Thread.sleep(40);}
   event("CM07_CONCURRENT_SQL_WAIT",waits);assertFalse(waits.isEmpty(),"HTTP transaction reached held SKU before release");lock.commit();
   var x=first.get(20,TimeUnit.SECONDS);var y=second.get(20,TimeUnit.SECONDS);assertEquals(1,(x.path("code").asInt()==0?1:0)+(y.path("code").asInt()==0?1:0));
   var loser=x.path("code").asInt()==0?y:x;assertTrue(loser.path("msg").asText().contains("过期"),loser.toString());
   var read=ok(http("GET",path,a.token(),null,null));assertEquals((x.path("code").asInt()==0?x:y).path("data"),read);
   event("CM07_FIRST_RACE_COMMIT",fresh().queryForList("SELECT sku_id,stock_date,total_qty,sold_qty,version FROM sku_stock WHERE sku_id=?",f.skuA()));
  }finally{pool.shutdownNow();}
 }
}
