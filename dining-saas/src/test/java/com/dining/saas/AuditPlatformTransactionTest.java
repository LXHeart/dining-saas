package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.mapper.PlatformOperationLogMapper;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuditPlatformTransactionTest {
    @Test void merchantControlCharactersNullsAndEveryEditableFieldAreAudited() throws Exception {
        try(var db=new AuditPlatformDb()) {
            db.merchant(1); var service=db.service(PlatformMerchantService.class);
            var req=new Merchant();req.setName("Name\n\t\"\\\u0001");req.setShortName("Short\r");req.setContactName("Contact\b");
            req.setProvince("Province\n");req.setCity("City\t");req.setAddress("Address\r\n"); req.setStatus(0);req.setPlanCode("forbidden");
            service.edit(1L,req,"local");
            var before=db.json.readTree(db.jdbc.queryForObject("SELECT before_json FROM platform_operation_log",String.class));
            var after=db.json.readTree(db.jdbc.queryForObject("SELECT after_json FROM platform_operation_log",String.class));
            assertEquals(6,before.size());assertEquals(6,after.size());assertTrue(before.get("address").isNull());assertTrue(before.get("shortName").isNull());
            for(var field:Map.of("name",req.getName(),"shortName",req.getShortName(),"contactName",req.getContactName(),"province",req.getProvince(),"city",req.getCity(),"address",req.getAddress()).entrySet())
                assertEquals(field.getValue(),after.get(field.getKey()).textValue());
            assertEquals(req.getAddress(),db.jdbc.queryForObject("SELECT address FROM merchant WHERE id=1",String.class));
            assertEquals(2,db.jdbc.queryForObject("SELECT status FROM merchant WHERE id=1",Integer.class));
            assertNull(db.jdbc.queryForObject("SELECT plan_code FROM merchant WHERE id=1",String.class));
            service.edit(1L,new Merchant(),"local");assertEquals(1,db.auditCount());
        }
    }
    @Test void failedAuditRollsBackMerchantAndRetrySucceeds() throws Exception {
        try(var db=new AuditPlatformDb()) {
            db.merchant(1);var service=db.service(PlatformMerchantService.class);var req=new Merchant();req.setAddress("New address");
            db.jdbc.execute("ALTER TABLE platform_operation_log ADD CONSTRAINT reject_audit CHECK (module <> 'merchant')");
            assertThrows(RuntimeException.class,()->service.edit(1L,req,"local"));
            assertNull(db.jdbc.queryForObject("SELECT address FROM merchant WHERE id=1",String.class)); assertEquals(0,db.auditCount());
            db.jdbc.execute("ALTER TABLE platform_operation_log DROP CONSTRAINT reject_audit");
            service.edit(1L,req,"local");assertEquals("New address",db.jdbc.queryForObject("SELECT address FROM merchant WHERE id=1",String.class));assertEquals(1,db.auditCount());
        }
    }
    @Test void failedReceiptAuditRollsBackStatusTimeActorRemarkAndThenRecoversSameIntent() throws Exception {
        try(var db=new AuditPlatformDb()) {
            bill(db);var service=db.service(PlatformBillingService.class);
            db.jdbc.execute("ALTER TABLE platform_operation_log ADD CONSTRAINT reject_audit CHECK (module <> 'bill')");
            assertThrows(RuntimeException.class,()->service.markPaid(1L,"Receipt\n\t\"\\","local"));
            assertEquals(0,db.jdbc.queryForObject("SELECT status FROM platform_bill",Integer.class));assertNull(db.jdbc.queryForObject("SELECT paid_at FROM platform_bill",String.class));
            assertNull(db.jdbc.queryForObject("SELECT paid_by FROM platform_bill",Long.class));assertEquals("original",db.jdbc.queryForObject("SELECT remark FROM platform_bill",String.class));assertEquals(0,db.auditCount());
            db.jdbc.execute("ALTER TABLE platform_operation_log DROP CONSTRAINT reject_audit");
            var first=service.markPaid(1L,"Receipt\n\t\"\\","local"); var recovered=service.markPaid(1L,"Receipt\n\t\"\\","new-ip");
            assertEquals(first,recovered);assertEquals(12345L,recovered.getAmount());assertEquals(41L,recovered.getPaidBy());assertEquals(1,db.auditCount());
            assertThrows(BizException.class,()->service.markPaid(1L,"changed","local"));
            AuditPlatformDb.actor(42L);assertThrows(BizException.class,()->service.markPaid(1L,"Receipt\n\t\"\\","local"));
            assertEquals(1,db.auditCount());assertEquals(12345L,db.jdbc.queryForObject("SELECT amount FROM platform_bill",Long.class));
        }
    }
    @Test void blankIntentIsRecoverableButMissingHistoricalProofIsNotGuessed() throws Exception {
        try(var db=new AuditPlatformDb()) {
            bill(db);var service=db.service(PlatformBillingService.class);
            var first=service.markPaid(1L,null,"local");assertEquals("original",first.getRemark());
            assertEquals(first,service.markPaid(1L," \t\n","local"));assertEquals(1,db.auditCount());
            assertThrows(BizException.class,()->service.markPaid(1L,"original","local"));
            db.jdbc.update("UPDATE platform_operation_log SET after_json='{\"status\":1,\"amount\":12345}'");
            assertThrows(BizException.class,()->service.markPaid(1L,null,"local"));
            assertEquals(1,service.list(null,1L,1,1,20).getTotal());
            assertEquals(1,db.auditCount());
        }
    }
    @Test void simultaneousSameIntentCommitsOnlyOneReceiptAndDifferentActorCannotOverwrite() throws Exception {
        try(var db=new AuditPlatformDb()) {
            bill(db);var service=db.service(PlatformBillingService.class);var executor=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
            try {
                Callable<com.dining.saas.module.platform.entity.PlatformBill> call=()->{AuditPlatformDb.actor(41L);try{assertTrue(start.await(5,TimeUnit.SECONDS));return service.markPaid(1L,"receipt","local");}finally{UserContext.clear();TenantContext.clear();}};
                var a=executor.submit(call);var b=executor.submit(call);start.countDown();
                assertEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
                assertEquals(1,db.auditCount());assertEquals(12345L,db.jdbc.queryForObject("SELECT amount FROM platform_bill",Long.class));
                AuditPlatformDb.actor(42L);assertThrows(BizException.class,()->service.markPaid(1L,"receipt","local"));
                assertEquals(41L,db.jdbc.queryForObject("SELECT paid_by FROM platform_bill",Long.class));
            } finally {executor.shutdownNow();assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS));}
        }
    }
    @Test void cancelledBillAndZeroRowMandatoryAuditFailClosed() throws Exception {
        try(var db=new AuditPlatformDb()) {
            bill(db);db.jdbc.update("UPDATE platform_bill SET status=2");var service=db.service(PlatformBillingService.class);
            assertThrows(BizException.class,()->service.markPaid(1L,null,"local"));assertEquals(0,db.auditCount());
            db.dependencies.put(PlatformOperationLogMapper.class,mock(PlatformOperationLogMapper.class));
            var logs=db.construct(PlatformLogService.class);
            assertThrows(IllegalStateException.class,()->logs.record(41L,"merchant","edit","merchant",1L,1L,false,null,"{}","local",null));
        }
    }
    private void bill(AuditPlatformDb db) {
        db.merchant(1);
        db.jdbc.update("INSERT INTO platform_bill(id,bill_no,merchant_id,bill_month,amount,status,remark) VALUES(1,'B1',1,'2026-11',12345,0,'original')");
    }
}
