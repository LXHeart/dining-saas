package com.dining.saas;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite QA-owned actual Java/MySQL service for independent native browser interaction. */
class BizQaUiRuntimeTest extends BizQaSupport {
 static Map<String,Object> browserLogin(Staff s){String pw=UUID.randomUUID()+"Aa!";fresh().update("UPDATE admin_user SET password_hash=? WHERE id=? AND merchant_id=?",new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(pw),s.user(),s.tenant());return Map.of("merchantNo","OQ"+s.tenant(),"username","oq"+s.user(),"password",pw);}
 @Test void serveActualOwnedBusinessForBrowser()throws Exception{
  Path privateDir=Path.of(Objects.requireNonNull(System.getenv("BIZ_UI_PRIVATE_RUNTIME")));Files.createDirectories(privateDir);Files.setPosixFilePermissions(privateDir,PosixFilePermissions.fromString("rwx------"));assertFalse(Files.exists(privateDir.resolve("finish")));
  try(var app=start(Map.of())){
   var f=fixture(app,"BIZ UI A1");long tenant=f.cashier().tenant();fresh().update("UPDATE shop SET name='QA 一店' WHERE id=?",f.cashier().shop());
   long shop2=id(),cat2=id(),dish2=id(),sku2=id();fresh().update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'QA 二店',1,1)",shop2,tenant);FixtureShopOpening.created(fresh(),tenant,shop2,id());
   fresh().update("INSERT INTO dish_category(id,merchant_id,shop_id,name,status) VALUES(?,?,?,'QA 分类',1)",cat2,tenant,shop2);fresh().update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price,status,sold_out) VALUES(?,?,?,?,'二店独立菜品',1,3500,1,0)",dish2,tenant,shop2,cat2);fresh().update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'二店标准份',0,1)",sku2,tenant,dish2);
   var config=staff(tenant,f.cashier().shop(),"配置账号","account:manage");var writer=staff(tenant,f.cashier().shop(),"库存写账号","dish:view","dish:price:edit");var reader=staff(tenant,f.cashier().shop(),"库存读账号","dish:view");var kitchen=staff(tenant,f.cashier().shop(),"厨房账号","kitchen:view");
   for(var s:List.of(config,writer,reader))fresh().update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id(),tenant,s.user(),shop2);
   fresh().update("UPDATE dish SET name='青椒牛肉' WHERE id=?",f.dishA());fresh().update("UPDATE sku SET spec_signature='小份' WHERE id=?",f.skuA());long large=id(),option=id();fresh().update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'大份',500,1)",large,tenant,f.dishA());fresh().update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,price_delta) VALUES(?,?,?,'加料','加葱与少辣',100)",option,tenant,f.dishA());
   var small=new LinkedHashMap<String,Object>(line(f.dishA(),f.skuA(),1));small.put("specIds",List.of(option));String orderNo=miniUnpaid(f,List.of(small,line(f.dishA(),large,1)),"顾客少盐 <b>普通文本</b>").path("orderNo").asText();long oid=number(order(orderNo),"id");
   com.dining.saas.tenant.TenantContext.setTenantId(tenant);long ticket;
   try{ticket=new org.springframework.transaction.support.TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class)).execute(tx->{app.getBean(org.springframework.jdbc.core.JdbcTemplate.class).update("UPDATE `order` SET status=1,paid_at=NOW(3) WHERE id=?",oid);return app.getBean(com.dining.saas.module.kitchen.service.KitchenService.class).push(oid).getId();});}finally{com.dining.saas.tenant.TenantContext.clear();}
   var credentials=new LinkedHashMap<String,Object>();credentials.put("config",browserLogin(config));credentials.put("writer",browserLogin(writer));credentials.put("reader",browserLogin(reader));credentials.put("kitchen",browserLogin(kitchen));Path cred=privateDir.resolve("credentials.json");Files.createFile(cred,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));JSON.writerWithDefaultPrettyPrinter().writeValue(cred.toFile(),credentials);
   var ready=new LinkedHashMap<String,Object>();ready.put("baseUrl","http://127.0.0.1:"+port);ready.put("pid",ProcessHandle.current().pid());ready.put("tenant",tenant);ready.put("shop",f.cashier().shop());ready.put("shop2",shop2);ready.put("dish",f.dishA());ready.put("sku",f.skuA());ready.put("skuLarge",large);ready.put("dish2",dish2);ready.put("sku2",sku2);ready.put("ticket",ticket);ready.put("orderNo",orderNo);ready.put("privateCredentials",cred.toString());ready.put("expiresAt",Instant.now().plusSeconds(1800));ready.put("boundary","actual prod Java/TLS/HTTP/MySQL; synthetic fixture identity and paid mini order, not real WeChat/payment");save("ui-ready",ready);event("UI_READY",ready);
   Instant deadline=Instant.now().plusSeconds(1800);int snap=0;
   while(!Files.exists(privateDir.resolve("finish"))&&Instant.now().isBefore(deadline)){
    if(Files.exists(privateDir.resolve("snapshot"))){snapshot(tenant,"ui-sql-"+(++snap));Files.delete(privateDir.resolve("snapshot"));}
    Thread.sleep(200);
   }
   snapshot(tenant,"ui-sql-end");assertTrue(Files.exists(privateDir.resolve("finish")),"UI lease expired");
  }finally{Files.deleteIfExists(privateDir.resolve("credentials.json"));event("BIZ_UI_STOP",Map.of("httpPort",port,"privateCredentialsDeleted",true,"databaseRetained",true));}
 }
 static void snapshot(long tenant,String name)throws Exception{save(name,Map.of("tables",fresh().queryForList("SELECT id,merchant_id,shop_id,area_id,table_no,seats,status FROM dining_table WHERE merchant_id=? ORDER BY id",tenant),"areas",fresh().queryForList("SELECT id,merchant_id,shop_id,name FROM table_area WHERE merchant_id=? ORDER BY id",tenant),"stock",fresh().queryForList("SELECT sku_id,stock_date,total_qty,sold_qty,version FROM sku_stock WHERE merchant_id=? ORDER BY sku_id,stock_date",tenant),"kitchen",fresh().queryForList("SELECT id,order_id,status FROM kitchen_order WHERE merchant_id=?",tenant)));}
}
