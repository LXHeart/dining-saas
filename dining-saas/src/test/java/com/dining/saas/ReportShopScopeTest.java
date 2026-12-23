package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.report.service.*;
import com.dining.saas.module.report.mapper.AdminReportMapper;
import com.dining.saas.module.account.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL + HTTP; explicit amounts independently derived from two shops and refund dates. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(ReportShopScopeTest.ExportGate.class)
class ReportShopScopeTest {
    static final long M=9990000,A=9990011,B=9990012,ROOT=9990020,STAFF=9990021,VIEW=9990022,NOACTION=9990023;
    static final long MEMBER=9990031,MEMBER_B=9990032,MEMBER_OLD=9990033,OA=9990101,OB=9990102,RA=9990201,RB=9990202;
    static volatile CountDownLatch afterRows, continueRows;
    static final AtomicBoolean gate=new AtomicBoolean();
    @org.springframework.boot.test.context.TestConfiguration
    static class ExportGate {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        AdminReportMapper gatedReport(@org.springframework.beans.factory.annotation.Qualifier("adminReportMapper") AdminReportMapper actual){
            return (AdminReportMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),new Class<?>[]{AdminReportMapper.class},(proxy,method,args)->{
                Object result;
                try{result=method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
                if(method.getName().equals("orderReport") && gate.compareAndSet(true,false)){
                    assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),"CSV must not hold actor/business locks while generating");
                    afterRows.countDown();assertTrue(continueRows.await(8,TimeUnit.SECONDS));
                }
                return result;
            });
        }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminReportService report;
    @Autowired DailySettleService daily;
    @Autowired ShiftService shift;
    @Autowired AdminPermissionService permissions;
    @Autowired AdminShopScopeService scopeChanges;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    final LocalDate day=LocalDate.now().minusDays(1);
    @BeforeEach void seed(){
        clear();
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'REPORT_SCOPE','Report scope',1)",M);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'A',1),(?,?,'B',1)",A,M,B,M);
        FixtureActors.admin(jdbc,M,ROOT);
        for(long id:List.of(STAFF,VIEW,NOACTION)){
            jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'unused',0,1,?)",id,M,"report_"+id,id==NOACTION?"ALL":"SET");
            if(id!=NOACTION)jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",key(),M,id,A);
            jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,'report')",id+1000,M,"report_"+id);
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",key(),M,id,id+1000);
            for(String code:id==NOACTION?List.<String>of():id==VIEW?List.of("overview:view","report:view"):List.of("overview:view","report:view","report:export","order:refund"))
                assertEquals(1,jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",key(),M,id+1000,code));
        }
        for(long id:List.of(MEMBER,MEMBER_B,MEMBER_OLD))jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,level,status,created_at) VALUES(?,?,?,'Visible name',1,1,?)",id,M,"report_"+id,day.atTime(8,0));
        order(OA,A,MEMBER,100,day.atTime(12,0));order(OB,B,MEMBER,300,day.atTime(13,0));
        refund(RA,OA,10,day.atTime(14,0));refund(RB,OB,70,day.atTime(15,0));
        item(OA,1,"A dish");item(OB,9,"B dish");actor(STAFF);
    }
    @AfterEach void cleanup(){gate.set(false);if(continueRows!=null)continueRows.countDown();afterRows=null;continueRows=null;clear();}
    void clear(){UserContext.clear();TenantContext.clear();for(String t:List.of("idempotent_commit","idempotent_record","daily_check_log","admin_operation_log","refund_order","order_payment","order_item","order","member","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user","shop"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    long key(){return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;}
    String no(long id){return "SCOPE-O-"+id;}
    void order(long id,long shop,long member,long amount,LocalDateTime at){
        jdbc.update("INSERT INTO `order`(id,merchant_id,order_no,shop_id,member_id,status,origin_amount,pay_amount,cash_amount,created_at,paid_at) VALUES(?,?,?,?,?,3,?,?,?,?,?)",id,M,no(id),shop,member,amount,amount,amount,at,at);
        jdbc.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,status,paid_at) VALUES(?,?,?,5,?,1,?)",key(),M,id,amount,at);
    }
    void refund(long id,long order,long amount,LocalDateTime at){
        jdbc.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,cash_amount,status,created_at,refunded_at) VALUES(?,?,?,?,?,?,?,1,?,?)",id,M,no(order),"SCOPE-R-"+id,"SCOPE-P-"+order,amount,amount,at,at);
        jdbc.update("UPDATE order_payment SET refunded_amount=refunded_amount+? WHERE order_id=? AND merchant_id=?",amount,order,M);
    }
    void item(long order,int qty,String name){jdbc.update("INSERT INTO order_item(id,merchant_id,order_id,dish_id,is_combo,dish_name_snapshot,unit_price,qty,origin_amount,payable_amount) VALUES(?,?,?,?,0,?,100,?,?,?)",key(),M,order,order,name,qty,qty*100,qty*100);}
    CurrentUser actor(long id){TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(id==ROOT);u.setPermissions(permissions.loadPermissionCodes(id,M,id==ROOT));u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));UserContext.set(u);return u;}
    HttpHeaders headers(long id){CurrentUser u=actor(id);HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(id,TokenType.ADMIN,M,id==ROOT,u.getPermissions(),false,0,u.getTokenVersion()));return h;}
    String dates(){return "dateStart="+day+"&dateEnd="+day;}
    ResponseEntity<String> get(String path,long id){return http.exchange(path,HttpMethod.GET,new HttpEntity<>(headers(id)),String.class);}
    void denied(Runnable action){assertEquals(2003,assertThrows(BizException.class,action::run).getCode());}
    void scope(String mode,List<Long> shops){actor(ROOT);long version=jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Long.class,STAFF);scopeChanges.update(STAFF,new AdminShopScopeService.Update(mode,shops,version,"report verification"),"127.0.0.1");actor(STAFF);}

    @Test void overviewScalarRefundTrendAndRankUseSameScope(){
        var a=report.overview(day.toString(),null,7);assertEquals(90,a.cards().payAmount());assertEquals(1,a.cards().orderCount());assertEquals(90,a.trend().get(6).payAmount());assertEquals("A dish",a.top5Dishes().get(0).dishName());assertNull(a.cards().newMemberCount());assertEquals(List.of("NEW_MEMBER_COUNT"),a.restrictedMetrics());
        scope("SET",List.of(B));assertEquals(230,report.overview(day.toString(),null,7).cards().payAmount());
        actor(ROOT);var all=report.overview(day.toString(),null,7);assertEquals(320,all.cards().payAmount());assertEquals(3L,all.cards().newMemberCount());assertTrue(all.restrictedMetrics().isEmpty());
        var narrowed=report.overview(day.toString(),A,7);assertNull(narrowed.cards().newMemberCount());assertEquals(90,narrowed.cards().payAmount());
        scope("SET",List.of(A));jdbc.update("UPDATE refund_order SET refund_amount=150,cash_amount=150 WHERE id=?",RB);
        assertEquals(90,report.overview(day.toString(),null,7).cards().payAmount());actor(ROOT);assertEquals(240,report.overview(day.toString(),null,7).cards().payAmount());
    }
    @Test void overviewDateWindowsUseActualPaymentsRefundDatesAndHttpInputs() throws Exception {
        // Window is [day-6, day+1); outside payment with an inside refund still subtracts.
        order(9990110,A,MEMBER,200,day.minusDays(6).atTime(12,0));item(9990110,2,"Week dish");
        order(9990111,A,MEMBER,500,day.minusDays(7).atTime(12,0));item(9990111,99,"Outside dish");
        refund(9990211,9990111,30,day.minusDays(2).atTime(12,0));
        order(9990112,A,MEMBER,900,day.plusDays(1).atTime(12,0));item(9990112,100,"Future dish");
        order(9990113,B,MEMBER_B,1000,day.minusDays(3).atTime(12,0));item(9990113,200,"Other shop dish");
        var single=report.overview(day.toString(),null,1,1);
        assertEquals(90,single.cards().payAmount());assertEquals(1,single.trend().size());
        var week=report.overview(day.toString(),null,7,7);
        assertEquals(260,week.cards().payAmount());assertEquals(2,week.cards().orderCount());assertEquals(130,week.cards().avgOrderAmount());
        assertEquals(260,week.trend().stream().mapToLong(AdminReportService.TrendPoint::payAmount).sum());
        assertNull(week.cards().newMemberCount());assertEquals(Set.of("Week dish","A dish"),week.top5Dishes().stream().map(AdminReportService.TopDish::dishName).collect(java.util.stream.Collectors.toSet()));
        var parsed=json.readTree(get("/admin/report/overview?date="+day+"&trendDays=7&rangeDays=7",STAFF).getBody());
        assertEquals(0,parsed.path("code").asInt());assertEquals(260,parsed.path("data").path("cards").path("payAmount").asLong());
        assertEquals(1000,json.readTree(get("/admin/report/overview?rangeDays=2",STAFF).getBody()).path("code").asInt());
        assertEquals(1000,json.readTree(get("/admin/report/overview?trendDays=2",STAFF).getBody()).path("code").asInt());
        assertEquals(90,json.readTree(get("/admin/report/overview?date="+day,STAFF).getBody()).path("data").path("cards").path("payAmount").asLong(),"omitted window stays one day");
        actor(ROOT);jdbc.update("UPDATE member SET created_at=? WHERE id=?",day.minusDays(3).atStartOfDay(),MEMBER_OLD);
        assertEquals(2,report.overview(day.toString(),null,1,1).cards().newMemberCount());
        assertEquals(3,report.overview(day.toString(),null,7,7).cards().newMemberCount());
    }
    @Test void currentDayRefundOfEarlierOrderStaysInWindow(){
        order(9990110,A,MEMBER,20,day.minusDays(2).atTime(12,0));refund(9990210,9990110,5,day.atTime(16,0));
        var r=report.overview(day.toString(),null,7);assertEquals(85,r.cards().payAmount());assertEquals(85,r.trend().get(6).payAmount());assertEquals(85,daily.report(day.toString(),null).netAmount());
    }
    @Test void scopeRunsBeforePageCountAndRanking(){
        var page=report.orderReport(day.toString(),day.toString(),null,null,null,1,1);assertEquals(1,page.getTotal());assertEquals(no(OA),page.getRecords().get(0).getOrderNo());
        assertTrue(report.orderReport(day.toString(),day.toString(),null,null,no(OB),1,1).getRecords().isEmpty());
        assertEquals("A dish",report.dishRank(day.toString(),day.toString(),null,1,true).get(0).dishName());
        denied(()->report.overview(day.toString(),B,7));denied(()->report.orderReport(day.toString(),day.toString(),B,null,null,1,20));
        actor(ROOT);denied(()->report.overview(day.toString(),999999999L,7));assertEquals(no(OB),report.orderReport(day.toString(),day.toString(),null,null,null,1,1).getRecords().get(0).getOrderNo());
    }
    @Test void memberUnionBothBranchesAndCountAreScoped(){
        order(9990110,A,MEMBER,20,day.minusDays(2).atTime(12,0));refund(9990210,9990110,5,day.atTime(16,0));
        order(9990111,B,MEMBER_B,900,day.atTime(17,0));
        order(9990112,A,MEMBER_OLD,20,day.minusDays(2).atTime(12,0));refund(9990212,9990112,5,day.atTime(16,0));
        var a=report.memberReport(day.toString(),day.toString(),"totalPayAmount",1,1);assertEquals(1,a.getTotal());assertEquals(MEMBER,a.getRecords().get(0).memberId());assertEquals(85,a.getRecords().get(0).totalPayAmount());assertEquals(85,a.getRecords().get(0).totalCashAmount());assertEquals(1,a.getRecords().get(0).orderCount());
        jdbc.update("UPDATE refund_order SET refund_amount=200,cash_amount=200 WHERE id=?",RB);assertEquals(85,report.memberReport(day.toString(),day.toString(),null,1,20).getRecords().get(0).totalPayAmount());
        actor(ROOT);var all=report.memberReport(day.toString(),day.toString(),null,1,1);assertEquals(2,all.getTotal());assertEquals(MEMBER_B,all.getRecords().get(0).memberId());assertEquals(900,all.getRecords().get(0).totalPayAmount());
    }
    @Test void noneIsEmptyAndAllStillNeedsActions(){
        scope("NONE",List.of());var r=report.overview(day.toString(),null,7);assertEquals(0,r.cards().payAmount());assertNull(r.cards().newMemberCount());assertTrue(r.top5Dishes().isEmpty());
        assertEquals(0,report.orderReport(day.toString(),day.toString(),null,null,null,1,20).getTotal());assertEquals(0,report.memberReport(day.toString(),day.toString(),null,1,20).getTotal());assertEquals(0,daily.report(day.toString(),null).netAmount());
        assertFalse(report.orderReportCsv(day.toString(),day.toString(),null,null,null).content().contains(no(OA)));
        actor(NOACTION);denied(()->report.overview(day.toString(),null,7));denied(()->daily.report(day.toString(),null));denied(()->report.orderReportCsv(day.toString(),day.toString(),null,null,null));
    }
    @Test void explicitMemberShopScopesCountPaymentAndRefundBranches() throws Exception {
        order(9990110,B,MEMBER_B,900,day.atTime(17,0));
        order(9990111,A,MEMBER,20,day.minusDays(2).atTime(12,0));refund(9990211,9990111,5,day.atTime(16,0));
        actor(ROOT);
        var a=report.memberReport(day.toString(),day.toString(),A,null,1,20);
        assertEquals(1,a.getTotal());assertEquals(MEMBER,a.getRecords().get(0).memberId());assertEquals(85,a.getRecords().get(0).totalPayAmount());assertEquals(85,a.getRecords().get(0).totalCashAmount());assertEquals(1,a.getRecords().get(0).orderCount());
        var b=report.memberReport(day.toString(),day.toString(),B,null,1,1);
        assertEquals(2,b.getTotal());assertEquals(MEMBER_B,b.getRecords().get(0).memberId());assertEquals(900,b.getRecords().get(0).totalPayAmount());
        var b2=report.memberReport(day.toString(),day.toString(),B,null,2,1);
        assertEquals(MEMBER,b2.getRecords().get(0).memberId());assertEquals(230,b2.getRecords().get(0).totalPayAmount());
        JsonNode result=json.readTree(get("/admin/report/member?"+dates()+"&shopId="+A,ROOT).getBody());
        assertEquals(0,result.path("code").asInt());assertEquals(85,result.path("data").path("records").get(0).path("totalPayAmount").asLong());
        assertEquals(2003,json.readTree(get("/admin/report/member?"+dates()+"&shopId="+B,STAFF).getBody()).path("code").asInt());
        scope("NONE",List.of());denied(()->report.memberReport(day.toString(),day.toString(),A,null,1,20));assertEquals(0,report.memberReport(day.toString(),day.toString(),null,1,20).getTotal());
    }
    @Test void explicitMemberShopRejectsForeignMissingAndMissingAction(){
        actor(ROOT);denied(()->report.memberReport(day.toString(),day.toString(),999999999L,null,1,20));
        jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M+1000,B);
        try{denied(()->report.memberReport(day.toString(),day.toString(),B,null,1,20));}
        finally{jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M,B);}
        actor(NOACTION);denied(()->report.memberReport(day.toString(),day.toString(),A,null,1,20));
    }
    @Test void memberDateValidationAndTiedPaginationAreStable(){
        order(9990110,A,MEMBER_B,90,day.atTime(12,0));actor(ROOT);
        var first=report.memberReport(day.toString(),day.toString(),A,"totalPayAmount",1,1);
        var second=report.memberReport(day.toString(),day.toString(),A,"totalPayAmount",2,1);
        assertEquals(2,first.getTotal());assertEquals(MEMBER,first.getRecords().get(0).memberId());assertEquals(MEMBER_B,second.getRecords().get(0).memberId());
        assertEquals(1000,assertThrows(BizException.class,()->report.memberReport(day.plusDays(1).toString(),day.toString(),A,null,1,20)).getCode());
        assertEquals(1000,assertThrows(BizException.class,()->report.memberReport(day.toString(),day.toString(),A,null,Long.MAX_VALUE,20)).getCode());
    }
    @Test void malformedMemberQueryIsParameterErrorOverHttp() throws Exception {
        assertAll(
            ()->assertEquals(1000,json.readTree(get("/admin/report/member?"+dates()+"&shopId=abc",ROOT).getBody()).path("code").asInt()),
            ()->assertEquals(1000,json.readTree(get("/admin/report/member?"+dates()+"&page=abc",ROOT).getBody()).path("code").asInt()),
            ()->assertEquals(1000,json.readTree(get("/admin/report/member?dateEnd="+day,ROOT).getBody()).path("code").asInt())
        );
    }
    @Test void orphanAndCrossTenantShopsExcludedEvenAll(){
        actor(ROOT);jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M+1000,B);
        try{assertEquals(90,report.overview(day.toString(),null,7).cards().payAmount());assertEquals(1,report.orderReport(day.toString(),day.toString(),null,null,null,1,20).getTotal());assertEquals(90,daily.report(day.toString(),null).netAmount());}
        finally{jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M,B);}
        jdbc.update("UPDATE `order` SET shop_id=999999999 WHERE id=?",OB);assertEquals(90,report.memberReport(day.toString(),day.toString(),null,1,20).getRecords().get(0).totalPayAmount());
    }
    @Test void dailyAmountsProblemsAndTenantLogsRespectScope(){
        jdbc.update("INSERT INTO daily_check_log(id,merchant_id,check_date,check_type,expected_amount,actual_amount,diff_amount,status) VALUES(?,?,?,1,500,600,100,0)",key(),M,day);
        jdbc.update("UPDATE order_payment SET amount=200,refunded_amount=400 WHERE order_id=?",OB);
        jdbc.update("INSERT INTO refund_order(id,merchant_id,order_no,refund_no,payment_no,refund_amount,cash_amount,status,created_at) VALUES(?,?,?,'SCOPE-PENDING','SCOPE-PENDING-PAY',1,1,0,?)",key(),M,no(OB),day.minusDays(2).atStartOfDay());
        var a=daily.report(day.toString(),null);assertEquals(100,a.payAmount());assertEquals(10,a.refundAmount());assertEquals(90,a.netAmount());assertEquals(100,a.byChannel().cash());assertEquals(10,a.refundByChannel().cash());assertEquals(90,a.netByChannel().cash());assertEquals("OK",a.checkResult());assertEquals(List.of("TENANT_DAILY_CHECK"),a.restrictedMetrics());
        actor(ROOT);var all=daily.report(day.toString(),null);assertTrue(all.checkResult().contains(no(OB)));assertTrue(all.checkResult().contains("SCOPE-PENDING"));assertTrue(all.checkResult().contains("超退"));assertTrue(all.checkResult().contains("日结对账日志"));assertTrue(all.restrictedMetrics().isEmpty());
        assertEquals("OK",daily.report(day.toString(),A).checkResult());
        actor(STAFF);jdbc.update("UPDATE order_payment SET amount=99 WHERE order_id=?",OA);String problem=daily.report(day.toString(),null).checkResult();assertTrue(problem.contains(no(OA)));assertFalse(problem.contains(no(OB)));assertFalse(problem.contains("日结对账日志"));
    }
    @Test void sharedCheckAndUnmigratedShiftRejectRestrictedServiceAndHttp() throws Exception {
        denied(()->report.checkLogs(day.toString(),null,null,null,null));denied(()->report.rerun(new AdminReportService.RerunRequest(day.toString(),List.of(1),true)));assertEquals(3000,assertThrows(BizException.class,()->shift.handover(new ShiftService.HandoverRequest(null,"blocked"))).getCode());
        assertEquals(2003,json.readTree(get("/admin/report/check?date="+day,STAFF).getBody()).path("code").asInt());
        actor(ROOT);assertTrue(report.checkLogs(day.toString(),null,null,null,null).isEmpty());
    }
    @Test void realHttpScopesAllReadRoutesAndExportAction() throws Exception {
        assertEquals(90,json.readTree(get("/admin/report/overview?date="+day,STAFF).getBody()).path("data").path("cards").path("payAmount").asInt());
        assertEquals(1,json.readTree(get("/admin/report/order?"+dates(),STAFF).getBody()).path("data").path("total").asInt());
        assertEquals("A dish",json.readTree(get("/admin/report/dish?"+dates(),STAFF).getBody()).path("data").get(0).path("dishName").asText());
        assertEquals(1,json.readTree(get("/admin/report/member?"+dates(),STAFF).getBody()).path("data").path("total").asInt());
        assertEquals(90,json.readTree(get("/admin/daily-settle?date="+day,STAFF).getBody()).path("data").path("netAmount").asInt());
        var denied=get("/admin/report/order?"+dates()+"&export=csv",VIEW);assertEquals(2003,json.readTree(denied.getBody()).path("code").asInt());assertNull(denied.getHeaders().getFirst("Content-Disposition"));assertFalse(denied.getBody().contains(no(OA)));
        var csv=get("/admin/report/order?"+dates()+"&export=csv",STAFF);assertTrue(csv.getHeaders().getFirst("Content-Disposition").contains("attachment"));assertTrue(csv.getBody().contains(no(OA)));assertFalse(csv.getBody().contains(no(OB)));
        HttpHeaders fake=new HttpHeaders();fake.set("X-System","true");var anonymous=http.exchange("/admin/report/order?"+dates(),HttpMethod.GET,new HttpEntity<>(fake),String.class);assertEquals(2001,json.readTree(anonymous.getBody()).path("code").asInt());
    }
    @Test void scopeRevokedAfterCsvRowsButBeforeFirstByteProducesNoAttachment() throws Exception {
        afterRows=new CountDownLatch(1);continueRows=new CountDownLatch(1);gate.set(true);HttpHeaders h=headers(STAFF);ExecutorService pool=Executors.newSingleThreadExecutor();
        try{Future<ResponseEntity<String>> pending=pool.submit(()->http.exchange("/admin/report/order?"+dates()+"&export=csv",HttpMethod.GET,new HttpEntity<>(h),String.class));
            assertTrue(afterRows.await(8,TimeUnit.SECONDS));scope("NONE",List.of());continueRows.countDown();var response=pending.get(8,TimeUnit.SECONDS);
            assertNull(response.getHeaders().getFirst("Content-Disposition"));assertEquals(2001,json.readTree(response.getBody()).path("code").asInt());assertFalse(response.getBody().contains(no(OA)));assertFalse(response.getBody().startsWith("\uFEFF"));
        }finally{continueRows.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void exportReceiptCannotBeConsumedByDifferentActorOrAfterActionRemoval(){
        var csv=report.orderReportCsv(day.toString(),day.toString(),null,null,null);actor(ROOT);denied(()->report.verifyExport(csv));
        actor(STAFF);jdbc.update("DELETE rp FROM admin_role_permission rp JOIN admin_permission p ON p.id=rp.perm_id WHERE rp.merchant_id=? AND rp.role_id=? AND p.perm_code='report:export'",M,STAFF+1000);denied(()->report.verifyExport(csv));
    }
}
