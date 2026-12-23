package com.dining.saas.module.merchant.service;

import com.dining.saas.config.ProdConfigGuard;
import com.dining.saas.config.ProductionDatabaseTls;
import jakarta.annotation.PreDestroy;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.check;

/** Startup-only production assembly. There is no install endpoint, local artifact or issuer protocol. */
@Component
final class OpeningProductionLoader implements SmartInitializingSingleton,ApplicationContextAware {
    static final String TARGET_SQL="SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()";
    static final class VerifiedProductionLaunch {
        private final DataSource source;
        private final OpeningCoverageDiagnosticOwner.Target target;
        private final ProductionDatabaseTls.Policy tls;
        private final OpeningProductionAuthority authority;
        private VerifiedProductionLaunch(DataSource source,OpeningCoverageDiagnosticOwner.Target target,ProductionDatabaseTls.Policy tls){
            this.source=source;this.target=target;this.tls=tls;authority=OpeningProductionAuthority.create(this);
        }
        DataSource source(){return source;}
        OpeningCoverageDiagnosticOwner.Target target(){return target;}
        ProductionDatabaseTls.Policy tls(){return tls;}
        OpeningProductionAuthority active(){authority.requireDeployment(OpeningCreationAccess.SHOP);return authority;}
        void close(){authority.close();}
    }
    private final JdbcTemplate jdbc;
    private final Environment environment;
    private final OpeningCoverageEntryGate gate;
    private final ProdConfigGuard guard;
    private ApplicationContext applicationContext;
    private VerifiedProductionLaunch active;
    private boolean attempted,closed;
    OpeningProductionLoader(JdbcTemplate jdbc,Environment environment,OpeningCoverageEntryGate gate,ProdConfigGuard guard){
        this.jdbc=jdbc;this.environment=environment;this.gate=gate;this.guard=guard;
    }
    @Override public synchronized void afterSingletonsInstantiated(){
        check(!attempted&&!closed);attempted=true;
        String mode=environment.getProperty("dining.opening.authorization-mode","none");
        check(List.of("none","production","integration").contains(mode));
        boolean local=ProdConfigGuard.hasLocalLaunchInput(environment);
        check(!local||!Arrays.asList(environment.getActiveProfiles()).contains("prod"));
        check(!"integration".equals(mode)||(!local&&Arrays.asList(environment.getActiveProfiles()).equals(List.of("integration"))));
        if(!"production".equals(mode))return;
        check(Arrays.asList(environment.getActiveProfiles()).contains("prod")&&!local);
        guard.requireProductionConfiguration();
        try{
            var tls=ProductionDatabaseTls.declaredPolicy(environment);
            check(jdbc.getDataSource()!=null&&!TransactionSynchronizationManager.isActualTransactionActive());
            var transaction=new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            transaction.setReadOnly(true);transaction.setTimeout(30);
            var target=transaction.execute(status->{
                jdbc.execute((ConnectionCallback<Void>)connection->{ProductionDatabaseTls.verify(connection,tls);return null;});
                var observed=readTarget(jdbc);OpeningDeploymentAuthority.validateTarget(observed);
                verifyCreationSchema(jdbc);
                check(observed.equals(readTarget(jdbc)));
                jdbc.execute((ConnectionCallback<Void>)connection->{ProductionDatabaseTls.verify(connection,tls);return null;});return observed;
            });
            active=new VerifiedProductionLaunch(jdbc.getDataSource(),target,tls);gate.installProduction(active);
            org.slf4j.LoggerFactory.getLogger(OpeningProductionLoader.class).info(
                    "Opening production authority installed after Connector/J VERIFY_IDENTITY/client TLS and datasource/schema verification");
        }catch(RuntimeException failure){
            close();
            // No datasource URL, account, credentials, SQL values or driver exception text in the startup failure.
            throw new IllegalStateException("Opening production authorization failed: datasource/schema verification or installation");
        }
    }
    static OpeningCoverageDiagnosticOwner.Target readTarget(JdbcTemplate jdbc){
        return jdbc.queryForObject(TARGET_SQL,(r,n)->new OpeningCoverageDiagnosticOwner.Target(
                r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
    }
    static void verifyCreationSchema(JdbcTemplate jdbc){
        for(String table:OpeningCreationSchemaBinding.DESCRIPTORS.stream().flatMap(d->d.tables().stream()).distinct().toList()){
            check(jdbc.query("SELECT engine,table_type FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",
                    (r,n)->r.getString(1)+"/"+r.getString(2),table).equals(List.of("InnoDB/BASE TABLE")));
        }
        // Execute every fixed descriptor against the real schema with a false predicate. This checks column/query
        // compatibility and SELECT access without treating a sampled empty result as historical absence.
        jdbc.execute((ConnectionCallback<Void>)connection->{
            check("MySQL".equals(connection.getMetaData().getDatabaseProductName()));
            for(var descriptor:OpeningCreationSchemaBinding.DESCRIPTORS){
                for(var query:java.util.stream.Stream.concat(descriptor.tenantQueries().stream(),descriptor.shopQueries().stream()).toList()){
                    try(var statement=connection.prepareStatement(query.sql()+" AND 1=0")){
                        statement.setQueryTimeout(5);
                        int arguments=switch(query.arguments()){case "TENANT","SHOP"->1;case "TENANT_SHOP"->2;default->throw OpeningLocalBootstrapProtocol.protocol();};
                        for(int i=1;i<=arguments;i++)statement.setLong(i,0L);
                        try(var result=statement.executeQuery()){check(result.getMetaData().getColumnCount()==1);}
                    }
                }
            }
            return null;
        });
        OpeningWriterSchema.verify(jdbc);
    }
    @Override public void setApplicationContext(ApplicationContext context){applicationContext=context;}
    @EventListener(ContextClosedEvent.class)
    public void contextClosed(ContextClosedEvent event){if(event.getApplicationContext()==applicationContext)close();}
    @PreDestroy public synchronized void close(){closed=true;if(active!=null)active.close();}
}
