package com.dining.saas;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import static org.junit.jupiter.api.Assertions.*;
/** Explicit long-lived local UI fixture, no browser or external channel. Stop by private finish file. */
class Cr02QaUiRuntimeTest extends Cr02QaSupport {
 @Test void serveCurrentCandidate()throws Exception {
  Path privateDir=Path.of(System.getenv("CR02_PRIVATE_RUNTIME"));Files.createDirectories(privateDir);Files.setPosixFilePermissions(privateDir,PosixFilePermissions.fromString("rwx------"));
  try(var app=start()){
   var f=fixture(app,"UI-menu");var j=fresh();j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?, ?,1,0)",id(),f.actor().tenant(),f.sku(),LocalDate.now(ZoneId.of("Asia/Shanghai")));
   String adminPassword=UUID.randomUUID()+"Aa!";j.update("UPDATE admin_user SET password_hash=? WHERE id=?",new BCryptPasswordEncoder().encode(adminPassword),f.actor().user());
   long role=j.queryForObject("SELECT role_id FROM admin_user_role WHERE user_id=?",Long.class,f.actor().user());
   for(String perm:List.of("kitchen:view","dish:view")){Long pid=j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,perm);j.update("INSERT IGNORE INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),f.actor().tenant(),role,pid);}
   var admin=ok(http("POST","/admin/login",null,Map.of("merchantNo","Q12"+f.actor().tenant(),"username","audit12","password",adminPassword),null));
   var tickets=new ArrayList<Long>();for(int n=0;n<5;n++){long o=id(),ki=id(),oi=id();tickets.add(ki);j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,session_id,order_no,status,origin_amount,pay_amount,paid_at) VALUES(?,?,?,?,?, ?,1,2500,2500,NOW(3))",o,f.actor().tenant(),f.actor().shop(),f.actor().member(),f.session(),"CR02K"+o);j.update("INSERT INTO order_item(id,merchant_id,order_id,dish_id,sku_id,dish_name_snapshot,unit_price,qty,origin_amount,payable_amount) VALUES(?,?,?,?,?,'CR02饭',2500,1,2500,2500)",oi,f.actor().tenant(),o,f.dish(),f.sku());j.update("INSERT INTO kitchen_order(id,merchant_id,shop_id,order_id,kitchen_no,session_id,table_no_snapshot,status) VALUES(?,?,?,?,?,?,'CR02',0)",ki,f.actor().tenant(),f.actor().shop(),o,"CR02K"+ki,f.session());j.update("INSERT INTO kitchen_order_item(id,merchant_id,kitchen_order_id,order_item_id,dish_id,dish_name,qty,status) VALUES(?,?,?,?,?,'CR02饭',1,0)",id(),f.actor().tenant(),ki,oi,f.dish());}
   long pu=id(),pr=id();String platformName="cr02qa"+pu,platformPassword=UUID.randomUUID()+"Aa!";j.update("INSERT INTO platform_user(id,username,password_hash,real_name,status) VALUES(?,?,?,'CR02 QA',1)",pu,platformName,new BCryptPasswordEncoder().encode(platformPassword));j.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,?,'CR02 QA运营',0)",pr,"CR02"+pr);j.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",id(),pu,pr);
   for(String perm:List.of("onboard:view","onboard:operate","merchant:view")){long pid=j.queryForObject("SELECT id FROM platform_permission WHERE perm_code=?",Long.class,perm);j.update("INSERT INTO platform_role_permission(id,role_id,perm_id) VALUES(?,?,?)",id(),pr,pid);}
   var platform=ok(http("POST","/platform/login",null,Map.of("username",platformName,"password",platformPassword),null));
   var onboarding=fixture(app,"UI-onboarding");j.update("UPDATE merchant SET status=2 WHERE id=?",onboarding.actor().tenant());j.update("UPDATE merchant_miniapp SET deployed_version=NULL WHERE merchant_id=?",onboarding.actor().tenant());j.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold) VALUES(?,?,1,'CR02普卡',0)",id(),onboarding.actor().tenant());
   assertEquals(5,ok(http("GET","/platform/onboarding/"+onboarding.actor().tenant(),platform.path("token").asText(),null,null)).path("currentStep").asInt());
   assertFalse(ok(http("GET","/admin/kitchen/orders?shopId="+f.actor().shop(),admin.path("token").asText(),null,null)).isEmpty());
   var secret=new LinkedHashMap<String,Object>();secret.put("baseUrl","http://127.0.0.1:"+port);secret.put("pid",ProcessHandle.current().pid());secret.put("admin",Map.of("merchantNo","Q12"+f.actor().tenant(),"username","audit12","password",adminPassword,"token",admin.path("token").asText(),"actorId",f.actor().user(),"tenantId",f.actor().tenant(),"shopId",f.actor().shop()));secret.put("platform",Map.of("username",platformName,"password",platformPassword,"token",platform.path("token").asText(),"actorId",pu,"onboardingMerchantId",onboarding.actor().tenant()));secret.put("mini",Map.of("appid",f.appid(),"guestToken",f.guest(),"memberToken",f.member(),"sessionNo",f.sessionNo(),"tableId",f.table(),"shopId",f.actor().shop(),"dishId",f.dish(),"skuId",f.sku(),"customerId",f.customer(),"memberId",f.actor().member()));secret.put("tickets",tickets);
   Path credentials=privateDir.resolve("ui-credentials.json");JSON.writerWithDefaultPrettyPrinter().writeValue(credentials.toFile(),secret);Files.setPosixFilePermissions(credentials,PosixFilePermissions.fromString("rw-------"));
   if ("1".equals(System.getenv("CR02_NATIVE_MULTI_SKU"))) writeNativeFixture(app, privateDir);
   save("ui-ready",Map.of("baseUrl","http://127.0.0.1:"+port,"pid",ProcessHandle.current().pid(),"privateCredentials",credentials.toString(),"onboardingMerchant",onboarding.actor().tenant(),"kitchenTickets",tickets,"miniShop",f.actor().shop(),"stopFile",privateDir.resolve("finish").toString(),"boundary","Real local HTTP/SQL, controlled local identities and explicit synthetic business fixtures; no real WeChat/login/payment"));
   Instant deadline=Instant.now().plusSeconds(5400);while(!Files.exists(privateDir.resolve("finish"))&&Instant.now().isBefore(deadline))Thread.sleep(500);
   assertTrue(Files.exists(privateDir.resolve("finish")),"UI lease expired before the owner acknowledged completion");
  }
 }

 private void writeNativeFixture(org.springframework.context.ConfigurableApplicationContext app, Path privateDir) throws Exception {
   var f=fixture(app,"native-multi-sku");
   var j=fresh();
   long tenant=f.actor().tenant(), shop=f.actor().shop();
   long dish=id(), skuFirst=id(), skuTarget=id(), block=id(), secondCustomer=id();
   var day=LocalDate.now(ZoneId.of("Asia/Shanghai"));
   j.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price,status) SELECT ?,merchant_id,shop_id,category_id,'CR02 双规格套餐',2,3200,1 FROM dish WHERE id=? AND merchant_id=?",dish,f.dish(),tenant);
   j.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty) VALUES(?,?,?,?,1)",id(),tenant,dish,f.dish());
   j.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'标准份',0,1),(?,?,?,'加量份',500,1)",skuFirst,tenant,dish,skuTarget,tenant,dish);
   j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?,?,3,0),(?,?,?,?,1,0)",id(),tenant,skuFirst,day,id(),tenant,skuTarget,day);
   j.update("INSERT INTO home_block(id,merchant_id,shop_id,type,title,sort,status) VALUES(?,?,?,2,'CR02 套餐推荐',0,1)",block,tenant,shop);
   j.update("INSERT INTO home_block_item(id,merchant_id,block_id,ref_type,ref_id,sort,status) VALUES(?,?,?,2,?,0,1)",id(),tenant,block,dish);
   j.update("INSERT INTO customer_identity(id,merchant_id,appid,openid,status) VALUES(?,?,?,?,1)",secondCustomer,tenant,f.appid(),"guest"+secondCustomer);
   j.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'CUSTOMER',?)",id(),tenant,f.session(),secondCustomer);
   // Just removing this fixture's payment config would also disable checkout; keep configuration
   // valid and use the backend's loopback-only payment host plus the simulator's prepay fence.
   String secondToken=app.getBean(com.dining.saas.security.JwtUtil.class).generate(secondCustomer,
       com.dining.saas.security.TokenType.CUSTOMER,tenant,false,Set.of(),false,120,0,
       com.dining.saas.security.JwtUtil.Purpose.ACCESS,f.appid());
   var publicFacts=new LinkedHashMap<String,Object>();
   publicFacts.put("baseUrl","http://127.0.0.1:"+port); publicFacts.put("apiAppId",f.appid());
   publicFacts.put("tenantId",tenant); publicFacts.put("customerId",f.customer()); publicFacts.put("secondCustomerId",secondCustomer);
   publicFacts.put("shopId",shop); publicFacts.put("sessionId",f.session()); publicFacts.put("sessionNo",f.sessionNo());
   publicFacts.put("tableId",f.table()); publicFacts.put("tableNo","CR02"); publicFacts.put("peopleCount",2); publicFacts.put("peopleVersion",1);
   publicFacts.put("skuFirstId",skuFirst); publicFacts.put("skuTargetId",skuTarget); publicFacts.put("dishId",dish); publicFacts.put("skuTargetLabel","加量份");
   publicFacts.put("blockId",block); publicFacts.put("stockDate",day.toString());
   assertTrue(ok(http("GET","/mini/home/block/"+block+"/items",f.guest(),null,null)).toString().contains(Long.toString(dish)));
   assertTrue(ok(http("GET","/mini/shop/"+shop+"/menu",f.guest(),null,null)).toString().contains(Long.toString(skuTarget)));
   var privateFacts=new LinkedHashMap<>(publicFacts); privateFacts.put("token",f.guest()); privateFacts.put("secondToken",secondToken);
   Path path=privateDir.resolve("native-credentials.json");
   Files.createFile(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
   JSON.writerWithDefaultPrettyPrinter().writeValue(path.toFile(),privateFacts);
   save("native-ready",publicFacts);
 }
}
