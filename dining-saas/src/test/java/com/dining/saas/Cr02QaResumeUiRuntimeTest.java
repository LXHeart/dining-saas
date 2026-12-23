package com.dining.saas;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import static org.junit.jupiter.api.Assertions.*;
/** Explicit long-lived local UI fixture, no browser or external channel. Stop by private finish file. */
class Cr02QaResumeUiRuntimeTest extends Cr02QaSupport {
 @Test void serveCurrentCandidate()throws Exception {
  Path privateDir=Path.of(System.getenv("CR02_PRIVATE_RUNTIME"));Files.createDirectories(privateDir);Files.setPosixFilePermissions(privateDir,PosixFilePermissions.fromString("rwx------"));
  try(var app=start()){
   var f=fixture(app,"resume-UI-kitchen");var j=fresh();j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?, ?,1,0)",id(),f.actor().tenant(),f.sku(),LocalDate.now(ZoneId.of("Asia/Shanghai")));
   String adminPassword=UUID.randomUUID()+"Aa!";j.update("UPDATE admin_user SET password_hash=? WHERE id=?",new BCryptPasswordEncoder().encode(adminPassword),f.actor().user());
   long role=j.queryForObject("SELECT role_id FROM admin_user_role WHERE user_id=?",Long.class,f.actor().user());
   for(String perm:List.of("kitchen:view","dish:view")){Long pid=j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,perm);j.update("INSERT IGNORE INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),f.actor().tenant(),role,pid);}
   var admin=ok(http("POST","/admin/login",null,Map.of("merchantNo","Q12"+f.actor().tenant(),"username","audit12","password",adminPassword),null));
   var tickets=new ArrayList<Long>();for(int n=0;n<4;n++){long o=id(),ki=id(),oi=id();tickets.add(ki);j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,session_id,order_no,status,origin_amount,pay_amount,paid_at) VALUES(?,?,?,?,?, ?,1,2500,2500,NOW(3))",o,f.actor().tenant(),f.actor().shop(),f.actor().member(),f.session(),"CR02K"+o);j.update("INSERT INTO order_item(id,merchant_id,order_id,dish_id,sku_id,dish_name_snapshot,unit_price,qty,origin_amount,payable_amount) VALUES(?,?,?,?,?,'CR02饭',2500,1,2500,2500)",oi,f.actor().tenant(),o,f.dish(),f.sku());j.update("INSERT INTO kitchen_order(id,merchant_id,shop_id,order_id,kitchen_no,session_id,table_no_snapshot,status) VALUES(?,?,?,?,?,?,'CR02',0)",ki,f.actor().tenant(),f.actor().shop(),o,"CR02K"+ki,f.session());j.update("INSERT INTO kitchen_order_item(id,merchant_id,kitchen_order_id,order_item_id,dish_id,dish_name,qty,status) VALUES(?,?,?,?,?,'CR02饭',1,0)",id(),f.actor().tenant(),ki,oi,f.dish());}
   long pu=id(),pr=id();String platformName="cr02qa"+pu,platformPassword=UUID.randomUUID()+"Aa!";j.update("INSERT INTO platform_user(id,username,password_hash,real_name,status) VALUES(?,?,?,'CR02 QA',1)",pu,platformName,new BCryptPasswordEncoder().encode(platformPassword));j.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,?,'CR02 QA运营',0)",pr,"CR02"+pr);j.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",id(),pu,pr);
   for(String perm:List.of("onboard:view","onboard:operate","merchant:view")){long pid=j.queryForObject("SELECT id FROM platform_permission WHERE perm_code=?",Long.class,perm);j.update("INSERT INTO platform_role_permission(id,role_id,perm_id) VALUES(?,?,?)",id(),pr,pid);}
   var platform=ok(http("POST","/platform/login",null,Map.of("username",platformName,"password",platformPassword),null));
   var onboarding=fixture(app,"resume-UI-initialize");j.update("UPDATE merchant SET status=2 WHERE id=?",onboarding.actor().tenant());j.update("UPDATE merchant_miniapp SET deployed_version=NULL WHERE merchant_id=?",onboarding.actor().tenant());
   assertEquals(4,ok(http("GET","/platform/onboarding/"+onboarding.actor().tenant(),platform.path("token").asText(),null,null)).path("currentStep").asInt());
   assertFalse(ok(http("GET","/admin/kitchen/orders?shopId="+f.actor().shop(),admin.path("token").asText(),null,null)).isEmpty());
   var open=fixture(app,"resume-UI-open");j.update("UPDATE merchant SET status=2 WHERE id=?",open.actor().tenant());j.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold) VALUES(?,?,1,'CR02普卡',0)",id(),open.actor().tenant());
   assertEquals(6,ok(http("GET","/platform/onboarding/"+open.actor().tenant(),platform.path("token").asText(),null,null)).path("currentStep").asInt());
   long shop2=id(),session2=id(),table2=id();j.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'CR02 second shop',1,1)",shop2,f.actor().tenant());
   FixtureShopOpening.created(j,f.actor().tenant(),shop2,id());FixtureShopCalendar.set(j,app.getBean(org.springframework.transaction.PlatformTransactionManager.class),f.actor().tenant(),shop2,FixtureShopCalendar.allDay());
   j.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?,'CR02-SECOND',?,1,?)",table2,f.actor().tenant(),shop2,"CR02QR"+table2,session2);
   j.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,people_count,people_version) VALUES(?,?,?,?,?,1,2,1)",session2,f.actor().tenant(),shop2,table2,"CR02S"+session2);
   long order2=id(),ticket2=id(),item2=id();j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,session_id,order_no,status,origin_amount,pay_amount,paid_at) VALUES(?,?,?,?,?,?,1,2500,2500,NOW(3))",order2,f.actor().tenant(),shop2,f.actor().member(),session2,"CR02K"+order2);
   j.update("INSERT INTO order_item(id,merchant_id,order_id,dish_id,sku_id,dish_name_snapshot,unit_price,qty,origin_amount,payable_amount) VALUES(?,?,?,?,?,'CR02饭',2500,1,2500,2500)",item2,f.actor().tenant(),order2,f.dish(),f.sku());
   j.update("INSERT INTO kitchen_order(id,merchant_id,shop_id,order_id,kitchen_no,session_id,table_no_snapshot,status) VALUES(?,?,?,?,?,?,'CR02-SECOND',0)",ticket2,f.actor().tenant(),shop2,order2,"CR02K"+ticket2,session2);
   j.update("INSERT INTO kitchen_order_item(id,merchant_id,kitchen_order_id,order_item_id,dish_id,dish_name,qty,status) VALUES(?,?,?,?,?,'CR02饭',1,0)",id(),f.actor().tenant(),ticket2,item2,f.dish());
   long staff2=id();String secondPassword=UUID.randomUUID()+"Aa!";j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode) VALUES(?,?,'cr02second',?,'CR02 second staff',0,1,'ALL')",staff2,f.actor().tenant(),new BCryptPasswordEncoder().encode(secondPassword));
   j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),f.actor().tenant(),staff2,role);
   var secondAdmin=ok(http("POST","/admin/login",null,Map.of("merchantNo","Q12"+f.actor().tenant(),"username","cr02second","password",secondPassword),null));
   assertFalse(ok(http("GET","/admin/kitchen/orders?shopId="+f.actor().shop(),secondAdmin.path("token").asText(),null,null)).isEmpty());
   assertFalse(ok(http("GET","/admin/kitchen/orders?shopId="+shop2,admin.path("token").asText(),null,null)).isEmpty());
   var ticketRows=j.queryForList("SELECT id ticketId,order_id orderId,shop_id shopId,status FROM kitchen_order WHERE merchant_id=? ORDER BY id",f.actor().tenant());
   event("CR02_RESUME_UI_FIXTURES",Map.of("tenant",f.actor().tenant(),"mainShop",f.actor().shop(),"secondShop",shop2,"firstActor",f.actor().user(),"secondActor",staff2,"initializeMerchant",onboarding.actor().tenant(),"openMerchant",open.actor().tenant(),"tickets",ticketRows,"scope","ALL; kitchen:view and existing order/refund/table permissions; locally controlled identities"));
   var secret=new LinkedHashMap<String,Object>();secret.put("baseUrl","http://127.0.0.1:"+port);secret.put("pid",ProcessHandle.current().pid());secret.put("admin",Map.of("merchantNo","Q12"+f.actor().tenant(),"username","audit12","password",adminPassword,"token",admin.path("token").asText(),"actorId",f.actor().user(),"tenantId",f.actor().tenant(),"shopId",f.actor().shop()));secret.put("platform",Map.of("username",platformName,"password",platformPassword,"token",platform.path("token").asText(),"actorId",pu,"onboardingMerchantId",onboarding.actor().tenant()));secret.put("mini",Map.of("appid",f.appid(),"guestToken",f.guest(),"memberToken",f.member(),"sessionNo",f.sessionNo(),"tableId",f.table(),"shopId",f.actor().shop(),"dishId",f.dish(),"skuId",f.sku(),"customerId",f.customer(),"memberId",f.actor().member()));secret.put("tickets",tickets);secret.put("ticketRows",ticketRows);secret.put("secondShopId",shop2);secret.put("secondShopTicketId",ticket2);secret.put("initializeMerchantId",onboarding.actor().tenant());secret.put("openMerchantId",open.actor().tenant());secret.put("secondAdmin",Map.of("merchantNo","Q12"+f.actor().tenant(),"username","cr02second","password",secondPassword,"token",secondAdmin.path("token").asText(),"actorId",staff2,"tenantId",f.actor().tenant(),"shopId",f.actor().shop()));
   Path credentials=privateDir.resolve("ui-credentials.json");JSON.writerWithDefaultPrettyPrinter().writeValue(credentials.toFile(),secret);Files.setPosixFilePermissions(credentials,PosixFilePermissions.fromString("rw-------"));
   save("ui-ready",Map.of("baseUrl","http://127.0.0.1:"+port,"pid",ProcessHandle.current().pid(),"privateCredentials",credentials.toString(),"onboardingMerchant",onboarding.actor().tenant(),"kitchenTickets",tickets,"miniShop",f.actor().shop(),"stopFile",privateDir.resolve("finish").toString(),"boundary","Real local HTTP/SQL, controlled local identities and explicit synthetic business fixtures; no real WeChat/login/payment"));
   save("resume-ui-objects",Map.of("tenant",f.actor().tenant(),"mainShop",f.actor().shop(),"secondShop",shop2,"firstActor",f.actor().user(),"secondActor",staff2,"initializeMerchant",onboarding.actor().tenant(),"openMerchant",open.actor().tenant(),"tickets",ticketRows));
   Instant deadline=Instant.now().plusSeconds(5400);while(!Files.exists(privateDir.resolve("finish"))&&Instant.now().isBefore(deadline))Thread.sleep(500);
   assertTrue(Files.exists(privateDir.resolve("finish")),"UI lease expired before the owner acknowledged completion");
  }
 }

}
