package com.dining.saas.module.merchant.service;

import com.dining.saas.config.ProductionDatabaseTls;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.check;

/** A capability of one verified application instance. Business authorization remains in each writer. */
final class OpeningProductionAuthority implements OpeningDeploymentAuthority {
    // Registered source entries only. No HTTP or configuration value can extend either set.
    static final Set<String> WRITE_ENTRIES=Set.of(
            "AdminAccountService.assignRoles","AdminAccountService.delete","AdminAccountService.disable","AdminAccountService.update",
            "AdminRoleService.bindPermissions","AdminRoleService.create","AdminRoleService.delete","AdminRoleService.update",
            "AdminShopScopeService.update",
            "ComboService.addItem","ComboService.create","ComboService.removeItem","ComboService.update",
            "DishService.addSpec","DishService.changePrice","DishService.create","DishService.createCategory","DishService.createCategoryCommand","DishService.deleteCategory",
            "DishService.deleteSpec","DishService.ensureDefaultSku","DishService.publish","DishService.setStatus","DishService.toggleSoldOut","DishService.update",
            "DishService.updateCategory","DishService.updateSpec","KitchenService.setSoldOut",
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD","OpeningProfileService.save",
            "PlatformMerchantService.disable","PlatformMerchantService.enable","PlatformMerchantService.onboard",
            "PlatformOnboardingService.advance","PlatformOnboardingService.reject",
            "ShopCalendarService.save","ShopResourceService.archive","ShopResourceService.create","ShopResourceService.restore",
            "ShopResourceService.saveHours","ShopResourceService.update",
            "TableConfigService.createArea","TableConfigService.createTable","TableConfigService.deleteTable","TableConfigService.updateTable",
            "TableService.resetQrCode");
    static final Set<String> HISTORY_ENTRIES=Set.of(
            "OpeningCheckService.request#CHECK_RUN","OpeningCheckService.request#MATERIAL_ADD",
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
            "OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save",
            "OpeningRehearsalService.request#TRIAL_CREATE","OpeningRehearsalService.request#TRIAL_STEP",
            "OpeningRehearsalService.save#TRIAL_CREATE","OpeningRehearsalService.save#TRIAL_STEP",
            "ShopCalendarService.request","ShopCalendarService.save",
            "ShopResourceService.archive","ShopResourceService.create","ShopResourceService.legacy",
            "ShopResourceService.request#ARCHIVE","ShopResourceService.request#CREATE","ShopResourceService.request#HOURS",
            "ShopResourceService.request#RESTORE","ShopResourceService.request#UPDATE",
            "ShopResourceService.restore","ShopResourceService.saveHours","ShopResourceService.update");
    private final DataSource source;
    private final OpeningCoverageDiagnosticOwner.Target target;
    private final ProductionDatabaseTls.Policy tls;
    private final OpeningIntegrationDatabase.Policy integration;
    private final Set<String> writes,histories;
    private final String instance=UUID.randomUUID().toString();
    private final AtomicBoolean closed=new AtomicBoolean();
    private final WritePermit write=new WritePermit();
    private final HistoryPermit history=new HistoryPermit();

    static OpeningProductionAuthority create(OpeningProductionLoader.VerifiedProductionLaunch launch){
        check(launch!=null);return new OpeningProductionAuthority(launch.source(),launch.target(),launch.tls());
    }
    static OpeningProductionAuthority createIntegration(OpeningIntegrationLoader.VerifiedIntegrationLaunch launch){
        check(launch!=null);return new OpeningProductionAuthority(launch.source(),launch.policy());
    }
    private OpeningProductionAuthority(DataSource source,OpeningCoverageDiagnosticOwner.Target target,ProductionDatabaseTls.Policy tls){
        check(source!=null&&tls!=null);OpeningDeploymentAuthority.validateTarget(target);this.source=source;this.target=target;this.tls=tls;
        integration=null;writes=WRITE_ENTRIES;histories=HISTORY_ENTRIES;
    }
    /** Integration is deliberately limited to creating merchant drafts. */
    private OpeningProductionAuthority(DataSource source,OpeningIntegrationDatabase.Policy policy){
        check(source!=null&&policy!=null);this.source=source;target=policy.target();integration=policy;tls=null;
        writes=Set.of(OpeningCreationAccess.TENANT);histories=Set.of();
    }
    private void live(){check(!closed.get());}
    void close(){closed.set(true);}
    private void dataSource(DataSource actual){
        live();check(actual==source&&TransactionSynchronizationManager.isActualTransactionActive());
        Object resource=TransactionSynchronizationManager.getResource(source);check(resource instanceof ConnectionHolder);
        try{
            var connection=((ConnectionHolder)resource).getConnection();
            if(integration==null)ProductionDatabaseTls.verify(connection,tls);
            else OpeningIntegrationDatabase.verify(connection,integration);
        }
        catch(RuntimeException failure){((ConnectionHolder)resource).setRollbackOnly();throw OpeningLocalBootstrapProtocol.untrusted();}
    }
    @Override public Deployment requireDeployment(String entry){
        live();check(writes.contains(entry)||histories.contains(entry));return new Deployment(entry);
    }
    @Override public WritePermit requireWrite(String entry){write.check(entry);return write;}
    @Override public HistoryPermit requireHistory(String entry){history.check(entry);return history;}
    @Override public boolean requiresLegacyCreationHistory(){live();return true;}
    @Override public OpeningCreationAccess.Plan prepareShopCreation(JdbcTemplate jdbc,long tenant,long shop){
        dataSource(jdbc.getDataSource());return OpeningCreationAccess.prepareProduction(requireWrite(OpeningCreationAccess.SHOP),jdbc,OpeningCreationAccess.SHOP,tenant,shop);
    }
    @Override public OpeningCreationAccess.Plan prepareTenantCreation(JdbcTemplate jdbc,long tenant){
        dataSource(jdbc.getDataSource());return OpeningCreationAccess.prepareProduction(requireWrite(OpeningCreationAccess.TENANT),jdbc,OpeningCreationAccess.TENANT,tenant,null);
    }
    final class Deployment implements OpeningDeploymentAuthority.Deployment {
        private final String entry;
        private Deployment(String entry){this.entry=entry;}
        @Override public void check(String expected){live();OpeningLocalBootstrapProtocol.check(entry.equals(expected));}
        @Override public OpeningCoverageDiagnosticOwner.Target target(){return target;}
        @Override public void checkDataSource(DataSource actual){dataSource(actual);}
        @Override public void authorize(OpeningDeploymentAuthority.WritePermit permit,String expected){
            check(expected);OpeningLocalBootstrapProtocol.check(permit==write);write.check(expected);
        }
        @Override public void authorize(OpeningDeploymentAuthority.HistoryPermit permit,String expected){
            check(expected);OpeningLocalBootstrapProtocol.check(permit==history);history.check(expected);
        }
    }
    final class WritePermit implements OpeningDeploymentAuthority.WritePermit {
        private WritePermit(){}
        @Override public void check(String entry){live();OpeningLocalBootstrapProtocol.check(writes.contains(entry));}
        @Override public OpeningCoverageDiagnosticOwner.Target target(){return target;}
        @Override public void checkDataSource(DataSource actual){dataSource(actual);}
        @Override public String identity(){return instance+":write";}
    }
    final class HistoryPermit implements OpeningDeploymentAuthority.HistoryPermit {
        private HistoryPermit(){}
        @Override public void check(String entry){live();OpeningLocalBootstrapProtocol.check(histories.contains(entry));}
        @Override public OpeningCoverageDiagnosticOwner.Target target(){return target;}
        @Override public void checkDataSource(DataSource actual){dataSource(actual);}
        @Override public String identity(){return instance+":history";}
    }
}
