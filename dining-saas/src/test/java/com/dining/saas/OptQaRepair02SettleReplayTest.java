package com.dining.saas;

import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class OptQaRepair02SettleReplayTest extends OptQaRepair02Support {
    static ConfigurableApplicationContext app;
    static Map<String,Object> protectedBefore;
    @BeforeAll static void startApp()throws Exception {
        app=start(Map.of());protectedBefore=protectedFacts();save("protected-before",protectedBefore);
    }
    @AfterAll static void stop()throws Exception {
        try {if(protectedBefore!=null)preserved(protectedBefore);} finally {if(app!=null)app.close();event("REPAIR02_STOP",Map.of("httpPort",port,"retainedOwnFixtures",true));}
    }
    static Map<String,Object> funds(String no,long tenant,long member) {
        var j=fresh();var r=new LinkedHashMap<String,Object>();
        r.put("order",j.queryForMap("SELECT * FROM `order` WHERE order_no=?",no));
        r.put("payments",j.queryForList("SELECT * FROM order_payment WHERE order_id=(SELECT id FROM `order` WHERE order_no=?) ORDER BY id",no));
        r.put("channelOrders",j.queryForList("SELECT * FROM payment_order WHERE order_no=?",no));
        r.put("stored",j.queryForList("SELECT * FROM stored_account WHERE merchant_id=? AND member_id=?",tenant,member));
        r.put("storedFlows",j.queryForList("SELECT * FROM stored_flow WHERE merchant_id=? AND member_id=? ORDER BY id",tenant,member));
        r.put("points",j.queryForList("SELECT * FROM point_flow WHERE merchant_id=? AND member_id=? ORDER BY id",tenant,member));
        return r;
    }
    @Test void successfulSameKeyReplayThenLiveSettleRevocationWithOldToken()throws Exception {
        var f=fixture(app,"REPAIR02 AD005 settle replay");var s=f.cashier();var j=fresh();
        assertEquals(0,j.queryForObject("SELECT is_super FROM admin_user WHERE id=?",Integer.class,s.user()));
        assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.role_id=? AND p.perm_code='order:refund'",Integer.class,s.role()));
        String no=staffOrder(f),key="repair02-settle-"+UUID.randomUUID();var body=settle(no,5000);
        ok(http("POST","/admin/order/settle-plan",s.token(),plan(f,no),null));
        var first=ok(http("POST","/admin/order/settle",s.token(),body,key));assertEquals(5000,first.path("payAmount").asLong());
        var committed=funds(no,s.tenant(),f.member());save("ad005-first-commit",committed);
        assertEquals(1,((List<?>)committed.get("payments")).size());
        assertEquals(5000,j.queryForObject("SELECT SUM(amount) FROM order_payment WHERE order_id=(SELECT id FROM `order` WHERE order_no=?)",Long.class,no));
        assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM idempotent_commit WHERE merchant_id=? AND idempotent_key LIKE ?",Integer.class,s.tenant(),"%"+key));
        var replay=ok(http("POST","/admin/order/settle",s.token(),body,key));assertEquals(first,replay);
        assertEquals(committed,funds(no,s.tenant(),f.member()));
        event("AD005_SUCCESSFUL_REPLAY",Map.of("order",no,"tenant",s.tenant(),"user",s.user(),"role",s.role(),"key",key,"sameResponse",replay,"freshSql",committed));
        assertEquals(1,j.update("DELETE rp FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.role_id=? AND p.perm_code='order:settle'",s.role()));
        assertEquals(1,j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='order:refund'",id(),s.tenant(),s.role()));
        var grants=j.queryForList("SELECT p.perm_code FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.role_id=? ORDER BY p.perm_code",String.class,s.role());
        assertTrue(grants.contains("order:refund"));assertFalse(grants.contains("order:settle"));
        var refused=http("POST","/admin/order/settle",s.token(),body,key);assertEquals(2003,refused.path("code").asInt());
        var after=funds(no,s.tenant(),f.member());assertEquals(committed,after);save("ad005-final-fresh",after);
        event("AD005_REVOKED_OLD_TOKEN_REFUSED",Map.of("order",no,"key",key,"currentGrants",grants,"response",refused,"oldTokenReused",true,"fundsUnchanged",true));
    }
}
