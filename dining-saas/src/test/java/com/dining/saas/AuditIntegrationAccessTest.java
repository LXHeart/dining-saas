package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.mini.gateway.*;
import com.dining.saas.config.ProductionDatabaseTls;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import static org.junit.jupiter.api.Assertions.*;

/** Independent full-main prod HTTP/JWT/MySQL validation; no synthetic authority or mocked beans. */
class AuditIntegrationAccessTest {
    static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    static final long A=8829110101L,B=8829110102L,UA=8829110201L,UB=8829110202L,P=8829110301L;
    static final Path OUT=Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_RUNTIME_EVIDENCE"));
    static final List<Object> EVENTS=new ArrayList<>();
    static int port;
    static void save(String name,Object value)throws Exception{JSON.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve(name+".json").toFile(),value);}
    static synchronized void event(String type,Object value)throws Exception{EVENTS.add(Map.of("at",Instant.now().toString(),"type",type,"value",value));save("events",EVENTS);}
    static Map<String,Object> config(boolean tracked){
        Map<String,Object> p=new LinkedHashMap<>();
        p.put("spring.config.location","file:src/main/resources/application.yml");
        p.put("DB_HOST","127.0.0.1");p.put("DB_PORT",3467);p.put("DB_NAME","dining_saas");
        p.put("DB_USERNAME",OpeningProductionTestSupport.required("DINING_TEST_DB_USERNAME"));
        p.put("DB_PASSWORD",OpeningProductionTestSupport.required("DINING_TEST_DB_PASSWORD"));
        p.put("DB_TLS_TRUSTSTORE_URL",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_URL"));
        p.put("DB_TLS_TRUSTSTORE_PASSWORD",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_PASSWORD"));
        p.put("DINING_OPENING_AUTHORIZATION_MODE","production");p.put("REDIS_HOST","127.0.0.1");p.put("REDIS_PORT",1);
        p.put("WORKER_ID",22);p.put("DATACENTER_ID",22);
        byte[] key=new byte[32];new SecureRandom().nextBytes(key);p.put("DINING_MASTER_KEY",Base64.getEncoder().encodeToString(key));
        new SecureRandom().nextBytes(key);p.put("JWT_SECRET",Base64.getEncoder().encodeToString(key));
        p.put("DINING_PUBLIC_BASE_URL","http://127.0.0.1:19667");p.put("DINING_QRCODE_MATERIAL_PAGE","pages/table/index");
        p.put("DINING_PAY_GATEWAY","http");p.put("DINING_MINI_GATEWAY","http");p.put("DINING_QRCODE_GATEWAY","http");
        p.put("server.address","127.0.0.1");p.put("server.port",0);p.put("dining.job.enabled",false);
        for(String s:List.of("w1a","w1b","w1c"))p.put("dining.opening.writer-"+s+"-enabled",tracked);
        return p;
    }
    static JdbcTemplate fresh(){return new JdbcTemplate(OpeningProductionTestSupport.source());}
    static JsonNode http(String method,String path,String token,Object body)throws Exception{
        String raw=body==null?"":JSON.writeValueAsString(body);
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(25)).header("Content-Type","application/json");
        if(token!=null)b.header("Authorization","Bearer "+token);
        var response=HttpClient.newHttpClient().send(b.method(method,HttpRequest.BodyPublishers.ofString(raw)).build(),HttpResponse.BodyHandlers.ofString());
        JsonNode result=JSON.readTree(response.body());
        if(path.endsWith("/login"))event("HTTP",Map.of("method",method,"path",path,"status",response.statusCode(),"resultCode",result.path("code").asInt(),"credentialsAndToken","not recorded"));
        else {
            JsonNode safeBody=body==null?JSON.createObjectNode():JSON.valueToTree(body);
            if(safeBody.isObject())for(String field:List.of("password","adminPassword"))if(safeBody.has(field))((ObjectNode)safeBody).put(field,"[not recorded]");
            event("HTTP",Map.of("method",method,"path",path,"request",safeBody,"status",response.statusCode(),"response",result));
        }
        return result;
    }
    static String login(String merchant,String password)throws Exception{
        JsonNode r=http("POST","/admin/login",null,Map.of("merchantNo",merchant,"username","integration-owner","password",password));
        assertEquals(0,r.path("code").asInt(),r.toString());return r.path("data").path("token").asText();
    }
    @Test void cp1FullProductionHttpPositiveAndTenantRevocation()throws Exception{
        var props=config(true);
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod")
                .initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("independent-qa-inputs",props))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();
            assertInstanceOf(HttpWxPayGateway.class,app.getBean(WxPayGateway.class));
            assertInstanceOf(HttpWxLoginGateway.class,app.getBean(WxLoginGateway.class));
            assertInstanceOf(HttpWxQrCodeGateway.class,app.getBean(WxQrCodeGateway.class));
            assertEquals("false",app.getEnvironment().getProperty("dining.job.enabled"));
            var j=fresh();
            try(var c=app.getBean(DataSource.class).getConnection()){
                ProductionDatabaseTls.verify(c,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));
            }
            var identity=j.queryForMap("SELECT @@server_uuid uuid,@@port port,@@datadir datadir,DATABASE() db,CURRENT_USER() account");
            assertEquals(3467,((Number)identity.get("port")).intValue());assertEquals("fc538732-eb8a-11f1-8f21-9045aa859a76",identity.get("uuid"));
            event("BOOT",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"bind","127.0.0.1","profile","prod","identity",identity,"jobs",false,"gateways",List.of(app.getBean(WxPayGateway.class).getClass().getName(),app.getBean(WxLoginGateway.class).getClass().getName(),app.getBean(WxQrCodeGateway.class).getClass().getName()),"tls","actual Connection verified","authority","real component-scanned production loader"));
            assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id IN (?,?)",Integer.class,A,B));
            assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=?",Integer.class,P));
            String pw=UUID.randomUUID()+"Aa!";String hash=new BCryptPasswordEncoder().encode(pw);
            for(long id:new long[]{A,B})j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",id,"IQ"+id,"integration-qa-"+id);
            j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'integration-owner',?,1,1,'ALL'),(?,?,'integration-owner',?,1,1,'ALL')",UA,A,hash,UB,B,hash);
            j.update("INSERT INTO platform_user(id,username,password_hash,real_name,status) VALUES(?,'integration-platform',?,'independent QA',1)",P,hash);
            j.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,1)",P+1,P);
            event("FIXTURE",Map.of("merchants",List.of(A,B),"admins",List.of(UA,UB),"platformUser",P,"platformRoleLink",P+1,"policy","retain exact objects for downstream; no external funds"));
            String a=login("IQ"+A,pw),b=login("IQ"+B,pw);
            Map<String,Object> payload=new LinkedHashMap<>(Map.of("name","QA coupon A","type",2,"faceValue",100,"validType",2,"validDays",3));
            var ar=http("POST","/admin/coupon/template",a,payload);assertEquals(0,ar.path("code").asInt(),ar.toString());long ca=ar.path("data").asLong();
            var br=http("POST","/admin/coupon/template",b,payload);assertEquals(0,br.path("code").asInt(),br.toString());long cb=br.path("data").asLong();
            assertEquals(A,j.queryForObject("SELECT merchant_id FROM coupon_template WHERE id=?",Long.class,ca));
            assertEquals(B,j.queryForObject("SELECT merchant_id FROM coupon_template WHERE id=?",Long.class,cb));
            event("POSITIVE_SQL",j.queryForList("SELECT id,merchant_id,name,issued_quantity FROM coupon_template WHERE id IN (?,?)",ca,cb));
            var beforeB=j.queryForList("SELECT id,merchant_id,name,issued_quantity,updated_at FROM coupon_template WHERE merchant_id=? ORDER BY id",B);
            payload.put("merchantId",B);var forged=http("POST","/admin/coupon/template",a,payload);assertEquals(1000,forged.path("code").asInt());payload.remove("merchantId");
            payload.put("issuedQuantity",99);assertEquals(1000,http("POST","/admin/coupon/template",a,payload).path("code").asInt());payload.remove("issuedQuantity");
            assertNotEquals(0,http("PUT","/admin/coupon/template/"+cb,a,payload).path("code").asInt());
            assertEquals(beforeB,j.queryForList("SELECT id,merchant_id,name,issued_quantity,updated_at FROM coupon_template WHERE merchant_id=? ORDER BY id",B));
            event("B_UNCHANGED",beforeB);
            var platform=http("POST","/platform/login",null,Map.of("username","integration-platform","password",pw));assertEquals(0,platform.path("code").asInt());
            String pt=platform.path("data").path("token").asText();
            var onboard=http("POST","/platform/merchant/onboard",pt,Map.of("name","integration-qa-platform-created","shortName","IQ","contactName","QA","adminUsername","qa-created-owner","adminPassword",pw,"contractMode","DRAFT_ONLY"));
            assertEquals(0,onboard.path("code").asInt(),onboard.toString());long created=onboard.path("data").path("id").asLong();
            assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND is_super=1",Integer.class,created));
            event("PLATFORM_CREATED_SQL",j.queryForMap("SELECT id,merchant_no,name,status FROM merchant WHERE id=?",created));
            j.update("UPDATE admin_user SET token_version=token_version+1 WHERE id=?",UA);
            assertEquals(2001,http("POST","/admin/coupon/template",a,payload).path("code").asInt());
            assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM coupon_template WHERE merchant_id=?",Integer.class,A));
            event("REVOCATION_SQL",j.queryForMap("SELECT id,merchant_id,status,token_version FROM admin_user WHERE id=?",UA));
            save("cp1-result",Map.of("result","PASS","scope","full prod Boot + real gateways/TLS + actual JWT HTTP legal A/B/platform writes and cross-tenant/system-field/revocation rejection","createdMerchant",created,"couponIds",List.of(ca,cb),"retained",true));
        }finally{event("HTTP_PROCESS_CLOSED",Map.of("pid",ProcessHandle.current().pid(),"port",port,"database","retained and still owned by integration QA"));}
    }
}
