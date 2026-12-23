package com.dining.saas;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Repair-02 independent observations. Old financial objects are strictly read-only. */
class OptQaRepair02Support extends OptQaSupport {
    static Map<String,Object> protectedFacts() {
        var j=fresh();var r=new LinkedHashMap<String,Object>();
        r.put("pending",j.queryForList("SELECT * FROM refund_order WHERE refund_no IN ('R562496babc6a5606c7f3','R4bc43b448d035bf6d157','R120291b3b5c79931b962e13a','Ra3505e2e7ef64f3da50b') ORDER BY refund_no"));
        r.put("uiOrder",j.queryForList("SELECT * FROM `order` WHERE order_no='O122083826979532800'"));
        r.put("uiPayment",j.queryForList("SELECT * FROM payment_order WHERE payment_no='P17963038526405492'"));
        r.put("uiRefund",j.queryForList("SELECT * FROM refund_order WHERE refund_no='Rbb0de0aa38c0c3081164'"));
        assertEquals(4,((List<?>)r.get("pending")).size());
        for(String name:List.of("uiOrder","uiPayment","uiRefund"))assertEquals(1,((List<?>)r.get(name)).size());
        return r;
    }
    static void preserved(Map<String,Object> before)throws Exception {
        var after=protectedFacts();save("protected-after",after);assertEquals(before,after,"Protected old financial facts must remain unchanged");
        event("PROTECTED_FACTS_UNCHANGED",Map.of("fourPending",true,"completedUiOrderPaymentRefund",true));
    }
}
