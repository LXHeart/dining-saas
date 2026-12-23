package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** R-S01: independent frozen-candidate consumer; revocation is explicit owned fixture SQL, not a mocked decision. */
class Audit12CoreIntegrationRevocationTest extends Audit12CoreIntegrationSupport {
    record Subject(Actor actor,long role) {}

    static Subject subject(String label)throws Exception {
        long tenant=id(),user=id(),shop=id(),member=id(),role=id();String pw=UUID.randomUUID()+"Aa!";
        event("Q12R_FIXTURE_INTENT",Map.of("label",label,"merchant",tenant,"admin",user,"shop",shop,"member",member,"role",role,"scope","ALL"));
        var j=fresh();
        j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",tenant,"Q12R"+tenant,"Audit12R-"+label);
        j.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,?,1)",shop,tenant,"Audit12R-"+label);
        j.update("INSERT INTO member(id,merchant_id,openid,nickname,level,status) VALUES(?,?,?,?,1,1)",member,tenant,"Q12R-"+member,"Audit12R-member");
        j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'audit12r',?,0,1,'ALL')",user,tenant,new BCryptPasswordEncoder().encode(pw));
        j.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'audit12r','Audit12R operator',0)",role,tenant);
        j.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id(),tenant,user,role);
        for(String permission:List.of("table:operate","account:manage")) {
            long p=j.queryForObject("SELECT id FROM admin_permission WHERE perm_code=?",Long.class,permission);
            j.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id(),tenant,role,p);
        }
        var login=ok(http("POST","/admin/login",null,Map.of("merchantNo","Q12R"+tenant,"username","audit12r","password",pw),null));
        assertFalse(login.path("token").asText().isBlank());
        var s=new Subject(new Actor(tenant,user,shop,member,login.path("token").asText()),role);
        event("Q12R_ACTOR_COMMITTED",authorization(s));return s;
    }

    static String exchange(Subject s)throws Exception {
        long t=id(),i=id();String no="Q12R"+i;var a=s.actor();var j=fresh();
        j.update("INSERT INTO coupon_template(id,merchant_id,name,type,face_value,valid_type,valid_days) VALUES(?,?,?,3,500,2,2)",t,a.tenant(),"Audit12R-exchange");
        j.update("INSERT INTO coupon_instance(id,merchant_id,template_id,coupon_no,member_id,status,obtained_at,expire_at) VALUES(?,?,?,?,?,0,'2026-11-30 12:00:00','2026-12-02 00:00:00')",i,a.tenant(),t,no,a.member());
        event("Q12R_COUPON_COMMITTED",Map.of("merchant",a.tenant(),"template",t,"instance",i,"couponNo",no,"type",3));return no;
    }

    static Map<String,Object> authorization(Subject s) {
        var a=s.actor();var j=fresh();
        return Map.of("user",j.queryForMap("SELECT id,merchant_id,is_super,status,scope_mode,token_version,authorization_version FROM admin_user WHERE id=? AND merchant_id=?",a.user(),a.tenant()),
            "permissions",j.queryForList("SELECT rp.id,rp.role_id,p.id perm_id,p.perm_code FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.merchant_id=? AND rp.role_id=? ORDER BY p.id",a.tenant(),s.role()));
    }

    static Map<String,Object> outcome(Subject s,String no) {
        var j=fresh();long tenant=s.actor().tenant();
        return Map.of("coupon",couponRead(no),"uses",uses(no),"authorization",authorization(s),
            "idempotentRecords",j.queryForList("SELECT id,idempotent_key,biz_type,merchant_id,result_json FROM idempotent_record WHERE merchant_id=? ORDER BY id",tenant),
            "idempotentCommits",j.queryForList("SELECT id,idempotent_key,biz_type,merchant_id,result_json FROM idempotent_commit WHERE merchant_id=? ORDER BY id",tenant));
    }

    static List<Map<String,Object>> waits(long blockerId) {
        return fresh().queryForList("SELECT w.REQUESTING_ENGINE_TRANSACTION_ID requesting_trx,w.BLOCKING_ENGINE_TRANSACTION_ID blocking_trx,r.THREAD_ID requesting_thread,b.THREAD_ID blocking_thread,t.PROCESSLIST_ID blocker_connection,r.OBJECT_SCHEMA,r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_TYPE,r.LOCK_MODE,r.LOCK_STATUS,r.LOCK_DATA,x.trx_state,x.trx_query,x.trx_isolation_level FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE=w.ENGINE AND r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE=w.ENGINE AND b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads t ON t.THREAD_ID=b.THREAD_ID JOIN information_schema.innodb_trx x ON x.trx_id=w.REQUESTING_ENGINE_TRANSACTION_ID WHERE r.OBJECT_SCHEMA=DATABASE() AND r.OBJECT_NAME='coupon_instance' AND t.PROCESSLIST_ID=?",blockerId);
    }

    static long connectionId(Connection c)throws Exception {
        try(var st=c.createStatement();var rs=st.executeQuery("SELECT CONNECTION_ID()")){assertTrue(rs.next());return rs.getLong(1);}
    }

    static void revoke(Subject s,String kind)throws Exception {
        var a=s.actor();
        event("Q12R_REVOCATION_INTENT",Map.of("kind",kind,"merchant",a.tenant(),"admin",a.user(),"role",s.role(),"method","controlled fixture JDBC transaction on exact owned current authorization rows; not public admin mutation API","before",authorization(s)));
        long writer;
        try(var c=OpeningProductionTestSupport.source().getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);c.setAutoCommit(false);writer=connectionId(c);
            try {
                // Match the existing authorization row order without calling or mocking the product mutation gate.
                try(var q=c.prepareStatement("SELECT id FROM merchant WHERE id=? FOR UPDATE")){q.setLong(1,a.tenant());try(var rs=q.executeQuery()){assertTrue(rs.next());}}
                try(var q=c.prepareStatement("SELECT id FROM admin_user WHERE merchant_id=? AND id=? AND status=1 FOR UPDATE")){q.setLong(1,a.tenant());q.setLong(2,a.user());try(var rs=q.executeQuery()){assertTrue(rs.next());}}
                if(kind.equals("ACCOUNT")) {
                    try(var q=c.prepareStatement("UPDATE admin_user SET status=0,token_version=token_version+1 WHERE merchant_id=? AND id=? AND status=1")){q.setLong(1,a.tenant());q.setLong(2,a.user());assertEquals(1,q.executeUpdate());}
                } else if(kind.equals("PERMISSION")) {
                    // Isolate live permission semantics: leave account status, scope and token version valid.
                    try(var q=c.prepareStatement("DELETE rp FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.merchant_id=? AND rp.role_id=? AND p.perm_code='table:operate'")){q.setLong(1,a.tenant());q.setLong(2,s.role());assertEquals(1,q.executeUpdate());}
                } else throw new IllegalArgumentException(kind);
                c.commit();
            } catch(Throwable e){c.rollback();throw e;}
        }
        var after=authorization(s);
        event("Q12R_REVOCATION_COMMITTED_FRESH_SQL",Map.of("kind",kind,"writerConnection",writer,"freshAuthorization",after));
        if(kind.equals("ACCOUNT")) {
            var u=fresh().queryForMap("SELECT status,token_version FROM admin_user WHERE merchant_id=? AND id=?",a.tenant(),a.user());
            assertEquals(0,((Number)u.get("status")).intValue());assertEquals(1,((Number)u.get("token_version")).intValue());
        } else {
            assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.merchant_id=? AND rp.role_id=? AND p.perm_code='table:operate'",Integer.class,a.tenant(),s.role()));
        }
    }

    static void scenario(boolean keyed,String revokeKind)throws Exception {
        var s=subject(revokeKind+"-"+(keyed?"keyed":"no-key"));var a=s.actor();String no=exchange(s);
        String key=keyed?"Q12R-key-"+no:null;
        var pool=Executors.newSingleThreadExecutor();
        try(var blocker=OpeningProductionTestSupport.source().getConnection()) {
            blocker.setAutoCommit(false);long blockerId=connectionId(blocker);
            try(var q=blocker.prepareStatement("SELECT id FROM coupon_instance WHERE merchant_id=? AND coupon_no=? FOR UPDATE")){q.setLong(1,a.tenant());q.setString(2,no);try(var rs=q.executeQuery()){assertTrue(rs.next());}}
            event("Q12R_BARRIER_HELD",Map.of("couponNo",no,"merchant",a.tenant(),"blockerConnection",blockerId,"keyed",keyed,"revokeKind",revokeKind));
            Future<JsonNode> pending=pool.submit(()->http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",no),key));
            var rows=List.<Map<String,Object>>of();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
            while(System.nanoTime()<deadline) {
                rows=waits(blockerId);if(!rows.isEmpty())break;
                if(pending.isDone())fail("HTTP completed before reaching the controlled coupon UPDATE wait");
                Thread.sleep(50);
            }
            event("Q12R_TARGET_UPDATE_WAITING",Map.of("couponNo",no,"keyed",keyed,"revokeKind",revokeKind,"waits",rows));
            assertEquals(1,rows.stream().map(r->r.get("requesting_trx")).distinct().count(),"Exactly this HTTP request must wait on this blocker connection");
            assertTrue(rows.stream().allMatch(r->String.valueOf(r.get("trx_query")).toUpperCase(Locale.ROOT).contains("UPDATE COUPON_INSTANCE")));
            assertEquals(0,((Number)couponRead(no).get(0).get("status")).intValue());assertTrue(uses(no).isEmpty());
            if(!revokeKind.equals("NONE"))revoke(s,revokeKind);
            var still=waits(blockerId);assertFalse(still.isEmpty());assertFalse(pending.isDone());
            event("Q12R_BEFORE_BARRIER_RELEASE",Map.of("couponNo",no,"revokeKind",revokeKind,"keyed",keyed,"authorization",authorization(s),"stillWaiting",still,"coupon",couponRead(no),"uses",uses(no)));
            blocker.rollback();event("Q12R_BARRIER_RELEASED",Map.of("couponNo",no,"blockerConnection",blockerId));
            var response=pending.get(20,TimeUnit.SECONDS);var after=outcome(s,no);
            event("Q12R_FINAL_FRESH_SQL",Map.of("couponNo",no,"keyed",keyed,"revokeKind",revokeKind,"response",response,"after",after));
            if(revokeKind.equals("NONE")) {
                ok(response);assertEquals(1,((Number)couponRead(no).get(0).get("status")).intValue());assertEquals(1,uses(no).size());
                event("Q12R_CONTROL_PASS",Map.of("couponNo",no,"keyed",keyed));
            } else {
                var subsequent=http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",no),keyed?key+"-subsequent":null);
                event("Q12R_POST_REVOCATION_NEW_REQUEST",Map.of("couponNo",no,"response",subsequent));
                assertEquals(revokeKind.equals("ACCOUNT")?2001:2003,subsequent.path("code").asInt(),"Persistent revocation must be effective for a fresh HTTP request");
                save("first-counterexample",Map.of("couponNo",no,"keyed",keyed,"kind",revokeKind,"expected","authorization revoked before coupon write: deny; status0, no usage, no success receipt","response",response,"after",after));
                assertAll("R-S01 revoked authority must not commit coupon assets after revocation committed",
                    ()->assertNotEquals(0,response.path("code").asInt(),"In-flight HTTP must reject revoked authority"),
                    ()->assertEquals(0,((Number)couponRead(no).get(0).get("status")).intValue(),"Coupon must remain unused"),
                    ()->assertTrue(uses(no).isEmpty(),"No coupon-use row may commit"),
                    ()->assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM idempotent_commit WHERE merchant_id=? AND biz_type='coupon:verify'",Integer.class,a.tenant()),"No success commit receipt"));
            }
        } finally {pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }

    @Test void sameBarrierValidControlsBothKeyModes()throws Exception {try(var app=boot()){scenario(false,"NONE");scenario(true,"NONE");}}
    @Test void accountRevokedWhileNoKeyRequestWaits()throws Exception {try(var app=boot()){scenario(false,"ACCOUNT");}}
    @Test void permissionRevokedWhileExplicitKeyRequestWaits()throws Exception {try(var app=boot()){scenario(true,"PERMISSION");}}
}
