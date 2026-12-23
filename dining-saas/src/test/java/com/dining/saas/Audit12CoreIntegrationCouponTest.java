package com.dining.saas;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class Audit12CoreIntegrationCouponTest extends Audit12CoreIntegrationSupport {
    @Test void legalExchangeAndTypeGuardThroughPublicHttp()throws Exception{
        try(var app=boot()){
            var a=actor("coupon-A","ALL");var b=actor("coupon-B","ALL");
            for(var actor:List.of(a,b)){
                String no=coupon(actor,3,"2026-12-02 00:00:00",false);var body=Map.of("couponNo",no);String key="Q12-key-"+id();
                var result=ok(http("POST","/admin/coupon/verify",actor.token(),body,key));
                assertEquals(no,result.path("couponNo").asText());assertEquals(3,result.path("type").asInt());assertEquals(1,result.path("status").asInt());
                assertEquals(1,((Number)couponRead(no).get(0).get("status")).intValue());assertEquals(1,uses(no).size());assertEquals(0,((Number)uses(no).get(0).get("discount_amount")).longValue());
                event("POSITIVE_FRESH_SQL",Map.of("coupon",couponRead(no),"uses",uses(no),"commit",fresh().queryForList("SELECT idempotent_key,biz_type,merchant_id,result_json FROM idempotent_commit WHERE merchant_id=? AND biz_type='coupon:verify'",actor.tenant())));
                assertEquals(result,ok(http("POST","/admin/coupon/verify",actor.token(),body,key)));
                var altered=new LinkedHashMap<String,Object>(body);altered.put("orderNo","Q12-nonexistent");
                assertEquals(1000,http("POST","/admin/coupon/verify",actor.token(),altered,key).path("code").asInt());
                assertEquals(3004,http("POST","/admin/coupon/verify",actor.token(),body,key+"-new").path("code").asInt());assertEquals(1,uses(no).size());
            }
            for(int type:List.of(1,2,3,3)){
                boolean missing=type==3;String no=coupon(a,type,"2026-12-02 00:00:00",missing);var before=couponRead(no);
                assertEquals(3004,http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",no),"Q12-reject-"+id()).path("code").asInt());
                assertEquals(before,couponRead(no));assertTrue(uses(no).isEmpty());event("REJECT_FRESH_SQL",Map.of("coupon",couponRead(no),"uses",uses(no)));
            }
            String foreign=coupon(b,3,"2026-12-02 00:00:00",false);var before=couponRead(foreign);
            assertEquals(3004,http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",foreign),null).path("code").asInt());assertEquals(before,couponRead(foreign));assertTrue(uses(foreign).isEmpty());
            String equal=coupon(a,3,"2026-12-01 12:00:00",false);before=couponRead(equal);
            assertEquals(3004,http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",equal),null).path("code").asInt());assertEquals(before,couponRead(equal));assertTrue(uses(equal).isEmpty());
            save("checkpoint-coupon",Map.of("result","PASS","scope","A/B legal role JWT public type3 write + new SQL; explicit same-key replay/change/new-key; type1/type2/missing/exact-expiry/cross-tenant no side effects","concurrency","NOT-RUN"));
        }
    }

    @Test void twoValidRequestsReachCouponRowLock()throws Exception{
        try(var app=boot()){
            var a=actor("coupon-race","ALL");
            for(boolean keyed:List.of(false,true)){
                String no=coupon(a,3,"2026-12-02 00:00:00",false);
                var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
                try(var blocker=com.dining.saas.module.merchant.service.OpeningProductionTestSupport.source().getConnection()){
                    blocker.setAutoCommit(false);
                    try(var st=blocker.prepareStatement("SELECT id FROM coupon_instance WHERE coupon_no=? FOR UPDATE")){st.setString(1,no);try(var rs=st.executeQuery()){assertTrue(rs.next());}}
                    var f1=pool.submit(()->http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",no),keyed?"Q12-race-A-"+no:null));
                    var f2=pool.submit(()->http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",no),keyed?"Q12-race-B-"+no:null));
                    List<Map<String,Object>> waits=List.of();long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
                    while(System.nanoTime()<deadline){
                        waits=fresh().queryForList("SELECT ENGINE_TRANSACTION_ID,THREAD_ID,OBJECT_SCHEMA,OBJECT_NAME,INDEX_NAME,LOCK_TYPE,LOCK_MODE,LOCK_STATUS,LOCK_DATA FROM performance_schema.data_locks WHERE OBJECT_SCHEMA=DATABASE() AND OBJECT_NAME='coupon_instance' AND LOCK_STATUS='WAITING'");
                        if(waits.stream().map(x->x.get("ENGINE_TRANSACTION_ID")).distinct().count()>=2)break;
                        Thread.sleep(50);
                    }
                    event("RACE_LOCKS_BEFORE_RELEASE",Map.of("couponNo",no,"keyed",keyed,"waits",waits,"transactions",fresh().queryForList("SELECT trx_id,trx_state,trx_query,trx_isolation_level FROM information_schema.innodb_trx WHERE trx_state='LOCK WAIT'")));
                    assertEquals(2,waits.stream().map(x->x.get("ENGINE_TRANSACTION_ID")).distinct().count(),"Both valid HTTP requests must reach coupon UPDATE row lock");
                    blocker.rollback();
                    var codes=new ArrayList<Integer>(List.of(f1.get(20,java.util.concurrent.TimeUnit.SECONDS).path("code").asInt(),f2.get(20,java.util.concurrent.TimeUnit.SECONDS).path("code").asInt()));Collections.sort(codes);assertEquals(List.of(0,3004),codes);
                    assertEquals(1,uses(no).size());assertEquals(1,((Number)couponRead(no).get(0).get("status")).intValue());
                    event("RACE_COMMITTED_FRESH_SQL",Map.of("couponNo",no,"keyed",keyed,"codes",codes,"coupon",couponRead(no),"uses",uses(no)));
                    if(!keyed)assertEquals(3004,http("POST","/admin/coupon/verify",a.token(),Map.of("couponNo",no),null).path("code").asInt());
                }finally{pool.shutdownNow();}
            }
            save("checkpoint-coupon-race",Map.of("result","PASS","scope","No-key CAS and separate explicit keys; two real transactions observed WAITING at coupon row then one committed use"));
        }
    }
}
