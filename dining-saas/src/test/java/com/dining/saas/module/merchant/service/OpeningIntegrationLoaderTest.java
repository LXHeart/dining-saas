package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.config.ProdConfigGuard;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

/** Policy/lifecycle tests only. Synthetic capabilities never authorize a real database connection. */
class OpeningIntegrationLoaderTest {
    static MockEnvironment valid(){
        var env=new MockEnvironment();env.setActiveProfiles("integration");
        Map.ofEntries(
                Map.entry("dining.opening.authorization-mode","integration"),Map.entry("server.address","127.0.0.1"),
                Map.entry("dining.mini.gateway","stub"),Map.entry("dining.pay.gateway","stub"),
                Map.entry("spring.datasource.url","jdbc:mysql://127.0.0.1:3306/dining_saas?useSSL=false"),
                Map.entry("dining.opening.integration.server-uuid","12345678-1234-1234-1234-123456789abc"),
                Map.entry("dining.opening.integration.port","3306"),Map.entry("dining.opening.integration.socket","/mysql/mysql.sock"),
                Map.entry("dining.opening.integration.data-directory","/mysql/data/"),
                Map.entry("dining.opening.integration.database","dining_saas"),Map.entry("dining.opening.integration.account","dining@localhost")
        ).forEach(env::setProperty);return env;
    }
    @Test void profileAloneNeverInstallsAuthorityOrConnects(){
        var env=valid().withProperty("dining.opening.authorization-mode","none");
        var source=new OpeningProductionLoaderTest.RejectConnections();var gate=new OpeningCoverageEntryGate();
        var loader=new OpeningIntegrationLoader(new JdbcTemplate(source),env,gate);
        loader.afterSingletonsInstantiated();
        assertThrows(BizException.class,()->gate.requireDeployment(OpeningCreationAccess.TENANT));
        assertEquals(0,source.calls.get());loader.close();
    }
    @Test void explicitPinnedIntegrationConfigurationIsAccepted(){
        var env=valid();var policy=OpeningIntegrationDatabase.declaredPolicy(env);
        assertEquals("dining@localhost",policy.target().account());
        assertDoesNotThrow(()->new ProdConfigGuard(env).run(null));
        var source=new OpeningProductionLoaderTest.RejectConnections();var gate=new OpeningCoverageEntryGate();
        // The production loader recognizes the mode but cannot mint the integration capability.
        var production=new OpeningProductionLoader(new JdbcTemplate(source),env,gate,new ProdConfigGuard(env));
        production.afterSingletonsInstantiated();assertEquals(0,source.calls.get());
        assertThrows(BizException.class,()->gate.requireNewIntent(OpeningCreationAccess.TENANT));production.close();
    }
    @ParameterizedTest @ValueSource(strings={"server-uuid","port","socket","data-directory","database","account"})
    void everyDatabaseIdentityPinIsRequiredBeforeConnecting(String key){
        var env=valid().withProperty(OpeningIntegrationDatabase.PREFIX+key,"");rejectBeforeConnection(env);
    }
    @ParameterizedTest @ValueSource(strings={"prod","default","dev","local","integration,prod","integration,dev"})
    void incompatibleProfilesCannotUseIntegration(String profiles){
        var env=valid();env.setActiveProfiles(profiles.split(","));rejectBeforeConnection(env);
        assertThrows(IllegalStateException.class,()->new ProdConfigGuard(env).run(null));
    }
    @ParameterizedTest @ValueSource(strings={
            "jdbc:mysql://example.com:3306/dining_saas","jdbc:mysql://localhost:3306/dining_saas",
            "jdbc:mysql://127.0.0.1:3307/dining_saas","jdbc:mysql://127.0.0.1:3306/other",
            "jdbc:mysql:loadbalance://127.0.0.1:3306/dining_saas","jdbc:mysql://user@127.0.0.1:3306/dining_saas"})
    void alternateOrUnpinnedDatabaseEndpointRejected(String url){rejectBeforeConnection(valid().withProperty("spring.datasource.url",url));}
    @ParameterizedTest @ValueSource(strings={"dining.mini.gateway","dining.pay.gateway","server.address","opening.local.launch"})
    void realGatewaysPublicBindAndLocalInputsRejected(String key){
        rejectBeforeConnection(valid().withProperty(key,key.equals("server.address")?"0.0.0.0":"http"));
    }
    private static void rejectBeforeConnection(MockEnvironment env){
        var source=new OpeningProductionLoaderTest.RejectConnections();var gate=new OpeningCoverageEntryGate();
        var loader=new OpeningIntegrationLoader(new JdbcTemplate(source),env,gate);
        assertThrows(IllegalStateException.class,loader::afterSingletonsInstantiated);
        assertEquals(0,source.calls.get());assertThrows(BizException.class,()->gate.requireNewIntent(OpeningCreationAccess.TENANT));loader.close();
    }
    static OpeningIntegrationLoader.VerifiedIntegrationLaunch synthetic(DataSource source)throws Exception{
        var constructor=OpeningIntegrationLoader.VerifiedIntegrationLaunch.class.getDeclaredConstructor(DataSource.class,OpeningIntegrationDatabase.Policy.class);
        assertTrue(Modifier.isPrivate(constructor.getModifiers()));constructor.setAccessible(true);
        return constructor.newInstance(source,OpeningIntegrationDatabase.declaredPolicy(valid()));
    }
    @Test void draftOnlyPermitCannotEscalateOrCrossInstancesAndCloseRevokesIt()throws Exception{
        var source=new OpeningProductionLoaderTest.RejectConnections();var launch=synthetic(source);var other=synthetic(source);
        var gate=new OpeningCoverageEntryGate();gate.installIntegration(launch);
        var authority=launch.active();var deployment=gate.requireDeployment(OpeningCreationAccess.TENANT);
        var permit=gate.requireNewIntent(OpeningCreationAccess.TENANT);
        assertDoesNotThrow(()->deployment.authorize(permit,OpeningCreationAccess.TENANT));
        assertThrows(BizException.class,()->deployment.authorize(other.active().requireWrite(OpeningCreationAccess.TENANT),OpeningCreationAccess.TENANT));
        for(String entry:List.of("ShopResourceService.create","PlatformMerchantService.enable","PlatformOnboardingService.advance","DishService.create")){
            assertThrows(BizException.class,()->authority.requireDeployment(entry));assertThrows(BizException.class,()->authority.requireWrite(entry));
        }
        assertThrows(BizException.class,()->authority.requireHistory(OpeningCreationAccess.TENANT));
        assertThrows(BizException.class,()->deployment.checkDataSource(source));
        assertThrows(BizException.class,()->gate.installIntegration(other));
        launch.close();assertThrows(BizException.class,()->permit.check(OpeningCreationAccess.TENANT));
        assertThrows(BizException.class,()->gate.requireDeployment(OpeningCreationAccess.TENANT));other.close();
    }
    @Test void closedLoaderCannotInstallAndDriverCheckRejectsForeignConnection(){
        var source=new OpeningProductionLoaderTest.RejectConnections();var gate=new OpeningCoverageEntryGate();
        var loader=new OpeningIntegrationLoader(new JdbcTemplate(source),valid(),gate);loader.close();
        assertThrows(BizException.class,loader::afterSingletonsInstantiated);assertEquals(0,source.calls.get());
        assertThrows(BizException.class,()->OpeningIntegrationDatabase.verify(null,OpeningIntegrationDatabase.declaredPolicy(valid())));
    }
}
