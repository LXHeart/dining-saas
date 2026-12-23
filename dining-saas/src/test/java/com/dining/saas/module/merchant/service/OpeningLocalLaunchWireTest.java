package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningLocalLaunchSession.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static org.junit.jupiter.api.Assertions.*;

/** SYNTHETIC_TEST_ONLY wire inputs. A parsed message alone cannot activate any lease. */
class OpeningLocalLaunchWireTest {
    static Consumption consumption(){return new Consumption(1,LAUNCH,"CONSUMED","201",NOW-100,"101",NOW-1000,JAR,AUTH,NOW);}
    static Heartbeat heartbeat(){return new Heartbeat(1,LAUNCH,"201",NOW-100,hash(encode(consumption())),"1",true,true);}
    @Test void canonicalConsumptionAndHeartbeatRoundTrip(){
        assertEquals(consumption(),parse(encode(consumption()),Consumption.class));
        assertEquals(heartbeat(),parse(encode(heartbeat()),Heartbeat.class));
    }
    @Test void eachIndependentPermitMayBeAbsentButNotBoth(){
        for(String key:new String[]{"writePermitHash","historyPermitHash"}){
            var n=tree(consumption());n.putNull(key);assertNotNull(parse(encode(n),Consumption.class));
        }
        var n=tree(consumption());n.putNull("writePermitHash").putNull("historyPermitHash");rejected(()->parse(encode(n),Consumption.class));
    }
    @ParameterizedTest @ValueSource(strings={"unknown","missing","duplicate","trailing","coerce","reorder","bom","negative","equal-pid","future-parent","future-child","bad-hash","bad-state","pid-leading-zero"})
    void consumptionRejectsMalformedOrImpossibleProcessEvidence(String kind){
        var n=tree(consumption());String raw=encode(n);
        raw=switch(kind){
            case "unknown"->encode(n.put("legacy",true));
            case "missing"->{n.remove("consumedAt");yield encode(n);}
            case "duplicate"->raw.replace("\"version\":1","\"version\":1,\"version\":1");
            case "trailing"->raw+"\n";
            case "coerce"->encode(n.put("consumedAt",Long.toString(NOW)));
            case "reorder"->{n.remove("version");n.put("version",1);yield encode(n);}
            case "bom"->"\ufeff"+raw;
            case "negative"->encode(n.put("applicationStartedAt",-1));
            case "equal-pid"->encode(n.put("applicationPid","101"));
            case "future-parent"->encode(n.put("launcherStartedAt",NOW));
            case "future-child"->encode(n.put("applicationStartedAt",NOW+1));
            case "bad-hash"->encode(n.put("historyPermitHash","A".repeat(64)));
            case "bad-state"->encode(n.put("state","ISSUED"));
            default->encode(n.put("applicationPid","0201"));
        };String changed=raw;rejected(()->parse(changed,Consumption.class));
    }
    @ParameterizedTest @ValueSource(strings={"missing-boolean","null-boolean","string-boolean","number-sequence","zero-sequence","leading-zero","overflow","missing-launch","bad-hash","negative-start","duplicate"})
    void heartbeatHasStrictTypesAndNoDefaultAllowedFlags(String kind){
        var n=tree(heartbeat());String raw=encode(n);
        raw=switch(kind){
            case "missing-boolean"->{n.remove("historyAllowed");yield encode(n);}
            case "null-boolean"->encode(n.putNull("writeAllowed"));
            case "string-boolean"->encode(n.put("writeAllowed","true"));
            case "number-sequence"->encode(n.put("sequence",1));
            case "zero-sequence"->encode(n.put("sequence","0"));
            case "leading-zero"->encode(n.put("sequence","01"));
            case "overflow"->encode(n.put("sequence","9223372036854775808"));
            case "missing-launch"->encode(n.putNull("launchId"));
            case "bad-hash"->encode(n.put("consumptionHash","bad"));
            case "negative-start"->encode(n.put("applicationStartedAt",-1));
            default->raw.replace("\"writeAllowed\":true","\"writeAllowed\":true,\"writeAllowed\":false");
        };String changed=raw;rejected(()->parse(changed,Heartbeat.class));
    }
}
