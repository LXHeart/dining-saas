package com.dining.saas;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

/** Initial red evidence on the frozen baseline production code (T-RESUME-PLATFORM-20261111 step 1):
 * the five platform commands carry no deployment gate, while the already-gated ONBOARD command
 * passes under the same synthetic launch and real HTTP path. SYNTHETIC_TEST_ONLY: the gate, session,
 * physical binding and owner stay real; only issuance is bypassed. This class never proves that a
 * real production launch exists. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=false","dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false"})
class OpeningPlatformEntryRedTest extends OpeningWriterW2Fixture {
    @Autowired JdbcTemplate jdbc;
    @Override boolean useSyntheticCreationLaunch(){return false;}

    /** Facility control: ONBOARD is already gated and must succeed with the synthetic session installed. */
    @Test void facilityControlOnboardAlreadyGatedPassesUnderSyntheticLaunch(){
        creationLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(creationGate,jdbc);
        JsonNode created=ok(send("ONBOARD"));
        long tenant=created.path("id").asLong();
        assertTrue(tenant>0);
        captureNewTenant();
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,tenant));
    }

    /** Gap 1: advance (INIT) proceeds although the installed permit entryScope has no platform entry. */
    @Test void advanceProceedsWithoutPlatformEntryInPermitScope(){
        creationLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(creationGate,jdbc);
        ok(send("INIT"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Integer.class,M));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));
        assertEquals(2,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
    }

    /** Gap 2: status (REJECT) proceeds with no deployment session installed at all. */
    @Test void rejectProceedsWithNoDeploymentSession(){
        ok(send("REJECT"));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        assertEquals("本地拒绝验证",jdbc.queryForObject("SELECT remark FROM merchant WHERE id=?",String.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE merchant_id=? AND action='reject'",Integer.class,M));
    }
}
