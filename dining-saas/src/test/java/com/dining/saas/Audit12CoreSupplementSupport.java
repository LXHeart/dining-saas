package com.dining.saas;

import com.dining.saas.config.ProductionDatabaseTls;
import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import javax.sql.DataSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** New S12 fixtures only; inherited infrastructure does not execute old test classes. */
class Audit12CoreSupplementSupport extends Audit12CoreIntegrationSupport {
    static final Set<Long> TENANTS=new LinkedHashSet<>();
    static ConfigurableApplicationContext boot() throws Exception {
        var app=new SpringApplicationBuilder(DiningSaasApplication.class,ControlledTime.class,Audit12CoreSupplementProbe.class).profiles("prod")
            .initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("S12-controlled-clock",config()))).run();
        port=((ServletWebServerApplicationContext)app).getWebServer().getPort();
        try(var c=app.getBean(DataSource.class).getConnection()){ProductionDatabaseTls.verify(c,ProductionDatabaseTls.declaredPolicy(app.getEnvironment()));}
        var identity=fresh().queryForMap("SELECT CONNECTION_ID() connection_id,@@server_uuid uuid,@@port port,DATABASE() db,CURRENT_USER() account,@@transaction_isolation isolation_level");
        assertEquals(OpeningProductionTestSupport.expectedUuid(),identity.get("uuid"));
        assertEquals(3468,((Number)identity.get("port")).intValue());
        event("S12_BOOT",Map.of("identity",identity,"httpPort",port,"pid",ProcessHandle.current().pid(),"profile","prod","driverProbe","observes actual SQL; no domain or security replacement"));
        return app;
    }
    static long tenant(long m,String label)throws Exception{
        assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,m));
        event("S12_FIXTURE_INTENT",Map.of("merchant",m,"label",label));
        fresh().update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",m,"S12"+m,"S12-"+label);TENANTS.add(m);return m;
    }
    static Actor actor(String label,String scope)throws Exception{
        long tenant=tenant(id(),label),shop=id(),member=id();
        fresh().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,?,1)",shop,tenant,"S12-"+label);
        fresh().update("INSERT INTO member(id,merchant_id,openid,nickname,level,status) VALUES(?,?,?,'S12 member',1,1)",member,tenant,"S12-"+member);
        return operator(tenant,shop,member,label,scope);
    }
    static Actor operator(long tenant,long shop,long member,String label,String scope)throws Exception{
        long user=id(),role=id();String pw=UUID.randomUUID()+"Aa!",name="S12"+user;
        var j=fresh();j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,?,0,1,?)",user,tenant,name,new BCryptPasswordEncoder().encode(pw),scope);
        j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?, ?,0)",role,tenant,name,"S12 operator");
        j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),tenant,user,role);
        for(String perm:List.of("table:operate","account:manage","report:view"))j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),tenant,role,j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,perm));
        var login=ok(http("POST","/admin/login",null,Map.of("merchantNo","S12"+tenant,"username",name,"password",pw),null));
        event("S12_ACTIVE_ACTOR",Map.of("label",label,"actor",j.queryForMap("SELECT id,merchant_id,is_super,status,scope_mode,token_version FROM admin_user WHERE id=?",user),"permissions",j.queryForList("SELECT p.perm_code FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.role_id=?",role)));
        return new Actor(tenant,user,shop,member,login.path("token").asText());
    }
    static String coupon(Actor a,int type,String expiry,boolean missing)throws Exception{
        long t=id(),i=id();String no="S12"+i;
        if(!missing)fresh().update("INSERT INTO coupon_template(id,merchant_id,name,type,face_value,valid_type,valid_days) VALUES(?,?,'S12 coupon',?,500,2,2)",t,a.tenant(),type);
        fresh().update("INSERT INTO coupon_instance(id,merchant_id,template_id,coupon_no,member_id,status,obtained_at,expire_at) VALUES(?,?,?,?,?,0,'2026-11-30 12:00:00',?)",i,a.tenant(),t,no,a.member(),expiry);
        event("S12_COUPON",Map.of("id",i,"template",t,"coupon",no,"tenant",a.tenant(),"expiry",expiry));return no;
    }
    static void ledger()throws Exception{
        Map<String,Object> result=new LinkedHashMap<>();
        for(long tenant:TENANTS){Map<String,Object> rows=new LinkedHashMap<>();for(String table:List.of("merchant","shop","member","admin_user","admin_role","admin_user_role","admin_role_permission","coupon_template","coupon_instance","coupon_use_record","idempotent_record","idempotent_commit","admin_operation_log","wxpay_notify_log","daily_check_notify_cursor","daily_check_log")){
            String idcol=table.equals("daily_check_notify_cursor")?"merchant_id":"id";
            rows.put(table,fresh().queryForList("SELECT "+idcol+" FROM "+table+" WHERE "+(table.equals("merchant")?"id":"merchant_id")+"=? ORDER BY "+idcol,tenant));
        }result.put(Long.toString(tenant),rows);}save("object-ledger",result);
    }
}
