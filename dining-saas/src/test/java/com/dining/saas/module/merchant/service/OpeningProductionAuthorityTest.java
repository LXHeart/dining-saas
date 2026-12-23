package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.config.ProductionDatabaseTls;
import java.lang.reflect.Modifier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Author unit checks only. Reflection creates a synthetic launch; it does not prove startup verification. */
class OpeningProductionAuthorityTest {
    static final String ENTRY="ShopResourceService.create";
    static OpeningCoverageDiagnosticOwner.Target target(int port){
        return new OpeningCoverageDiagnosticOwner.Target("12345678-1234-1234-1234-123456789abc",port,"/mysql/mysql.sock","/mysql/data/","dining_saas","app@127.0.0.1");
    }
    static OpeningProductionLoader.VerifiedProductionLaunch syntheticLaunch(DataSource source,OpeningCoverageDiagnosticOwner.Target target)throws Exception{
        return syntheticLaunch(source,target,new ProductionDatabaseTls.Policy("VERIFY_IDENTITY","file:/synthetic/trust.p12","PKCS12",false,false));
    }
    static OpeningProductionLoader.VerifiedProductionLaunch syntheticLaunch(DataSource source,OpeningCoverageDiagnosticOwner.Target target,ProductionDatabaseTls.Policy policy)throws Exception{
        var constructor=OpeningProductionLoader.VerifiedProductionLaunch.class.getDeclaredConstructor(DataSource.class,OpeningCoverageDiagnosticOwner.Target.class,ProductionDatabaseTls.Policy.class);
        constructor.setAccessible(true);return constructor.newInstance(source,target,policy);
    }
    @Test void authorityScopesAreClosedAndCapabilitiesCannotCrossInstances()throws Exception{
        DataSource source=new OpeningProductionLoaderTest.RejectConnections();
        var launch=syntheticLaunch(source,target(3467));var authority=launch.active();
        var other=syntheticLaunch(source,target(3467)).active();
        var deployment=authority.requireDeployment(ENTRY);
        assertDoesNotThrow(()->deployment.authorize(authority.requireWrite(ENTRY),ENTRY));
        assertDoesNotThrow(()->deployment.authorize(authority.requireHistory(ENTRY),ENTRY));
        assertThrows(BizException.class,()->deployment.authorize(other.requireWrite(ENTRY),ENTRY));
        assertThrows(BizException.class,()->deployment.authorize(other.requireHistory(ENTRY),ENTRY));
        assertThrows(BizException.class,()->deployment.check("ShopResourceService.update"));
        assertThrows(BizException.class,()->authority.requireDeployment("UnregisteredService.write"));
        assertThrows(BizException.class,()->authority.requireWrite("OpeningRehearsalService.save#TRIAL_CREATE"));
        assertThrows(BizException.class,()->authority.requireHistory("DishService.create"));
        assertThrows(BizException.class,()->deployment.checkDataSource(source),"No actual transaction connection has been verified");
        assertThrows(BizException.class,()->deployment.checkDataSource(new OpeningProductionLoaderTest.RejectConnections()));
    }
    @Test void closingLaunchInvalidatesAlreadyIssuedCapabilitiesAndGate()throws Exception{
        var launch=syntheticLaunch(new OpeningProductionLoaderTest.RejectConnections(),target(3467));var gate=new OpeningCoverageEntryGate();gate.installProduction(launch);
        var deployment=gate.requireDeployment(ENTRY);var write=gate.requireNewIntent(ENTRY);var history=gate.requireHistoryRead(ENTRY);
        launch.close();
        assertThrows(BizException.class,()->deployment.check(ENTRY));assertThrows(BizException.class,()->write.check(ENTRY));
        assertThrows(BizException.class,()->history.check(ENTRY));assertThrows(BizException.class,()->gate.requireDeployment(ENTRY));
        assertThrows(BizException.class,launch::active);
    }
    @Test void gateHasNoGenericInstallerOrSecondInstallation()throws Exception{
        var gate=new OpeningCoverageEntryGate();var launch=syntheticLaunch(new OpeningProductionLoaderTest.RejectConnections(),target(3467));
        assertThrows(BizException.class,()->gate.requireNewIntent(ENTRY));
        assertThrows(BizException.class,()->gate.installProduction(null));gate.installProduction(launch);
        assertThrows(BizException.class,()->gate.installProduction(launch));
        assertTrue(OpeningDeploymentAuthority.class.isSealed());
        assertEquals(2,OpeningDeploymentAuthority.class.getPermittedSubclasses().length);
        for(var constructor:OpeningProductionLoader.VerifiedProductionLaunch.class.getDeclaredConstructors())assertTrue(Modifier.isPrivate(constructor.getModifiers()));
        for(var method:OpeningCoverageEntryGate.class.getDeclaredMethods())assertFalse(Modifier.isPublic(method.getModifiers()));
    }
    @Test void productionPortDoesNotRelaxTheLocalPermitTargetRule(){
        assertDoesNotThrow(()->OpeningDeploymentAuthority.validateTarget(target(3467)));
        assertThrows(BizException.class,()->OpeningLocalBootstrapProtocol.validate(target(3467)));
        assertDoesNotThrow(()->OpeningLocalBootstrapProtocol.validate(target(3418)));
        assertThrows(BizException.class,()->OpeningDeploymentAuthority.validateTarget(target(0)));
    }
    @Test void localLegacyModeRemainsIndependentOfProductionCreationPlan(){
        var fixture=new OpeningLocalLaunchChannelTest.Fixture(false);
        assertFalse(fixture.session.requiresLegacyCreationHistory());
    }
}
