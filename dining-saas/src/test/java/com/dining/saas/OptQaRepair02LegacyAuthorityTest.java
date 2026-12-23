package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OptQaRepair02LegacyAuthorityTest extends OptQaRepair02Support {
    static ConfigurableApplicationContext app;
    static Map<String,Object> protectedBefore;
    record Target(long merchant,long admin) {}
    @BeforeAll static void startApp()throws Exception {
        app=start(Map.of());assertFalse(app.getBean(com.dining.saas.module.merchant.service.OpeningOnboardingTx.class).serviceEnabled());
        protectedBefore=protectedFacts();save("protected-before",protectedBefore);
    }
    @AfterAll static void stop()throws Exception {
        try {if(protectedBefore!=null)preserved(protectedBefore);} finally {if(app!=null)app.close();event("REPAIR02_STOP",Map.of("httpPort",port,"retainedOwnFixtures",true));}
    }
    static Target target(int status)throws Exception {
        long m=OptQaPlatformHttpIntegrationTest.merchant(),a=id();
        fresh().update("UPDATE merchant SET status=? WHERE id=?",status,m);
        fresh().update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'disabled-fixture-password-no-login',0,1,'ALL')",a,m,"r02a"+a);
        var t=new Target(m,a);event("AD004_TARGET",Map.of("merchant",m,"admin",a,"status",status));return t;
    }
    static Map<String,Object> facts(Target t) {
        var j=fresh();return Map.of("merchant",j.queryForMap("SELECT id,status,remark FROM merchant WHERE id=?",t.merchant()),
            "admin",j.queryForMap("SELECT id,token_version,authorization_version FROM admin_user WHERE id=?",t.admin()),
            "audit",j.queryForList("SELECT id,user_id,module,action,target_id,merchant_id,before_json,after_json FROM platform_operation_log WHERE merchant_id=? ORDER BY id",t.merchant()));
    }
    static JsonNode action(String action,OptQaPlatformHttpIntegrationTest.Platform p,Target t)throws Exception {
        String path=action.equals("reject")?"/platform/onboarding/":"/platform/merchant/";
        return http("POST",path+t.merchant()+"/"+action,p.token(),Map.of("reason","repair02 "+action),null);
    }
    static Connection hold(String table,long id)throws Exception {
        assertTrue(Set.of("merchant","admin_user").contains(table));var c=OpeningProductionTestSupport.source().getConnection();
        c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);c.setAutoCommit(false);
        try(var s=c.prepareStatement("SELECT id FROM "+table+" WHERE id=? FOR UPDATE")){s.setLong(1,id);s.executeQuery().close();}return c;
    }
    static List<Map<String,Object>> waitFor(String label,Predicate<String> predicate)throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);List<Map<String,Object>> seen=List.of();
        while(System.nanoTime()<until) {
            seen=fresh().queryForList("SHOW FULL PROCESSLIST").stream().filter(x->predicate.test(Objects.toString(x.get("Info"),"").toLowerCase())).toList();
            if(!seen.isEmpty()) {event("AD004_BOUNDED_REAL_SQL_WAIT",Map.of("label",label,"observed",seen));return seen;}
            Thread.sleep(40);
        }throw new AssertionError("No actual SQL wait for "+label+": "+seen);
    }
    @Test @Order(1) void writerOffRejectUsesOnboardPermissionPositiveAndWrongGrantControls()throws Exception {
        var wrong=OptQaPlatformHttpIntegrationTest.platform(false,"merchant:disable","bill:operate");var t=target(2);var before=facts(t);
        assertEquals(2003,action("reject",wrong,t).path("code").asInt());assertEquals(before,facts(t));
        var valid=OptQaPlatformHttpIntegrationTest.platform(false,"onboard:operate");ok(action("reject",valid,t));
        var after=facts(t);assertEquals(0,number((Map<String,Object>)after.get("merchant"),"status"));
        assertEquals(before.get("admin"),after.get("admin"));assertEquals(1,((List<?>)after.get("audit")).size());
        event("AD004_REJECT_PERMISSION_CONTROLS",Map.of("target",t,"wrongUser",wrong.user(),"validUser",valid.user(),"before",before,"after",after));
    }
    @Test @Order(2) void disableAndRejectWaitAfterEntryThenRevocationWinsWithoutSideEffects()throws Exception {
        for(String action:List.of("disable","reject")) {
            var p=OptQaPlatformHttpIntegrationTest.platform(false,action.equals("reject")?"onboard:operate":"merchant:disable");var t=target(action.equals("reject")?2:1);var before=facts(t);
            var pool=Executors.newSingleThreadExecutor();
            try(var revoker=hold("merchant",t.merchant())) {
                try(var s=revoker.prepareStatement("DELETE FROM platform_role_permission WHERE role_id=?")){s.setLong(1,p.role());assertEquals(1,s.executeUpdate());}
                var business=pool.submit(()->action(action,p,t));
                waitFor(action+" passed entry and waits parent",sql->sql.contains("from merchant")&&sql.contains("for update")&&sql.contains(Long.toString(t.merchant())));
                assertFalse(business.isDone());assertEquals(before,facts(t));
                event("AD004_ENTRY_PASSED_BEFORE_REVOKE_COMMIT",Map.of("action",action,"target",t,"role",p.role(),"uncommittedGrantInvisible",true));
                revoker.commit();event("AD004_REVOKER_COMMITTED_FIRST",Map.of("action",action,"role",p.role()));
                var refused=business.get(15,TimeUnit.SECONDS);assertEquals(2003,refused.path("code").asInt());
                assertEquals(before,facts(t));assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM platform_role_permission WHERE role_id=?",Integer.class,p.role()));
                event("AD004_LEGACY_REVOKE_WON",Map.of("action",action,"target",t,"response",refused,"newRead",facts(t),"noStateAuditTokenWrites",true));
            } finally {pool.shutdownNow();}
        }
    }
    @Test @Order(3) void businessHoldsAuthorityAndCommitsOnceBeforeWaitingRevocation()throws Exception {
        var p=OptQaPlatformHttpIntegrationTest.platform(false,"merchant:disable");var t=target(1);var before=facts(t);var pool=Executors.newFixedThreadPool(2);
        try(var barrier=hold("admin_user",t.admin())) {
            var business=pool.submit(()->action("disable",p,t));
            waitFor("business after authority lock waits token row",sql->sql.contains("from admin_user")&&sql.contains("for update")&&sql.contains(Long.toString(t.merchant())));
            assertFalse(business.isDone());assertEquals(before,facts(t));
            var revoke=pool.submit(()->{
                try(var c=OpeningProductionTestSupport.source().getConnection()) {
                    c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);c.setAutoCommit(false);
                    try(var s=c.prepareStatement("DELETE FROM platform_role_permission WHERE role_id=?")){s.setLong(1,p.role());assertEquals(1,s.executeUpdate());}
                    c.commit();event("AD004_WAITING_REVOKER_COMMITTED",Map.of("role",p.role()));return true;
                }
            });
            waitFor("revocation waits business shared grant lock",sql->sql.contains("delete from platform_role_permission")&&sql.contains(Long.toString(p.role())));
            assertFalse(revoke.isDone());assertFalse(business.isDone());
            assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM platform_role_permission WHERE role_id=?",Integer.class,p.role()));
            barrier.commit();ok(business.get(15,TimeUnit.SECONDS));assertTrue(revoke.get(15,TimeUnit.SECONDS));
            var after=facts(t);assertEquals(0,number((Map<String,Object>)after.get("merchant"),"status"));assertEquals(1,((List<?>)after.get("audit")).size());
            assertEquals(number((Map<String,Object>)before.get("admin"),"token_version")+1,number((Map<String,Object>)after.get("admin"),"token_version"));
            assertEquals(number((Map<String,Object>)before.get("admin"),"authorization_version")+1,number((Map<String,Object>)after.get("admin"),"authorization_version"));
            assertEquals(2003,action("enable",p,t).path("code").asInt());assertEquals(after,facts(t));
            event("AD004_BUSINESS_WON_ONCE_NEXT_REQUEST_REVOKED",Map.of("target",t,"role",p.role(),"before",before,"after",after,"oldTokenReused",true));
        } finally {pool.shutdownNow();}
    }
}
