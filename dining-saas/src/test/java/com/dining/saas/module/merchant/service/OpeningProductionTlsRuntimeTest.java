package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.config.ProdConfigGuard;
import com.dining.saas.config.ProductionDatabaseTls;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Author integration: real Connector/J + Spring loader, only SELECT/transaction control, no business DML. */
@EnabledIfEnvironmentVariable(named="DINING_AUDIT_RUNTIME",matches="true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OpeningProductionTlsRuntimeTest {
    private static final String ENTRY=OpeningCreationAccess.SHOP;
    private static MockEnvironment environment() {
        var environment=new MockEnvironment();environment.setActiveProfiles("prod");
        OpeningProductionTestSupport.springProperties().forEach((k,v)->environment.setProperty(k,String.valueOf(v)));
        environment.setProperty("dining.mini.gateway","http");environment.setProperty("dining.pay.gateway","http");
        environment.setProperty("dining.qrcode.gateway","http");environment.setProperty("dining.qrcode.material-page","pages/table/index");
        environment.setProperty("dining.jwt.secret",java.util.UUID.randomUUID()+"test-only");
        environment.setProperty("dining.pay.master-key",java.util.Base64.getEncoder().encodeToString(new byte[32]));
        environment.setProperty("dining.pay.public-base-url","http://127.0.0.1:19667");return environment;
    }
    private static AnnotationConfigApplicationContext context(DataSource source,MockEnvironment environment,OpeningCoverageEntryGate gate) {
        var context=new AnnotationConfigApplicationContext();context.setEnvironment(environment);
        context.registerBean(DataSource.class,()->source);context.registerBean(JdbcTemplate.class,()->new JdbcTemplate(source));
        context.registerBean(OpeningCoverageEntryGate.class,()->gate);context.register(ProdConfigGuard.class,OpeningProductionLoader.class);
        try{context.refresh();return context;}catch(RuntimeException failure){context.close();throw failure;}
    }
    private static TransactionTemplate transaction(DataSource source) {
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);return tx;
    }
    private static DriverManagerDataSource source(String key,String value) {
        var source=OpeningProductionTestSupport.source();var properties=OpeningProductionTestSupport.tlsProperties();
        if(value==null)properties.remove(key);else properties.setProperty(key,value);
        source.setConnectionProperties(properties);return source;
    }
    private enum RejectionStage { CERTIFICATE_CHAIN, HOSTNAME, TRUST_CONFIGURATION, POLICY }
    /** Observes the real borrowed connection without replacing Connector/J or its TLS verifier. */
    private static final class RejectionTrace extends org.springframework.jdbc.datasource.AbstractDataSource {
        private final DataSource delegate;
        int attempts,connections,tlsVerifierEntries,statements;
        java.util.List<String> connectionFailureTypes=java.util.List.of();
        java.util.Set<String> connectionFailureMarkers=new java.util.LinkedHashSet<>();
        RejectionTrace(DataSource delegate){this.delegate=delegate;}
        @Override public Connection getConnection() throws java.sql.SQLException {
            attempts++;
            final Connection physical;
            try{physical=delegate.getConnection();connections++;}
            catch(java.sql.SQLException failure){
                var types=new java.util.ArrayList<String>();
                for(Throwable cause=failure;cause!=null;cause=cause.getCause()){
                    types.add(cause.getClass().getName());
                    // Only fixed, non-secret classifications leave the exception chain.
                    if(cause instanceof java.security.cert.CertificateException&&cause.getMessage()!=null
                            &&cause.getMessage().startsWith("Server identity verification failed."))connectionFailureMarkers.add("HOSTNAME_IDENTITY");
                    if(cause.getClass().getName().equals("com.mysql.cj.exceptions.SSLParamsException")
                            &&"Failed setting up server certificate validation because no X.509 Trust Manager was found.".equals(cause.getMessage()))
                        connectionFailureMarkers.add("MISSING_X509_TRUST_MANAGER");
                }
                connectionFailureTypes=java.util.List.copyOf(types);throw failure;
            }
            return (Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
                if(method.getName().equals("unwrap")&&java.util.Arrays.stream(Thread.currentThread().getStackTrace())
                        .anyMatch(frame->frame.getClassName().equals(ProductionDatabaseTls.class.getName())&&frame.getMethodName().equals("verify")))tlsVerifierEntries++;
                if(java.util.Set.of("createStatement","prepareStatement","prepareCall").contains(method.getName()))statements++;
                try{return method.invoke(physical,args);}catch(java.lang.reflect.InvocationTargetException failure){throw failure.getCause();}
            });
        }
        @Override public Connection getConnection(String username,String password) throws java.sql.SQLException {
            throw new AssertionError("Loader must use the supplied datasource credentials");
        }
    }
    private static void rejected(String name,DataSource source) {rejected(name,source,RejectionStage.POLICY);}
    private static void rejected(String name,DataSource source,RejectionStage stage) {
        var gate=new OpeningCoverageEntryGate();
        var trace=new RejectionTrace(source);
        var failure=assertThrowsExactly(IllegalStateException.class,()->context(trace,environment(),gate));
        assertEquals("Opening production authorization failed: datasource/schema verification or installation",failure.getMessage());
        assertEquals(1,trace.attempts,"Reject the actual startup connection");
        assertEquals(0,trace.statements,"An unrelated target/schema query must not satisfy this TLS rejection");
        if(stage!=RejectionStage.POLICY){
            assertEquals(0,trace.connections);assertEquals(0,trace.tlsVerifierEntries);
            switch(stage){
                case CERTIFICATE_CHAIN -> {
                    assertTrue(trace.connectionFailureTypes.contains("javax.net.ssl.SSLHandshakeException"));
                    assertTrue(trace.connectionFailureTypes.contains("java.security.cert.CertPathValidatorException"));
                }
                case HOSTNAME -> assertTrue(trace.connectionFailureMarkers.contains("HOSTNAME_IDENTITY"));
                case TRUST_CONFIGURATION -> assertTrue(trace.connectionFailureMarkers.contains("MISSING_X509_TRUST_MANAGER"));
                default -> throw new AssertionError("Unexpected rejection stage");
            }
        }else{
            assertEquals(1,trace.connections);assertEquals(1,trace.tlsVerifierEntries);
            assertTrue(trace.connectionFailureTypes.isEmpty());
        }
        assertThrows(BizException.class,()->gate.requireNewIntent(ENTRY));
        evidence(name,Map.of("result","REJECTED","capabilityInstalled",false,"rejectionStage",stage.name(),
                "connectionAttempts",trace.attempts,"establishedConnections",trace.connections,
                "tlsVerifierEntries",trace.tlsVerifierEntries,"statementCreations",trace.statements,
                "connectionFailureTypes",trace.connectionFailureTypes,"connectionFailureMarkers",trace.connectionFailureMarkers,
                "loaderFailureType",failure.getClass().getName()));
    }
    private static void evidence(String name,Map<String,Object> observed) {
        try{
            var proof=new LinkedHashMap<String,Object>();proof.put("case",name);proof.put("observed",observed);
            proof.put("pid",ProcessHandle.current().pid());proof.put("at",java.time.Instant.now().toString());
            proof.put("scope","author real JDBC + Spring loader; no business DML or full Boot/HTTP");
            var hashes=new LinkedHashMap<String,String>();
            for(Class<?> type:java.util.List.of(ProductionDatabaseTls.class,ProdConfigGuard.class,OpeningProductionLoader.class,
                    OpeningProductionAuthority.class,OpeningLocalConnectionBinding.class,OpeningProductionTlsRuntimeTest.class)) {
                try(var bytes=type.getResourceAsStream(type.getSimpleName()+".class")){
                    hashes.put(type.getName(),java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes.readAllBytes())));
                }
            }
            proof.put("loadedClassSha256",hashes);
            Path directory=Path.of(OpeningProductionTestSupport.required("DINING_AUDIT_RUNTIME_EVIDENCE"));Files.createDirectories(directory);
            new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(directory.resolve(name+".json").toFile(),proof);
        }catch(Exception failure){throw new AssertionError("Cannot save safe runtime evidence",failure);}
    }

    @Test @Order(1) void correctCaHostAndHikariPropertiesInstallAndBindActualWriteConnection() throws Exception {
        try(var source=new HikariDataSource()) {
            source.setJdbcUrl(OpeningProductionTestSupport.jdbcUrl());
            source.setUsername(OpeningProductionTestSupport.required("DINING_TEST_DB_USERNAME"));
            source.setPassword(OpeningProductionTestSupport.required("DINING_TEST_DB_PASSWORD"));
            source.setDataSourceProperties(OpeningProductionTestSupport.tlsProperties());source.setMaximumPoolSize(1);
            var env=environment();var gate=new OpeningCoverageEntryGate();
            var observedSource=new RejectionTrace(source);
            try(var context=context(observedSource,env,gate)) {
                var jdbc=context.getBean(JdbcTemplate.class);var target=OpeningProductionLoader.readTarget(jdbc);
                assertEquals(OpeningProductionTestSupport.expectedPort(),target.port());
                assertEquals(OpeningProductionTestSupport.expectedSchema(),target.database());
                assertEquals(OpeningProductionTestSupport.expectedUuid(),target.serverUuid());
                assertEquals(OpeningProductionTestSupport.required("DINING_AUDIT_DATADIR"),target.dataDirectory());
                var expected=ProductionDatabaseTls.declaredPolicy(env);
                transaction(observedSource).execute(status->{
                    var binding=OpeningLocalConnectionBinding.write(jdbc,gate.requireNewIntent(ENTRY),ENTRY);binding.verify();
                    var holder=(ConnectionHolder)TransactionSynchronizationManager.getResource(observedSource);
                    assertEquals(expected,ProductionDatabaseTls.verify(holder.getConnection(),expected));
                    long before=questions(holder.getConnection());
                    for(int i=0;i<20;i++)binding.verify();
                    long delta=questions(holder.getConnection())-before;
                    assertEquals(1,delta,"Only the second observer statement may increment Questions");
                    assertTrue(observedSource.tlsVerifierEntries>0);assertTrue(observedSource.statements>0);
                    evidence("01-memory-only-checks",Map.of("checks",20,"serverQuestionDelta",delta,"observerStatements",1));
                    evidence("01-correct-ca-host",Map.of("result","INSTALLED_AND_BOUND","sslMode",expected.sslMode(),
                            "trustStoreType",expected.trustStoreType(),"trustStoreUrl",expected.trustStoreUrl(),
                            "allowPublicKeyRetrieval",false,"fallbackToSystemTrustStore",false,"clientSslEstablished",true,
                            "targetFingerprint",target.fingerprint(),"driverVersion",metadata(holder.getConnection()),"observationProxyVerified",true));
                    return null;
                });
            }
        }
    }
    private static String metadata(Connection connection){try{return connection.getMetaData().getDriverVersion();}catch(Exception failure){throw new AssertionError(failure);}}
    private static long questions(Connection connection) {
        try(var statement=connection.createStatement();var result=statement.executeQuery("SHOW SESSION STATUS LIKE 'Questions'")) {
            assertTrue(result.next());return result.getLong(2);
        }catch(java.sql.SQLException failure){throw new AssertionError(failure);}
    }

    @TestConfiguration(proxyBeanMethods=false)
    @Import({DataSourceAutoConfiguration.class,JdbcTemplateAutoConfiguration.class,ProdConfigGuard.class,
            OpeningCoverageEntryGate.class,OpeningProductionLoader.class})
    static class ProductionYamlSlice {}

    @Test @Order(1) void productionYamlActuallyBindsHikariAndLoadsAuthenticatedCapability() {
        Map<String,Object> values=new LinkedHashMap<>();
        values.put("DB_HOST","127.0.0.1");values.put("DB_PORT",OpeningProductionTestSupport.expectedPort());values.put("DB_NAME",OpeningProductionTestSupport.expectedSchema());
        values.put("DB_USERNAME",OpeningProductionTestSupport.required("DINING_TEST_DB_USERNAME"));
        values.put("DB_PASSWORD",OpeningProductionTestSupport.required("DINING_TEST_DB_PASSWORD"));
        values.put("DB_TLS_TRUSTSTORE_URL",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_URL"));
        values.put("DB_TLS_TRUSTSTORE_PASSWORD",OpeningProductionTestSupport.required("DINING_AUDIT_TLS_TRUSTSTORE_PASSWORD"));
        values.put("DINING_OPENING_AUTHORIZATION_MODE","production");
        values.put("REDIS_HOST","127.0.0.1");values.put("WORKER_ID",0);values.put("DATACENTER_ID",0);
        values.put("DINING_MASTER_KEY",java.util.Base64.getEncoder().encodeToString(new byte[32]));
        values.put("JWT_SECRET",java.util.UUID.randomUUID()+"test-only");
        values.put("DINING_PUBLIC_BASE_URL","http://127.0.0.1:19667");values.put("DINING_QRCODE_MATERIAL_PAGE","pages/table/index");
        try(var context=new SpringApplicationBuilder(ProductionYamlSlice.class).profiles("prod").web(WebApplicationType.NONE)
                .initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("external-test-inputs",values))).run()) {
            assertInstanceOf(HikariDataSource.class,context.getBean(DataSource.class));
            var gate=context.getBean(OpeningCoverageEntryGate.class);assertNotNull(gate.requireNewIntent(ENTRY));
            var source=context.getBean(DataSource.class);var jdbc=context.getBean(JdbcTemplate.class);
            transaction(source).execute(status->{OpeningLocalConnectionBinding.write(jdbc,gate.requireNewIntent(ENTRY),ENTRY).verify();return null;});
            evidence("01-production-yaml",Map.of("result","INSTALLED_AND_BOUND","springBootVersion",org.springframework.boot.SpringBootVersion.getVersion(),
                    "propertySource","application-prod.yml plus external-test-inputs","datasourceType",source.getClass().getName(),
                    "gateways",java.util.List.of(context.getEnvironment().getProperty("dining.pay.gateway"),
                            context.getEnvironment().getProperty("dining.mini.gateway"),context.getEnvironment().getProperty("dining.qrcode.gateway")),
                    "scope","Boot datasource/loader slice; full application HTTP and business authorization NOT-RUN"));
        }
    }

    @Test @Order(2) void disabledTlsIsRejectedEvenWhenEnvironmentSaysVerifyIdentity() throws Exception {
        var source=source("sslMode","DISABLED");
        try(var connection=source.getConnection()) {
            Class<?> type=Class.forName("com.mysql.cj.jdbc.ConnectionImpl");
            Object physical=connection.unwrap(type);Object session=type.getMethod("getSession").invoke(physical);
            assertEquals(false,Class.forName("com.mysql.cj.Session").getMethod("isSSLEstablished").invoke(session));
        }
        rejected("02-disabled-tls",source);
    }
    @Test @Order(3) void unrelatedCaCannotHandshakeOrInstall() {
        var source=source("trustCertificateKeyStoreUrl",OpeningProductionTestSupport.required("DINING_AUDIT_WRONG_TRUSTSTORE_URL"));
        assertThrows(java.sql.SQLException.class,source::getConnection);
        rejected("03-wrong-ca",source,RejectionStage.CERTIFICATE_CHAIN);
    }
    @Test @Order(4) void wrongHostnameCannotHandshakeOrInstall() {
        var source=OpeningProductionTestSupport.source();
        source.setUrl(OpeningProductionTestSupport.jdbcUrl().replace("127.0.0.1:"+OpeningProductionTestSupport.expectedPort(),"localhost:"+OpeningProductionTestSupport.expectedPort()));
        assertThrows(java.sql.SQLException.class,source::getConnection);
        rejected("04-wrong-host",source,RejectionStage.HOSTNAME);
    }
    @Test @Order(5) void absentTrustStoreCannotInstall() {
        rejected("05-missing-truststore",source("trustCertificateKeyStoreUrl",null),RejectionStage.TRUST_CONFIGURATION);
    }
    @Test @Order(6) void encryptedButUnauthenticatedModesCannotInstall() {
        for(String mode:new String[]{"PREFERRED","REQUIRED","VERIFY_CA"})rejected("06-mode-"+mode,source("sslMode",mode));
    }
    @Test @Order(7) void unsafeEffectiveUrlCannotBorrowSafeEnvironmentDeclarations() throws Exception {
        var source=OpeningProductionTestSupport.source();
        var properties=OpeningProductionTestSupport.tlsProperties();properties.remove("sslMode");source.setConnectionProperties(properties);
        source.setUrl(OpeningProductionTestSupport.jdbcUrl()+"&sslMode=REQUIRED");
        try(var connection=source.getConnection()) {
            Class<?> type=Class.forName("com.mysql.cj.jdbc.ConnectionImpl");var physical=connection.unwrap(type);
            var props=type.getMethod("getPropertySet").invoke(physical);
            var property=Class.forName("com.mysql.cj.conf.PropertySet").getMethod("getEnumProperty",String.class).invoke(props,"sslMode");
            assertEquals("REQUIRED",String.valueOf(Class.forName("com.mysql.cj.conf.RuntimeProperty").getMethod("getValue").invoke(property)));
        }
        rejected("07-url-override",source);
    }
    @Test @Order(8) void publicKeyAndSystemTrustFallbackCannotInstall() {
        rejected("08-public-key",source("allowPublicKeyRetrieval","true"));
        rejected("08-system-fallback",source("fallbackToSystemTrustStore","true"));
    }
    @Test @Order(9) void highPriorityEnvironmentCannotDowngradeDeclarations() {
        var env=environment();env.getPropertySources().addFirst(new MapPropertySource("higher-priority",Map.of(ProductionDatabaseTls.PREFIX+"sslMode","REQUIRED")));
        var gate=new OpeningCoverageEntryGate();var source=new OpeningProductionLoaderTest.RejectConnections();
        assertThrows(IllegalStateException.class,()->context(source,env,gate));
        assertEquals(0,source.calls.get());assertThrows(BizException.class,()->gate.requireNewIntent(ENTRY));
        evidence("09-environment-override",Map.of("result","REJECTED_BEFORE_CONNECTION","connections",0));
    }
    @Test @Order(10) void replacementConnectionCannotReuseStartupApproval() {
        var source=OpeningProductionTestSupport.source();var gate=new OpeningCoverageEntryGate();
        try(var context=context(source,environment(),gate)) {
            var changed=OpeningProductionTestSupport.tlsProperties();changed.setProperty("sslMode","REQUIRED");source.setConnectionProperties(changed);
            var tail=new java.util.concurrent.atomic.AtomicInteger();
            assertThrows(BizException.class,()->transaction(source).execute(status->{
                OpeningLocalConnectionBinding.write(new JdbcTemplate(source),gate.requireNewIntent(ENTRY),ENTRY);tail.incrementAndGet();return null;
            }));
            assertEquals(0,tail.get());evidence("10-replacement-connection",Map.of("result","REJECTED","businessTailHits",0));
        }
    }
    @Test @Order(11) void sameConnectionPropertyMutationIsRejectedAtMemoryOnlyTail() {
        var source=OpeningProductionTestSupport.source();var gate=new OpeningCoverageEntryGate();
        try(var context=context(source,environment(),gate)) {
            transaction(source).execute(status->{
                var binding=OpeningLocalConnectionBinding.write(new JdbcTemplate(source),gate.requireNewIntent(ENTRY),ENTRY);
                binding.verify();
                try {
                    var holder=(ConnectionHolder)TransactionSynchronizationManager.getResource(source);
                    Class<?> type=Class.forName("com.mysql.cj.jdbc.ConnectionImpl");var physical=holder.getConnection().unwrap(type);
                    var properties=type.getMethod("getPropertySet").invoke(physical);
                    var property=Class.forName("com.mysql.cj.conf.PropertySet").getMethod("getBooleanProperty",String.class).invoke(properties,"allowPublicKeyRetrieval");
                    var runtimeProperty=Class.forName("com.mysql.cj.conf.RuntimeProperty");
                    assertEquals(false,runtimeProperty.getMethod("getValue").invoke(property));
                    runtimeProperty.getMethod("setValue",Object.class).invoke(property,true);
                    assertEquals(true,runtimeProperty.getMethod("getValue").invoke(property));
                }catch(ReflectiveOperationException|java.sql.SQLException failure){throw new AssertionError(failure);}
                assertThrows(BizException.class,binding::verify);
                evidence("11-memory-tail",Map.of("result","REJECTED","mutation","allowPublicKeyRetrieval",
                        "initialBindingVerified",true,"propertyBefore",false,"propertyAfter",true,"targetVerifyReached",true));
                status.setRollbackOnly();return null;
            });
        }
    }
    @Test @Order(12) void unknownPhysicalDriverFailsClosed() {
        Connection connection=org.mockito.Mockito.mock(Connection.class);
        assertThrows(IllegalStateException.class,()->ProductionDatabaseTls.verify(connection,ProductionDatabaseTls.declaredPolicy(environment())));
        evidence("12-unknown-driver",Map.of("result","REJECTED","layer","mock unsupported driver only"));
    }
}
