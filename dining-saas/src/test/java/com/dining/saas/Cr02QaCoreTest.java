package com.dining.saas;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class Cr02QaCoreTest extends Cr02QaSupport {
 static ConfigurableApplicationContext app;
 @BeforeAll static void up()throws Exception{app=start();}
 @AfterAll static void down(){if(app!=null)app.close();}
 @Test @Order(1) void actualMenuSignedCreateOwnsLastSku()throws Exception {
  var f=fixture(app,"lastsku");var j=fresh();j.update("INSERT INTO sku_stock(id,merchant_id,sku_id,stock_date,total_qty,sold_qty) VALUES(?,?,?, ?,1,0)",id(),f.actor().tenant(),f.sku(),LocalDate.now(ZoneId.of("Asia/Shanghai")));
  var menu=ok(http("GET","/mini/shop/"+f.actor().shop()+"/menu",f.guest(),null,null));var dish=menu.path("dishes").get(0);assertEquals(Long.toString(f.sku()),dish.path("defaultSkuId").asText());assertEquals(Long.toString(f.sku()),dish.path("skus").get(0).path("skuId").asText());
  var one=ok(create(f,f.guest(),"CR02-first-"+f.dish(),false));long order=one.path("id").asLong();assertTrue(order>0,one.toString());
  assertEquals(f.sku(),j.queryForObject("SELECT sku_id FROM order_item WHERE order_id=?",Long.class,order));assertEquals(1,j.queryForObject("SELECT qty FROM order_sku_occupation WHERE order_id=? AND sku_id=?",Integer.class,order,f.sku()));assertEquals(1,j.queryForObject("SELECT sold_qty FROM sku_stock WHERE sku_id=?",Integer.class,f.sku()));
  var quote=create(f,f.guest(),"CR02-second-"+f.dish(),false);assertEquals(3014,quote.path("code").asInt(),quote.toString());assertEquals("QUOTE_UNAVAILABLE",quote.path("data").path("reason").asText());assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,f.actor().tenant()));
  save("cr02-first-chain",Map.of("menu",menu,"firstOrder",one,"secondRejected",quote,"occupation",j.queryForList("SELECT * FROM order_sku_occupation WHERE order_id=?",order),"stock",j.queryForList("SELECT * FROM sku_stock WHERE sku_id=?",f.sku()),"result","PASS"));
 }
 @Test @Order(2) void guestAndMemberSummariesMatchActualPreview()throws Exception {
  var f=fixture(app,"summary");var body=request(f,f.sku(),false);var summary=Map.of("items",body.get("items"));
  for(var c:List.of(Map.entry(f.guest(),2500),Map.entry(f.member(),1800))){var m15=ok(http("POST","/mini/cart/summary",c.getKey(),summary,null));assertEquals(c.getValue().longValue(),m15.path("payableAmount").asLong());var m14=ok(http("POST","/mini/order/preview",c.getKey(),body,"CR02-quote-"+c.getValue()));assertEquals(c.getValue().longValue(),m14.path("payAmount").asLong());}
  var forged=new LinkedHashMap<String,Object>(summary);forged.put("memberId",f.actor().member());forged.put("isMember",true);assertEquals(2500,ok(http("POST","/mini/cart/summary",f.guest(),forged,null)).path("payableAmount").asLong());assertNotEquals(0,http("POST","/mini/cart/summary",null,summary,null).path("code").asInt());
 }
}
