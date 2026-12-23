package com.dining.saas;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OptQaPlatformHttpIntegrationTest extends OptQaSupport {
 static ConfigurableApplicationContext app;
 record Platform(long user,long role,String token){}
 @BeforeAll static void startApp()throws Exception{app=start(Map.of());}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("PLATFORM_STOP",Map.of("httpPort",port,"retainedDatabase",true));}
 static Platform platform(boolean superRole,String...permissions)throws Exception{
  long user=id(),role=id();String pw=UUID.randomUUID()+"Aa!";var j=fresh();
  event("PLATFORM_FIXTURE_INTENT",Map.of("user",user,"role",role,"super",superRole,"permissions",permissions));
  j.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,?,?,1)",user,"oqp"+user,new BCryptPasswordEncoder().encode(pw));
  j.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,?,?,?)",role,"oqp"+role,"OPT QA platform",superRole?1:0);
  j.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",id(),user,role);
  for(String p:permissions)assertEquals(1,j.update("INSERT INTO platform_role_permission(id,role_id,perm_id) SELECT ?,?,id FROM platform_permission WHERE perm_code=?",id(),role,p));
  String token=ok(http("POST","/platform/login",null,Map.of("username","oqp"+user,"password",pw),null)).path("token").asText();assertFalse(token.isBlank());return new Platform(user,role,token);
 }
 static long merchant()throws Exception{long m=id();fresh().update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'OPT platform target',1)",m,"OP"+m);event("PLATFORM_MERCHANT_INTENT",Map.of("merchant",m));return m;}
 static long bill(long merchant,String month)throws Exception{long b=id();fresh().update("INSERT INTO platform_bill(id,bill_no,merchant_id,bill_month,package_code,amount,status) VALUES(?,?,?,?, 'SYNTHETIC',12345,0)",b,"OPB"+b,merchant,month);event("BILL_INTENT",Map.of("bill",b,"merchant",merchant,"amount",12345));return b;}
 static JsonNode paid(Platform p,long bill,String remark)throws Exception{return http("POST","/platform/bill/"+bill+"/paid",p.token,Map.of("remark",remark),null);}
 static long audit(long bill){return fresh().queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE target_type='platform_bill' AND target_id=? AND action='paid'",Long.class,bill);}
 static Map<String,Object> billRead(long b){return fresh().queryForMap("SELECT id,merchant_id,status,amount,paid_by,paid_at,remark FROM platform_bill WHERE id=?",b);}
 static void unpaid(long b){assertEquals(0,number(billRead(b),"status"));assertEquals(0,audit(b));}
 @Test @Order(1) void currentGrantAndSuperPositiveControlsThenEachRevocation()throws Exception{
  long m=merchant(),b=bill(m,"2026-01");var p=platform(false,"bill:view","bill:operate","merchant:view","merchant:edit","merchant:disable","merchant:impersonate");
  ok(http("GET","/platform/bill/list?merchantId="+m,p.token,null,null));ok(paid(p,b,"bank receipt QA"));ok(paid(p,b,"bank receipt QA"));assertEquals(1,audit(b));assertEquals(12345,number(billRead(b),"amount"));
  rejected(paid(p,b,"different intent"));assertEquals(1,audit(b));
  ok(http("PUT","/platform/merchant/"+m,p.token,Map.of("name","OPT edited"),null));assertEquals("OPT edited",fresh().queryForObject("SELECT name FROM merchant WHERE id=?",String.class,m));
  var closed=http("POST","/platform/merchant/"+m+"/impersonate",p.token,Map.of("reason","QA closed gate"),null);assertEquals(3013,closed.path("code").asInt());assertFalse(closed.path("data").has("token"));
  fresh().update("DELETE FROM platform_role_permission WHERE role_id=?",p.role);assertEquals(2003,http("GET","/platform/bill/list",p.token,null,null).path("code").asInt());rejected(paid(p,b,"bank receipt QA"));
  rejected(http("PUT","/platform/merchant/"+m,p.token,Map.of("name","must not change"),null));assertEquals("OPT edited",fresh().queryForObject("SELECT name FROM merchant WHERE id=?",String.class,m));
  var current=ok(http("GET","/platform/me",p.token,null,null));assertEquals(0,current.path("permissions").size());
  for(String drift:List.of("disabled","version","delete-role","super-downgrade")){
   var q=platform(drift.equals("super-downgrade"),"bill:view","bill:operate");long x=bill(m,"2026-0"+(List.of("disabled","version","delete-role","super-downgrade").indexOf(drift)+2));
   ok(http("GET","/platform/bill/list",q.token,null,null));
   if(drift.equals("disabled"))fresh().update("UPDATE platform_user SET status=0 WHERE id=?",q.user);
   if(drift.equals("version"))fresh().update("UPDATE platform_user SET token_version=token_version+1 WHERE id=?",q.user);
   if(drift.equals("delete-role"))fresh().update("DELETE FROM platform_role WHERE id=?",q.role);
   if(drift.equals("super-downgrade")){fresh().update("DELETE FROM platform_role_permission WHERE role_id=?",q.role);fresh().update("UPDATE platform_role SET is_super=0 WHERE id=?",q.role);}
   rejected(http("GET","/platform/bill/list",q.token,null,null));rejected(paid(q,x,"deny "+drift));unpaid(x);event("CURRENT_AUTHORITY_REFUSED",Map.of("drift",drift,"user",q.user,"role",q.role,"bill",billRead(x)));
  }
  var s=platform(true);long sb=bill(m,"2026-06");ok(paid(s,sb,"valid super"));assertEquals(1,audit(sb));event("BILL_POSITIVE_SQL",Map.of("nonSuper",billRead(b),"super",billRead(sb)));
 }
 @Test @Order(2) void mandatoryAuditFailureRollsBackActualBillWrite()throws Exception{
  var p=platform(false,"bill:operate");long m=merchant(),b=bill(m,"2026-01");
  // Oversize IP crosses the controller and reaches the mandatory audit insert after the bill CAS.
  var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/platform/bill/"+b+"/paid")).timeout(Duration.ofSeconds(20)).header("Authorization","Bearer "+p.token).header("Content-Type","application/json").header("X-Forwarded-For","x".repeat(100)).POST(HttpRequest.BodyPublishers.ofString("{\"remark\":\"audit failure QA\"}")).build();
  var response=HttpClient.newHttpClient().send(req,HttpResponse.BodyHandlers.ofString());JsonNode result=JSON.readTree(response.body());rejected(result);unpaid(b);
  event("AUDIT_FAILURE_ROLLBACK",Map.of("http",response.statusCode(),"response",result,"bill",billRead(b),"auditCount",audit(b),"injection","100-char forwarded IP exceeds existing audit ip column; no DDL"));
  ok(paid(p,b,"after rollback"));assertEquals(1,audit(b));
 }
 static Connection holdMerchant(long m)throws Exception{
  var c=com.dining.saas.module.merchant.service.OpeningProductionTestSupport.source().getConnection();c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);c.setAutoCommit(false);
  try(var s=c.prepareStatement("SELECT id FROM merchant WHERE id=? FOR UPDATE")){s.setLong(1,m);s.executeQuery().close();}return c;
 }
 static List<Map<String,Object>> waitForMerchantQueries(int count)throws Exception {
  long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);List<Map<String,Object>> seen=List.of();
  while(System.nanoTime()<until){
   seen=fresh().queryForList("SHOW FULL PROCESSLIST").stream().filter(x->{String info=Objects.toString(x.get("Info"),"").toLowerCase();return info.contains("from merchant")&&info.contains("for update");}).toList();
   if(seen.size()>=count){event("BOUNDED_TWO_TRANSACTION_WAIT",Map.of("expected",count,"observed",seen));return seen;}Thread.sleep(40);
  }throw new AssertionError("Expected real blocked merchant SELECT transactions; observed="+seen);
 }
 @Test @Order(3) void sameIntentConcurrentTransactionsCommitOneAudit()throws Exception{
  var p=platform(false,"bill:operate");long m=merchant(),b=bill(m,"2026-01");var pool=Executors.newFixedThreadPool(2);var ready=new CountDownLatch(2);var release=new CountDownLatch(1);
  try(var lock=holdMerchant(m)){
   Callable<JsonNode> call=()->{ready.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));return paid(p,b,"concurrent same intent");};
   var a=pool.submit(call);var c=pool.submit(call);assertTrue(ready.await(5,TimeUnit.SECONDS));release.countDown();waitForMerchantQueries(2);unpaid(b);lock.commit();
   ok(a.get(15,TimeUnit.SECONDS));ok(c.get(15,TimeUnit.SECONDS));assertEquals(1,audit(b));assertEquals(1,number(billRead(b),"status"));event("CONCURRENT_SAME_INTENT_COMMITTED",Map.of("bill",billRead(b),"auditCount",audit(b)));
  }finally{pool.shutdownNow();}
 }
 @Test @Order(4) void revocationCommitsBeforeBlockedBusinessTransaction()throws Exception{
  var p=platform(false,"bill:operate");long m=merchant(),b=bill(m,"2026-01");var pool=Executors.newSingleThreadExecutor();
  try(var revoker=holdMerchant(m)){
   try(var s=revoker.prepareStatement("DELETE FROM platform_role_permission WHERE role_id=?")){s.setLong(1,p.role);s.executeUpdate();}
   // Read-committed live aspect sees the pre-commit grant; the business transaction then waits for parent lock.
   var pending=pool.submit(()->paid(p,b,"revocation race"));waitForMerchantQueries(1);unpaid(b);revoker.commit();var result=pending.get(15,TimeUnit.SECONDS);assertEquals(2003,result.path("code").asInt());unpaid(b);
   event("REVOCATION_WON_SQL",Map.of("bill",billRead(b),"auditCount",audit(b),"grantCount",fresh().queryForObject("SELECT COUNT(*) FROM platform_role_permission WHERE role_id=?",Long.class,p.role),"response",result));
  }finally{pool.shutdownNow();}
 }
 @Test @Order(5) void productionWriterOffHasLegalStatusPathAndCurrentPermissionGate()throws Exception{
  assertFalse(app.getBean(com.dining.saas.module.merchant.service.OpeningOnboardingTx.class).serviceEnabled());var p=platform(false,"merchant:disable");long m=merchant();
  ok(http("POST","/platform/merchant/"+m+"/disable",p.token,Map.of("reason","QA disable"),null));assertEquals(0,fresh().queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,m));
  ok(http("POST","/platform/merchant/"+m+"/enable",p.token,Map.of(),null));assertEquals(1,fresh().queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,m));
  fresh().update("DELETE FROM platform_role_permission WHERE role_id=?",p.role);assertEquals(2003,http("POST","/platform/merchant/"+m+"/disable",p.token,Map.of("reason","revoked"),null).path("code").asInt());assertEquals(1,fresh().queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,m));
  event("WRITER_OFF_STATUS_SQL",Map.of("merchant",fresh().queryForMap("SELECT id,status FROM merchant WHERE id=?",m),"audit",fresh().queryForList("SELECT action,target_id FROM platform_operation_log WHERE merchant_id=?",m)));
 }
}
