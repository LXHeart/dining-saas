package com.dining.saas;

import com.dining.saas.security.*;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** C3-B real HTTP and MySQL. Every fixture is local synthetic data with an explicit parent. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(ShopArchivePreviewTest.TimeConfig.class)
class ShopArchivePreviewTest {
    static final java.util.concurrent.atomic.AtomicLong FIXED_TIME=new java.util.concurrent.atomic.AtomicLong(-1);
    @org.springframework.boot.test.context.TestConfiguration static class TimeConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary java.time.Clock archiveClock(){return new java.time.Clock(){
            public java.time.ZoneId getZone(){return java.time.ZoneId.of("Asia/Shanghai");}
            public java.time.Clock withZone(java.time.ZoneId zone){return this;}
            public java.time.Instant instant(){long value=FIXED_TIME.get();return value<0?java.time.Instant.now():java.time.Instant.ofEpochMilli(value);}
        };}
    }
    static final long M=998461100,A=M+1,S=M+2,T=M+3,D=M+4,O=M+5,I=M+6,K=M+7,KI=M+8,P=M+9,R=M+10,N=M+11;
    @Autowired JdbcTemplate jdbc;@Autowired TestRestTemplate http;@Autowired JwtUtil jwt;
    @Autowired PlatformTransactionManager manager;
    @Autowired StaffOrderService staff;@Autowired TableService tables;@Autowired KitchenService kitchen;@Autowired RefundService refunds;
    @Autowired OrderService orders;
    @Autowired com.dining.saas.module.merchant.service.ShopResourceService resources;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    boolean owned;
    @BeforeEach void seed(){
        FIXED_TIME.set(-1);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='ARCHIVE_PREVIEW_TEST'",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'ARCHIVE_PREVIEW_TEST','归档预览合成测试',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,A);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'待核门店',1,0)",S,M);
        FixtureShopOpening.opened(jdbc,manager,M,S,M+80);
        FixtureShopCalendar.set(jdbc,manager,M,S,FixtureShopCalendar.allDay());UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){
        FIXED_TIME.set(-1);
        UserContext.clear();TenantContext.clear();if(!owned)return;
        jdbc.update("DELETE FROM order_payment WHERE id=? AND merchant_id=?",M+9999,M+9000);
        for(String t:List.of("idempotent_commit","idempotent_record","local_message","wxpay_notify_log","stored_flow","point_flow","growth_flow","stored_account","point_account","member_growth","member","refund_order_item","refund_order","order_payment","payment_order","kitchen_order_item","kitchen_order","order_sku_occupation","order_discount","order_item","order","dining_session_participant","dining_session","dining_table","combo_item","dish","resource_request","admin_operation_log","shop_opening_evidence","shop","admin_user_role","admin_user_shop","admin_user"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);
        FixtureShopCalendar.cleanup(jdbc,M);FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=? AND merchant_no='ARCHIVE_PREVIEW_TEST'",M);owned=false;
    }
    JsonNode preview(){var h=new HttpHeaders();h.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0));return http.exchange("/admin/shop/"+S+"/archive-preview",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();}
    JsonNode data(){var r=preview();assertEquals(0,r.path("code").asInt(),r.toString());return r.path("data");}
    void blocked(String kind){var d=data();assertFalse(d.path("canArchive").asBoolean(),d.toString());assertTrue(d.path("blockers").isArray());boolean found=false;for(var b:d.path("blockers"))if(b.path("kind").asText().equals(kind)){found=true;assertTrue(Set.of("BLOCKING","UNKNOWN").contains(b.path("status").asText()));assertTrue(b.path("count").isNull()||b.path("count").asLong()>0);}assertTrue(found,d.toString());}
    void terminalSession(){
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,'A1','archive-preview',0)",T,M,S);
        jdbc.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,total_amount,closed_at) VALUES(?,?,?,?,'ARCHIVE-S',2,100,NOW(3))",D,M,S,T);
    }
    void order(int status){terminalSession();jdbc.update("INSERT INTO `order`(id,merchant_id,shop_id,session_id,table_id,order_no,status,origin_amount,pay_amount,cash_amount,paid_at) VALUES(?,?,?,?,?,'O-ARCHIVE',?,100,100,100,NOW(3))",O,M,S,D,T,status);jdbc.update("INSERT INTO order_item(id,merchant_id,order_id,dish_id,dish_name_snapshot,qty,origin_amount,payable_amount,unit_price,status,is_combo,refund_qty,refunded_amount) VALUES(?,?,?,1,'合成菜',1,100,100,100,1,0,0,0)",I,M,O);}
    void cashPaidCompleted(){order(1);jdbc.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,status,paid_at) VALUES(?,?,?,5,100,1,NOW(3))",M+40,M,O);kitchen(2,2);}
    void kitchen(int status,int itemStatus){jdbc.update("INSERT INTO kitchen_order(id,merchant_id,shop_id,order_id,kitchen_no,session_id,table_no_snapshot,status,finished_at) VALUES(?,?,?,?,'K-ARCHIVE',?,'A1',?,NOW(3))",K,M,S,O,D,status);jdbc.update("INSERT INTO kitchen_order_item(id,merchant_id,kitchen_order_id,order_item_id,dish_id,dish_name,qty,refunded_qty,from_combo,status,finished_at) VALUES(?,?,?,?,1,'合成菜',1,0,0,?,NOW(3))",KI,M,K,I,itemStatus);}
    void payment(int status){jdbc.update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,pay_type,expire_at) VALUES(?,?,'O-ARCHIVE','P-ARCHIVE','local-mch','local-app',100,?,1,DATE_SUB(NOW(3),INTERVAL 1 DAY))",P,M,status);}
    void refund(int status,String phase,long wx){jdbc.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,wxpay_amount,cash_amount,status,execution_phase,plan_version) VALUES(?,?,'O-ARCHIVE','R-ARCHIVE','CASH-ARCHIVE',100,?,?,?, ?,1)",R,M,wx,100-wx,status,phase);}
    Map<String,Object> snapshot(){Map<String,Object> result=new TreeMap<>();for(String t:List.of("shop","shop_opening_evidence","merchant_subscription_revision","admin_user","merchant_entitlement_guard","resource_request","admin_operation_log","order","order_payment","payment_order","refund_order","kitchen_order","kitchen_order_item","dining_session","dining_table"))result.put(t,jdbc.queryForList("SELECT * FROM `"+t+"` WHERE merchant_id=? ORDER BY "+(t.equals("merchant_entitlement_guard")?"merchant_id":"id"),M));return result;}
    @Test void emptyTrustedShopCanArchiveWithoutAnyWrites(){var before=snapshot();var d=data();assertTrue(d.path("canArchive").asBoolean(),d.toString());assertEquals(Long.toString(S),d.path("shopId").asText());assertEquals("1",d.path("resourceVersion").asText());assertEquals(0,d.path("blockers").size());assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"ACTIVE_SESSION","UNSETTLED_ORDER","UNCONFIRMED_PAYMENT","UNFINISHED_FULFILLMENT","PENDING_REFUND","PENDING_COMPENSATION","UNKNOWN_BUSINESS_STATE"})
    void sevenKindsAreBasedOnActualRowsAndDoNotMutate(String kind){
        switch(kind){
            case "ACTIVE_SESSION"->{terminalSession();jdbc.update("UPDATE dining_session SET status=1,closed_at=NULL WHERE id=?",D);jdbc.update("UPDATE dining_table SET status=1,session_id=? WHERE id=?",D,T);}
            case "UNSETTLED_ORDER"->order(0);
            case "UNCONFIRMED_PAYMENT"->{order(0);payment(0);}
            case "UNFINISHED_FULFILLMENT"->{order(1);kitchen(1,1);}
            case "PENDING_REFUND"->{cashPaidCompleted();refund(0,"PREPARED",0);}
            case "PENDING_COMPENSATION"->{cashPaidCompleted();payment(2);jdbc.update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_token,notify_type,raw_body,decrypt_status,process_status,biz_order_no,payment_no,wx_transaction_id,verified_amount,exception_code) VALUES(?,?,'synthetic',1,'{}',1,2,'O-ARCHIVE','P-ARCHIVE','trusted-synthetic-tx',100,'LATE_PAYMENT_CONFLICT')",N,M);}
            case "UNKNOWN_BUSINESS_STATE"->{terminalSession();jdbc.update("UPDATE dining_session SET status=7 WHERE id=?",D);}
        }
        var before=snapshot();blocked(kind);assertEquals(before,snapshot());
    }
    @Test void paidStatusOneWithFinishedKitchenIsNotPermanentlyBlocked(){cashPaidCompleted();var d=data();assertTrue(d.path("canArchive").asBoolean(),d.toString());}
    @Test void historicalTableMayHaveBeenDeletedAfterSessionClosed(){cashPaidCompleted();jdbc.update("DELETE FROM dining_table WHERE id=?",T);assertTrue(data().path("canArchive").asBoolean());}
    @Test void historicalKitchenSessionMayReachCurrentSessionThroughMerge(){cashPaidCompleted();jdbc.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status,total_amount,closed_at) VALUES(?,?,?,?,'ARCHIVE-TARGET',2,100,NOW(3))",D+100,M,S,T);jdbc.update("UPDATE dining_session SET status=4,merged_to=? WHERE id=?",D+100,D);jdbc.update("UPDATE `order` SET session_id=? WHERE id=?",D+100,O);assertTrue(data().path("canArchive").asBoolean());}
    @ParameterizedTest @ValueSource(strings={"payment-expired","payment-closed","accepted-wx-refund","refund-failed","missing-kitchen","missing-item","cross-shop-ticket","broken-active-table","merge-cycle","invalid-amount","invalid-item-state"})
    void unknownOrUnfinishedEvidenceNeverBecomesEmpty(String fault){
        cashPaidCompleted();
        switch(fault){
            case "payment-expired"->payment(0);
            case "payment-closed"->payment(2);
            case "accepted-wx-refund"->{refund(1,"COMPLETED",100);jdbc.update("UPDATE refund_order SET wx_refund_id='accepted-only',refunded_at=NOW(3) WHERE id=?",R);}
            case "refund-failed"->refund(2,"FAILED",0);
            case "missing-kitchen"->{jdbc.update("DELETE FROM kitchen_order_item WHERE id=?",KI);jdbc.update("DELETE FROM kitchen_order WHERE id=?",K);}
            case "missing-item"->jdbc.update("DELETE FROM kitchen_order_item WHERE id=?",KI);
            case "cross-shop-ticket"->jdbc.update("UPDATE kitchen_order SET shop_id=? WHERE id=?",S+900,K);
            case "broken-active-table"->jdbc.update("UPDATE dining_session SET status=1,closed_at=NULL WHERE id=?",D);
            case "merge-cycle"->jdbc.update("UPDATE dining_session SET status=4,merged_to=? WHERE id=?",D,D);
            case "invalid-amount"->jdbc.update("UPDATE `order` SET pay_amount=-1 WHERE id=?",O);
            case "invalid-item-state"->jdbc.update("UPDATE kitchen_order_item SET status=7 WHERE id=?",KI);
        }
        assertFalse(data().path("canArchive").asBoolean(),fault);
    }
    @Test void targetSourceUnverifiedAndArchivedCannotGetApproval(){jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);blocked("UNKNOWN_BUSINESS_STATE");}
    @Test void otherUnknownShopDoesNotBlockCleanTarget(){jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'其他来源未核',1,1)",S+500,M);assertTrue(data().path("canArchive").asBoolean());}
    @Test void endedServiceStillAllowsSafePreview(){jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);assertTrue(data().path("canArchive").asBoolean());}

    record RealOrder(String no,long id,long ticket,String session){}
    RealOrder realPaid(boolean combo){
        FixtureActors.admin(jdbc,M,A);
        jdbc.update("UPDATE shop SET business_status=1 WHERE id=?",S);
        for(long id:List.of(T,T+100,T+101))jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,?,?,0)",id,M,S,"T"+id,"archive-real-"+id);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'实际流程菜',?,100,1,0)",M+50,M,S,combo?2:1);
        if(combo){
            for(long id:List.of(M+51,M+52))jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'套餐子菜',1,0,1,0)",id,M,S);
            jdbc.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty,replaceable,sort) VALUES(?,?,?,?,2,0,0),(?,?,?,?,1,0,1)",M+53,M,M+50,M+51,M+54,M,M+50,M+52);
        }
        String session=tables.open(new TableService.OpenRequest(T,2)).sessionNo();
        String no=staff.create(new StaffOrderService.CreateRequest(session,List.of(new StaffOrderService.StaffLine(M+50,null,2)),"归档真实闭环")).orderNo();
        staff.settle(new StaffOrderService.SettleRequest(no,List.of(new StaffOrderService.SettlePayment(5,200L)),null));
        long id=jdbc.queryForObject("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?",Long.class,M,no);
        long ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=? AND order_id=?",Long.class,M,id);
        kitchen.accept(ticket);
        for(long line:jdbc.queryForList("SELECT id FROM kitchen_order_item WHERE merchant_id=? AND kitchen_order_id=?",Long.class,M,ticket))kitchen.finishItem(line);
        kitchen.finishOrder(ticket);tables.close(new TableService.CloseRequest(T));
        return new RealOrder(no,id,ticket,session);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void actualCashSaleKitchenAndClearTableAreClean(boolean combo){var sale=realPaid(combo);assertEquals(1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,sale.id()));var result=data();assertTrue(result.path("canArchive").asBoolean(),result.toString());}
    @ParameterizedTest @ValueSource(strings={"prepared","handover","cancel","cancel-handover","amount","items","full","kitchen"})
    void actualCashRefundPlansRemainBlockingUntilClosed(String mode){
        var sale=realPaid(false);FixtureActors.admin(jdbc,M,A);
        long item=jdbc.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,sale.id());
        var plan=mode.equals("kitchen")?refunds.prepareKitchenPlan(jdbc.queryForObject("SELECT id FROM kitchen_order_item WHERE kitchen_order_id=?",Long.class,sale.ticket()),1,"归档厨房退菜","real-kitchen"):
                refunds.preparePlan(new RefundService.RefundRequest(sale.no(),mode.equals("items")?List.of(new RefundService.RefundLine(item,1)):null,"归档退款",Set.of("full","items").contains(mode)?null:50L),"real-refund");
        if(mode.equals("prepared")){blocked("PENDING_REFUND");return;}
        if(!mode.equals("cancel"))refunds.startPlan(plan.refundNo(),1);
        if(mode.equals("handover")){blocked("PENDING_REFUND");return;}
        if(mode.startsWith("cancel"))refunds.cancelPlan(plan.refundNo(),1,mode.equals("cancel-handover"));
        else assertEquals("COMPLETED",refunds.confirmPlan(plan.refundNo(),1,plan.cashAmount(),true).executionPhase());
        var result=data();assertTrue(result.path("canArchive").asBoolean(),mode+" "+result);
    }
    @Test void completedComboMissingAChildIsUnknown(){realPaid(true);jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id=? AND dish_id=?",M,M+52);blocked("UNKNOWN_BUSINESS_STATE");}
    @ParameterizedTest @ValueSource(strings={"stored-point","cash-reward"})
    void actualMemberRefundUsesOriginalAssetFlows(String channel){
        FixtureActors.admin(jdbc,M,A);jdbc.update("UPDATE shop SET business_status=1 WHERE id=?",S);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,status) VALUES(?,?,'archive-member',1)",M+60,M);
        jdbc.update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,status) VALUES(?,?,?,?,100,1)",M+61,M,M+60,60);
        jdbc.update("INSERT INTO point_account(id,merchant_id,member_id,balance) VALUES(?,?,?,100)",M+62,M,M+60);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,'ASSET','archive-asset',0)",T,M,S);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'会员菜',1,200,1,0)",M+50,M,S);
        String session=tables.open(new TableService.OpenRequest(T,1)).sessionNo();
        String no;long id;
        if(channel.equals("stored-point")){
            long sid=jdbc.queryForObject("SELECT id FROM dining_session WHERE merchant_id=? AND session_no=?",Long.class,M,session);
            var order=orders.create(OrderService.CreateRequest.forStaff(S,T,sid,M+60,List.of(new OrderService.Line(M+50,1)),40,true,"资产核账"));
            no=order.getOrderNo();id=order.getId();assertEquals(0,order.getWxpayAmount());
        }else{
            no=staff.create(new StaffOrderService.CreateRequest(session,List.of(new StaffOrderService.StaffLine(M+50,null,1)),"会员现金")).orderNo();
            staff.settle(new StaffOrderService.SettleRequest(no,List.of(new StaffOrderService.SettlePayment(5,200L)),M+60));
            id=jdbc.queryForObject("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?",Long.class,M,no);
        }
        long ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=? AND order_id=?",Long.class,M,id);
        kitchen.accept(ticket);for(long line:jdbc.queryForList("SELECT id FROM kitchen_order_item WHERE kitchen_order_id=?",Long.class,ticket))kitchen.finishItem(line);kitchen.finishOrder(ticket);tables.close(new TableService.CloseRequest(T));
        var plan=refunds.preparePlan(new RefundService.RefundRequest(no,null,"资产退回",null),"asset-refund");
        if(plan.cashAmount()>0)refunds.startPlan(plan.refundNo(),1);
        assertEquals("COMPLETED",refunds.confirmPlan(plan.refundNo(),1,plan.cashAmount(),plan.cashAmount()>0).executionPhase());
        var result=data();assertTrue(result.path("canArchive").asBoolean(),channel+" "+result);
        if(channel.equals("stored-point")){assertEquals(60,jdbc.queryForObject("SELECT balance FROM stored_account WHERE merchant_id=?",Long.class,M));assertEquals(100,jdbc.queryForObject("SELECT balance FROM point_account WHERE merchant_id=?",Long.class,M));}
        else assertEquals(0,jdbc.queryForObject("SELECT balance FROM point_account WHERE merchant_id=?",Long.class,M)-100);
    }
    @ParameterizedTest @ValueSource(strings={"intent-hash","audit-missing","completion-amount","cash-confirmation","channel-back","line-back"})
    void damagedCompletedRefundNeverLooksClean(String fault){
        var sale=realPaid(false);FixtureActors.admin(jdbc,M,A);
        long line=jdbc.queryForObject("SELECT id FROM order_item WHERE order_id=?",Long.class,sale.id());
        var plan=refunds.preparePlan(new RefundService.RefundRequest(sale.no(),List.of(new RefundService.RefundLine(line,1)),"真实退款",null),"damaged");
        refunds.startPlan(plan.refundNo(),1);refunds.confirmPlan(plan.refundNo(),1,100L,true);
        assertTrue(data().path("canArchive").asBoolean());
        switch(fault){
            case "intent-hash"->jdbc.update("UPDATE refund_order SET request_hash=REPEAT('0',64) WHERE merchant_id=?",M);
            case "audit-missing"->jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id=? AND action='refund_plan_prepared'",M);
            case "completion-amount"->jdbc.update("UPDATE refund_order SET completion_result=JSON_SET(completion_result,'$.refundAmount',999) WHERE merchant_id=?",M);
            case "cash-confirmation"->jdbc.update("UPDATE refund_order SET confirmed_cash_amount=99 WHERE merchant_id=?",M);
            case "channel-back"->jdbc.update("UPDATE order_payment SET refunded_amount=0 WHERE merchant_id=?",M);
            case "line-back"->jdbc.update("UPDATE order_item SET refund_qty=0 WHERE merchant_id=?",M);
        }blocked("UNKNOWN_BUSINESS_STATE");
    }
    @Test void foreignTenantChildCannotHideBehindTenantFilter(){cashPaidCompleted();jdbc.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,status) VALUES(?,?,?,1,100,0)",M+9999,M+9000,O);var d=data();assertFalse(d.path("canArchive").asBoolean());assertFalse(d.toString().contains(Long.toString(M+9000)));}
    @Test void factLimitReturnsUnknownInsteadOfAcceptingTruncatedRows(){
        var rows=new ArrayList<Object[]>();for(int x=0;x<20001;x++)rows.add(new Object[]{M+100000+x,M,S,"L"+x,"archive-limit-"+x});
        jdbc.batchUpdate("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,?,?,0)",rows);
        var d=data();assertFalse(d.path("canArchive").asBoolean());assertEquals("UNKNOWN",d.path("blockers").get(0).path("status").asText());assertTrue(d.path("blockers").get(0).path("count").isNull());
        reject(3013,()->archive("over-parent-limit",1));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(ints={19999,20000,20001})
    void boundedHistoricalParentsAtAndAcrossLimitKeepRealHttpAtomic(int count){
        var rows=new ArrayList<Object[]>();for(int x=0;x<count;x++)rows.add(new Object[]{M+100000+x,M,S,"C"+x,"archive-capacity-"+x});
        jdbc.batchUpdate("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,?,?,0)",rows);
        var before=snapshot();long previewStarted=System.nanoTime();var preview=data();long previewMs=(System.nanoTime()-previewStarted)/1000000;
        assertEquals(count<=20000,preview.path("canArchive").asBoolean(),preview.toString());
        var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0));
        var body=Map.of("contractVersion",2,"requestId","capacity-original","expectedVersion","1","reason","本地边界验证");
        long archiveStarted=System.nanoTime();var response=http.exchange("/admin/shop/"+S+"/archive",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();long archiveMs=(System.nanoTime()-archiveStarted)/1000000;
        System.out.println("C3 capacity local parents="+count+" previewMs="+previewMs+" archiveMs="+archiveMs+" code="+response.path("code").asInt());
        if(count>20000){
            assertEquals(3013,response.path("code").asInt());assertEquals(before,snapshot());
            assertTrue(preview.path("blockers").get(0).path("count").isNull());
        }else{
            assertEquals(0,response.path("code").asInt(),response.toString());assertEquals("ARCHIVED",response.path("data").path("lifecycle").asText());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
            assertEquals(2,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,S));
            assertEquals(before.get("dining_table"),snapshot().get("dining_table"));
            var done=snapshot();var replay=http.exchange("/admin/shop/"+S+"/archive",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();
            assertEquals(0,replay.path("code").asInt());assertTrue(replay.path("data").path("replayed").asBoolean());assertEquals(done,snapshot());
        }
    }
    @Test void localPushFailureDoesNotReopenCompletedKitchen(){realPaid(false);jdbc.update("UPDATE local_message SET status=3 WHERE merchant_id=?",M);var d=data();assertTrue(d.path("canArchive").asBoolean(),d.toString());}
    com.dining.saas.module.merchant.dto.ShopResourceInput intent(String op,String key,long version){return com.dining.saas.module.merchant.dto.ShopResourceInput.parse("{\"contractVersion\":2,\"requestId\":\""+key+"\",\"expectedVersion\":\""+version+"\",\"reason\":\"本地生命周期验证\"}",op,key);}
    JsonNode archive(String key,long version){FixtureActors.admin(jdbc,M,A);return resources.archive(S,intent("ARCHIVE",key,version));}
    JsonNode restore(String key,long version){FixtureActors.admin(jdbc,M,A);return resources.restore(S,intent("RESTORE",key,version));}
    void quota(int limit)throws Exception{
        var root=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE merchant_id=?",String.class,M));
        ((com.fasterxml.jackson.databind.node.ObjectNode)root.path("quotas").get(0)).put("mode","LIMITED").put("limit",limit);
        var encoded=new com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec().encode(root.toString());
        jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE merchant_id=?",encoded.json(),encoded.hash(),M);
    }
    void reject(int code,Runnable work){assertEquals(code,assertThrows(com.dining.saas.common.BizException.class,work::run).getCode());}
    @Test void archiveAndRestorePreserveOriginalSourceAndEachUseOneReceipt()throws Exception{
        quota(1);var source=jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference FROM shop WHERE id=?",S);
        jdbc.update("UPDATE shop SET business_status=1 WHERE id=?",S);
        var archived=archive("close",1);assertEquals("ARCHIVED",archived.path("lifecycle").asText());assertEquals(0,archived.path("quota").path("used").asLong());assertEquals("2",archived.path("resourceVersion").asText());assertEquals("2",archived.path("entitlementVersion").asText());
        assertTrue(archive("close",1).path("replayed").asBoolean());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
        var restored=restore("reopen",2);assertEquals("OPENED",restored.path("lifecycle").asText());assertEquals(1,restored.path("quota").path("used").asLong());assertEquals(0,restored.path("businessStatus").asInt());assertTrue(restored.path("archivedAt").isNull());
        assertEquals(source,jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference FROM shop WHERE id=?",S));
        assertTrue(restore("reopen",2).path("replayed").asBoolean());assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND module='SHOP_RESOURCE'",Integer.class,M));
        for(String operation:List.of("ARCHIVE","RESTORE")){
            var audit=json.readTree(jdbc.queryForObject("SELECT after_json FROM admin_operation_log WHERE merchant_id=? AND module='SHOP_RESOURCE' AND action=?",String.class,M,operation));
            assertEquals(operation.equals("ARCHIVE")?"OPENED":"ARCHIVED",audit.path("previousLifecycle").asText());
            assertEquals(operation.equals("ARCHIVE")?"ARCHIVED":"OPENED",audit.path("lifecycle").asText());
            assertEquals(operation.equals("ARCHIVE")?"1":"2",audit.path("previousEntitlementVersion").asText());
            assertEquals(operation.equals("ARCHIVE")?"2":"3",audit.path("entitlementVersion").asText());
            assertEquals(1,audit.path("previousStatus").asInt());assertEquals(0,audit.path("businessStatus").asInt());
            assertEquals(operation.equals("ARCHIVE")?1:0,audit.path("previousBusinessStatus").asInt());
        }
        assertEquals(3,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Long.class,M));
        assertTrue(archive("close",1).path("replayed").asBoolean(),"historical success precedes current CAS/lifecycle");
    }
    @ParameterizedTest @ValueSource(strings={"ENDED","UNCONFIGURED","UNKNOWN_OTHER"})
    void safetyArchiveDoesNotRequireNewSalesOrWholeTenantQuota(String mode){
        if(mode.equals("ENDED"))jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);
        if(mode.equals("UNCONFIGURED"))jdbc.update("UPDATE merchant_entitlement_guard SET current_subscription_id=NULL WHERE merchant_id=?",M);
        if(mode.equals("UNKNOWN_OTHER"))jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'未核其他店',1,0)",S+500,M);
        var archived=archive("safe-close",1);assertEquals("ARCHIVED",archived.path("lifecycle").asText());
        if(mode.equals("UNKNOWN_OTHER")){assertTrue(archived.path("quota").path("used").isNull());assertEquals("UNAVAILABLE",archived.path("quota").path("countingStatus").asText());}
        reject(mode.equals("ENDED")?3011:3013,()->restore("blocked-restore",2));
    }
    @Test void noFreeQuotaCannotRestoreAndDisabledShopStaysDisabled()throws Exception{
        quota(1);jdbc.update("UPDATE shop SET status=0 WHERE id=?",S);archive("disabled-close",1);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'另一可信店',1,0)",S+500,M);FixtureShopOpening.opened(jdbc,manager,M,S+500,M+81);
        reject(3012,()->restore("no-room",2));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
        quota(2);var result=restore("has-room",2);assertEquals(0,result.path("status").asInt());assertEquals(0,result.path("businessStatus").asInt());
    }
    @Test void previewCannotAuthorizeArchiveAfterNewRefundAtSameShopVersion(){
        var sale=realPaid(false);assertTrue(data().path("canArchive").asBoolean());FixtureActors.admin(jdbc,M,A);
        refunds.preparePlan(new RefundService.RefundRequest(sale.no(),null,"后来退款",50L),"after-preview");
        assertEquals(1,jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,S));reject(3013,()->archive("stale-preview",1));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
    }
    @Test void finishedCashOrderCanArchiveAndAcceptOriginalAftercare(){var sale=realPaid(false);archive("finished",1);FixtureActors.admin(jdbc,M,A);var p=refunds.preparePlan(new RefundService.RefundRequest(sale.no(),null,"归档后售后",50L),"after-archive");refunds.startPlan(p.refundNo(),1);assertEquals("COMPLETED",refunds.confirmPlan(p.refundNo(),1,50L,true).executionPhase());assertEquals("ARCHIVED",resources.detail(S).lifecycle());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));}
    @ParameterizedTest @ValueSource(strings={"guard","shop","source","new-business"})
    void finalRecheckRollsBackWholeArchive(String fault){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var tx=new org.springframework.transaction.support.TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        reject(3013,()->tx.execute(t->{resources.archive(S,intent("ARCHIVE","atomic",1));switch(fault){
            case "guard"->jdbc.update("UPDATE merchant_entitlement_guard SET version=version+1 WHERE merchant_id=?",M);
            case "shop"->jdbc.update("UPDATE shop SET business_status=1 WHERE id=?",S);
            case "source"->jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);
            case "new-business"->terminalSession();
        }return null;}));assertEquals(before,snapshot());
    }
    @Test void staleVersionAndDifferentKeyRepeatedLifecycleRejectBeforeMutation(){archive("first",1);var before=snapshot();reject(3014,()->archive("stale",1));reject(3014,()->archive("duplicate",2));reject(3014,()->resources.archive(S,intent("ARCHIVE","first",2)));assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"clock","quota","source","guard","shop","actor-status","actor-claim","scope"})
    void finalRestoreRecheckRollsBackEveryPersistedPart(String fault)throws Exception{
        quota(1);archive("original-archive",1);var before=snapshot();FixtureActors.admin(jdbc,M,A);
        var tx=new org.springframework.transaction.support.TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThrows(com.dining.saas.common.BizException.class,()->tx.execute(t->{
            resources.restore(S,intent("RESTORE","restore-fault",2));
            switch(fault){
                case "clock"->FIXED_TIME.set(FixtureEntitlements.END+1);
                case "quota"->{try{quota(0);}catch(Exception e){throw new IllegalStateException(e);}}
                case "source"->jdbc.update("UPDATE shop_opening_evidence SET status='REVOKED' WHERE merchant_id=?",M);
                case "guard"->jdbc.update("UPDATE merchant_entitlement_guard SET version=version+1 WHERE merchant_id=?",M);
                case "shop"->jdbc.update("UPDATE shop SET business_status=1 WHERE id=?",S);
                case "actor-status"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);
                case "actor-claim"->UserContext.get().setUserId(A+1);
                case "scope"->jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
            }return null;
        }));FIXED_TIME.set(-1);assertEquals(before,snapshot());
    }
    void assertOwnedFaultClone(){
        assertEquals(3418,jdbc.queryForObject("SELECT @@port",Integer.class));
        assertEquals("/tmp/y2-DEV-SAAS-20261108-01/mysql-data/",jdbc.queryForObject("SELECT @@datadir",String.class));
        assertTrue(Set.of("dining_saas_quota_c1_fix002","dining_saas_opening_b1b001").contains(jdbc.queryForObject("SELECT DATABASE()",String.class)),"Fault injection is owned clone-only");
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"ARCHIVE,resource_request","ARCHIVE,admin_operation_log","RESTORE,resource_request","RESTORE,admin_operation_log"})
    void receiptAndAuditSqlFailuresRollBackLifecycle(String operation,String table)throws Exception{
        assertOwnedFaultClone();
        if(operation.equals("RESTORE")){quota(1);archive("fault-baseline",1);}
        var before=snapshot();String trigger=table.equals("resource_request")?"test_archive_receipt_c3":"test_archive_audit_c3";
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND trigger_name=?",Integer.class,trigger),"Owned root installs narrow clone-only triggers before this run");
        String key="fault-atomic-"+table;
        assertThrows(org.springframework.dao.DataAccessException.class,()->{if(operation.equals("ARCHIVE"))archive(key,1);else restore(key,2);});
        assertEquals(before,snapshot());
    }
    @Test void missingFactTableIsSystemFailureAndNeverAnEmptyPreview(){
        assertOwnedFaultClone();
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='test_archive_notice_hidden_c3'",Integer.class));
        var before=snapshot();
        jdbc.execute("RENAME TABLE wxpay_notify_log TO test_archive_notice_hidden_c3");
        try{assertEquals(5000,preview().path("code").asInt());assertThrows(org.springframework.dao.DataAccessException.class,()->archive("missing-facts",1));}
        finally{jdbc.execute("RENAME TABLE test_archive_notice_hidden_c3 TO wxpay_notify_log");}
        assertEquals(before,snapshot());assertTrue(data().path("canArchive").asBoolean());
    }
    @ParameterizedTest @ValueSource(strings={"resource","guard"})
    void versionOverflowRejectsWithoutAnyWrite(String part){
        if(part.equals("resource"))jdbc.update("UPDATE shop SET resource_version=? WHERE id=?",Long.MAX_VALUE,S);
        else jdbc.update("UPDATE merchant_entitlement_guard SET version=? WHERE merchant_id=?",Long.MAX_VALUE,M);
        var before=snapshot();reject(part.equals("resource")?3014:3013,()->archive("overflow",part.equals("resource")?Long.MAX_VALUE:1));assertEquals(before,snapshot());
    }
    @Test void historicalLifecycleReceiptPrecedesLaterServiceRestriction()throws Exception{
        quota(1);var archived=archive("history-archive",1);var restored=restore("history-restore",2);
        jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);var before=snapshot();
        assertEquals(archived.path("completedAt"),archive("history-archive",1).path("completedAt"));
        assertEquals(restored.path("completedAt"),restore("history-restore",2).path("completedAt"));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"SET","NONE","permission","foreign","absent"})
    void archiveRequiresLiveAllManagementAndExactTenantParent(String denial){
        FixtureActors.admin(jdbc,M,A);long target=S;
        if(Set.of("SET","NONE").contains(denial))jdbc.update("UPDATE admin_user SET scope_mode=? WHERE id=?",denial,A);
        if(denial.equals("permission"))jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);
        if(denial.equals("foreign")){target=S+500;jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'其他主体真实父',1,0)",target,M+999);}
        if(denial.equals("absent"))target=S+700;
        long id=target;var before=snapshot();
        try{reject(2003,()->resources.archive(id,intent("ARCHIVE","denied",1)));assertEquals(before,snapshot());}
        finally{if(denial.equals("foreign"))jdbc.update("DELETE FROM shop WHERE id=? AND merchant_id=?",target,M+999);}
    }
}
