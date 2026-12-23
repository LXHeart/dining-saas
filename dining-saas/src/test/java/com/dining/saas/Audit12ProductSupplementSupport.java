package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.config.ProductionDatabaseTls;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

abstract class Audit12ProductSupplementSupport {
 static final ObjectMapper J=new ObjectMapper().findAndRegisterModules();
 static final Path OUT=Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_RUNTIME_EVIDENCE"));
 static final AtomicLong IDS=new AtomicLong(898000000000L+System.currentTimeMillis()%1000000000L);
 static final List<Object> EVENTS=new CopyOnWriteArrayList<>();
 static final Set<String> FULL=Set.of("dish:view","dish:price:edit","home:config","member:view","member:asset:view","member:asset:adjust","member:asset:review","account:manage","stored:refund","table:operate","order:refund");
 static int port;
 static long id(){return IDS.incrementAndGet();}
 static JdbcTemplate db(){return new JdbcTemplate(OpeningProductionTestSupport.source());}
 static synchronized void event(String type,Object value)throws Exception{EVENTS.add(Map.of("at",Instant.now().toString(),"type",type,"value",value));J.writerWithDefaultPrettyPrinter().writeValue(OUT.resolve("events.json").toFile(),EVENTS);}
 static ConfigurableApplicationContext app(boolean tracked,Class<?>... extras)throws Exception{return app(tracked,Map.of(),extras);}
 static ConfigurableApplicationContext app(boolean tracked,Map<String,Object> additional,Class<?>... extras)throws Exception{
  var classes=new ArrayList<Class<?>>();classes.add(DiningSaasApplication.class);classes.addAll(Arrays.asList(extras));
  var config=Audit12CatalogProductionTest.config(tracked);config.putAll(additional);
  var app=new SpringApplicationBuilder(classes.toArray(Class<?>[]::new)).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("independent-product-supplement",config))).run();
  port=((ServletWebServerApplicationContext)app).getWebServer().getPort();
  try(var c=app.getBean(DataSource.class).getConnection()){ProductionDatabaseTls.verify(c,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
  event("BOOT",Map.of("pid",ProcessHandle.current().pid(),"port",port,"tracked",tracked,"identity",db().queryForMap("SELECT @@port port,@@server_uuid uuid,DATABASE() db,CURRENT_USER() actor")));return app;
 }
 static JsonNode http(String method,String path,String token,Object body,String key)throws Exception{
  var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(35)).header("Content-Type","application/json");if(token!=null)b.header("Authorization","Bearer "+token);if(key!=null)b.header("Idempotency-Key",key);
  var r=HttpClient.newHttpClient().send(b.method(method,HttpRequest.BodyPublishers.ofString(body==null?"":J.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());var result=J.readTree(r.body());
  if(path.equals("/admin/login"))event("LOGIN",Map.of("status",r.statusCode(),"code",result.path("code").asInt(),"credentials","withheld"));else event("HTTP",Map.of("method",method,"path",path,"key",key==null?"ABSENT":key,"request",body==null?Map.of():body,"httpStatus",r.statusCode(),"response",result));return result;
 }
 static JsonNode ok(JsonNode r){assertEquals(0,r.path("code").asInt(),r.toString());return r.path("data");}
 record Actor(long tenant,long member,long shop,long user,long role,String token){}
 static Actor seed()throws Exception{return seedAt(id());}
 static Actor seedAt(long t)throws Exception{long m=id(),s=id();var d=db();assertEquals(0,d.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,t));d.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'PS12 independent QA',1)",t,"PS12"+t);d.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,?,'PS12 member',1)",m,t,"PS12"+m);d.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'PS12 shop',1)",s,t);var a=actor(t,m,s,"ALL",FULL);event("OWNED",Map.of("prefix","PS12","tenant",t,"member",m,"shop",s,"retained",true));return a;}
 static Actor actor(long t,long m,long s,String mode,Set<String> perms)throws Exception{var d=db();long u=id(),r=id();String pw=UUID.randomUUID()+"Aa!",name="PS12U"+u;d.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,?,0,1,?)",u,t,name,new BCryptPasswordEncoder().encode(pw),mode);d.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,'PS12 role',0)",r,t,"PS12R"+r);d.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),t,u,r);for(String p:perms)d.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),t,r,d.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,p));if(mode.equals("SET"))d.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id(),t,u,s);String token=ok(http("POST","/admin/login",null,Map.of("merchantNo","PS12"+t,"username",name,"password",pw),null)).path("token").asText();event("ACTOR",Map.of("tenant",t,"user",u,"role",r,"scope",mode,"shop",s,"permissions",perms));return new Actor(t,m,s,u,r,token);}
 static String mini(ConfigurableApplicationContext app,Actor a){return app.getBean(JwtUtil.class).generate(a.member(),TokenType.MEMBER,a.tenant(),false,Set.of());}
 static void retained(Actor a)throws Exception{var rows=new LinkedHashMap<String,Object>();for(String table:List.of("member","shop","admin_user","admin_role","admin_user_role","admin_user_shop","admin_role_permission","dish_category","dish","sku","combo_item","order","order_item","catalog_command_receipt","opening_source_revision","stored_flow","growth_flow","point_account","point_flow","stored_account","member_asset_adjustment","member_asset_adjustment_event","admin_operation_log")){try{rows.put(table,db().queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",a.tenant()).stream().map(row->{var copy=new LinkedHashMap<>(row);copy.remove("password_hash");return copy;}).toList());}catch(Exception e){rows.put(table,"unavailable: "+e.getClass().getSimpleName());}}event("RETAINED_FRESH_SQL",Map.of("tenant",a.tenant(),"tables",rows));}
}
