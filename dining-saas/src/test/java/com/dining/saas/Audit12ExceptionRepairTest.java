package com.dining.saas;

import com.dining.saas.module.exception.service.ExceptionStore;
import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import javax.tools.ToolProvider;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** AD026/028/031 author repair only. Fixed new XR12 fixtures, jobs=false, no global dispatch/scan or DDL. */
public class Audit12ExceptionRepairTest {
    static final ObjectMapper J=new ObjectMapper().findAndRegisterModules();
    static final Path OUT=Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_RUNTIME_EVIDENCE"));
    static final long BASE=901612012600L;static long next=BASE+100;
    static int port;static long id(){return ++next;}
    static JdbcTemplate db(){return new JdbcTemplate(OpeningProductionTestSupport.source());}
    static void save(String file,Object data)throws Exception{J.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve(file+".json").toFile(),data);}
    static ConfigurableApplicationContext boot(){var p=Audit12MemberProductTest.config(false);p.put("WORKER_ID",26);return new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("exception-repair-input",p))).run();}
    static void opened(ConfigurableApplicationContext app){port=((ServletWebServerApplicationContext)app).getWebServer().getPort();assertEquals("false",app.getEnvironment().getProperty("dining.job.enabled"));}
    static JsonNode http(String method,String path,String token,Object body)throws Exception{
        var q=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(25)).header("Content-Type","application/json");if(token!=null)q.header("Authorization","Bearer "+token);
        var r=HttpClient.newHttpClient().send(q.method(method,HttpRequest.BodyPublishers.ofString(body==null?"":J.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());var n=J.readTree(r.body());
        if(!path.endsWith("/login"))save("http-"+id(),Map.of("method",method,"path",path,"request",body==null?Map.of():body,"http",r.statusCode(),"response",n));return n;
    }
    static JsonNode ok(JsonNode n){assertEquals(0,n.path("code").asInt(),n.toString());return n.path("data");}
    record Admin(long tenant,long user,long shop,String token){}
    static void tenant(long tenant,long shop){assertEquals(0,db().queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,tenant));db().update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'XR12 repair',1)",tenant,"XR12"+tenant);db().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'XR12 repair',1)",shop,tenant);}
    static Admin admin(long tenant,long shop,long user,String password,String...permissions)throws Exception{
        long role=id();db().update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,?,0,1,'ALL')",user,tenant,"XR12"+user,new BCryptPasswordEncoder().encode(password));db().update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,'XR12 repair',0)",role,tenant,"XR12"+role);db().update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),tenant,user,role);
        for(String p:permissions)db().update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),tenant,role,db().queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,p));
        return login(tenant,shop,user,password);
    }
    static Admin login(long tenant,long shop,long user,String password)throws Exception{return new Admin(tenant,user,shop,ok(http("POST","/admin/login",null,Map.of("merchantNo","XR12"+tenant,"username","XR12"+user,"password",password))).path("token").asText());}
    static String hash(String text)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
    static String legacyHash(Object input,ExceptionStore store)throws Exception{var m=ExceptionStore.class.getDeclaredMethod("hash",Object.class);m.setAccessible(true);return (String)m.invoke(store,input);}
    static List<Map<String,Object>> events(long tenant){return db().queryForList("SELECT id,action,dedupe_key,payload_hash,source_id,source_version FROM exception_case_event WHERE merchant_id=? ORDER BY id",tenant);}
    static Map<String,Object> counts(long tenant){var out=new LinkedHashMap<String,Object>();for(String t:List.of("exception_case","exception_case_event","exception_notice","local_message"))out.put(t,db().queryForObject("SELECT COUNT(*) FROM "+t+" WHERE merchant_id=?",Long.class,tenant));return out;}
    static Map<String,Object> policySnapshot(boolean platform,long tenant,long shop,long actor){
        return platform?Map.of("policy",db().queryForList("SELECT * FROM platform_exception_policy WHERE type='ASSET_ADJUSTMENT_REVIEW'"),"audit",db().queryForList("SELECT id,before_json,after_json FROM platform_operation_log WHERE user_id=? AND module='exception' AND action='notification_policy' ORDER BY id",actor)):
            Map.of("policy",db().queryForList("SELECT * FROM merchant_config WHERE merchant_id=? AND config_key=?",tenant,"exception.notification.KDS_DELIVERY."+shop),"audit",db().queryForList("SELECT id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND user_id=? AND module='exception' AND action='notification_policy' ORDER BY id",tenant,actor));
    }

    @Test void legacyAndCurrentEventsAcrossJvm()throws Exception{
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));Path compiled=OUT.resolve("legacy-classes");Files.createDirectory(compiled);
        Path original=Path.of("dining-saas/test-support/overall-audit-20261201/tests/exceptions-backend-review-repair/before/dining-saas/src/main/java/com/dining/saas/module/exception/service");
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-classpath",cp,"-d",compiled.toString(),original.resolve("ExceptionStore.java").toString(),original.resolve("ExceptionCaseService.java").toString()));
        String password=UUID.randomUUID()+"Aa!";Path state=OUT.resolve("cross-jvm-state.json");
        child("legacy-seed",compiled+java.io.File.pathSeparator+cp,password,state);var first=J.readTree(Files.readString(state));
        child("current-replay-1",cp,password,state);child("current-replay-2",cp,password,state);
        var second=J.readTree(OUT.resolve("current-replay-1.json").toFile());var third=J.readTree(OUT.resolve("current-replay-2.json").toFile());
        assertNotEquals(first.path("pid"),second.path("pid"));assertNotEquals(second.path("pid"),third.path("pid"));assertEquals(second.path("stableDigest"),third.path("stableDigest"));
        assertEquals(first.path("events"),second.path("legacyEvents"));assertEquals(first.path("events"),third.path("legacyEvents"));assertEquals(second.path("newEvents"),third.path("newEvents"));
        save("AD026-result",Map.of("legacy",first,"replay1",second,"replay2",third,"compiledOriginalSources",List.of(original.resolve("ExceptionStore.java").toString(),original.resolve("ExceptionCaseService.java").toString())));
    }
    static void child(String mode,String cp,String password,Path state)throws Exception{
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-cp",cp,Audit12ExceptionRepairTest.class.getName(),mode,state.toString());builder.environment().put("XR12_PASSWORD",password);builder.redirectErrorStream(true);builder.redirectOutput(OUT.resolve(mode+".log").toFile());var p=builder.start();try{assertTrue(p.waitFor(55,TimeUnit.SECONDS),"child timeout "+mode);assertEquals(0,p.exitValue(),"child failed "+mode);}finally{if(p.isAlive()){p.destroyForcibly();assertTrue(p.waitFor(5,TimeUnit.SECONDS));}}
    }
    public static void main(String[] args)throws Exception{
        next=BASE+(args[0].equals("legacy-seed")?100:args[0].endsWith("1")?300:500);
        long tenant=BASE+1,shop=BASE+2,user=BASE+3,order=BASE+4,payment=BASE+5,source=BASE+6,otherSource=BASE+7;
        String password=System.getenv("XR12_PASSWORD"),path="/admin/exception-sources/WX_NOTIFY/"+source+"/case";
        try(var app=boot()){opened(app);Admin actor;
            if(args[0].equals("legacy-seed")){
                assertEquals(0,db().queryForObject("SELECT COUNT(*) FROM platform_exception_policy WHERE type='PAYMENT_REVIEW'",Integer.class));tenant(tenant,shop);actor=admin(tenant,shop,user,password,"exception:view","exception:handle");
                db().update("INSERT INTO `order`(id,merchant_id,shop_id,order_no,status,origin_amount,pay_amount,wxpay_amount) VALUES(?,?,?,'XR12-HASH-ORDER',0,1000,1000,1000)",order,tenant,shop);
                db().update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,wx_transaction_id,amount,status) VALUES(?,?,'XR12-HASH-ORDER','XR12-HASH-PAY','XR12MCH','XR12APP','XR12TX',1000,0)",payment,tenant);
                for(long log:List.of(source,otherSource))db().update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_type,resource_id,raw_body,decrypt_status,process_status,biz_order_no,payment_no,wx_transaction_id,verified_amount) VALUES(?,?,1,'XR12-HASH-EVENT','{}',1,2,'XR12-HASH-ORDER','XR12-HASH-PAY','XR12TX',1000)",log,tenant);
                var c=ok(http("POST",path,actor.token(),Map.of("requestId","XR12-original-create")));save("legacy-seed-result",c);
                var state=Map.of("pid",ProcessHandle.current().pid(),"merchant",tenant,"caseNo",c.path("caseNo").asText(),"events",events(tenant),"counts",counts(tenant),"source",source,"secondSource",otherSource);J.writerWithDefaultPrettyPrinter().writeValue(Path.of(args[1]).toFile(),state);
            }else{
                actor=login(tenant,shop,user,password);var state=J.readTree(Path.of(args[1]).toFile());var before=events(tenant);var prior=counts(tenant);
                for(int n=0;n<2;n++)assertEquals(state.path("caseNo").asText(),ok(http("POST",path,actor.token(),Map.of("requestId","XR12-original-create"))).path("caseNo").asText());
                assertEquals(1000,http("POST","/admin/exception-sources/WX_NOTIFY/"+otherSource+"/case",actor.token(),Map.of("requestId","XR12-original-create")).path("code").asInt());assertEquals(before,events(tenant));assertEquals(prior,counts(tenant));
                var legacy=events(tenant).stream().filter(e->!e.get("dedupe_key").toString().endsWith("XR12-new-create")).toList();ok(http("POST",path,actor.token(),Map.of("requestId","XR12-new-create")));var all=events(tenant);
                // Every legacy permutation is verified against exactly the new requested values; a changed ID is rejected.
                var method=ExceptionStore.class.getDeclaredMethod("legacyIdentityMatches",String.class,Map.class);method.setAccessible(true);var store=app.getBean(ExceptionStore.class);var objectMapper=app.getBean(ObjectMapper.class);Map<String,Object> identity=Map.of("type","WX_NOTIFY","id",source);var reverse=new LinkedHashMap<String,Object>();reverse.put("type","WX_NOTIFY");reverse.put("id",source);String oldDigest=hash(objectMapper.writeValueAsString(reverse));assertEquals(true,method.invoke(store,oldDigest,identity));assertEquals(false,method.invoke(store,oldDigest,Map.of("type","WX_NOTIFY","id",otherSource)));
                var sourceIdentity=Map.<String,Object>of("sourceType","WX_NOTIFY","sourceId",source,"sourceVersion",state.path("events").get(0).path("source_version").asText());List<String> oldSourceDigests=new ArrayList<>();
                for(var keys:List.of(List.of("sourceType","sourceId","sourceVersion"),List.of("sourceType","sourceVersion","sourceId"),List.of("sourceId","sourceType","sourceVersion"),List.of("sourceId","sourceVersion","sourceType"),List.of("sourceVersion","sourceType","sourceId"),List.of("sourceVersion","sourceId","sourceType"))){var ordered=new LinkedHashMap<String,Object>();for(String key:keys)ordered.put(key,sourceIdentity.get(key));String digest=hash(objectMapper.writeValueAsString(ordered));assertEquals(true,method.invoke(store,digest,sourceIdentity));assertEquals(false,method.invoke(store,digest,Map.of("sourceType","WX_NOTIFY","sourceId",otherSource,"sourceVersion",sourceIdentity.get("sourceVersion"))));oldSourceDigests.add(digest);}
                String stable=legacyHash(Map.of("nested",Map.of("b",2,"a",1),"alpha",1),store);assertEquals(hash("{\"alpha\":1,\"nested\":{\"a\":1,\"b\":2}}"),stable);
                save(args[0],Map.of("pid",ProcessHandle.current().pid(),"legacyEvents",legacy,"newEvents",all.stream().filter(e->e.get("dedupe_key").toString().endsWith("XR12-new-create")).toList(),"stableDigest",stable,"counts",counts(tenant),"legacyReverseDigestVerified",oldDigest,"sixSourcePermutationsVerified",oldSourceDigests));
            }
        }finally{save(args[0]+"-closed",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"state","CLOSED"));}
    }

    @Test void policyMinuteBoundsBothPublicEndpoints()throws Exception{
        next=BASE+1100;long tenant=BASE+1001,shop=BASE+1002,user=BASE+1003,platform=BASE+1004,role=BASE+1005;
        try(var app=boot()){opened(app);tenant(tenant,shop);var a=admin(tenant,shop,user,UUID.randomUUID()+"Aa!","exception:view","exception:handle","exception:assign","account:manage");String password=UUID.randomUUID()+"Aa!";
            assertEquals(0,db().queryForObject("SELECT COUNT(*) FROM platform_exception_policy WHERE type='ASSET_ADJUSTMENT_REVIEW'",Integer.class));
            db().update("INSERT INTO platform_user(id,username,password_hash,real_name,status) VALUES(?,?,?,'XR12 bounds',1)",platform,"XR12"+platform,new BCryptPasswordEncoder().encode(password));db().update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,?,'XR12 bounds',0)",role,"XR12"+role);db().update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",id(),platform,role);db().update("INSERT INTO platform_role_permission(id,role_id,perm_id) VALUES(?,?,?)",id(),role,db().queryForObject("SELECT id FROM platform_permission WHERE perm_code='platform:exception:config'",Long.class));String pt=ok(http("POST","/platform/login",null,Map.of("username","XR12"+platform,"password",password))).path("token").asText();List<Object> outputs=new ArrayList<>();
            for(var target:List.of(Map.of("path","/admin/exception-notification-policy/KDS_DELIVERY?shopId="+shop,"token",a.token()),Map.of("path","/platform/exception-notification-policy/ASSET_ADJUSTMENT_REVIEW","token",pt))){long revision=0;for(long minutes:List.of(1L,10080L,10081L,2147483648L,Long.MAX_VALUE,0L,-1L)){
                    boolean isPlatform=target.get("path").startsWith("/platform/");var before=ok(http("GET",target.get("path"),target.get("token"),null));var persistedBefore=policySnapshot(isPlatform,tenant,shop,isPlatform?platform:user);var body=new LinkedHashMap<String,Object>();body.put("expectedRevision",revision);body.put("enabled",false);body.put("dutyWindows",List.of());body.put("channels",List.of());body.put("unclaimedEscalationMinutes",minutes);var result=http("PUT",target.get("path"),target.get("token"),body);var after=ok(http("GET",target.get("path"),target.get("token"),null));var persistedAfter=policySnapshot(isPlatform,tenant,shop,isPlatform?platform:user);
                    if(minutes==1||minutes==10080){ok(result);revision++;assertEquals(revision,after.path("revision").asLong());assertEquals(minutes,after.path("unclaimedEscalationMinutes").asLong());}else{assertEquals(1000,result.path("code").asInt());assertEquals(before,after);assertEquals(persistedBefore,persistedAfter);}outputs.add(Map.of("path",target.get("path"),"minutes",minutes,"code",result.path("code"),"revision",after.path("revision"),"persistedBefore",persistedBefore,"persistedAfter",persistedAfter));
                }}assertEquals(2,db().queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE user_id=? AND module='exception' AND action='notification_policy'",Integer.class,platform));assertEquals(2,db().queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND user_id=? AND module='exception' AND action='notification_policy'",Integer.class,tenant,user));save("AD028-result",Map.of("cases",outputs,"merchant",tenant,"platformUser",platform,"policyWrites",db().queryForList("SELECT type,revision FROM platform_exception_policy WHERE type='ASSET_ADJUSTMENT_REVIEW'"),"adminPolicyAuditCount",2,"platformPolicyAuditCount",2));
        }finally{save("bounds-closed",Map.of("httpPort",port,"state","CLOSED"));}
    }

    @Test void adjustmentNavigationMatchesOriginalGetForThreeKinds()throws Exception{
        next=BASE+2100;long tenant=BASE+2001,shop=BASE+2002,member=BASE+2003;
        try(var app=boot()){opened(app);tenant(tenant,shop);db().update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,?,'XR12 history',1)",member,tenant,"XR12"+member);
            var owner=admin(tenant,shop,BASE+2004,UUID.randomUUID()+"Aa!","exception:view","member:asset:view","member:asset:adjust");var reviewer=admin(tenant,shop,BASE+2005,UUID.randomUUID()+"Aa!","exception:view","member:asset:view","member:asset:review");var viewer=admin(tenant,shop,BASE+2006,UUID.randomUUID()+"Aa!","exception:view","member:asset:view");var other=admin(tenant,shop,BASE+2007,UUID.randomUUID()+"Aa!","exception:view","member:asset:view","member:asset:adjust");var noAssetView=admin(tenant,shop,BASE+2008,UUID.randomUUID()+"Aa!","exception:view","member:asset:review");List<Object> outputs=new ArrayList<>();
            for(String kind:List.of("POINT","PRINCIPAL","GIFT")){long source=id();String no="XR12-APP-"+kind;db().update("INSERT INTO member_asset_adjustment(id,merchant_id,member_id,applicant_id,application_no,request_id,request_hash,kind,delta,related_biz_no,reason,evidence_json,policy_revision,snapshot_hash,snapshot_json,status) VALUES(?,?,?,?,?,? ,?, ?,10,'XR12-BASIS','XR12 history','[]',1,?,'{}','RECHECK_REQUIRED')",source,tenant,member,owner.user(),no,"XR12-REQ-"+kind,"0".repeat(64),kind,"0".repeat(64));
                for(var actor:List.of(owner,reviewer,viewer,other,noAssetView)){boolean allowed=actor==owner||actor==reviewer;var sourceResult=ok(http("GET","/admin/exception-sources/ASSET_ADJUSTMENT/"+source,actor.token(),null));var original=http("GET","/admin/member/asset-adjustments/"+no,actor.token(),null);assertEquals(allowed?1:0,sourceResult.path("allowedActions").size());assertEquals(allowed?0:2003,original.path("code").asInt());assertEquals(no,sourceResult.path("businessNo").asText());if(allowed){assertEquals("/admin/member/asset-adjustments/"+no,sourceResult.path("allowedActions").get(0).path("path").asText());assertEquals(no,original.path("data").path("applicationNo").asText());}outputs.add(Map.of("kind",kind,"actor",actor.user(),"allowed",allowed,"source",sourceResult,"originalCode",original.path("code")));}
            }assertEquals(0,db().queryForObject("SELECT COUNT(*) FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.merchant_id=? AND p.perm_code='stored:refund'",Integer.class,tenant));save("AD031-result",Map.of("merchant",tenant,"cases",outputs,"storedRefundGrants",0,"fixtureBoundary","Persisted new RECHECK_REQUIRED historical applications; real source and original GET, no asset execution"));
        }finally{save("navigation-closed",Map.of("httpPort",port,"state","CLOSED"));}
    }
}
