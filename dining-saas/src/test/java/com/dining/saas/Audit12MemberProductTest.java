package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.config.ProductionDatabaseTls;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** Author full-main HTTP/SQL checks on runner-verified TLS target; no external platform calls. */
class Audit12MemberProductTest {
    static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    static final Path OUT=Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_RUNTIME_EVIDENCE"));
    static final List<Object> EVENTS=new ArrayList<>();
    static final AtomicLong IDS=new AtomicLong(893612010000L+Math.floorMod(System.currentTimeMillis(),80000000));
    static long id(){return IDS.incrementAndGet();}
    static int port;
    static final Map<Long,String> PASSWORDS=new HashMap<>();
    static JdbcTemplate db(){return new JdbcTemplate(OpeningProductionTestSupport.source());}
    static synchronized void event(String type,Object value)throws Exception{EVENTS.add(Map.of("type",type,"at",Instant.now().toString(),"value",value));JSON.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve("events.json").toFile(),EVENTS);}
    static Map<String,Object> config(boolean tracked){var p=new LinkedHashMap<String,Object>();
        p.put("spring.config.location","file:src/main/resources/application.yml");p.put("DB_HOST","127.0.0.1");p.put("DB_PORT",OpeningProductionTestSupport.expectedPort());p.put("DB_NAME",OpeningProductionTestSupport.expectedSchema());
        p.put("DB_USERNAME",OpeningProductionTestSupport.required("DINING_TEST_DB_USERNAME"));p.put("DB_PASSWORD",OpeningProductionTestSupport.required("DINING_TEST_DB_PASSWORD"));p.put("DB_TLS_TRUSTSTORE_URL",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_URL"));p.put("DB_TLS_TRUSTSTORE_PASSWORD",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_PASSWORD"));
        p.put("DINING_OPENING_AUTHORIZATION_MODE","production");p.put("dining.opening.writer-w3-enabled",tracked);p.put("REDIS_HOST","127.0.0.1");p.put("REDIS_PORT",1);p.put("WORKER_ID",24);p.put("DATACENTER_ID",24);
        byte[] key=new byte[32];new SecureRandom().nextBytes(key);p.put("DINING_MASTER_KEY",Base64.getEncoder().encodeToString(key));new SecureRandom().nextBytes(key);p.put("JWT_SECRET",Base64.getEncoder().encodeToString(key));
        p.put("DINING_PUBLIC_BASE_URL","http://127.0.0.1:19669");p.put("DINING_QRCODE_MATERIAL_PAGE","pages/table/index");p.put("DINING_PAY_GATEWAY","http");p.put("DINING_MINI_GATEWAY","http");p.put("DINING_QRCODE_GATEWAY","http");p.put("server.address","127.0.0.1");p.put("server.port",0);p.put("dining.job.enabled",false);return p;}
    static JsonNode http(String method,String path,String token,Object body,String key)throws Exception{
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).header("Content-Type","application/json");if(token!=null)b.header("Authorization","Bearer "+token);if(key!=null)b.header("Idempotency-Key",key);
        var r=HttpClient.newHttpClient().send(b.method(method,HttpRequest.BodyPublishers.ofString(body==null?"":JSON.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());JsonNode parsed=JSON.readTree(r.body());
        if(path.endsWith("/login"))event("LOGIN",Map.of("http",r.statusCode(),"code",parsed.path("code").asInt(),"secrets","withheld"));else event("HTTP",Map.of("method",method,"path",path,"request",body==null?Map.of():body,"key",key==null?"ABSENT":key,"response",parsed));return parsed;
    }
    static JsonNode ok(JsonNode value){assertEquals(0,value.path("code").asInt(),value.toString());return value.path("data");}
    record Actor(long merchant,long user,long shop,long member,String token){}
    static Actor actor(String mode)throws Exception{var j=db();long merchant=id(),user=id(),shop=id(),member=id(),role=id();String pw=UUID.randomUUID()+"Aa!";
        assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,merchant));event("OWNED_IDS",Map.of("merchant",merchant,"user",user,"shop",shop,"member",member,"role",role,"prefix","M12","retained",true));
        j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",merchant,"M12"+merchant,"M12 member author");j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,?,1)",shop,merchant,"M12 menu");
        j.update("INSERT INTO member(id,merchant_id,openid,nickname,level,status) VALUES(?,?,?,'M12 member',1,1)",member,merchant,"M12"+member);
        j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'member-author',?,0,1,?)",user,merchant,new BCryptPasswordEncoder().encode(pw),mode);
        j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'member-author','M12 operator',0)",role,merchant);
        j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),merchant,user,role);
        for(String p:List.of("member:view","member:asset:view","account:manage","table:operate","stored:refund","member:asset:adjust","member:asset:review"))j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),merchant,role,j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,p));
        if(mode.equals("SET"))j.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id(),merchant,user,shop);
        PASSWORDS.put(user,pw);String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12"+merchant,"username","member-author","password",pw),null)).path("token").asText();return new Actor(merchant,user,shop,member,token);
    }
    @Test void flowPagesAndSources()throws Exception {
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();
            var a=actor("SET");var b=actor("ALL");var j=db();
            String mt=app.getBean(JwtUtil.class).generate(a.member(),TokenType.MEMBER,a.merchant(),false,Set.of());
            String other=app.getBean(JwtUtil.class).generate(b.member(),TokenType.MEMBER,b.merchant(),false,Set.of());
            long order=id();String orderNo="M12O"+order;
            j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,pay_amount) VALUES(?,?,?,?,?,3,100,100)",order,a.merchant(),a.shop(),a.member(),orderNo);
            List<Long> ids=new ArrayList<>();
            for(int n=1;n<=45;n++){long f=id();ids.add(f);j.update("INSERT INTO point_flow(id,merchant_id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key,created_at) VALUES(?,?,?,?,1,10,0,10,?,'2026-12-01 08:00:00')",f,a.merchant(),a.member(),orderNo,"M12P"+f);}
            String path="/mini/member/asset-flows?kind=POINT";
            var first=ok(http("GET",path,mt,null,null));assertEquals(20,first.path("records").size());assertEquals(45,first.path("total").asInt());assertTrue(first.path("hasMore").asBoolean());
            long inserted=id();j.update("INSERT INTO point_flow(id,merchant_id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,1,10,0,10,?)",inserted,a.merchant(),a.member(),orderNo,"M12NEW"+inserted);
            var second=ok(http("GET",path+"&page=2&snapshotMaxId="+first.path("snapshotMaxId").asText()+"&cursorBeforeId="+first.path("nextCursor").asText(),mt,null,null));
            var third=ok(http("GET",path+"&page=3&snapshotMaxId="+first.path("snapshotMaxId").asText()+"&cursorBeforeId="+second.path("nextCursor").asText(),mt,null,null));
            assertEquals(20,second.path("records").size());assertEquals(5,third.path("records").size());assertEquals(45,third.path("total").asInt());assertFalse(third.path("hasMore").asBoolean());
            Set<Long> read=new HashSet<>();for(var page:List.of(first,second,third))for(var f:page.path("records"))assertTrue(read.add(f.path("flowId").asLong()));assertEquals(new HashSet<>(ids),read);
            for(var page:List.of(second,third)){String f=page.path("records").get(0).path("flowId").asText();var source=ok(http("GET","/mini/member/asset-flows/POINT/"+f+"/source",mt,null,null));assertEquals(orderNo,source.path("orderNo").asText());assertTrue(source.path("canOpen").asBoolean());ok(http("GET","/mini/order/"+source.path("orderNo").asText(),mt,null,null));}
            assertEquals(46,ok(http("GET",path,mt,null,null)).path("total").asInt());
            assertEquals(404,http("GET","/mini/member/asset-flows/POINT/"+ids.get(0)+"/source",other,null,null).path("code").asInt());
            assertEquals(404,http("GET","/admin/member/"+a.member()+"/asset-flows?kind=POINT",b.token(),null,null).path("code").asInt());
            assertEquals(1000,http("GET",path+"&page=2",mt,null,null).path("code").asInt());
            assertEquals(1000,http("GET",path+"&memberId="+b.member(),mt,null,null).path("code").asInt());
            assertEquals(1000,http("GET",path+"&dateStart=2026-12-01",mt,null,null).path("code").asInt());
            assertEquals(0,ok(http("GET",path+"&dateStart=2020-01-01&dateEnd=2020-01-01",mt,null,null)).path("total").asInt());
            assertTrue(ok(http("GET","/admin/member/"+a.member()+"/asset-flows/POINT/"+ids.get(0)+"/source",a.token(),null,null)).path("canOpen").asBoolean());
            long sibling=id();j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'M12 sibling',1)",sibling,a.merchant());j.update("UPDATE `order` SET shop_id=? WHERE id=?",sibling,order);
            var blocked=ok(http("GET","/admin/member/"+a.member()+"/asset-flows/POINT/"+ids.get(0)+"/source",a.token(),null,null));assertFalse(blocked.path("canOpen").asBoolean());assertTrue(blocked.path("orderNo").isNull());
            long growth=id();j.update("INSERT INTO growth_flow(id,merchant_id,member_id,biz_no,biz_type,growth,before_value,after_value,idempotent_key) VALUES(?,?,?,?,1,7,11,18,?)",growth,a.merchant(),a.member(),orderNo,"M12G"+growth);
            var g=ok(http("GET","/mini/member/asset-flows?kind=GROWTH",mt,null,null)).path("records").get(0);assertEquals(7,g.path("amount").asInt());assertEquals(11,g.path("beforeBalance").asInt());assertEquals("GROWTH",g.path("unit").asText());
            long recharge=id();String rechargeNo="M12RC"+recharge;j.update("INSERT INTO stored_recharge_order(id,merchant_id,member_id,recharge_no,plan_id,plan_name,recharge_amount,gift_amount,status) VALUES(?,?,?,?,1,'M12 plan snapshot',123,23,1)",recharge,a.merchant(),a.member(),rechargeNo);
            for(int account:List.of(1,2)){long flow=id();j.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,1,?,23,0,23,?)",flow,a.merchant(),a.member(),rechargeNo,account,"M12S"+flow);var f=ok(http("GET","/mini/member/asset-flows?kind="+(account==1?"PRINCIPAL":"GIFT"),mt,null,null)).path("records").get(0);assertEquals("FEN",f.path("unit").asText());assertEquals("RECHARGE",f.path("source").path("type").asText());}

            long otherMember=id();j.update("INSERT INTO member(id,merchant_id,openid,nickname,level,status) VALUES(?,?,?,'M12 same tenant other',1,1)",otherMember,a.merchant(),"M12"+otherMember);String sameTenantOther=app.getBean(JwtUtil.class).generate(otherMember,TokenType.MEMBER,a.merchant(),false,Set.of());assertEquals(404,http("GET","/mini/member/asset-flows/POINT/"+ids.get(0)+"/source",sameTenantOther,null,null).path("code").asInt());
            long refund=id(),refundFlow=id();String refundNo="M12RF"+refund;j.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,status) VALUES(?,?,?,?,?,10,1)",refund,a.merchant(),orderNo,refundNo,"M12PM"+refund);j.update("INSERT INTO point_flow(id,merchant_id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,3,1,0,1,?)",refundFlow,a.merchant(),a.member(),refundNo,"M12RFLOW"+refundFlow);
            var refundSource=ok(http("GET","/mini/member/asset-flows/POINT/"+refundFlow+"/source",mt,null,null));assertEquals("REFUND",refundSource.path("type").asText());assertEquals(orderNo,refundSource.path("orderNo").asText());
            var refundDenied=ok(http("GET","/admin/member/"+a.member()+"/asset-flows/POINT/"+refundFlow+"/source",a.token(),null,null));assertFalse(refundDenied.path("canOpen").asBoolean());assertTrue(refundDenied.path("orderNo").isNull());
            for(String time:List.of("2026-11-30 23:59:59.999","2026-12-02 00:00:00.000")){long flow=id();j.update("INSERT INTO point_flow(id,merchant_id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key,created_at) VALUES(?,?,?,?,1,1,0,1,?,?)",flow,a.merchant(),a.member(),"M12missing-"+flow,"M12DATE"+flow,time);var missing=ok(http("GET","/mini/member/asset-flows/POINT/"+flow+"/source",mt,null,null));assertEquals("NONE",missing.path("type").asText());}
            assertEquals(47,ok(http("GET",path+"&dateStart=2026-12-01&dateEnd=2026-12-01",mt,null,null)).path("total").asInt());
            event("P05_FRESH_SQL",Map.of("identity",j.queryForMap("SELECT @@port port,@@server_uuid uuid,DATABASE() db"),"ownedMerchant",a.merchant(),"pageCounts",List.of(20,20,5),"snapshotIds",read,"pointRows",j.queryForList("SELECT id,biz_no,amount FROM point_flow WHERE merchant_id=? ORDER BY id",a.merchant()),"retainedPrefix","M12"));
        } finally {event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12"));}
    }
    @Test void adminSourceReadOnlyProjection()throws Exception{
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var a=actor("ALL");var other=actor("ALL");var reviewer=reviewer(a);var j=db();policy(a,List.of(reviewer.user()),0);
            long order=id(),orderFlow=id(),refund=id(),refundFlow=id(),recharge=id(),rechargeFlow=id();String orderNo="M12SDO"+order,refundNo="M12SDR"+refund,rechargeNo="M12SDC"+recharge;
            j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,discount_amount,pay_amount,paid_at,completed_at) VALUES(?,?,?,?,?,3,1234,34,1200,'2026-12-01 10:01:00','2026-12-01 10:02:00')",order,a.merchant(),a.shop(),a.member(),orderNo);
            j.update("INSERT INTO point_flow(id,merchant_id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,1,1,0,1,?)",orderFlow,a.merchant(),a.member(),orderNo,"M12SD-"+orderFlow);
            j.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,stored_principal_amount,point_back,growth_back,reason,status,refunded_at) VALUES(?,?,?,?,?,100,100,2,3,'M12 source correction',1,'2026-12-01 10:03:00')",refund,a.merchant(),orderNo,refundNo,"M12-secret-payment-"+refund);
            j.update("INSERT INTO point_flow(id,merchant_id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,3,2,0,2,?)",refundFlow,a.merchant(),a.member(),refundNo,"M12SD-"+refundFlow);
            j.update("INSERT INTO stored_recharge_order(id,merchant_id,member_id,recharge_no,plan_id,plan_name,recharge_amount,gift_amount,refunded_amount,status,paid_at,wx_transaction_id) VALUES(?,?,?,?,1,'M12 source plan',1000,200,100,1,'2026-12-01 10:00:00','M12-channel-private')",recharge,a.merchant(),a.member(),rechargeNo);
            j.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,?,1,1,1000,0,1000,?)",rechargeFlow,a.merchant(),a.member(),rechargeNo,"M12SD-"+rechargeFlow);
            long viewPermission=j.queryForObject("SELECT id FROM admin_permission WHERE perm_code='order:refund'",Long.class);long role=j.queryForObject("SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?",Long.class,a.merchant(),a.user());
            j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),a.merchant(),role,viewPermission);
            String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12"+a.merchant(),"username","member-author","password",PASSWORDS.get(a.user())),null)).path("token").asText();
            String prefix="/admin/member/"+a.member()+"/asset-flows/";var projections=new LinkedHashMap<String,JsonNode>();
            for(var item:Map.of("ORDER",orderFlow,"REFUND",refundFlow).entrySet())projections.put(item.getKey(),ok(http("GET",prefix+"POINT/"+item.getValue()+"/source",token,null,null)));
            projections.put("RECHARGE",ok(http("GET",prefix+"PRINCIPAL/"+rechargeFlow+"/source",token,null,null)));
            var adjustment=approve(reviewer,create(a,createBody(a,content("POINT",10),"M12-source-adjustment")),"M12-source-adjustment-review");String adjustmentFlow=adjustment.path("flowId").asText();
            projections.put("ASSET_ADJUSTMENT",ok(http("GET",prefix+"POINT/"+adjustmentFlow+"/source",token,null,null)));
            assertEquals("1200",projections.get("ORDER").path("detail").path("payAmount").asText());assertEquals(Long.toString(a.shop()),projections.get("ORDER").path("detail").path("shopId").asText());assertEquals("2026-12-01T10:01+08:00",projections.get("ORDER").path("detail").path("paidAt").asText());
            assertEquals(j.queryForObject("SELECT refund_amount FROM refund_order WHERE merchant_id=? AND id=?",Long.class,a.merchant(),refund).longValue(),projections.get("REFUND").path("detail").path("refundAmount").asLong());assertEquals(2,projections.get("REFUND").path("detail").path("pointBack").asInt());
            assertEquals(j.queryForObject("SELECT refunded_amount FROM stored_recharge_order WHERE merchant_id=? AND id=?",Long.class,a.merchant(),recharge).longValue(),projections.get("RECHARGE").path("detail").path("refundedAmount").asLong());assertEquals("M12 source plan",projections.get("RECHARGE").path("detail").path("planName").asText());
            assertEquals(adjustment.path("applicationNo").asText(),projections.get("ASSET_ADJUSTMENT").path("detail").path("applicationNo").asText());assertEquals(10,projections.get("ASSET_ADJUSTMENT").path("detail").path("after").asInt());assertEquals(Long.toString(reviewer.user()),projections.get("ASSET_ADJUSTMENT").path("detail").path("reviewerId").asText());
            for(var source:projections.values()){assertTrue(source.path("canOpen").asBoolean());assertTrue(source.path("detail").isObject());assertFalse(source.path("detail").has("paymentNo"));assertFalse(source.path("detail").has("wxTransactionId"));assertFalse(source.path("detail").has("snapshotJson"));}
            var page=ok(http("GET","/admin/member/"+a.member()+"/asset-flows?kind=POINT",token,null,null));for(var flow:page.path("records"))assertTrue(flow.path("source").path("detail").isNull());
            String mini=app.getBean(JwtUtil.class).generate(a.member(),TokenType.MEMBER,a.merchant(),false,Set.of());for(long flow:List.of(orderFlow,refundFlow,Long.parseLong(adjustmentFlow)))assertTrue(ok(http("GET","/mini/member/asset-flows/POINT/"+flow+"/source",mini,null,null)).path("detail").isNull());
            assertEquals(404,http("GET",prefix+"POINT/"+orderFlow+"/source",other.token(),null,null).path("code").asInt());
            long sibling=id();j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'M12 source sibling',1)",sibling,a.merchant());j.update("UPDATE admin_user SET scope_mode='SET',authorization_version=authorization_version+1 WHERE merchant_id=? AND id=?",a.merchant(),a.user());j.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id(),a.merchant(),a.user(),a.shop());j.update("UPDATE `order` SET shop_id=? WHERE merchant_id=? AND id=?",sibling,a.merchant(),order);
            String scoped=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12"+a.merchant(),"username","member-author","password",PASSWORDS.get(a.user())),null)).path("token").asText();
            for(long flow:List.of(orderFlow,refundFlow)){var denied=ok(http("GET",prefix+"POINT/"+flow+"/source",scoped,null,null));assertFalse(denied.path("canOpen").asBoolean());assertTrue(denied.path("detail").isNull());assertTrue(denied.path("orderNo").isNull());}
            j.update("UPDATE `order` SET shop_id=? WHERE merchant_id=? AND id=?",a.shop(),a.merchant(),order);j.update("UPDATE admin_user SET scope_mode='ALL',authorization_version=authorization_version+1 WHERE merchant_id=? AND id=?",a.merchant(),a.user());
            j.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND role_id=? AND perm_id IN (SELECT id FROM admin_permission WHERE perm_code IN ('table:operate','order:refund','stored:refund','member:asset:adjust','member:asset:review'))",a.merchant(),role);
            String restricted=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12"+a.merchant(),"username","member-author","password",PASSWORDS.get(a.user())),null)).path("token").asText();
            for(String path:List.of(prefix+"POINT/"+orderFlow+"/source",prefix+"POINT/"+refundFlow+"/source",prefix+"PRINCIPAL/"+rechargeFlow+"/source",prefix+"POINT/"+adjustmentFlow+"/source")){
                var denied=ok(http("GET",path,restricted,null,null));assertFalse(denied.path("canOpen").asBoolean());assertTrue(denied.path("businessNo").isNull());assertTrue(denied.path("orderNo").isNull());assertTrue(denied.path("detail").isNull());
            }
            event("P05_ADMIN_SOURCE_PROJECTIONS",Map.of("merchant",a.merchant(),"member",a.member(),"projections",projections,"freshOrder",j.queryForMap("SELECT order_no,shop_id,status,origin_amount,discount_amount,pay_amount FROM `order` WHERE merchant_id=? AND id=?",a.merchant(),order),"freshRefund",j.queryForMap("SELECT refund_no,order_no,status,refund_amount,stored_principal_amount,point_back,growth_back FROM refund_order WHERE merchant_id=? AND id=?",a.merchant(),refund),"freshRecharge",j.queryForMap("SELECT recharge_no,plan_name,status,recharge_amount,gift_amount,refunded_amount FROM stored_recharge_order WHERE merchant_id=? AND id=?",a.merchant(),recharge),"freshAdjustment",j.queryForMap("SELECT application_no,kind,status,delta,before_value,after_value,applicant_id,reviewer_id FROM member_asset_adjustment WHERE merchant_id=? AND application_no=?",a.merchant(),adjustment.path("applicationNo").asText()),"boundary","Explicit admin source GET only; no financial action or channel credential returned"));
        }finally{event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12"));}
    }
    static Map<String,Object> level(int n,String name){return Map.of("level",n,"name",name,"growthThreshold",(n-1)*100,"discountPercent",100,"pointRate",100,"status",1);}
    @Test void levelConfigAuditAtomic()throws Exception {
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var j=db();long merchant=894612010001L,user=894612010002L,role=894612010003L;String pw=UUID.randomUUID()+"Aa!";
            assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,merchant));
            j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'M12V01','M12 V01 audit fixture',1)",merchant);
            j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'M12V01',?,0,1,'ALL')",user,merchant,new BCryptPasswordEncoder().encode(pw));
            j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'m12v01','M12 V01',0)",role,merchant);
            j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),merchant,user,role);
            for(String perm:List.of("member:view","account:manage"))j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),merchant,role,j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,perm));
            String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12V01","username","M12V01","password",pw),null)).path("token").asText();
            var normal=Map.of("levels",List.of(level(1,"  M12 Normal  "),level(2,"M12 Second")));
            assertEquals(2,ok(http("PUT","/admin/member/level-config",token,normal,"M12V01-normal")).path("savedCount").asInt());
            var before=j.queryForList("SELECT * FROM member_level_config WHERE merchant_id=? ORDER BY level",merchant);
            var logs=j.queryForList("SELECT * FROM admin_operation_log WHERE merchant_id=? AND action='save_level_config' ORDER BY id",merchant);assertEquals(1,logs.size());
            assertEquals("M12 Normal",JSON.readTree(logs.get(0).get("after_json").toString()).get(0).path("name").asText());
            var failure=http("PUT","/admin/member/level-config",token,Map.of("levels",List.of(level(1,"M12 AUDIT FAULT"))),"M12V01-fault");assertEquals(5000,failure.path("code").asInt());
            assertEquals(before,j.queryForList("SELECT * FROM member_level_config WHERE merchant_id=? ORDER BY level",merchant));
            assertEquals(logs,j.queryForList("SELECT * FROM admin_operation_log WHERE merchant_id=? AND action='save_level_config' ORDER BY id",merchant));
            var nullLevel=new LinkedHashMap<>(level(1,"M12"));nullLevel.put("level",null);assertEquals(1000,http("PUT","/admin/member/level-config",token,Map.of("levels",List.of(nullLevel)),"M12V01-null").path("code").asInt());
            var injected=new LinkedHashMap<>(level(1,"M12"));injected.put("merchantId",merchant+1);assertEquals(1000,http("PUT","/admin/member/level-config",token,Map.of("levels",List.of(injected)),"M12V01-inject").path("code").asInt());
            event("V01_ATOMIC_FRESH_SQL",Map.of("merchant",merchant,"user",user,"before",before,"after",j.queryForList("SELECT * FROM member_level_config WHERE merchant_id=? ORDER BY level",merchant),"audit",logs,"response",failure,"retainedPrefix","M12V01"));
        }finally{event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12V01"));}
    }

    static Actor reviewer(Actor a)throws Exception{var j=db();long user=id(),role=id();String name="M12R"+user,pw=UUID.randomUUID()+"Aa!";
        j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?, ?,0,1,'ALL')",user,a.merchant(),name,new BCryptPasswordEncoder().encode(pw));
        j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,'M12 reviewer',0)",role,a.merchant(),name);
        j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),a.merchant(),user,role);
        for(String p:List.of("member:asset:view","member:asset:review","stored:refund"))j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),a.merchant(),role,j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,p));
        PASSWORDS.put(user,pw);String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12"+a.merchant(),"username",name,"password",pw),null)).path("token").asText();return new Actor(a.merchant(),user,a.shop(),a.member(),token);
    }
    static Map<String,Object> content(String kind,long delta){return Map.of("kind",kind,"delta",delta,"reason","M12 ordinary correction","relatedBizNo","M12-shared-source","evidenceRefs",List.of("M12 author fixture explanation"));}
    static JsonNode preview(Actor a,Map<String,Object> content)throws Exception{return ok(http("POST","/admin/member/"+a.member()+"/asset-adjustments/preview",a.token(),content,null));}
    static Map<String,Object> createBody(Actor a,Map<String,Object> content,String request)throws Exception{var p=preview(a,content);assertTrue(p.path("eligibility").path("eligible").asBoolean(),p.toString());var body=new LinkedHashMap<String,Object>(content);body.put("snapshotToken",p.path("snapshotToken").asText());body.put("policyRevision",p.path("policyRevision").asLong());body.put("confirm",true);body.put("requestId",request);return body;}
    static JsonNode create(Actor a,Map<String,Object> body)throws Exception{return ok(http("POST","/admin/member/"+a.member()+"/asset-adjustments",a.token(),body,body.get("requestId").toString()));}
    static JsonNode approve(Actor r,JsonNode app,String request)throws Exception{return ok(http("POST","/admin/member/asset-adjustments/"+app.path("applicationNo").asText()+"/review",r.token(),Map.of("requestId",request,"expectedVersion",app.path("version").asLong(),"decision","APPROVE","reason","M12 verified"),null));}
    static JsonNode policy(Actor a,List<Long> reviewers,long revision)throws Exception{return ok(http("PUT","/admin/member/asset-adjustment-policy",a.token(),Map.of("enabled",true,"applicants",List.of(Long.toString(a.user())),"reviewers",reviewers.stream().map(Object::toString).toList(),"limits",Map.of("POINT",Map.of("increase",1000,"decrease",1000),"PRINCIPAL",Map.of("increase",1000,"decrease",1000),"GIFT",Map.of("increase",1000,"decrease",1000)),"expectedRevision",revision),null));}
    @Test void pointTwoPersonLifecycle()throws Exception{
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var a=actor("ALL");var j=db();
            var r=reviewer(a);var r2=reviewer(a);var c=content("POINT",10);
            assertFalse(preview(a,c).path("eligibility").path("eligible").asBoolean());policy(a,List.of(a.user(),r.user(),r2.user()),0);
            var body=createBody(a,c,"M12-point-first");var pending=create(a,body);String no=pending.path("applicationNo").asText();assertEquals("PENDING_REVIEW",pending.path("status").asText());assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM point_account WHERE merchant_id=?",Integer.class,a.merchant()));
            assertEquals(no,ok(http("GET","/admin/member/asset-adjustment-requests/M12-point-first",a.token(),null,null)).path("applicationNo").asText());
            assertEquals(no,create(a,body).path("applicationNo").asText());var bad=new LinkedHashMap<>(body);bad.put("delta",11);assertEquals(1000,http("POST","/admin/member/"+a.member()+"/asset-adjustments",a.token(),bad,"M12-point-first").path("code").asInt());
            assertEquals(2003,http("POST","/admin/member/asset-adjustments/"+no+"/review",a.token(),Map.of("requestId","M12-self","expectedVersion",0,"decision","APPROVE","reason","self"),null).path("code").asInt());
            var done=approve(r,pending,"M12-review-first");assertEquals("SUCCEEDED",done.path("status").asText(),done.toString());assertEquals(10,done.path("after").asLong());assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),no));
            assertEquals("SUCCEEDED",approve(r,pending,"M12-review-first").path("status").asText());assertEquals("SUCCEEDED",ok(http("POST","/admin/member/asset-adjustments/"+no+"/resume",r.token(),Map.of("expectedVersion",done.path("version").asLong()),null)).path("status").asText());
            String mt=app.getBean(JwtUtil.class).generate(a.member(),TokenType.MEMBER,a.merchant(),false,Set.of());var source=ok(http("GET","/mini/member/asset-flows/POINT/"+done.path("flowId").asText()+"/source",mt,null,null));assertEquals("ASSET_ADJUSTMENT",source.path("type").asText());assertTrue(source.path("canOpen").asBoolean());assertFalse(source.toString().contains("applicantId"));
            var unrelated=reviewer(a);long unrelatedRole=j.queryForObject("SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?",Long.class,a.merchant(),unrelated.user());
            j.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND role_id=? AND perm_id=(SELECT id FROM admin_permission WHERE perm_code='member:asset:review')",a.merchant(),unrelatedRole);j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,(SELECT id FROM admin_permission WHERE perm_code='member:asset:adjust'))",id(),a.merchant(),unrelatedRole);
            String unrelatedToken=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12"+a.merchant(),"username","M12R"+unrelated.user(),"password",PASSWORDS.get(unrelated.user())),null)).path("token").asText();
            var unrelatedSource=ok(http("GET","/admin/member/"+a.member()+"/asset-flows/POINT/"+done.path("flowId").asText()+"/source",unrelatedToken,null,null));assertFalse(unrelatedSource.path("canOpen").asBoolean());assertTrue(unrelatedSource.path("businessNo").isNull());

            assertEquals("SUCCEEDED",approve(r,create(a,createBody(a,c,"M12-same-source-second")),"M12-review-second").path("status").asText());
            assertEquals(15,approve(r,create(a,createBody(a,content("POINT",-5),"M12-point-negative")),"M12-review-negative").path("after").asLong());
            var stale=create(a,createBody(a,c,"M12-stale"));policy(a,List.of(a.user(),r.user(),r2.user()),1);var recheck=approve(r,stale,"M12-review-stale");assertEquals("RECHECK_REQUIRED",recheck.path("status").asText());
            var revised=new LinkedHashMap<String,Object>(createBody(a,c,"unused"));revised.remove("requestId");revised.put("expectedVersion",recheck.path("version").asLong());var again=ok(http("POST","/admin/member/asset-adjustments/"+stale.path("applicationNo").asText()+"/revise",a.token(),revised,null));assertEquals(2,again.path("revision").asInt());assertEquals("SUCCEEDED",approve(r,again,"M12-review-revised").path("status").asText());
            var account=j.queryForMap("SELECT balance,total_earn,total_used,version FROM point_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());assertEquals(0L,((Number)account.get("total_earn")).longValue());assertEquals(0L,((Number)account.get("total_used")).longValue());
            event("P06_POINT_FRESH_SQL",Map.of("merchant",a.merchant(),"applicant",a.user(),"reviewer",r.user(),"account",account,"applications",j.queryForList("SELECT application_no,status,version,revision,flow_id FROM member_asset_adjustment WHERE merchant_id=? ORDER BY id",a.merchant()),"flows",j.queryForList("SELECT biz_no,amount,before_balance,after_balance,operator_id FROM point_flow WHERE merchant_id=? ORDER BY id",a.merchant()),"retainedPrefix","M12"));
        }finally{event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12"));}
    }

    @Test void storedTracksAndSafety()throws Exception{
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var a=actor("ALL");var r=reviewer(a);var j=db();policy(a,List.of(r.user()),0);
            for(var pair:List.of(content("PRINCIPAL",100),content("GIFT",30),content("PRINCIPAL",-20),content("GIFT",-10))){String key="M12-"+pair.get("kind")+"-"+pair.get("delta");var done=approve(r,create(a,createBody(a,pair,key)),key+"-review");assertEquals("SUCCEEDED",done.path("status").asText(),done.toString());}
            var account=j.queryForMap("SELECT * FROM stored_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());assertEquals(80L,((Number)account.get("balance")).longValue());assertEquals(20L,((Number)account.get("gift_balance")).longValue());assertEquals(0L,((Number)account.get("total_recharge")).longValue());
            assertFalse(preview(a,content("PRINCIPAL",-81)).path("eligibility").path("eligible").asBoolean());
            var pending=create(a,createBody(a,content("GIFT",1),"M12-freeze-after-submit"));j.update("UPDATE stored_account SET frozen_principal=1,version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());
            assertEquals("RECHECK_REQUIRED",approve(r,pending,"M12-freeze-review").path("status").asText());assertFalse(preview(a,content("GIFT",1)).path("eligibility").path("eligible").asBoolean());
            j.update("UPDATE stored_account SET frozen_principal=0,version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());
            var pending2=create(a,createBody(a,content("PRINCIPAL",1),"M12-version-change"));j.update("UPDATE stored_account SET version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());assertEquals("RECHECK_REQUIRED",approve(r,pending2,"M12-version-review").path("status").asText());
            var rejected=create(a,createBody(a,content("GIFT",1),"M12-reject"));assertEquals("REJECTED",ok(http("POST","/admin/member/asset-adjustments/"+rejected.path("applicationNo").asText()+"/review",r.token(),Map.of("requestId","M12-reject-review","expectedVersion",0,"decision","REJECT","reason","Evidence insufficient"),null)).path("status").asText());
            var cancelled=create(a,createBody(a,content("GIFT",1),"M12-cancel"));String cancelPath="/admin/member/asset-adjustments/"+cancelled.path("applicationNo").asText()+"/cancel";assertEquals("CANCELLED",ok(http("POST",cancelPath,a.token(),Map.of("expectedVersion",0),null)).path("status").asText());assertEquals("CANCELLED",ok(http("POST",cancelPath,a.token(),Map.of("expectedVersion",0),null)).path("status").asText());
            var invalid=new LinkedHashMap<String,Object>(content("GIFT",1));invalid.put("approverId",r.user());assertEquals(1000,http("POST","/admin/member/"+a.member()+"/asset-adjustments/preview",a.token(),invalid,null).path("code").asInt());invalid.remove("approverId");invalid.put("delta",1.1);assertEquals(1000,http("POST","/admin/member/"+a.member()+"/asset-adjustments/preview",a.token(),invalid,null).path("code").asInt());
            j.update("UPDATE stored_account SET balance=81,version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());var mismatch=preview(a,content("PRINCIPAL",1));assertTrue(mismatch.path("gaps").toString().contains("LEDGER_MISMATCH"));j.update("UPDATE stored_account SET balance=80,version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());
            event("P06_STORED_FRESH_SQL",Map.of("merchant",a.merchant(),"account",j.queryForMap("SELECT * FROM stored_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member()),"flows",j.queryForList("SELECT * FROM stored_flow WHERE merchant_id=? ORDER BY id",a.merchant()),"applications",j.queryForList("SELECT application_no,status,kind,delta,version FROM member_asset_adjustment WHERE merchant_id=? ORDER BY id",a.merchant()),"retainedPrefix","M12"));
        }finally{event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12"));}
    }

    @Test void approvalCommitWindowAndReviewRace()throws Exception{
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class,Audit12MemberTransactionProbe.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var a=actor("ALL");var r=reviewer(a);var r2=reviewer(a);var j=db();policy(a,List.of(r.user(),r2.user()),0);
            var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
            try{
                var pending=create(a,createBody(a,content("POINT",10),"M12-race"));Audit12MemberTransactionProbe.race(a.user());
                var one=pool.submit(()->http("POST","/admin/member/asset-adjustments/"+pending.path("applicationNo").asText()+"/review",r.token(),Map.of("requestId","M12-race-1","expectedVersion",0,"decision","APPROVE","reason","first"),null));
                var two=pool.submit(()->http("POST","/admin/member/asset-adjustments/"+pending.path("applicationNo").asText()+"/review",r2.token(),Map.of("requestId","M12-race-2","expectedVersion",0,"decision","APPROVE","reason","second"),null));
                assertTrue(Audit12MemberTransactionProbe.raceAttempts.await(10,java.util.concurrent.TimeUnit.SECONDS));Audit12MemberTransactionProbe.raceGo.countDown();assertTrue(Audit12MemberTransactionProbe.firstAcquired.await(10,java.util.concurrent.TimeUnit.SECONDS));
                assertTrue(Audit12MemberTransactionProbe.driverEntered.await(10,java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(1,Audit12MemberTransactionProbe.observations.stream().filter(v->v.startsWith("MYSQL_LOCK_CALL_RETURN")).count());
                assertFalse(one.isDone());assertFalse(two.isDone());event("P06_HELD_LOCK_INTERVAL",Map.of("observations",List.copyOf(Audit12MemberTransactionProbe.observations),"firstHoldsLock",true,"secondDriverNotReturned",true,"directDataLocksRead",false));Audit12MemberTransactionProbe.releaseFirst.countDown();var result1=one.get(30,java.util.concurrent.TimeUnit.SECONDS);var result2=two.get(30,java.util.concurrent.TimeUnit.SECONDS);assertEquals(Set.of(0,3000),Set.of(result1.path("code").asInt(),result2.path("code").asInt()));
                assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),pending.path("applicationNo").asText()));event("P06_TWO_REVIEWERS_REAL_SQL",Map.of("observations",List.copyOf(Audit12MemberTransactionProbe.observations),"one",result1,"two",result2,"application",pending.path("applicationNo").asText()));Audit12MemberTransactionProbe.clear();
                var change=create(a,createBody(a,content("POINT",10),"M12-post-approve-version"));long appId=j.queryForObject("SELECT id FROM member_asset_adjustment WHERE merchant_id=? AND application_no=?",Long.class,a.merchant(),change.path("applicationNo").asText());Audit12MemberTransactionProbe.approval(appId);
                var approval=pool.submit(()->approve(r,change,"M12-window-review"));assertTrue(Audit12MemberTransactionProbe.committed.await(10,java.util.concurrent.TimeUnit.SECONDS));
                assertEquals("EXECUTING",j.queryForObject("SELECT status FROM member_asset_adjustment WHERE merchant_id=? AND id=?",String.class,a.merchant(),appId));
                j.update("UPDATE point_account SET version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());
                Audit12MemberTransactionProbe.continueExecution.countDown();var observed=approval.get(30,java.util.concurrent.TimeUnit.SECONDS);assertEquals("RECHECK_REQUIRED",observed.path("status").asText());assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),change.path("applicationNo").asText()));
                event("P06_POST_COMMIT_ACCOUNT_CHANGE",Map.of("observations",List.copyOf(Audit12MemberTransactionProbe.observations),"result",observed,"account",j.queryForMap("SELECT balance,version FROM point_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member())));
                Audit12MemberTransactionProbe.clear();
                var revoked=create(a,createBody(a,content("POINT",10),"M12-post-approve-disabled"));long revokedId=j.queryForObject("SELECT id FROM member_asset_adjustment WHERE merchant_id=? AND application_no=?",Long.class,a.merchant(),revoked.path("applicationNo").asText());Audit12MemberTransactionProbe.approval(revokedId);
                var revokedFuture=pool.submit(()->approve(r,revoked,"M12-disable-review"));assertTrue(Audit12MemberTransactionProbe.committed.await(10,java.util.concurrent.TimeUnit.SECONDS));
                // This is ordinary DML after an observed committed transaction, not the forbidden waiting-lock revocation scenario.
                j.update("UPDATE admin_user SET status=0,authorization_version=authorization_version+1 WHERE merchant_id=? AND id=?",a.merchant(),a.user());Audit12MemberTransactionProbe.continueExecution.countDown();
                var revokedResult=revokedFuture.get(30,java.util.concurrent.TimeUnit.SECONDS);assertEquals("RECHECK_REQUIRED",revokedResult.path("status").asText());assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),revoked.path("applicationNo").asText()));
                event("P06_POST_COMMIT_APPLICANT_DISABLED",Map.of("observations",List.copyOf(Audit12MemberTransactionProbe.observations),"result",revokedResult));
                j.update("UPDATE admin_user SET status=1,authorization_version=authorization_version+1 WHERE merchant_id=? AND id=?",a.merchant(),a.user());
                Audit12MemberTransactionProbe.clear();
                assertEquals("SUCCEEDED",approve(r,create(a,createBody(a,content("PRINCIPAL",100),"M12-window-stored-seed")),"M12-window-stored-seed-review").path("status").asText());
                for(String mutation:List.of("balance","frozen")){
                    var fresh=create(a,createBody(a,content("GIFT",1),"M12-window-"+mutation));long aid=j.queryForObject("SELECT id FROM member_asset_adjustment WHERE merchant_id=? AND application_no=?",Long.class,a.merchant(),fresh.path("applicationNo").asText());Audit12MemberTransactionProbe.approval(aid);
                    var future=pool.submit(()->approve(r,fresh,"M12-window-review-"+mutation));assertTrue(Audit12MemberTransactionProbe.committed.await(10,java.util.concurrent.TimeUnit.SECONDS));
                    if(mutation.equals("balance"))j.update("UPDATE stored_account SET balance=101,version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());else j.update("UPDATE stored_account SET frozen_gift=1,version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());
                    var changedAccount=j.queryForMap("SELECT * FROM stored_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());Audit12MemberTransactionProbe.continueExecution.countDown();var output=future.get(30,java.util.concurrent.TimeUnit.SECONDS);assertEquals("RECHECK_REQUIRED",output.path("status").asText());assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),fresh.path("applicationNo").asText()));assertEquals(changedAccount,j.queryForMap("SELECT * FROM stored_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member()));
                    event("P06_POST_COMMIT_"+mutation.toUpperCase(Locale.ROOT),Map.of("observations",List.copyOf(Audit12MemberTransactionProbe.observations),"result",output,"changedAccount",changedAccount));
                    j.update("UPDATE stored_account SET balance=100,frozen_gift=0,version=version+1 WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());Audit12MemberTransactionProbe.clear();
                }


            }finally{Audit12MemberTransactionProbe.clear();pool.shutdownNow();assertTrue(pool.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS));}
        }finally{event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12"));}
    }

    static Path resumeFile(){return Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_DATADIR")).getParent().resolve("m12-adjustment-resume.json");}
    @Test void executionAuditSqlFailure()throws Exception{
        IDS.set(895612010000L);
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var a=actor("ALL");var r=reviewer(a);var j=db();assertEquals(895612010001L,a.merchant());assertEquals(895612010014L,r.user());policy(a,List.of(r.user()),0);
            j.update("INSERT INTO point_account(id,merchant_id,member_id,balance) VALUES(?,?,?,0)",id(),a.merchant(),a.member());var before=j.queryForMap("SELECT * FROM point_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member());
            var c=new LinkedHashMap<String,Object>(content("POINT",10));c.put("relatedBizNo","M12-AUDIT-EXEC");var pending=create(a,createBody(a,c,"M12-audit-fault"));var failed=approve(r,pending,"M12-audit-review");assertEquals("FAILED",failed.path("status").asText(),failed.toString());
            assertEquals(before,j.queryForMap("SELECT * FROM point_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member()));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=?",Integer.class,a.merchant()));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='asset_adjustment_execute'",Integer.class,a.merchant()));
            event("P06_REAL_AUDIT_INSERT_ROLLBACK",Map.of("merchant",a.merchant(),"reviewer",r.user(),"before",before,"after",j.queryForMap("SELECT * FROM point_account WHERE merchant_id=? AND member_id=?",a.merchant(),a.member()),"failed",failed,"flows",j.queryForList("SELECT * FROM point_flow WHERE merchant_id=?",a.merchant())));
            var path=resumeFile();Files.createFile(path,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
            JSON.writeValue(path.toFile(),Map.of("merchant",a.merchant(),"member",a.member(),"reviewer",r.user(),"username","M12R"+r.user(),"password",PASSWORDS.get(r.user()),"applicationNo",failed.path("applicationNo").asText(),"version",failed.path("version").asLong()));event("PRIVATE_RESUME_FIXTURE",Map.of("location","owner-only file beside isolated datadir; secret withheld","mode","0600"));
        }finally{event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12"));}
    }
    @Test void resumeOriginalAfterAuditFaultRemoved()throws Exception{
        var saved=JSON.readTree(resumeFile().toFile());
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();long merchant=saved.path("merchant").asLong();String no=saved.path("applicationNo").asText();var j=db();
            String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","M12"+merchant,"username",saved.path("username").asText(),"password",saved.path("password").asText()),null)).path("token").asText();
            var done=ok(http("POST","/admin/member/asset-adjustments/"+no+"/resume",token,Map.of("expectedVersion",saved.path("version").asLong()),null));assertEquals("SUCCEEDED",done.path("status").asText(),done.toString());assertEquals(10,done.path("after").asLong());
            var replay=ok(http("POST","/admin/member/asset-adjustments/"+no+"/resume",token,Map.of("expectedVersion",saved.path("version").asLong()),null));assertEquals("SUCCEEDED",replay.path("status").asText());assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,merchant,no));
            event("P06_ORIGINAL_NO_RESUMED",Map.of("application",done,"account",j.queryForMap("SELECT * FROM point_account WHERE merchant_id=? AND member_id=?",merchant,saved.path("member").asLong()),"flows",j.queryForList("SELECT * FROM point_flow WHERE merchant_id=?",merchant)));Files.delete(resumeFile());
        }finally{event("CLOSED",Map.of("httpPort",port,"privateResumeFileExists",Files.exists(resumeFile())));}
    }

    @Test void unknownCommitAndScheduledRecovery()throws Exception{
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class,Audit12MemberTransactionProbe.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("member-author-inputs",config(false)))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();var a=actor("ALL");var r=reviewer(a);var j=db();policy(a,List.of(r.user()),0);
            var pending=create(a,createBody(a,content("POINT",10),"M12-commit-unknown"));long id=j.queryForObject("SELECT id FROM member_asset_adjustment WHERE merchant_id=? AND application_no=?",Long.class,a.merchant(),pending.path("applicationNo").asText());Audit12MemberTransactionProbe.loseExecutionId=id;
            var result=approve(r,pending,"M12-commit-review");assertEquals("SUCCEEDED",result.path("status").asText());assertTrue(Audit12MemberTransactionProbe.observations.contains("MYSQL_COMMIT_RETURNED_ACK_FAILURE_INJECTED"));
            var resume=ok(http("POST","/admin/member/asset-adjustments/"+pending.path("applicationNo").asText()+"/resume",r.token(),Map.of("expectedVersion",result.path("version").asLong()),null));assertEquals("SUCCEEDED",resume.path("status").asText());assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),pending.path("applicationNo").asText()));event("P06_LOST_EXECUTION_ACK",Map.of("observations",List.copyOf(Audit12MemberTransactionProbe.observations),"result",result,"boundary","Controlled JDBC acknowledgement exception after actual MySQL commit, not an external network outage"));Audit12MemberTransactionProbe.clear();
            assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM member_asset_adjustment WHERE status='EXECUTING'",Integer.class));
            var approved=create(a,createBody(a,content("POINT",10),"M12-scheduled-recovery"));long recoveryId=j.queryForObject("SELECT id FROM member_asset_adjustment WHERE merchant_id=? AND application_no=?",Long.class,a.merchant(),approved.path("applicationNo").asText());Audit12MemberTransactionProbe.loseApprovalId=recoveryId;
            assertEquals(5000,http("POST","/admin/member/asset-adjustments/"+approved.path("applicationNo").asText()+"/review",r.token(),Map.of("requestId","M12-scheduled-review","expectedVersion",0,"decision","APPROVE","reason","M12 approved"),null).path("code").asInt());
            assertEquals("EXECUTING",j.queryForObject("SELECT status FROM member_asset_adjustment WHERE merchant_id=? AND id=?",String.class,a.merchant(),recoveryId));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),approved.path("applicationNo").asText()));Audit12MemberTransactionProbe.clear();
            j.update("UPDATE member_asset_adjustment SET updated_at=DATE_SUB(NOW(3),INTERVAL 40 SECOND) WHERE merchant_id=? AND id=?",a.merchant(),recoveryId);
            app.getBean(com.dining.saas.module.member.service.AssetAdjustmentRecovery.class).resumeExecuting();var recovered=ok(http("GET","/admin/member/asset-adjustments/"+approved.path("applicationNo").asText(),r.token(),null,null));assertEquals("SUCCEEDED",recovered.path("status").asText());assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND biz_no=?",Integer.class,a.merchant(),approved.path("applicationNo").asText()));event("P06_RECOVERY_SCANNER",Map.of("result",recovered,"boundary","Actual scheduled bean called directly after controlled fixture aging; not wall-clock timer or production restart acceptance"));
        }finally{Audit12MemberTransactionProbe.clear();event("CLOSED",Map.of("httpPort",port,"retainedPrefix","M12"));}
    }

}
