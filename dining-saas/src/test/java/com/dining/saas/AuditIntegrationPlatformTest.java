package com.dining.saas;
import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.module.platform.mapper.PlatformStatsMapper;
import com.dining.saas.module.report.mapper.AdminReportMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.AuditIntegrationAccessTest.*;
class AuditIntegrationPlatformTest {
 static final long T=8830000000L+1000*Integer.parseInt(System.getenv("DINING_AUDIT_FIXTURE_RUN")),P=T+1,M=T+2,B=T+3;
 @Intercepts(@Signature(type=Executor.class,method="query",args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class}))
 static class QueryObserver implements Interceptor {
  final List<String> ids=new CopyOnWriteArrayList<>();
  public Object intercept(Invocation i)throws Throwable {String id=((MappedStatement)i.getArgs()[0]).getId();if(id.contains("PlatformOnboardingMapper"))ids.add(id);return i.proceed();}
 }
 static Map<String,Object> merchantState(){return fresh().queryForMap("SELECT id,name,short_name,address,status,remark,updated_at FROM merchant WHERE id=?",M);}
 static List<Map<String,Object>> logs(){return fresh().queryForList("SELECT id,user_id,module,action,target_id,merchant_id,before_json,after_json FROM platform_operation_log WHERE merchant_id=? ORDER BY id",M);}
 static void fault(String action){long cutoff=fresh().queryForObject("SELECT COALESCE(MAX(id),0) FROM platform_operation_log",Long.class);fresh().execute("ALTER TABLE platform_operation_log ADD CONSTRAINT iq_platform_log CHECK (NOT (merchant_id="+M+" AND id>"+cutoff+" AND action='"+action+"'))");}
 static void restore()throws Exception{fresh().execute("ALTER TABLE platform_operation_log DROP CHECK iq_platform_log");event("FAULT_RESTORED",Map.of("remaining",fresh().queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_name='iq_platform_log'",Integer.class)));}
 @Test void realHttpAuditAtomicityBillRaceQueueAndWindow()throws Exception{
  var props=config(true);
  try(var ctx=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-platform",props))).run()){
   port=((ServletWebServerApplicationContext)ctx).getWebServer().getPort();var j=fresh();String pw=UUID.randomUUID()+"Aa!";
   assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
   j.update("INSERT INTO platform_user(id,username,password_hash,real_name,status) VALUES(?,?,?,'QA platform',1)",P,"iq-platform-"+P,new BCryptPasswordEncoder().encode(pw));j.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,1)",P+10,P);
   j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'QA platform merchant',1)",M,"IQP"+M);
   String token=http("POST","/platform/login",null,Map.of("username","iq-platform-"+P,"password",pw)).path("data").path("token").asText();assertFalse(token.isBlank());
   String control="QA\t\n\r\b\f\\\"name";
   assertEquals(0,http("PUT","/platform/merchant/"+M,token,Map.of("name",control)).path("code").asInt());
   var first=logs();var before=JSON.readTree(first.get(0).get("before_json").toString());var after=JSON.readTree(first.get(0).get("after_json").toString());assertTrue(before.get("address").isNull());assertTrue(after.get("address").isNull());assertEquals(control,after.path("name").asText());
   assertEquals(0,http("PUT","/platform/merchant/"+M,token,Map.of("address","street\n\t\"\\end")).path("code").asInt());assertEquals("street\n\t\"\\end",merchantState().get("address"));event("CONTROL_AND_NULL_AUDIT_SQL",logs());
   var old=merchantState();var oldLogs=logs();fault("edit");
   try{assertNotEquals(0,http("PUT","/platform/merchant/"+M,token,Map.of("name","must rollback")).path("code").asInt());assertEquals(old,merchantState());assertEquals(oldLogs,logs());event("EDIT_LATE_AUDIT_ROLLBACK_SQL",Map.of("merchant",merchantState(),"logs",logs()));}finally{restore();}
   // Shared audit consumer through the actual tracked status writer and production authority.
   fault("disable");try{assertNotEquals(0,http("POST","/platform/merchant/"+M+"/disable",token,Map.of("reason","faulted status change")).path("code").asInt());assertEquals(old,merchantState());assertEquals(oldLogs,logs());event("DISABLE_LATE_AUDIT_ROLLBACK_SQL",Map.of("merchant",merchantState(),"logs",logs()));}finally{restore();}
   assertEquals(0,http("POST","/platform/merchant/"+M+"/disable",token,Map.of("reason","QA shared consumer")).path("code").asInt());assertEquals(0,merchantState().get("status"));assertEquals(0,http("POST","/platform/merchant/"+M+"/enable",token,null).path("code").asInt());assertEquals(1,merchantState().get("status"));event("STATUS_SHARED_CONSUMER_SQL",Map.of("merchant",merchantState(),"logs",logs()));
   j.update("INSERT INTO platform_bill(id,bill_no,merchant_id,bill_month,package_code,amount,status) VALUES(?,?,?,'2026-11','IQ',12345,0)",B,"IQB"+B,M);
   fault("paid");try{assertNotEquals(0,http("POST","/platform/bill/"+B+"/paid",token,Map.of("remark","same intent")).path("code").asInt());assertEquals(0,j.queryForObject("SELECT status FROM platform_bill WHERE id=?",Integer.class,B));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE target_type='platform_bill' AND target_id=?",Integer.class,B));event("BILL_LATE_AUDIT_ROLLBACK_SQL",j.queryForMap("SELECT id,amount,status,paid_at,paid_by FROM platform_bill WHERE id=?",B));}finally{restore();}
   var pool=Executors.newFixedThreadPool(2);List<Map<String,Object>> waits=List.of();com.fasterxml.jackson.databind.JsonNode one,two;
   try(var lock=OpeningProductionTestSupport.source().getConnection()){
    lock.setAutoCommit(false);try(var s=lock.prepareStatement("SELECT id FROM platform_bill WHERE id=? FOR UPDATE")){s.setLong(1,B);try(var rs=s.executeQuery()){assertTrue(rs.next());}}
    var a=pool.submit(()->http("POST","/platform/bill/"+B+"/paid",token,Map.of("remark","same intent")));var b=pool.submit(()->http("POST","/platform/bill/"+B+"/paid",token,Map.of("remark","same intent")));
    try{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(System.nanoTime()<deadline){waits=j.queryForList("SELECT w.REQUESTING_ENGINE_TRANSACTION_ID trx,w.BLOCKING_ENGINE_TRANSACTION_ID blocker,l.OBJECT_NAME,l.LOCK_DATA,t.PROCESSLIST_ID connection_id FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON w.REQUESTING_ENGINE_LOCK_ID=l.ENGINE_LOCK_ID JOIN performance_schema.threads t ON w.REQUESTING_THREAD_ID=t.THREAD_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='platform_bill' AND l.LOCK_DATA=?",Long.toString(B));if(waits.stream().map(x->x.get("trx")).distinct().count()==2)break;Thread.sleep(40);}event("BILL_TWO_ACTUAL_TRANSACTIONS_WAITING",waits);}finally{lock.rollback();}
    one=a.get(25,TimeUnit.SECONDS);two=b.get(25,TimeUnit.SECONDS);event("BILL_WORKER_RESULTS",List.of(one,two));
   }finally{pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
   assertEquals(2,waits.stream().map(x->x.get("trx")).distinct().count());assertEquals(0,one.path("code").asInt());assertEquals(0,two.path("code").asInt());assertEquals(one.path("data"),two.path("data"));
   var paid=j.queryForMap("SELECT id,amount,status,paid_at,paid_by,remark,updated_at FROM platform_bill WHERE id=?",B);assertEquals(12345L,((Number)paid.get("amount")).longValue());assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE target_type='platform_bill' AND target_id=?",Integer.class,B));
   assertEquals(one.path("data"),http("POST","/platform/bill/"+B+"/paid",token,Map.of("remark","same intent")).path("data"));assertNotEquals(0,http("POST","/platform/bill/"+B+"/paid",token,Map.of("remark","different intent")).path("code").asInt());assertEquals(paid,j.queryForMap("SELECT id,amount,status,paid_at,paid_by,remark,updated_at FROM platform_bill WHERE id=?",B));assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE target_type='platform_bill' AND target_id=?",Integer.class,B));event("BILL_RETRY_AND_CHANGED_INTENT_SQL",Map.of("bill",paid,"logs",logs()));
   for(int i=0;i<50;i++){long id=T+100+i;j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'queue QA',2)",id,"IQQ"+id);if(i%2==0)j.update("INSERT INTO merchant_pay_config(id,merchant_id,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'dummy','dummy',X'00',X'00','dummy',?,1)",id,id,"IQQTOKEN"+id);}
   var observer=new QueryObserver();ctx.getBean(SqlSessionFactory.class).getConfiguration().addInterceptor(observer);
   var small=http("GET","/platform/onboarding/list?step=3&page=1&pageSize=1",token,null);var smallIds=List.copyOf(observer.ids);observer.ids.clear();var page=http("GET","/platform/onboarding/list?step=3&page=2&pageSize=20",token,null);var pageIds=List.copyOf(observer.ids);
   assertEquals(0,page.path("code").asInt());assertEquals(25,page.path("data").path("total").asInt());assertEquals(5,page.path("data").path("records").size());for(var row:page.path("data").path("records"))assertEquals(3,row.path("currentStep").asInt());assertEquals(5,smallIds.size());assertEquals(5,pageIds.size());event("ONBOARDING_REAL_MAPPER_QUERIES",Map.of("oneItem",smallIds,"fiveItemsPage2",pageIds,"countBasis","actual Executor.query invocations, all delegate to real MySQL"));
   long financeTenant=8829120601L;TenantContext.setTenantId(financeTenant);var scope=new ReportScope(financeTenant,new ShopScope(ShopScope.Mode.ALL,Set.of(),0),8829120608L,0,TokenType.ADMIN);var windows=new ArrayList<Object>();
   for(int d=28;d<=29;d++){var from=LocalDateTime.of(2026,11,d,0,0);long expected=d==28?-2000:12000;var platform=ctx.getBean(PlatformStatsMapper.class).gmvBetween(from,from.plusDays(1),financeTenant);var admin=ctx.getBean(AdminReportMapper.class).dayOrderStat(from,from.plusDays(1),scope);assertEquals(expected,platform.getGmv());assertEquals(expected,admin.getPayAmount());windows.add(Map.of("date",from.toLocalDate().toString(),"expected",expected,"platform",platform,"admin",admin));}TenantContext.clear();
   var stats=http("GET","/platform/merchant/"+financeTenant+"/stats",token,null);assertEquals(0,stats.path("code").asInt());assertEquals(10000,stats.path("data").path("gmvTotal").asLong());event("NONEMPTY_CROSS_DAY_REPORT_WINDOWS",windows);
   save("platform-result",Map.of("result","PASS_SUBSET","platformUser",P,"merchant",M,"bill",B,"queueMerchantsFirst",T+100,"queueMerchantsLast",T+149,"checks",List.of("control chars and SQL NULL JSON snapshots","edit/status/bill mandatory audit failure rollback","shared disable/enable tracked consumer","two distinct blocked DB transactions one bill/audit","same intent receipt replay and changed intent rejection","25 matches page2=5 and five real queries for N1/N5","cross day -2000/12000 platform/admin and authenticated stats"),"boundary","same-intent retry simulates client not consuming successful response; browser transport loss belongs to UI seat"));
  }finally{TenantContext.clear();UserContext.clear();event("PLATFORM_STOP",Map.of("httpPort",port,"retained",true));}
 }
}
