package com.dining.saas;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class Audit12ProductSupplementCatalogTest extends Audit12ProductSupplementSupport {
 static long category(Actor a,String key)throws Exception{return ok(http("POST","/admin/dish/category/commands",a.token(),Map.of("requestId",key,"shopId",Long.toString(a.shop()),"name","PS12 category","sort",0),key)).path("categoryId").asLong();}
 static Map<String,Object> dish(Actor a,long category,String key){var b=new LinkedHashMap<String,Object>();b.put("requestId",key);b.put("shopId",Long.toString(a.shop()));b.put("categoryId",Long.toString(category));b.put("name","PS12 standard");b.put("description","PS12");b.put("imageUrl",null);b.put("price",1800);b.put("vipPrice",null);b.put("originPrice",2000);b.put("unit","份");b.put("sort",0);b.put("status",1);return b;}
 static Map<String,Object> home(Actor a,long dish,String key){return Map.of("requestId",key,"shopId",Long.toString(a.shop()),"title","PS12 home","sort",0,"status",1,"items",List.of(Map.of("dishId",Long.toString(dish))));}
 static Map<String,Object> snapshot(Actor a){var rows=new LinkedHashMap<String,Object>();for(String t:List.of("dish_category","dish","sku","home_block","home_block_item","catalog_command_receipt","opening_source_revision"))rows.put(t,db().queryForList("SELECT * FROM "+t+" WHERE merchant_id=? ORDER BY "+(t.equals("opening_source_revision")?"scope_type,scope_id,domain":"id"),a.tenant()));return rows;}
 @Test void sameKeyTrackedWriterContention()throws Exception{race(true);}
 @Test void sameKeyLegacyWriterContention()throws Exception{race(false);}
 void race(boolean tracked)throws Exception{
  try(var app=app(tracked,Audit12ProductSupplementProbe.class)){var a=seed();long cat=category(a,"PS12-race-category");var body=dish(a,cat,"PS12-race");long before=db().queryForObject("SELECT COALESCE(SUM(revision),0) FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",Long.class,a.tenant());
   Audit12ProductSupplementProbe.arm(a.tenant(),tracked);var pool=Executors.newFixedThreadPool(2);
   try{
    var first=pool.submit(()->http("POST","/admin/dish/publish",a.token(),body,"PS12-race"));assertTrue(Audit12ProductSupplementProbe.firstAcquired.await(5,TimeUnit.SECONDS));
    var second=pool.submit(()->http("POST","/admin/dish/publish",a.token(),body,"PS12-race"));assertTrue(Audit12ProductSupplementProbe.secondEntered.await(5,TimeUnit.SECONDS));
    List<String> stack=List.of();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);boolean driverWait=false;
    while(System.nanoTime()<deadline){stack=Arrays.stream(Audit12ProductSupplementProbe.waitingThread.getStackTrace()).map(Object::toString).toList();driverWait=stack.stream().anyMatch(v->v.contains("com.mysql.cj")&&(v.contains("readMessage")||v.contains("readHeader")||v.contains("readFully")));if(driverWait)break;Thread.sleep(10);}
    assertTrue(driverWait,"Second SQL must be inside MySQL driver packet read while first transaction holds actual same row lock: "+stack);assertFalse(second.isDone());
    event("TC-AD016-LOCK-WAIT",Map.of("tracked",tracked,"tenant",a.tenant(),"secondThread",Audit12ProductSupplementProbe.waitingThread.getName(),"stack",stack,"firstActualSqlReturned",true,"secondActualSqlNotReturned",true));
    Audit12ProductSupplementProbe.release.countDown();var one=ok(first.get(15,TimeUnit.SECONDS));var two=ok(second.get(15,TimeUnit.SECONDS));assertEquals(one,two);
    long did=one.path("dishId").asLong(),sku=one.path("defaultSkuId").asLong();assertEquals(1,db().queryForObject("SELECT COUNT(*) FROM dish WHERE merchant_id=?",Integer.class,a.tenant()));assertEquals(1,db().queryForObject("SELECT COUNT(*) FROM sku WHERE merchant_id=? AND dish_id=? AND id=?",Integer.class,a.tenant(),did,sku));assertEquals(1,db().queryForObject("SELECT COUNT(*) FROM catalog_command_receipt WHERE merchant_id=? AND request_id='PS12-race' AND resource_id=?",Integer.class,a.tenant(),did));assertEquals(before+(tracked?1:0),db().queryForObject("SELECT COALESCE(SUM(revision),0) FROM opening_source_revision WHERE merchant_id=? AND domain='MENU'",Long.class,a.tenant()));
    event("TC-AD016-FRESH-POST",Map.of("tracked",tracked,"response",one,"beforeTail",before,"after",snapshot(a)));retained(a);
   }finally{Audit12ProductSupplementProbe.release.countDown();Audit12ProductSupplementProbe.race=false;pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
  }finally{event("CLOSED",Map.of("port",port));}
 }
 @Test void type2NoSkuWriterPreservesComposition()throws Exception{
  try(var app=app(true)){var a=seed();long cat=category(a,"PS12-combo-category"),child=ok(http("POST","/admin/dish/publish",a.token(),dish(a,cat,"PS12-child"),"PS12-child")).path("dishId").asLong();var j=db();long combo=id(),item=id(),order=id(),line=id();
   j.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price,unit,status,sold_out,sold_out_at) VALUES(?,?,?,?,'PS12 existing combo',2,3600,'套',1,1,'2026-12-01 00:00:00')",combo,a.tenant(),a.shop(),cat);
   j.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty,replaceable,sort) VALUES(?,?,?,?,2,1,4)",item,a.tenant(),combo,child);
   j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,pay_amount) VALUES(?,?,?,?,?,3,3600,3600)",order,a.tenant(),a.shop(),a.member(),"PS12O"+order);
   j.update("INSERT INTO order_item(id,merchant_id,order_id,dish_id,dish_name_snapshot,unit_price,qty,origin_amount,payable_amount) VALUES(?,?,?,?,'PS12 existing combo',3600,1,3600,3600)",line,a.tenant(),order,combo);
   var components=j.queryForList("SELECT * FROM combo_item WHERE combo_id=?",combo);var historic=j.queryForList("SELECT * FROM order_item WHERE id=?",line);
   var detail=ok(http("GET","/admin/dish/"+combo,a.token(),null,null));var body=dish(a,cat,"PS12-combo-edit");body.put("dishId",Long.toString(combo));body.put("expectedRevision",detail.path("revision").asText());body.put("name","PS12 revised combo");body.put("price",4000);body.put("originPrice",4500);body.put("unit","套");
   var saved=ok(http("POST","/admin/dish/publish",a.token(),body,"PS12-combo-edit"));assertTrue(saved.path("defaultSkuId").isNull());assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM sku WHERE dish_id=?",Integer.class,combo));assertEquals(components,j.queryForList("SELECT * FROM combo_item WHERE combo_id=?",combo));assertEquals(historic,j.queryForList("SELECT * FROM order_item WHERE id=?",line));var after=j.queryForMap("SELECT type,price,sold_out,sold_out_at FROM dish WHERE id=?",combo);assertEquals(2,((Number)after.get("type")).intValue());assertEquals(4000L,((Number)after.get("price")).longValue());assertEquals(1,((Number)after.get("sold_out")).intValue());assertEquals("2026-12-01T00:00",after.get("sold_out_at").toString());
   String token=mini(app,a);var shapes=new LinkedHashMap<String,Object>();
   for(int blockType:List.of(1,2)){long block=id();j.update("INSERT INTO home_block(id,merchant_id,shop_id,type,title,sort,status,config_json) VALUES(?,?,?,?,'PS12 compatibility',0,1,'{}')",block,a.tenant(),a.shop(),blockType);j.update("INSERT INTO home_block_item(id,merchant_id,block_id,ref_type,ref_id,sort,status) VALUES(?,?,?,?,?,0,1)",id(),a.tenant(),block,blockType==1?1:2,blockType==1?child:combo);var rows=ok(http("GET","/mini/home/block/"+block+"/items",token,null,null));assertEquals(1,rows.size());assertEquals(blockType,rows.get(0).path("dish").path("type").asInt());assertEquals(blockType==1?child:combo,rows.get(0).path("refId").asLong());shapes.put(Integer.toString(blockType),rows);}
   event("TC-AD018-COMPATIBILITY",Map.of("combo",combo,"composition",components,"historicalOrder",historic,"after",after,"m08Shapes",shapes,"boundary","Actual API; template/actions remain MINI owner"));retained(a);
  }finally{event("CLOSED",Map.of("port",port));}
 }
 @Test void fixedPermissionsAndSameTenantOutsideSet()throws Exception{
  try(var app=app(true,Audit12ProductSupplementProbe.class)){var a=seed();var j=db();long sibling=id();j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'PS12 outside SET',1)",sibling,a.tenant());
   var set=actor(a.tenant(),a.member(),a.shop(),"SET",FULL);var outside=new Actor(a.tenant(),a.member(),sibling,a.user(),a.role(),a.token());long localCat=category(set,"PS12-set-control"),remoteCat=category(outside,"PS12-all-control");long localDish=ok(http("POST","/admin/dish/publish",set.token(),dish(set,localCat,"PS12-set-dish"),"PS12-set-dish")).path("dishId").asLong();var remote=ok(http("POST","/admin/dish/publish",a.token(),dish(outside,remoteCat,"PS12-all-dish"),"PS12-all-dish"));long remoteDish=remote.path("dishId").asLong();ok(http("POST","/admin/home/block/publish",set.token(),home(set,localDish,"PS12-set-home"),"PS12-set-home"));ok(http("POST","/admin/home/block/publish",a.token(),home(outside,remoteDish,"PS12-all-home"),"PS12-all-home"));
   var noDish=actor(a.tenant(),a.member(),a.shop(),"ALL",Set.of("dish:view","home:config"));var noHome=actor(a.tenant(),a.member(),a.shop(),"ALL",Set.of("dish:view","dish:price:edit"));
   // Receipt fixtures pre-exist under fixed actors so absence cannot mask shop/action guard.
   for(var actor:List.of(set,noDish,noHome))for(String request:List.of("PS12-all-dish","PS12-all-home"))j.update("INSERT INTO catalog_command_receipt(id,merchant_id,actor_id,shop_id,operation,request_id,payload_hash,resource_id,contract_version,result_json,created_at) SELECT ?,merchant_id,?,shop_id,operation,request_id,payload_hash,resource_id,contract_version,result_json,created_at FROM catalog_command_receipt WHERE merchant_id=? AND actor_id=? AND request_id=?",id(),actor.user(),a.tenant(),a.user(),request);
   var before=snapshot(a);
   var asSetOutside=new Actor(a.tenant(),a.member(),sibling,set.user(),set.role(),set.token());
   assertEquals(2003,http("POST","/admin/dish/publish",set.token(),dish(asSetOutside,remoteCat,"PS12-set-denied"),"PS12-set-denied").path("code").asInt());
   assertEquals(2003,http("POST","/admin/home/block/publish",set.token(),home(asSetOutside,remoteDish,"PS12-set-home-denied"),"PS12-set-home-denied").path("code").asInt());
   for(String path:List.of("/admin/dish/requests/DISH_PUBLISH/PS12-all-dish","/admin/home/requests/PS12-all-home"))assertEquals(2003,http("GET",path,set.token(),null,null).path("code").asInt());
   assertEquals(2003,http("POST","/admin/dish/publish",noDish.token(),dish(a,localCat,"PS12-no-dish"),"PS12-no-dish").path("code").asInt());assertEquals(2003,http("GET","/admin/dish/requests/DISH_PUBLISH/PS12-all-dish",noDish.token(),null,null).path("code").asInt());
   assertEquals(2003,http("POST","/admin/home/block/publish",noHome.token(),home(a,localDish,"PS12-no-home"),"PS12-no-home").path("code").asInt());assertEquals(2003,http("GET","/admin/home/requests/PS12-all-home",noHome.token(),null,null).path("code").asInt());
   assertEquals(before,snapshot(a));event("TC-AD019-ZERO-WRITE",Map.of("tenant",a.tenant(),"before",before,"after",snapshot(a),"boundary","All users were created with fixed permissions and scope before login; no in-flight change"));retained(a);
  }finally{event("CLOSED",Map.of("port",port));}
 }
 @Test void nonType3CouponM08Shape()throws Exception{
  try(var app=app(true)){var a=seed();var j=db();long template=id(),block=id(),item=id();j.update("INSERT INTO coupon_template(id,merchant_id,name,type,face_value,threshold_amount,valid_type,valid_days,status) VALUES(?,?,'PS12 coupon',2,500,1000,2,2,1)",template,a.tenant());j.update("INSERT INTO home_block(id,merchant_id,shop_id,type,title,status,config_json) VALUES(?,?,?,4,'PS12 coupons',1,'{}')",block,a.tenant(),a.shop());j.update("INSERT INTO home_block_item(id,merchant_id,block_id,ref_type,ref_id,status) VALUES(?,?,?,3,?,1)",item,a.tenant(),block,template);var response=ok(http("GET","/mini/home/block/"+block+"/items",mini(app,a),null,null));assertEquals(1,response.size());var row=response.get(0);assertEquals(template,row.path("refId").asLong());assertEquals(3,row.path("refType").asInt());assertTrue(row.path("dish").isNull());assertEquals(500,row.path("coupon").path("faceValue").asLong());assertEquals(1000,row.path("coupon").path("thresholdAmount").asLong());event("TC-AD018-COUPON-SHAPE",Map.of("response",response,"block",block,"template",template,"boundary","API shape only; actual template/action with MINI owner. STORED type5 renders config/navigation without items by design."));retained(a);
  }finally{event("CLOSED",Map.of("port",port));}
 }

}
