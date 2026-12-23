package com.dining.saas;

import com.dining.saas.module.merchant.service.*;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
abstract class OpeningWriterW2ProtocolCases extends OpeningWriterW2Cases {
    @Autowired PlatformTransactionManager manager;
    @Autowired OpeningWriterTx resources;
    @Autowired OpeningStaffWriterTx staff;
    @Autowired OpeningTableWriterTx tables;
    @Autowired OpeningOnboardingTx owner;
    @Autowired OpeningSourceTx source;
    @Autowired PlatformMerchantService merchants;
    @Autowired PlatformOnboardingService onboarding;
    CurrentUser actor(){var u=new CurrentUser();u.setUserId(P);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);return u;}
    PlatformMerchantService.OnboardRequest request(){var r=new PlatformMerchantService.OnboardRequest();r.setName(NAME);r.setContractMode("DRAFT_ONLY");r.setAdminUsername("owner");r.setAdminPassword("Local-W2-test-password");return r;}
    void direct(String op){switch(op){case "ONBOARD"->merchants.onboard(request(),"local");case "INIT","OPEN"->onboarding.advance(M,"local");case "REJECT"->onboarding.reject(M,"本地拒绝验证","local");case "DISABLE"->merchants.disable(M,"本地停用验证","local");default->merchants.enable(M,"local");}}
    @ParameterizedTest @ValueSource(strings={"ONBOARD","INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void outerTransactionRejectedBeforeBusinessAndTenantFrameRestored(String op){
        prepare(op);actor();TenantContext.setTenantId(N);var before=snapshot();var tx=new TransactionTemplate(manager);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(t->direct(op)));OpeningWriterW1aTest.tracing=false;assertTrue(OpeningWriterW1aTest.SQL.isEmpty());assertEquals(N,TenantContext.peekTenantId());assertEquals(before,snapshot());
        if(op.equals("ONBOARD")){
            // Current bootstrap contract: a foreign ambient tenant frame is rejected at the creation-entry identity guard before any business SQL;
            // the fresh attempt therefore runs on a clean frame (advance/status commands re-point the frame themselves via the tenant parameter).
            var refused=assertThrows(com.dining.saas.common.BizException.class,()->direct(op));
            assertEquals("开通目标已变化",refused.getMessage());assertEquals(N,TenantContext.peekTenantId());assertEquals(before,snapshot());
            TenantContext.clear();
        }
        direct(op);assertEquals(op.equals("ONBOARD")?null:N,TenantContext.peekTenantId());
    }
    static Stream<Arguments> misuse(){return Stream.of("BUSINESS","SOURCE").flatMap(phase->Stream.of("resource","staff","table","platform-null","source-extra","tenant","identity").map(kind->Arguments.of(phase,kind)));}
    @ParameterizedTest @MethodSource("misuse")
    void swallowedCrossOwnerAndIdentityMisuseCannotCommit(String phase,String kind){
        var before=snapshot();var hit=new AtomicBoolean();String marker=phase.equals("BUSINESS")?"INSERT INTO platform_operation_log":"UPDATE opening_source_revision";
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith(marker)&&hit.compareAndSet(false,true))try{switch(kind){
            case "resource"->com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resourceCommand(resources,null);case "staff"->staff.write(null);case "table"->tables.createArea(null,null);
            case "platform-null"->staff.platformAdvance(null,null);case "source-extra"->source.plan(M).advance(new OpeningSourceTx.Key(M,"TENANT",M,"PAYMENT"));
            case "tenant"->TenantContext.setTenantId(N);default->UserContext.clear();
        }}catch(RuntimeException ignored){}};
        assertNotEquals(0,send("INIT").path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(send("INIT"));
    }
    @ParameterizedTest @ValueSource(strings={"INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void oldTenantWithoutGuardRetainsOriginalManagementAbility(String op){
        prepare(op);jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);ok(send(op));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant_entitlement_guard WHERE merchant_id=?",Integer.class,M));assertEquals(8L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,M));
    }
    @ParameterizedTest @CsvSource({"0,3013","-1,3013","9223372036854775807,3013","9223372036854775806,3014"})
    void invalidAndExhaustedServiceSourceRollsBack(long revision,int code){jdbc.update("UPDATE opening_source_revision SET revision=? WHERE merchant_id=? AND domain='SERVICE'",revision,M);var before=snapshot();assertEquals(code,send("INIT").path("code").asInt());assertEquals(before,snapshot());}
    @ParameterizedTest @CsvSource({"token,2001","disabled,2001","permission,2003"})
    void livePlatformPermissionsAreRequiredAndPositiveRetrySucceeds(String kind,int code){
        switch(kind){case "token"->jdbc.update("UPDATE platform_user SET token_version=1 WHERE id=?",P);case "disabled"->jdbc.update("UPDATE platform_user SET status=0 WHERE id=?",P);default->jdbc.update("UPDATE platform_role SET is_super=0 WHERE id=?",R);}
        var before=snapshot();assertEquals(code,send("INIT").path("code").asInt());assertEquals(before,snapshot());
        jdbc.update("UPDATE platform_user SET token_version=0,status=1 WHERE id=?",P);jdbc.update("UPDATE platform_role SET is_super=1 WHERE id=?",R);ok(send("INIT"));
    }
    @ParameterizedTest @ValueSource(strings={"guard","admin","audit-missing","audit-actor","audit-target","audit-value","audit-ip"})
    void unplannedChangesToFactsAndAuditAbortBeforeSource(String kind){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true))switch(kind){
            case "guard"->jdbc.update("UPDATE merchant_entitlement_guard SET version=7 WHERE merchant_id=?",M);
            case "admin"->jdbc.update("UPDATE admin_user SET password_hash='unplanned' WHERE merchant_id=?",M);
            case "audit-missing"->jdbc.update("DELETE FROM platform_operation_log WHERE user_id=?",P);
            case "audit-actor"->jdbc.update("UPDATE platform_operation_log SET user_id=? WHERE merchant_id=?",P+1,M);
            case "audit-target"->jdbc.update("UPDATE platform_operation_log SET target_id=? WHERE user_id=?",N,P);
            case "audit-value"->jdbc.update("UPDATE platform_operation_log SET after_json='{}' WHERE user_id=?",P);
            default->jdbc.update("UPDATE platform_operation_log SET ip='unplanned' WHERE user_id=?",P);
        }};
        assertNotEquals(0,send("INIT").path("code").asInt());OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")&&(q.contains(" FOR ")||!q.startsWith("SELECT "))));assertEquals(before,snapshot());ok(send("INIT"));
    }
    @ParameterizedTest @ValueSource(strings={"guard","admin","extra-admin","shop"})
    void bootstrapWithoutStaffFlagStillRequiresCompletePrivateState(String kind){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true)){
            captureNewTenant();long id=TenantContext.getTenantId();switch(kind){case "guard"->jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",id);case "admin"->jdbc.update("DELETE FROM admin_user WHERE merchant_id=?",id);case "extra-admin"->jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode) VALUES(?,?,'extra','unused','extra',1,1,'ALL')",M+90,id);default->jdbc.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'unplanned',1)",M+91,id);}
        }};assertNotEquals(0,send("ONBOARD").path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());assertEquals(1,attemptedTenants.size());attemptedTenants.forEach(this::assertTenantAbsent);ok(send("ONBOARD"));
    }
    @Test void emptyRejectReasonKeepsOriginalMissingParameterCode(){var before=snapshot();assertEquals(1001,call(HttpMethod.POST,"/platform/onboarding/"+M+"/reject",Map.of("reason"," ")).path("code").asInt());assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"反斜杠\\n","双引号\"原因","实际\t制表\n换行"})
    void rejectionPreservesLegalReasonAndDoesNotRevokeCredentials(String reason){
        var tokens=jdbc.queryForList("SELECT token_version,authorization_version FROM admin_user WHERE merchant_id=? ORDER BY id",M);ok(call(HttpMethod.POST,"/platform/onboarding/"+M+"/reject",Map.of("reason",reason)));
        assertEquals(reason,jdbc.queryForObject("SELECT remark FROM merchant WHERE id=?",String.class,M));assertEquals(tokens,jdbc.queryForList("SELECT token_version,authorization_version FROM admin_user WHERE merchant_id=? ORDER BY id",M));
        try{assertEquals(reason,json.readTree(jdbc.queryForObject("SELECT after_json FROM platform_operation_log WHERE user_id=? AND action='reject'",String.class,P)).path("reason").asText());}catch(Exception e){throw new AssertionError(e);}
    }
}

class OpeningWriterW2ProtocolTest extends OpeningWriterW2ProtocolCases {}
