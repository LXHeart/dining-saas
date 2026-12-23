package com.dining.saas;

import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.SkuStockOccupationService;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Remaining planned controls only; independent full-main HTTP/TLS/MySQL, new owned rows. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class Cr02QaResumeTest extends Cr02QaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void up()throws Exception { app=start(); }
 @AfterAll static void down(){if(app!=null)app.close();}
 static int status(long id){return fresh().queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,id);}
 static Map<String,Object> snapshot(Fixture f,long order){
  var s=new LinkedHashMap<>(Cr02QaTransactionTest.state(f,order));
  s.put("stock",fresh().queryForList("SELECT * FROM sku_stock WHERE merchant_id=? ORDER BY id",f.actor().tenant()));
  s.put("paymentIntent",fresh().queryForList("SELECT * FROM payment_order WHERE merchant_id=? ORDER BY id",f.actor().tenant()));
  return s;
 }
 static void stock(Fixture f){Cr02QaTransactionTest.stock(f,0);}
 static void cancel(Fixture f,String no,String token)throws Exception {ok(http("POST","/mini/order/"+no+"/cancel",token,null,null));}
 static SkuStockOccupationService.ReleaseResult recover(Fixture f,long order)throws Exception {
  return tenant(f.actor().tenant(),()->app.getBean(SkuStockOccupationService.class).reconcileOccupation(order));
 }
 @Test @Order(1) void noStoredCancellationRejectsOtherValidOwnersAndDuplicateHasNoEffect()throws Exception {
  var f=fixture(app,"resume-no-stored");stock(f);var j=fresh();
  long member2=id();j.update("INSERT INTO member(id,merchant_id,openid,identity_appid,nickname,level,status) VALUES(?,?,?,?, 'CR02 other member',1,1)",member2,f.actor().tenant(),"other"+member2,f.appid());
  j.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'MEMBER',?)",id(),f.actor().tenant(),f.session(),member2);
  String token2=app.getBean(JwtUtil.class).generate(member2,TokenType.MEMBER,f.actor().tenant(),false,Set.of());
  var foreign=fixture(app,"resume-foreign-owner");stock(foreign);
  var original=ok(create(f,f.member(),"CR02-OWNER-"+f.dish(),false));long order=original.path("id").asLong();String no=original.path("orderNo").asText();
  var sameOwnerControl=ok(create(f,token2,"CR02-OWNER2-"+f.dish(),false));
  var foreignControl=ok(create(foreign,foreign.member(),"CR02-FOREIGN-"+foreign.dish(),false));
  var before=snapshot(f,order);
  for(var actor:List.of(Map.entry("same-tenant-other-member",token2),Map.entry("different-tenant-member",foreign.member()))){
   var response=http("POST","/mini/order/"+no+"/cancel",actor.getValue(),null,null);
   assertNotEquals(0,response.path("code").asInt());assertNotEquals(2001,response.path("code").asInt(),"Valid principals must reach ownership validation");
   assertEquals(before,snapshot(f,order));event("TC-CR02-02-VALID-FOREIGN-REJECTION",Map.of("identity",actor.getKey(),"order",order,"response",response,"after",snapshot(f,order)));
  }
  cancel(f,sameOwnerControl.path("orderNo").asText(),token2);assertEquals(4,status(sameOwnerControl.path("id").asLong()));
  cancel(foreign,foreignControl.path("orderNo").asText(),foreign.member());assertEquals(4,status(foreignControl.path("id").asLong()));
  cancel(f,no,f.member());assertEquals(4,status(order));
  assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM stored_account WHERE merchant_id=?",Integer.class,f.actor().tenant()));
  assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=?",Integer.class,f.actor().tenant()));
  assertEquals(1,j.queryForObject("SELECT release_target_qty FROM order_sku_occupation WHERE order_id=?",Integer.class,order));
  var committed=snapshot(f,order);var repeat=http("POST","/mini/order/"+no+"/cancel",f.member(),null,null);assertEquals(3007,repeat.path("code").asInt());assertEquals(committed,snapshot(f,order));
  event("TC-CR02-02-NO-STORED-AND-REPEAT",Map.of("order",order,"sameTenantControl",sameOwnerControl.path("id").asLong(),"foreignControl",foreignControl.path("id").asLong(),"repeat",repeat,"after",committed));
 }
 @Test @Order(2) void scopedTimeoutJobCancelsExpiredNoPaymentAndKeepsNotDueOrder()throws Exception {
  var f=fixture(app,"resume-timeout-controls");stock(f);var j=fresh();
  var expired=ok(create(f,f.member(),"CR02-EXPIRED-"+f.dish(),false));var future=ok(create(f,f.member(),"CR02-FUTURE-"+f.dish(),false));
  long expiredId=expired.path("id").asLong(),futureId=future.path("id").asLong();var now=LocalDateTime.ofInstant(TIME.instant(),ZoneId.of("Asia/Shanghai")).withNano(0);
  j.update("UPDATE `order` SET created_at=? WHERE id=?",now.minusMinutes(16),expiredId);j.update("UPDATE `order` SET created_at=? WHERE id=?",now.minusMinutes(1),futureId);
  assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=?",Integer.class,f.actor().tenant()));
  var futureOrder=j.queryForMap("SELECT * FROM `order` WHERE id=?",futureId);var futureOccupation=j.queryForMap("SELECT * FROM order_sku_occupation WHERE order_id=?",futureId);
  var scoped=Cr02QaTransactionTest.scopedJob(app,List.of(f.actor().tenant()));scoped.job().run();
  assertTrue(scoped.discoveredOwnedTenants().get().contains(f.actor().tenant()));assertEquals(4,status(expiredId));assertEquals(0,status(futureId));
  assertTrue(scoped.expiryAttempts().stream().anyMatch(x->x.orderNo().equals(expired.path("orderNo").asText())&&x.outcome().equals("CANCELLED")));
  assertEquals(futureOrder,j.queryForMap("SELECT * FROM `order` WHERE id=?",futureId));assertEquals(futureOccupation,j.queryForMap("SELECT * FROM order_sku_occupation WHERE order_id=?",futureId));
  assertEquals(1,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=?",Integer.class,f.sku()));assertEquals(1,j.queryForObject("SELECT refunded_qty FROM order_sku_occupation WHERE order_id=?",Integer.class,expiredId));
  event("TC-CR02-03-05-TIMEOUT-CONTROLS",Map.of("expiredOrder",expiredId,"notDueOrder",futureId,"attempts",scoped.expiryAttempts(),"afterExpired",snapshot(f,expiredId),"afterNotDue",snapshot(f,futureId)));
 }
 @Test @Order(3) void repeatedPrepayKeepsFirstDeadlineAndExpiryAtNowCancels()throws Exception {
  var f=fixture(app,"resume-prepay-controls");stock(f);var j=fresh();var made=ok(create(f,f.member(),"CR02-REPREPAY-"+f.dish(),false));long order=made.path("id").asLong();String no=made.path("orderNo").asText();
  var gateway=app.getBean(WxPayGateway.class);String previousHost=(String)ReflectionTestUtils.getField(gateway,"host");Instant previous=TIME.value;
  try(var local=new Cr02QaTransactionTest.LocalPrepayGateway()){
   ReflectionTestUtils.setField(gateway,"host",local.baseUrl());TIME.value=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
   var first=ok(http("POST","/mini/order/"+no+"/prepay",f.member(),null,null));var firstRow=j.queryForMap("SELECT payment_no,expire_at,status,amount FROM payment_order WHERE order_no=?",no);var expiry=j.queryForObject("SELECT expire_at FROM payment_order WHERE order_no=?",LocalDateTime.class,no);
   assertEquals(LocalDateTime.ofInstant(TIME.value,ZoneId.of("Asia/Shanghai")).plusMinutes(15),expiry);
   TIME.value=TIME.value.plusSeconds(120);var repeat=ok(http("POST","/mini/order/"+no+"/prepay",f.member(),null,null));assertEquals(firstRow,j.queryForMap("SELECT payment_no,expire_at,status,amount FROM payment_order WHERE order_no=?",no));assertEquals(first.path("paymentNo"),repeat.path("paymentNo"));assertEquals(first.path("expireAt"),repeat.path("expireAt"));assertEquals(2,local.calls.size());
   var before=snapshot(f,order);assertEquals(OrderService.ExpiryCancellation.NOT_EXPIRED,tenant(f.actor().tenant(),()->app.getBean(OrderService.class).cancelIfExpired(no)));assertEquals(before,snapshot(f,order));
   event("TC-CR02-05-REPREPAY-NO-EXTENSION",Map.of("order",order,"first",first,"repeat",repeat,"payment",firstRow,"localGatewayCalls",local.calls,"after",before));
   TIME.value=expiry.atZone(ZoneId.of("Asia/Shanghai")).toInstant();assertEquals(OrderService.ExpiryCancellation.CANCELLED,tenant(f.actor().tenant(),()->app.getBean(OrderService.class).cancelIfExpired(no)));assertEquals(4,status(order));assertEquals(expiry,j.queryForObject("SELECT expire_at FROM payment_order WHERE order_no=?",LocalDateTime.class,no));
   var cancelled=snapshot(f,order);assertNotEquals(0,http("POST","/mini/order/"+no+"/prepay",f.member(),null,null).path("code").asInt());assertEquals(cancelled,snapshot(f,order));assertEquals(2,local.calls.size(),"Cancelled order must not call gateway again");
   event("TC-CR02-05-EXACT-EXPIRY",Map.of("order",order,"expiry",expiry,"after",cancelled));
  }finally{ReflectionTestUtils.setField(gateway,"host",previousHost);TIME.value=previous;}
 }
 @Test @Order(4) void multiSkuFailureRollsBackAllRestockThenOriginalDateRecoversAndNoOccupationIsNoop()throws Exception {
  var f=fixture(app,"resume-multi-stock");stock(f);var j=fresh();long second=id();j.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'CR02-second',100,1)",second,f.actor().tenant(),f.dish());
  LocalDate today=LocalDate.now(ZoneId.of("Asia/Shanghai")),original=today.minusDays(1);j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?,?,9,0)",id(),f.actor().tenant(),second,today);
  var body=request(f,f.sku(),false);var firstLine=((List<?>)body.get("items")).get(0);body.put("items",List.of(firstLine,Map.of("dishId",Long.toString(f.dish()),"skuId",Long.toString(second),"qty",1,"specIds",List.of())));var quote=ok(http("POST","/mini/order/preview",f.member(),body,"CR02-MULTI-"+f.dish()));assertFalse(quote.path("quote").path("proof").asText().isBlank(),"Preview with the original intent key must issue a proof");body.put("quoteProof",quote.path("quote").path("proof").asText());var made=ok(http("POST","/mini/order/create",f.member(),body,"CR02-MULTI-"+f.dish()));long order=made.path("id").asLong();String no=made.path("orderNo").asText();
  assertEquals(2,j.queryForObject("SELECT COUNT(*) FROM order_sku_occupation WHERE order_id=?",Integer.class,order));j.update("UPDATE sku_stock SET stock_date=? WHERE merchant_id=?",original,f.actor().tenant());j.update("UPDATE order_sku_occupation SET stock_date=? WHERE order_id=?",original,order);
  j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?,?,9,3),(?,?,?,?,9,4)",id(),f.actor().tenant(),f.sku(),today,id(),f.actor().tenant(),second,today);
  var todayBefore=j.queryForList("SELECT * FROM sku_stock WHERE merchant_id=? AND stock_date=? ORDER BY sku_id",f.actor().tenant(),today);
  j.update("DELETE FROM sku_stock WHERE merchant_id=? AND sku_id=? AND stock_date=?",f.actor().tenant(),second,original);cancel(f,no,f.member());assertEquals(4,status(order));
  var beforeRecovery=snapshot(f,order);assertThrows(com.dining.saas.common.BizException.class,()->recover(f,order));assertEquals(beforeRecovery,snapshot(f,order),"First SKU update must roll back when second SKU is absent");
  event("TC-CR02-04-MULTI-SKU-FAILURE",Map.of("order",order,"missingSku",second,"originalDate",original,"after",beforeRecovery));
  j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?,?,9,1)",id(),f.actor().tenant(),second,original);
  assertEquals(0,recover(f,order).pendingQty());assertEquals(0,j.queryForObject("SELECT SUM(sold_qty) FROM sku_stock WHERE merchant_id=? AND stock_date=?",Integer.class,f.actor().tenant(),original));assertEquals(2,j.queryForObject("SELECT SUM(refunded_qty) FROM order_sku_occupation WHERE order_id=?",Integer.class,order));assertEquals(todayBefore,j.queryForList("SELECT * FROM sku_stock WHERE merchant_id=? AND stock_date=? ORDER BY sku_id",f.actor().tenant(),today));
  var restored=snapshot(f,order);assertEquals(0,recover(f,order).pendingQty());assertEquals(restored,snapshot(f,order));event("TC-CR02-04-MULTI-SKU-ORIGINAL-DATE-RECOVERY",Map.of("order",order,"after",restored));
  var unlimited=fixture(app,"resume-no-occupation");var unlimitedOrder=ok(create(unlimited,unlimited.member(),"CR02-UNLIMITED-"+unlimited.dish(),false));long oid=unlimitedOrder.path("id").asLong();assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM order_sku_occupation WHERE order_id=?",Integer.class,oid));cancel(unlimited,unlimitedOrder.path("orderNo").asText(),unlimited.member());assertEquals(4,status(oid));assertEquals(new SkuStockOccupationService.ReleaseResult(0,0,0),recover(unlimited,oid));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM sku_stock WHERE merchant_id=?",Integer.class,unlimited.actor().tenant()));event("TC-CR02-04-NO-OCCUPATION",Map.of("order",oid,"after",snapshot(unlimited,oid)));
 }
 @Test @Order(5) void partialRefundPreparesDurablePendingForFreshJvm()throws Exception {
  var f=fixture(app,"resume-partial-restart");Cr02QaTransactionTest.account(f,5000);stock(f);var j=fresh();
  var body=request(f,f.sku(),true);body.put("items",List.of(Map.of("dishId",Long.toString(f.dish()),"skuId",Long.toString(f.sku()),"qty",2,"specIds",List.of())));String orderKey="CR02-PARTIAL-"+f.dish();
  var quote=ok(http("POST","/mini/order/preview",f.member(),body,orderKey));assertFalse(quote.path("quote").path("proof").asText().isBlank());body.put("quoteProof",quote.path("quote").path("proof").asText());var made=ok(http("POST","/mini/order/create",f.member(),body,orderKey));long order=made.path("id").asLong();String no=made.path("orderNo").asText();
  assertEquals(1,status(order));assertEquals(1400,j.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(2,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=?",Integer.class,f.sku()));
  long item=j.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,order);LocalDate today=LocalDate.now(ZoneId.of("Asia/Shanghai")),original=today.minusDays(1);
  assertEquals(1,j.update("UPDATE order_sku_occupation SET stock_date=? WHERE order_id=?",original,order));assertEquals(1,j.update("DELETE FROM sku_stock WHERE merchant_id=? AND sku_id=?",f.actor().tenant(),f.sku()));
  j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?,?,9,3)",id(),f.actor().tenant(),f.sku(),today);
  var refundBody=Map.of("orderNo",no,"items",List.of(Map.of("orderItemId",Long.toString(item),"qty",1)),"reason","CR02 planned partial refund and restart recovery");String refundKey="CR02-PARTIAL-REFUND-"+order;
  var refunded=ok(http("POST","/admin/refund/apply",f.actor().token(),refundBody,refundKey));String refundNo=refunded.path("refundNo").asText();assertFalse(refundNo.isBlank());
  assertEquals(1,j.queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,refundNo));assertEquals(1800,j.queryForObject("SELECT refund_amount FROM refund_order WHERE refund_no=?",Long.class,refundNo));assertEquals(3200,j.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(1,status(order));
  assertEquals(1,j.queryForObject("SELECT refund_qty FROM order_item WHERE id=?",Integer.class,item));assertEquals(2,j.queryForObject("SELECT qty FROM order_sku_occupation WHERE order_id=?",Integer.class,order));assertEquals(1,j.queryForObject("SELECT release_target_qty FROM order_sku_occupation WHERE order_id=?",Integer.class,order));assertEquals(0,j.queryForObject("SELECT refunded_qty FROM order_sku_occupation WHERE order_id=?",Integer.class,order));
  var partial=snapshot(f,order);assertEquals(refunded,ok(http("POST","/admin/refund/apply",f.actor().token(),refundBody,refundKey)));assertEquals(partial,snapshot(f,order));assertThrows(com.dining.saas.common.BizException.class,()->recover(f,order));assertEquals(partial,snapshot(f,order));
  assertEquals(1,j.update("UPDATE merchant SET status=0 WHERE id=?",f.actor().tenant()));
  var handoff=new LinkedHashMap<String,Object>();handoff.put("producerPid",ProcessHandle.current().pid());handoff.put("producerStarted",ProcessHandle.current().info().startInstant().orElseThrow().toString());handoff.put("tenant",f.actor().tenant());handoff.put("order",order);handoff.put("orderNo",no);handoff.put("member",f.actor().member());handoff.put("sku",f.sku());handoff.put("session",f.session());handoff.put("refundNo",refundNo);handoff.put("originalDate",original.toString());handoff.put("today",today.toString());handoff.put("expectedBalance",3200);handoff.put("qty",2);handoff.put("target",1);handoff.put("actual",0);
  var path=java.nio.file.Path.of(System.getenv("CR02_PRIVATE_RUNTIME")).resolve("restart-objects.json");java.nio.file.Files.createFile(path,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));JSON.writerWithDefaultPrettyPrinter().writeValue(path.toFile(),handoff);
  event("TC-CR02-04-PARTIAL-REFUND-RESTART-PREPARED",Map.of("handoff",handoff,"privateInput",path.toString(),"after",snapshot(f,order),"refund",j.queryForMap("SELECT * FROM refund_order WHERE refund_no=?",refundNo),"boundary","Real stored-only two-item order and one-item HTTP refund; missing original stock is controlled fixture; no external channel"));
 }
 static Map<String,Object> restartState(com.fasterxml.jackson.databind.JsonNode input){
  long order=input.path("order").asLong(),tenantId=input.path("tenant").asLong();var j=fresh();var result=new LinkedHashMap<String,Object>();
  result.put("order",j.queryForMap("SELECT * FROM `order` WHERE id=? AND merchant_id=?",order,tenantId));result.put("refund",j.queryForMap("SELECT * FROM refund_order WHERE refund_no=? AND merchant_id=?",input.path("refundNo").asText(),tenantId));result.put("account",j.queryForList("SELECT * FROM stored_account WHERE merchant_id=?",tenantId));result.put("flows",j.queryForList("SELECT * FROM stored_flow WHERE merchant_id=? ORDER BY id",tenantId));result.put("channels",j.queryForList("SELECT * FROM order_payment WHERE order_id=? AND merchant_id=? ORDER BY id",order,tenantId));result.put("session",j.queryForMap("SELECT * FROM dining_session WHERE id=? AND merchant_id=?",input.path("session").asLong(),tenantId));result.put("occupation",j.queryForMap("SELECT * FROM order_sku_occupation WHERE order_id=? AND merchant_id=?",order,tenantId));result.put("stock",j.queryForList("SELECT * FROM sku_stock WHERE sku_id=? AND merchant_id=? ORDER BY stock_date",input.path("sku").asLong(),tenantId));return result;
 }
 @Test @Order(6) void freshJvmJobConsumesOriginalPartialRefundOnce()throws Exception {
  var path=java.nio.file.Path.of(Objects.requireNonNull(System.getenv("CR02_RESTART_INPUT"),"Explicit private producer object file required"));var input=JSON.readTree(path.toFile());long producer=input.path("producerPid").asLong();assertNotEquals(ProcessHandle.current().pid(),producer);assertFalse(ProcessHandle.of(producer).map(ProcessHandle::isAlive).orElse(false),"Original JVM must have exited before recovery");
  long tenantId=input.path("tenant").asLong(),order=input.path("order").asLong(),sku=input.path("sku").asLong();LocalDate original=LocalDate.parse(input.path("originalDate").asText()),today=LocalDate.parse(input.path("today").asText());var j=fresh();
  assertEquals(0,j.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,tenantId));assertEquals(1,status(order));assertEquals(1,j.queryForObject("SELECT status FROM refund_order WHERE refund_no=? AND merchant_id=?",Integer.class,input.path("refundNo").asText(),tenantId));assertEquals(3200,j.queryForObject("SELECT balance FROM stored_account WHERE merchant_id=?",Long.class,tenantId));assertEquals(1,j.queryForObject("SELECT release_target_qty FROM order_sku_occupation WHERE order_id=? AND merchant_id=?",Integer.class,order,tenantId));assertEquals(0,j.queryForObject("SELECT refunded_qty FROM order_sku_occupation WHERE order_id=? AND merchant_id=?",Integer.class,order,tenantId));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM sku_stock WHERE merchant_id=? AND sku_id=? AND stock_date=?",Integer.class,tenantId,sku,original));
  var beforeRepair=restartState(input);event("TC-CR02-04-FRESH-JVM-ORIGINAL-PENDING",Map.of("producerPid",producer,"consumerPid",ProcessHandle.current().pid(),"input",input,"before",beforeRepair));
  j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?,?,9,2)",id(),tenantId,sku,original);var before=restartState(input);
  var job=Cr02QaTransactionTest.scopedJob(app,List.of(tenantId));job.job().run();assertEquals(List.of(tenantId),job.discoveredOwnedTenants().get());assertEquals(List.of(order),job.recoveryOrders());assertEquals(1,job.recoveryOutcomes().size());assertEquals(new SkuStockOccupationService.ReleaseResult(1,1,0),job.recoveryOutcomes().get(0));assertEquals(1,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE merchant_id=? AND sku_id=? AND stock_date=?",Integer.class,tenantId,sku,original));assertEquals(3,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE merchant_id=? AND sku_id=? AND stock_date=?",Integer.class,tenantId,sku,today));assertEquals(1,j.queryForObject("SELECT refunded_qty FROM order_sku_occupation WHERE order_id=? AND merchant_id=?",Integer.class,order,tenantId));
  var after=restartState(input);for(String key:List.of("order","refund","account","flows","channels","session"))assertEquals(before.get(key),after.get(key),"Recovery must not replay financial facts: "+key);
  job.job().run();assertEquals(List.of(),job.discoveredOwnedTenants().get());assertEquals(List.of(order),job.recoveryOrders());assertEquals(after,restartState(input));
  event("TC-CR02-04-RESTART-PARTIAL-RECOVERY",Map.of("producerPid",producer,"consumerPid",ProcessHandle.current().pid(),"order",order,"tenant",tenantId,"after",after,"recoveryOrders",job.recoveryOrders(),"outcomes",job.recoveryOutcomes(),"secondScanOwnedTenants",job.discoveredOwnedTenants().get()));
 }


 static Map<String,Object> targetRegistrationState(Fixture f,long order){
  var result=new LinkedHashMap<>(snapshot(f,order));var j=fresh();long tenantId=f.actor().tenant();
  result.put("orderItems",j.queryForList("SELECT * FROM order_item WHERE order_id=? AND merchant_id=? ORDER BY id",order,tenantId));
  result.put("refunds",j.queryForList("SELECT * FROM refund_order WHERE merchant_id=? ORDER BY id",tenantId));
  result.put("refundItems",j.queryForList("SELECT * FROM refund_order_item WHERE merchant_id=? ORDER BY id",tenantId));
  result.put("kitchen",j.queryForList("SELECT * FROM kitchen_order WHERE order_id=? AND merchant_id=? ORDER BY id",order,tenantId));
  result.put("kitchenItems",j.queryForList("SELECT * FROM kitchen_order_item WHERE merchant_id=? ORDER BY id",tenantId));
  result.put("receipts",j.queryForList("SELECT * FROM idempotent_commit WHERE merchant_id=? ORDER BY id",tenantId));return result;
 }
 @Test @Order(7) void targetRegistrationSqlFailureRollsBackCancellationThenSameIntentSucceedsOnce()throws Exception {
  var f=fixture(app,"target-registration-rollback");Cr02QaTransactionTest.account(f,400,100);stock(f);var j=fresh();
  var made=ok(create(f,f.member(),"CR02-TARGET-CREATE-"+f.dish(),true));long order=made.path("id").asLong();String no=made.path("orderNo").asText();
  assertEquals(0,status(order));assertEquals(400,j.queryForObject("SELECT frozen_principal FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(100,j.queryForObject("SELECT frozen_gift FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));
  long occupation=j.queryForObject("SELECT id FROM order_sku_occupation WHERE order_id=? AND merchant_id=?",Long.class,order,f.actor().tenant());assertEquals(0,j.queryForObject("SELECT release_target_qty FROM order_sku_occupation WHERE id=?",Integer.class,occupation));
  String trigger="qa_cr02_target_"+id(),marker="CR02_QA_TARGET_"+order,intent="CR02-TARGET-CANCEL-"+order;
  String definition="CREATE TRIGGER "+trigger+" BEFORE UPDATE ON order_sku_occupation FOR EACH ROW BEGIN IF OLD.id="+occupation+" AND OLD.order_id="+order+" AND OLD.merchant_id="+f.actor().tenant()+" AND NEW.release_target_qty>OLD.release_target_qty THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='"+marker+"'; END IF; END;";
  var objects=Map.of("tenant",f.actor().tenant(),"order",order,"orderNo",no,"member",f.actor().member(),"sku",f.sku(),"session",f.session(),"occupation",occupation,"trigger",trigger,"marker",marker,"cancelIntent",intent);save("target-registration-objects",objects);
  var before=targetRegistrationState(f,order);long beforeConnection=fresh().queryForObject("SELECT CONNECTION_ID()",Long.class);save("target-registration-before",before);event("TC-CR02-04-TARGET-BASELINE",Map.of("objects",objects,"before",before,"freshConnection",beforeConnection));
  var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(com.dining.saas.common.GlobalExceptionHandler.class);
  var observed=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();observed.start();logger.addAppender(observed);
  try{
   Cr02QaTransactionTest.rootSql("target-trigger-install",definition);
   String installed=Cr02QaTransactionTest.rootSql("target-trigger-readback","SELECT TRIGGER_NAME,EVENT_MANIPULATION,EVENT_OBJECT_TABLE,ACTION_TIMING,ACTION_STATEMENT FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE() AND TRIGGER_NAME='"+trigger+"';");assertTrue(installed.contains(marker));assertTrue(installed.contains(Long.toString(occupation)));
   var rejected=http("POST","/mini/order/"+no+"/cancel",f.member(),null,intent);
   long afterConnection=fresh().queryForObject("SELECT CONNECTION_ID()",Long.class);var after=targetRegistrationState(f,order);save("target-registration-after-rejection",after);
   var errors=observed.list.stream().filter(x->x.getThrowableProxy()!=null).map(x->ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(x.getThrowableProxy())).filter(x->x.contains(marker)).toList();
   event("TC-CR02-04-TARGET-SQL-FAILURE",Map.of("objects",objects,"response",rejected,"before",before,"after",after,"beforeConnection",beforeConnection,"afterConnection",afterConnection,"triggerDefinition",definition,"serverExceptions",errors));
   assertEquals(5000,rejected.path("code").asInt(),rejected.toString());assertNotEquals(beforeConnection,afterConnection);assertFalse(errors.isEmpty(),"Unique SIGNAL must be observed in actual HTTP exception, not merely in trigger definition");assertTrue(errors.stream().anyMatch(x->x.contains("setReleaseTarget")&&x.contains("order_sku_occupation")),"Fault must be the target mapper update");
   assertEquals(before,after,"Target registration failure must roll back order, assets, both flows, channels, items, refunds, target, stock and receipts");
  }finally{
   try{Cr02QaTransactionTest.rootSql("target-trigger-remove","DROP TRIGGER IF EXISTS "+trigger+";");assertEquals("0",Cr02QaTransactionTest.rootSql("target-trigger-removed-check","SELECT COUNT(*) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE() AND TRIGGER_NAME='"+trigger+"';").strip());}
   finally{logger.detachAppender(observed);observed.stop();}
  }
  assertEquals(before,targetRegistrationState(f,order),"Removing the exact fault must not alter business facts");
  ok(http("POST","/mini/order/"+no+"/cancel",f.member(),null,intent));assertEquals(4,status(order));
  assertEquals(400,j.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(100,j.queryForObject("SELECT gift_balance FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));assertEquals(0,j.queryForObject("SELECT frozen_principal+frozen_gift FROM stored_account WHERE member_id=?",Long.class,f.actor().member()));
  assertEquals(2,j.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND biz_type=5",Integer.class,f.actor().tenant()));assertEquals(400,j.queryForObject("SELECT amount FROM stored_flow WHERE merchant_id=? AND biz_type=5 AND account_type=1",Long.class,f.actor().tenant()));assertEquals(100,j.queryForObject("SELECT amount FROM stored_flow WHERE merchant_id=? AND biz_type=5 AND account_type=2",Long.class,f.actor().tenant()));
  assertEquals(1,j.queryForObject("SELECT release_target_qty FROM order_sku_occupation WHERE id=?",Integer.class,occupation));assertEquals(0,j.queryForObject("SELECT refunded_qty FROM order_sku_occupation WHERE id=?",Integer.class,occupation));assertEquals(1,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=? AND merchant_id=?",Integer.class,f.sku(),f.actor().tenant()));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Integer.class,f.actor().tenant()));
  var committed=targetRegistrationState(f,order);save("target-registration-after-success",committed);var repeated=http("POST","/mini/order/"+no+"/cancel",f.member(),null,intent);assertEquals(3007,repeated.path("code").asInt());assertEquals(committed,targetRegistrationState(f,order));
  event("TC-CR02-04-TARGET-FAULT-REMOVED-SAME-INTENT",Map.of("objects",objects,"after",committed,"repeat",repeated,"boundary","Same original order and identical intent header; cancel API uses order state as natural idempotence, not a keyed replay receipt. Pending target is retained; no recovery job is run in this test."));
 }


 record IdentitySqlRead(long connectionId,Map<String,Object> state){}
 static Map<String,Object> rowDigest(List<Map<String,Object>> rows)throws Exception {
  var encoded=new ArrayList<String>();for(var row:rows)encoded.add(JSON.writeValueAsString(row));Collections.sort(encoded);
  String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(encoded)));
  return Map.of("rowCount",rows.size(),"sha256",digest);
 }
 /** One new physical connection after completed HTTP; hash every owned tenant row without disclosing secrets. */
 static IdentitySqlRead identityState(List<Long> tenants,String requestId)throws Exception {
  try(var connection=com.dining.saas.module.merchant.service.OpeningProductionTestSupport.source().getConnection()){
   var j=new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
   long connectionId=j.queryForObject("SELECT CONNECTION_ID()",Long.class);var state=new LinkedHashMap<String,Object>();
   var tables=j.queryForList("SELECT TABLE_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND COLUMN_NAME='merchant_id' ORDER BY TABLE_NAME",String.class);
   for(long tenantId:tenants){
    state.put(tenantId+"/merchant",rowDigest(j.queryForList("SELECT * FROM merchant WHERE id=?",tenantId)));
    for(String table:tables){assertTrue(table.matches("[a-z0-9_]+"));state.put(tenantId+"/"+table,rowDigest(j.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",tenantId)));}
   }
   if(requestId!=null)state.put("platformReceipt",j.queryForList("SELECT * FROM idempotent_commit WHERE merchant_id=0 AND biz_type='platform:onboarding:advance' AND JSON_UNQUOTE(JSON_EXTRACT(result_json,'$.requestId'))=? ORDER BY id",requestId));
   return new IdentitySqlRead(connectionId,state);
  }
 }
 static void unchangedIdentityState(String label,IdentitySqlRead before,IdentitySqlRead after)throws Exception {
  event(label,Map.of("before",before,"after",after));assertNotEquals(before.connectionId(),after.connectionId());assertEquals(before.state(),after.state(),"Completed HTTP must not change owned business rows or receipt");
 }
 static Map<String,Object> identityFacts(String token){
  var jwt=app.getBean(JwtUtil.class);var claims=jwt.parse(token);var user=jwt.toCurrentUser(claims);
  assertTrue(claims.getExpiration().toInstant().isAfter(Instant.now()));
  var facts=new LinkedHashMap<String,Object>();facts.put("userId",user.getUserId());facts.put("tenant",user.getMerchantId());facts.put("type",user.getTokenType().name());facts.put("super",user.isSuperAdmin());facts.put("version",user.getTokenVersion());facts.put("permissions",new TreeSet<>(user.getPermissions()));facts.put("expiresAt",claims.getExpiration().toInstant().toString());return facts;
 }
 static Map<String,Object> summaryBody(Fixture f){return Map.of("items",List.of(Map.of("dishId",Long.toString(f.dish()),"skuId",Long.toString(f.sku()),"qty",1,"specIds",List.of())));}
 static void assertOrdinarySummary(com.fasterxml.jackson.databind.JsonNode data,long expected){
  assertEquals(3,data.size());assertEquals(expected,data.path("originAmount").asLong());assertEquals(0,data.path("discountAmount").asLong());assertEquals(expected,data.path("payableAmount").asLong());
 }
 @Test @Order(8) void ordinaryPriceSummarySeparatesValidTenantIdentities()throws Exception {
  var a=fixture(app,"identity-summary-A");var b=fixture(app,"identity-summary-B");var j=fresh();
  assertEquals(1,j.update("UPDATE dish SET vip_price=NULL,name='CR02 ordinary A',price=2500 WHERE id=? AND merchant_id=?",a.dish(),a.actor().tenant()));
  String foreignName="CR02 private B "+b.dish();assertEquals(1,j.update("UPDATE dish SET vip_price=NULL,name=?,price=3700 WHERE id=? AND merchant_id=?",foreignName,b.dish(),b.actor().tenant()));
  var ownership=new ArrayList<Map<String,Object>>();
  for(var f:List.of(a,b)){
   var dish=j.queryForMap("SELECT d.id,d.merchant_id,d.shop_id,d.name,d.price,d.vip_price,d.status,s.id sku_id,s.merchant_id sku_merchant,s.dish_id,s.price_delta,s.status sku_status FROM dish d JOIN sku s ON s.dish_id=d.id WHERE d.id=? AND s.id=?",f.dish(),f.sku());
   assertNull(dish.get("vip_price"));assertEquals(f.actor().tenant(),((Number)dish.get("merchant_id")).longValue());assertEquals(f.actor().shop(),((Number)dish.get("shop_id")).longValue());assertEquals(f.actor().tenant(),((Number)dish.get("sku_merchant")).longValue());assertEquals(1,((Number)dish.get("status")).intValue());assertEquals(1,((Number)dish.get("sku_status")).intValue());assertEquals(0,((Number)dish.get("price_delta")).longValue());ownership.add(dish);
   var customer=j.queryForMap("SELECT id,merchant_id,appid,member_id,status,token_version FROM customer_identity WHERE id=?",f.customer());assertNull(customer.get("member_id"));assertEquals(1,((Number)customer.get("status")).intValue());assertEquals(f.actor().tenant(),((Number)customer.get("merchant_id")).longValue());
   event("TC-CR02-06-LEGAL-IDENTITIES",Map.of("customer",customer,"member",j.queryForMap("SELECT id,merchant_id,status,token_version FROM member WHERE id=?",f.actor().member()),"customerJwt",identityFacts(f.guest()),"memberJwt",identityFacts(f.member())));
  }
  assertNotEquals(a.actor().tenant(),b.actor().tenant());save("identity-summary-ownership",ownership);
  var tenants=List.of(a.actor().tenant(),b.actor().tenant());var baseline=identityState(tenants,null);save("identity-summary-before",baseline);
  for(var f:List.of(a,b))for(String token:List.of(f.guest(),f.member()))assertOrdinarySummary(ok(http("POST","/mini/cart/summary",token,summaryBody(f),null)),f==a?2500:3700);
  unchangedIdentityState("TC-CR02-06-FOUR-OWN-TENANT-CONTROLS",baseline,identityState(tenants,null));
  for(var identity:List.of(Map.entry("CUSTOMER",a.guest()),Map.entry("MEMBER",a.member()))){
   var before=identityState(tenants,null);var denied=http("POST","/mini/cart/summary",identity.getValue(),summaryBody(b),null);
   assertEquals(3000,denied.path("code").asInt(),denied.toString());assertEquals("菜品不存在",denied.path("msg").asText());assertTrue(denied.path("data").isNull()||denied.path("data").isMissingNode());assertFalse(denied.toString().contains(foreignName));assertFalse(denied.toString().contains("payableAmount"));assertFalse(denied.path("data").toString().contains("3700"));
   unchangedIdentityState("TC-CR02-06-FOREIGN-"+identity.getKey(),before,identityState(tenants,null));
   assertOrdinarySummary(ok(http("POST","/mini/cart/summary",identity.getValue(),summaryBody(a),null)),2500);
  }
  var after=identityState(tenants,null);unchangedIdentityState("TC-CR02-06-FINAL-READ",baseline,after);save("identity-summary-after",after);
  save("identity-summary-objects",Map.of("tenants",tenants,"aDish",a.dish(),"bDish",b.dish(),"aSku",a.sku(),"bSku",b.sku(),"scope","Ordinary price with vip_price SQL NULL; legal locally signed identities and actual HTTP/DB tenant enforcement, no native or WeChat login"));
 }
 static String platformLogin(String username,String password)throws Exception {return ok(http("POST","/platform/login",null,Map.of("username",username,"password",password),null)).path("token").asText();}
 static void assertRoleDenied(com.fasterxml.jackson.databind.JsonNode response){assertEquals(2003,response.path("code").asInt(),response.toString());assertTrue(response.path("data").isNull()||response.path("data").isMissingNode());assertFalse(response.toString().contains("SUCCEEDED"));assertFalse(response.toString().contains("merchantNo"));assertFalse(response.toString().contains("currentStep"));}
 static void assertSameReceipt(String path,String token,Map<String,Object> command,com.fasterxml.jackson.databind.JsonNode original)throws Exception {
  var lookup=ok(http("GET",path+"/advance-result?requestId="+command.get("requestId"),token,null,null));assertEquals("SUCCEEDED",lookup.path("state").asText());assertEquals(original,lookup.path("result"));
  assertEquals(original,ok(http("POST",path+"/advance",token,command,null)));
 }
 @Test @Order(9) void platformRoleRevocationBlocksSuccessfulOnboardingReplay()throws Exception {
  var j=fresh();long actor=id(),role=id();String username="cr02identity"+actor,password=UUID.randomUUID()+"Aa!";
  j.update("INSERT INTO platform_user(id,username,password_hash,real_name,status) VALUES(?,?,?,'CR02 identity operator',1)",actor,username,new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password));
  j.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,?,'CR02 identity role',0)",role,"CR02I"+role);j.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",id(),actor,role);
  long view=j.queryForObject("SELECT id FROM platform_permission WHERE perm_code='onboard:view'",Long.class),operate=j.queryForObject("SELECT id FROM platform_permission WHERE perm_code='onboard:operate'",Long.class);
  j.update("INSERT INTO platform_role_permission(id,role_id,perm_id) VALUES(?,?,?)",id(),role,view);
  var f=fixture(app,"identity-onboarding");long tenantId=f.actor().tenant();assertEquals(1,j.update("UPDATE merchant SET status=2 WHERE id=?",tenantId));assertEquals(1,j.update("UPDATE merchant_miniapp SET deployed_version=NULL WHERE merchant_id=?",tenantId));
  String path="/platform/onboarding/"+tenantId,requestId=UUID.randomUUID().toString();Map<String,Object> command=Map.of("requestId",requestId,"expectedStep",4,"action","INITIALIZE");
  var writerFlags=new LinkedHashMap<String,Object>();for(String flag:List.of("writer-w1a-enabled","writer-w1b-enabled","writer-w1c-enabled","writer-w2-enabled","writer-w3-enabled"))writerFlags.put(flag,app.getEnvironment().getProperty("dining.opening."+flag,Boolean.class,false));
  var writer=app.getBean(com.dining.saas.module.merchant.service.OpeningOnboardingTx.class);for(String field:List.of("tablesEnabled","menusEnabled","staffEnabled"))writerFlags.put("onboardingBean."+field,ReflectionTestUtils.getField(writer,field));
  writerFlags.put("serviceBean.enabled",ReflectionTestUtils.getField(app.getBean(com.dining.saas.module.merchant.service.OpeningServiceParticipant.class),"enabled"));save("identity-onboarding-writer-flags",writerFlags);
  save("identity-onboarding-objects",Map.of("actor",actor,"role",role,"tenant",tenantId,"requestId",requestId,"command",command,"writerFlags",writerFlags));
  String initial=platformLogin(username,password);var initialFacts=identityFacts(initial);assertEquals(false,initialFacts.get("super"));assertEquals(Set.of("onboard:view"),initialFacts.get("permissions"));
  assertEquals(4,ok(http("GET",path,initial,null,null)).path("currentStep").asInt());var before=identityState(List.of(tenantId),requestId);save("identity-onboarding-before",before);assertEquals(List.of(),before.state().get("platformReceipt"));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE user_id=? AND merchant_id=? AND module='onboard' AND action='advance'",Integer.class,actor,tenantId));
  assertRoleDenied(http("POST",path+"/advance",initial,command,null));assertRoleDenied(http("GET",path+"/advance-result?requestId="+requestId,initial,null,null));
  unchangedIdentityState("TC-CR02-07-VIEW-ONLY-INITIAL-DENIAL",before,identityState(List.of(tenantId),requestId));
  assertEquals(1,j.update("INSERT INTO platform_role_permission(id,role_id,perm_id) VALUES(?,?,?)",id(),role,operate));String authorized=platformLogin(username,password);
  var authorizedFacts=identityFacts(authorized);assertEquals(Set.of("onboard:view","onboard:operate"),authorizedFacts.get("permissions"));
  var succeeded=ok(http("POST",path+"/advance",authorized,command,null));assertEquals("SUCCEEDED",succeeded.path("outcome").asText());assertEquals(requestId,succeeded.path("requestId").asText());assertEquals(5,succeeded.path("detail").path("currentStep").asInt());assertEquals(tenantId,succeeded.path("detail").path("merchantId").asLong());
  assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM idempotent_commit WHERE merchant_id=0 AND biz_type='platform:onboarding:advance' AND JSON_UNQUOTE(JSON_EXTRACT(result_json,'$.requestId'))=?",Integer.class,requestId));
  assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE user_id=? AND merchant_id=? AND module='onboard' AND action='advance'",Integer.class,actor,tenantId));
  var committed=identityState(List.of(tenantId),requestId);save("identity-onboarding-committed",committed);assertSameReceipt(path,authorized,command,succeeded);
  unchangedIdentityState("TC-CR02-07-SAME-REQUEST-LEGAL-REPLAY",committed,identityState(List.of(tenantId),requestId));
  var actorBefore=j.queryForMap("SELECT id,status,token_version FROM platform_user WHERE id=?",actor);assertEquals(1,j.update("DELETE FROM platform_role_permission WHERE role_id=? AND perm_id=?",role,operate));
  var actorAfter=j.queryForMap("SELECT id,status,token_version FROM platform_user WHERE id=?",actor);assertEquals(actorBefore,actorAfter);assertEquals(authorizedFacts,identityFacts(authorized));
  assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM platform_role_permission WHERE role_id=? AND perm_id=?",Integer.class,role,operate));assertEquals(5,ok(http("GET",path,authorized,null,null)).path("currentStep").asInt());
  event("TC-CR02-07-LIVE-ROLE-REVOKED",Map.of("actorBefore",actorBefore,"actorAfter",actorAfter,"oldJwt",authorizedFacts,"livePermissions",j.queryForList("SELECT p.perm_code FROM platform_role_permission rp JOIN platform_permission p ON p.id=rp.perm_id WHERE rp.role_id=? ORDER BY p.perm_code",role)));
  assertRoleDenied(http("GET",path+"/advance-result?requestId="+requestId,authorized,null,null));assertRoleDenied(http("POST",path+"/advance",authorized,command,null));
  unchangedIdentityState("TC-CR02-07-OLD-SESSION-REVOKED-REPLAY",committed,identityState(List.of(tenantId),requestId));
  String freshView=platformLogin(username,password);var freshFacts=identityFacts(freshView);assertEquals(actor,((Number)freshFacts.get("userId")).longValue());assertEquals(Set.of("onboard:view"),freshFacts.get("permissions"));assertEquals(5,ok(http("GET",path,freshView,null,null)).path("currentStep").asInt());
  event("TC-CR02-07-FRESH-VALID-VIEW-ONLY",freshFacts);assertRoleDenied(http("GET",path+"/advance-result?requestId="+requestId,freshView,null,null));assertRoleDenied(http("POST",path+"/advance",freshView,command,null));
  unchangedIdentityState("TC-CR02-07-FRESH-SESSION-REVOKED-REPLAY",committed,identityState(List.of(tenantId),requestId));
  assertEquals(1,j.update("INSERT INTO platform_role_permission(id,role_id,perm_id) VALUES(?,?,?)",id(),role,operate));String restored=platformLogin(username,password);assertSameReceipt(path,restored,command,succeeded);
  var finalState=identityState(List.of(tenantId),requestId);unchangedIdentityState("TC-CR02-07-RESTORED-ROLE-ORIGINAL-RECEIPT",committed,finalState);save("identity-onboarding-final",finalState);
  event("TC-CR02-07-COMPLETED",Map.of("actor",actor,"tenant",tenantId,"requestId",requestId,"receipt",succeeded,"initialIdentity",initialFacts,"restoredIdentity",identityFacts(restored),"scope","Actual platform login, owned role grant/revoke DML, same command UUID; only recorded writer mode, no GUI or external channel"));
 }

}
