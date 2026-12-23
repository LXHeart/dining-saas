package com.dining.saas;

import com.dining.saas.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** Independent QA complement for T-RESUME-PLATFORM-20261111 (tracked/true mode, real HTTP):
 * identity drift injected during the INIT work callback cannot be re-washed and must refuse the
 * whole tracked advance commit (the status-side counterpart is covered by OpeningPlatformEntryTest).
 * SYNTHETIC_TEST_ONLY: the gate, session, physical binding and owner stay real; only issuance is
 * bypassed. This class never proves that a real production launch exists. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningPlatformQaTrackedEntryTest extends OpeningWriterW2Fixture {
    @Autowired JdbcTemplate jdbc;

    @Test void trackedAdvanceIdentityDriftMidWorkRefusesCommit(){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_role")&&hit.compareAndSet(false,true)){
            var u=new CurrentUser();u.setUserId(P+500);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);}};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertNotEquals(0,send("INIT").path("code").asInt());
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());
        assertEquals(before,snapshot());
        assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Integer.class,M));
    }
}
