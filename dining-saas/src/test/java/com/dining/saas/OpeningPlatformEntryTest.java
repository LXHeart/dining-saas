package com.dining.saas;

import com.dining.saas.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** Author tests for the platform advance/status gate wiring (T-RESUME-PLATFORM-20261111):
 * missing deployment session, entry outside the permit scope and mid-command write-lease revocation
 * must refuse every platform command with zero SQL and zero commit; identity drift inside the work
 * callback cannot be re-washed. SYNTHETIC_TEST_ONLY issuance bypass; the gate, session, physical
 * binding and owner stay real. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningPlatformEntryTest extends OpeningWriterW2Fixture {
    @Autowired JdbcTemplate jdbc;

    private void detachLaunch(){if(creationLaunch!=null){creationLaunch.close();creationLaunch=null;}}

    private static void assertZeroWriteSql(String op){assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")||q.contains("opening_source_revision")||q.contains("merchant_entitlement_guard")),op);}

    @Test void missingDeploymentSessionRefusesEveryPlatformCommandWithoutAnyWriteSql(){
        detachLaunch();
        for(String op:List.of("INIT","OPEN","DISABLE","ENABLE","REJECT")){
            prepare(op);var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            assertNotEquals(0,send(op).path("code").asInt(),op);
            OpeningWriterW1aTest.tracing=false;assertZeroWriteSql(op);
            assertEquals(before,snapshot(),op);
        }
    }

    @Test void entryOutsidePermitScopeIsRejectedBeforeAnyWriteSql(){
        detachLaunch();
        creationLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(creationGate,jdbc,
                List.of("AdminAccountService.update","ShopResourceService.create","TableConfigService.createTable"));
        for(String op:List.of("INIT","OPEN","DISABLE","ENABLE","REJECT")){
            prepare(op);var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            assertNotEquals(0,send(op).path("code").asInt(),op);
            OpeningWriterW1aTest.tracing=false;assertZeroWriteSql(op);
            assertEquals(before,snapshot(),op);
        }
    }

    @Test void writeLeaseRevocationDuringAdvanceRefusesCommit(){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_role")&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();};
        assertNotEquals(0,send("INIT").path("code").asInt());
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
    }

    @Test void identityDriftDuringStatusWorkCannotBeRewashed(){
        prepare("DISABLE");var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE merchant")&&hit.compareAndSet(false,true)){
            var u=new CurrentUser();u.setUserId(P+500);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);}};
        assertNotEquals(0,send("DISABLE").path("code").asInt());
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        assertEquals(1,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
    }

    @Test void validPermitAdvanceInitStillAdvancesOnlyServiceDomain(){
        prepare("INIT");var other=sources(N);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send("INIT"));OpeningWriterW1aTest.tracing=false;
        var expected=new java.util.ArrayList<Map<String,Object>>();expected.add(Map.of("scope_type","TENANT","scope_id",M,"domain","SERVICE","revision",8L));expected.add(Map.of("scope_type","TENANT","scope_id",M,"domain","STAFF","revision",9L));
        assertEquals(expected,sources(M));assertEquals(other,sources(N));
        int first=-1;for(int i=0;i<OpeningWriterW1aTest.SQL.size();i++)if(OpeningWriterW1aTest.SQL.get(i).contains("opening_source_revision")&&OpeningWriterW1aTest.SQL.get(i).contains(" FOR ")){first=i;break;}
        assertTrue(first>=0);for(String q:OpeningWriterW1aTest.SQL.subList(first,OpeningWriterW1aTest.SQL.size()))assertTrue(q.contains("opening_source_revision"),q);
    }
}
