package com.dining.saas;

import com.dining.saas.security.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.*;
import java.util.*;
import java.security.KeyPairGenerator;
import static org.junit.jupiter.api.Assertions.*;

/** Independent CR02 SQL/HTTP fixtures, all owned by the new registered CR02 instance.
 * Reuses only existing startup/TLS/HTTP utility; no legacy test method is invoked. */
class Cr02QaSupport extends Audit12CoreIntegrationSupport {
    record Fixture(Actor actor,long customer,long table,long session,long dish,long sku,String appid,String guest,String member,String sessionNo){}
    static ConfigurableApplicationContext start()throws Exception {
        TIME.value=Instant.now();var props=config();byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);props.put("dining.order.quote-signing-key",Base64.getEncoder().encodeToString(key));props.put("dining.pay.wxpay-host","http://127.0.0.1:1");
        var app=new org.springframework.boot.builder.SpringApplicationBuilder(DiningSaasApplication.class,ControlledTime.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("cr02-independent-inputs",props))).run();
        port=((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)app).getWebServer().getPort();
        try(var c=app.getBean(javax.sql.DataSource.class).getConnection()){com.dining.saas.config.ProductionDatabaseTls.verify(c,com.dining.saas.config.ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
        var identity=fresh().queryForMap("SELECT @@server_uuid uuid,@@port port,DATABASE() db,CURRENT_USER() account");assertEquals(3469,((Number)identity.get("port")).intValue());
        event("CR02_BOOT",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"profile","prod","identity",identity,"jobs",false));return app;
    }
    static Fixture fixture(ConfigurableApplicationContext app,String label)throws Exception {
        Actor a=actor("CR02-"+label,"ALL");var j=fresh();
        j.update("UPDATE shop SET business_status=1 WHERE id=?",a.shop());
        FixtureEntitlements.active(j,a.tenant());
        FixtureShopOpening.created(j,a.tenant(),a.shop(),id());
        FixtureShopCalendar.set(j,app.getBean(PlatformTransactionManager.class),a.tenant(),a.shop(),FixtureShopCalendar.allDay());
        String appid="wxcr02"+a.tenant();long customer=id(),table=id(),session=id(),category=id(),dish=id(),sku=id();String sessionNo="CR02S"+session;
        j.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status,deployed_version) VALUES(?,?,?,'local-controlled',1,'CR02')",id(),a.tenant(),appid);
        j.update("UPDATE member SET identity_appid=? WHERE id=?",appid,a.member());
        j.update("INSERT INTO customer_identity(id,merchant_id,appid,openid,status) VALUES(?,?,?, ?,1)",customer,a.tenant(),appid,"guest"+customer);
        j.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?,'CR02',?,1,?)",table,a.tenant(),a.shop(),"CR02QR"+table,session);
        j.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,people_count,people_version) VALUES(?,?,?,?,?,1,2,1)",session,a.tenant(),a.shop(),table,sessionNo);
        for(var principal:List.of(Map.entry("CUSTOMER",customer),Map.entry("MEMBER",a.member())))j.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,?,?)",id(),a.tenant(),session,principal.getKey(),principal.getValue());
        j.update("INSERT INTO dish_category(id,merchant_id,shop_id,name,status) VALUES(?,?,?,'CR02主食',1)",category,a.tenant(),a.shop());
        j.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price,vip_price,status,sold_out) VALUES(?,?,?,?,'CR02饭',1,2500,1800,1,0)",dish,a.tenant(),a.shop(),category);
        j.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'',0,1)",sku,a.tenant(),dish);
        var generator=KeyPairGenerator.getInstance("RSA");generator.initialize(2048);String pem="-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(generator.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        var cipher=app.getBean(SecretCipher.class);j.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,cert_expire_at,notify_token,status) VALUES(?,?,'wechat',?,'CR02LOCAL',?,?,'CR02LOCAL',?, ?,1)",id(),a.tenant(),appid,cipher.encryptString("cr02-local-key-0123456789-abcdefgh"),cipher.encryptString(pem),LocalDateTime.now().plusYears(1),"cr02"+a.tenant());
        String guest=app.getBean(JwtUtil.class).generate(customer,TokenType.CUSTOMER,a.tenant(),false,Set.of(),false,120,0,JwtUtil.Purpose.ACCESS,appid);
        String member=app.getBean(JwtUtil.class).generate(a.member(),TokenType.MEMBER,a.tenant(),false,Set.of());
        event("CR02_FIXTURE",Map.of("tenant",a.tenant(),"shop",a.shop(),"customer",customer,"member",a.member(),"session",sessionNo,"dish",dish,"sku",sku,"identityBoundary","Locally signed controlled identity, real JWT/DB checks; no WeChat login","openingBoundary","Explicit synthetic subscription and resource opening receipt, no commercial or real deployment claim"));
        return new Fixture(a,customer,table,session,dish,sku,appid,guest,member,sessionNo);
    }
    static Map<String,Object> request(Fixture f, Long sku,boolean stored){var line=new LinkedHashMap<String,Object>();line.put("dishId",Long.toString(f.dish()));line.put("skuId",sku==null?null:Long.toString(sku));line.put("qty",1);line.put("specIds",List.of());var body=new LinkedHashMap<String,Object>();body.put("sessionNo",f.sessionNo());body.put("items",List.of(line));body.put("usePoint",0);body.put("useStored",stored);return body;}
    static JsonNode create(Fixture f,String token,String key,boolean stored)throws Exception {var body=request(f,f.sku(),stored);var quote=ok(http("POST","/mini/order/preview",token,body,key));body.put("quoteProof",quote.path("quote").path("proof").asText());return http("POST","/mini/order/create",token,body,key);}
    static <T> T tenant(long tenant,java.util.concurrent.Callable<T> work)throws Exception {TenantContext.setTenantId(tenant);try{return work.call();}finally{TenantContext.clear();UserContext.clear();}}
}
