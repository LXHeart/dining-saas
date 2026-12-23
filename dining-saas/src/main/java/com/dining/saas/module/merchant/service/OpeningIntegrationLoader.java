package com.dining.saas.module.merchant.service;

import jakarta.annotation.PreDestroy;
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

/** Startup-only opt-in for merchant draft creation on an operator-pinned integration database. */
@Component
final class OpeningIntegrationLoader implements SmartInitializingSingleton,ApplicationContextAware {
    static final class VerifiedIntegrationLaunch {
        private final DataSource source;
        private final OpeningIntegrationDatabase.Policy policy;
        private final OpeningProductionAuthority authority;
        private VerifiedIntegrationLaunch(DataSource source,OpeningIntegrationDatabase.Policy policy){
            this.source=source;this.policy=policy;authority=OpeningProductionAuthority.createIntegration(this);
        }
        DataSource source(){return source;}
        OpeningIntegrationDatabase.Policy policy(){return policy;}
        OpeningProductionAuthority active(){authority.requireDeployment(OpeningCreationAccess.TENANT);return authority;}
        void close(){authority.close();}
    }
    private final JdbcTemplate jdbc;
    private final Environment environment;
    private final OpeningCoverageEntryGate gate;
    private ApplicationContext context;
    private VerifiedIntegrationLaunch active;
    private boolean attempted,closed;
    OpeningIntegrationLoader(JdbcTemplate jdbc,Environment environment,OpeningCoverageEntryGate gate){
        this.jdbc=jdbc;this.environment=environment;this.gate=gate;
    }
    @Override public synchronized void afterSingletonsInstantiated(){
        check(!attempted&&!closed);attempted=true;
        if(!"integration".equals(environment.getProperty("dining.opening.authorization-mode","none")))return;
        try{
            var policy=OpeningIntegrationDatabase.declaredPolicy(environment);
            check(jdbc.getDataSource()!=null&&!TransactionSynchronizationManager.isActualTransactionActive());
            var transaction=new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            transaction.setReadOnly(true);transaction.setTimeout(30);
            transaction.executeWithoutResult(status->{
                jdbc.execute((ConnectionCallback<Void>)connection->{OpeningIntegrationDatabase.verify(connection,policy);return null;});
                check(policy.target().equals(OpeningProductionLoader.readTarget(jdbc)));
                OpeningProductionLoader.verifyCreationSchema(jdbc);
                check(policy.target().equals(OpeningProductionLoader.readTarget(jdbc)));
                jdbc.execute((ConnectionCallback<Void>)connection->{OpeningIntegrationDatabase.verify(connection,policy);return null;});
            });
            active=new VerifiedIntegrationLaunch(jdbc.getDataSource(),policy);gate.installIntegration(active);
            org.slf4j.LoggerFactory.getLogger(OpeningIntegrationLoader.class).info(
                    "Opening integration authority installed: merchant draft creation only; pinned loopback datasource/schema verified");
        }catch(RuntimeException failure){
            close();throw new IllegalStateException("Opening integration authorization failed: configuration, datasource or schema verification");
        }
    }
    @Override public void setApplicationContext(ApplicationContext context){this.context=context;}
    @EventListener(ContextClosedEvent.class)
    public void contextClosed(ContextClosedEvent event){if(event.getApplicationContext()==context)close();}
    @PreDestroy public synchronized void close(){closed=true;if(active!=null)active.close();}
}
