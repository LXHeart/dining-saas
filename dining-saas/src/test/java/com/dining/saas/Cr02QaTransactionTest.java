package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.job.OrderTimeoutJob;
import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.OrderSkuOccupationMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.DiningPaymentNoticeTx;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.SkuStockOccupationService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Independent real HTTP, Spring transaction proxies and ordinary fresh JDBC reads. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class Cr02QaTransactionTest extends Cr02QaSupport {
 static ConfigurableApplicationContext app;
 enum RaceGate { NONE, PAYMENT, CANCELLATION }
 static volatile RaceGate raceGate=RaceGate.NONE;
 static volatile long raceGateOrderId;
 static volatile CountDownLatch raceGateEntered,raceGateRelease;
 static final AtomicLong raceGateConnection=new AtomicLong();
 static volatile String raceGateOrderNo;
 static final AtomicLong raceWaiterConnection=new AtomicLong();
 static volatile long recoveryLockOrderId;
 static final AtomicLong firstRecoveryConnection=new AtomicLong(),secondRecoveryConnection=new AtomicLong();
 static volatile String raceGateOwnerThread;
 @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
 static class RaceGateConfig {
  @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
  OrderMapper cr02TransactionRaceGate(@org.springframework.beans.factory.annotation.Qualifier("orderMapper") OrderMapper actual,
                                      org.springframework.jdbc.core.JdbcTemplate jdbc){
   return (OrderMapper)java.lang.reflect.Proxy.newProxyInstance(OrderMapper.class.getClassLoader(),new Class<?>[]{OrderMapper.class},(proxy,method,args)->{
    String thread=Thread.currentThread().getName();
    if(method.getName().equals("lockByOrderNo")&&raceGate!=RaceGate.NONE&&raceGateOwnerThread!=null
       &&!Objects.equals(thread,raceGateOwnerThread)&&args!=null&&args.length>0&&Objects.equals(args[0],raceGateOrderNo))
     raceWaiterConnection.compareAndSet(0,jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));
    if(method.getName().equals("lockById")&&args!=null&&args.length>0&&args[0] instanceof Long lockId&&lockId==recoveryLockOrderId){
     long connection=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);
     if(thread.equals("cr02-recovery-first"))firstRecoveryConnection.set(connection);else if(thread.equals("cr02-recovery-second"))secondRecoveryConnection.set(connection);
    }
    Object value;try{value=method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException error){throw error.getCause();}
    boolean selected=args!=null&&args.length>0&&args[0] instanceof Long id&&id==raceGateOrderId
            &&((raceGate==RaceGate.PAYMENT&&method.getName().equals("casMarkPaid"))
               ||(raceGate==RaceGate.CANCELLATION&&method.getName().equals("casMarkCancelled")));
    if(selected&&((Number)value).intValue()==1){
     raceGateConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));raceGateOwnerThread=thread;
     var entered=raceGateEntered;var release=raceGateRelease;if(entered==null||release==null)throw new IllegalStateException("CR02 race gate is not armed");entered.countDown();
     try{if(!release.await(45,TimeUnit.SECONDS))throw new IllegalStateException("CR02 race gate release deadline elapsed");}
     catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException("CR02 race gate interrupted",error);}
    }
    return value;
   });
  }
 }
 @BeforeAll static void up()throws Exception{
  TIME.value=Instant.now();var props=config();byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);props.put("dining.order.quote-signing-key",Base64.getEncoder().encodeToString(key));props.put("dining.pay.wxpay-host","http://127.0.0.1:1");
  app=new org.springframework.boot.builder.SpringApplicationBuilder(DiningSaasApplication.class,ControlledTime.class,RaceGateConfig.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("cr02-independent-inputs",props))).run();
  port=((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)app).getWebServer().getPort();
  try(var c=app.getBean(javax.sql.DataSource.class).getConnection()){com.dining.saas.config.ProductionDatabaseTls.verify(c,com.dining.saas.config.ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
  var identity=fresh().queryForMap("SELECT @@server_uuid uuid,@@port port,DATABASE() db,CURRENT_USER() account");assertEquals(3469,((Number)identity.get("port")).intValue());
  event("CR02_BOOT",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"profile","prod","identity",identity,"jobs",false,"added","test-only deterministic CAS gate observer"));
 }
 @AfterAll static void down(){if(app!=null)app.close();}
 static void stock(Fixture f,int sold){fresh().update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?, ?,9,?)",id(),f.actor().tenant(),f.sku(),LocalDate.now(ZoneId.of("Asia/Shanghai")),sold);}
 static void account(Fixture f,long principal){account(f,principal,0);}
 static void account(Fixture f,long principal,long gift){fresh().update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,status) VALUES(?,?,?,?,?,1)",id(),f.actor().tenant(),f.actor().member(),principal,gift);}
 static Map<String,Object> state(Fixture f,long order){var j=fresh();var s=new LinkedHashMap<String,Object>();s.put("order",j.queryForMap("SELECT * FROM `order` WHERE id=?",order));s.put("account",j.queryForList("SELECT * FROM stored_account WHERE merchant_id=?",f.actor().tenant()));s.put("flows",j.queryForList("SELECT * FROM stored_flow WHERE merchant_id=? ORDER BY id",f.actor().tenant()));s.put("payments",j.queryForList("SELECT * FROM order_payment WHERE order_id=? ORDER BY id",order));s.put("occupation",j.queryForList("SELECT * FROM order_sku_occupation WHERE order_id=? ORDER BY id",order));s.put("session",j.queryForMap("SELECT * FROM dining_session WHERE id=?",f.session()));return s;}
 static int status(long order){return fresh().queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,order);}
 static int triggerCount(String stage,String name)throws Exception{
  assertTrue(name.matches("qa_cr02_restore_[0-9]+"));
  return Integer.parseInt(rootSql(stage,"SELECT COUNT(*) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE() AND TRIGGER_NAME='"+name+"';").strip());
 }
 static LocalDateTime localDateTime(Object raw){if(raw instanceof LocalDateTime value)return value;if(raw instanceof java.sql.Timestamp value)return value.toLocalDateTime();throw new AssertionError("Expected JDBC DATETIME, got "+(raw==null?"null":raw.getClass().getName()));}
 static Map<String,Object> occupation(long order){return fresh().queryForMap("SELECT qty,refunded_qty,release_target_qty,stock_date FROM order_sku_occupation WHERE order_id=?",order);}
 static SkuStockOccupationService.ReleaseResult recover(Fixture f,long order)throws Exception{return tenant(f.actor().tenant(),()->app.getBean(SkuStockOccupationService.class).reconcileOccupation(order));}
 static String rootSql(String name,String sql)throws Exception{
  String schema=OpeningProductionTestSupport.expectedSchema();assertEquals("audit_cr02_20261202",schema);
  String clientInput=sql;
  if(sql.stripLeading().regionMatches(true,0,"CREATE TRIGGER",0,"CREATE TRIGGER".length())){
   String body=sql.strip().replaceFirst(";\\s*$","");
   clientInput="DELIMITER $$\n"+body+"$$\nDELIMITER ;\n";
  }
  event("EXACT_SQL_FAULT_ATTEMPT",Map.of("name",name,"sql",sql,"clientInput",clientInput,"schema",schema));
  try{
   var cnf=OpeningProductionTestSupport.required("CR02_ROOT_CNF");var socket=OpeningProductionTestSupport.required("CR02_MYSQL_SOCKET");
   var p=new ProcessBuilder("/opt/homebrew/bin/mysql","--defaults-file="+cnf,"--no-login-paths","--protocol=SOCKET","--socket="+socket,"--database="+schema,"--batch","--skip-column-names","--connect-timeout=4").redirectErrorStream(true).start();
   p.getOutputStream().write(clientInput.getBytes(StandardCharsets.UTF_8));p.getOutputStream().close();String output=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8);int code=p.waitFor();
   event("EXACT_SQL_FAULT_RESULT",Map.of("name",name,"schema",schema,"exit",code,"output",output));assertEquals(0,code,output);return output;
  }catch(Exception failure){event("EXACT_SQL_FAULT_ERROR",Map.of("name",name,"schema",schema,"failure",failure.toString()));throw failure;}
 }

 /** Run the real job, but scope its discovered tenant IDs to fixtures owned by this test.
  * The production cross-tenant query still runs and can be asserted; rows belonging to
  * other retained audit runs are never sent into the job's write path. */
 record JobAttempt(String orderNo,String outcome,String failure){}
 record ScopedJob(OrderTimeoutJob job,AtomicReference<List<Long>> discoveredOwnedTenants,List<JobAttempt> expiryAttempts,List<Long> recoveryOrders,List<SkuStockOccupationService.ReleaseResult> recoveryOutcomes){}
 static ScopedJob scopedJob(ConfigurableApplicationContext app,List<Long> ownedTenants){
  var realPlatform=app.getBean(PlatformMerchantService.class);var owned=Set.copyOf(ownedTenants);
  var discoveredOwned=new AtomicReference<List<Long>>(List.of());var scoped=mock(PlatformMerchantService.class);
  when(scoped.merchantIdsWithPendingSettlement()).thenAnswer(call->{
   var found=realPlatform.merchantIdsWithPendingSettlement();var within=found.stream().filter(owned::contains).toList();discoveredOwned.set(within);return within;
  });
  var outcomes=new CopyOnWriteArrayList<JobAttempt>();var orderService=mock(OrderService.class);
  when(orderService.cancelIfExpired(anyString())).thenAnswer(call->{String orderNo=call.getArgument(0);try{var actual=app.getBean(OrderService.class).cancelIfExpired(orderNo);outcomes.add(new JobAttempt(orderNo,actual.name(),null));return actual;}catch(Exception failure){outcomes.add(new JobAttempt(orderNo,"FAILED",failure.toString()));throw failure;}});
  var recoveryOrders=new CopyOnWriteArrayList<Long>();var recoveryOutcomes=new CopyOnWriteArrayList<SkuStockOccupationService.ReleaseResult>();var recovery=mock(SkuStockOccupationService.class);
  when(recovery.reconcileOccupation(anyLong())).thenAnswer(call->{long orderId=call.getArgument(0);recoveryOrders.add(orderId);var actual=app.getBean(SkuStockOccupationService.class).reconcileOccupation(orderId);recoveryOutcomes.add(actual);return actual;});
  return new ScopedJob(new OrderTimeoutJob(scoped,app.getBean(OrderMapper.class),orderService,
          app.getBean(OrderSkuOccupationMapper.class),recovery),discoveredOwned,outcomes,recoveryOrders,recoveryOutcomes);
 }

 @Test @Order(1) void cancellationRollbackThenPendingStockRecoveryCommitsExactlyOnce()throws Exception {
  var f=fixture(app,"cancel-rollback");account(f,400,100);stock(f,0);var made=ok(create(f,f.member(),"CR02-CANCEL-"+f.dish(),true));long order=made.path("id").asLong();String no=made.path("orderNo").asText();var j=fresh();
  assertEquals(0,status(order));assertEquals(400,j.queryForObject("SELECT frozen_principal FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(100,j.queryForObject("SELECT frozen_gift FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));
  var beforeUnauthorizedCancel=state(f,order);var unauthorizedCancel=http("POST","/mini/order/"+no+"/cancel",null,null,null);assertEquals(2001,unauthorizedCancel.path("code").asInt(),"Cancellation without a token must be denied by the real HTTP auth boundary");assertEquals(beforeUnauthorizedCancel,state(f,order),"Unauthenticated cancellation must leave order, assets, ledger, occupation, channels and session unchanged");event("TC-CR02-02-UNAUTHENTICATED-CANCEL",Map.of("order",order,"response",unauthorizedCancel,"before",beforeUnauthorizedCancel,"after",state(f,order),"identity","no authorization token"));
  j.update("UPDATE stored_account SET frozen_principal=0 WHERE member_id=?",f.actor().member());var before=state(f,order);
  var rejected=http("POST","/mini/order/"+no+"/cancel",f.member(),null,null);assertEquals(3000,rejected.path("code").asInt(),rejected.toString());assertEquals(before,state(f,order),"Failed unfreeze must roll back status, session, ledger and occupation atomically");
  event("TC-CR02-02-ZERO-UNFREEZE",Map.of("order",order,"before",before,"after",state(f,order),"response",rejected));
  j.update("UPDATE stored_account SET frozen_principal=400 WHERE member_id=?",f.actor().member());j.update("DELETE FROM sku_stock WHERE sku_id=?",f.sku());
  ok(http("POST","/mini/order/"+no+"/cancel",f.member(),null,null));assertEquals(4,status(order));assertEquals(400,j.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(100,j.queryForObject("SELECT gift_balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(0,j.queryForObject("SELECT frozen_principal FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(0,j.queryForObject("SELECT frozen_gift FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(2,j.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND biz_type=5 AND amount>0",Integer.class,f.actor().tenant()));assertEquals(400,j.queryForObject("SELECT amount FROM stored_flow WHERE merchant_id=? AND biz_type=5 AND account_type=1",Integer.class,f.actor().tenant()));assertEquals(100,j.queryForObject("SELECT amount FROM stored_flow WHERE merchant_id=? AND biz_type=5 AND account_type=2",Integer.class,f.actor().tenant()));assertEquals(1,((Number)occupation(order).get("release_target_qty")).intValue());assertEquals(0,((Number)occupation(order).get("refunded_qty")).intValue());
  var stable=state(f,order);assertThrows(BizException.class,()->recover(f,order));assertEquals(stable,state(f,order),"Missing stock cannot undo settled cancellation");
  stock(f,0);assertThrows(BizException.class,()->recover(f,order));assertEquals(0,((Number)occupation(order).get("refunded_qty")).intValue());
  j.update("UPDATE sku_stock SET sold_qty=1 WHERE sku_id=?",f.sku());long occ=j.queryForObject("SELECT id FROM order_sku_occupation WHERE order_id=?",Long.class,order);String trigger="qa_cr02_restore_"+occ;
  assertEquals(0,triggerCount("check-before-install",trigger));
  try{
   rootSql("install-ledger-write-fault","CREATE TRIGGER "+trigger+" BEFORE UPDATE ON order_sku_occupation FOR EACH ROW BEGIN IF OLD.id="+occ+" AND NEW.refunded_qty>OLD.refunded_qty THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='CR02_QA_LEDGER_FAULT'; END IF; END;");
   assertEquals(1,triggerCount("check-after-install",trigger),"Root must see the exact test trigger after installation");
   Exception error=assertThrows(Exception.class,()->recover(f,order));assertTrue(error.toString().contains("CR02_QA_LEDGER_FAULT"),error.toString());assertEquals(1,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=?",Integer.class,f.sku()));assertEquals(0,((Number)occupation(order).get("refunded_qty")).intValue());event("TC-CR02-04-LEDGER-ROLLBACK",Map.of("order",order,"occupation",occupation(order),"soldQty",1,"fault","actual BEFORE UPDATE SIGNAL after stock write"));
  }finally{rootSql("remove-ledger-write-fault","DROP TRIGGER IF EXISTS "+trigger+";");assertEquals(0,triggerCount("check-after-removal",trigger),"Root must confirm the test trigger is absent");}
  long stockId=j.queryForObject("SELECT id FROM sku_stock WHERE merchant_id=? AND sku_id=? AND stock_date=?",Long.class,f.actor().tenant(),f.sku(),LocalDate.now(ZoneId.of("Asia/Shanghai")));
  int initialStockVersion=j.queryForObject("SELECT version FROM sku_stock WHERE id=?",Integer.class,stockId);
  var beforeRecovery=state(f,order);var pool=Executors.newFixedThreadPool(2);java.sql.Connection stockHolder=null;Future<RecoveryCall> firstRecovery=null,secondRecovery=null;Map<String,Object> stockWait=Map.of(),orderWait=Map.of();boolean lockWaitObserved=false;
  try{
   stockHolder=OpeningProductionTestSupport.source().getConnection();stockHolder.setAutoCommit(false);long holderConnection;
   try(var q=stockHolder.createStatement();var rs=q.executeQuery("SELECT CONNECTION_ID()")){assertTrue(rs.next());holderConnection=rs.getLong(1);}
   try(var q=stockHolder.prepareStatement("SELECT id FROM sku_stock FORCE INDEX (PRIMARY) WHERE id=? AND merchant_id=? AND sku_id=? AND stock_date=? FOR UPDATE")){
    q.setLong(1,stockId);q.setLong(2,f.actor().tenant());q.setLong(3,f.sku());q.setObject(4,LocalDate.now(ZoneId.of("Asia/Shanghai")));try(var rs=q.executeQuery()){assertTrue(rs.next());assertEquals(stockId,rs.getLong(1));assertFalse(rs.next());}
   }
   recoveryLockOrderId=order;firstRecoveryConnection.set(0);secondRecoveryConnection.set(0);
   firstRecovery=pool.submit(()->{Thread.currentThread().setName("cr02-recovery-first");return new RecoveryCall(0,recover(f,order));});
   long waitUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(firstRecoveryConnection.get()==0&&System.nanoTime()<waitUntil)Thread.sleep(10);assertNotEquals(0,firstRecoveryConnection.get(),"First recovery must acquire the exact order lock before attempting stock");
   stockWait=awaitExactWait("sku_stock",stockId,holderConnection,firstRecoveryConnection.get());
   long firstConnection=Long.parseLong(stockWait.get("waiterConnection").toString());assertFalse(firstRecovery.isDone());
   assertEquals(Long.toString(firstRecoveryConnection.get()),Long.toString(firstConnection));
   secondRecovery=pool.submit(()->{Thread.currentThread().setName("cr02-recovery-second");return new RecoveryCall(0,recover(f,order));});
   waitUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(secondRecoveryConnection.get()==0&&System.nanoTime()<waitUntil)Thread.sleep(10);assertNotEquals(0,secondRecoveryConnection.get(),"Second recovery must request the exact order lock");
   orderWait=awaitExactWait("order",order,firstConnection,secondRecoveryConnection.get());long secondConnection=Long.parseLong(orderWait.get("waiterConnection").toString());
   assertNotEquals(firstConnection,secondConnection);assertFalse(firstRecovery.isDone());assertFalse(secondRecovery.isDone());
   assertEquals(beforeRecovery,state(f,order),"Stock holder keeps both real recovery transactions pending before commit");
   assertEquals(1,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE id=?",Integer.class,stockId));assertEquals(initialStockVersion,j.queryForObject("SELECT version FROM sku_stock WHERE id=?",Integer.class,stockId));
   event("TC-CR02-04-LOCK-WAITS",Map.of("order",order,"stockId",stockId,"stockHolderConnection",holderConnection,"firstRecovery",stockWait,"secondRecovery",orderWait,"firstAndSecondArePending",true,"scope","Exact owned PRIMARY-key stock and order lock waits observed via root socket; two real Spring REQUIRES_NEW recovery calls"));
   lockWaitObserved=true;
  }finally{
   try{if(stockHolder!=null){try{stockHolder.rollback();}finally{stockHolder.close();}}}
   finally{
    recoveryLockOrderId=0;
    if(lockWaitObserved)pool.shutdown();else pool.shutdownNow();
    if(!lockWaitObserved){if(firstRecovery!=null&&!firstRecovery.isDone())firstRecovery.cancel(true);if(secondRecovery!=null&&!secondRecovery.isDone())secondRecovery.cancel(true);}
    if(!pool.awaitTermination(12,TimeUnit.SECONDS)){pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS),"Recovery workers must terminate after stock holder release");}
   }
  }
  assertNotNull(firstRecovery);assertNotNull(secondRecovery);var firstResult=firstRecovery.get(15,TimeUnit.SECONDS);var secondResult=secondRecovery.get(15,TimeUnit.SECONDS);
   for(var call:List.of(firstResult,secondResult)){assertEquals(1,call.result().requestedQty());assertEquals(1,call.result().restoredQty());assertEquals(0,call.result().pendingQty());}
   assertEquals(0,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE id=?",Integer.class,stockId));assertEquals(initialStockVersion+1,j.queryForObject("SELECT version FROM sku_stock WHERE id=?",Integer.class,stockId));
   assertEquals(1,((Number)occupation(order).get("release_target_qty")).intValue());assertEquals(1,((Number)occupation(order).get("refunded_qty")).intValue());
   var afterRecovery=state(f,order);assertEquals(beforeRecovery.get("order"),afterRecovery.get("order"));assertEquals(beforeRecovery.get("account"),afterRecovery.get("account"));assertEquals(beforeRecovery.get("flows"),afterRecovery.get("flows"));assertEquals(beforeRecovery.get("payments"),afterRecovery.get("payments"));assertEquals(beforeRecovery.get("session"),afterRecovery.get("session"));
   event("TC-CR02-04-CONCURRENT-RECOVERY-RESULT",Map.of("order",order,"results",List.of(firstResult,secondResult),"soldQty",0,"stockVersionBefore",initialStockVersion,"stockVersionAfter",initialStockVersion+1,"occupation",occupation(order),"boundary","Observed B waiting for A on exact order row while A waited for held exact stock row; one stock mutation committed"));
  assertEquals(0,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=?",Integer.class,f.sku()));assertEquals(1,((Number)occupation(order).get("refunded_qty")).intValue());assertEquals(0,recover(f,order).pendingQty());
  var beforeRepeatCancel=state(f,order);
  assertNotEquals(0,http("POST","/mini/order/"+no+"/cancel",f.member(),null,null).path("code").asInt());
  assertEquals(beforeRepeatCancel,state(f,order),"Repeat cancellation must leave both unfreeze rows and all order state intact");
  save("cr02-cancel-recovery",Map.of("result","PASS","order",order,"after",state(f,order),"stock",j.queryForList("SELECT * FROM sku_stock WHERE sku_id=?",f.sku()),"boundary","Actual HTTP created and cancelled; local corruption controls and SQL trigger scoped to exact owned row; two concurrent recovery proxies; no external payment"));
 }

 record RecoveryCall(long connection,SkuStockOccupationService.ReleaseResult result){}

 static List<Map<String,Object>> exactWaits(String table,long key,long blocker,Long waiter){
  String safeTable=table.equals("order")||table.equals("sku_stock")?table:null;assertNotNull(safeTable);
  String sql="SELECT rt.PROCESSLIST_ID waiterConnection,bt.PROCESSLIST_ID blockerConnection,w.REQUESTING_ENGINE_TRANSACTION_ID waiterTransaction,w.BLOCKING_ENGINE_TRANSACTION_ID blockerTransaction,r.OBJECT_SCHEMA,r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_TYPE,r.LOCK_MODE,r.LOCK_STATUS,r.LOCK_DATA FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE=w.ENGINE AND r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE=w.ENGINE AND b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=w.REQUESTING_THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=w.BLOCKING_THREAD_ID WHERE r.OBJECT_SCHEMA='audit_cr02_20261202' AND r.OBJECT_NAME='"+safeTable+"' AND r.INDEX_NAME='PRIMARY' AND r.LOCK_TYPE='RECORD' AND r.LOCK_STATUS='WAITING' AND r.LOCK_DATA='"+key+"' AND b.OBJECT_SCHEMA='audit_cr02_20261202' AND b.OBJECT_NAME='"+safeTable+"' AND b.INDEX_NAME='PRIMARY' AND b.LOCK_TYPE='RECORD' AND b.LOCK_DATA='"+key+"' AND bt.PROCESSLIST_ID="+blocker+(waiter==null?"":" AND rt.PROCESSLIST_ID="+waiter);
  try{String output=rootRead(sql);if(output.isBlank())return List.of();var lines=output.strip().split("\\R");var rows=new ArrayList<Map<String,Object>>();for(String line:lines){String[] f=line.split("\\t",-1);if(f.length!=11)throw new AssertionError("Unexpected lock observation shape: "+output);var row=new LinkedHashMap<String,Object>();for(int i=0;i<f.length;i++)row.put(List.of("waiterConnection","blockerConnection","waiterTransaction","blockerTransaction","schema","table","index","lockType","lockMode","lockStatus","lockData").get(i),f[i]);rows.add(row);}return rows;}catch(Exception error){throw new AssertionError("Root read-only lock observation failed",error);}
 }
 static Map<String,Object> awaitExactWait(String table,long key,long blocker,Long waiter)throws Exception{
  long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(System.nanoTime()<until){var rows=exactWaits(table,key,blocker,waiter);if(!rows.isEmpty()){var row=rows.get(0);assertEquals("audit_cr02_20261202",row.get("schema"));assertEquals(table,row.get("table"));assertEquals("PRIMARY",row.get("index"));assertEquals("RECORD",row.get("lockType"));assertEquals("WAITING",row.get("lockStatus"));assertEquals(Long.toString(key),row.get("lockData"));assertEquals(Long.toString(blocker),row.get("blockerConnection"));assertNotEquals(row.get("waiterConnection"),row.get("blockerConnection"));assertNotEquals(row.get("waiterTransaction"),row.get("blockerTransaction"));return row;}Thread.sleep(35);}throw new AssertionError("No exact observed InnoDB "+table+" PRIMARY record waiter for key "+key+" blocked by connection "+blocker);
 }
 static String rootRead(String sql)throws Exception{
  String schema=OpeningProductionTestSupport.expectedSchema();assertEquals("audit_cr02_20261202",schema);var p=new ProcessBuilder("/opt/homebrew/bin/mysql","--defaults-file="+OpeningProductionTestSupport.required("CR02_ROOT_CNF"),"--no-login-paths","--protocol=SOCKET","--socket="+OpeningProductionTestSupport.required("CR02_MYSQL_SOCKET"),"--database="+schema,"--batch","--raw","--skip-column-names","--connect-timeout=4","-e",sql).redirectErrorStream(true).start();
  if(!p.waitFor(3,TimeUnit.SECONDS)){p.destroyForcibly();throw new AssertionError("Read-only lock observer exceeded 3 seconds");}String output=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8);assertEquals(0,p.exitValue(),output);return output;
 }

 @Test @Order(2) void actualStoredRefundCommitsMoneyAndTargetBeforeMissingStockRestores()throws Exception {
  var f=fixture(app,"refund-target");account(f,5000);stock(f,0);var made=ok(create(f,f.member(),"CR02-REFUND-ORDER-"+f.dish(),true));long order=made.path("id").asLong();String no=made.path("orderNo").asText();var j=fresh();assertEquals(1,status(order));assertEquals(3200,j.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));
  long item=j.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,order);LocalDate yesterday=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1);j.update("UPDATE order_sku_occupation SET stock_date=? WHERE order_id=?",yesterday,order);j.update("DELETE FROM sku_stock WHERE sku_id=?",f.sku());
  var body=Map.of("orderNo",no,"items",List.of(Map.of("orderItemId",Long.toString(item),"qty",1)),"reason","CR02 independent real stored refund");String key="CR02-REFUND-"+order;var result=ok(http("POST","/admin/refund/apply",f.actor().token(),body,key));String refund=result.path("refundNo").asText();assertFalse(refund.isBlank());assertEquals(1,j.queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,refund));assertEquals(5000,j.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(6,status(order));assertEquals(1,((Number)occupation(order).get("release_target_qty")).intValue());assertEquals(0,((Number)occupation(order).get("refunded_qty")).intValue());
  assertThrows(BizException.class,()->recover(f,order));assertEquals(1,j.queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,refund));assertEquals(result,ok(http("POST","/admin/refund/apply",f.actor().token(),body,key)));
  j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?,?,9,1)",id(),f.actor().tenant(),f.sku(),yesterday);stock(f,7);j.update("UPDATE merchant SET status=0 WHERE id=?",f.actor().tenant());
  var insufficient=j.update("UPDATE sku_stock SET sold_qty=0 WHERE sku_id=? AND stock_date=?",f.sku(),yesterday);assertEquals(1,insufficient);assertThrows(BizException.class,()->recover(f,order));assertEquals(0,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=? AND stock_date=?",Integer.class,f.sku(),yesterday));assertEquals(1,((Number)occupation(order).get("release_target_qty")).intValue());assertEquals(0,((Number)occupation(order).get("refunded_qty")).intValue());
  j.update("UPDATE sku_stock SET sold_qty=1 WHERE sku_id=? AND stock_date=?",f.sku(),yesterday);var job=scopedJob(app,List.of(f.actor().tenant()));job.job().run();assertEquals(List.of(f.actor().tenant()),job.discoveredOwnedTenants().get(),"Real pending-settlement tenant discovery must include this disabled merchant's pending occupation");assertEquals(List.of(order),job.recoveryOrders());assertEquals(1,job.recoveryOutcomes().size());assertEquals(1,job.recoveryOutcomes().get(0).restoredQty());assertEquals(0,job.recoveryOutcomes().get(0).pendingQty());var repeated=recover(f,order);assertEquals(1,repeated.requestedQty());assertEquals(1,repeated.restoredQty());assertEquals(0,repeated.pendingQty());assertEquals(0,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=? AND stock_date=?",Integer.class,f.sku(),yesterday));assertEquals(7,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=? AND stock_date=?",Integer.class,f.sku(),yesterday.plusDays(1)));assertEquals(1,((Number)occupation(order).get("refunded_qty")).intValue());assertEquals(5000,j.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));
  event("TC-CR02-04-REFUND-TERMINAL-RECOVERY",Map.of("refund",j.queryForMap("SELECT refund_no,status,execution_phase,refund_amount FROM refund_order WHERE refund_no=?",refund),"order",order,"occupation",occupation(order),"stock",j.queryForList("SELECT stock_date,sold_qty FROM sku_stock WHERE sku_id=? ORDER BY stock_date",f.sku()),"merchantStatus",0,"boundary","Actual stored-only HTTP payment/refund, historical occupation date is explicit controlled input; real job discovers disabled tenant terminal order"));
 }

 static long pending(Fixture f,Long session,LocalDateTime created){long o=id();fresh().update("INSERT INTO `order`(id,merchant_id,shop_id,session_id,order_no,status,origin_amount,pay_amount,created_at) VALUES(?,?,?,?,?,0,0,0,?)",o,f.actor().tenant(),f.actor().shop(),session,"CR02JOB"+o,created);return o;}
 @Test @Order(3) void moreThanOnePageOfBadOrdersCannotStarveGoodOrderOrOtherTenant()throws Exception {
  var a=fixture(app,"job-page");var b=fixture(app,"job-other");var created=LocalDateTime.now(TIME).minusHours(1);var bad=new ArrayList<Long>();for(int n=0;n<101;n++)bad.add(pending(a,-10L,created));long good=pending(a,a.session(),created),other=pending(b,b.session(),created);assertTrue(good>bad.get(100));
  Set<String> tenantAOrderNos=new LinkedHashSet<>();bad.forEach(x->tenantAOrderNos.add("CR02JOB"+x));tenantAOrderNos.add("CR02JOB"+good);
  var job=scopedJob(app,List.of(a.actor().tenant(),b.actor().tenant()));job.job().run();var firstAttempts=List.copyOf(job.expiryAttempts());assertEquals(Set.of(a.actor().tenant(),b.actor().tenant()),Set.copyOf(job.discoveredOwnedTenants().get()));var firstA=firstAttempts.stream().filter(x->tenantAOrderNos.contains(x.orderNo())).toList();assertEquals(102,firstA.size());for(int n=0;n<bad.size();n++){assertEquals("CR02JOB"+bad.get(n),firstA.get(n).orderNo(),"Actual per-tenant job call sequence must prove the keyset tail is reached");assertEquals("FAILED",firstA.get(n).outcome());}assertEquals("CR02JOB"+good,firstA.get(101).orderNo());assertEquals(OrderService.ExpiryCancellation.CANCELLED.name(),firstA.get(101).outcome());var firstB=firstAttempts.stream().filter(x->x.orderNo().equals("CR02JOB"+other)).toList();assertEquals(1,firstB.size());assertEquals(OrderService.ExpiryCancellation.CANCELLED.name(),firstB.get(0).outcome());assertEquals(4,status(good));assertEquals(4,status(other));assertEquals(101,fresh().queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=? AND status=0 AND session_id=-10",Integer.class,a.actor().tenant()));
  long repaired=bad.get(0);assertEquals(1,fresh().update("UPDATE `order` SET session_id=? WHERE id=? AND merchant_id=?",a.session(),repaired,a.actor().tenant()));
  job.job().run();var secondAttempts=List.copyOf(job.expiryAttempts().subList(firstAttempts.size(),job.expiryAttempts().size()));
  assertEquals(bad.size(),secondAttempts.size());
  assertEquals("CR02JOB"+repaired,secondAttempts.get(0).orderNo());assertEquals(OrderService.ExpiryCancellation.CANCELLED.name(),secondAttempts.get(0).outcome());
  for(int n=1;n<bad.size();n++){assertEquals("CR02JOB"+bad.get(n),secondAttempts.get(n).orderNo());assertEquals("FAILED",secondAttempts.get(n).outcome());}
  assertTrue(secondAttempts.stream().noneMatch(x->x.orderNo().equals("CR02JOB"+good)||x.orderNo().equals("CR02JOB"+other)),"Previously cancelled orders are no longer pending scan candidates");
  assertEquals(4,status(repaired));assertEquals(4,status(good));assertEquals(4,status(other));assertEquals(100,fresh().queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=? AND status=0 AND session_id=-10",Integer.class,a.actor().tenant()));assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id IN (?,?)",Integer.class,a.actor().tenant(),b.actor().tenant()));
  event("TC-CR02-03-PAGINATION",Map.of("badIds",bad,"repairedId",repaired,"sameTenantGood",good,"otherTenantGood",other,"firstAttempts",firstAttempts,"secondAttempts",secondAttempts,"after",fresh().queryForList("SELECT merchant_id,status,COUNT(*) rows_count FROM `order` WHERE merchant_id IN (?,?) GROUP BY merchant_id,status",a.actor().tenant(),b.actor().tenant()),"boundary","Real original job/mapper transaction proxies; exact per-tenant visit/outcome sequence, >100 page tail, repaired bad fact retry; tenant order unconstrained"));
 }

 static final class LocalPrepayGateway implements AutoCloseable {
  final HttpServer server;final List<Map<String,Object>> calls=new CopyOnWriteArrayList<>();
  LocalPrepayGateway()throws Exception{
   server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   server.createContext("/v3/pay/transactions/jsapi",exchange->{
    try{var request=JSON.readTree(exchange.getRequestBody().readAllBytes());
     calls.add(Map.of("method",exchange.getRequestMethod(),"outTradeNo",request.path("out_trade_no").asText(),"amount",request.path("amount").path("total").asInt(),"expireAt",request.path("time_expire").asText()));
     byte[] response=JSON.writeValueAsBytes(Map.of("prepay_id","CR02-LOCAL-PREPAY"));exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);
    }catch(Exception e){exchange.sendResponseHeaders(500,-1);throw new RuntimeException(e);}finally{exchange.close();}
   });server.start();
  }
  String baseUrl(){return "http://127.0.0.1:"+server.getAddress().getPort();}
  public void close(){server.stop(0);}
 }

 @Test @Order(4) void firstPrepayCommitAfterTimeoutCandidateObservationKeepsOrderPending()throws Exception{
  var f=fixture(app,"prepay-deadline-race");account(f,100);stock(f,0);
  var made=ok(create(f,f.member(),"CR02-PREPAY-RACE-"+f.dish(),true));long order=made.path("id").asLong();String no=made.path("orderNo").asText();var j=fresh();
  int expectedWxpay=j.queryForObject("SELECT wxpay_amount FROM `order` WHERE id=?",Integer.class,order);assertTrue(expectedWxpay>0,"race fixture requires a real channel-payment amount");
  LocalDateTime deadlineNow=LocalDateTime.ofInstant(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS),ZoneId.of("Asia/Shanghai"));
  Instant previousTime=TIME.value;
  TIME.value=deadlineNow.atZone(ZoneId.of("Asia/Shanghai")).toInstant();j.update("UPDATE `order` SET created_at=? WHERE id=?",deadlineNow.minusMinutes(16),order);
  assertEquals(0,status(order));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM payment_order WHERE order_no=?",Integer.class,no));
  var candidateRead=new CountDownLatch(1);var releaseTask=new CountDownLatch(1);var result=new AtomicReference<OrderService.ExpiryCancellation>();var actualOrderService=app.getBean(OrderService.class);
  var pausingOrderService=mock(OrderService.class);
  when(pausingOrderService.cancelIfExpired(no)).thenAnswer(call->{
   var candidate=fresh().queryForMap("SELECT id,status,created_at FROM `order` WHERE id=?",order);
   int paymentCount=fresh().queryForObject("SELECT COUNT(*) FROM payment_order WHERE order_no=?",Integer.class,no);
   assertEquals(0,((Number)candidate.get("status")).intValue());assertEquals(deadlineNow.minusMinutes(16),localDateTime(candidate.get("created_at")));assertEquals(0,paymentCount);
   event("TC-CR02-05-STALE-CANDIDATE",Map.of("order",order,"createdAt",String.valueOf(candidate.get("created_at")),"paymentCount",paymentCount,"observedBeforeLock","true"));candidateRead.countDown();
   assertTrue(releaseTask.await(30,TimeUnit.SECONDS),"prepay must commit before the timeout transaction is released");
   var outcome=actualOrderService.cancelIfExpired(no);result.set(outcome);return outcome;
  });
  var realPlatform=app.getBean(PlatformMerchantService.class);var ownedPlatform=mock(PlatformMerchantService.class);
  when(ownedPlatform.merchantIdsWithPendingSettlement()).thenAnswer(call->realPlatform.merchantIdsWithPendingSettlement().stream().filter(x->x.equals(f.actor().tenant())).toList());
  var job=new OrderTimeoutJob(ownedPlatform,app.getBean(OrderMapper.class),pausingOrderService,app.getBean(OrderSkuOccupationMapper.class),app.getBean(SkuStockOccupationService.class));
  var task=Executors.newSingleThreadExecutor();var prepayGateway=(com.dining.saas.module.pay.gateway.HttpWxPayGateway)app.getBean(WxPayGateway.class);String previousHost=(String)org.springframework.test.util.ReflectionTestUtils.getField(prepayGateway,"host");
  try(var local=new LocalPrepayGateway()){
   org.springframework.test.util.ReflectionTestUtils.setField(prepayGateway,"host",local.baseUrl());
   var jobRun=task.submit(()->{job.run();return null;});
   assertTrue(candidateRead.await(20,TimeUnit.SECONDS),"real job must load the old status=0 candidate before prepay begins");
   TIME.value=deadlineNow.atZone(ZoneId.of("Asia/Shanghai")).toInstant();
   var prepared=ok(http("POST","/mini/order/"+no+"/prepay",f.member(),null,null));
   var payment=j.queryForMap("SELECT payment_no,status,expire_at,amount FROM payment_order WHERE order_no=?",no);
   LocalDateTime expire=localDateTime(payment.get("expire_at"));
   assertEquals(0,((Number)payment.get("status")).intValue());assertEquals(expectedWxpay,((Number)payment.get("amount")).intValue(),"Fixture must actually enter wxpay prepay rather than create a stored-only order");assertEquals(deadlineNow.plusMinutes(15),expire,"first-prepay transaction must commit the fixed future window");assertTrue(expire.isAfter(deadlineNow));
   assertEquals(payment.get("payment_no"),prepared.path("paymentNo").asText());assertEquals(expire,LocalDateTime.parse(prepared.path("expireAt").asText()));
   assertEquals(1,local.calls.size());assertEquals("POST",local.calls.get(0).get("method"));assertEquals(payment.get("payment_no"),local.calls.get(0).get("outTradeNo"));assertNotEquals(no,local.calls.get(0).get("outTradeNo"));assertEquals(expectedWxpay,local.calls.get(0).get("amount"));assertEquals(expire,OffsetDateTime.parse((String)local.calls.get(0).get("expireAt")).toLocalDateTime());
   event("TC-CR02-05-PREPAY-COMMITTED",Map.of("order",order,"payment",payment,"localGateway",local.calls,"commitObservedByFreshConnection","true","externalPayment","none"));
   releaseTask.countDown();jobRun.get(30,TimeUnit.SECONDS);
   assertEquals(OrderService.ExpiryCancellation.NOT_EXPIRED,result.get());
   assertTrue(realPlatform.merchantIdsWithPendingSettlement().contains(f.actor().tenant()),"Order remains pending and its tenant remains in the real settlement scan");
   assertEquals(0,status(order));assertEquals(expire,j.queryForObject("SELECT expire_at FROM payment_order WHERE order_no=?",LocalDateTime.class,no));
   assertEquals(100,j.queryForObject("SELECT frozen_principal FROM stored_account WHERE member_id=?",Integer.class,f.actor().member()));
   assertEquals(1,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=?",Integer.class,f.sku()));
   assertEquals(0,((Number)occupation(order).get("release_target_qty")).intValue());assertEquals(0,((Number)occupation(order).get("refunded_qty")).intValue());
   assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND biz_type=5",Integer.class,f.actor().tenant()));
   event("TC-CR02-05-RESULT",Map.of("order",order,"status",status(order),"expireAt",expire,"stockSoldQty",1,"occupation",occupation(order),"taskOutcome","locks order then reads newly committed future payment expiry; no cancellation/release"));
  }finally{
   releaseTask.countDown();task.shutdown();
   try{if(!task.awaitTermination(15,TimeUnit.SECONDS)){task.shutdownNow();assertTrue(task.awaitTermination(5,TimeUnit.SECONDS),"Timeout worker must exit during cleanup");}}
   finally{org.springframework.test.util.ReflectionTestUtils.setField(prepayGateway,"host",previousHost);TIME.value=previousTime;}
  }
 }

 static Map<String,Object> raceSnapshot(Fixture f,long order,long logId){
  var j=fresh();var rows=new LinkedHashMap<String,Object>();
  rows.put("order",j.queryForMap("SELECT * FROM `order` WHERE id=? AND merchant_id=?",order,f.actor().tenant()));
  rows.put("account",j.queryForList("SELECT * FROM stored_account WHERE merchant_id=?",f.actor().tenant()));
  rows.put("flows",j.queryForList("SELECT * FROM stored_flow WHERE merchant_id=? ORDER BY id",f.actor().tenant()));
  rows.put("channels",j.queryForList("SELECT * FROM order_payment WHERE order_id=? AND merchant_id=? ORDER BY id",order,f.actor().tenant()));
  rows.put("payment",j.queryForList("SELECT * FROM payment_order WHERE merchant_id=? AND order_no=(SELECT order_no FROM `order` WHERE id=?)",f.actor().tenant(),order));
  rows.put("refunds",j.queryForList("SELECT * FROM refund_order WHERE merchant_id=? AND order_no=(SELECT order_no FROM `order` WHERE id=?) ORDER BY id",f.actor().tenant(),order));
  rows.put("kitchen",j.queryForList("SELECT * FROM kitchen_order WHERE merchant_id=? AND order_id=? ORDER BY id",f.actor().tenant(),order));
  rows.put("kitchenItems",j.queryForList("SELECT i.* FROM kitchen_order_item i JOIN kitchen_order k ON k.id=i.kitchen_order_id AND k.merchant_id=i.merchant_id WHERE i.merchant_id=? AND k.order_id=? ORDER BY i.id",f.actor().tenant(),order));
  rows.put("occupation",j.queryForList("SELECT * FROM order_sku_occupation WHERE merchant_id=? AND order_id=? ORDER BY id",f.actor().tenant(),order));
  rows.put("stock",j.queryForList("SELECT * FROM sku_stock WHERE merchant_id=? AND sku_id=? ORDER BY stock_date,id",f.actor().tenant(),f.sku()));
  rows.put("session",j.queryForList("SELECT * FROM dining_session WHERE merchant_id=? AND id=?",f.actor().tenant(),f.session()));
  rows.put("notice",j.queryForList("SELECT id,merchant_id,notify_type,decrypt_status,process_status,biz_order_no,payment_no,wx_transaction_id,verified_amount,event_type,resource_id FROM wxpay_notify_log WHERE merchant_id=? AND id=?",f.actor().tenant(),logId));
  return rows;
 }

 static List<Map<String,Object>> observeRaceOrderWait(long order,long tenant,String orderNo,long paymentConnection,long waiterConnection)throws Exception{
  assertTrue(orderNo.matches("O[0-9]+"),"Synthetic order number must be safe for exact lock observation");
  long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
  while(System.nanoTime()<until){
   var rows=exactOrderNoWait(tenant,orderNo,paymentConnection,waiterConnection);
   var exact=rows.stream().filter(row->Objects.equals(row.get("schema"),"audit_cr02_20261202")
      &&Objects.equals(row.get("index"),"uk_merchant_order_no")
      &&Objects.equals(row.get("lockType"),"RECORD")&&Objects.equals(row.get("lockStatus"),"WAITING")
      &&Objects.toString(row.get("lockData"),"").startsWith(tenant+", '"+orderNo+"', ")
      &&Objects.equals(row.get("blockerConnection"),Long.toString(paymentConnection))).toList();
   if(exact.size()==1)return exact;
   Thread.sleep(35);
  }
  throw new AssertionError("The losing order action did not wait on the exact owned uk_merchant_order_no record; observed related waits="+observedConnectionWaits(paymentConnection,waiterConnection));
 }

 static List<Map<String,Object>> exactOrderNoWait(long tenant,String orderNo,long blocker,long waiter){
  String lockDataPattern="CONCAT("+tenant+", ', ', CHAR(39), '"+orderNo+"', CHAR(39), ', %')";
  String sql="SELECT rt.PROCESSLIST_ID waiterConnection,bt.PROCESSLIST_ID blockerConnection,w.REQUESTING_ENGINE_TRANSACTION_ID waiterTransaction,w.BLOCKING_ENGINE_TRANSACTION_ID blockerTransaction,r.OBJECT_SCHEMA,r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_TYPE,r.LOCK_MODE,r.LOCK_STATUS,r.LOCK_DATA FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE=w.ENGINE AND r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE=w.ENGINE AND b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=w.REQUESTING_THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=w.BLOCKING_THREAD_ID WHERE r.OBJECT_SCHEMA='audit_cr02_20261202' AND r.OBJECT_NAME='order' AND r.INDEX_NAME='uk_merchant_order_no' AND r.LOCK_TYPE='RECORD' AND r.LOCK_STATUS='WAITING' AND r.LOCK_DATA LIKE "+lockDataPattern+" AND b.OBJECT_SCHEMA='audit_cr02_20261202' AND b.OBJECT_NAME='order' AND b.INDEX_NAME='uk_merchant_order_no' AND b.LOCK_TYPE='RECORD' AND b.LOCK_DATA LIKE "+lockDataPattern+" AND bt.PROCESSLIST_ID="+blocker+" AND rt.PROCESSLIST_ID="+waiter;
  try{String output=rootRead(sql);if(output.isBlank())return List.of();var lines=output.strip().split("\\R");var names=List.of("waiterConnection","blockerConnection","waiterTransaction","blockerTransaction","schema","table","index","lockType","lockMode","lockStatus","lockData");var rows=new ArrayList<Map<String,Object>>();for(String line:lines){String[] fields=line.split("\\t",-1);if(fields.length!=names.size())throw new AssertionError("Unexpected exact orderNo lock observation: "+output);var row=new LinkedHashMap<String,Object>();for(int i=0;i<fields.length;i++)row.put(names.get(i),fields[i]);rows.add(row);}return rows;}catch(Exception error){throw new AssertionError("Root read-only orderNo lock observation failed",error);}
 }


 static String observedConnectionWaits(long blocker,long waiter)throws Exception{
  String sql="SELECT rt.PROCESSLIST_ID,bt.PROCESSLIST_ID,r.OBJECT_SCHEMA,r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_TYPE,r.LOCK_MODE,r.LOCK_STATUS,r.LOCK_DATA,b.OBJECT_NAME,b.INDEX_NAME,b.LOCK_TYPE,b.LOCK_MODE,b.LOCK_DATA FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE=w.ENGINE AND r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE=w.ENGINE AND b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=w.REQUESTING_THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=w.BLOCKING_THREAD_ID WHERE rt.PROCESSLIST_ID="+waiter+" OR bt.PROCESSLIST_ID="+waiter+" OR rt.PROCESSLIST_ID="+blocker+" OR bt.PROCESSLIST_ID="+blocker;
  return rootRead(sql);
 }

 record RaceOrderContext(Fixture fixture,long order,String orderNo,long logId,String transactionId,PaymentOrder payment){}

 RaceOrderContext prepayRaceFixture(String label)throws Exception{
  var f=fixture(app,label);account(f,400,100);stock(f,0);
  var made=ok(create(f,f.member(),"CR02-"+label+"-"+f.dish(),true));long order=made.path("id").asLong();String no=made.path("orderNo").asText();
  try(var local=new LocalPrepayGateway()){
   var gateway=(com.dining.saas.module.pay.gateway.HttpWxPayGateway)app.getBean(WxPayGateway.class);String previous=(String)org.springframework.test.util.ReflectionTestUtils.getField(gateway,"host");
   try{org.springframework.test.util.ReflectionTestUtils.setField(gateway,"host",local.baseUrl());var prepay=ok(http("POST","/mini/order/"+no+"/prepay",f.member(),null,null));assertEquals(1,local.calls.size());assertEquals("P",prepay.path("paymentNo").asText().substring(0,1));
    var payment=tenant(f.actor().tenant(),()->app.getBean(PaymentOrderMapper.class).findByOrderNo(no));assertNotNull(payment);assertEquals(prepay.path("paymentNo").asText(),payment.getPaymentNo());assertEquals(1300,payment.getAmount());assertEquals(payment.getPaymentNo(),local.calls.get(0).get("outTradeNo"));assertEquals(0,payment.getStatus());
    var j=fresh();long logId=id();String tx="CR02-RACE-TX-"+order;
    j.update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_token,notify_type,event_type,raw_body,decrypt_status,process_status) VALUES(?,?,?,1,'TRANSACTION.SUCCESS','{}',1,0)",logId,f.actor().tenant(),"CR02R"+order);
    tenant(f.actor().tenant(),()->{app.getBean(DiningPaymentNoticeTx.class).bind(payment,tx,payment.getAmount(),logId);return null;});
    var binding=j.queryForMap("SELECT merchant_id,notify_type,decrypt_status,process_status,biz_order_no,payment_no,wx_transaction_id,verified_amount FROM wxpay_notify_log WHERE id=?",logId);
    assertEquals(f.actor().tenant(),((Number)binding.get("merchant_id")).longValue());assertEquals(no,binding.get("biz_order_no"));assertEquals(payment.getPaymentNo(),binding.get("payment_no"));assertEquals(tx,binding.get("wx_transaction_id"));assertEquals(1300,((Number)binding.get("verified_amount")).intValue());
    event("TC-CR02-02-PREPAY-BOUND-SYNTHETIC-NOTICE",Map.of("order",order,"orderNo",no,"paymentNo",payment.getPaymentNo(),"amount",payment.getAmount(),"logId",logId,"transactionId",tx,"binding",binding,"externalWeChat","not called; synthetic already-verified fact after actual local HTTP prepay"));
    return new RaceOrderContext(f,order,no,logId,tx,payment);
   }finally{org.springframework.test.util.ReflectionTestUtils.setField(gateway,"host",previous);}
  }
 }
 void runCancelPaymentRace(String label,RaceGate winner)throws Exception{
  assertTrue(winner==RaceGate.PAYMENT||winner==RaceGate.CANCELLATION);RaceOrderContext race=prepayRaceFixture(label);var f=race.fixture();long order=race.order();String no=race.orderNo();long logId=race.logId();String tx=race.transactionId();PaymentOrder payment=race.payment();
  assertNotNull(payment);assertEquals(0,payment.getStatus());assertEquals(0,status(order));assertTrue(fresh().queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND biz_type=4",Integer.class,f.actor().tenant())==2);
  var before=state(f,order);var pool=Executors.newFixedThreadPool(2);raceGate=winner;raceGateOrderId=order;raceGateOrderNo=no;raceGateEntered=new CountDownLatch(1);raceGateRelease=new CountDownLatch(1);raceGateConnection.set(0);raceWaiterConnection.set(0);raceGateOwnerThread=null;
  Future<PayConfirmTxService.Outcome> paymentFuture=null;Future<JsonNode> cancelFuture=null;List<Map<String,Object>> lockWaits=List.of();boolean raceCompleted=false;
  try{
   if(winner==RaceGate.PAYMENT){
    paymentFuture=pool.submit(()->{Thread.currentThread().setName("cr02-race-payment-winner");return tenant(f.actor().tenant(),()->app.getBean(DiningPaymentNoticeTx.class).confirm(payment,tx,logId,"TRANSACTION.SUCCESS","CR02-LOCAL-VERIFIED"));});
    assertTrue(raceGateEntered.await(8,TimeUnit.SECONDS),"Payment transaction must win the pending-order CAS and reach the deterministic pre-commit gate");
    cancelFuture=pool.submit(()->{Thread.currentThread().setName("cr02-race-cancel-waiter");return http("POST","/mini/order/"+no+"/cancel",f.member(),null,null);});
   }else{
    cancelFuture=pool.submit(()->{Thread.currentThread().setName("cr02-race-cancel-winner");return http("POST","/mini/order/"+no+"/cancel",f.member(),null,null);});
    assertTrue(raceGateEntered.await(8,TimeUnit.SECONDS),"Cancellation transaction must win the pending-order CAS and reach the deterministic pre-commit gate");
    paymentFuture=pool.submit(()->{Thread.currentThread().setName("cr02-race-payment-waiter");return tenant(f.actor().tenant(),()->app.getBean(DiningPaymentNoticeTx.class).confirm(payment,tx,logId,"TRANSACTION.SUCCESS","CR02-LOCAL-VERIFIED"));});
   }
   long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(raceWaiterConnection.get()==0&&System.nanoTime()<until)Thread.sleep(10);
   long blocker=raceGateConnection.get(),waiter=raceWaiterConnection.get();assertNotEquals(0,blocker);assertNotEquals(0,waiter);
   lockWaits=observeRaceOrderWait(order,f.actor().tenant(),no,blocker,waiter);assertEquals(1,lockWaits.size());
   assertFalse(paymentFuture.isDone());assertFalse(cancelFuture.isDone());assertEquals(before,state(f,order),"The first winner transaction holds its updates uncommitted while the other side waits");
   event("TC-CR02-02-CANCEL-PAYMENT-LOCK-WAIT",Map.of("winner",winner.name(),"order",order,"orderNo",no,"paymentNo",payment.getPaymentNo(),"paymentConnection",blocker,"waiterConnection",waiter,"wait",lockWaits,"scope","Actual local prepay intent and authenticated cancel HTTP race a real synthetic verified callback confirmation; no outbound payment or refund dispatch"));
   raceGateRelease.countDown();
   assertNotNull(paymentFuture);assertNotNull(cancelFuture);
   if(winner==RaceGate.PAYMENT){
    assertEquals(PayConfirmTxService.Outcome.CONFIRMED,paymentFuture.get(15,TimeUnit.SECONDS));var rejected=cancelFuture.get(15,TimeUnit.SECONDS);assertEquals(3007,rejected.path("code").asInt(),rejected.toString());
   }else{
    var cancelled=cancelFuture.get(15,TimeUnit.SECONDS);assertEquals(0,cancelled.path("code").asInt(),cancelled.toString());assertEquals(PayConfirmTxService.Outcome.REFUND_LATE_PAYMENT,paymentFuture.get(15,TimeUnit.SECONDS));
   }
   var after=raceSnapshot(f,order,logId);var orderRow=fresh().queryForMap("SELECT status,paid_at,pay_amount,stored_principal_amount,stored_gift_amount,wxpay_amount FROM `order` WHERE id=?",order);var accountRow=fresh().queryForMap("SELECT balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE merchant_id=? AND member_id=?",f.actor().tenant(),f.actor().member());var channels=fresh().queryForList("SELECT pay_channel,amount,refunded_amount,status,trade_no FROM order_payment WHERE merchant_id=? AND order_id=? ORDER BY pay_channel",f.actor().tenant(),order);var flows=fresh().queryForList("SELECT biz_type,account_type,amount,idempotent_key FROM stored_flow WHERE merchant_id=? AND biz_no=? ORDER BY account_type,biz_type",f.actor().tenant(),no);var occupationAfter=occupation(order);int stockSold=fresh().queryForObject("SELECT sold_qty FROM sku_stock WHERE merchant_id=? AND sku_id=?",Integer.class,f.actor().tenant(),f.sku());
   if(winner==RaceGate.PAYMENT){
    assertEquals(1,((Number)orderRow.get("status")).intValue());assertNotNull(orderRow.get("paid_at"));assertEquals(0,((Number)accountRow.get("frozen_principal")).intValue());assertEquals(0,((Number)accountRow.get("frozen_gift")).intValue());assertEquals(0,((Number)accountRow.get("balance")).intValue());assertEquals(0,((Number)accountRow.get("gift_balance")).intValue());
    assertEquals(List.of(1,1,1),channels.stream().map(x->((Number)x.get("status")).intValue()).toList());assertEquals(List.of(1300,400,100),channels.stream().map(x->((Number)x.get("amount")).intValue()).toList());assertEquals(tx,channels.get(0).get("trade_no"));assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=? AND order_id=?",Integer.class,f.actor().tenant(),order));
    assertEquals(2,flows.size());assertTrue(flows.stream().allMatch(x->((Number)x.get("biz_type")).intValue()==4));assertEquals(0,((Number)occupationAfter.get("release_target_qty")).intValue());assertEquals(0,((Number)occupationAfter.get("refunded_qty")).intValue());assertEquals(1,stockSold);assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND order_no=?",Integer.class,f.actor().tenant(),no));
   }else{
    assertEquals(4,((Number)orderRow.get("status")).intValue());assertNull(orderRow.get("paid_at"));assertEquals(400,((Number)accountRow.get("balance")).intValue());assertEquals(100,((Number)accountRow.get("gift_balance")).intValue());assertEquals(0,((Number)accountRow.get("frozen_principal")).intValue());assertEquals(0,((Number)accountRow.get("frozen_gift")).intValue());
    assertTrue(channels.stream().allMatch(x->((Number)x.get("status")).intValue()==0&&x.get("trade_no")==null));assertEquals(4,flows.size());assertEquals(2,flows.stream().filter(x->((Number)x.get("biz_type")).intValue()==4&&((Number)x.get("amount")).intValue()<0).count());assertEquals(2,flows.stream().filter(x->((Number)x.get("biz_type")).intValue()==5&&((Number)x.get("amount")).intValue()>0).count());
    assertEquals(0,((Number)fresh().queryForObject("SELECT total_amount FROM dining_session WHERE id=?",Long.class,f.session())).intValue());assertEquals(1,((Number)occupationAfter.get("release_target_qty")).intValue());assertEquals(0,((Number)occupationAfter.get("refunded_qty")).intValue());assertEquals(1,stockSold);assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=? AND order_id=?",Integer.class,f.actor().tenant(),order));
    var refund=fresh().queryForMap("SELECT payment_no,refund_amount,wxpay_amount,cash_amount,stored_principal_amount,stored_gift_amount,status,execution_phase FROM refund_order WHERE merchant_id=? AND order_no=?",f.actor().tenant(),no);assertEquals(payment.getPaymentNo(),refund.get("payment_no"));assertEquals(1300,((Number)refund.get("refund_amount")).intValue());assertEquals(1300,((Number)refund.get("wxpay_amount")).intValue());assertEquals(0,((Number)refund.get("cash_amount")).intValue());assertEquals(0,((Number)refund.get("stored_principal_amount")).intValue());assertEquals(0,((Number)refund.get("stored_gift_amount")).intValue());assertEquals(0,((Number)refund.get("status")).intValue());assertEquals("CONFIRMED",refund.get("execution_phase"));
    var stable=after;assertEquals(PayConfirmTxService.Outcome.REFUND_LATE_PAYMENT,tenant(f.actor().tenant(),()->app.getBean(DiningPaymentNoticeTx.class).confirm(payment,tx,logId,"TRANSACTION.SUCCESS","CR02-LOCAL-VERIFIED")));assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND order_no=?",Integer.class,f.actor().tenant(),no));assertEquals(stable,raceSnapshot(f,order,logId),"Duplicate confirmed payment must not duplicate late compensation or mutate the cancelled order");after=stable;
   }
   event("TC-CR02-02-CANCEL-PAYMENT-RESULT",Map.of("winner",winner.name(),"order",order,"orderNo",no,"paymentNo",payment.getPaymentNo(),"outcome",winner==RaceGate.PAYMENT?"payment committed; cancel rejected 3007":"cancel committed; late payment confirmed and reserved one WX-only compensating refund","after",after,"noExternalWechat","true"));raceCompleted=true;
  }finally{
   if(raceGateRelease!=null)raceGateRelease.countDown();
   raceGate=RaceGate.NONE;raceGateOrderId=0;raceGateOrderNo=null;raceGateOwnerThread=null;raceGateEntered=null;raceGateRelease=null;raceWaiterConnection.set(0);raceGateConnection.set(0);
   if(raceCompleted)pool.shutdown();else pool.shutdownNow();
   if(!raceCompleted){if(paymentFuture!=null&&!paymentFuture.isDone())paymentFuture.cancel(true);if(cancelFuture!=null&&!cancelFuture.isDone())cancelFuture.cancel(true);}
   if(!pool.awaitTermination(15,TimeUnit.SECONDS)){pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS),"Cancel/payment race workers must terminate");}
  }
 }

 @Test @Order(5) void paymentCommitWinsRealCancellationRace()throws Exception{runCancelPaymentRace("cancel-payment-payment-wins",RaceGate.PAYMENT);}
 @Test @Order(6) void cancellationCommitWinsLatePaymentRaceAndRefundsOnce()throws Exception{runCancelPaymentRace("cancel-payment-cancel-wins",RaceGate.CANCELLATION);}
}
