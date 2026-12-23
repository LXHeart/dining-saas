package com.dining.saas.module.merchant.service;

import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.check;

/** Process-owned deployment capability, never a request credential or business permission. */
sealed interface OpeningDeploymentAuthority permits OpeningLocalLaunchSession, OpeningProductionAuthority {
    Deployment requireDeployment(String entry);
    WritePermit requireWrite(String entry);
    HistoryPermit requireHistory(String entry);
    boolean requiresLegacyCreationHistory();
    OpeningCreationAccess.Plan prepareShopCreation(JdbcTemplate jdbc,long tenant,long shop);
    OpeningCreationAccess.Plan prepareTenantCreation(JdbcTemplate jdbc,long tenant);

    sealed interface Capability permits Deployment,WritePermit,HistoryPermit {
        void check(String entry);
        OpeningCoverageDiagnosticOwner.Target target();
        void checkDataSource(DataSource source);
    }
    sealed interface Deployment extends Capability permits OpeningLocalLaunchSession.Deployment,OpeningProductionAuthority.Deployment {
        void authorize(WritePermit permit,String entry);
        void authorize(HistoryPermit permit,String entry);
    }
    sealed interface WritePermit extends Capability permits OpeningLocalLaunchSession.LegacyWriteLease,OpeningProductionAuthority.WritePermit {
        String identity();
    }
    sealed interface HistoryPermit extends Capability permits OpeningLocalLaunchSession.HistoryReadLease,OpeningProductionAuthority.HistoryPermit {
        String identity();
    }

    /** Shape only. Local permits separately retain their fixed port and launcher constraints. */
    static void validateTarget(OpeningCoverageDiagnosticOwner.Target target){
        check(target!=null);OpeningCoverageCodec.uuid(target.serverUuid());check(target.port()>0&&target.port()<=65535);
        OpeningLocalBootstrapProtocol.absolute(target.socket());OpeningLocalBootstrapProtocol.absolute(target.dataDirectory());
        check(target.database()!=null&&target.database().matches("[a-zA-Z0-9_]{1,64}"));
        check(target.account()!=null&&target.account().matches("[^\\s@\\x00]{1,32}@[^\\s@\\x00]{1,255}"));
    }
}
