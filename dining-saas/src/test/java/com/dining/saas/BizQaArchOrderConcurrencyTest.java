package com.dining.saas;

import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Two distinct real order intents reach a visible production lock chain for one remaining unit. */
class BizQaArchOrderConcurrencyTest extends BizQaArchSupport {
 static ConfigurableApplicationContext app;static TimeZone oldZone;
 @BeforeAll static void bootOrderRace()throws Exception {oldZone=TimeZone.getDefault();TimeZone.setDefault(TimeZone.getTimeZone("UTC"));app=startArch();assertEquals(ZoneId.of("UTC"),ZoneId.systemDefault());}
 @AfterAll static void stopOrderRace()throws Exception {try{if(app!=null)app.close();}finally{TimeZone.setDefault(oldZone);event("ORDER_RACE_STOP",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"restoredJvmZone",ZoneId.systemDefault().toString(),"databaseRetained",true));}}
 @Test void twoRealOrdersCompeteForLastShanghaiUnitAtObservedLockBarrier()throws Exception {
  CLOCK.reset("2026-12-04T16:30:00Z");var f=fixture(app,"ARCH final unit concurrency");long tenant=f.cashier().tenant(),shop=f.cashier().shop();
  var writer=staff(tenant,shop,"race stock writer","dish:view","dish:price:edit");var b=staff(tenant,shop,"independent order B","table:operate");
  long tableB=id(),sessionB=id();String sessionNoB="ARCHRACE"+sessionB;
  fresh().update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?,'ARCH-RACE-B',?,1,?)",tableB,tenant,shop,"ARCHRACEQR"+tableB,sessionB);
  fresh().update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,people_count,people_version) VALUES(?,?,?,?,?,1,2,1)",sessionB,tenant,shop,tableB,sessionNoB);
  String stock="/admin/sku/"+f.skuA()+"/stock";var day=ok(http("PUT",stock,writer.token(),Map.of("totalQty",1),null));assertEquals("2026-12-05",day.path("stockDate").asText());
  ok(http("PUT",stock+"?stockDate=2026-12-04",writer.token(),Map.of("totalQty",7),null));ok(http("PUT",stock+"?stockDate=2026-12-06",writer.token(),Map.of("totalQty",9),null));
  long stockId=fresh().queryForObject("SELECT id FROM sku_stock WHERE merchant_id=? AND sku_id=? AND stock_date='2026-12-05'",Long.class,tenant,f.skuA());
  String keyA="arch-race-a-"+UUID.randomUUID(),keyB="arch-race-b-"+UUID.randomUUID();assertNotEquals(keyA,keyB);
  var bodyA=Map.of("sessionNo",f.sessionNo(),"items",List.of(line(f.dishA(),f.skuA(),1)),"remark","ARCH distinct order A");
  var bodyB=Map.of("sessionNo",sessionNoB,"items",List.of(line(f.dishA(),f.skuA(),1)),"remark","ARCH distinct order B");
  event("ORDER_RACE_INTENTS",Map.of("tenant",tenant,"shop",shop,"sku",f.skuA(),"stockId",stockId,"clockInstant",CLOCK.fixed.toString(),"shanghaiDate","2026-12-05","A",Map.of("actor",f.cashier().user(),"session",f.session(),"table",f.table(),"key",keyA,"body",bodyA),"B",Map.of("actor",b.user(),"session",sessionB,"table",tableB,"key",keyB,"body",bodyB)));
  var before=snapshot(tenant);event("ORDER_RACE_BEFORE_SQL",before);assertTrue(((List<?>)before.get("orders")).isEmpty());assertTrue(occupationSql(tenant).isEmpty());
  var pool=Executors.newFixedThreadPool(2);
  try(var lock=com.dining.saas.module.merchant.service.OpeningProductionTestSupport.source().getConnection()){
   lock.setAutoCommit(false);try(var q=lock.prepareStatement("SELECT id FROM sku_stock WHERE id=? FOR UPDATE")){q.setLong(1,stockId);assertTrue(q.executeQuery().next());}
   long observer;try(var q=lock.createStatement();var r=q.executeQuery("SELECT CONNECTION_ID()")){assertTrue(r.next());observer=r.getLong(1);}
   var first=pool.submit(()->http("POST","/admin/order/create",f.cashier().token(),bodyA,keyA));String firstWait=awaitOrderLocks(observer,stockId,tenant,false);event("ORDER_RACE_A_REACHED_STOCK",Map.of("observer",observer,"locks",firstWait));
   var second=pool.submit(()->http("POST","/admin/order/create",b.token(),bodyB,keyB));String chain=awaitOrderLocks(observer,stockId,tenant,true);event("ORDER_RACE_BOTH_TRANSACTIONS_WAIT",Map.of("observer",observer,"columns",List.of("requester","blocker","table","index","lockData","mode","status","requestingTrx","blockingTrx","isolation","actualRunningSql"),"locks",chain,"sameWindowInnoDbTrxAndProcesslist",orderTransactionObservation(),"uncommittedExternallyInvisible",snapshot(tenant)));
   assertFalse(first.isDone());assertFalse(second.isDone());assertTrue(fresh().queryForList("SELECT id FROM `order` WHERE merchant_id=?",tenant).isEmpty());assertTrue(occupationSql(tenant).isEmpty());
   lock.commit();event("ORDER_RACE_OBSERVER_RELEASED",Map.of("connection",observer));
   var aResult=first.get(20,TimeUnit.SECONDS);var bResult=second.get(20,TimeUnit.SECONDS);var after=snapshot(tenant);event("ORDER_RACE_AFTER_SQL",Map.of("A",aResult,"B",bResult,"sql",after));
   assertEquals(0,aResult.path("code").asInt(),aResult.toString());assertEquals(3002,bResult.path("code").asInt(),bResult.toString());assertTrue(bResult.path("msg").asText().contains("限量已售完"));
   String no=aResult.path("data").path("orderNo").asText();assertFalse(no.isBlank());var orders=fresh().queryForList("SELECT id,order_no,session_id,created_by FROM `order` WHERE merchant_id=?",tenant);assertEquals(1,orders.size());long orderId=number(orders.get(0),"id");assertEquals(no,orders.get(0).get("order_no"));assertEquals(f.session(),number(orders.get(0),"session_id"));assertEquals(f.cashier().user(),number(orders.get(0),"created_by"));
   var occupations=occupationSql(tenant);assertEquals(1,occupations.size());var occ=occupations.get(0);assertEquals(orderId,number(occ,"order_id"));assertEquals(f.skuA(),number(occ,"sku_id"));assertEquals("2026-12-05",occ.get("stock_date"));assertEquals(1,number(occ,"qty"));
   var current=ok(http("GET",stock,writer.token(),null,null));assertEquals("2026-12-05",current.path("stockDate").asText());assertEquals(1,current.path("soldQty").asInt());assertEquals(1,current.path("version").asInt());
   var beforeStocks=(List<?>)before.get("stocks");var afterStocks=stockSql(tenant);assertEquals(3,afterStocks.size());for(var row:afterStocks)if(!"2026-12-05".equals(row.get("stock_date")))assertTrue(beforeStocks.contains(row),"other date changed: "+row);
   assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=? AND (session_id=? OR created_by=?)",Integer.class,tenant,sessionB,b.user()));
   for(String child:List.of("order_item","order_payment","order_sku_occupation")){var childRows=fresh().queryForList("SELECT order_id FROM "+child+" WHERE merchant_id=?",tenant);assertEquals(1,childRows.size(),child);assertEquals(orderId,number(childRows.get(0),"order_id"));}
   for(String table:List.of("payment_order","stored_flow","point_flow","kitchen_order"))assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=?",Integer.class,tenant),table);
   assertEquals(before.get("stored"),after.get("stored"));
   var commits=fresh().queryForList("SELECT idempotent_key FROM idempotent_commit WHERE merchant_id=?",tenant);assertEquals(1,commits.size());assertEquals("staff:order:create:"+tenant+":"+keyA,commits.get(0).get("idempotent_key"));
   assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM idempotent_record WHERE idempotent_key=?",Integer.class,"staff:order:create:"+tenant+":"+keyB));dateConsumed("OrderService#create");
   event("ORDER_RACE_ASSERTIONS_PASS",Map.of("tenant",tenant,"sku",f.skuA(),"successfulOrder",no,"orderId",orderId,"failedActor",b.user(),"failedSession",sessionB,"orders",1,"occupations",1,"soldOnShanghaiDay",1,"otherDatesUnchanged",true));
  }finally{pool.shutdownNow();}
 }
 static Map<String,Object> snapshot(long tenant){var j=fresh();var r=new LinkedHashMap<String,Object>();r.put("stocks",stockSql(tenant));r.put("occupations",occupationSql(tenant));r.put("orders",j.queryForList("SELECT id,order_no,session_id,created_by,status,remark,pay_amount FROM `order` WHERE merchant_id=? ORDER BY id",tenant));r.put("items",j.queryForList("SELECT id,order_id,sku_id,qty FROM order_item WHERE merchant_id=? ORDER BY id",tenant));r.put("orderPayments",j.queryForList("SELECT id,order_id,pay_channel,amount,status FROM order_payment WHERE merchant_id=? ORDER BY id",tenant));r.put("stored",j.queryForList("SELECT id,member_id,balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE merchant_id=? ORDER BY id",tenant));r.put("idempotentCommits",j.queryForList("SELECT idempotent_key,biz_type,result_json FROM idempotent_commit WHERE merchant_id=? ORDER BY id",tenant));r.put("idempotentRecords",j.queryForList("SELECT idempotent_key,biz_type,result_json FROM idempotent_record WHERE merchant_id=? ORDER BY id",tenant));return r;}
 static String orderTransactionObservation()throws Exception {
  String sql="SELECT trx_id,trx_state,trx_mysql_thread_id,trx_isolation_level,trx_query FROM information_schema.innodb_trx; SHOW FULL PROCESSLIST; SHOW ENGINE INNODB STATUS";
  var p=new ProcessBuilder("/opt/homebrew/bin/mysql","--defaults-extra-file="+Objects.requireNonNull(System.getenv("BIZ_QA_OBSERVER_CNF")),"--protocol=SOCKET","--socket="+Objects.requireNonNull(System.getenv("BIZ_QA_OBSERVER_SOCKET")),"-B","-e",sql).start();String value=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);String err=new String(p.getErrorStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,p.waitFor(),err);return value;
 }
 static String awaitOrderLocks(long observer,long stockId,long tenant,boolean both)throws Exception{
  String sql="SELECT rt.PROCESSLIST_ID,bt.PROCESSLIST_ID,r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_DATA,r.LOCK_MODE,r.LOCK_STATUS,w.REQUESTING_ENGINE_TRANSACTION_ID,w.BLOCKING_ENGINE_TRANSACTION_ID,t.TRX_ISOLATION_LEVEL,rt.PROCESSLIST_INFO FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=r.THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=b.THREAD_ID LEFT JOIN information_schema.innodb_trx t ON t.trx_mysql_thread_id=rt.PROCESSLIST_ID WHERE r.OBJECT_SCHEMA='audit_biz_20261204' ORDER BY r.OBJECT_NAME";
  long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);String value="",previous="";
  do{var p=new ProcessBuilder("/opt/homebrew/bin/mysql","--defaults-extra-file="+Objects.requireNonNull(System.getenv("BIZ_QA_OBSERVER_CNF")),"--protocol=SOCKET","--socket="+Objects.requireNonNull(System.getenv("BIZ_QA_OBSERVER_SOCKET")),"-N","-B","-e",sql).start();value=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);String err=new String(p.getErrorStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,p.waitFor(),"read-only observer failed: "+err);
   if(!value.equals(previous)){event("ORDER_RACE_RAW_LOCK_CHANGE",Map.of("both",both,"locks",value));previous=value;}
   var rows=value.lines().map(s->s.split("\t")).toList();var a=rows.stream().filter(r->r.length>=11&&r[2].equals("sku_stock")&&r[4].equals(Long.toString(stockId))&&r[1].equals(Long.toString(observer))&&r[6].equals("WAITING")&&r[10].contains("UPDATE sku_stock")).findFirst();
   if(a.isPresent()&&(!both||rows.stream().anyMatch(r->r.length>=11&&r[2].equals("merchant_entitlement_guard")&&r[4].equals(Long.toString(tenant))&&r[1].equals(a.get()[0])&&!r[0].equals(a.get()[0])&&r[6].equals("WAITING")&&r[10].contains("FOR UPDATE"))))return value;
  }while(System.nanoTime()<deadline);
  event("ORDER_RACE_LOCK_PRECONDITION_FAILED",Map.of("sameWindowInnoDbTrxAndProcesslist",orderTransactionObservation(),"last",value,"observer",observer,"stockId",stockId,"tenant",tenant,"both",both));fail("required actual order lock barrier not observed");return value;
 }
}
