package com.dining.saas.module.merchant.service;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** One actual MySQL session, checked before business and by memory-only getters after the source tail. */
final class OpeningLocalConnectionBinding {
    private static final String TARGET_SQL="SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER(),CONNECTION_ID()";
    private record Observed(OpeningCoverageDiagnosticOwner.Target target,long id) {}
    private static final class Driver {
        static final Class<?> TYPE;
        static final Method SESSION,ID,DATABASE,PROXY,PROPERTIES,BOOLEAN,VALUE;
        static {
            try{
                TYPE=Class.forName("com.mysql.cj.jdbc.ConnectionImpl");
                SESSION=TYPE.getMethod("getSession");ID=TYPE.getMethod("getId");DATABASE=TYPE.getMethod("getDatabase");PROXY=TYPE.getMethod("isProxySet");PROPERTIES=TYPE.getMethod("getPropertySet");
                BOOLEAN=Class.forName("com.mysql.cj.conf.PropertySet").getMethod("getBooleanProperty",String.class);
                VALUE=Class.forName("com.mysql.cj.conf.RuntimeProperty").getMethod("getValue");
            }catch(ReflectiveOperationException e){throw new ExceptionInInitializerError(e);}
        }
    }
    private final JdbcTemplate jdbc;
    private final Runnable leaseCheck;
    private final OpeningCoverageDiagnosticOwner.Target target;
    private final ConnectionHolder holder;
    private final Connection pooled,physical;
    private final Object session;
    private final long serverConnectionId;
    private final Thread thread;
    private final boolean readOnly;
    private final OpeningDeploymentAuthority.Deployment deployment;
    private final String historyEntry;
    private OpeningDeploymentAuthority.HistoryPermit authorizedHistory;
    private OpeningDeploymentAuthority.WritePermit authorizedWrite;
    private boolean failed,completed;

    static OpeningLocalConnectionBinding write(JdbcTemplate jdbc,OpeningDeploymentAuthority.WritePermit lease,String entry){
        check(lease!=null);lease.check(entry);return new OpeningLocalConnectionBinding(jdbc,lease.target(),()->{lease.check(entry);lease.checkDataSource(jdbc.getDataSource());},false);
    }
    static OpeningLocalConnectionBinding history(JdbcTemplate jdbc,OpeningDeploymentAuthority.HistoryPermit lease,String entry){
        check(lease!=null);lease.check(entry);return new OpeningLocalConnectionBinding(jdbc,lease.target(),()->{lease.check(entry);lease.checkDataSource(jdbc.getDataSource());},true);
    }
    /** Only deployment identity is checked here, so current 2001/2003 authorization retains precedence. */
    static OpeningLocalConnectionBinding authorization(JdbcTemplate jdbc,OpeningDeploymentAuthority.Deployment deployment,String entry){
        check(deployment!=null);deployment.check(entry);
        return new OpeningLocalConnectionBinding(jdbc,deployment.target(),()->{deployment.check(entry);deployment.checkDataSource(jdbc.getDataSource());},true,deployment,entry);
    }
    static OpeningLocalConnectionBinding newIntentAuthorization(JdbcTemplate jdbc,OpeningDeploymentAuthority.Deployment deployment,String entry){
        check(deployment!=null);deployment.check(entry);
        return new OpeningLocalConnectionBinding(jdbc,deployment.target(),()->{deployment.check(entry);deployment.checkDataSource(jdbc.getDataSource());},false,deployment,entry);
    }
    void authorizeWrite(OpeningDeploymentAuthority.WritePermit lease){
        try{
            check(deployment!=null&&!readOnly&&authorizedWrite==null);verify();deployment.authorize(lease,historyEntry);
            authorizedWrite=lease;verify();
        }catch(RuntimeException e){failed=true;holder.setRollbackOnly();throw untrusted();}
    }
    void authorizeHistory(OpeningDeploymentAuthority.HistoryPermit lease){
        try{
            check(deployment!=null&&readOnly&&authorizedHistory==null);verify();deployment.authorize(lease,historyEntry);
            authorizedHistory=lease;verify();
        }catch(RuntimeException e){failed=true;holder.setRollbackOnly();throw untrusted();}
    }
    private OpeningLocalConnectionBinding(JdbcTemplate jdbc,OpeningCoverageDiagnosticOwner.Target target,Runnable leaseCheck,boolean readOnly){
        this(jdbc,target,leaseCheck,readOnly,null,null);
    }
    private OpeningLocalConnectionBinding(JdbcTemplate jdbc,OpeningCoverageDiagnosticOwner.Target target,Runnable leaseCheck,boolean readOnly,
            OpeningDeploymentAuthority.Deployment deployment,String historyEntry){
        try{
            OpeningDeploymentAuthority.validateTarget(target);check(jdbc!=null&&jdbc.getDataSource()!=null&&leaseCheck!=null);
            this.jdbc=jdbc;this.target=target;this.leaseCheck=leaseCheck;this.readOnly=readOnly;this.deployment=deployment;this.historyEntry=historyEntry;thread=Thread.currentThread();
            Object resource=TransactionSynchronizationManager.getResource(jdbc.getDataSource());check(resource instanceof ConnectionHolder);
            holder=(ConnectionHolder)resource;pooled=holder.getConnection();physical=unwrap(pooled);session=Driver.SESSION.invoke(physical);serverConnectionId=(Long)Driver.ID.invoke(physical);
            check(serverConnectionId>0);memory();
            var observed=jdbc.queryForObject(TARGET_SQL,(r,n)->new Observed(new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)),r.getLong(7)));
            check(observed!=null&&target.equals(observed.target)&&serverConnectionId==observed.id);memory();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void beforeCommit(boolean ignored){
                    verify();if(deployment!=null&&(readOnly?authorizedHistory==null:authorizedWrite==null)){failed=true;holder.setRollbackOnly();throw untrusted();}
                }
                @Override public void afterCompletion(int status){completed=true;}
            });
        }catch(Exception e){
            if(jdbc!=null&&jdbc.getDataSource()!=null&&TransactionSynchronizationManager.getResource(jdbc.getDataSource()) instanceof ConnectionHolder h)h.setRollbackOnly();
            throw untrusted();
        }
    }
    /** All called Connector/J 9.1 methods are local field/property getters, never JDBC validation or SQL. */
    void verify(){try{memory();}catch(Exception e){failed=true;holder.setRollbackOnly();throw untrusted();}}
    private void memory()throws Exception{
        check(!failed&&!completed&&Thread.currentThread()==thread&&TransactionSynchronizationManager.isActualTransactionActive()
                &&TransactionSynchronizationManager.isSynchronizationActive()&&TransactionSynchronizationManager.isCurrentTransactionReadOnly()==readOnly
                &&Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),Connection.TRANSACTION_READ_COMMITTED)
                &&TransactionSynchronizationManager.getResource(jdbc.getDataSource())==holder&&holder.getConnection()==pooled&&unwrap(pooled)==physical);
        check(Driver.SESSION.invoke(physical)==session&&((Long)Driver.ID.invoke(physical))==serverConnectionId
                &&target.database().equals(Driver.DATABASE.invoke(physical))&&!physical.isClosed()&&Boolean.FALSE.equals(Driver.PROXY.invoke(physical)));
        Object props=Driver.PROPERTIES.invoke(physical);
        for(String name:new String[]{"autoReconnect","autoReconnectForPools","reconnectAtTxEnd"})check(Boolean.FALSE.equals(Driver.VALUE.invoke(Driver.BOOLEAN.invoke(props,name))));
        if(holder.hasTimeout())holder.getTimeToLiveInMillis();leaseCheck.run();
        if(authorizedHistory!=null)deployment.authorize(authorizedHistory,historyEntry);
        if(authorizedWrite!=null)deployment.authorize(authorizedWrite,historyEntry);
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    private static Connection unwrap(Connection connection)throws Exception{
        check(connection!=null);Object actual=connection.unwrap((Class)Driver.TYPE);check(actual!=null&&actual.getClass()==Driver.TYPE);return (Connection)actual;
    }
}
