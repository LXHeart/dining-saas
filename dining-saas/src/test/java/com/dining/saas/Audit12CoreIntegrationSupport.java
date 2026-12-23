package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.mini.gateway.*;
import com.dining.saas.config.ProductionDatabaseTls;
import com.fasterxml.jackson.databind.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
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

/** Independent business inputs and observations; no mocked domain/security/transaction beans. */
class Audit12CoreIntegrationSupport {
    static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    static final Path OUT=Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_RUNTIME_EVIDENCE"));
    static final List<Object> EVENTS=new ArrayList<>();
    static final AtomicLong IDS=new AtomicLong(8900000000000L+System.currentTimeMillis()%1000000000L*1000);
    static final MutableClock TIME=new MutableClock(Instant.parse("2026-12-01T04:00:00Z"));
    static int port;
    static long id(){return IDS.incrementAndGet();}
    static void save(String name,Object value)throws Exception{JSON.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve(name+".json").toFile(),value);}
    static synchronized void event(String type,Object value)throws Exception{EVENTS.add(Map.of("at",Instant.now().toString(),"type",type,"value",value));save("events",EVENTS);}
    static JdbcTemplate fresh(){return new JdbcTemplate(OpeningProductionTestSupport.source());}
    static Map<String,Object> config(){
        Map<String,Object> p=new LinkedHashMap<>();
        p.put("spring.config.location","file:src/main/resources/application.yml");
        p.put("DB_HOST","127.0.0.1");p.put("DB_PORT",OpeningProductionTestSupport.expectedPort());p.put("DB_NAME",OpeningProductionTestSupport.expectedSchema());
        p.put("DB_USERNAME",OpeningProductionTestSupport.required("DINING_TEST_DB_USERNAME"));p.put("DB_PASSWORD",OpeningProductionTestSupport.required("DINING_TEST_DB_PASSWORD"));
        p.put("DB_TLS_TRUSTSTORE_URL",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_URL"));p.put("DB_TLS_TRUSTSTORE_PASSWORD",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_PASSWORD"));
        p.put("DINING_OPENING_AUTHORIZATION_MODE","production");p.put("REDIS_HOST","127.0.0.1");p.put("REDIS_PORT",1);
        p.put("WORKER_ID",23);p.put("DATACENTER_ID",23);
        byte[] key=new byte[32];new SecureRandom().nextBytes(key);p.put("DINING_MASTER_KEY",Base64.getEncoder().encodeToString(key));
        new SecureRandom().nextBytes(key);p.put("JWT_SECRET",Base64.getEncoder().encodeToString(key));
        p.put("DINING_PUBLIC_BASE_URL","http://127.0.0.1:19668");p.put("DINING_QRCODE_MATERIAL_PAGE","pages/table/index");
        p.put("DINING_PAY_GATEWAY","http");p.put("DINING_MINI_GATEWAY","http");p.put("DINING_QRCODE_GATEWAY","http");
        p.put("server.address","127.0.0.1");p.put("server.port",0);p.put("dining.job.enabled",false);
        return p;
    }
    static ConfigurableApplicationContext boot()throws Exception{
        var props=config();
        var app=new SpringApplicationBuilder(DiningSaasApplication.class,ControlledTime.class).profiles("prod")
            .initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("audit12-independent-inputs",props))).run();
        port=((ServletWebServerApplicationContext)app).getWebServer().getPort();
        assertInstanceOf(HttpWxPayGateway.class,app.getBean(WxPayGateway.class));
        assertInstanceOf(HttpWxLoginGateway.class,app.getBean(WxLoginGateway.class));
        assertInstanceOf(HttpWxQrCodeGateway.class,app.getBean(WxQrCodeGateway.class));
        try(var c=app.getBean(DataSource.class).getConnection()){ProductionDatabaseTls.verify(c,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
        var identity=fresh().queryForMap("SELECT @@server_uuid uuid,@@port port,@@datadir datadir,DATABASE() db,CURRENT_USER() account,@@transaction_isolation isolation_level");
        assertEquals(OpeningProductionTestSupport.expectedPort(),((Number)identity.get("port")).intValue());assertEquals(OpeningProductionTestSupport.expectedUuid(),identity.get("uuid"));
        event("BOOT",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"profile","prod","identity",identity,"clock",TIME.instant().toString(),"jobs",false,"tls","actual Connection verified","authority","real component-scanned production loader"));
        return app;
    }
    static JsonNode http(String method,String path,String token,Object body,String key)throws Exception{
        String raw=body==null?"":JSON.writeValueAsString(body);
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).header("Content-Type","application/json");
        if(token!=null)b.header("Authorization","Bearer "+token);if(key!=null)b.header("Idempotency-Key",key);
        var response=HttpClient.newHttpClient().send(b.method(method,HttpRequest.BodyPublishers.ofString(raw)).build(),HttpResponse.BodyHandlers.ofString());
        JsonNode result=JSON.readTree(response.body());
        if(path.endsWith("/login"))event("HTTP_LOGIN",Map.of("method",method,"path",path,"httpStatus",response.statusCode(),"resultCode",result.path("code").asInt(),"secretFields","withheld"));
        else event("HTTP",Map.of("method",method,"path",path,"request",body==null?Map.of():body,"key",key==null?"ABSENT":key,"httpStatus",response.statusCode(),"response",result));
        return result;
    }
    static JsonNode ok(JsonNode result){assertEquals(0,result.path("code").asInt(),result.toString());return result.path("data");}
    record Actor(long tenant,long user,long shop,long member,String token){}
    static Actor actor(String label,String scope)throws Exception{
        long tenant=id(),user=id(),shop=id(),member=id(),role=id();String pw=UUID.randomUUID()+"Aa!";
        event("FIXTURE_INTENT",Map.of("label",label,"merchant",tenant,"admin",user,"shop",shop,"member",member,"role",role,"scope",scope,"retention","keep exact own records; no broad deletes"));
        var j=fresh();j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",tenant,"Q12"+tenant,"Audit12-"+label);
        j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,?,1)",shop,tenant,"Audit12-"+label);
        j.update("INSERT INTO member(id,merchant_id,openid,nickname,level,status) VALUES(?,?,?, ?,1,1)",member,tenant,"Q12-"+member,"Audit12-member");
        j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'audit12',?,0,1,?)",user,tenant,new BCryptPasswordEncoder().encode(pw),scope);
        j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'audit12','Audit12 legitimate operator',0)",role,tenant);
        j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),tenant,user,role);
        for(String perm:List.of("table:operate","order:refund","report:view","account:manage","member:asset:view")){
            long pid=j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,perm);
            j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),tenant,role,pid);
        }
        if(scope.equals("SET"))j.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id(),tenant,user,shop);
        var login=ok(http("POST","/admin/login",null,Map.of("merchantNo","Q12"+tenant,"username","audit12","password",pw),null));
        assertFalse(login.path("token").asText().isBlank());
        event("ACTOR_COMMITTED",j.queryForMap("SELECT id,merchant_id,is_super,status,scope_mode FROM admin_user WHERE id=?",user));
        return new Actor(tenant,user,shop,member,login.path("token").asText());
    }
    static String coupon(Actor a,int type,String expires,boolean missing)throws Exception{
        var j=fresh();long template=id(),instance=id();String no="Q12"+instance;
        if(!missing)j.update("INSERT INTO coupon_template(id,merchant_id,name,type,face_value,valid_type,valid_days) VALUES(?,?,?, ?,?,2,2)",template,a.tenant(),"Audit12-type-"+type,type,type==1?80:500);
        j.update("INSERT INTO coupon_instance(id,merchant_id,template_id,coupon_no,member_id,status,obtained_at,expire_at) VALUES(?,?,?,?,?,0,'2026-11-30 12:00:00',?)",instance,a.tenant(),template,no,a.member(),expires);
        event("COUPON_FIXTURE",Map.of("couponNo",no,"tenant",a.tenant(),"type",type,"template",template,"missingTemplate",missing,"expireAt",expires));return no;
    }
    static List<Map<String,Object>> couponRead(String no){return fresh().queryForList("SELECT id,merchant_id,template_id,coupon_no,status,used_at,used_order_no FROM coupon_instance WHERE coupon_no=?",no);}
    static List<Map<String,Object>> uses(String no){return fresh().queryForList("SELECT id,merchant_id,coupon_no,order_no,discount_amount,used_at FROM coupon_use_record WHERE coupon_no=?",no);}
    static final class MutableClock extends Clock { volatile Instant value; MutableClock(Instant i){value=i;} public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return Clock.fixed(value,z);}public Instant instant(){return value;} }
    @TestConfiguration(proxyBeanMethods=false) static class ControlledTime {@Bean @Primary Clock audit12Clock(){return TIME;}}
}
