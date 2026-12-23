package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.platform.mapper.PlatformOnboardingMapper;
import com.dining.saas.module.platform.mapper.PlatformStatsMapper;
import com.dining.saas.module.platform.service.PlatformOnboardingService;
import com.dining.saas.module.report.mapper.AdminReportMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class AuditPlatformQueryTest {
    @Test void netRevenueMatchesMerchantReportForPartialFullCrossDayAndPendingRefunds() throws Exception {
        try(var db=new AuditPlatformDb()) {
            db.jdbc.update("INSERT INTO shop(id,merchant_id) VALUES(1,1),(2,2)");
            db.jdbc.update("INSERT INTO `order` VALUES(1,1,1,'P',5,10000,'2026-11-27 10:00:00'),(2,1,1,'F',6,20000,'2026-11-27 11:00:00'),(3,1,1,'N',1,5000,'2026-11-28 10:00:00'),(4,2,2,'B',3,1000,'2026-11-27 10:00:00'),(5,1,2,'WRONG_SHOP',1,90000,'2026-11-27 10:00:00')");
            db.jdbc.update("INSERT INTO refund_order VALUES(1,1,'P',1,3000,'2026-11-27 12:00:00'),(2,1,'F',1,20000,'2026-11-28 12:00:00'),(3,1,'P',0,1000,'2026-11-27 12:00:00'),(4,1,'P',2,500,'2026-11-27 12:00:00'),(5,2,'B',1,200,'2026-11-27 12:00:00'),(6,2,'P',1,8000,'2026-11-27 12:00:00'),(7,1,'MISSING',1,8000,'2026-11-27 12:00:00'),(8,1,'WRONG_SHOP',1,70000,'2026-11-27 12:00:00')");
            TenantContext.setSkip(true);
            var from=LocalDateTime.parse("2026-11-27T00:00:00"); var middle=from.plusDays(1); var to=from.plusDays(2);
            var scope=new ReportScope(1L,new ShopScope(ShopScope.Mode.ALL,Set.of(),0),41L,0,TokenType.ADMIN);
            for(var period:List.of(new Object[]{from,middle,27000L,1L},new Object[]{middle,to,-15000L,1L},new Object[]{from,to,12000L,2L})) {
                var platform=db.mapper(PlatformStatsMapper.class).gmvBetween((LocalDateTime)period[0],(LocalDateTime)period[1],1L);
                var merchant=db.mapper(AdminReportMapper.class).dayOrderStat((LocalDateTime)period[0],(LocalDateTime)period[1],scope);
                assertEquals(period[2],platform.getGmv()); assertEquals(period[3],platform.getOrderCount());
                assertEquals(merchant.getPayAmount(),platform.getGmv()); assertEquals(merchant.getOrderCount(),platform.getOrderCount());
            }
            assertEquals(12800L,db.mapper(PlatformStatsMapper.class).gmvBetween(from,to,null).getGmv());
            assertEquals(800L,db.mapper(PlatformStatsMapper.class).gmvBetween(from,to,2L).getGmv());
            assertEquals(0L,db.mapper(PlatformStatsMapper.class).gmvBetween(to,to.plusDays(1),1L).getGmv());
        }
    }
    @Test void filterRunsBeforePaginationAndBatchQueryCountDoesNotGrowWithPageSize() throws Exception {
        try(var db=new AuditPlatformDb()) {
            for(long id=1;id<=125;id++) db.step(id,id<=25?5:2,id<=25?" \t\n\u3000":null);
            var service=db.service(PlatformOnboardingService.class);
            db.queries.count.set(0); var page=service.list(5,2,20);
            assertEquals(25,page.getTotal()); assertEquals(2,page.getPage()); assertEquals(20,page.getPageSize());
            assertEquals(List.of(5L,4L,3L,2L,1L),page.getRecords().stream().map(PlatformOnboardingService.OnboardingItem::merchantId).toList());
            assertTrue(page.getRecords().stream().allMatch(i->i.currentStep()==5)); assertEquals(5,db.queries.count.get());
            db.queries.count.set(0); assertEquals(100,service.list(null,1,100).getRecords().size()); assertEquals(5,db.queries.count.get());
            db.queries.count.set(0); assertEquals(1,service.list(null,1,1).getRecords().size()); assertEquals(5,db.queries.count.get());
            db.queries.count.set(0); var empty=service.list(5,3,20); assertEquals(25,empty.getTotal()); assertTrue(empty.getRecords().isEmpty()); assertEquals(2,db.queries.count.get());
            assertFalse(TenantContext.isSkip(),"platform tenant bypass must be restored after each call");
        }
    }
    @Test void stepOrderLatestAuthorizationAndUnicodeBlankMatchExistingProjection() throws Exception {
        try(var db=new AuditPlatformDb()) {
            db.step(2,2,null);db.step(3,3,null);db.step(4,4,null);db.step(5,5,"\t\n\u3000");db.step(6,6,"1.0.0");
            db.step(7,6,"1.0.0");db.jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,auth_status,deployed_version) VALUES(700,7,0,'2.0.0')");
            db.step(8,6,"1.0.0");db.jdbc.update("UPDATE merchant SET status=1 WHERE id=8");
            db.jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,status) VALUES(200,2,'other',1)");
            var service=db.service(PlatformOnboardingService.class);
            for(int step=2;step<=6;step++) {
                var rows=service.list(step,1,20); assertEquals(step==3?2:1,rows.getTotal());
                for(var row:rows.getRecords()) { assertEquals(step,row.currentStep()); assertEquals(service.detail(row.merchantId()).currentStep(),row.currentStep()); }
            }
            assertTrue(service.list(1,1,20).getRecords().isEmpty());
            TenantContext.setSkip(true);
            String sql="SELECT CASE WHEN ? REGEXP ? THEN 1 ELSE 0 END";
            for(String value:List.of(""," \t\n\r\u001c\u1680\u2000\u2006\u2008\u200a\u2028\u2029\u205f\u3000","\u00a0","\u2007"," 1.0 "))
                assertEquals(!value.isBlank(),db.jdbc.queryForObject(sql,Integer.class,value,PlatformOnboardingMapper.NON_BLANK_PATTERN)==1);
        }
    }
    @Test void rejectsUnknownStepAndInvalidPaginationBeforeAnySql() throws Exception {
        try(var db=new AuditPlatformDb()) {
            var service=db.service(PlatformOnboardingService.class);
            for(long[] args:List.of(new long[]{0,1,20},new long[]{7,1,20},new long[]{2,0,20},new long[]{2,1,0},new long[]{2,1,101},new long[]{2,Long.MAX_VALUE,100})) {
                assertEquals(ResultCode.PARAM_ERROR.getCode(),assertThrows(BizException.class,()->service.list((int)args[0],args[1],args[2])).getCode());
            }
            assertEquals(0,db.queries.count.get());assertFalse(TenantContext.isSkip());
        }
    }
}
