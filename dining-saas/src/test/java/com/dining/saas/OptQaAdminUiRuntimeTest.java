package com.dining.saas;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Finite QA-owned UI service. Only new fixtures on the registered OPT database. */
class OptQaAdminUiRuntimeTest extends OptQaSystemRefundSupport {
 @Test void serveSystemRefundForBrowser() throws Exception {
  Path privateDir=Path.of(Objects.requireNonNull(System.getenv("OPT_UI_PRIVATE_RUNTIME"))).toAbsolutePath();
  Files.createDirectories(privateDir); Files.setPosixFilePermissions(privateDir,PosixFilePermissions.fromString("rwx------"));
  assertFalse(Files.exists(privateDir.resolve("finish")),"Use a fresh private runtime directory");
  var priorPending=fresh().queryForList("SELECT id,merchant_id,refund_no,status,execution_phase,channel_status,channel_result_json,completion_result,updated_at FROM refund_order WHERE status=0 ORDER BY id");
  save("protected-pending-before",priorPending);
  startChannel();
  try(var app=start(Map.of("dining.pay.wxpay-host",channelHost()))){
   var late=late(app,"UI-OPT04-"+id()); var unchanged=assets(late);
   var observer=staff(late.fixture().cashier().tenant(),late.fixture().cashier().shop(),"UI exception observer no refund","exception:view");
   var secret=new LinkedHashMap<String,Object>();
   secret.put("operator",browserLogin(late.operator())); secret.put("observer",browserLogin(observer));
   secret.put("cashier",browserLogin(late.fixture().cashier())); secret.put("refund",browserLogin(late.fixture().refund()));
   long pu=id(),pr=id(); String pp=UUID.randomUUID()+"Aa!",pn="opui"+pu;
   fresh().update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,?,?,1)",pu,pn,new BCryptPasswordEncoder().encode(pp));
   fresh().update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,?,'OPT UI support observer',0)",pr,"opui"+pr);
   fresh().update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",id(),pu,pr);
   for(String permission:List.of("merchant:view","merchant:impersonate"))assertEquals(1,fresh().update("INSERT INTO platform_role_permission(id,role_id,perm_id) SELECT ?,?,id FROM platform_permission WHERE perm_code=?",id(),pr,permission));
   secret.put("platform",Map.of("username",pn,"password",pp));
   Path credentials=privateDir.resolve("credentials.json"); Files.createFile(credentials,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
   JSON.writerWithDefaultPrettyPrinter().writeValue(credentials.toFile(),secret);
   var ready=new LinkedHashMap<String,Object>();ready.put("baseUrl","http://127.0.0.1:"+port);ready.put("pid",ProcessHandle.current().pid());ready.put("tenant",late.fixture().cashier().tenant());ready.put("shop",late.fixture().cashier().shop());ready.put("table",late.fixture().table());ready.put("refundNo",late.refundNo());ready.put("orderNo",late.orderNo());ready.put("refundId",late.refundId());ready.put("operator",late.operator().user());ready.put("observer",observer.user());ready.put("platformUser",pu);ready.put("sourcePath","/exception-sources/REFUND_PLAN/"+late.refundId());ready.put("privateCredentials",credentials.toString());ready.put("controls",Map.of("success",privateDir.resolve("success").toString(),"snapshot",privateDir.resolve("snapshot").toString(),"finish",privateDir.resolve("finish").toString()));ready.put("expiresAt",Instant.now().plusSeconds(1800));ready.put("boundary","prod HTTP + TLS MySQL + actual gateway crypto, controlled loopback channel; no WeChat or real money");
   save("ui-ready",ready);event("UI_READY",ready);
   Instant deadline=Instant.now().plusSeconds(1800);boolean success=false;int snap=0;
   while(!Files.exists(privateDir.resolve("finish"))&&Instant.now().isBefore(deadline)){
    if(!success&&Files.exists(privateDir.resolve("success"))){statuses.put(late.refundNo(),"SUCCESS");success=true;event("UI_CHANNEL_QUERY_SUCCESS_ARMED",Map.of("refundNo",late.refundNo(),"noRequestSent",true));}
    if(Files.exists(privateDir.resolve("snapshot"))){snapshot(late,"ui-snapshot-"+(++snap));Files.delete(privateDir.resolve("snapshot"));}
    Thread.sleep(250);
   }
   snapshot(late,"ui-end");
   assertTrue(Files.exists(privateDir.resolve("finish")),"Finite UI lease expired");
   completed(late);assertEquals(unchanged,assets(late));assertEquals(1,posts.getOrDefault(late.refundNo(),new AtomicInteger()).get());
   assertTrue(queries.getOrDefault(late.refundNo(),new AtomicInteger()).get()>=1);
   assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM refund_order_item WHERE refund_no=?",Integer.class,late.refundNo()));
   var caseRow=fresh().queryForMap("SELECT case_no,status,resolved_source_version,evidence_json FROM exception_case WHERE merchant_id=? AND source_type='REFUND_PLAN' AND source_id=?",late.fixture().cashier().tenant(),Long.toString(late.refundId()));
   assertEquals("RESOLVED",caseRow.get("status"));assertNotNull(caseRow.get("resolved_source_version"));
   var after=fresh().queryForList("SELECT id,merchant_id,refund_no,status,execution_phase,channel_status,channel_result_json,completion_result,updated_at FROM refund_order WHERE status=0 AND merchant_id<>? ORDER BY id",late.fixture().cashier().tenant());
   assertEquals(priorPending,after);save("protected-pending-after",after);event("UI_FINAL_ASSERTIONS",Map.of("case",caseRow,"assetsUnchanged",true,"oldPendingUnchanged",true,"singleExternalPost",true));
  }finally{stopChannel();keys=null;Arrays.fill(API_KEY,(byte)0);Files.deleteIfExists(privateDir.resolve("credentials.json"));event("UI_RUNTIME_STOP",Map.of("httpPort",port,"privateCredentialsDeleted",true,"databaseRetained",true));}
 }
 static Map<String,Object> browserLogin(Staff actor)throws Exception {
  String password=UUID.randomUUID()+"Aa!";assertEquals(1,fresh().update("UPDATE admin_user SET password_hash=? WHERE id=? AND merchant_id=?",new BCryptPasswordEncoder().encode(password),actor.user(),actor.tenant()));
  return Map.of("merchantNo","OQ"+actor.tenant(),"username","oq"+actor.user(),"password",password);
 }
 static void snapshot(Late late,String name)throws Exception {
  save(name,Map.of("refund",refundRead(late.refundNo()),"assets",assets(late),"posts",posts.getOrDefault(late.refundNo(),new AtomicInteger()).get(),"queries",queries.getOrDefault(late.refundNo(),new AtomicInteger()).get(),"case",fresh().queryForList("SELECT case_no,status,resolved_source_version,evidence_json FROM exception_case WHERE merchant_id=? AND source_type='REFUND_PLAN' AND source_id=?",late.fixture().cashier().tenant(),Long.toString(late.refundId()))));
 }
}
