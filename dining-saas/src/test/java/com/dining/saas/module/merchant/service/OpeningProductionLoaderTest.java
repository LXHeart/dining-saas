package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.config.ProdConfigGuard;
import java.sql.Connection;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

/** Negative assembly controls never connect to a database or a payment/login gateway. */
class OpeningProductionLoaderTest {
    static final class RejectConnections extends AbstractDataSource {
        final AtomicInteger calls=new AtomicInteger();
        @Override public Connection getConnection(){calls.incrementAndGet();throw new AssertionError("Startup rejection must precede database access");}
        @Override public Connection getConnection(String user,String password){return getConnection();}
    }
    @Test void noExplicitModeLeavesGateDeniedEvenWithProdProfile(){
        var env=new MockEnvironment();env.setActiveProfiles("prod");var source=new RejectConnections();var gate=new OpeningCoverageEntryGate();
        var loader=new OpeningProductionLoader(new JdbcTemplate(source),env,gate,new ProdConfigGuard(env));
        loader.afterSingletonsInstantiated();assertThrows(BizException.class,()->gate.requireDeployment("ShopResourceService.create"));
        assertEquals(0,source.calls.get());loader.close();
    }
    @Test void productionRequiresProdAndEntireGuardBeforeDatasource(){
        for(String profile:new String[]{"dev","prod"}){
            var env=new MockEnvironment().withProperty("dining.opening.authorization-mode","production");env.setActiveProfiles(profile);
            var source=new RejectConnections();var gate=new OpeningCoverageEntryGate();
            var loader=new OpeningProductionLoader(new JdbcTemplate(source),env,gate,new ProdConfigGuard(env));
            assertThrows(RuntimeException.class,loader::afterSingletonsInstantiated);
            assertThrows(BizException.class,()->gate.requireNewIntent("ShopResourceService.create"));assertEquals(0,source.calls.get());loader.close();
        }
    }
    @Test void prodAndAnyLocalLaunchInputRejectBeforeLocalInputPipeOrSql(){
        for(String key:new String[]{"opening.local.launch","opening.local.input-sha256","opening.local.foreign"}){
            String previous=System.getProperty(key);
            try{
                System.setProperty(key,"present");var env=new MockEnvironment().withProperty("dining.opening.authorization-mode","production");env.setActiveProfiles("prod");
                var source=new RejectConnections();var jdbc=new JdbcTemplate(source);var gate=new OpeningCoverageEntryGate();
                var local=new OpeningLocalProfileLoader(jdbc,env,gate);
                var production=new OpeningProductionLoader(jdbc,env,gate,new ProdConfigGuard(env));
                assertThrows(BizException.class,local::afterSingletonsInstantiated);assertThrows(BizException.class,production::afterSingletonsInstantiated);
                assertThrows(IllegalStateException.class,()->new ProdConfigGuard(env).run(null));assertEquals(0,source.calls.get());
                local.close();production.close();
            }finally{if(previous==null)System.clearProperty(key);else System.setProperty(key,previous);}
        }
    }
    @Test void unknownModeFailsClosedAndClosedLoaderCannotInstall(){
        var env=new MockEnvironment().withProperty("dining.opening.authorization-mode","typo");var source=new RejectConnections();var gate=new OpeningCoverageEntryGate();
        var loader=new OpeningProductionLoader(new JdbcTemplate(source),env,gate,new ProdConfigGuard(env));
        assertThrows(BizException.class,loader::afterSingletonsInstantiated);
        var closed=new OpeningProductionLoader(new JdbcTemplate(source),new MockEnvironment(),gate,new ProdConfigGuard(env));closed.close();
        assertThrows(BizException.class,closed::afterSingletonsInstantiated);assertEquals(0,source.calls.get());
    }
}
