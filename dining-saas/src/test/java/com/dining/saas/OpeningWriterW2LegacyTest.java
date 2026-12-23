package com.dining.saas;

import com.dining.saas.module.platform.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=false","dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false"})
class OpeningWriterW2LegacyTest extends OpeningWriterW2Fixture {
    @Autowired PlatformTransactionManager manager;
    @Autowired PlatformMerchantService merchants;
    @Autowired PlatformOnboardingService onboarding;
    void actor(){var u=new CurrentUser();u.setUserId(P);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);}
    void direct(String op){switch(op){case "DISABLE"->merchants.disable(M,"旧路径验证","local");case "ENABLE"->merchants.enable(M,"local");default->onboarding.reject(M,"旧路径验证","local");}}
    @ParameterizedTest @CsvSource({"DISABLE,RC","ENABLE,RC","REJECT,RC"})
    void legacyStatusJoinsOriginalConnectionAndOuterRollback(String op,String isolation){
        prepare(op);actor();TenantContext.setTenantId(N);var before=snapshot();var expected=new AtomicLong();var observed=new AtomicLong();var tx=new TransactionTemplate(manager);tx.setIsolationLevel(isolation.equals("RC")?TransactionDefinition.ISOLATION_READ_COMMITTED:TransactionDefinition.ISOLATION_DEFAULT);
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO platform_operation_log"))observed.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));};OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        tx.executeWithoutResult(t->{expected.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));direct(op);t.setRollbackOnly();});OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(observed.get()>0);assertEquals(expected.get(),observed.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")));assertEquals(before,snapshot());assertEquals(N,TenantContext.peekTenantId());
    }
    /** The gated legacy path needs an actual non-read-only READ_COMMITTED transaction (the STAFF unsupported-outer semantics). */
    @ParameterizedTest @ValueSource(strings={"DISABLE","ENABLE","REJECT"})
    void legacyStatusRejectsNonReadCommittedOuterTransaction(String op){
        prepare(op);actor();TenantContext.setTenantId(N);var before=snapshot();var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_DEFAULT);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(t->direct(op)));OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.isEmpty());assertEquals(before,snapshot());assertEquals(N,TenantContext.peekTenantId());
    }
    /** The gated legacy advance (INIT) commits under a valid permit with the original zero-source semantics. */
    @Test void legacyAdvanceCommitsUnderValidPermitWithZeroSourceSql(){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send("INIT"));OpeningWriterW1aTest.tracing=false;
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Integer.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE merchant_id=? AND action='advance'",Integer.class,M));
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")||q.contains("merchant_entitlement_guard")));
    }
    @ParameterizedTest @ValueSource(strings={"DISABLE","ENABLE","REJECT"})
    void legacyStatusCommitsWithoutAnyServiceSourceAccess(String op){
        prepare(op);var original=sources(M);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send(op));OpeningWriterW1aTest.tracing=false;
        assertEquals(original,sources(M));assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")||q.contains("merchant_entitlement_guard")));
        assertEquals(op.equals("ENABLE")?1:0,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));assertEquals(op.equals("REJECT")?0:1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE merchant_id=?",Integer.class,M));
    }
}
