package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.config.ProductionDatabaseTls;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** Author full-main HTTP/SQL checks on runner-verified TLS target; no external platform calls. */
class Audit12CatalogProductionTest {
    static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    static final Path OUT=Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_RUNTIME_EVIDENCE"));
    static final List<Object> EVENTS=new ArrayList<>();
    static final AtomicLong IDS=new AtomicLong(892612010000L+Math.floorMod(System.currentTimeMillis(),8000));
    static long id(){return IDS.incrementAndGet();}
    static int port;
    static JdbcTemplate db(){return new JdbcTemplate(OpeningProductionTestSupport.source());}
    static synchronized void event(String type,Object value)throws Exception{EVENTS.add(Map.of("type",type,"at",Instant.now().toString(),"value",value));JSON.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve("events.json").toFile(),EVENTS);}
    static Map<String,Object> config(boolean tracked){var p=new LinkedHashMap<String,Object>();
        p.put("spring.config.location","file:src/main/resources/application.yml");p.put("DB_HOST","127.0.0.1");p.put("DB_PORT",OpeningProductionTestSupport.expectedPort());p.put("DB_NAME",OpeningProductionTestSupport.expectedSchema());
        p.put("DB_USERNAME",OpeningProductionTestSupport.required("DINING_TEST_DB_USERNAME"));p.put("DB_PASSWORD",OpeningProductionTestSupport.required("DINING_TEST_DB_PASSWORD"));p.put("DB_TLS_TRUSTSTORE_URL",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_URL"));p.put("DB_TLS_TRUSTSTORE_PASSWORD",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_PASSWORD"));
        p.put("DINING_OPENING_AUTHORIZATION_MODE","production");p.put("dining.opening.writer-w3-enabled",tracked);p.put("REDIS_HOST","127.0.0.1");p.put("REDIS_PORT",1);p.put("WORKER_ID",24);p.put("DATACENTER_ID",24);
        byte[] key=new byte[32];new SecureRandom().nextBytes(key);p.put("DINING_MASTER_KEY",Base64.getEncoder().encodeToString(key));new SecureRandom().nextBytes(key);p.put("JWT_SECRET",Base64.getEncoder().encodeToString(key));
        p.put("DINING_PUBLIC_BASE_URL","http://127.0.0.1:19669");p.put("DINING_QRCODE_MATERIAL_PAGE","pages/table/index");p.put("DINING_PAY_GATEWAY","http");p.put("DINING_MINI_GATEWAY","http");p.put("DINING_QRCODE_GATEWAY","http");p.put("server.address","127.0.0.1");p.put("server.port",0);p.put("dining.job.enabled",false);return p;}
    static JsonNode http(String method,String path,String token,Object body,String key)throws Exception{
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).header("Content-Type","application/json");if(token!=null)b.header("Authorization","Bearer "+token);if(key!=null)b.header("Idempotency-Key",key);
        var r=HttpClient.newHttpClient().send(b.method(method,HttpRequest.BodyPublishers.ofString(body==null?"":JSON.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());JsonNode parsed=JSON.readTree(r.body());
        if(path.endsWith("/login"))event("LOGIN",Map.of("http",r.statusCode(),"code",parsed.path("code").asInt(),"secrets","withheld"));else event("HTTP",Map.of("method",method,"path",path,"request",body==null?Map.of():body,"key",key==null?"ABSENT":key,"response",parsed));return parsed;
    }
    static JsonNode ok(JsonNode value){assertEquals(0,value.path("code").asInt(),value.toString());return value.path("data");}
    record Actor(long merchant,long user,long shop,long member,String token){}
    static Actor actor(String mode)throws Exception{var j=db();long merchant=id(),user=id(),shop=id(),member=id(),role=id();String pw=UUID.randomUUID()+"Aa!";
        assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,merchant));event("OWNED_IDS",Map.of("merchant",merchant,"user",user,"shop",shop,"member",member,"role",role,"prefix","C12","retained",true));
        j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",merchant,"C12"+merchant,"C12 catalog author");j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,?,1)",shop,merchant,"C12 menu");
        j.update("INSERT INTO member(id,merchant_id,openid,nickname,level,status) VALUES(?,?,?,'C12 member',1,1)",member,merchant,"C12"+member);
        j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'catalog-author',?,0,1,?)",user,merchant,new BCryptPasswordEncoder().encode(pw),mode);
        j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'catalog-author','C12 operator',0)",role,merchant);
        j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),merchant,user,role);
        for(String p:List.of("dish:view","dish:price:edit","home:config"))j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),merchant,role,j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,p));
        if(mode.equals("SET"))j.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id(),merchant,user,shop);
        String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","C12"+merchant,"username","catalog-author","password",pw),null)).path("token").asText();return new Actor(merchant,user,shop,member,token);
    }
    static long category(Actor a,String request)throws Exception{return ok(http("POST","/admin/dish/category/commands",a.token(),Map.of("requestId",request,"shopId",Long.toString(a.shop()),"name","C12 主食","sort",0),request)).path("categoryId").asLong();}
    static Map<String,Object> dish(Actor a,long cat,String request){var body=new LinkedHashMap<String,Object>();body.put("requestId",request);body.put("shopId",Long.toString(a.shop()));body.put("categoryId",Long.toString(cat));body.put("name","C12 18元标准菜");body.put("description","初版");body.put("imageUrl",null);body.put("price",1800);body.put("vipPrice",null);body.put("originPrice",2000);body.put("unit","份");body.put("sort",0);body.put("status",1);return body;}
    @Test void trackedPublication()throws Exception{run(true);}
    @Test void legacyPublication()throws Exception{run(false);}
    void run(boolean tracked)throws Exception{
        var config=config(tracked);
        try(var app=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("catalog-author-inputs",config))).run()){
            port=((ServletWebServerApplicationContext)app).getWebServer().getPort();try(var connection=app.getBean(DataSource.class).getConnection()){ProductionDatabaseTls.verify(connection,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
            event("BOOT",Map.of("mode",tracked?"TRACKED":"LEGACY","pid",ProcessHandle.current().pid(),"port",port,"identity",db().queryForMap("SELECT @@port port,@@server_uuid uuid,DATABASE() db,CURRENT_USER() actor")));
            var a=actor("SET");var b=actor("ALL");long ca=category(a,"cat-a"),cb=category(b,"cat-b");var body=dish(a,ca,"publish-a");var result=ok(http("POST","/admin/dish/publish",a.token(),body,"publish-a"));long did=result.path("dishId").asLong();long sku=result.path("defaultSkuId").asLong();
            assertEquals(1,db().queryForObject("SELECT COUNT(*) FROM dish WHERE id=? AND merchant_id=? AND price=1800",Integer.class,did,a.merchant()));assertEquals(1,db().queryForObject("SELECT COUNT(*) FROM sku WHERE id=? AND dish_id=? AND spec_signature='' AND price_delta=0",Integer.class,sku,did));
            long tails=db().queryForObject("SELECT COALESCE(SUM(revision),0) FROM opening_source_revision WHERE merchant_id=? AND scope_id=? AND domain='MENU'",Long.class,a.merchant(),a.shop());assertEquals(tracked?2:0,tails);
            assertEquals(result,ok(http("POST","/admin/dish/publish",a.token(),body,"publish-a")));assertEquals(tails,db().queryForObject("SELECT COALESCE(SUM(revision),0) FROM opening_source_revision WHERE merchant_id=? AND scope_id=? AND domain='MENU'",Long.class,a.merchant(),a.shop()));
            assertEquals(result,ok(http("GET","/admin/dish/requests/DISH_PUBLISH/publish-a",a.token(),null,null)));
            body.put("name","different");assertEquals(1000,http("POST","/admin/dish/publish",a.token(),body,"publish-a").path("code").asInt());body.put("name","C12 18元标准菜");
            var detail=ok(http("GET","/admin/dish/"+did,a.token(),null,null));assertEquals(result.path("revision"),detail.path("revision"));assertEquals(1,detail.path("skus").size());
            String mt=app.getBean(JwtUtil.class).generate(a.member(),TokenType.MEMBER,a.merchant(),false,Set.of());var menu=ok(http("GET","/mini/shop/"+a.shop()+"/menu",mt,null,null));assertTrue(menu.toString().contains(Long.toString(did)));
            long table=id(),session=id();db().update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?, 'C12',?,1,?)",table,a.merchant(),a.shop(),"C12-qr-"+table,session);db().update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,people_count) VALUES(?,?,?,?,?,1,1)",session,a.merchant(),a.shop(),table,"C12"+session);db().update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'MEMBER',?)",id(),a.merchant(),session,a.member());
            var quotation=Map.of("sessionNo","C12"+session,"items",List.of(Map.of("dishId",Long.toString(did),"skuId",Long.toString(sku),"specIds",List.of(),"qty",1)),"usePoint",0,"useStored",false);assertEquals(1800,ok(http("POST","/mini/order/preview",mt,quotation,null)).path("payAmount").asLong());
            event("OWNED_SESSION",Map.of("merchant",a.merchant(),"table",table,"session",session,"member",a.member(),"miniIdentity","controlled signed MEMBER JWT; no WeChat exchange"));
            event("P01_FIRST_PATH",Map.of("mode",tracked,"merchant",a.merchant(),"dishId",did,"skuId",sku,"menu",menu,"M14",1800,"receipt",result));
            var wrong=dish(a,cb,"wrong-cat");assertEquals(2003,http("POST","/admin/dish/publish",a.token(),wrong,"wrong-cat").path("code").asInt());
            var bp=dish(b,cb,"publish-b");long bdid=ok(http("POST","/admin/dish/publish",b.token(),bp,"publish-b")).path("dishId").asLong();assertTrue(bdid>0);
            assertEquals(2003,http("GET","/admin/dish/"+did,b.token(),null,null).path("code").asInt());
            rollbackDish(a,ca,tracked);
            home(a,b,did,bdid,mt,tracked);
            long historicalOrder=id(),historicalItem=id(),extraSku=id(),extraSpec=id();
            db().update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,pay_amount) VALUES(?,?,?,?,?,3,1800,1800)",historicalOrder,a.merchant(),a.shop(),a.member(),"C12"+historicalOrder);
            db().update("INSERT INTO order_item(id,merchant_id,order_id,dish_id,sku_id,dish_name_snapshot,unit_price,qty,origin_amount,payable_amount) VALUES(?,?,?,?,?,'C12 18元标准菜',1800,1,1800,1800)",historicalItem,a.merchant(),historicalOrder,did,sku);
            var historicalBefore=db().queryForMap("SELECT * FROM order_item WHERE id=?",historicalItem);
            db().update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value,price_delta,status) VALUES(?,?,?,'C12 份量','大份',300,1)",extraSpec,a.merchant(),did);
            db().update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES(?,?,?,'C12-L',300,1)",extraSku,a.merchant(),did);
            var complexBefore=Map.of("skus",db().queryForList("SELECT * FROM sku WHERE dish_id=? ORDER BY id",did),"specs",db().queryForList("SELECT * FROM dish_spec WHERE dish_id=? ORDER BY id",did));
            ok(http("POST","/admin/dish/"+did+"/sold-out",a.token(),Map.of("soldOut",1),null));
            var edit=dish(a,ca,"edit-a");edit.put("dishId",Long.toString(did));edit.put("expectedRevision",ok(http("GET","/admin/dish/"+did,a.token(),null,null)).path("revision").asText());edit.put("price",2000);edit.put("description",null);edit.put("originPrice",null);
            var updated=ok(http("POST","/admin/dish/publish",a.token(),edit,"edit-a"));assertTrue(db().queryForMap("SELECT description,origin_price FROM dish WHERE id=?",did).values().stream().allMatch(Objects::isNull));assertEquals(2,db().queryForObject("SELECT COUNT(*) FROM sku WHERE dish_id=?",Integer.class,did));
            assertEquals(historicalBefore,db().queryForMap("SELECT * FROM order_item WHERE id=?",historicalItem));assertEquals(complexBefore,Map.of("skus",db().queryForList("SELECT * FROM sku WHERE dish_id=? ORDER BY id",did),"specs",db().queryForList("SELECT * FROM dish_spec WHERE dish_id=? ORDER BY id",did)));assertEquals(1,db().queryForObject("SELECT sold_out FROM dish WHERE id=?",Integer.class,did));
            event("P01_PRESERVATION",Map.of("mode",tracked,"historicalOrder",historicalOrder,"historicalItemBefore",historicalBefore,"historicalItemAfter",db().queryForMap("SELECT * FROM order_item WHERE id=?",historicalItem),"complexConfiguration",complexBefore,"soldOutAfterEdit",1,"boundary","Historical row and complex SKU/spec fixtures inserted directly; actual public edit preserves them"));
            ok(http("POST","/admin/dish/"+did+"/sold-out",a.token(),Map.of("soldOut",0),null));
            edit.put("requestId","stale-a");assertEquals(3000,http("POST","/admin/dish/publish",a.token(),edit,"stale-a").path("code").asInt());
            var zero=dish(a,ca,"zero-a");zero.put("price",0);assertEquals(3000,http("POST","/admin/dish/publish",a.token(),zero,"zero-a").path("code").asInt());assertEquals(0,db().queryForObject("SELECT COUNT(*) FROM catalog_command_receipt WHERE merchant_id=? AND request_id='zero-a'",Integer.class,a.merchant()));zero.put("status",0);zero.put("requestId","zero-draft");ok(http("POST","/admin/dish/publish",a.token(),zero,"zero-draft"));
            assertEquals(2000,ok(http("POST","/mini/order/preview",mt,quotation,null)).path("payAmount").asLong());
            var simultaneous=dish(a,ca,"concurrent-same");var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
            try{var gate=new java.util.concurrent.CountDownLatch(1);var one=pool.submit(()->{gate.await();return ok(http("POST","/admin/dish/publish",a.token(),simultaneous,"concurrent-same"));});var two=pool.submit(()->{gate.await();return ok(http("POST","/admin/dish/publish",a.token(),simultaneous,"concurrent-same"));});gate.countDown();assertEquals(one.get(40,java.util.concurrent.TimeUnit.SECONDS),two.get(40,java.util.concurrent.TimeUnit.SECONDS));assertEquals(1,db().queryForObject("SELECT COUNT(*) FROM catalog_command_receipt WHERE merchant_id=? AND request_id='concurrent-same'",Integer.class,a.merchant()));}
            finally{pool.shutdownNow();assertTrue(pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS));}
            event("P01_FRESH_SQL",Map.of("mode",tracked,"merchant",a.merchant(),"dish",db().queryForMap("SELECT * FROM dish WHERE id=?",did),"sku",db().queryForMap("SELECT * FROM sku WHERE id=?",sku),"receipts",db().queryForList("SELECT operation,request_id,resource_id,result_json FROM catalog_command_receipt WHERE merchant_id=? ORDER BY id",a.merchant()),"updated",updated));
        }finally{event("CLOSED",Map.of("mode",tracked,"httpPort",port,"retention","all C12 objects retained"));}
    }
    static Map<String,Object> homeBody(Actor a,long did){var body=new LinkedHashMap<String,Object>();body.put("shopId",Long.toString(a.shop()));body.put("title","C12 推荐");body.put("sort",0);body.put("status",1);body.put("startAt",null);body.put("endAt",null);body.put("items",List.of(Map.of("dishId",Long.toString(did))));return body;}
    static void home(Actor a,Actor b,long did,long other,String mt,boolean tracked)throws Exception{
        var draft=homeBody(a,did);var j=db();long sibling=id();j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'C12 sibling',1)",sibling,a.merchant());
        event("OWNED_OBJECT",Map.of("table","shop","id",sibling,"merchant",a.merchant()));
        int before=j.queryForObject("SELECT COUNT(*) FROM home_block WHERE merchant_id=?",Integer.class,a.merchant());
        int receipts=j.queryForObject("SELECT COUNT(*) FROM catalog_command_receipt WHERE merchant_id=?",Integer.class,a.merchant());
        var rendered=ok(http("POST","/admin/home/block/preview",a.token(),draft,null));assertEquals(0,rendered.path("invalidRefs").size());assertEquals(1800,rendered.path("renderModel").path("items").get(0).path("dish").path("price").asLong());
        assertEquals(before,j.queryForObject("SELECT COUNT(*) FROM home_block WHERE merchant_id=?",Integer.class,a.merchant()));assertEquals(receipts,j.queryForObject("SELECT COUNT(*) FROM catalog_command_receipt WHERE merchant_id=?",Integer.class,a.merchant()));
        var publish=new LinkedHashMap<>(draft);publish.put("requestId","home-a");var result=ok(http("POST","/admin/home/block/publish",a.token(),publish,"home-a"));long block=result.path("blockId").asLong();
        assertTrue(result.path("online").asBoolean());var content=ok(http("GET","/admin/home/block/"+block+"/content",a.token(),null,null));assertEquals(result.path("revision"),content.path("revision"));assertTrue(content.path("items").get(0).path("available").asBoolean());
        var rows=j.queryForList("SELECT * FROM home_block_item WHERE merchant_id=? AND block_id=?",a.merchant(),block);
        assertEquals(result,ok(http("POST","/admin/home/block/publish",a.token(),publish,"home-a")));assertEquals(rows,j.queryForList("SELECT * FROM home_block_item WHERE merchant_id=? AND block_id=?",a.merchant(),block));assertEquals(result,ok(http("GET","/admin/home/requests/home-a",a.token(),null,null)));
        assertEquals(2003,http("GET","/admin/home/block/"+block+"/content",b.token(),null,null).path("code").asInt());assertEquals(404,http("GET","/admin/home/requests/home-a",b.token(),null,null).path("code").asInt());
        assertTrue(ok(http("GET","/mini/home/blocks?shopId="+a.shop(),mt,null,null)).toString().contains(Long.toString(block)));assertTrue(ok(http("GET","/mini/home/blocks?shopId="+sibling,mt,null,null)).isEmpty());
        var publicItems=ok(http("GET","/mini/home/block/"+block+"/items",mt,null,null));assertEquals(Long.toString(did),publicItems.get(0).path("refId").asText());assertEquals(1800,publicItems.get(0).path("dish").path("price").asLong());
        var invalid=new LinkedHashMap<>(draft);invalid.put("items",List.of(Map.of("dishId",Long.toString(other))));assertEquals(1,ok(http("POST","/admin/home/block/preview",a.token(),invalid,null)).path("invalidRefs").size());invalid.put("requestId","home-invalid");assertEquals(3000,http("POST","/admin/home/block/publish",a.token(),invalid,"home-invalid").path("code").asInt());
        publish.put("title","changed");assertEquals(1000,http("POST","/admin/home/block/publish",a.token(),publish,"home-a").path("code").asInt());publish.put("title","C12 推荐");
        var edit=new LinkedHashMap<>(publish);edit.put("requestId","home-edit");edit.put("blockId",Long.toString(block));edit.put("expectedRevision",result.path("revision").asText());edit.put("title","C12 新推荐");var updated=ok(http("POST","/admin/home/block/publish",a.token(),edit,"home-edit"));edit.put("requestId","home-stale");assertEquals(3000,http("POST","/admin/home/block/publish",a.token(),edit,"home-stale").path("code").asInt());
        ok(http("POST","/admin/dish/"+did+"/sold-out",a.token(),Map.of("soldOut",1),null));assertTrue(ok(http("GET","/mini/home/block/"+block+"/items",mt,null,null)).get(0).path("dish").path("soldOut").asBoolean());assertEquals(0,ok(http("POST","/admin/home/block/preview",a.token(),draft,null)).path("invalidRefs").size());ok(http("POST","/admin/dish/"+did+"/sold-out",a.token(),Map.of("soldOut",0),null));
        ok(http("POST","/admin/dish/"+did+"/status",a.token(),Map.of("status",0),null));assertTrue(ok(http("GET","/mini/home/block/"+block+"/items",mt,null,null)).isEmpty());assertFalse(ok(http("GET","/admin/home/block/"+block+"/content",a.token(),null,null)).path("items").get(0).path("available").asBoolean());assertEquals(1,ok(http("POST","/admin/home/block/preview",a.token(),draft,null)).path("invalidRefs").size());ok(http("POST","/admin/dish/"+did+"/status",a.token(),Map.of("status",1),null));
        var expired=new LinkedHashMap<>(edit);expired.put("requestId","home-expired");expired.put("expectedRevision",updated.path("revision").asText());expired.put("startAt","2020-01-01T00:00:00+08:00");expired.put("endAt","2020-01-01T00:00:01.123+08:00");var ended=ok(http("POST","/admin/home/block/publish",a.token(),expired,"home-expired"));assertFalse(ended.path("online").asBoolean());assertTrue(ok(http("GET","/mini/home/blocks?shopId="+a.shop(),mt,null,null)).isEmpty());assertEquals(3000,http("GET","/mini/home/block/"+block+"/items",mt,null,null).path("code").asInt());
        expired.put("requestId","home-clear-time");expired.put("expectedRevision",ended.path("revision").asText());expired.put("startAt",null);expired.put("endAt",null);ok(http("POST","/admin/home/block/publish",a.token(),expired,"home-clear-time"));assertTrue(j.queryForMap("SELECT start_at,end_at FROM home_block WHERE id=?",block).values().stream().allMatch(Objects::isNull));
        rollbackHome(a,block,did,tracked);
        event("P03_FRESH_SQL",Map.of("mode",tracked,"merchant",a.merchant(),"block",j.queryForMap("SELECT * FROM home_block WHERE id=?",block),"items",j.queryForList("SELECT * FROM home_block_item WHERE block_id=?",block),"previewZeroWrites",true,"siblingUnchanged",true));
    }

    static void trigger(String mode,Actor a,String operation,String key)throws Exception{
        Path output=OUT.resolve(mode+"-"+key+"-"+a.merchant()+".json");
        var process=new ProcessBuilder("python3","dining-saas/test-support/overall-audit-20261201/tests/catalog-product/catalog-fault-trigger.py",mode,Long.toString(a.merchant()),Long.toString(a.user()),operation,key,output.toString()).redirectErrorStream(true).start();String text=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);int exit=process.waitFor();event("FAULT_TRIGGER",Map.of("mode",mode,"operation",operation,"key",key,"exit",exit,"output",text,"evidence",output.toString()));assertEquals(0,exit,text);
    }
    static List<Map<String,Object>> catalogRows(Actor a,String table){return db().queryForList("SELECT * FROM "+table+" WHERE merchant_id=? ORDER BY "+(table.equals("opening_source_revision")?"scope_type,scope_id,domain":"id"),a.merchant());}
    static Map<String,Object> catalogSnapshot(Actor a){var result=new LinkedHashMap<String,Object>();for(String table:List.of("dish","sku","catalog_command_receipt","opening_source_revision"))result.put(table,catalogRows(a,table));return result;}
    static void rollbackDish(Actor a,long category,boolean tracked)throws Exception{
        var before=catalogSnapshot(a);trigger("create",a,"DISH_PUBLISH","fault-dish");
        try{var response=http("POST","/admin/dish/publish",a.token(),dish(a,category,"fault-dish"),"fault-dish");assertEquals(5000,response.path("code").asInt(),response.toString());assertEquals(before,catalogSnapshot(a));event("P01_ROLLBACK_FRESH_SQL",Map.of("mode",tracked,"before",before,"after",catalogSnapshot(a),"receiptFault",true));}
        finally{trigger("drop",a,"DISH_PUBLISH","fault-dish");}
    }
    static void rollbackHome(Actor a,long block,long dish,boolean tracked)throws Exception{
        var before=Map.of("block",catalogRows(a,"home_block"),"items",catalogRows(a,"home_block_item"),"receipt",catalogRows(a,"catalog_command_receipt"));var input=homeBody(a,dish);input.put("requestId","fault-home");input.put("blockId",Long.toString(block));input.put("expectedRevision",ok(http("GET","/admin/home/block/"+block+"/content",a.token(),null,null)).path("revision").asText());input.put("title","MUST ROLLBACK");trigger("create",a,"HOME_PUBLISH","fault-home");
        try{assertEquals(5000,http("POST","/admin/home/block/publish",a.token(),input,"fault-home").path("code").asInt());var after=Map.of("block",catalogRows(a,"home_block"),"items",catalogRows(a,"home_block_item"),"receipt",catalogRows(a,"catalog_command_receipt"));assertEquals(before,after);event("P03_ROLLBACK_FRESH_SQL",Map.of("mode",tracked,"before",before,"after",after,"receiptFault",true));}
        finally{trigger("drop",a,"HOME_PUBLISH","fault-home");}
    }

}
