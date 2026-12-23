package com.dining.saas.module.merchant.service;

import org.springframework.stereotype.Component;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** No launch, no capability. Direct service construction and test profiles cannot opt out. */
@Component
public final class OpeningCoverageEntryGate {
    // Only a loader's private-constructor result can install a capability once.
    // Tests inject a private synthetic session explicitly from src/test.
    private volatile OpeningDeploymentAuthority session;
    synchronized void install(OpeningLocalProfileLoader.VerifiedProfileLaunch launch){
        check(session==null&&launch!=null);session=launch.active();
    }
    synchronized void installProduction(OpeningProductionLoader.VerifiedProductionLaunch launch){
        check(session==null&&launch!=null);session=launch.active();
    }
    synchronized void installIntegration(OpeningIntegrationLoader.VerifiedIntegrationLaunch launch){
        check(session==null&&launch!=null);session=launch.active();
    }
    OpeningDeploymentAuthority.Deployment requireDeployment(String entry){
        var current=session;check(current!=null);return current.requireDeployment(entry);
    }
    OpeningDeploymentAuthority.HistoryPermit requireHistoryRead(String entry){
        var current=session;check(current!=null);return current.requireHistory(entry);
    }
    OpeningDeploymentAuthority.WritePermit requireNewIntent(String entry){
        var current=session;check(current!=null);return current.requireWrite(entry);
    }
    boolean requiresLegacyCreationHistory(){
        var current=session;check(current!=null);return current.requiresLegacyCreationHistory();
    }
    OpeningCreationAccess.Plan prepareShopCreation(org.springframework.jdbc.core.JdbcTemplate jdbc,long tenant,long shop){
        var current=session;check(current!=null);return current.prepareShopCreation(jdbc,tenant,shop);
    }
    OpeningCreationAccess.Plan prepareTenantCreation(org.springframework.jdbc.core.JdbcTemplate jdbc,long tenant){
        var current=session;check(current!=null);return current.prepareTenantCreation(jdbc,tenant);
    }
}
