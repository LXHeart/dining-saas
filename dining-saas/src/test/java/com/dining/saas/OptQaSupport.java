package com.dining.saas;

import com.dining.saas.config.ProductionDatabaseTls;
import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import javax.sql.DataSource;
import java.security.KeyPairGenerator;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Independent OPT fixtures. Only 3470, real production services, HTTP and fresh MySQL reads. */
class OptQaSupport extends Audit12CoreIntegrationSupport {
    record Staff(long tenant,long user,long shop,long role,String token){}
    record Fixture(Staff cashier,Staff refund,long member,long table,long session,long category,long dishA,long skuA,long dishB,long skuB,String memberToken,String sessionNo){}
    static ConfigurableApplicationContext start(Map<String,Object> extra)throws Exception {
        assertEquals(3470,OpeningProductionTestSupport.expectedPort());assertEquals("audit_opt_20261203",OpeningProductionTestSupport.expectedSchema());
        TIME.value=Instant.now();var p=config();byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);
        p.put("dining.order.quote-signing-key",Base64.getEncoder().encodeToString(key));p.put("dining.pay.wxpay-host","http://127.0.0.1:1");p.putAll(extra);
        var app=new SpringApplicationBuilder(DiningSaasApplication.class,ControlledTime.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("opt-qa-independent",p))).run();
        port=((ServletWebServerApplicationContext)app).getWebServer().getPort();
        assertInstanceOf(HttpWxPayGateway.class,app.getBean(WxPayGateway.class));
        try(var c=app.getBean(DataSource.class).getConnection()){ProductionDatabaseTls.verify(c,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
        var identity=fresh().queryForMap("SELECT @@server_uuid uuid,@@port port,@@datadir datadir,DATABASE() db,CURRENT_USER() account,@@transaction_isolation isolation_level");
        assertEquals(3470,((Number)identity.get("port")).intValue());assertEquals(OpeningProductionTestSupport.expectedUuid(),identity.get("uuid"));
        event("OPT_BOOT",Map.of("pid",ProcessHandle.current().pid(),"httpPort",port,"profile","prod","identity",identity,"tls","VERIFY_IDENTITY actual connection","jobs",false,"paymentBoundary","production HttpWxPayGateway host="+app.getEnvironment().getProperty("dining.pay.wxpay-host")+"; controlled loopback only","writerServiceEnabled",app.getBean(com.dining.saas.module.merchant.service.OpeningOnboardingTx.class).serviceEnabled()));return app;
    }
    static Staff staff(long tenant,long shop,String label,String...permissions)throws Exception {
        var j=fresh();long user=id(),role=id();String password=UUID.randomUUID()+"Aa!";
        event("STAFF_INTENT",Map.of("tenant",tenant,"shop",shop,"user",user,"role",role,"permissions",permissions,"scope","SET"));
        j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,?,0,1,'SET')",user,tenant,"oq"+user,new BCryptPasswordEncoder().encode(password));
        j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,?,0)",role,tenant,"oq"+role,label);
        j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),tenant,user,role);
        j.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id(),tenant,user,shop);
        for(String permission:permissions)j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",id(),tenant,role,permission);
        String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","OQ"+tenant,"username","oq"+user,"password",password),null)).path("token").asText();assertFalse(token.isBlank());return new Staff(tenant,user,shop,role,token);
    }
    static Fixture fixture(ConfigurableApplicationContext app,String label)throws Exception {
        var j=fresh();long tenant=id(),shop=id(),member=id(),table=id(),session=id(),category=id(),a=id(),sa=id(),b=id(),sb=id();String appid="wxoq"+tenant,sessionNo="OQS"+session;
        event("FIXTURE_INTENT",Map.of("label",label,"tenant",tenant,"shop",shop,"member",member,"table",table,"session",session,"dishA",a,"dishB",b,"retention","exact own records retained"));
        j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",tenant,"OQ"+tenant,"OPT QA "+label);
        j.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,1)",shop,tenant,"OPT QA "+label);
        FixtureEntitlements.active(j,tenant);FixtureShopOpening.created(j,tenant,shop,id());FixtureShopCalendar.set(j,app.getBean(PlatformTransactionManager.class),tenant,shop,FixtureShopCalendar.allDay());
        j.update("INSERT INTO member(id,merchant_id,openid,identity_appid,nickname,level,status) VALUES(?,?,?,?,?,1,1)",member,tenant,"oq"+member,appid,"OPT member");
        j.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status,deployed_version) VALUES(?,?,?,'local-controlled',1,'OPT-QA')",id(),tenant,appid);
        j.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?,'OQ',?,1,?)",table,tenant,shop,"OQQR"+table,session);
        j.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,people_count,people_version) VALUES(?,?,?,?,?,1,2,1)",session,tenant,shop,table,sessionNo);
        j.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'MEMBER',?)",id(),tenant,session,member);
        j.update("INSERT INTO dish_category(id,merchant_id,shop_id,name,status) VALUES(?,?,?,'OPT category',1)",category,tenant,shop);
        for(long[] pair:List.of(new long[]{a,sa},new long[]{b,sb})){
            j.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price,status,sold_out) VALUES(?,?,?,?,?,1,5000,1,0)",pair[0],tenant,shop,category,"OPT "+pair[0]);
            j.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'',0,1)",pair[1],tenant,pair[0]);
        }
        j.update("INSERT INTO stored_account(id,merchant_id,member_id,balance) VALUES(?,?,?,100000)",id(),tenant,member);
        var g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);String pem="-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(g.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        var cipher=app.getBean(SecretCipher.class);
        j.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,cert_expire_at,notify_token,status) VALUES(?,?,'wechat',?,'OPTLOCAL',?,?,'OPTLOCAL',?, ?,1)",id(),tenant,appid,cipher.encryptString("optqa-local-key-0123456789-abcde"),cipher.encryptString(pem),LocalDateTime.now().plusYears(1),"oq"+tenant);
        var cashier=staff(tenant,shop,label+" settle only","table:operate","order:settle");var refund=staff(tenant,shop,label+" refund only","table:operate","order:refund");
        String token=app.getBean(JwtUtil.class).generate(member,TokenType.MEMBER,tenant,false,Set.of());
        event("MINI_BOUNDARY",Map.of("tenant",tenant,"member",member,"identity","locally signed controlled MEMBER JWT; real auth + DB; no WeChat login","opening","explicit synthetic subscription/resource receipt"));
        return new Fixture(cashier,refund,member,table,session,category,a,sa,b,sb,token,sessionNo);
    }
    static String scopedCoupon(Fixture f,long discount,int scope,int exclude,String ids)throws Exception {
        long template=id(),instance=id();String no="OQC"+instance;var j=fresh();
        j.update("INSERT INTO coupon_template(id,merchant_id,name,type,face_value,scope_type,scope_ids_json,exclude_combo,valid_type,valid_days) VALUES(?,?,'OPT coupon',2,?,?,?,?,2,3)",template,f.cashier.tenant,discount,scope,ids,exclude);
        j.update("INSERT INTO coupon_instance(id,merchant_id,template_id,coupon_no,member_id,status,obtained_at,expire_at) VALUES(?,?,?,?,?,0,?,?)",instance,f.cashier.tenant,template,no,f.member,LocalDateTime.now().minusDays(1),LocalDateTime.now().plusDays(2));
        event("COUPON_INTENT",Map.of("template",template,"instance",instance,"couponNo",no,"discount",discount,"scope",scope,"ids",ids,"excludeCombo",exclude));return no;
    }
    static Map<String,Object> line(long dish,long sku,int qty){return Map.of("dishId",Long.toString(dish),"skuId",Long.toString(sku),"qty",qty,"specIds",List.of());}
    static JsonNode mini(Fixture f,String coupon,List<Map<String,Object>> lines)throws Exception {
        var body=new LinkedHashMap<String,Object>();body.put("sessionNo",f.sessionNo);body.put("items",lines);body.put("usePoint",0);body.put("useStored",true);body.put("couponNo",coupon);
        String key="oq-"+UUID.randomUUID();var preview=ok(http("POST","/mini/order/preview",f.memberToken,body,key));body.put("quoteProof",preview.path("quote").path("proof").asText());
        return ok(http("POST","/mini/order/create",f.memberToken,body,key));
    }
    static String staffOrder(Fixture f)throws Exception {
        var result=ok(http("POST","/admin/order/create",f.cashier.token,Map.of("sessionNo",f.sessionNo,"items",List.of(line(f.dishA,f.skuA,1)),"remark","Opt QA staff order"),"oq-create-"+UUID.randomUUID()));return result.path("orderNo").asText();
    }
    static Map<String,Object> plan(Fixture f,String order){return Map.of("tableId",Long.toString(f.table),"orderNos",List.of(order),"assetPayments",List.of());}
    static Map<String,Object> settle(String order,long cash){return Map.of("orderNo",order,"payments",List.of(Map.of("channel",5,"amount",cash)));}
    static void rejected(JsonNode r){assertTrue(r.path("code").asInt()!=0,"Expected refusal: "+r);}
    static long number(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    static Map<String,Object> order(String no){return fresh().queryForMap("SELECT id,merchant_id,status,origin_amount,discount_amount,pay_amount,point_amount,stored_principal_amount,cash_amount FROM `order` WHERE order_no=?",no);}
}
