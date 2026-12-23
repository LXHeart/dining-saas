package com.dining.saas;

import com.dining.saas.security.MerchantAccess;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MerchantAccessTest {
    @Test void missingOrUnknownStatusNeverBecomesAnEnabledMerchant() {
        assertFalse(MerchantAccess.permitsOrdinaryIdentity(null));
        for (int status : new int[]{-1, 0, 2, 4, Integer.MAX_VALUE})
            assertFalse(MerchantAccess.permitsOrdinaryIdentity(status));
        assertTrue(MerchantAccess.permitsOrdinaryIdentity(1));
        assertTrue(MerchantAccess.permitsOrdinaryIdentity(3));
    }
}
