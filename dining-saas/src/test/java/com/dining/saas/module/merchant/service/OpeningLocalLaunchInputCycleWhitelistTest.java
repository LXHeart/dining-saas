package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** DEV-ENV-20261119-01 AD-01 targeted test (architecture §3⑫): the launcher input frame cycleId
 *  whitelist is exactly CYCLE ∨ ACCEPTANCE_CYCLE; every third state is structurally rejected.
 *  Expectations come from the spec, not from the frame under test. */
class OpeningLocalLaunchInputCycleWhitelistTest {
    private static final String LAUNCH_ID="c0ffee00-0000-4000-8000-00000000c001";
    private static final String WRITE_RECORD_ID="c0ffee00-0000-4000-8000-00000000c002";
    private static final String SHA="0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20";
    private static final String CONTROL_ROOT="/Users/LXH/.codex/y2-local-control";

    private static OpeningLocalLaunchInput frame(String cycleId) {
        return new OpeningLocalLaunchInput(1,cycleId,LAUNCH_ID,CONTROL_ROOT,"packages/"+SHA+".jar",
                WRITE_RECORD_ID,null,SHA,null,SHA,SHA);
    }

    @Test
    void acceptanceFrameWithAcceptanceCycleValidates() {
        assertEquals("ENV-ACC-20261119-01",ACCEPTANCE_CYCLE);
        OpeningLocalLaunchInput.validate(frame(ACCEPTANCE_CYCLE));
    }

    @Test
    void profileFrameRemainsCycleOnly() {
        OpeningLocalLaunchInput.validate(frame(CYCLE));
    }

    @ParameterizedTest
    @ValueSource(strings={"PROFILE","DEV-SAAS-20261108-02","dev-saas-20261108-01","ENV-acc-20261119-01",""})
    void thirdCycleStateIsStructurallyRejected(String cycleId) {
        BizException rejected=assertThrows(BizException.class,()->OpeningLocalLaunchInput.validate(frame(cycleId)));
        assertEquals(3013,rejected.getCode());
    }

    @Test
    void nullCycleIsRejected() {
        assertEquals(3013,assertThrows(BizException.class,()->OpeningLocalLaunchInput.validate(frame(null))).getCode());
    }
}
