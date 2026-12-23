package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Controlled transaction-local fault after the unchanged real work, not a substituted business bean.
 * Login and post-rollback positive control use HTTP; fault injection enters the real status owner directly. */
class OptQaRepair02LegacyFinalVerifyTest extends OptQaRepair02Support {
    static ConfigurableApplicationContext app;
    static Map<String,Object> protectedBefore;
    @BeforeAll static void startApp()throws Exception {
        app=start(Map.of());assertFalse(app.getBean(OpeningOnboardingTx.class).serviceEnabled());
        protectedBefore=protectedFacts();save("protected-before",protectedBefore);
    }
    @AfterAll static void stop()throws Exception {
        try {if(protectedBefore!=null)preserved(protectedBefore);} finally {if(app!=null)app.close();event("REPAIR02_STOP",Map.of("httpPort",port,"retainedOwnFixtures",true));}
    }
    @Test void realLegacyWorkThenFinalVerifyRejectionRollsBackStateAuditTokensAndGrant()throws Exception {
        for(String action:List.of("disable","reject")) {
            var p=OptQaPlatformHttpIntegrationTest.platform(false,action.equals("reject")?"onboard:operate":"merchant:disable");
            var t=OptQaRepair02LegacyAuthorityTest.target(action.equals("reject")?2:1);
            var before=OptQaRepair02LegacyAuthorityTest.facts(t);var observed=new AtomicReference<Map<String,Object>>();
            var jdbc=app.getBean(JdbcTemplate.class);var jwt=app.getBean(JwtUtil.class);
            Object bean=action.equals("reject")?app.getBean(PlatformOnboardingService.class):app.getBean(PlatformMerchantService.class);
            Object realWorkTarget=AopTestUtils.getUltimateTargetObject(bean);
            var command=action.equals("reject")?OpeningServiceParticipant.Command.REJECT:OpeningServiceParticipant.Command.DISABLE;
            UserContext.set(jwt.toCurrentUser(jwt.parse(p.token())));
            BizException failure;
            try {
                failure=assertThrows(BizException.class,()->app.getBean(OpeningOnboardingTx.class).status(t.merchant(),command,"repair02 final verify","127.0.0.1",()->{
                    // Execute exactly the existing private work called by the public production service.
                    ReflectionTestUtils.invokeMethod(realWorkTarget,action+"Work",t.merchant(),"repair02 final verify","127.0.0.1");
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertEquals(0,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,t.merchant()));
                    assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE merchant_id=?",Integer.class,t.merchant()));
                    long token=jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Long.class,t.admin());
                    assertEquals(action.equals("disable")?1:0,token);
                    assertEquals(before,OptQaRepair02LegacyAuthorityTest.facts(t),"Uncommitted real work must not be externally visible");
                    var inTx=new LinkedHashMap<String,Object>();inTx.put("connectionId",jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));inTx.put("isolation",jdbc.queryForObject("SELECT @@transaction_isolation",String.class));
                    inTx.put("status",0);inTx.put("auditCount",1);inTx.put("tokenVersion",token);inTx.put("workReturned",true);
                    assertEquals(1,jdbc.update("DELETE FROM platform_role_permission WHERE role_id=?",p.role()));
                    inTx.put("grantCountAfterControlledFault",jdbc.queryForObject("SELECT COUNT(*) FROM platform_role_permission WHERE role_id=?",Integer.class,p.role()));
                    observed.set(inTx);
                    // Return normally. The next production statement is authority.verify(), which must reject.
                }));
            } finally {UserContext.clear();TenantContext.clear();}
            assertNotNull(observed.get(),"Must reach real work completion before controlled fault");assertEquals(2003,failure.getCode());
            assertTrue(Arrays.stream(failure.getStackTrace()).anyMatch(x->x.getClassName().equals("com.dining.saas.security.PlatformActionAccess$Locked")&&x.getMethodName().equals("verify")),"Failure must originate in final Locked.verify");
            assertEquals(before,OptQaRepair02LegacyAuthorityTest.facts(t));
            assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM platform_role_permission WHERE role_id=?",Integer.class,p.role()),"Injected deletion rolls back too");
            event("AD004_REAL_LEGACY_FINAL_VERIFY_ROLLBACK",Map.of("action",action,"target",t,"role",p.role(),"inTransactionWorkObservation",observed.get(),"exceptionCode",failure.getCode(),"stack",Arrays.stream(failure.getStackTrace()).map(Object::toString).toList(),"externalAfterRollback",OptQaRepair02LegacyAuthorityTest.facts(t),"boundary","direct actual status owner with original private work; grant deletion is controlled fault; no HTTP claim for injected call"));
            ok(OptQaRepair02LegacyAuthorityTest.action(action,p,t));
            var after=OptQaRepair02LegacyAuthorityTest.facts(t);assertEquals(0,number((Map<String,Object>)after.get("merchant"),"status"));assertEquals(1,((List<?>)after.get("audit")).size());
            event("AD004_ROLLBACK_THEN_HTTP_POSITIVE",Map.of("action",action,"target",t,"after",after));
        }
    }
}
