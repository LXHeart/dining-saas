package com.dining.saas;

import com.dining.saas.module.merchant.dto.OpeningRehearsalInput;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.rehearsal-schema-enabled=false"})
class OpeningRehearsalDisabledTest extends OpeningCheckFlowCases {
    @Test void trialAllClosedRoutesPerformNoRehearsalOrReceiptSql(){
        var view=read();var vector=json.createArrayNode();for(var source:view.path("sourceVersions"))if(OpeningRehearsalInput.DOMAINS.contains(source.path("scopeType").asText()+"."+source.path("domain").asText()))vector.add(source.deepCopy());
        var create=json.createObjectNode().put("contractVersion",1).put("requestId","off").put("reason","关闭验证").put("checkRunId","1").put("expectedProfileVersion","0").put("skuId","1").put("tableId","1").put("scenario","HAPPY_PATH");create.set("expectedSourceVersions",vector);
        var step=json.createObjectNode().put("contractVersion",1).put("requestId","off").put("reason","关闭验证").put("expectedVersion","1").put("action","SIMULATE_PAYMENT");var before=snapshot();var seen=new ArrayList<String>();observed.afterQuery=(q,args)->seen.add(q);
        for(String suffix:List.of("/rehearsals","/rehearsals/TRIAL-1","/requests/TRIAL_CREATE/off","/requests/TRIAL_STEP/off"))assertEquals(3013,code(get(suffix)));
        assertEquals(3013,code(post("/rehearsals",create)));assertEquals(3013,code(post("/rehearsals/TRIAL-1/steps",step)));observed.afterQuery=null;
        assertTrue(seen.stream().noneMatch(q->q.contains("shop_rehearsal")||q.contains("opening_request")),seen.toString());assertEquals(before,snapshot());
        limitActor();jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);assertEquals(2003,code(get("/rehearsals")));
    }
}
