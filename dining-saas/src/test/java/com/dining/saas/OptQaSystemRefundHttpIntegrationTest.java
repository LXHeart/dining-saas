package com.dining.saas;

import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OptQaSystemRefundHttpIntegrationTest extends OptQaSystemRefundSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void startApp()throws Exception{startChannel();app=start(Map.of("dining.pay.wxpay-host",channelHost()));}
 @AfterAll static void stop()throws Exception{try{if(app!=null)app.close();}finally{stopChannel();}event("SYSTEM_APP_STOP",Map.of("httpPort",port,"retainedDatabase",true));}
 static Map<String,Object> action(JsonNode c){return Map.of("requestId","oqact-"+id(),"expectedVersion",c.path("version").asLong());}
 @Test @Order(1) void realLatePaymentProducerToRecoverRefreshAndVerifiedExceptionClose()throws Exception{
  var l=late(app,"system first chain");var unchanged=assets(l);
  var view=ok(http("GET",systemPath(l),l.operator().token(),null,null));assertEquals("SYSTEM_LATE_PAYMENT",view.path("origin").asText());assertTrue(view.path("allowedActions").toString().contains("RECOVER"));
  String source="/admin/exception-sources/REFUND_PLAN/"+l.refundId();var src=ok(http("GET",source,l.operator().token(),null,null));assertEquals("SYSTEM_LATE_PAYMENT",src.path("knownFacts").path("origin").asText());assertTrue(src.path("allowedActions").toString().contains("OPEN_SYSTEM_REFUND"));
  var c=ok(http("POST",source+"/case",l.operator().token(),Map.of("requestId","case-"+id()),null));String casePath="/admin/exceptions/"+c.path("caseNo").asText();c=ok(http("POST",casePath+"/claim",l.operator().token(),action(c),null));
  var close=new LinkedHashMap<String,Object>(action(c));close.put("conclusion","cannot close before channel completion");assertEquals(3014,http("POST",casePath+"/close",l.operator().token(),close,null).path("code").asInt());
  var processing=ok(http("POST",systemPath(l)+"/recover",l.operator().token(),Map.of("planVersion",1),null));assertEquals(0,processing.path("status").asInt());assertEquals("PROCESSING",processing.path("channelStatus").asText());assertEquals(1,posts.get(l.refundNo()).get());assertNull(refundRead(l.refundNo()).get("completion_result"));assertEquals(unchanged,assets(l));
  statuses.put(l.refundNo(),"SUCCESS");var done=ok(http("POST",systemPath(l)+"/refresh",l.operator().token(),Map.of(),null));assertEquals(1,done.path("status").asInt());completed(l);assertEquals(unchanged,assets(l));assertEquals(1,posts.get(l.refundNo()).get());
  c=ok(http("GET",casePath,l.operator().token(),null,null));assertTrue(c.path("canClose").asBoolean(),c.toString());close=new LinkedHashMap<>(action(c));close.put("conclusion","original verified QUERY success, local cancellation assets unchanged");var closed=ok(http("POST",casePath+"/close",l.operator().token(),close,null));assertEquals("RESOLVED",closed.path("status").asText());
  var sql=fresh().queryForMap("SELECT case_no,status,resolved_source_version,evidence_json FROM exception_case WHERE case_no=?",closed.path("caseNo").asText());assertEquals("RESOLVED",sql.get("status"));assertNotNull(sql.get("resolved_source_version"));event("SYSTEM_EXCEPTION_CLOSED_SQL",Map.of("case",sql,"source",ok(http("GET",source,l.operator().token(),null,null))));
 }
 @Test @Order(2) void distinctValidSubjectsScopesAndFakeSystemStayRejected()throws Exception{
  var l=late(app,"system scope A");var other=late(app,"system scope B");
  // Both subjects are valid and can operate their own system plan before cross-target attempts.
  ok(http("GET",systemPath(l),l.operator().token(),null,null));ok(http("GET",systemPath(other),other.operator().token(),null,null));
  for(var pair:List.of(Map.entry(l,other.operator()),Map.entry(other,l.operator()))){var target=pair.getKey();var actor=pair.getValue();assertEquals(2003,http("GET",systemPath(target),actor.token(),null,null).path("code").asInt());assertEquals(2003,http("POST",systemPath(target)+"/recover",actor.token(),Map.of("planVersion",1),null).path("code").asInt());}
  long shop=id();fresh().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'other system shop',1)",shop,l.fixture().cashier().tenant());var foreignShop=staff(l.fixture().cashier().tenant(),shop,"other shop system","order:refund");
  for(var actor:List.of(foreignShop,l.fixture().cashier())){assertEquals(2003,http("GET",systemPath(l),actor.token(),null,null).path("code").asInt());assertEquals(2003,http("POST",systemPath(l)+"/refresh",actor.token(),Map.of(),null).path("code").asInt());}
  assertEquals(1000,http("POST",systemPath(l)+"/recover",l.operator().token(),Map.of("planVersion",1,"refundAmount",1),null).path("code").asInt());rejected(http("POST",systemPath(l)+"/recover",l.operator().token(),Map.of("planVersion",2),null));
  assertEquals(2003,http("GET","/admin/refund/"+l.refundNo(),l.operator().token(),null,null).path("code").asInt());
  // An ordinary real stored-value plan retains its employee owner and cannot use the system entry.
  String no=mini(l.fixture(),null,List.of(line(l.fixture().dishA(),l.fixture().skuA(),1))).path("orderNo").asText();var plan=ok(http("POST","/admin/refund/prepare",l.operator().token(),Map.of("orderNo",no,"reason","ordinary owner control"),"ordinary-"+id()));String regular=plan.path("refundNo").asText();
  ok(http("GET","/admin/refund/"+regular,l.operator().token(),null,null));assertEquals(2003,http("GET","/admin/refund/"+regular,l.fixture().refund().token(),null,null).path("code").asInt());assertEquals(2003,http("GET","/admin/refund/system/"+regular,l.operator().token(),null,null).path("code").asInt());
  // The ordinary 24-hex number above is only a routing rejection. Use a separate correctly
  // shaped 20-hex object to reach the real source predicate while preserving the owner control.
  var before=refundRead(regular);String fakeNo="R"+UUID.randomUUID().toString().replace("-","").substring(0,20);assertTrue(fakeNo.matches("R[0-9a-f]{20}"));
  fresh().update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,wxpay_amount,cash_amount,stored_principal_amount,stored_gift_amount,point_amount,actor_type,actor_id,execution_phase,plan_version,request_snapshot,reason) SELECT ?,merchant_id,order_no,?,payment_no,refund_amount,wxpay_amount,cash_amount,stored_principal_amount,stored_gift_amount,point_amount,'SYSTEM',NULL,'CONFIRMED',1,request_snapshot,'QA owned invalid system source' FROM refund_order WHERE refund_no=?",id(),fakeNo,regular);
  var fake=ok(http("GET","/admin/refund/system/"+fakeNo,l.operator().token(),null,null));assertEquals("LEGACY_UNVERIFIED",fake.path("origin").asText());assertEquals(1,fake.path("allowedActions").size());assertEquals("GET",fake.path("allowedActions").get(0).path("action").asText());assertEquals(3007,http("POST","/admin/refund/system/"+fakeNo+"/recover",l.operator().token(),Map.of("planVersion",1),null).path("code").asInt());
  assertEquals(before,refundRead(regular));assertEquals(0,number(refundRead(fakeNo),"status"));assertNull(refundRead(fakeNo).get("completion_result"));
  assertFalse(posts.containsKey(l.refundNo()));assertFalse(posts.containsKey(other.refundNo()));assertFalse(posts.containsKey(regular));assertFalse(posts.containsKey(fakeNo));event("SYSTEM_SCOPE_SOURCE_REJECTIONS_SQL",Map.of("first",refundRead(l.refundNo()),"other",refundRead(other.refundNo()),"ordinaryUnchanged",refundRead(regular),"fakeSource",refundRead(fakeNo),"fakeDiagnostic",fake));
 }
 @Test @Order(3) void realTenantRetryAndSignedCallbackRaceOriginalNumberWithoutSecondSend()throws Exception{
  var l=late(app,"system concurrent tenant retry");var unchanged=assets(l);var gate=new Gate();gates.put(l.refundNo(),gate);var executor=Executors.newSingleThreadExecutor();
  try{
   var pending=executor.submit(()->http("POST",systemPath(l)+"/recover",l.operator().token(),Map.of("planVersion",1),null));assertTrue(gate.entered.await(8,TimeUnit.SECONDS));
   // Independent connection can lock all business parents while the real HTTP gateway is blocked.
   try(var c=com.dining.saas.module.merchant.service.OpeningProductionTestSupport.source().getConnection()){
    c.setAutoCommit(false);c.setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_COMMITTED);
    for(String q:List.of("SELECT id FROM admin_user WHERE id="+l.operator().user()+" FOR UPDATE NOWAIT","SELECT id FROM dining_session WHERE id="+l.fixture().session()+" FOR UPDATE NOWAIT","SELECT id FROM `order` WHERE order_no='"+l.orderNo()+"' FOR UPDATE NOWAIT","SELECT id FROM refund_order WHERE refund_no='"+l.refundNo()+"' FOR UPDATE NOWAIT")){try(var s=c.createStatement()){s.executeQuery(q).close();}}
    event("NETWORK_HAS_NO_BUSINESS_LOCK",Map.of("refundNo",l.refundNo(),"separateConnection",true,"locked","actor/session/order/refund NOWAIT succeeded"));c.commit();
   }
   fresh().update("UPDATE refund_order SET created_at=DATE_SUB(NOW(3),INTERVAL 3 MINUTE) WHERE refund_no=?",l.refundNo());statuses.put(l.refundNo(),"SUCCESS");
   var cutoff=java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).minusMinutes(2);
   var ownScan=fresh().queryForList("SELECT id,merchant_id,refund_no FROM refund_order WHERE merchant_id=? AND status=0 AND created_at<? AND (execution_phase='CONFIRMED' OR (execution_phase='LEGACY' AND cash_amount=0 AND wxpay_amount>0)) ORDER BY id",l.fixture().cashier().tenant(),cutoff);
   assertEquals(1,ownScan.size());assertEquals(l.refundNo(),ownScan.get(0).get("refund_no"));
   String foreignSql="SELECT id,merchant_id,refund_no,status,execution_phase,channel_status,channel_result_json,completion_result,updated_at FROM refund_order WHERE merchant_id<>? AND status=0 ORDER BY id";var foreignBefore=fresh().queryForList(foreignSql,l.fixture().cashier().tenant());
   event("SYSTEM_RETRY_SCOPE_BEFORE",Map.of("invocation","real RefundService.retryStuck under TenantContext; global RefundRetryJob not invoked","tenant",l.fixture().cashier().tenant(),"cutoff",cutoff,"selected",ownScan,"protectedOtherPending",foreignBefore));
   TenantContext.supplyWithTenant(l.fixture().cashier().tenant(),()->{app.getBean(RefundService.class).retryStuck(cutoff);return null;});completed(l);assertEquals(1,posts.get(l.refundNo()).get());assertTrue(queries.get(l.refundNo()).get()>=1);
   assertEquals(foreignBefore,fresh().queryForList(foreignSql,l.fixture().cashier().tenant()));
   notifyHttp("/pay/refund-notify/"+l.notifyToken(),"REFUND.SUCCESS",channelFact(l,"SUCCESS",true));gate.release.countDown();ok(pending.get(12,TimeUnit.SECONDS));
   completed(l);assertEquals(unchanged,assets(l));assertEquals(1,posts.get(l.refundNo()).get());assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM refund_order_item WHERE refund_no=?",Long.class,l.refundNo()));event("SYSTEM_TENANT_RETRY_CALLBACK_RACE_FINISHED",Map.of("refund",refundRead(l.refundNo()),"postCount",posts.get(l.refundNo()).get(),"queryCount",queries.get(l.refundNo()).get(),"protectedOtherPendingUnchanged",foreignBefore));
  }finally{gate.release.countDown();gates.remove(l.refundNo());executor.shutdownNow();}
 }
 @Test @Order(4) void revocationDuringNetworkRejectsHumanResultAndTrustedCallbackFinishes()throws Exception{
  var l=late(app,"system revoke during network");var unchanged=assets(l);var gate=new Gate();gates.put(l.refundNo(),gate);var executor=Executors.newSingleThreadExecutor();
  try{
   var pending=executor.submit(()->http("POST",systemPath(l)+"/recover",l.operator().token(),Map.of("planVersion",1),null));assertTrue(gate.entered.await(8,TimeUnit.SECONDS));
   fresh().update("DELETE FROM admin_role_permission WHERE role_id=? AND perm_id=6",l.operator().role());gate.release.countDown();assertEquals(2003,pending.get(12,TimeUnit.SECONDS).path("code").asInt());assertEquals(0,number(refundRead(l.refundNo()),"status"));assertNull(refundRead(l.refundNo()).get("completion_result"));
   assertEquals(2003,http("GET",systemPath(l),l.operator().token(),null,null).path("code").asInt());assertEquals(2003,http("POST",systemPath(l)+"/recover",l.operator().token(),Map.of("planVersion",1),null).path("code").asInt());assertEquals(1,posts.get(l.refundNo()).get());
   notifyHttp("/pay/refund-notify/"+l.notifyToken(),"REFUND.SUCCESS",channelFact(l,"SUCCESS",true));completed(l);assertEquals(unchanged,assets(l));ok(http("GET",systemPath(l),l.fixture().refund().token(),null,null));event("SYSTEM_REVOKED_HUMAN_TRUSTED_CALLBACK",Map.of("revokedUser",l.operator().user(),"refund",refundRead(l.refundNo())));
  }finally{gate.release.countDown();gates.remove(l.refundNo());executor.shutdownNow();}
 }
}
