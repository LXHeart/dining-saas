package com.dining.saas;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OptQaCoreHttpIntegrationTest extends OptQaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void startApp()throws Exception{app=start(Map.of());}
 @AfterAll static void stop()throws Exception{if(app!=null)app.close();event("OPT_STOP",Map.of("httpPort",port,"retainedDatabase",true));}
 @Test @Order(1) void scopedCouponCreatesCorrectRowsAndOrdinaryRefundUsesSnapshot()throws Exception {
  var f=fixture(app,"coupon first chain");String coupon=scopedCoupon(f,1000,2,1,"["+f.dishA()+"]");
  var created=mini(f,coupon,List.of(line(f.dishA(),f.skuA(),1),line(f.dishB(),f.skuB(),1)));String no=created.path("orderNo").asText();assertFalse(no.isBlank());
  var items=fresh().queryForList("SELECT id,dish_id,origin_amount,discount_amount,payable_amount,refunded_amount FROM order_item WHERE order_id=? ORDER BY sort",number(order(no),"id"));
  assertEquals(2,items.size());var a=items.stream().filter(x->number(x,"dish_id")==f.dishA()).findFirst().orElseThrow();var b=items.stream().filter(x->number(x,"dish_id")==f.dishB()).findFirst().orElseThrow();
  assertEquals(1000,number(a,"discount_amount"));assertEquals(0,number(b,"discount_amount"));assertEquals(4000,number(a,"payable_amount"));assertEquals(5000,number(b,"payable_amount"));assertEquals(9000,number(order(no),"pay_amount"));
  event("COUPON_ROWS_COMMITTED",Map.of("order",order(no),"items",items));
  // Later current configuration changes must not rewrite an already purchased trade.
  fresh().update("UPDATE coupon_template SET scope_type=1,face_value=9000,exclude_combo=0 WHERE id=(SELECT template_id FROM coupon_instance WHERE coupon_no=?)",coupon);
  fresh().update("UPDATE dish SET price=7,vip_price=1 WHERE id IN (?,?)",f.dishA(),f.dishB());
  var detail=ok(http("GET","/mini/order/"+no,f.memberToken(),null,null));assertEquals(9000,detail.path("payAmount").asLong());
  var refunded=ok(http("POST","/admin/refund/apply",f.refund().token(),Map.of("orderNo",no,"items",List.of(Map.of("orderItemId",Long.toString(number(b,"id")),"qty",1)),"reason","OPT QA B original trade snapshot"),"oq-refund-"+UUID.randomUUID()));
  assertEquals(5000,refunded.path("refundAmount").asLong());assertEquals(5000,refunded.path("storedPrincipalAmount").asLong());
  var ledger=fresh().queryForMap("SELECT refund_no,refund_amount,stored_principal_amount,status,execution_phase,actor_type,actor_id FROM refund_order WHERE refund_no=?",refunded.path("refundNo").asText());assertEquals(5000,number(ledger,"refund_amount"));assertEquals(1,number(ledger,"status"));
  assertEquals(5000,fresh().queryForObject("SELECT refunded_amount FROM order_item WHERE id=?",Long.class,number(b,"id")));assertEquals(96000,fresh().queryForObject("SELECT balance FROM stored_account WHERE merchant_id=? AND member_id=?",Long.class,f.cashier().tenant(),f.member()));
  event("ORDINARY_REFUND_COMMITTED",Map.of("refund",ledger,"account",fresh().queryForList("SELECT balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE merchant_id=? AND member_id=?",f.cashier().tenant(),f.member()),"flows",fresh().queryForList("SELECT biz_no,biz_type,amount FROM stored_flow WHERE merchant_id=? AND member_id=? ORDER BY id",f.cashier().tenant(),f.member())));
 }
 @Test @Order(2) void restrictedCashierNormalSettleAndIndependentDenials()throws Exception {
  var f=fixture(app,"settle first chain");var other=fixture(app,"valid foreign tenant");String no=staffOrder(f),foreign=staffOrder(other);
  var waiter=staff(f.cashier().tenant(),f.cashier().shop(),"waiter","table:operate");
  ok(http("POST","/admin/order/settle-plan",f.cashier().token(),plan(f,no),null));ok(http("POST","/admin/order/settle-plan",other.cashier().token(),plan(other,foreign),null));
  for(var s:List.of(f.refund(),waiter)){
   assertEquals(2003,http("POST","/admin/order/settle-plan",s.token(),plan(f,no),null).path("code").asInt());
   assertEquals(2003,http("POST","/admin/order/settle",s.token(),settle(no,5000),"deny-"+id()).path("code").asInt());
  }
  for(var s:List.of(f.cashier(),waiter))assertEquals(2003,http("POST","/admin/refund/prepare",s.token(),Map.of("orderNo",no,"reason","denied"),"deny-refund-"+id()).path("code").asInt());
  rejected(http("POST","/admin/order/settle-plan",other.cashier().token(),plan(f,no),null));rejected(http("POST","/admin/order/settle",other.cashier().token(),settle(no,5000),"cross-"+id()));
  rejected(http("POST","/admin/order/settle-plan",f.cashier().token(),plan(other,foreign),null));rejected(http("POST","/admin/refund/prepare",other.refund().token(),Map.of("orderNo",no,"reason","cross tenant"),"cross-r-"+id()));
  long separateShop=id();fresh().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'Other assigned shop',1)",separateShop,f.cashier().tenant());var shopOther=staff(f.cashier().tenant(),separateShop,"other shop","table:operate","order:settle","order:refund");
  rejected(http("POST","/admin/order/settle-plan",shopOther.token(),plan(f,no),null));rejected(http("POST","/admin/order/settle",shopOther.token(),settle(no,5000),"shop-deny-"+id()));
  var paid=ok(http("POST","/admin/order/settle",f.cashier().token(),settle(no,5000),"oq-settle-"+UUID.randomUUID()));assertEquals(5000,paid.path("payAmount").asLong());assertEquals(1,number(order(no),"status"));
  assertEquals(5000,fresh().queryForObject("SELECT SUM(amount) FROM order_payment WHERE order_id=? AND pay_channel=5",Long.class,number(order(no),"id")));
  // Same valid token becomes ineffective immediately after its grant/version changes.
  fresh().update("DELETE FROM admin_role_permission WHERE role_id=? AND perm_id=23",f.cashier().role());assertEquals(2003,http("POST","/admin/order/settle-plan",f.cashier().token(),plan(f,no),null).path("code").asInt());
  fresh().update("UPDATE admin_user SET token_version=token_version+1 WHERE id=?",other.cashier().user());assertEquals(2001,http("POST","/admin/order/settle-plan",other.cashier().token(),plan(other,foreign),null).path("code").asInt());
  assertEquals(0,number(order(foreign),"status"));event("SETTLEMENT_AND_DENIALS_SQL",Map.of("settled",order(no),"foreignUntouched",order(foreign)));
 }
 @Test @Order(3) void staffTwentyPercentHardCapAndLegalZero()throws Exception {
  var f=fixture(app,"point cap");var j=fresh();long rule=id();j.update("INSERT INTO point_rule_config(id,merchant_id,max_deduct_percent,point_value) VALUES(?,?,90,1)",rule,f.cashier().tenant());
  j.update("INSERT INTO point_account(id,merchant_id,member_id,balance,total_earn) VALUES(?,?,?,10000,10000)",id(),f.cashier().tenant(),f.member());
  String no=staffOrder(f);var request=new LinkedHashMap<String,Object>(plan(f,no));request.put("memberId",Long.toString(f.member()));request.put("assetPayments",List.of(Map.of("channel",4,"amount",1001)));
  rejected(http("POST","/admin/order/settle-plan",f.cashier().token(),request,null));
  rejected(http("POST","/admin/order/settle",f.cashier().token(),Map.of("orderNo",no,"memberId",Long.toString(f.member()),"payments",List.of(Map.of("channel",4,"amount",1001),Map.of("channel",5,"amount",3999))),"cap-deny-"+id()));
  assertEquals(0,number(order(no),"status"));assertEquals(10000,j.queryForObject("SELECT balance FROM point_account WHERE member_id=?",Long.class,f.member()));
  request.put("assetPayments",List.of(Map.of("channel",4,"amount",1000)));var preview=ok(http("POST","/admin/order/settle-plan",f.cashier().token(),request,null));assertEquals(20,preview.path("maxDeductPercent").asInt());assertEquals(1000,preview.path("orders").get(0).path("pointCapAmount").asLong());
  ok(http("POST","/admin/order/settle",f.cashier().token(),Map.of("orderNo",no,"memberId",Long.toString(f.member()),"payments",List.of(Map.of("channel",4,"amount",1000),Map.of("channel",5,"amount",4000))),"cap-ok-"+id()));assertEquals(1000,number(order(no),"point_amount"));
  j.update("UPDATE point_rule_config SET max_deduct_percent=0 WHERE id=?",rule);String zero=staffOrder(f);var zeroReq=new LinkedHashMap<String,Object>(plan(f,zero));zeroReq.put("memberId",Long.toString(f.member()));
  var zp=ok(http("POST","/admin/order/settle-plan",f.cashier().token(),zeroReq,null));assertEquals(0,zp.path("maxDeductPercent").asInt());assertEquals(0,zp.path("orders").get(0).path("pointCapAmount").asLong());
  zeroReq.put("assetPayments",List.of(Map.of("channel",4,"amount",1)));rejected(http("POST","/admin/order/settle-plan",f.cashier().token(),zeroReq,null));
  rejected(http("POST","/admin/order/settle",f.cashier().token(),Map.of("orderNo",zero,"memberId",Long.toString(f.member()),"payments",List.of(Map.of("channel",4,"amount",1),Map.of("channel",5,"amount",4999))),"zero-deny-"+id()));
  ok(http("POST","/admin/order/settle",f.cashier().token(),settle(zero,5000),"zero-ok-"+id()));assertEquals(0,number(order(zero),"point_amount"));event("POINT_CAP_SQL",Map.of("twenty",order(no),"zero",order(zero),"pointFlows",j.queryForList("SELECT biz_no,biz_type,amount FROM point_flow WHERE member_id=?",f.member())));
 }
 @Test @Order(4) void memberPriceComboExclusionAndOddFenConservation()throws Exception {
  for(int exclude:List.of(0,1)){
   var f=fixture(app,"combo exclude "+exclude);var j=fresh();
   j.update("UPDATE dish SET vip_price=4001 WHERE id=?",f.dishA());
   j.update("UPDATE dish SET type=2,vip_price=1 WHERE id=?",f.dishB());
   j.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty) VALUES(?,?,?,?,1)",id(),f.cashier().tenant(),f.dishB(),f.dishA());
   String coupon=scopedCoupon(f,1001,1,exclude,"[]");
   String no=mini(f,coupon,List.of(line(f.dishA(),f.skuA(),1),line(f.dishB(),f.skuB(),1))).path("orderNo").asText();
   var rows=j.queryForList("SELECT id,dish_id,is_combo,parent_item_id,origin_amount,discount_amount,payable_amount FROM order_item WHERE order_id=? ORDER BY sort",number(order(no),"id"));
   var parents=rows.stream().filter(x->x.get("parent_item_id")==null).toList();assertEquals(2,parents.size());
   assertEquals(2000,parents.stream().mapToLong(x->number(x,"discount_amount")).sum());assertEquals(8000,parents.stream().mapToLong(x->number(x,"payable_amount")).sum());
   assertEquals(10000,number(order(no),"origin_amount"));assertEquals(2000,number(order(no),"discount_amount"));assertEquals(8000,number(order(no),"pay_amount"));
   var a=parents.stream().filter(x->number(x,"dish_id")==f.dishA()).findFirst().orElseThrow();var b=parents.stream().filter(x->number(x,"dish_id")==f.dishB()).findFirst().orElseThrow();
   assertTrue(number(a,"discount_amount")>=999);assertTrue(parents.stream().allMatch(x->number(x,"payable_amount")>=0));
   if(exclude==1){assertEquals(2000,number(a,"discount_amount"));assertEquals(0,number(b,"discount_amount"));}
   else{assertTrue(Math.abs((number(a,"discount_amount")-999)*9001-1001L*4001)<9001);assertTrue(number(b,"discount_amount")>0);}
   for(var child:rows.stream().filter(x->x.get("parent_item_id")!=null).toList()){assertEquals(0,number(child,"discount_amount"));assertEquals(0,number(child,"payable_amount"));}
   event("COMBO_MEMBER_FEN_SQL",Map.of("excludeCombo",exclude,"order",order(no),"rows",rows));
  }
 }

}
