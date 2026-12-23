package com.dining.saas;

import com.dining.saas.module.report.mapper.DailySettleMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Persistent minimal reporting ledgers, not a repeated payment/refund lifecycle.
 * Each expected amount is a fixed independent example; all consumers are production HTTP/MyBatis. */
class OptQaRepair02ReportingTest extends OptQaRepair02Support {
    static ConfigurableApplicationContext app;
    static Map<String,Object> protectedBefore;
    static OptQaPlatformHttpIntegrationTest.Platform platform;
    static final LocalDate DAY=LocalDate.now(ZoneId.of("Asia/Shanghai"));
    static final LocalDateTime AT=DAY.atStartOfDay().plusHours(1);
    record Book(long tenant,long shop,long member,Staff reader) {}
    @BeforeAll static void startApp()throws Exception {
        app=start(Map.of());protectedBefore=protectedFacts();save("protected-before",protectedBefore);
        platform=OptQaPlatformHttpIntegrationTest.platform(false,"merchant:view");
    }
    @AfterAll static void stop()throws Exception {
        try {if(protectedBefore!=null)preserved(protectedBefore);} finally {if(app!=null)app.close();event("REPAIR02_STOP",Map.of("httpPort",port,"retainedOwnFixtures",true));}
    }
    static Book book(String label)throws Exception {
        long m=id(),s=id(),u=id();var j=fresh();event("AD001_BOOK_INTENT",Map.of("label",label,"tenant",m,"shop",s,"member",u,"method","synthetic minimal durable ledger; no channel request"));
        j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",m,"OQ"+m,"Repair02 report "+label);
        j.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,1)",s,m,label);
        FixtureEntitlements.active(j,m);
        j.update("INSERT INTO member(id,merchant_id,openid,nickname,status,level) VALUES(?,?,?, ?,1,1)",u,m,"r02m"+u,label);
        j.update("INSERT INTO stored_account(id,merchant_id,member_id,balance,frozen_principal) VALUES(?,?,?,100000,0)",id(),m,u);
        j.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key,remark) VALUES(?,?,?,?,6,1,100000,0,100000,?,'Synthetic reporting opening balance')",id(),m,u,"R02OPEN"+u,"r02-opening-"+u);
        return new Book(m,s,u,staff(m,s,"report reader","overview:view","report:view"));
    }
    static String ledger(Book b,long shop,String label,int status,long amount,long wx,long cash,long stored,LocalDateTime paid,long refund,long refundWx,long refundCash,LocalDateTime refunded)throws Exception {
        long oid=id();String no="R02O"+oid,pno="R02P"+id(),rno="R02R"+id();var j=fresh();
        assertEquals(amount,wx+cash+stored);assertEquals(refund,refundWx+refundCash);
        event("AD001_LEDGER_INTENT",Map.of("tenant",b.tenant(),"shop",shop,"member",b.member(),"order",no,"payment",pno,"refund",rno,"label",label,"method","owned DML only; no real or simulated channel execution"));
        j.update("INSERT INTO `order`(id,merchant_id,shop_id,member_id,order_no,status,origin_amount,pay_amount,wxpay_amount,cash_amount,stored_principal_amount,paid_at,created_at,canceled_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",oid,b.tenant(),shop,b.member(),no,status,amount,amount,wx,cash,stored,paid,paid==null?AT.minusMinutes(10):paid,status==4?AT.minusMinutes(5):null);
        if(wx>0)j.update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,wx_transaction_id,notify_at) VALUES(?,?,?,?, 'REPAIR02-LEDGER','REPAIR02-LEDGER',?,1,?,?)",id(),b.tenant(),no,pno,wx,"R02TX"+oid,paid==null?AT:paid);
        for(long[] channel:List.of(new long[]{1,wx,refundWx},new long[]{5,cash,refundCash},new long[]{2,stored,0}))if(channel[1]>0)
            j.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,refunded_amount,status,paid_at) VALUES(?,?,?,?,?,?,?,?)",id(),b.tenant(),oid,channel[0],channel[1],status==4?0:channel[2],status==4?0:channel[2]==0?1:channel[2]==channel[1]?3:2,paid);
        if(refund>0)j.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,wxpay_amount,cash_amount,status,refunded_at,channel_status,channel_confirmed_at,actor_type,execution_phase,point_recovery_state,reason,created_at) VALUES(?,?,?,?,?,?,?,?,1,?,'SUCCESS',?,?,'COMPLETED','NOT_REQUIRED','Synthetic reporting ledger',?)",id(),b.tenant(),no,rno,pno,refund,refundWx,refundCash,refunded,refunded,status==4?"SYSTEM":"ADMIN",refunded);
        event("AD001_LEDGER_COMMITTED",Map.of("order",j.queryForMap("SELECT id,merchant_id,shop_id,member_id,order_no,status,pay_amount,wxpay_amount,cash_amount,stored_principal_amount,paid_at FROM `order` WHERE order_no=?",no),"refund",j.queryForList("SELECT refund_no,payment_no,refund_amount,wxpay_amount,cash_amount,status,refunded_at,actor_type FROM refund_order WHERE order_no=?",no),"payment",j.queryForList("SELECT payment_no,amount,status,notify_at FROM payment_order WHERE order_no=?",no)));return no;
    }
    static JsonNode overview(Staff s,Long shop,LocalDate day,int range,long net,long count)throws Exception {
        var data=ok(http("GET","/admin/report/overview?date="+day+"&trendDays=7&rangeDays="+range+(shop==null?"":"&shopId="+shop),s.token(),null,null));
        assertEquals(net,data.path("cards").path("payAmount").asLong(),data.toString());assertEquals(count,data.path("cards").path("orderCount").asLong(),data.toString());return data;
    }
    static void trend(JsonNode data,LocalDate day,long expected) {
        JsonNode found=null;for(var row:data.path("trend"))if(row.path("date").asText().equals(day.toString()))found=row;
        assertNotNull(found);assertEquals(expected,found.path("payAmount").asLong());
    }
    static void member(Staff s,Long shop,LocalDate day,long total,long net,long wx,long cash)throws Exception {
        var data=ok(http("GET","/admin/report/member?dateStart="+day+"&dateEnd="+day+(shop==null?"":"&shopId="+shop),s.token(),null,null));
        assertEquals(total,data.path("total").asLong(),data.toString());assertEquals(total,data.path("records").size());
        if(total==1) {var row=data.path("records").get(0);assertEquals(net,row.path("totalPayAmount").asLong());assertEquals(wx,row.path("totalWxpayAmount").asLong());assertEquals(cash,row.path("totalCashAmount").asLong());}
    }
    static JsonNode merchantStats(long tenant,long net)throws Exception {
        var data=ok(http("GET","/platform/merchant/"+tenant+"/stats",platform.token(),null,null));
        assertEquals(net,data.path("gmv30d").asLong(),data.toString());assertEquals(net,data.path("gmvTotal").asLong(),data.toString());return data;
    }
    static long global()throws Exception {return ok(http("GET","/platform/dashboard/stats",platform.token(),null,null)).path("gmv30d").asLong();}
    static void channelRefund(Book b,long expected)throws Exception {
        var scope=new ReportScope(b.tenant(),new ShopScope(ShopScope.Mode.SET,Set.of(b.shop()),0),b.reader().user(),0,TokenType.ADMIN);
        var stat=TenantContext.supplyWithTenant(b.tenant(),()->app.getBean(DailySettleMapper.class).refundStat(DAY.atStartOfDay(),DAY.plusDays(1).atStartOfDay(),scope));
        assertEquals(expected,stat.getRefundAmount());
        event("AD001_CHANNEL_REFUND_FACT_RETAINED",Map.of("tenant",b.tenant(),"shop",b.shop(),"date",DAY.toString(),"amount",stat.getRefundAmount(),"count",stat.getRefundCount(),"method","current application DailySettleMapper on TLS MySQL; read only"));
    }
    @Test void durableReportingConsumersAndCompletedUiObjectReadOnly()throws Exception {
        // The completed UI object is never replayed or modified; only a newly owned read-only identity is added.
        long oldTenant=9203845195003L,oldShop=9203845195004L;
        assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id=?",Integer.class,oldTenant));
        var oldReader=staff(oldTenant,oldShop,"REPAIR02 existing UI read only","overview:view","report:view");
        var oldOverview=overview(oldReader,oldShop,DAY,1,0,0);trend(oldOverview,DAY,0);member(oldReader,oldShop,DAY,0,0,0,0);merchantStats(oldTenant,0);
        channelRefund(new Book(oldTenant,oldShop,9203845195005L,oldReader),5000);
        assertEquals(protectedBefore,protectedFacts());
        event("AD001_EXISTING_UI_NEW_READ_PASS",Map.of("tenant",oldTenant,"shop",oldShop,"order","O122083826979532800","payment","P17963038526405492","refund","Rbb0de0aa38c0c3081164","net",0,"channelRefund",5000,"originalFactsUnchanged",true));

        long baseline=global();var pure=book("pure WX cancelled");
        String pureNo=ledger(pure,pure.shop(),"pure WX cancel late compensation",4,5000,5000,0,0,null,5000,5000,0,AT);
        trend(overview(pure.reader(),pure.shop(),DAY,1,0,0),DAY,0);member(pure.reader(),pure.shop(),DAY,0,0,0,0);merchantStats(pure.tenant(),0);channelRefund(pure,5000);assertEquals(baseline,global());

        var mix=book("mixed cancelled plus same member normal");var released=fresh().queryForMap("SELECT balance,frozen_principal FROM stored_account WHERE merchant_id=? AND member_id=?",mix.tenant(),mix.member());
        String mixedNo=ledger(mix,mix.shop(),"mixed 3000 stored released plus 5000 late WX",4,8000,5000,0,3000,null,5000,5000,0,AT);
        trend(overview(mix.reader(),mix.shop(),DAY,1,0,0),DAY,0);member(mix.reader(),mix.shop(),DAY,0,0,0,0);merchantStats(mix.tenant(),0);channelRefund(mix,5000);
        assertEquals(released,fresh().queryForMap("SELECT balance,frozen_principal FROM stored_account WHERE merchant_id=? AND member_id=?",mix.tenant(),mix.member()));
        ledger(mix,mix.shop(),"ordinary partial same member",5,10000,8000,2000,0,AT,2500,2000,500,AT.plusMinutes(5));
        trend(overview(mix.reader(),mix.shop(),DAY,1,7500,1),DAY,7500);member(mix.reader(),mix.shop(),DAY,1,7500,6000,1500);merchantStats(mix.tenant(),7500);channelRefund(mix,7500);assertEquals(baseline+7500,global());
        for(String no:List.of(pureNo,mixedNo)) {var row=fresh().queryForMap("SELECT status,paid_at FROM `order` WHERE order_no=?",no);assertEquals(4,number(row,"status"));assertNull(row.get("paid_at"));}
        event("AD001_CANCELLED_AND_PARTIAL_PASS",Map.of("pureOrder",pureNo,"mixedOrder",mixedNo,"sameMember",mix.member(),"net",7500,"memberWx",6000,"memberCash",1500,"releasedStoredUnchanged",true));

        var full=book("ordinary full refund");ledger(full,full.shop(),"ordinary full",6,10000,10000,0,0,AT,10000,10000,0,AT.plusMinutes(5));
        trend(overview(full.reader(),full.shop(),DAY,1,0,0),DAY,0);member(full.reader(),full.shop(),DAY,0,0,0,0);merchantStats(full.tenant(),0);channelRefund(full,10000);assertEquals(baseline+7500,global());

        var cross=book("ordinary cross day negative");ledger(cross,cross.shop(),"yesterday sale today full refund",6,5000,5000,0,0,AT.minusDays(1),5000,5000,0,AT);
        ledger(cross,cross.shop(),"today same member normal",1,2000,2000,0,0,AT,0,0,0,null);
        var negative=overview(cross.reader(),cross.shop(),DAY,1,-3000,1);trend(negative,DAY,-3000);trend(negative,DAY.minusDays(1),5000);
        overview(cross.reader(),cross.shop(),DAY.minusDays(1),1,5000,0);overview(cross.reader(),cross.shop(),DAY,7,2000,1);
        member(cross.reader(),cross.shop(),DAY,1,-3000,-3000,0);merchantStats(cross.tenant(),2000);channelRefund(cross,5000);assertEquals(baseline+9500,global());
        event("AD001_ORDINARY_FULL_AND_CROSS_DAY_PASS",Map.of("fullTenant",full.tenant(),"crossTenant",cross.tenant(),"todayNet",-3000,"yesterdayNet",5000,"sevenDayNet",2000));

        long second=id();fresh().update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'REPAIR02 second shop',1)",second,mix.tenant());
        ledger(mix,second,"second real shop normal",1,2000,2000,0,0,AT,0,0,0,null);
        var all=staff(mix.tenant(),mix.shop(),"report ALL","overview:view","report:view");fresh().update("UPDATE admin_user SET scope_mode='ALL' WHERE id=?",all.user());
        var setB=staff(mix.tenant(),second,"report second SET","overview:view","report:view");
        var none=staff(mix.tenant(),mix.shop(),"report NONE","overview:view","report:view");fresh().update("DELETE FROM admin_user_shop WHERE user_id=?",none.user());
        overview(all,null,DAY,1,9500,2);member(all,null,DAY,1,9500,8000,1500);
        overview(mix.reader(),null,DAY,1,7500,1);member(mix.reader(),null,DAY,1,7500,6000,1500);
        overview(setB,null,DAY,1,2000,1);member(setB,null,DAY,1,2000,2000,0);
        overview(none,null,DAY,1,0,0);member(none,null,DAY,0,0,0,0);
        assertEquals(2003,http("GET","/admin/report/overview?date="+DAY+"&shopId="+second,mix.reader().token(),null,null).path("code").asInt());
        assertEquals(2003,http("GET","/admin/report/overview?date="+DAY+"&shopId="+pure.shop(),all.token(),null,null).path("code").asInt());
        merchantStats(mix.tenant(),9500);assertEquals(baseline+11500,global());
        event("AD001_SCOPE_AND_GLOBAL_PASS",Map.of("tenant",mix.tenant(),"shops",List.of(mix.shop(),second),"all",9500,"setA",7500,"setB",2000,"none",0,"globalBefore",baseline,"globalAfter",baseline+11500,"foreignShopRefused",true));
    }
}
