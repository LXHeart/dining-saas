package com.dining.saas;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** Independent QA complement for T-RESUME-PLATFORM-20261111 (legacy/false mode, real HTTP):
 * no deployment session, foreign entry scope and mid-command write-lease revocation must refuse
 * the legacy platform commands with zero committed business SQL; a legal legacy REJECT persists
 * reason/actor/target auditable rows without touching credentials. SYNTHETIC_TEST_ONLY: the gate,
 * session, physical binding and owner stay real; only issuance is bypassed. This class never
 * proves that a real production launch exists. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=false","dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false"})
class OpeningPlatformQaLegacyEntryTest extends OpeningWriterW2Fixture {
    @Autowired JdbcTemplate jdbc;

    private void detachLaunch(){if(creationLaunch!=null){creationLaunch.close();creationLaunch=null;}}

    private static void assertZeroWriteSql(String op){assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")||q.contains("opening_source_revision")||q.contains("opening_source_coverage")),op);}

    /** Legacy advance (INIT) with no deployment session at all: refused before any business SQL. */
    @Test void legacyAdvanceWithoutDeploymentSessionIsRejectedOverHttp(){
        detachLaunch();
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertNotEquals(0,send("INIT").path("code").asInt());
        OpeningWriterW1aTest.tracing=false;assertZeroWriteSql("legacy INIT no session");
        assertEquals(before,snapshot());
        assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Integer.class,M));
    }

    /** Legacy status commands with a session whose entryScope has no platform entry: refused. */
    @Test void legacyStatusWithForeignEntryScopeIsRejectedOverHttp(){
        detachLaunch();
        creationLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(creationGate,jdbc,
                List.of("AdminAccountService.update","ShopResourceService.create","TableConfigService.createTable"));
        for(String op:List.of("DISABLE","ENABLE","REJECT")){
            prepare(op);var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            assertNotEquals(0,send(op).path("code").asInt(),op);
            OpeningWriterW1aTest.tracing=false;assertZeroWriteSql(op);
            assertEquals(before,snapshot(),op);
        }
    }

    /** Revoking the legacy write lease mid-INIT refuses the whole legacy command commit. */
    @Test void legacyAdvanceWriteLeaseRevocationRefusesCommit(){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_role")&&hit.compareAndSet(false,true))creationLaunch.revokeWrite();};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertNotEquals(0,send("INIT").path("code").asInt());
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());
        assertEquals(before,snapshot());
        assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Integer.class,M));
    }

    /** Legal legacy REJECT over HTTP persists reason/actor/target rows and keeps credentials. */
    @Test void legacyRejectPersistsLegalReasonActorAndTarget(){
        String reason="QA遗留\n换行\"引号";
        var tokens=jdbc.queryForList("SELECT token_version,authorization_version FROM admin_user WHERE merchant_id=? ORDER BY id",M);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        JsonNode data=ok(call(HttpMethod.POST,"/platform/onboarding/"+M+"/reject",Map.of("reason",reason)));
        OpeningWriterW1aTest.tracing=false;
        assertEquals(0,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        assertEquals(reason,jdbc.queryForObject("SELECT remark FROM merchant WHERE id=?",String.class,M));
        assertEquals(tokens,jdbc.queryForList("SELECT token_version,authorization_version FROM admin_user WHERE merchant_id=? ORDER BY id",M));
        Map<String,Object> audit=jdbc.queryForMap("SELECT user_id,target_id,merchant_id,after_json FROM platform_operation_log WHERE merchant_id=? AND action='reject' ORDER BY id DESC LIMIT 1",M);
        assertEquals(P,((Number)audit.get("user_id")).longValue());
        assertEquals(M,((Number)audit.get("target_id")).longValue());
        try{assertEquals(reason,json.readTree((String)audit.get("after_json")).path("reason").asText());}catch(Exception e){throw new AssertionError(e);}
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")||q.contains("opening_source_coverage")),"legacy REJECT must not touch source tables");
    }
}
