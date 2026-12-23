package com.dining.saas;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BizQaKitchenHttpTest extends BizQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void bootApp()throws Exception{app=start(Map.of());}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("BIZ_KITCHEN_STOP",Map.of("httpPort",port,"inFlight",false));}
 static long syntheticPaidPush(Fixture f,String no)throws Exception{
  long oid=number(order(no),"id");event("KDS_PAID_FIXTURE_INTENT",Map.of("order",no,"id",oid,"boundary","actual mini HTTP order; synthetic paid status, not payment acceptance; real production KitchenService and transaction"));
  com.dining.saas.tenant.TenantContext.setTenantId(f.cashier().tenant());
  try{return new org.springframework.transaction.support.TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class)).execute(s->{
   app.getBean(org.springframework.jdbc.core.JdbcTemplate.class).update("UPDATE `order` SET status=1,paid_at=NOW(3) WHERE id=? AND merchant_id=? AND status=0",oid,f.cashier().tenant());
   return app.getBean(com.dining.saas.module.kitchen.service.KitchenService.class).push(oid).getId();
  });}finally{com.dining.saas.tenant.TenantContext.clear();}
 }
 static JsonNode snap(Staff k,long ticket)throws Exception{return ok(http("GET","/admin/kitchen/order/"+ticket+"?shopId="+k.shop(),k.token(),null,null));}
 static String spec(String text){return "[{\"id\":\"legacy\",\"group\":\"制作\",\"value\":\""+text+"\"}]";}
 static JsonNode item(JsonNode snap,long id){return java.util.stream.StreamSupport.stream(snap.path("items").spliterator(),false).filter(x->x.path("id").asLong()==id).findFirst().orElseThrow();}
 static void remarkConsumers(Staff k,long ticket,String remark)throws Exception{
  var one=snap(k,ticket);assertEquals(remark,one.path("ticket").path("customerRemark").asText());
  for(String route:List.of("/admin/kitchen/orders?shopId=","/admin/kitchen/compensate?shopId=")){
   var list=ok(http("GET",route+k.shop(),k.token(),null,null));var row=java.util.stream.StreamSupport.stream(list.spliterator(),false).filter(x->x.path("id").asLong()==ticket).findFirst().orElseThrow();assertEquals(remark,row.path("customerRemark").asText());
  }
  for(String banned:List.of("memberId","payAmount","storedPrincipalAmount","wxpayAmount","payments"))assertFalse(one.path("ticket").has(banned));
 }
 @Test void actualMiniOrderOptionsSkuRemarkRemainAfterRenameAndLegacyProjection()throws Exception{
  var f=fixture(app,"BIZ-ORD01-mini");var j=fresh();long large=id(),option=id();var k=staff(f.cashier().tenant(),f.cashier().shop(),"kitchen","kitchen:view");
  j.update("UPDATE sku SET spec_signature='小份' WHERE id=?",f.skuA());j.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'大份',500,1)",large,f.cashier().tenant(),f.dishA());
  j.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,price_delta) VALUES(?,?,?,'加料','加葱',100)",option,f.cashier().tenant(),f.dishA());
  String remark="顾客少盐 <b>保留文本</b>";var smallLine=new LinkedHashMap<String,Object>(line(f.dishA(),f.skuA(),1));smallLine.put("specIds",List.of(option));
  String no=miniUnpaid(f,List.of(smallLine,line(f.dishA(),large,1)),remark).path("orderNo").asText();long oid=number(order(no),"id");
  var source=j.queryForList("SELECT id,sku_id,spec_snapshot_json,dish_name_snapshot FROM order_item WHERE order_id=? ORDER BY sort",oid);assertEquals(2,source.size());
  var small=source.stream().filter(x->number(x,"sku_id")==f.skuA()).findFirst().orElseThrow();var big=source.stream().filter(x->number(x,"sku_id")==large).findFirst().orElseThrow();
  assertTrue(small.get("spec_snapshot_json").toString().contains("小份"));assertTrue(small.get("spec_snapshot_json").toString().contains("加葱"));assertTrue(big.get("spec_snapshot_json").toString().contains("大份"));
  long ticket=syntheticPaidPush(f,no);var before=snap(k,ticket);assertEquals(2,before.path("items").size());remarkConsumers(k,ticket,remark);
  var saved=j.queryForList("SELECT id,order_item_id,spec_snapshot_json,dish_name FROM kitchen_order_item WHERE kitchen_order_id=? ORDER BY sort",ticket);
  for(var row:saved){var origin=source.stream().filter(x->number(x,"id")==number(row,"order_item_id")).findFirst().orElseThrow();assertEquals(JSON.readTree(origin.get("spec_snapshot_json").toString()),JSON.readTree(row.get("spec_snapshot_json").toString()));}
  j.update("UPDATE dish SET name='当前新菜名' WHERE id=?",f.dishA());j.update("UPDATE sku SET spec_signature=CONCAT('当前-',spec_signature) WHERE id IN (?,?)",f.skuA(),large);j.update("UPDATE dish_spec SET spec_value='当前选项' WHERE id=?",option);
  assertEquals(before,snap(k,ticket));remarkConsumers(k,ticket,remark);
  long kitchenItem=number(saved.get(0),"id");j.update("UPDATE kitchen_order_item SET spec_snapshot_json=NULL WHERE id=?",kitchenItem);
  var recovered=item(snap(k,ticket),kitchenItem);assertEquals(JSON.readTree(saved.get(0).get("spec_snapshot_json").toString()),JSON.readTree(recovered.path("specSnapshotJson").asText()));
  assertNull(j.queryForObject("SELECT spec_snapshot_json FROM kitchen_order_item WHERE id=?",String.class,kitchenItem));
  j.update("UPDATE kitchen_order SET cancel_remark='取消原因独立字段' WHERE id=?",ticket);remarkConsumers(k,ticket,remark);
  event("OR_D01_MINI_RENAME_LEGACY_SQL",Map.of("order",no,"ticket",ticket,"source",source,"kitchenPersistedBefore",saved,"afterLegacyRead",j.queryForList("SELECT id,order_item_id,spec_snapshot_json FROM kitchen_order_item WHERE kitchen_order_id=? ORDER BY sort",ticket)));
 }
 @Test void staffUnpaidEditCashPaymentUsesNewSkuAndScopeRefusesForeignObjects()throws Exception{
  var f=fixture(app,"BIZ-ORD01-staff");var j=fresh();long large=id();j.update("UPDATE sku SET spec_signature='旧小份' WHERE id=?",f.skuA());j.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'改后大份',500,1)",large,f.cashier().tenant(),f.dishA());
  String no=staffOrder(f);long oid=number(order(no),"id");ok(http("PUT","/admin/order/"+oid+"/items",f.cashier().token(),Map.of("items",List.of(line(f.dishA(),large,1)),"remark","改后顾客备注"),null));
  var source=j.queryForMap("SELECT id,sku_id,spec_snapshot_json FROM order_item WHERE order_id=?",oid);assertEquals(large,number(source,"sku_id"));assertTrue(source.get("spec_snapshot_json").toString().contains("改后大份"));
  ok(http("POST","/admin/order/settle",f.cashier().token(),settle(no,5500),"biz-cash-"+id()));assertEquals(1,number(order(no),"status"));long ticket=j.queryForObject("SELECT id FROM kitchen_order WHERE order_id=?",Long.class,oid);
  var k=staff(f.cashier().tenant(),f.cashier().shop(),"kitchen","kitchen:view");var snap=snap(k,ticket);assertTrue(snap.path("items").get(0).path("specSnapshotJson").asText().contains("改后大份"));remarkConsumers(k,ticket,"改后顾客备注");
  denied(http("GET","/admin/kitchen/order/"+ticket,f.cashier().token(),null,null));long otherShop=id();j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'BIZ other shop',1)",otherShop,f.cashier().tenant());var other=staff(f.cashier().tenant(),otherShop,"other kitchen","kitchen:view");
  denied(http("GET","/admin/kitchen/order/"+ticket,other.token(),null,null));denied(http("GET","/admin/kitchen/orders?shopId="+f.cashier().shop(),other.token(),null,null));
  var foreign=fixture(app,"BIZ-other-kitchen");var fk=staff(foreign.cashier().tenant(),foreign.cashier().shop(),"foreign kitchen","kitchen:view");assertTrue(ok(http("GET","/admin/kitchen/orders?shopId="+fk.shop(),fk.token(),null,null)).isEmpty());denied(http("GET","/admin/kitchen/order/"+ticket,fk.token(),null,null));
  // Same-tenant wrong-order pointer must not be used by legacy recovery.
  String second=staffOrder(f);long secondItem=j.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,number(order(second),"id"));long ki=snap.path("items").get(0).path("id").asLong();
  j.update("UPDATE kitchen_order_item SET order_item_id=?,spec_snapshot_json=NULL WHERE id=?",secondItem,ki);denied(http("GET","/admin/kitchen/order/"+ticket,k.token(),null,null));
  j.update("UPDATE kitchen_order_item SET order_item_id=?,spec_snapshot_json=? WHERE id=?",number(source,"id"),source.get("spec_snapshot_json"),ki);assertEquals(snap.path("items").get(0).path("specSnapshotJson"),snap(k,ticket).path("items").get(0).path("specSnapshotJson"));
  event("OR_D01_STAFF_CASH_SCOPE_SQL",Map.of("order",order(no),"source",source,"kitchen",j.queryForList("SELECT id,order_item_id,spec_snapshot_json FROM kitchen_order_item WHERE kitchen_order_id=?",ticket),"paymentBoundary","isolated synthetic cash receipt; no real funds"));
 }
 @Test void comboUsesPreparationChildAndLegacyRequiresUniqueMatch()throws Exception{
  var f=fixture(app,"BIZ-ORD01-combo");var j=fresh();j.update("UPDATE dish SET type=2 WHERE id=?",f.dishB());j.update("UPDATE sku SET spec_signature='套餐父规格' WHERE id=?",f.skuB());j.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty) VALUES(?,?,?,?,1)",id(),f.cashier().tenant(),f.dishB(),f.dishA());
  String no=ok(http("POST","/admin/order/create",f.cashier().token(),Map.of("sessionNo",f.sessionNo(),"items",List.of(line(f.dishB(),f.skuB(),1)),"remark","套餐制作"),"combo-"+id())).path("orderNo").asText();long oid=number(order(no),"id");
  var parent=j.queryForMap("SELECT id,spec_snapshot_json FROM order_item WHERE order_id=? AND parent_item_id IS NULL",oid);long child=j.queryForObject("SELECT id FROM order_item WHERE parent_item_id=?",Long.class,number(parent,"id"));
  assertNull(j.queryForObject("SELECT spec_snapshot_json FROM order_item WHERE id=?",String.class,child));
  event("COMBO_MODEL_BOUNDARY",Map.of("order",no,"parent",parent,"child",child,"boundary","fixed-combo actual creation has no child SKU/spec. Synthetic historical child snapshot added solely to distinguish source selection"));
  j.update("UPDATE order_item SET spec_snapshot_json=? WHERE id=?",spec("子菜制作快照"),child);
  ok(http("POST","/admin/order/settle",f.cashier().token(),settle(no,5000),"combo-cash-"+id()));long ticket=j.queryForObject("SELECT id FROM kitchen_order WHERE order_id=?",Long.class,oid);var k=staff(f.cashier().tenant(),f.cashier().shop(),"combo kitchen","kitchen:view");
  var row=snap(k,ticket).path("items").get(0);long ki=row.path("id").asLong();assertEquals(number(parent,"id"),row.path("orderItemId").asLong());assertTrue(row.path("specSnapshotJson").asText().contains("子菜制作快照"));assertFalse(row.path("specSnapshotJson").asText().contains("套餐父规格"));
  j.update("UPDATE kitchen_order_item SET spec_snapshot_json=NULL WHERE id=?",ki);assertTrue(item(snap(k,ticket),ki).path("specSnapshotJson").asText().contains("子菜制作快照"));assertNull(j.queryForObject("SELECT spec_snapshot_json FROM kitchen_order_item WHERE id=?",String.class,ki));
  long duplicate=id();j.update("INSERT INTO order_item(id,merchant_id,order_id,parent_item_id,dish_id,dish_name_snapshot,spec_snapshot_json,qty) VALUES(?,?,?,?,?,'重复子菜',?,1)",duplicate,f.cashier().tenant(),oid,number(parent,"id"),f.dishA(),spec("不能猜测"));
  assertTrue(item(snap(k,ticket),ki).path("specSnapshotJson").isNull());j.update("DELETE FROM order_item WHERE id=? AND merchant_id=?",duplicate,f.cashier().tenant());
  j.update("UPDATE order_item SET spec_snapshot_json=NULL WHERE id=?",child);assertTrue(item(snap(k,ticket),ki).path("specSnapshotJson").isNull());
  event("OR_D01_COMBO_SQL",Map.of("ticket",ticket,"source",j.queryForList("SELECT id,parent_item_id,dish_id,spec_snapshot_json FROM order_item WHERE order_id=? ORDER BY sort",oid),"kitchen",j.queryForList("SELECT id,order_item_id,dish_id,spec_snapshot_json,from_combo FROM kitchen_order_item WHERE kitchen_order_id=?",ticket),"duplicateFixtureCleanup",duplicate));
 }
}
