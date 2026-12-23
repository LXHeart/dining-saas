package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.service.AdminShopScopeService;
import com.dining.saas.module.job.DailyCheckJob;
import com.dining.saas.module.job.entity.DailyCheckLog;
import com.dining.saas.module.report.service.AdminReportService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(ReportRerunAuthorizationTest.Gates.class)
class ReportRerunAuthorizationTest {
    static volatile CountDownLatch calculatedGate, releaseGate;
    static final java.util.concurrent.atomic.AtomicBoolean blockCalculation = new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicBoolean failPersist = new java.util.concurrent.atomic.AtomicBoolean();
    @org.springframework.boot.test.context.TestConfiguration
    static class Gates {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        DailyCheckJob gatedJob(com.dining.saas.module.platform.service.PlatformMerchantService merchants,
                com.dining.saas.module.order.mapper.StoredAccountMapper accounts,
                com.dining.saas.module.order.mapper.StoredFlowMapper flows,
                com.dining.saas.module.job.mapper.DailyCheckLogMapper logs,
                com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper notifications,
                com.dining.saas.id.IdGenerator ids,
                com.dining.saas.module.job.mapper.DailyCheckNotifyCursorMapper cursors,
                org.springframework.transaction.PlatformTransactionManager tx, java.time.Clock clock) {
            return new DailyCheckJob(merchants,accounts,flows,logs,notifications,ids,cursors,tx,clock) {
                @Override public List<DailyCheckLog> calculate(LocalDate date,List<Integer> types) {
                    var result=super.calculate(date,types);
                    if(blockCalculation.compareAndSet(true,false)) {
                        assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),"long calculation must not hold actor transaction");
                        calculatedGate.countDown();
                        try{assertTrue(releaseGate.await(10,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                    }
                    return result;
                }
                @Override public List<DailyCheckLog> persist(List<DailyCheckLog> drafts) {
                    var result=super.persist(drafts);
                    if(failPersist.compareAndSet(true,false)) {
                        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                        assertEquals(3,result.size());throw new IllegalStateException("injected after actual upserts");
                    }
                    return result;
                }
            };
        }
    }
    static final long M=9996000, ROOT=9996001, STAFF=9996002, ROLE=9996003;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminReportService reports;
    @Autowired AdminShopScopeService changes;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired DailyCheckJob job;
    final LocalDate day=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1);
    @BeforeEach void seed(){
        clear();jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'RERUN_SCOPE','Rerun scope',1)",M);
        FixtureActors.admin(jdbc,M,ROOT);
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'rerun_staff','unused',0,1,'ALL')",STAFF,M);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'rerun_role','Report')",ROLE,M);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",ROLE+1,M,STAFF,ROLE);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='report:view'",ROLE+2,M,ROLE);
        jdbc.update("INSERT INTO daily_check_log(id,merchant_id,check_date,check_type,expected_amount,actual_amount,diff_amount,status) VALUES(?,?,?,1,13,14,1,0)",ROLE+3,M,day);
        org.springframework.test.util.ReflectionTestUtils.setField(reports,"lastRerunAt",new ConcurrentHashMap<>());
    }
    @AfterEach void cleanup(){blockCalculation.set(false);failPersist.set(false);if(releaseGate!=null)releaseGate.countDown();clear();}
    void clear(){UserContext.clear();TenantContext.clear();for(String t:List.of("stored_account","member","daily_check_log","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user"))jdbc.update("DELETE FROM "+t+" WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    void actor(long id){TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(id==ROOT);u.setPermissions(Set.of("report:view"));u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));UserContext.set(u);}
    HttpHeaders headers(){actor(STAFF);HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(STAFF,TokenType.ADMIN,M,false,Set.of("report:view"),false,0,UserContext.get().getTokenVersion()));h.setContentType(MediaType.APPLICATION_JSON);return h;}
    ResponseEntity<String> rerun(HttpHeaders h){return http.exchange("/admin/report/check/rerun",HttpMethod.POST,new HttpEntity<>(new AdminReportService.RerunRequest(day.toString(),List.of(1,3,4),true),h),String.class);}
    long count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=?",Long.class,M);}
    void assertUntouched(){assertEquals(1,count("daily_check_log"));assertEquals(14,jdbc.queryForObject("SELECT actual_amount FROM daily_check_log WHERE merchant_id=?",Long.class,M));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='rerun_daily_check'",Long.class,M));}

    @Test void scopeRevokedAfterCalculationCannotWriteAndFailureCanRetry() throws Exception {revokedDuringCalculation(true);}
    @Test void actionRemovedAfterCalculationCannotWrite() throws Exception {revokedDuringCalculation(false);}
    void revokedDuringCalculation(boolean scope) throws Exception {
        CountDownLatch calculated=new CountDownLatch(1), release=new CountDownLatch(1);
        calculatedGate=calculated;releaseGate=release;blockCalculation.set(true);
        HttpHeaders h=headers();ExecutorService pool=Executors.newSingleThreadExecutor();
        try{
            Future<ResponseEntity<String>> pending=pool.submit(()->rerun(h));assertTrue(calculated.await(10,TimeUnit.SECONDS));assertUntouched();
            // A concurrent new request is refused even while the first calculation has not written.
            assertEquals(4001,json.readTree(rerun(h).getBody()).path("code").asInt());
            if(scope){actor(ROOT);changes.update(STAFF,new AdminShopScopeService.Update("NONE",List.of(),0L,"revoke during scan"),"127.0.0.1");}
            else jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND role_id=?",M,ROLE);
            release.countDown();var response=pending.get(10,TimeUnit.SECONDS);assertEquals(scope?2001:2003,json.readTree(response.getBody()).path("code").asInt());assertUntouched();
            blockCalculation.set(false);
            if(scope){actor(ROOT);changes.update(STAFF,new AdminShopScopeService.Update("ALL",List.of(),1L,"restore after rejected scan"),"127.0.0.1");}
            else jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='report:view'",ROLE+2,M,ROLE);
            var success=rerun(headers());assertEquals(0,json.readTree(success.getBody()).path("code").asInt(),"failed scan releases only its own reservation");assertEquals(3,count("daily_check_log"));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='rerun_daily_check'",Long.class,M));
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void persistenceFailureRollsBackAllTypesAndPermitsRetry(){
        actor(STAFF);failPersist.set(true);
        var request=new AdminReportService.RerunRequest(day.toString(),List.of(1,3,4),true);
        assertThrows(IllegalStateException.class,()->reports.rerun(request));assertUntouched();failPersist.set(false);
        var success=reports.rerun(request);assertEquals(3,success.results().size());assertEquals(0,success.results().get(0).getActualAmount());assertEquals(1,count("admin_operation_log"));
        assertEquals(4001,assertThrows(BizException.class,()->reports.rerun(request)).getCode());
    }
    @Test void scheduledCheckRetainsExplicitTenantPathWithoutEmployee(){
        TenantContext.setTenantId(M);UserContext.clear();List<DailyCheckLog> result=job.checkOne(day,List.of(1,3,4));
        assertEquals(3,result.size());assertEquals(0,result.get(0).getActualAmount());assertEquals(0,count("admin_operation_log"));
    }
    @Test void overviewDefaultDateUsesBusinessZoneEvenWhenJvmIsElsewhere(){
        actor(ROOT);TimeZone before=TimeZone.getDefault();
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,'rerun-zone','zone',1)",9996010L,M);
        jdbc.update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,frozen_principal,status,updated_at) VALUES(?,?,?,0,0,1,1,?)",9996011L,M,9996010L,LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusMinutes(31));
        try{TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Honolulu"));assertEquals(LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(),reports.overview(null,null,1,1).trend().get(0).date());
            assertEquals(1,job.calculate(day,List.of(3)).get(0).getActualAmount(),"frozen timeout uses business clock, not JVM zone");}
        finally{TimeZone.setDefault(before);}
    }
}
