package com.dining.saas;

import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Final AD013 real-MySQL regression and read-only W12 member-response handoff. */
class Audit12SourceEligibilityTest extends Audit12ProductSupplementSupport {
 static final long TENANT=900612010101L, MEMBER=900612010102L, SHOP=900612010103L,
   OPERATOR=900612010104L, ORDER=900612010105L, B=900612010106L, A=900612010107L, ACCOUNT=900612010108L;
 static final String PREFIX="SE12-FINAL1", BIZ=PREFIX+"-ORDER";
 static final long WT=899023612817L, WM=899023612819L, WS=899023612818L,
   WD=121328774463717376L, WB=121329615744630784L, WI=121329615811739648L;

 static JsonNode get(String name,String path,String token)throws Exception {
  var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
    .timeout(Duration.ofSeconds(35)).header("Authorization","Bearer "+token).GET().build();
  var response=HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofString());
  Files.writeString(OUT.resolve(name+"-body.json"),response.body());
  J.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve(name+"-http.json").toFile(),Map.of(
    "at",Instant.now().toString(),"method","GET","path",path,"port",port,"httpStatus",response.statusCode(),
    "responseHeaders",response.headers().map(),"token_type","MEMBER","token","withheld"));
  assertEquals(200,response.statusCode(),response.body());
  var parsed=J.readTree(response.body());assertTrue(parsed.has("code"),response.body());
  assertEquals(0,parsed.path("code").asInt(),response.body());return parsed.path("data");
 }
 static void save(String name,Object value)throws Exception {J.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve(name+".json").toFile(),value);}
 static void none(JsonNode source){assertEquals("NONE",source.path("type").asText());assertFalse(source.path("canOpen").asBoolean());assertTrue(source.path("businessNo").isNull());assertTrue(source.path("orderNo").isNull());assertTrue(source.path("detail").isNull());}
 static Map<String,Object> owned(){var d=db();var out=new LinkedHashMap<String,Object>();
  out.put("merchant",d.queryForList("SELECT id,merchant_no,name,status FROM merchant WHERE id=?",TENANT));
  out.put("member",d.queryForList("SELECT id,merchant_id,openid,status FROM member WHERE merchant_id=?",TENANT));
  out.put("shop",d.queryForList("SELECT id,merchant_id,name,status FROM shop WHERE merchant_id=?",TENANT));
  out.put("operator",d.queryForList("SELECT id,merchant_id,username,status FROM admin_user WHERE merchant_id=?",TENANT));
  out.put("order",d.queryForList("SELECT * FROM `order` WHERE merchant_id=?",TENANT));
  out.put("member_growth",d.queryForList("SELECT * FROM member_growth WHERE merchant_id=?",TENANT));
  out.put("growth_flow",d.queryForList("SELECT * FROM growth_flow WHERE merchant_id=? ORDER BY id",TENANT));
  out.put("refund_order",d.queryForList("SELECT id,merchant_id,order_no,refund_no,status FROM refund_order WHERE merchant_id=?",TENANT));return out;
 }

 @Test void historicalGrowthMustNotBorrowNeighborOrder()throws Exception {
  try(var app=app(true)){
   assertEquals("false",app.getEnvironment().getProperty("dining.job.enabled"));
   var d=db();var before=owned();save("ad013-before-write-sql",before);
   for(var rows:before.values())assertTrue(((List<?>)rows).isEmpty(),before.toString());
   save("ad013-first-write-intent",Map.of("at",Instant.now().toString(),"prefix",PREFIX,"retained",true,
    "identity",d.queryForMap("SELECT @@port port,@@server_uuid uuid,DATABASE() db,CURRENT_USER() actor"),
    "primaryKeys",Map.of("merchant",List.of(TENANT),"member",List.of(MEMBER),"shop",List.of(SHOP),
      "admin_user",List.of(OPERATOR),"order",List.of(ORDER),"growth_flow",List.of(B,A),"member_growth",List.of(ACCOUNT)),
    "businessNo",BIZ,"expectedRows",8,"restoration","Retain exact fixtures; no retry after unknown write before fresh read"));
   try {
    d.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'SE12 final source QA',1)",TENANT,PREFIX);
    d.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,?,'SE12 historical member',1)",MEMBER,TENANT,PREFIX+"-MEMBER");
    d.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'SE12 historical shop',1)",SHOP,TENANT);
    d.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,status,is_super,scope_mode) VALUES(?,?,?,'TEST-FIXTURE-NO-LOGIN',0,0,'ALL')",OPERATOR,TENANT,PREFIX+"-OPERATOR");
    d.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,pay_amount,cash_amount,paid_at,completed_at) VALUES(?,?,?,?,?,3,100,100,100,'2026-11-30 12:00:00','2026-11-30 12:01:00')",ORDER,TENANT,SHOP,MEMBER,BIZ);
    d.update("INSERT INTO growth_flow(id,merchant_id,member_id,biz_no,biz_type,growth,before_value,after_value,idempotent_key,remark,created_at) VALUES(?,?,?,?,1,1,0,1,?,'historical order growth','2026-11-30 12:01:00')",B,TENANT,MEMBER,BIZ,PREFIX+"-B");
    d.update("INSERT INTO growth_flow(id,merchant_id,member_id,biz_no,biz_type,growth,before_value,after_value,idempotent_key,remark,operator_id,created_at) VALUES(?,?,?,?,3,1,1,2,?,'historical manual growth; same business number',?,'2026-11-30 12:02:00')",A,TENANT,MEMBER,BIZ,PREFIX+"-A",OPERATOR);
    d.update("INSERT INTO member_growth(id,merchant_id,member_id,growth_value,growth_total,version) VALUES(?,?,?,2,2,2)",ACCOUNT,TENANT,MEMBER);
    var premises=owned();save("ad013-premises-fresh-sql",premises);
    assertEquals(2,d.queryForObject("SELECT COUNT(*) FROM growth_flow WHERE merchant_id=? AND member_id=? AND biz_no=?",Integer.class,TENANT,MEMBER,BIZ));
    assertEquals(1,d.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=? AND member_id=? AND order_no=?",Integer.class,TENANT,MEMBER,BIZ));
    assertEquals(0,d.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Integer.class,TENANT));
    String token=app.getBean(JwtUtil.class).generate(MEMBER,TokenType.MEMBER,TENANT,false,Set.of());
    save("ad013-controlled-identity",Map.of("member",MEMBER,"tenant",TENANT,"token_type","MEMBER","realWechatLogin",false));
    var explicit=get("ad013-a-source","/mini/member/asset-flows/GROWTH/"+A+"/source",token);none(explicit);
    var single=get("ad013-a-only-page","/mini/member/asset-flows?kind=GROWTH&pageSize=1",token);
    assertEquals(2,single.path("total").asInt());assertEquals(1,single.path("records").size());assertTrue(single.path("hasMore").asBoolean());
    assertEquals(Long.toString(A),single.path("records").get(0).path("flowId").asText());none(single.path("records").get(0).path("source"));
    var pair=get("ad013-a-b-page","/mini/member/asset-flows?kind=GROWTH&pageSize=2&snapshotMaxId="+A,token);
    assertEquals(2,pair.path("total").asInt());assertEquals(2,pair.path("records").size());assertFalse(pair.path("hasMore").asBoolean());
    var first=pair.path("records").get(0);var second=pair.path("records").get(1);
    assertEquals(Long.toString(A),first.path("flowId").asText());assertEquals(3,first.path("bizType").asInt());none(first.path("source"));
    assertEquals(explicit,first.path("source"));assertEquals(explicit,single.path("records").get(0).path("source"));
    assertEquals(Long.toString(B),second.path("flowId").asText());assertEquals(1,second.path("bizType").asInt());
    assertEquals("ORDER",second.path("source").path("type").asText());assertEquals(BIZ,second.path("source").path("businessNo").asText());
    assertEquals(BIZ,second.path("source").path("orderNo").asText());assertTrue(second.path("source").path("canOpen").asBoolean());
    assertEquals(J.valueToTree(premises),J.valueToTree(owned()),"read-only requests must preserve fixtures");
   } finally {save("ad013-retained-fresh-sql",owned());}
  }
 }

 static Map<String,Object> w12(){var d=db();var out=new LinkedHashMap<String,Object>();
  out.put("member",d.queryForList("SELECT id,merchant_id,status FROM member WHERE merchant_id=? AND id=?",WT,WM));
  out.put("shop",d.queryForList("SELECT id,merchant_id,status,name FROM shop WHERE merchant_id=? AND id=?",WT,WS));
  out.put("dish",d.queryForList("SELECT * FROM dish WHERE merchant_id=? AND id=?",WT,WD));
  out.put("block",d.queryForList("SELECT * FROM home_block WHERE merchant_id=? AND id=?",WT,WB));
  out.put("item",d.queryForList("SELECT * FROM home_block_item WHERE merchant_id=? AND id=?",WT,WI));
  out.put("protectedCase",d.queryForList("SELECT * FROM exception_case WHERE merchant_id=? AND case_no='EC121341180371894272'",WT));
  out.put("protectedNotice",d.queryForList("SELECT * FROM exception_notice WHERE merchant_id=? AND notice_no='EN121341180401254400'",WT));return out;
 }
 static JsonNode row(JsonNode rows,String key,long id){for(var row:rows)if(Long.toString(id).equals(row.path(key).asText()))return row;fail("Missing "+key+"="+id+" in "+rows);return null;}
 @Test void captureW12PublicMemberGetsReadOnly()throws Exception {
  try(var app=app(true)){
   assertEquals("false",app.getEnvironment().getProperty("dining.job.enabled"));
   var before=w12();save("w12-before-fresh-sql",before);
   for(var rows:before.values())assertEquals(1,((List<?>)rows).size(),before.toString());
   String token=app.getBean(JwtUtil.class).generate(WM,TokenType.MEMBER,WT,false,Set.of());
   save("w12-controlled-identity",Map.of("member",WM,"tenant",WT,"shop",WS,"token_type","MEMBER","realWechatLogin",false,"jobsEnabled",false,"writesAuthorized",false));
   try {
    var blocks=get("w12-home-blocks","/mini/home/blocks?shopId="+WS,token);
    var items=get("w12-home-items","/mini/home/block/"+WB+"/items",token);
    var menu=get("w12-menu","/mini/shop/"+WS+"/menu",token);
    var dish=get("w12-dish","/mini/dish/"+WD,token);
    row(blocks,"blockId",WB);var item=row(items,"itemId",WI);assertEquals(Long.toString(WD),item.path("refId").asText());
    assertEquals(Long.toString(WS),menu.path("shopId").asText());var menuDish=row(menu.path("dishes"),"dishId",WD);
    assertEquals(Long.toString(WD),dish.path("dishId").asText());
    for(String field:List.of("name","type","price","vipPrice","soldOut")){assertEquals(dish.path(field),menuDish.path(field),field);assertEquals(dish.path(field),item.path("dish").path(field),field);}
   } finally {var after=w12();save("w12-after-fresh-sql",after);assertEquals(J.valueToTree(before),J.valueToTree(after),"W12 objects including protected notice must remain unchanged");}
  }
 }
}
