package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.lang.reflect.InvocationTargetException;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningCreationSchemaBindingTest.binding;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real SELECTs on the freshly recorded v421 dataset. Lease/plan construction is explicitly SYNTHETIC_TEST_ONLY. */
class OpeningCreationAccessTest {
    static final long TENANT=9_984_980_001L,SHOP=9_984_980_002L;
    RecordingJdbc jdbc;TransactionTemplate tx;DataSourceTransactionManager manager;
    OpeningCoverageDiagnosticOwner.Target target;
    OpeningLocalLaunchChannelTest.Fixture fixture;
    static final class RecordingJdbc extends JdbcTemplate {
        final List<String> sql=new ArrayList<>();Runnable afterRead;
        RecordingJdbc(DriverManagerDataSource ds){super(ds);}
        @Override public <T>T queryForObject(String sql,Class<T> type,Object...args){this.sql.add(sql);T value=super.queryForObject(sql,type,args);after();return value;}
        @Override public <T>List<T> queryForList(String sql,Class<T> type,Object...args){this.sql.add(sql);var value=super.queryForList(sql,type,args);after();return value;}
        void after(){if(afterRead!=null){var r=afterRead;afterRead=null;r.run();}}
    }
    // closing-b B1 L5: 周期测试库账号对经环境变量注入；env 未设时仅用 test-only 占位，不回退明文真值。
    static String dbUser(){return System.getenv().getOrDefault("DINING_TEST_DB_USERNAME","closing-b-test-only-placeholder");}
    static String dbPassword(){return System.getenv().getOrDefault("DINING_TEST_DB_PASSWORD","closing-b-test-only-placeholder");}
    @BeforeEach void setup(){
        var ds=new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3418/dining_saas_opening_owned002?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true",dbUser(),dbPassword());
        jdbc=new RecordingJdbc(ds);manager=new DataSourceTransactionManager(ds);tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(5);
        var identity=jdbc.queryForMap("SELECT @@port port,@@datadir datadir,DATABASE() db,CURRENT_USER() account");
        assertEquals(3418,((Number)identity.get("port")).intValue());assertEquals("/tmp/y2-DEV-SAAS-20261108-01/mysql-data/",identity.get("datadir"));assertEquals("dining_saas_opening_owned002",identity.get("db"));assertEquals(dbUser()+"@127.0.0.1",identity.get("account"));
        target=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
        fixture=new OpeningLocalLaunchChannelTest.Fixture(false);fixture.session.consumed(fixture.consumption,hash(encode(fixture.consumption)),fixture.first);
    }
    OpeningCreationAccess.Plan plan(String entry,long tenant,Long shop,OpeningCreationSchemaBinding.Binding binding){
        try{
            com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.check(OpeningCreationSchemaBinding.canCreate(binding));
            var lease=fixture.session.requireWrite(entry);
            var connection=OpeningLocalConnectionBinding.class.getDeclaredConstructor(JdbcTemplate.class,OpeningCoverageDiagnosticOwner.Target.class,Runnable.class,boolean.class);
            connection.setAccessible(true);var physical=(OpeningLocalConnectionBinding)connection.newInstance(jdbc,target,(Runnable)()->lease.check(entry),false);
            var constructor=OpeningCreationAccess.Plan.class.getDeclaredConstructor(OpeningDeploymentAuthority.WritePermit.class,JdbcTemplate.class,String.class,long.class,Long.class,OpeningCreationSchemaBinding.Binding.class,OpeningLocalConnectionBinding.class);
            constructor.setAccessible(true);return constructor.newInstance(lease,jdbc,entry,tenant,shop,binding,physical);
        }catch(InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw new AssertionError(e.getCause());}
        catch(ReflectiveOperationException e){throw new AssertionError(e);}
    }
    @ParameterizedTest @ValueSource(strings={"tenant","shop"})
    void verifiedV421PlanRunsOnActualSchemaWithoutAnyCOrCoverageQuery(String kind){
        int[] beforeCommit={0};OpeningCreationAccess.Plan[] saved={null};
        tx.execute(status->{
            if(kind.equals("tenant")){saved[0]=plan(OpeningCreationAccess.TENANT,TENANT,null,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false));OpeningCreationHistory.tenant(jdbc,TENANT,saved[0]);}
            else{saved[0]=plan(OpeningCreationAccess.SHOP,TENANT,SHOP,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false));OpeningCreationHistory.shop(jdbc,TENANT,SHOP,saved[0]);}
            beforeCommit[0]=jdbc.sql.size();return null;
        });
        assertTrue(beforeCommit[0]>20);assertEquals(beforeCommit[0],jdbc.sql.size(),"beforeCommit only checks memory");
        assertTrue(jdbc.sql.stream().anyMatch(q->q.contains("opening_request")));assertTrue(jdbc.sql.stream().anyMatch(q->q.contains("shop_opening_check_run")));
        assertTrue(jdbc.sql.stream().allMatch(q->q.startsWith("SELECT ")&&!q.contains("shop_rehearsal")&&!q.contains("information_schema")&&!q.contains("coverage")));
        rejected(saved[0]::check);
    }
    @Test void existingTenantIsRejectedAndSwallowingTheErrorCannotCommitThePlan(){
        rejected(()->tx.execute(status->{var p=plan(OpeningCreationAccess.TENANT,1,null,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false));rejected(()->OpeningCreationHistory.tenant(jdbc,1,p));return null;}));
        assertEquals(List.of("SELECT COUNT(*) FROM merchant WHERE id=?"),jdbc.sql);
    }
    @Test void deniedSchemaRejectsBeforeTheFirstHistoryQuery(){
        tx.execute(status->{rejected(()->plan(OpeningCreationAccess.SHOP,TENANT,SHOP,binding("LIVE_QUERY","DENY",false)));return null;});assertTrue(jdbc.sql.isEmpty());
    }
    @Test void falselyDeclaredLiveCOnMissingSchemaCannotCommitEvenWhenStorageErrorIsSwallowed(){
        rejected(()->tx.execute(status->{var p=plan(OpeningCreationAccess.SHOP,TENANT,SHOP,binding("LIVE_QUERY","LIVE_QUERY",true));rejected(()->OpeningCreationHistory.shop(jdbc,TENANT,SHOP,p));return null;}));
        assertTrue(jdbc.sql.stream().anyMatch(q->q.contains("shop_rehearsal")),"negative control really reaches missing C table");
    }
    @Test void neverInstalledGroupSkipsItsWholeFixedQueryGroup(){
        tx.execute(status->{var p=plan(OpeningCreationAccess.SHOP,TENANT,SHOP,binding("NEVER_PRESENT_PROVEN","NEVER_PRESENT_PROVEN",false));OpeningCreationHistory.shop(jdbc,TENANT,SHOP,p);return null;});
        assertTrue(jdbc.sql.stream().noneMatch(q->q.contains("shop_opening_check_run")||q.contains("shop_opening_material")||q.contains("shop_rehearsal")));
        assertTrue(jdbc.sql.stream().anyMatch(q->q.contains("opening_source_revision")));
    }
    @Test void leaseRevocationBetweenReadsStopsSubsequentQueriesAndCommit(){
        rejected(()->tx.execute(status->{var p=plan(OpeningCreationAccess.SHOP,TENANT,SHOP,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false));jdbc.afterRead=fixture.session::revokeWrite;rejected(()->OpeningCreationHistory.shop(jdbc,TENANT,SHOP,p));return null;}));
        assertEquals(1,jdbc.sql.size());fixture.session.requireHistory("ShopResourceService.create");
    }
    @Test void revokedLeaseAfterHistoryReadIsStillCheckedAtCommitWithoutMoreSql(){
        int[] queries={0};rejected(()->tx.execute(status->{var p=plan(OpeningCreationAccess.SHOP,TENANT,SHOP,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false));OpeningCreationHistory.shop(jdbc,TENANT,SHOP,p);queries[0]=jdbc.sql.size();fixture.session.revokeWrite();return null;}));
        assertEquals(queries[0],jdbc.sql.size());
    }
    @ParameterizedTest @ValueSource(strings={"candidate","reused","suspended","unfinished"})
    void planCannotEscapeItsCandidateTransactionOrRequiredCompletion(String kind){
        rejected(()->tx.execute(status->{
            var p=plan(OpeningCreationAccess.SHOP,TENANT,SHOP,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false));
            if(kind.equals("candidate"))rejected(()->OpeningCreationHistory.shop(jdbc,TENANT,SHOP+1,p));
            if(kind.equals("reused")){OpeningCreationHistory.shop(jdbc,TENANT,SHOP,p);rejected(()->OpeningCreationHistory.shop(jdbc,TENANT,SHOP,p));}
            if(kind.equals("suspended")){var inner=new TransactionTemplate(manager);inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);inner.execute(s->{rejected(p::check);return null;});}
            return null;
        }));
        if(!kind.equals("reused"))assertTrue(jdbc.sql.isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"none","readonly","wrong-isolation"})
    void creationPlanRequiresTheActualReadCommittedWriteTransaction(String kind){
        if(kind.equals("none")){rejected(()->plan(OpeningCreationAccess.TENANT,TENANT,null,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false)));return;}
        if(kind.equals("readonly"))tx.setReadOnly(true);else tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThrows(org.springframework.transaction.UnexpectedRollbackException.class,()->tx.execute(s->{rejected(()->plan(OpeningCreationAccess.TENANT,TENANT,null,binding("LIVE_QUERY","NEVER_PRESENT_PROVEN",false)));return null;}));assertTrue(jdbc.sql.isEmpty());
    }
}
