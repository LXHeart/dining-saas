package com.dining.saas;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.member.service.GrowthService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.ConfigurableApplicationContext;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class Audit12CoreIntegrationMemberQuoteTest extends Audit12CoreIntegrationSupport {
    static String memberToken(ConfigurableApplicationContext app,Actor a,long member)throws Exception{
        event("IDENTITY_BOUNDARY",Map.of("member",member,"tenant",a.tenant(),"method","Controlled signed MEMBER token issued with real JwtUtil; real HTTP interceptor checks stored active member/tokenVersion/tenant; WeChat login not exercised"));
        return app.getBean(JwtUtil.class).generate(member,TokenType.MEMBER,a.tenant(),false,Set.of());
    }
    static long session(Actor a){long table=id(),session=id();var j=fresh();j.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status,session_id) VALUES(?,?,?, ?,?,1,?)",table,a.tenant(),a.shop(),"Q12", "Q12-qr-"+table,session);j.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,people_count) VALUES(?,?,?,?,?,1,1)",session,a.tenant(),a.shop(),table,"Q12"+session);j.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'MEMBER',?)",id(),a.tenant(),session,a.member());return session;}
    static Instant instant(String value){String s=value.replace(' ','T');try{return OffsetDateTime.parse(s).toInstant();}catch(Exception ignored){return LocalDateTime.parse(s).atZone(ZoneId.of("Asia/Shanghai")).toInstant();}}
    @Test void publicM14ConsumesSharedMoneyAndTimeCases()throws Exception{
        try(var app=boot()){
            var a=actor("M14","ALL");String token=memberToken(app,a,a.member());long sid=session(a);var j=fresh();JsonNode cases=JSON.readTree(Path.of("dining-saas/test-support/overall-audit-20261201/tests/fixtures/coupon-cases.json").toFile());
            for(JsonNode c:cases.path("discountCases")){
                TIME.value=Instant.parse("2026-12-01T04:00:00Z");Map<Long,Long> dishes=new HashMap<>(),categories=new HashMap<>();List<Object> items=new ArrayList<>();
                for(JsonNode line:c.path("lines")){
                    long did=id(),cat=categories.computeIfAbsent(line.path("categoryId").asLong(),k->id());dishes.put(line.path("dishId").asLong(),did);
                    j.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price,vip_price,status) VALUES(?,?,?,?,?,?,?,?,1)",did,a.tenant(),a.shop(),cat,"Audit12-"+c.path("id").asText(),line.path("combo").asBoolean()?2:1,line.path("unitPrice").asLong(),line.path("vipPrice").isNull()?null:line.path("vipPrice").asLong());
                    items.add(Map.of("dishId",did,"qty",line.path("qty").asInt(),"specIds",List.of()));
                }
                List<Long> scope=new ArrayList<>();for(JsonNode n:c.path("scopeIds"))scope.add(c.path("scopeType").asInt()==3?categories.get(n.asLong()):dishes.get(n.asLong()));
                String no=coupon(a,c.path("backendType").asInt(),"2026-12-02 00:00:00",false);long tid=j.queryForObject("SELECT template_id FROM coupon_instance WHERE coupon_no=?",Long.class,no);
                j.update("UPDATE coupon_template SET face_value=?,max_discount=?,threshold_amount=?,exclude_combo=?,scope_type=?,scope_ids_json=? WHERE id=?",c.path("faceValue").asLong(),c.path("maxDiscount").isNull()?null:c.path("maxDiscount").asLong(),c.path("thresholdAmount").asLong(),c.path("excludeCombo").asInt(),c.path("scopeType").asInt(),JSON.writeValueAsString(scope),tid);
                event("M14_CASE",Map.of("id",c.path("id").asText(),"expected",c,"couponNo",no));
                var result=http("POST","/mini/order/preview",token,Map.of("sessionNo","Q12"+sid,"items",items,"usePoint",0,"useStored",false,"couponNo",no),null);
                if(c.path("usable").asBoolean()){var data=ok(result);assertEquals(c.path("payAmount").asLong(),data.path("payAmount").asLong(),c.path("id").asText());}else assertEquals(3004,result.path("code").asInt(),c.path("id").asText()+result);
                assertEquals(0,((Number)couponRead(no).get(0).get("status")).intValue());assertTrue(uses(no).isEmpty());
            }
            long did=id();j.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status) VALUES(?,?,?,'Audit12-time',1,10000,1)",did,a.tenant(),a.shop());
            for(JsonNode c:cases.path("expiryCases")){
                if(c.path("expireAt").isNull()){event("M14_NOT_RUN",Map.of("case",c.path("id").asText(),"reason","current coupon_instance.expire_at NOT NULL; no DDL weakening"));continue;}
                TIME.value=instant(c.path("now").asText());String expiry=LocalDateTime.ofInstant(instant(c.path("expireAt").asText()),ZoneId.of("Asia/Shanghai")).toString();String no=coupon(a,1,expiry,false);
                event("M14_TIME_CASE",Map.of("case",c,"clockInstant",TIME.value.toString(),"storedShanghai",expiry,"couponNo",no));
                var result=http("POST","/mini/order/preview",token,Map.of("sessionNo","Q12"+sid,"items",List.of(Map.of("dishId",did,"qty",1)),"usePoint",0,"useStored",false,"couponNo",no),null);
                if(c.path("expired").asBoolean())assertEquals(3004,result.path("code").asInt(),c.toString());else assertEquals(8000,ok(result).path("payAmount").asLong());
                assertTrue(uses(no).isEmpty());
            }
            save("checkpoint-m14",Map.of("result","PASS","discountCases",12,"timeCases",7,"notRun","null expiry cannot persist under actual NOT NULL DDL; UI/native and WeChat identity exchange excluded"));
        }
    }
    @Test void actualPaymentConfirmationGrowthThenPublicReads()throws Exception{
        try(var app=boot()){
            var a=actor("growth","ALL");String token=memberToken(app,a,a.member());var j=fresh();
            j.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold) VALUES(?,?,1,'Audit12 bronze',0),(?,?,2,'Audit12 silver',100)",id(),a.tenant(),id(),a.tenant());
            j.update("INSERT INTO member_growth(id,merchant_id,member_id,growth_value,growth_total,level) VALUES(?,?,?,90,90,1)",id(),a.tenant(),a.member());
            long order=id();String no="Q12"+order;
            j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,discount_amount,wxpay_amount,pay_amount) VALUES(?,?,?,?,?,0,12000,2000,10000,10000)",order,a.tenant(),a.shop(),a.member(),no);
            j.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,status) VALUES(?,?,?,1,10000,0)",id(),a.tenant(),order);
            long old=id();j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,discount_amount,wxpay_amount,pay_amount,trading_snapshot_json) VALUES(?,?,?,?,?,3,10000,1500,8500,8500,'{\"audit12OriginalDiscountPercent\":85}')",old,a.tenant(),a.shop(),a.member(),"Q12"+old);
            var oldBefore=j.queryForMap("SELECT * FROM `order` WHERE id=?",old);event("GROWTH_BEFORE",Map.of("member",j.queryForMap("SELECT id,level FROM member WHERE id=?",a.member()),"growth",j.queryForMap("SELECT * FROM member_growth WHERE member_id=?",a.member()),"pendingOrder",no,"boundary","Controlled trusted payment confirmation, actual OrderService transactional proxy; no real WeChat payment"));
            TenantContext.runPerTenant(a.tenant(),()->app.getBean(OrderService.class).confirmPaid(no,"Q12-trusted-transaction"));
            assertEquals(1,j.queryForObject("SELECT level FROM member WHERE id=?",Integer.class,a.member()));assertEquals(2,j.queryForObject("SELECT level FROM member_growth WHERE member_id=?",Integer.class,a.member()));assertEquals(190,j.queryForObject("SELECT growth_total FROM member_growth WHERE member_id=?",Integer.class,a.member()));assertEquals(1,j.queryForObject("SELECT COUNT(*) FROM growth_flow WHERE member_id=? AND biz_no=?",Integer.class,a.member(),no));
            var profile=ok(http("GET","/mini/member/profile",token,null,null));var levels=ok(http("GET","/mini/member/levels",token,null,null));var admin=ok(http("GET","/admin/member/"+a.member()+"/assets",a.token(),null,null));assertEquals(2,profile.path("level").path("level").asInt());assertEquals("Audit12 silver",profile.path("level").path("name").asText());assertEquals(2,levels.path("currentLevel").asInt());assertEquals(2,admin.path("level").asInt());assertEquals(oldBefore,j.queryForMap("SELECT * FROM `order` WHERE id=?",old));
            event("GROWTH_AFTER_FRESH_SQL",Map.of("member",j.queryForMap("SELECT id,level FROM member WHERE id=?",a.member()),"growth",j.queryForMap("SELECT * FROM member_growth WHERE member_id=?",a.member()),"flows",j.queryForList("SELECT * FROM growth_flow WHERE member_id=?",a.member()),"payments",j.queryForList("SELECT * FROM order_payment WHERE order_id=?",order),"oldOrderUnchanged",oldBefore));
            for(int level:new int[]{-1,0,9}){
                long member=id();j.update("INSERT INTO member(id,merchant_id,openid,level,status) VALUES(?,?,?,1,1)",member,a.tenant(),"Q12-"+member);
                if(level>=0)j.update("INSERT INTO member_growth(id,merchant_id,member_id,growth_total,growth_value,level) VALUES(?,?,?,0,0,?)",id(),a.tenant(),member,level);
                String t=memberToken(app,a,member);var p=ok(http("GET","/mini/member/profile",t,null,null));var l=ok(http("GET","/mini/member/levels",t,null,null));assertEquals(level<0?1:level,p.path("level").path("level").asInt());assertEquals(level<0?1:level,l.path("currentLevel").asInt());if(level>=0)assertTrue(p.path("level").path("name").isNull());
            }
            TenantContext.runPerTenant(a.tenant(),()->app.getBean(GrowthService.class).refundForOrder(a.member(),"Q12-refund-"+no,100));
            assertEquals(1,ok(http("GET","/mini/member/profile",token,null,null)).path("level").path("level").asInt());assertEquals(1,ok(http("GET","/mini/member/levels",token,null,null)).path("currentLevel").asInt());assertEquals(oldBefore,j.queryForMap("SELECT * FROM `order` WHERE id=?",old));
            save("checkpoint-growth",Map.of("result","PASS","scope","trusted payment confirm transaction grows90to190, member.level1/growth.level2, M03/M06/admin new reads2; missing/0/no-config; trusted growth refund90/read1; historical order unchanged","notRun","full WeChat/refund orchestration and native UI; null growth.level disallowed by current DDL"));
        }
    }
}
