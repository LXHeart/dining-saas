package com.dining.saas;

import com.dining.saas.module.platform.service.*;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.service.OpeningStaffWriterTx;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2ResponseTest extends OpeningWriterW2Cases {
    @Autowired OpeningStaffWriterTx staff;
    @Autowired PlatformMerchantService merchants;
    @Autowired PlatformOnboardingService onboarding;
    void actor(){var u=new CurrentUser();u.setUserId(P);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);}
    Merchant createWork(){var r=new PlatformMerchantService.OnboardRequest();r.setName(NAME);r.setContractMode("DRAFT_ONLY");r.setAdminUsername("owner");r.setAdminPassword("Local-W2-test-password");Merchant m=ReflectionTestUtils.invokeMethod((Object)AopTestUtils.getUltimateTargetObject(merchants),"onboardWork",r,"local");attemptedTenants.add(m.getId());return m;}
    PlatformOnboardingService.OnboardingDetail advanceWork(){return ReflectionTestUtils.invokeMethod((Object)AopTestUtils.getUltimateTargetObject(onboarding),"advanceWork",M,"local");}
    @ParameterizedTest @ValueSource(strings={"status","name","plan"})
    void bootstrapRejectsSameInstanceWithFalsePublicFields(String field){
        actor();var before=snapshot();assertThrows(RuntimeException.class,()->staff.platformCreate("local",()->{Merchant m=createWork();switch(field){case "status"->m.setStatus(1);case "name"->m.setName("虚假响应");default->m.setPlanCode("not-saved");}return m;}));
        assertEquals(1,attemptedTenants.size());attemptedTenants.forEach(this::assertTenantAbsent);assertEquals(before,snapshot());
    }
    @ParameterizedTest @CsvSource({"INIT,blocking","INIT,steps","OPEN,blocking","OPEN,steps"})
    void advanceRejectsIncorrectWholeResponse(String op,String field){
        prepare(op);actor();var before=snapshot();var reached=new AtomicBoolean();assertThrows(RuntimeException.class,()->staff.platformAdvance(M,"local",()->{
            var d=advanceWork();reached.set(true);return new PlatformOnboardingService.OnboardingDetail(d.merchantId(),d.merchantNo(),d.name(),d.merchantStatus(),d.currentStep(),d.completed(),field.equals("blocking")?"虚假阻塞":d.blockingReason(),field.equals("steps")?List.of():d.steps());
        }));assertTrue(reached.get());assertEquals(before,snapshot());
    }
    @Test void sourceHookCannotMutateTheSealedBootstrapResponseThroughOldAlias(){
        actor();var original=new AtomicReference<Merchant>();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){original.get().setStatus(1);original.get().setName("source-tail-alias");}};
        var result=staff.platformCreate("local",()->{var m=createWork();original.set(m);return m;});OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertEquals(2,result.getStatus());assertEquals(NAME,result.getName());assertNotSame(original.get(),result);assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,result.getId()));
    }
    @Test void orphanAssertionFindsChildEvenWhenParentDoesNotExist(){
        long id=M+900;assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Long.class,id));attemptedTenants.add(id);
        jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id) VALUES(?,0,NULL)",id);
        assertThrows(AssertionError.class,()->assertTenantAbsent(id));jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",id);assertTenantAbsent(id);
    }
}
