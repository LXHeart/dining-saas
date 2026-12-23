package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningRehearsalInput;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OpeningRehearsalInputTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private ObjectNode create() {
        var n=JSON.createObjectNode().put("contractVersion",1).put("requestId","trial-create-1")
            .put("reason","本店隔离演练").put("checkRunId","41").put("expectedProfileVersion","2")
            .put("skuId","51").put("tableId","61").put("scenario","BOTH_UNKNOWN_ONCE");
        var v=n.putArray("expectedSourceVersions");
        for(String key:List.of("SHOP.CALENDAR","SHOP.FULFILLMENT","SHOP.MENU","SHOP.OWNER","SHOP.SHOP","SHOP.TABLE","TENANT.SERVICE","TENANT.STAFF")) {
            var parts=key.split("\\.");v.addObject().put("scopeType",parts[0]).put("scopeId",parts[0].equals("SHOP")?"21":"11").put("domain",parts[1]).put("revision","3").put("coverage","COMPLETE");
        }
        return n;
    }
    private ObjectNode step() {return JSON.createObjectNode().put("contractVersion",1).put("requestId","trial-step-1").put("reason","确认模拟付款").put("expectedVersion","1").put("action","SIMULATE_PAYMENT");}
    private OpeningRehearsalInput parse(ObjectNode n,boolean create) {return OpeningRehearsalInput.parse(n.toString(),create?"TRIAL_CREATE":"TRIAL_STEP",create?null:"TRIAL-71",null);}

    @Test void createBindsOnlyEightLocalDomainsAndAllSubjects() {
        var input=parse(create(),true);input.validateScope(11,21);assertEquals(8,input.expectedSourceVersions().size());
        assertThrows(UnsupportedOperationException.class,()->input.expectedSourceVersions().clear());
        assertThrows(BizException.class,()->input.validateScope(12,21));assertThrows(BizException.class,()->input.validateScope(11,22));
        assertNotEquals(input.hash(11,31,21),input.hash(11,32,21));assertNotEquals(input.hash(11,31,21),input.hash(12,31,21));assertNotEquals(input.hash(11,31,21),input.hash(11,31,22));
        var changed=create().put("skuId","52");assertNotEquals(input.hash(11,31,21),parse(changed,true).hash(11,31,21));
        assertEquals(Long.MAX_VALUE,parse(create().put("skuId","9223372036854775807"),true).skuId());
    }

    @Test void stepBindsPathAndExpectedVersionAndAction() {
        var input=parse(step(),false);assertEquals("TRIAL-71",input.trialNo());assertNull(input.expectedSourceVersions());
        var other=OpeningRehearsalInput.parse(step().toString(),"TRIAL_STEP","TRIAL-72",null);assertNotEquals(input.hash(11,31,21),other.hash(11,31,21));
        assertNotEquals(input.hash(11,31,21),parse(step().put("expectedVersion","2"),false).hash(11,31,21));
        assertNotEquals(input.hash(11,31,21),parse(step().put("action","RESOLVE_SIM_PAYMENT"),false).hash(11,31,21));
    }

    @ParameterizedTest @ValueSource(strings={"amount","quantity","merchantId","actorId","shopId","orderNo","paymentNo","refundNo","kitchenId","simulatedPaid","stage","result","owner"})
    void callerCannotSupplyFormalBusinessOrOutcomeFields(String field) {
        assertThrows(BizException.class,()->parse(create().put(field,"1"),true));
        assertThrows(BizException.class,()->parse(step().put(field,"1"),false));
    }

    @ParameterizedTest @ValueSource(strings={"TRIAL-0","TRIAL-01","TRIAL--1","TRIAL-1x","trial-1","PAYMENT-1","TRIAL-9223372036854775808"})
    void trialPathIsAnExactSeparateNamespace(String path) {assertThrows(BizException.class,()->OpeningRehearsalInput.parse(step().toString(),"TRIAL_STEP",path,null));}

    @Test void rejectsMissingDuplicateTrailingOversizedOrWrongTypes() {
        ObjectNode missing=create();missing.remove("scenario");assertThrows(BizException.class,()->parse(missing,true));
        String raw=create().toString();String duplicate=raw.substring(0,raw.length()-1)+",\"scenario\":\"HAPPY_PATH\"}";
        assertThrows(BizException.class,()->OpeningRehearsalInput.parse(duplicate,"TRIAL_CREATE",null,null));
        assertThrows(BizException.class,()->OpeningRehearsalInput.parse(raw+" {}","TRIAL_CREATE",null,null));
        assertThrows(BizException.class,()->parse(create().put("reason","演".repeat(6000)),true));
        assertThrows(BizException.class,()->parse(create().put("contractVersion",1.0),true));
        assertThrows(BizException.class,()->parse(create().put("expectedProfileVersion",true),true));
        assertThrows(BizException.class,()->parse(step().put("expectedVersion","9223372036854775807"),false));
        assertThrows(BizException.class,()->parse(create().put("scenario","CANCEL"),true));
        assertThrows(BizException.class,()->OpeningRehearsalInput.parse(raw,"TRIAL_CREATE",null,"different-key"));
        assertThrows(BizException.class,()->OpeningRehearsalInput.parse(raw,"TRIAL_CREATE","TRIAL-71",null));
    }

    @Test void sourceClaimsCannotOmitDuplicateReorderOrAddExternalDomains() {
        ObjectNode missing=create();((com.fasterxml.jackson.databind.node.ArrayNode)missing.get("expectedSourceVersions")).remove(0);assertThrows(BizException.class,()->parse(missing,true));
        ObjectNode duplicate=create();var v=(com.fasterxml.jackson.databind.node.ArrayNode)duplicate.get("expectedSourceVersions");v.set(1,v.get(0).deepCopy());assertThrows(BizException.class,()->parse(duplicate,true));
        ObjectNode external=create();((ObjectNode)external.get("expectedSourceVersions").get(0)).put("domain","MATERIAL");assertThrows(BizException.class,()->parse(external,true));
        ObjectNode reordered=create();var r=(com.fasterxml.jackson.databind.node.ArrayNode)reordered.get("expectedSourceVersions");var first=r.get(0);r.set(0,r.get(1));r.set(1,first);assertThrows(BizException.class,()->parse(reordered,true));
        ObjectNode wrongScope=create();((ObjectNode)wrongScope.get("expectedSourceVersions").get(0)).put("scopeId","22");assertThrows(BizException.class,()->parse(wrongScope,true).validateScope(11,21));
    }
}
