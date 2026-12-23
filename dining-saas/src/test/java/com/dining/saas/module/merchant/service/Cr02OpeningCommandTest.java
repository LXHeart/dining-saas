package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.dining.saas.module.platform.service.OnboardingAdvanceCommand;
import com.dining.saas.module.platform.service.OnboardingAdvanceCommand.Action;
import com.dining.saas.module.platform.service.PlatformOnboardingService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Real private H2 owner transaction/receipt. MySQL connection authority and participant boundaries are controlled, NOT runtime authorization proof. */
class Cr02OpeningCommandTest {
    JdbcDataSource ds;JdbcTemplate jdbc,ownerJdbc;DataSourceTransactionManager tx;
    PlatformActionAccess access;OpeningSourceTx sources;OpeningServiceParticipant service;OpeningStaffWriterTx staff;
    OpeningCoverageEntryGate gate;IdGenerator ids;ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    MockedStatic<OpeningLocalConnectionBinding> binding;
    static final long MERCHANT=9L;
    static final String KEY="00000000-0000-4000-8000-000000000001";
    @BeforeEach void setup(){
        ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:cr02opening"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");jdbc=new JdbcTemplate(ds);tx=new DataSourceTransactionManager(ds);
        // H2 lacks MySQL FOR SHARE; this one adapter preserves locking using FOR UPDATE.
        ownerJdbc=new JdbcTemplate(ds){@Override public List<Map<String,Object>> queryForList(String sql,Object... args){return super.queryForList(sql.replace(" FOR SHARE"," FOR UPDATE"),args);}};
        jdbc.execute("CREATE TABLE merchant(id BIGINT PRIMARY KEY,merchant_no VARCHAR(50),name VARCHAR(50),short_name VARCHAR(50),contact_name VARCHAR(50),status INT,plan_code VARCHAR(30),expire_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE merchant_pay_config(id BIGINT,merchant_id BIGINT,channel VARCHAR(20),status INT)");
        jdbc.execute("CREATE TABLE merchant_miniapp(id BIGINT,merchant_id BIGINT,auth_status INT,deployed_version VARCHAR(20))");
        jdbc.execute("CREATE TABLE member_level_config(id BIGINT,merchant_id BIGINT,level INT,name VARCHAR(30),growth_threshold BIGINT,discount_percent INT,point_rate INT,icon_url VARCHAR(40),description VARCHAR(40),status INT)");
        jdbc.execute("CREATE TABLE admin_user(id BIGINT,merchant_id BIGINT,token_version INT,authorization_version INT)");
        jdbc.execute("CREATE TABLE admin_role(id BIGINT,merchant_id BIGINT,role_code VARCHAR(30),name VARCHAR(30),is_super INT,remark VARCHAR(50))");
        jdbc.execute("CREATE TABLE table_area(id BIGINT,merchant_id BIGINT,shop_id BIGINT,name VARCHAR(30),sort INT,status INT)");
        jdbc.execute("CREATE TABLE shop(id BIGINT,merchant_id BIGINT)");
        jdbc.execute("CREATE TABLE dish_category(id BIGINT,merchant_id BIGINT,shop_id BIGINT,name VARCHAR(30),sort INT,status INT)");
        jdbc.execute("CREATE TABLE platform_operation_log(id BIGINT,user_id BIGINT,module VARCHAR(30),action VARCHAR(30),target_type VARCHAR(30),target_id BIGINT,merchant_id BIGINT,impersonate INT,before_json VARCHAR(1000),after_json VARCHAR(1000),ip VARCHAR(30),ua VARCHAR(50))");
        jdbc.execute("CREATE TABLE idempotent_commit(id BIGINT PRIMARY KEY,idempotent_key VARCHAR(128) UNIQUE,merchant_id BIGINT,biz_type VARCHAR(64),result_json VARCHAR(10000),request_hash VARCHAR(64),expire_at TIMESTAMP)");
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(9,'M9','Merchant9',2)");
        jdbc.update("INSERT INTO merchant_pay_config VALUES(1,9,'wechat',1)");jdbc.update("INSERT INTO merchant_miniapp VALUES(1,9,1,'v1')");
        access=mock(PlatformActionAccess.class);when(access.lock("onboard:operate")).thenReturn(mock(PlatformActionAccess.Locked.class));
        sources=mock(OpeningSourceTx.class);when(sources.captureLegacy(any(),anyLong(),anySet())).thenReturn(mock(OpeningSourceTx.CapturedSourceContext.class));
        service=mock(OpeningServiceParticipant.class);staff=mock(OpeningStaffWriterTx.class);gate=mock(OpeningCoverageEntryGate.class);
        ids=mock(IdGenerator.class);var seq=new AtomicLong(100);when(ids.nextId()).thenAnswer(i->seq.incrementAndGet());
        doAnswer(i->{((com.dining.saas.module.account.entity.AdminRole)i.getArgument(0)).setId(ids.nextId());return null;}).when(staff).planDefaultRole(any());
        binding=mockStatic(OpeningLocalConnectionBinding.class);binding.when(()->OpeningLocalConnectionBinding.newIntentAuthorization(any(),any(),anyString())).thenReturn(mock(OpeningLocalConnectionBinding.class));
        var actor=new CurrentUser();actor.setUserId(41L);actor.setTokenType(TokenType.PLATFORM);actor.setPermissions(Set.of("onboard:operate"));UserContext.set(actor);TenantContext.clear();
    }
    OpeningOnboardingTx owner(int mask){
        when(staff.enabled()).thenReturn((mask&4)!=0);when(service.enabled()).thenReturn((mask&8)!=0);
        return new OpeningOnboardingTx(tx,ownerJdbc,sources,access,ids,Clock.systemUTC(),service,json,gate,(mask&1)!=0,(mask&2)!=0,(mask&4)!=0);
    }
    PlatformOnboardingService.OnboardingDetail detail(){
        return PlatformOnboardingService.describe(9L,"M9","Merchant9",jdbc.queryForObject("SELECT status FROM merchant WHERE id=9",Integer.class),true,true,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=9",Long.class)>0,"v1");
    }
    PlatformOnboardingService.OnboardingDetail initialize(OpeningOnboardingTx owner){
        if(!owner.initializeDefaults(staff))jdbc.update("INSERT INTO member_level_config(id,merchant_id,level) VALUES(10,9,1)");
        var audit=new PlatformOperationLog();audit.setId(ids.nextId());audit.setUserId(41L);audit.setModule("onboard");audit.setAction("advance");audit.setTargetType("merchant");audit.setTargetId(9L);audit.setMerchantId(9L);audit.setImpersonate(0);audit.setBeforeJson("{\"step\":4}");audit.setAfterJson("{\"step\":5}");audit.setIp("author");
        jdbc.update("INSERT INTO platform_operation_log VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",audit.getId(),41L,"onboard","advance","merchant",9L,9L,0,audit.getBeforeJson(),audit.getAfterJson(),"author",null);owner.registerAdvanceAudit(audit);
        return detail();
    }
    @AfterEach void close(){binding.close();jdbc.execute("SHUTDOWN");UserContext.clear();TenantContext.clear();}

    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15})
    void stepFiveIntentNeverBecomesOpenAcrossAllWriterModes(int mask){
        jdbc.update("INSERT INTO member_level_config(id,merchant_id,level) VALUES(10,9,1)");var owner=owner(mask);
        var result=owner.advance(9L,staff,"author",new OnboardingAdvanceCommand(KEY,5,Action.CONFIRM_DEPLOY),()->{fail("old deploy command executed business work");return null;});
        assertEquals("STEP_CHANGED",result.outcome());assertEquals(6,result.detail().currentStep());assertEquals(Action.CONFIRM_DEPLOY,result.action());assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=9",Integer.class));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_commit",Integer.class));
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15})
    void initializedReceiptReplaysAfterNewOwnerAndNeverOpens(int mask)throws Exception{
        var owner=owner(mask);var command=new OnboardingAdvanceCommand(KEY,4,Action.INITIALIZE);
        var first=owner.advance(9L,staff,"author",command,()->initialize(owner));assertEquals("SUCCEEDED",first.outcome());assertEquals(6,first.detail().currentStep());
        var restarted=owner(mask);var replay=restarted.advance(9L,staff,"author",command,()->{fail("receipt replay reran action");return null;});assertEquals(first,replay);
        assertEquals(first,restarted.advanceResult(9L,KEY).result());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_commit",Integer.class));assertNull(jdbc.queryForObject("SELECT expire_at FROM idempotent_commit",Object.class));assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=9",Integer.class));
        assertEquals(1000,assertThrows(BizException.class,()->restarted.advance(9L,staff,"author",new OnboardingAdvanceCommand(KEY,6,Action.OPEN),()->null)).getCode());
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("target/cr02-fixtures"));java.nio.file.Files.writeString(java.nio.file.Path.of("target/cr02-fixtures/opening-result.json"),json.writeValueAsString(com.dining.saas.common.Result.ok(first)));
    }
    @ParameterizedTest @ValueSource(ints={0,15})
    void receiptWriteFailureRollsBackOriginalOwnerAndSameIntentCanRetry(int mask){
        var owner=owner(mask);var command=new OnboardingAdvanceCommand(KEY,4,Action.INITIALIZE);
        jdbc.execute("ALTER TABLE idempotent_commit ADD CONSTRAINT inject_receipt_failure CHECK (biz_type <> 'platform:onboarding:advance')");
        var failure=assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->owner.advance(9L,staff,"author",command,()->initialize(owner)));
        assertTrue(failure.getMostSpecificCause().getMessage().toLowerCase().contains("inject_receipt_failure"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config",Integer.class));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role",Integer.class));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log",Integer.class));
        jdbc.execute("ALTER TABLE idempotent_commit DROP CONSTRAINT inject_receipt_failure");assertEquals("SUCCEEDED",owner.advance(9L,staff,"author",command,()->initialize(owner)).outcome());
    }
    @Test void currentPermissionAndActorScopeProtectReadback(){
        var owner=owner(0);var command=new OnboardingAdvanceCommand(KEY,4,Action.INITIALIZE);owner.advance(9L,staff,"author",command,()->initialize(owner));
        UserContext.get().setUserId(42L);assertEquals("NOT_FOUND",owner.advanceResult(9L,KEY).state());UserContext.get().setUserId(41L);
        doThrow(new BizException(2003,"revoked")).when(access).read("onboard:operate");assertEquals(2003,assertThrows(BizException.class,()->owner.advanceResult(9L,KEY)).getCode());
    }
    @Test void missingBodyAndMismatchedCommandAreRejectedBeforeOwner(){
        assertThrows(BizException.class,()->new OnboardingAdvanceCommand(KEY,5,Action.OPEN));assertThrows(BizException.class,()->new OnboardingAdvanceCommand(null,4,Action.INITIALIZE));
        var owner=owner(0);assertEquals(1001,assertThrows(BizException.class,()->owner.advance(9L,staff,"author",()->null)).getCode());
    }
    @ParameterizedTest @ValueSource(ints={0,15})
    void explicitOpenRetainsOwnerAuditAndReceipt(int mask){
        jdbc.update("INSERT INTO member_level_config(id,merchant_id,level) VALUES(10,9,1)");var owner=owner(mask);
        var result=owner.advance(9L,staff,"author",new OnboardingAdvanceCommand(KEY,6,Action.OPEN),()->{
            owner.planOpen();jdbc.update("UPDATE merchant SET status=1 WHERE id=9");
            var audit=new PlatformOperationLog();audit.setId(ids.nextId());audit.setUserId(41L);audit.setModule("onboard");audit.setAction("advance");audit.setTargetType("merchant");audit.setTargetId(9L);audit.setMerchantId(9L);audit.setImpersonate(0);audit.setBeforeJson("{\"step\":6}");audit.setAfterJson("{\"step\":6}");audit.setIp("author");
            jdbc.update("INSERT INTO platform_operation_log VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",audit.getId(),41L,"onboard","advance","merchant",9L,9L,0,audit.getBeforeJson(),audit.getAfterJson(),"author",null);owner.registerAdvanceAudit(audit);return detail();
        });assertEquals("SUCCEEDED",result.outcome());assertTrue(result.detail().completed());assertEquals(1,jdbc.queryForObject("SELECT status FROM merchant WHERE id=9",Integer.class));
    }
    @Test void currentDeployStillPendingReturnsNotReady(){
        jdbc.update("INSERT INTO member_level_config(id,merchant_id,level) VALUES(10,9,1)");jdbc.update("UPDATE merchant_miniapp SET deployed_version=NULL");
        var result=owner(15).advance(9L,staff,"author",new OnboardingAdvanceCommand(KEY,5,Action.CONFIRM_DEPLOY),()->{fail("pending deployment cannot execute");return null;});assertEquals("NOT_READY",result.outcome());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_commit",Integer.class));
    }
    @Test void actualHttpRouteRequiresBody()throws Exception{
        var business=mock(PlatformOnboardingService.class);var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new com.dining.saas.module.platform.controller.PlatformOnboardingController(business,access)).setControllerAdvice(new com.dining.saas.common.GlobalExceptionHandler()).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/platform/onboarding/9/advance").contentType("application/json")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value(1000));verifyNoInteractions(business);
    }

}
