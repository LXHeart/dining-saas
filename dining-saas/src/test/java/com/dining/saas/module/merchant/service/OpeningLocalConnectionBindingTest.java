package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import java.lang.reflect.InvocationTargetException;
import java.sql.Connection;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** Real pool and server connections; private constructor reflection is SYNTHETIC_TEST_ONLY, not issuance. */
class OpeningLocalConnectionBindingTest {
    static final String URL="jdbc:mysql://127.0.0.1:3418/dining_saas_opening_owned002?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true";
    // closing-b B1 L5: 周期测试库账号对经环境变量注入；env 未设时仅用 test-only 占位，不回退明文真值。
    static String dbUser(){return System.getenv().getOrDefault("DINING_TEST_DB_USERNAME","closing-b-test-only-placeholder");}
    static String dbPassword(){return System.getenv().getOrDefault("DINING_TEST_DB_PASSWORD","closing-b-test-only-placeholder");}
    HikariDataSource pool;JdbcTemplate jdbc;TransactionTemplate tx;DataSourceTransactionManager manager;
    OpeningCoverageDiagnosticOwner.Target actual;
    AtomicBoolean allowed;
    @BeforeEach void setup(){
        var cfg=new HikariConfig();cfg.setJdbcUrl(URL);cfg.setUsername(dbUser());cfg.setPassword(dbPassword());cfg.setMaximumPoolSize(3);cfg.setMinimumIdle(0);cfg.setConnectionTimeout(2000);pool=new HikariDataSource(cfg);
        jdbc=new JdbcTemplate(pool);manager=new DataSourceTransactionManager(pool);tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(5);
        actual=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
        assertEquals(3418,actual.port());assertEquals("dining_saas_opening_owned002",actual.database());assertEquals(dbUser()+"@127.0.0.1",actual.account());allowed=new AtomicBoolean(true);
    }
    @AfterEach void cleanup(){if(pool!=null)pool.close();}
    static void swap(ConnectionHolder holder,Connection connection){org.springframework.test.util.ReflectionTestUtils.invokeMethod(holder,"setConnection",connection);}
    OpeningLocalConnectionBinding bind(JdbcTemplate jdbc,OpeningCoverageDiagnosticOwner.Target target,boolean history){
        try{
            var ctor=OpeningLocalConnectionBinding.class.getDeclaredConstructor(JdbcTemplate.class,OpeningCoverageDiagnosticOwner.Target.class,Runnable.class,boolean.class);ctor.setAccessible(true);
            return ctor.newInstance(jdbc,target,(Runnable)()->check(allowed.get()),history);
        }catch(InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw new AssertionError(e.getCause());}
        catch(ReflectiveOperationException e){throw new AssertionError(e);}
    }
    static long statementCount(Connection connection)throws Exception{
        // This server's performance schema is enabled and the test account can SELECT it.
        try(var s=connection.createStatement();var r=s.executeQuery("SELECT COALESCE(SUM(COUNT_STAR),0) FROM performance_schema.events_statements_summary_by_thread_by_event_name WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID())")){assertTrue(r.next());return r.getLong(1);}
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void exactPhysicalSessionBindsAndMemoryChecksSendNoStatements(boolean history){
        tx.setReadOnly(history);OpeningLocalConnectionBinding[] saved={null};
        tx.execute(status->{
            saved[0]=bind(jdbc,actual,history);var holder=(ConnectionHolder)TransactionSynchronizationManager.getResource(pool);
            try{
                Connection connection=holder.getConnection();long before=statementCount(connection);for(int i=0;i<20;i++)saved[0].verify();long after=statementCount(connection);
                assertEquals(before+1,after,"only the second observer SELECT may increase the statement counter");
            }catch(Exception e){throw new AssertionError(e);}return null;
        });rejected(saved[0]::verify);
    }
    @ParameterizedTest @ValueSource(strings={"uuid","database","account","port","socket","datadir"})
    void actualTargetEveryFieldIsReadAndComparedBeforeBinding(String field){
        var n=tree(actual);switch(field){case "uuid"->n.put("serverUuid",ID);case "database"->n.put("database","dining_saas_opening_cov02b001");case "account"->n.put("account","other@127.0.0.1");case "port"->n.put("port",3306);case "socket"->n.put("socket","/tmp/other.sock");default->n.put("dataDirectory","/tmp/other/");}
        var target=com.dining.saas.module.merchant.service.OpeningCoverageCodec.JSON.convertValue(n,OpeningCoverageDiagnosticOwner.Target.class);
        tx.execute(s->{rejected(()->bind(jdbc,target,false));assertTrue(((ConnectionHolder)TransactionSynchronizationManager.getResource(pool)).isRollbackOnly());s.setRollbackOnly();return null;});
    }
    @ParameterizedTest @ValueSource(strings={"autoReconnect","autoReconnectForPools","reconnectAtTxEnd"})
    void reconnectingDriverConfigurationIsRejectedEvenOnTheCorrectTarget(String option){
        var ds=new DriverManagerDataSource(URL+"&"+option+"=true",dbUser(),dbPassword());var local=new JdbcTemplate(ds);var transaction=new TransactionTemplate(new DataSourceTransactionManager(ds));transaction.setIsolationLevel(Connection.TRANSACTION_READ_COMMITTED);
        transaction.execute(s->{rejected(()->bind(local,actual,false));assertTrue(((ConnectionHolder)TransactionSynchronizationManager.getResource(ds)).isRollbackOnly());s.setRollbackOnly();return null;});
    }
    @Test void swappedUnderlyingConnectionCannotRecoverAfterRestoringTheHolder(){
        assertThrows(RuntimeException.class,()->tx.execute(s->{
            var bound=bind(jdbc,actual,false);var holder=(ConnectionHolder)TransactionSynchronizationManager.getResource(pool);Connection original=holder.getConnection();
            try(var other=pool.getConnection()){
                assertNotSame(original,other);swap(holder,other);rejected(bound::verify);swap(holder,original);rejected(bound::verify);
            }catch(Exception e){throw new AssertionError(e);}finally{swap(holder,original);}return null;
        }));
    }
    @Test void changingCatalogCannotBeHiddenByKeepingTheSamePoolProxy(){
        assertThrows(RuntimeException.class,()->tx.execute(s->{
            var bound=bind(jdbc,actual,false);var holder=(ConnectionHolder)TransactionSynchronizationManager.getResource(pool);Connection c=holder.getConnection();
            try{c.setCatalog("dining_saas_opening_cov02b001");rejected(bound::verify);c.setCatalog(actual.database());rejected(bound::verify);}
            catch(Exception e){throw new AssertionError(e);}return null;
        }));
    }
    @Test void validNewConnectionNeedsItsOwnBindingAndOldBindingCannotCrossSuspension(){
        assertThrows(RuntimeException.class,()->tx.execute(s->{
            var bound=bind(jdbc,actual,false);var second=new TransactionTemplate(manager);second.setIsolationLevel(Connection.TRANSACTION_READ_COMMITTED);second.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            second.execute(inner->{bind(jdbc,actual,false).verify();rejected(bound::verify);return null;});rejected(bound::verify);return null;
        }));
    }
    @Test void leaseExpiryAtCommitMarksTheSameTransactionForRollback(){
        assertThrows(RuntimeException.class,()->tx.execute(s->{bind(jdbc,actual,false);allowed.set(false);return null;}));
    }
    @ParameterizedTest @ValueSource(strings={"none","readonly","isolation"})
    void wrongTransactionCannotCreatePhysicalBinding(String kind){
        if(kind.equals("none")){rejected(()->bind(jdbc,actual,false));return;}
        if(kind.equals("readonly"))tx.setReadOnly(true);else tx.setIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
        tx.execute(s->{rejected(()->bind(jdbc,actual,false));s.setRollbackOnly();return null;});
    }
    OpeningLocalLaunchSession syntheticSession(){
        // Only tests can invoke this private constructor. No bootstrap or evidence is implied.
        var wn=tree(permit());wn.set("target",tree(actual));var hn=tree(OpeningLocalLaunchSessionTest.history());hn.set("target",tree(actual));
        var w=JSON.convertValue(wn,LocalLaunchPermit.class);var h=JSON.convertValue(hn,LocalLaunchPermit.class);
        try{
            var ctor=OpeningLocalLaunchSession.class.getDeclaredConstructor(String.class,long.class,String.class,long.class,LocalLaunchPermit.class,LocalLaunchPermit.class,long.class,long.class);
            ctor.setAccessible(true);var session=ctor.newInstance("201",NOW-100,"101",NOW-1000,w,h,NOW,System.nanoTime());
            var consumed=new OpeningLocalLaunchSession.Consumption(1,LAUNCH,"CONSUMED","201",NOW-100,"101",NOW-1000,hash(encode(w)),hash(encode(h)),NOW);
            session.consumed(consumed,hash(encode(consumed)),new OpeningLocalLaunchSession.Heartbeat(1,LAUNCH,"201",NOW-100,hash(encode(consumed)),"1",true,true));
            return session;
        }catch(Exception e){throw new AssertionError(e);}
    }
    static final String HISTORY_ENTRY="ShopResourceService.create";
    @Test void deploymentPrecheckDoesNotConsumeRevokedHistoryBeforeBusinessAuthorization(){
        var session=syntheticSession();session.revokeHistory();var deployment=session.requireDeployment(HISTORY_ENTRY);tx.setReadOnly(true);
        var error=assertThrows(com.dining.saas.common.BizException.class,()->tx.execute(status->{
            OpeningLocalConnectionBinding.authorization(jdbc,deployment,HISTORY_ENTRY).verify();
            throw new com.dining.saas.common.BizException(2003,"SYNTHETIC_TEST_ONLY current authorization denied");
        }));assertEquals(2003,error.getCode());
    }
    @Test void deploymentAloneCannotCommitAHistoryRead(){
        var session=syntheticSession();tx.setReadOnly(true);
        rejected(()->tx.execute(status->{OpeningLocalConnectionBinding.authorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY).verify();return null;}));
    }
    @Test void sameHistoryLeasePromotesTheSamePhysicalBindingWithZeroNewSql(){
        var session=syntheticSession();session.revokeWrite();tx.setReadOnly(true);
        tx.execute(status->{
            var binding=OpeningLocalConnectionBinding.authorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY);
            var holder=(ConnectionHolder)TransactionSynchronizationManager.getResource(pool);
            try{
                long before=statementCount(holder.getConnection());binding.authorizeHistory(session.requireHistory(HISTORY_ENTRY));
                for(int i=0;i<20;i++)binding.verify();long after=statementCount(holder.getConnection());assertEquals(before+1,after);
            }catch(Exception e){throw new AssertionError(e);}return null;
        });
    }
    @Test void identicalPermitFromAnotherSessionCannotPromoteAndFailureIsSticky(){
        var session=syntheticSession();var other=syntheticSession();tx.setReadOnly(true);
        assertThrows(RuntimeException.class,()->tx.execute(status->{
            var binding=OpeningLocalConnectionBinding.authorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY);
            rejected(()->binding.authorizeHistory(other.requireHistory(HISTORY_ENTRY)));rejected(()->binding.authorizeHistory(session.requireHistory(HISTORY_ENTRY)));return null;
        }));
    }
    @Test void historyRevocationAfterPromotionRejectsCommit(){
        var session=syntheticSession();tx.setReadOnly(true);
        rejected(()->tx.execute(status->{
            var binding=OpeningLocalConnectionBinding.authorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY);
            binding.authorizeHistory(session.requireHistory(HISTORY_ENTRY));session.revokeHistory();return null;
        }));
    }
    @Test void commonDisconnectionInvalidatesExistingDeploymentBeforeAuthorization(){
        var session=syntheticSession();var deployment=session.requireDeployment(HISTORY_ENTRY);session.disconnected();tx.setReadOnly(true);
        tx.execute(status->{rejected(()->OpeningLocalConnectionBinding.authorization(jdbc,deployment,HISTORY_ENTRY));status.setRollbackOnly();return null;});
    }
    @Test void deploymentCannotBeReusedForAnotherEntry(){
        var session=syntheticSession();var deployment=session.requireDeployment(HISTORY_ENTRY);tx.setReadOnly(true);
        tx.execute(status->{rejected(()->OpeningLocalConnectionBinding.authorization(jdbc,deployment,"ShopResourceService.update"));status.setRollbackOnly();return null;});
    }
    @Test void deploymentAloneCannotCommitNewIntent(){
        var session=syntheticSession();rejected(()->tx.execute(status->{
            OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY).verify();return null;
        }));
    }
    @Test void writePromotionUsesSameSessionAndFailureRemainsSticky(){
        var session=syntheticSession();var other=syntheticSession();
        assertThrows(RuntimeException.class,()->tx.execute(status->{
            var binding=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY);
            rejected(()->binding.authorizeWrite(other.requireWrite(HISTORY_ENTRY)));rejected(()->binding.authorizeWrite(session.requireWrite(HISTORY_ENTRY)));return null;
        }));
    }
    @Test void writePromotionAndTailChecksUseOnlyMemory(){
        var session=syntheticSession();session.revokeHistory();
        tx.execute(status->{
            var binding=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY);
            var holder=(ConnectionHolder)TransactionSynchronizationManager.getResource(pool);
            try{
                long before=statementCount(holder.getConnection());binding.authorizeWrite(session.requireWrite(HISTORY_ENTRY));
                for(int i=0;i<20;i++)binding.verify();assertEquals(before+1,statementCount(holder.getConnection()));
            }catch(Exception e){throw new AssertionError(e);}return null;
        });
    }
    @Test void deploymentPrecheckPreservesCurrentAuthorizationErrorWhenWriteRevoked(){
        var session=syntheticSession();session.revokeWrite();
        var error=assertThrows(com.dining.saas.common.BizException.class,()->tx.execute(status->{
            OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY).verify();
            throw new com.dining.saas.common.BizException(2003,"SYNTHETIC_TEST_ONLY authorization denied");
        }));assertEquals(2003,error.getCode());
    }
    @Test void promotedWriteRevocationStillRejectsCommit(){
        var session=syntheticSession();rejected(()->tx.execute(status->{
            var binding=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,session.requireDeployment(HISTORY_ENTRY),HISTORY_ENTRY);
            binding.authorizeWrite(session.requireWrite(HISTORY_ENTRY));session.revokeWrite();return null;
        }));
    }
}
