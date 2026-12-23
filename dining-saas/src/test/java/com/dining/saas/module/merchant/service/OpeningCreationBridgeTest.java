package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;

/** SYNTHETIC_TEST_ONLY envelopes; rejection must occur before any JDBC invocation. */
class OpeningCreationBridgeTest {
    static final class RejectConnections extends org.springframework.jdbc.datasource.AbstractDataSource {
        int attempts;
        @Override public java.sql.Connection getConnection(){attempts++;throw new AssertionError("Creation rejection must precede JDBC access");}
        @Override public java.sql.Connection getConnection(String u,String p){return getConnection();}
    }
    @Test void noSessionCannotAcquireEitherCreationPlan(){
        var gate=new OpeningCoverageEntryGate();var source=new RejectConnections();var jdbc=new JdbcTemplate(source);
        rejected(()->gate.prepareShopCreation(jdbc,1,2));rejected(()->gate.prepareTenantCreation(jdbc,1));assertEquals(0,source.attempts);
    }
    @ParameterizedTest @ValueSource(strings={"waiting","no-verified-environment","profile","denied-group"})
    void unavailableCreationNeverFallsBackOrRevokesAnOtherwiseValidProfileLease(String fault){
        var gate=new OpeningCoverageEntryGate();var source=new RejectConnections();var jdbc=new JdbcTemplate(source);
        boolean profile=fault.equals("profile")||fault.equals("denied-group");
        var binding=fault.equals("denied-group")?OpeningCreationSchemaBindingTest.binding("LIVE_QUERY","DENY",false):null;
        try(var synthetic=OpeningCreationSyntheticLaunch.create(gate,target(),profile,binding,!fault.equals("waiting"),!fault.equals("no-verified-environment"))){
            rejected(()->gate.prepareShopCreation(jdbc,1,2));rejected(()->gate.prepareTenantCreation(jdbc,1));assertEquals(0,source.attempts);
            if(!fault.equals("waiting")){
                String entry=profile?"OpeningProfileService.save":"ShopResourceService.create";
                assertNotNull(gate.requireNewIntent(entry));assertNotNull(gate.requireHistoryRead(entry));
            }
        }
    }
}
