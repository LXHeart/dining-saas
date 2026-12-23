package com.dining.saas;

import com.dining.saas.module.marketing.mapper.CouponInstanceMapper;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class Audit12CoreSupplementCouponTest extends Audit12CoreSupplementSupport {
    static final long ATOMIC_TENANT=891201060001L;
    static final String ATOMIC_COUPON="S12-atomic-coupon",ATOMIC_KEY="S12-atomic-fixed";
    static List<Map<String,Object>> commits(long tenant,String key){return fresh().queryForList("SELECT id,merchant_id,biz_type,idempotent_key,request_hash,result_json FROM idempotent_commit WHERE merchant_id=? AND idempotent_key=?",tenant,"coupon:verify:"+tenant+":"+key);}
    @Test void legitimateSubjectsIsolateSameKeyThenAtomicPostwriteFailure()throws Exception{
        try(var app=boot()){
            var a=actor("same-key-A","ALL");var b=operator(a.tenant(),a.shop(),a.member(),"same-key-B","ALL");
            for(var actor:List.of(a,b)){String no=coupon(actor,3,"2026-12-02 12:00:00",false);ok(http("POST","/admin/coupon/verify",actor.token(),Map.of("couponNo",no),"S12-normal-"+actor.user()));assertEquals(1,uses(no).size());assertEquals(1,commits(actor.tenant(),"S12-normal-"+actor.user()).size());}
            String shared="S12-same-key-"+id(),aCoupon=coupon(a,3,"2026-12-02 12:00:00",false),bCoupon=coupon(b,3,"2026-12-02 12:00:00",false);
            var aBody=Map.of("couponNo",aCoupon);var bBody=Map.of("couponNo",bCoupon);var original=ok(http("POST","/admin/coupon/verify",a.token(),aBody,shared));var before=commits(a.tenant(),shared);
            var sameBody=http("POST","/admin/coupon/verify",b.token(),aBody,shared);assertEquals(1000,sameBody.path("code").asInt(),"Different valid subject cannot replay A result even with identical body");
            var otherBody=http("POST","/admin/coupon/verify",b.token(),bBody,shared);assertEquals(1000,otherBody.path("code").asInt());assertEquals(before,commits(a.tenant(),shared));assertEquals(0,((Number)couponRead(bCoupon).get(0).get("status")).intValue());assertTrue(uses(bCoupon).isEmpty());assertEquals(1,uses(aCoupon).size());
            assertEquals(original,ok(http("POST","/admin/coupon/verify",a.token(),aBody,shared)));ok(http("POST","/admin/coupon/verify",b.token(),bBody,"S12-B-own-"+id()));assertEquals(1,uses(bCoupon).size());
            event("AD006_SAME_KEY_NEW_READ",Map.of("tenant",a.tenant(),"a",a.user(),"b",b.user(),"aCoupon",couponRead(aCoupon),"bCoupon",couponRead(bCoupon),"sharedCommit",commits(a.tenant(),shared),"sameBodyRejected",sameBody,"otherBodyRejected",otherBody,"accountStates",fresh().queryForList("SELECT id,status,token_version FROM admin_user WHERE merchant_id=? ORDER BY id",a.tenant())));
            tenant(ATOMIC_TENANT,"atomic-postwrite");long shop=id(),member=id();fresh().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'S12 atomic',1)",shop,ATOMIC_TENANT);fresh().update("INSERT INTO member(id,merchant_id,openid,status) VALUES(?,?,?,1)",member,ATOMIC_TENANT,"S12-atomic-"+member);var faultActor=operator(ATOMIC_TENANT,shop,member,"atomic","ALL");
            String control=coupon(faultActor,3,"2026-12-02 12:00:00",false);ok(http("POST","/admin/coupon/verify",faultActor.token(),Map.of("couponNo",control),"S12-atomic-positive"));assertEquals(1,uses(control).size());assertEquals(1,commits(ATOMIC_TENANT,"S12-atomic-positive").size());
            String generated=coupon(faultActor,3,"2026-12-02 12:00:00",false);fresh().update("UPDATE coupon_instance SET coupon_no=? WHERE merchant_id=? AND coupon_no=?",ATOMIC_COUPON,ATOMIC_TENANT,generated);
            var response=http("POST","/admin/coupon/verify",faultActor.token(),Map.of("couponNo",ATOMIC_COUPON),ATOMIC_KEY);
            event("AD006_FAULT_NEW_READ",Map.of("response",response,"coupon",couponRead(ATOMIC_COUPON),"uses",uses(ATOMIC_COUPON),"commits",commits(ATOMIC_TENANT,ATOMIC_KEY),"actor",faultActor.user()));
            assertTrue(Audit12CoreSupplementProbe.SQL.toString().contains("S12_AD006_COMMIT_AFTER_COUPON"),"Must reach commit-record INSERT after real coupon update and use-record insert");assertEquals(5000,response.path("code").asInt());assertEquals(0,((Number)couponRead(ATOMIC_COUPON).get(0).get("status")).intValue());assertTrue(uses(ATOMIC_COUPON).isEmpty());assertTrue(commits(ATOMIC_TENANT,ATOMIC_KEY).isEmpty());assertEquals(0,fresh().queryForObject("SELECT COUNT(*) FROM idempotent_record WHERE merchant_id=? AND idempotent_key=? AND result_json IS NOT NULL",Integer.class,ATOMIC_TENANT,"coupon:verify:"+ATOMIC_TENANT+":"+ATOMIC_KEY));
            save("checkpoint-ad006-fault",Map.of("result","PASS","tenant",ATOMIC_TENANT,"actor",faultActor.user(),"coupon",ATOMIC_COUPON,"key",ATOMIC_KEY,"subjectIsolation","two active authorized operators, own-key controls and same-key same/different-body refusals; original actor replay retained"));
        }finally{ledger();}
    }
    @Test void atomicOriginalIntentAfterFaultRemoval()throws Exception{
        TENANTS.add(ATOMIC_TENANT);try(var app=boot()){
            var actor=fresh().queryForMap("SELECT id,status,token_version FROM admin_user WHERE merchant_id=?",ATOMIC_TENANT);long uid=((Number)actor.get("id")).longValue();assertEquals(1,((Number)actor.get("status")).intValue());assertEquals(0,((Number)actor.get("token_version")).intValue());
            String token=app.getBean(JwtUtil.class).generate(uid,TokenType.ADMIN,ATOMIC_TENANT,false,Set.of("table:operate","report:view","account:manage"));
            event("AD006_RECOVERY_IDENTITY_BOUNDARY",Map.of("actor",actor,"method","new valid signature for the same stored active operator and same unchanged version; actual interceptor/permissions retained; initial real login in fault run"));
            assertEquals(0,((Number)couponRead(ATOMIC_COUPON).get(0).get("status")).intValue());assertTrue(uses(ATOMIC_COUPON).isEmpty());assertTrue(commits(ATOMIC_TENANT,ATOMIC_KEY).isEmpty());
            var result=ok(http("POST","/admin/coupon/verify",token,Map.of("couponNo",ATOMIC_COUPON),ATOMIC_KEY));assertEquals(1,((Number)couponRead(ATOMIC_COUPON).get(0).get("status")).intValue());assertEquals(1,uses(ATOMIC_COUPON).size());assertEquals(1,commits(ATOMIC_TENANT,ATOMIC_KEY).size());
            assertEquals(result,ok(http("POST","/admin/coupon/verify",token,Map.of("couponNo",ATOMIC_COUPON),ATOMIC_KEY)));assertEquals(1,uses(ATOMIC_COUPON).size());
            event("AD006_RECOVERY_NEW_READ",Map.of("coupon",couponRead(ATOMIC_COUPON),"uses",uses(ATOMIC_COUPON),"commit",commits(ATOMIC_TENANT,ATOMIC_KEY)));save("checkpoint-ad006-recovery",Map.of("result","PASS","sameActor",uid,"sameKey",ATOMIC_KEY,"sameCoupon",ATOMIC_COUPON));
        }finally{ledger();}
    }
    @Test void fixedDeadlineReceiveIssueAndRealMapperBoundaries()throws Exception{
        try(var app=boot()){
            var a=actor("deadline","ALL");String member=app.getBean(JwtUtil.class).generate(a.member(),TokenType.MEMBER,a.tenant(),false,Set.of());
            for(String route:List.of("receive","issue"))for(int offset:new int[]{-1,0,1}){
                TIME.value=Instant.parse("2026-12-01T04:00:00Z").plusMillis(offset);
                long template=id();fresh().update("INSERT INTO coupon_template(id,merchant_id,name,type,valid_type,start_at,end_at,total_quantity) VALUES(?,?,'S12 fixed deadline',3,1,'2026-11-30 12:00:00','2026-12-01 12:00:00',10)",template,a.tenant());
                var response=route.equals("receive")?http("POST","/mini/coupon/receive/"+template,member,Map.of(),"S12-receive-"+template):http("POST","/admin/coupon/template/"+template+"/issue",a.token(),Map.of("memberIds",List.of(a.member())),"S12-issue-"+template);
                assertEquals(offset<0?0:3004,response.path("code").asInt(),route+offset+response);
                var rows=fresh().queryForList("SELECT id,coupon_no,member_id,status,obtained_at,expire_at FROM coupon_instance WHERE template_id=?",template);
                assertEquals(offset<0?1:0,rows.size());assertEquals(offset<0?1:0,fresh().queryForObject("SELECT issued_quantity FROM coupon_template WHERE id=?",Integer.class,template));
                if(offset<0)assertEquals(LocalDateTime.of(2026,12,1,12,0),rows.get(0).get("expire_at"));
                event("AD007_HTTP_NEW_READ",Map.of("route",route,"offsetMillis",offset,"template",template,"rows",rows,"response",response));
            }
            TIME.value=Instant.parse("2026-12-01T04:00:00Z");var mapper=app.getBean(CouponInstanceMapper.class);
            // Legal CAS control first. Each call hits the actual annotated mapper SQL.
            for(int offset:new int[]{-1,0,1}){
                String no=coupon(a,3,"2026-12-01 12:00:00",false);LocalDateTime used=LocalDateTime.of(2026,12,1,12,0).plusNanos(offset*1_000_000L);
                int changed=TenantContext.supplyWithTenant(a.tenant(),()->mapper.markUsed(no,"S12-cas",used));assertEquals(offset<0?1:0,changed);
                var rows=couponRead(no);assertEquals(offset<0?1:0,((Number)rows.get(0).get("status")).intValue());event("AD007_CAS_NEW_READ",Map.of("offsetMillis",offset,"changed",changed,"rows",rows));
            }
            // NOW(3) is fixed only on the held transaction connection, then reset before returning it.
            var tx=new TransactionTemplate(app.getBean(PlatformTransactionManager.class));var jdbc=new JdbcTemplate(app.getBean(DataSource.class));
            long epoch=Instant.parse("2026-12-01T04:00:00Z").getEpochSecond();
            List<String> expiryCases=new ArrayList<>();for(int offset:new int[]{1,0,-1}){long mid=id();fresh().update("INSERT INTO member(id,merchant_id,openid,status) VALUES(?,?,?,1)",mid,a.tenant(),"S12-exp-"+mid);String no=coupon(new Actor(a.tenant(),a.user(),a.shop(),mid,a.token()),3,LocalDateTime.of(2026,12,1,12,0).plusNanos(offset*1_000_000L).toString(),false);expiryCases.add(no);
                int changed=TenantContext.supplyWithTenant(a.tenant(),()->tx.execute(s->{jdbc.execute("SET timestamp="+epoch);try{assertEquals("2026-12-01 12:00:00.0",jdbc.queryForObject("SELECT NOW(3)",java.sql.Timestamp.class).toString());return mapper.expireOutdated(mid);}finally{jdbc.execute("SET timestamp=0");}}));
                assertEquals(offset<=0?1:0,changed);var rows=couponRead(no);assertEquals(offset<=0?2:0,((Number)rows.get(0).get("status")).intValue());event("AD007_EXPIRE_NEW_READ",Map.of("expiryOffsetMillis",offset,"changed",changed,"rows",rows));
            }
            save("checkpoint-ad007",Map.of("result","PASS","httpCases",6,"realMapperCases",6,"nullExpiry","N/A existing NOT NULL retained","scope","prod HTTP receive/issue; actual mapper CAS and expiry with Shanghai exact millisecond boundary"));
        }finally{ledger();}
    }
}
