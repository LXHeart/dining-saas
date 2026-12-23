package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real platform access and business transactions in private H2. SHARE becomes UPDATE solely for H2 syntax;
 * this tests effects/rollback and is not MySQL lock-order/concurrency proof. */
class OptAuthorityPlatformTest {
    static class Db implements AutoCloseable {
        final AuditPlatformDb base=new AuditPlatformDb();
        final JdbcTemplate jdbc=base.jdbc;
        final PlatformActionAccess access;
        Db() throws Exception {
            jdbc.execute("CREATE TABLE platform_user(id BIGINT PRIMARY KEY,status INT,token_version INT)");
            jdbc.execute("CREATE TABLE platform_user_role(user_id BIGINT,role_id BIGINT)");
            jdbc.execute("CREATE TABLE platform_role(id BIGINT PRIMARY KEY,role_code VARCHAR(64),is_super INT)");
            jdbc.execute("CREATE TABLE platform_role_permission(role_id BIGINT,perm_id BIGINT)");
            jdbc.execute("CREATE TABLE platform_permission(id BIGINT PRIMARY KEY,perm_code VARCHAR(64))");
            jdbc.update("INSERT INTO platform_user VALUES(41,1,0)");
            jdbc.update("INSERT INTO platform_role VALUES(2,'operator',0)");
            jdbc.update("INSERT INTO platform_user_role VALUES(41,2)");
            jdbc.update("INSERT INTO platform_permission VALUES(1,'bill:operate'),(2,'merchant:edit'),(3,'merchant:view')");
            jdbc.update("INSERT INTO platform_role_permission VALUES(2,1),(2,2),(2,3)");
            var compatible=new JdbcTemplate(base.dataSource){
                @Override public List<Map<String,Object>> queryForList(String sql,Object...args){return super.queryForList(sql.replace(" FOR SHARE"," FOR UPDATE"),args);}
            };
            access=new PlatformActionAccess(compatible);base.dependencies.put(PlatformActionAccess.class,access);
            actor(false,Set.of("bill:operate","merchant:edit","merchant:view"));base.merchant(1);
            jdbc.update("INSERT INTO platform_bill(id,bill_no,merchant_id,bill_month,amount,status,remark) VALUES(1,'OPT-B1',1,'2026-12',12345,0,'original')");
        }
        void actor(boolean superAdmin,Set<String> grants){var u=new CurrentUser();u.setUserId(41L);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setPermissions(grants);u.setSuperAdmin(superAdmin);UserContext.set(u);}
        PlatformBillingService billing() throws Exception{return base.service(PlatformBillingService.class);}
        public void close(){base.close();}
    }
    @Test void currentNonSuperCanPayAndReplaySameIntentOnce() throws Exception {
        try(var db=new Db()){var billing=db.billing();var first=billing.markPaid(1L,"receipt","local");var second=billing.markPaid(1L,"receipt","local");
            assertEquals(first,second);assertEquals(12345L,second.getAmount());assertEquals(1,db.base.auditCount());
            assertEquals(3000,assertThrows(BizException.class,()->billing.markPaid(1L,"other","local")).getCode());}
    }
    @Test void revokedGrantDeniesOriginalAndSuccessfulReplay() throws Exception {
        try(var db=new Db()){var billing=db.billing();billing.markPaid(1L,"receipt","local");db.jdbc.update("DELETE FROM platform_role_permission WHERE perm_id=1");
            assertEquals(2003,assertThrows(BizException.class,()->billing.markPaid(1L,"receipt","local")).getCode());assertEquals(1,db.base.auditCount());}
    }
    @Test void noTokenGrantCannotAcquireAddedDatabaseGrant() throws Exception {
        try(var db=new Db()){db.actor(false,Set.of("merchant:view"));assertEquals(2003,assertThrows(BizException.class,()->db.billing().markPaid(1L,null,"local")).getCode());assertEquals(0,db.base.auditCount());}
    }
    @Test void disabledAndVersionChangedActorsAreRejected() throws Exception {
        try(var db=new Db()){db.jdbc.update("UPDATE platform_user SET status=0");assertEquals(2001,assertThrows(BizException.class,()->db.access.read("merchant:view")).getCode());
            db.jdbc.update("UPDATE platform_user SET status=1,token_version=1");assertEquals(2001,assertThrows(BizException.class,()->db.access.current()).getCode());}
    }
    @Test void deletedRoleAndDroppedSuperDoNotKeepImplicitPrivileges() throws Exception {
        try(var db=new Db()){db.actor(true,Set.of());db.jdbc.update("UPDATE platform_role SET is_super=1");assertDoesNotThrow(()->db.access.read("bill:operate"));
            db.jdbc.update("UPDATE platform_role SET is_super=0");assertEquals(2003,assertThrows(BizException.class,()->db.access.read("bill:operate")).getCode());
            db.actor(false,Set.of("bill:operate"));db.jdbc.update("DELETE FROM platform_role");assertEquals(2003,assertThrows(BizException.class,()->db.access.read("bill:operate")).getCode());}
    }
    @Test void legalSuperCanPayAndCurrentProjectionDoesNotPromoteOldToken() throws Exception {
        try(var db=new Db()){db.jdbc.update("UPDATE platform_role SET is_super=1");db.actor(true,Set.of());assertEquals(1,db.billing().markPaid(1L,null,"local").getStatus());
            db.actor(false,Set.of("merchant:view"));var me=db.access.current();assertFalse(me.isSuperAdmin());assertEquals(Set.of("merchant:view"),me.getPermissions());}
    }
    @Test void mandatoryAuditFailureRollsBackMoneyState() throws Exception {
        try(var db=new Db()){db.jdbc.execute("ALTER TABLE platform_operation_log ADD CONSTRAINT opt_no_bill_audit CHECK(module<>'bill')");
            assertThrows(RuntimeException.class,()->db.billing().markPaid(1L,"receipt","local"));assertEquals(0,db.jdbc.queryForObject("SELECT status FROM platform_bill",Integer.class));assertEquals(0,db.base.auditCount());}
    }
    @Test void finalAuthorizationVerificationRollsBackStateAndAudit() throws Exception {
        try(var db=new Db()){var real=db.access;var access=spy(real);doAnswer(invocation->{var locked=real.lock("bill:operate");db.jdbc.update("DELETE FROM platform_role_permission WHERE perm_id=1");return locked;}).when(access).lock("bill:operate");db.base.dependencies.put(PlatformActionAccess.class,access);
            assertEquals(2003,assertThrows(BizException.class,()->db.billing().markPaid(1L,"receipt","local")).getCode());assertEquals(0,db.jdbc.queryForObject("SELECT status FROM platform_bill",Integer.class));assertEquals(0,db.base.auditCount());assertEquals(1,db.jdbc.queryForObject("SELECT COUNT(*) FROM platform_role_permission WHERE perm_id=1",Integer.class));}
    }
    @Test void editAndEmptyEditRequireCurrentGrantAndAuditRealChanges() throws Exception {
        try(var db=new Db()){var service=db.base.service(PlatformMerchantService.class);var req=new Merchant();req.setName("New name");service.edit(1L,req,"local");assertEquals("New name",db.jdbc.queryForObject("SELECT name FROM merchant",String.class));assertEquals(1,db.base.auditCount());
            service.edit(1L,new Merchant(),"local");assertEquals(1,db.base.auditCount());db.jdbc.update("DELETE FROM platform_role_permission WHERE perm_id=2");assertEquals(2003,assertThrows(BizException.class,()->service.edit(1L,new Merchant(),"local")).getCode());}
    }
    @Test void annotatedLegacyControllerUsesLiveAccessAndStillHasPositiveControl() throws Throwable {
        try(var db=new Db()){var aspect=new PermissionAspect(db.access);var join=mock(org.aspectj.lang.ProceedingJoinPoint.class);when(join.proceed()).thenReturn("ok");var permission=mock(RequirePermission.class);when(permission.value()).thenReturn("merchant:view");
            assertEquals("ok",aspect.around(join,permission));db.jdbc.update("DELETE FROM platform_role_permission WHERE perm_id=3");assertEquals(2003,assertThrows(BizException.class,()->aspect.around(join,permission)).getCode());verify(join,times(1)).proceed();}
    }
    @Test void supportSessionRefusesBeforeIssuingAnyToken() throws Exception {
        try(var db=new Db()){var service=db.base.construct(PlatformAuthService.class);assertEquals(3013,assertThrows(BizException.class,()->service.impersonate(1L,"test","local")).getCode());
            verifyNoInteractions((JwtUtil)db.base.dependencies.get(JwtUtil.class));assertEquals(0,db.base.auditCount());}
    }
}
