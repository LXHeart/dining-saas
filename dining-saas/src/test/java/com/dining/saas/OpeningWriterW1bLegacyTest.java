package com.dining.saas;

import com.dining.saas.module.account.service.AdminAccountService;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.module.merchant.service.OpeningStaffWriterTx;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** No W1b flag supplied: preserve old REQUIRED and per-entry isolation semantics. */
@SpringBootTest
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW1bLegacyTest {
    static final long M=998486100,A=M+1,B=M+2;
    static final String NAME="LOCAL_OPENING_W1B_LEGACY_NEW";
    @Autowired JdbcTemplate jdbc;@Autowired PlatformTransactionManager manager;
    @Autowired AdminAccountService accounts;@Autowired PlatformMerchantService merchants;
    @Autowired PlatformOnboardingService onboarding;@Autowired OpeningStaffWriterTx writer;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch staffLaunch;
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();assertFalse(writer.enabled());
        staffLaunch=com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch.attach(openingGate,jdbc);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR name=?",Integer.class,M,NAME));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'W1B_LEGACY','旧事务兼容',2)",M);FixtureActors.admin(jdbc,M,A);FixtureActors.admin(jdbc,M,B);
        jdbc.update("UPDATE admin_user SET is_super=0,real_name='原姓名' WHERE id=?",B);
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat','wxw1blegacy','1900000109',X'01',X'01','LOCAL','W1B-LEGACY-NOTIFY',1)",M+3,M);
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,'wxw1blegacymini',X'01',1)",M+4,M);UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){
        if(staffLaunch!=null){staffLaunch.close();staffLaunch=null;}
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();
        var ids=new ArrayList<>(jdbc.queryForList("SELECT id FROM merchant WHERE name=?",Long.class,NAME));ids.add(M);
        for(long id:ids){for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",id);jdbc.update("DELETE FROM merchant WHERE id=?",id);}
        jdbc.update("DELETE FROM platform_operation_log WHERE user_id=?",M+50);
    }
    @ParameterizedTest @ValueSource(strings={"account","onboard","advance"})
    void defaultFalseJoinsCallerAndRetainsItsIsolationAndRollback(String operation){
        if(operation.equals("account"))FixtureActors.admin(jdbc,M,A);
        else{var user=new CurrentUser();user.setUserId(M+50);user.setTokenType(TokenType.PLATFORM);user.setSuperAdmin(true);UserContext.set(user);}
        int isolation=operation.equals("account")?TransactionDefinition.ISOLATION_READ_COMMITTED:TransactionDefinition.ISOLATION_REPEATABLE_READ;
        if(!operation.equals("account")){
            // The gated platform entries refuse a bare REPEATABLE_READ outer without any SQL; the fixed commands keep working under a fresh RC transaction.
            var refused=new TransactionTemplate(manager);refused.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            assertThrows(RuntimeException.class,()->refused.execute(status->{if(operation.equals("onboard"))merchants.onboard(new PlatformMerchantService.OnboardRequest(NAME,null,null,"owner","Local-w1b-password",null,null,"DRAFT_ONLY"),"legacy");else onboarding.advance(M,"legacy");return null;}));
            OpeningWriterW1aTest.tracing=false;assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(sql->sql.startsWith("INSERT ")));
            assertEquals("原姓名",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,B));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE name=?",Integer.class,NAME));
            return;
        }
        var outer=new TransactionTemplate(manager);outer.setIsolationLevel(isolation);var connection=new AtomicLong();var hit=new AtomicBoolean();var created=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith(operation.equals("account")?"INSERT INTO admin_operation_log":"INSERT INTO platform_operation_log")){hit.set(true);assertEquals(isolation,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());assertEquals(connection.get(),jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));}};
        OpeningWriterW1aTest.tracing=true;
        outer.execute(status->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));switch(operation){
            case "account"->accounts.update(B,"外层应回滚",null,"legacy");
            case "onboard"->created.set(merchants.onboard(new PlatformMerchantService.OnboardRequest(NAME,null,null,"owner","Local-w1b-password",null,null,"DRAFT_ONLY"),"legacy").getId());
            default->onboarding.advance(M,"legacy");
        }status.setRollbackOnly();return null;});
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(sql->sql.contains("opening_source_revision")));
        assertEquals("原姓名",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,B));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));
        if(operation.equals("onboard")){assertTrue(created.get()>0);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,created.get()));for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE merchant_id=?",Integer.class,created.get()),table);}
    }
}
