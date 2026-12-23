package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.config.ProdConfigGuard;
import com.dining.saas.config.ProductionDatabaseTls;
import java.util.Base64;
import java.security.SecureRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL, Spring singleton assembly and read-only SQL. Not full Boot/HTTP or a business creation test. */
@EnabledIfEnvironmentVariable(named="DINING_AUDIT_RUNTIME",matches="true")
class OpeningProductionRuntimeTest {
    static final long UNUSED_TENANT=9_986_290_001L,UNUSED_SHOP=9_986_290_002L;
    private static String required(String key){String value=System.getenv(key);assertNotNull(value,"Missing test input "+key);return value;}
    private static String key(){byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);return Base64.getEncoder().encodeToString(bytes);}
    private static DriverManagerDataSource source(){
        return OpeningProductionTestSupport.source();
    }
    static final class RecordingJdbc extends JdbcTemplate {
        final java.util.List<String> history=new java.util.ArrayList<>();
        RecordingJdbc(DriverManagerDataSource source){super(source);}
        @Override public <T>T queryForObject(String sql,Class<T> type,Object...args){history.add(sql);return super.queryForObject(sql,type,args);}
        @Override public <T>java.util.List<T> queryForList(String sql,Class<T> type,Object...args){history.add(sql);return super.queryForList(sql,type,args);}
    }
    private static RecordingJdbc checkedJdbc(DriverManagerDataSource source){
        var jdbc=new RecordingJdbc(source);var target=OpeningProductionLoader.readTarget(jdbc);
        assertEquals(OpeningProductionTestSupport.expectedPort(),target.port());
        assertEquals(OpeningProductionTestSupport.expectedSchema(),target.database());
        assertEquals(OpeningProductionTestSupport.expectedUuid(),target.serverUuid());
        assertEquals(required("DINING_AUDIT_DATADIR"),target.dataDirectory());
        assertEquals(required("DINING_TEST_DB_USERNAME")+"@127.0.0.1",target.account());
        return jdbc;
    }
    private static AnnotationConfigApplicationContext context(DriverManagerDataSource source,JdbcTemplate jdbc){
        var context=new AnnotationConfigApplicationContext();context.getEnvironment().setActiveProfiles("prod");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("audit-test-process",java.util.Map.of(
                "dining.opening.authorization-mode","production","dining.mini.gateway","http","dining.pay.gateway","http",
                "dining.qrcode.gateway","http","dining.qrcode.material-page","pages/table/index",
                "dining.jwt.secret",key(),"dining.pay.master-key",key(),
                "dining.pay.public-base-url","http://127.0.0.1:19667")));
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("audit-production-tls",OpeningProductionTestSupport.springProperties()));
        context.registerBean(javax.sql.DataSource.class,()->source);context.registerBean(JdbcTemplate.class,()->jdbc);
        context.register(ProdConfigGuard.class,OpeningCoverageEntryGate.class,OpeningProductionLoader.class);
        context.refresh();return context;
    }
    private static TransactionTemplate transaction(DriverManagerDataSource source){
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);return tx;
    }
    private static void recordLoadedStartup(AnnotationConfigApplicationContext context,OpeningDeploymentAuthority.Deployment deployment){
        String directory=System.getenv("DINING_AUDIT_RUNTIME_EVIDENCE");if(directory==null)return;
        try{
            var proof=new java.util.LinkedHashMap<String,Object>();var environment=context.getEnvironment();
            proof.put("scope","Real Spring singleton slice and MySQL; full Boot/HTTP and business creation not exercised");
            proof.put("pid",ProcessHandle.current().pid());proof.put("processStartedAt",ProcessHandle.current().info().startInstant().orElseThrow().toString());
            proof.put("profiles",environment.getActiveProfiles());proof.put("authorizationMode",environment.getProperty("dining.opening.authorization-mode"));
            proof.put("propertySource",environment.getPropertySources().iterator().next().getName());
            proof.put("gatewayModes",java.util.Map.of("pay",environment.getProperty("dining.pay.gateway"),"mini",environment.getProperty("dining.mini.gateway"),"qrcode",environment.getProperty("dining.qrcode.gateway")));
            proof.put("targetFingerprint",deployment.target().fingerprint());proof.put("targetPort",deployment.target().port());proof.put("schema",deployment.target().database());
            proof.put("secretValues","not recorded; freshly generated test-only JWT/master keys, no merchant payment credentials");
            var loaded=new java.util.LinkedHashMap<String,String>();
            for(Class<?> type:java.util.List.of(OpeningProductionLoader.class,OpeningProductionAuthority.class,OpeningCoverageEntryGate.class,ProdConfigGuard.class)){
                try(var bytes=type.getResourceAsStream(type.getSimpleName()+".class")){
                    loaded.put(type.getName(),java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes.readAllBytes())));
                }
            }
            proof.put("loadedClassSha256",loaded);proof.put("loadedCodeSource",OpeningProductionLoader.class.getProtectionDomain().getCodeSource().getLocation().toString());
            proof.put("guardAndSchemaVerifiedBeforeCapability",true);
            new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(java.nio.file.Path.of(directory,"loaded-startup-proof.json").toFile(),proof);
        }catch(Exception failure){throw new AssertionError("Failed to save loaded startup proof",failure);}
    }
    @Test void springStartupBindsRealTargetAndRunsEveryCreationHistoryGroupThenCloseRevokes(){
        var source=source();var jdbc=checkedJdbc(source);
        OpeningDeploymentAuthority.Deployment saved;OpeningDeploymentAuthority.WritePermit write;
        try(var context=context(source,jdbc)){
            var gate=context.getBean(OpeningCoverageEntryGate.class);saved=gate.requireDeployment(OpeningCreationAccess.SHOP);write=gate.requireNewIntent(OpeningCreationAccess.SHOP);
            assertEquals(OpeningProductionLoader.readTarget(jdbc),saved.target());
            recordLoadedStartup(context,saved);
            try(var child=new AnnotationConfigApplicationContext()) {child.setParent(context);child.refresh();}
            assertDoesNotThrow(()->gate.requireNewIntent(OpeningCreationAccess.SHOP),"Closing another context must not revoke this running instance");
            transaction(source).execute(status->{
                var plan=gate.prepareShopCreation(jdbc,UNUSED_TENANT,UNUSED_SHOP);
                OpeningCreationHistory.shop(jdbc,UNUSED_TENANT,UNUSED_SHOP,plan);return null;
            });
            transaction(source).execute(status->{
                var plan=gate.prepareTenantCreation(jdbc,UNUSED_TENANT);
                OpeningCreationHistory.tenant(jdbc,UNUSED_TENANT,plan);return null;
            });
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,UNUSED_TENANT));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE id=?",Integer.class,UNUSED_SHOP));
        }
        assertThrows(BizException.class,()->saved.check(OpeningCreationAccess.SHOP));
        assertThrows(BizException.class,()->write.check(OpeningCreationAccess.SHOP));
    }
    @Test void actualConnectionRejectsAnAuthorityBoundToADifferentTarget()throws Exception{
        var source=source();var jdbc=checkedJdbc(source);var real=OpeningProductionLoader.readTarget(jdbc);
        var wrong=new OpeningCoverageDiagnosticOwner.Target(real.serverUuid(),real.port(),real.socket(),real.dataDirectory(),"different_database",real.account());
        var policy=new ProductionDatabaseTls.Policy("VERIFY_IDENTITY",required("DINING_AUDIT_TLS_TRUSTSTORE_URL"),"PKCS12",false,false);
        try(var connection=source.getConnection()){assertEquals(policy,ProductionDatabaseTls.verify(connection,policy));}
        var launch=OpeningProductionAuthorityTest.syntheticLaunch(source,wrong,policy);
        try{
            assertThrows(BizException.class,()->transaction(source).execute(status->{
                OpeningLocalConnectionBinding.write(jdbc,launch.active().requireWrite(OpeningCreationAccess.SHOP),OpeningCreationAccess.SHOP);return null;
            }));
        }finally{launch.close();}
    }
    @Test void stoppingInstanceDuringTransactionPreventsCommit(){
        var source=source();var jdbc=checkedJdbc(source);
        try(var context=context(source,jdbc)){
            var gate=context.getBean(OpeningCoverageEntryGate.class);var loader=context.getBean(OpeningProductionLoader.class);
            assertThrows(BizException.class,()->transaction(source).execute(status->{
                var plan=gate.prepareShopCreation(jdbc,UNUSED_TENANT,UNUSED_SHOP);
                OpeningCreationHistory.shop(jdbc,UNUSED_TENANT,UNUSED_SHOP,plan);
                loader.close();return null;
            }));
        }
    }
    @Test void disabledShopWriterStillExecutesProductionCreationHistoryWithMemoryOnlyTail(){
        var source=source();var jdbc=checkedJdbc(source);
        try(var context=context(source,jdbc)){
            var gate=context.getBean(OpeningCoverageEntryGate.class);
            var writer=new OpeningWriterTx(new DataSourceTransactionManager(source),null,jdbc,java.time.Clock.systemUTC(),()->UNUSED_SHOP,gate,false);
            int[] beforeTail={0};
            String result=writer.create(()->{writer.authorizeCreationHistory();return null;},()->{
                writer.prepareNewShop(UNUSED_TENANT,UNUSED_SHOP,UNUSED_SHOP+1,"author-wiring","hash","name",1,null,null,null,"address",System.currentTimeMillis(),null);
                beforeTail[0]=jdbc.history.size();return "history-checked-without-business-dml";
            },()->{});
            assertEquals("history-checked-without-business-dml",result);
            var expected=OpeningCreationSchemaBinding.DESCRIPTORS.stream().flatMap(d->d.shopQueries().stream()).map(OpeningCreationSchemaBinding.Query::sql).toList();
            assertTrue(jdbc.history.containsAll(expected),"The disabled writer must reach every registered creation history query");
            assertEquals(beforeTail[0],jdbc.history.size(),"No SQL may follow the final business tail");
        }
    }
}
