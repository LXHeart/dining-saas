package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.*;
import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.VerifiedCoverageEvidence.*;

/** SYNTHETIC_TEST_ONLY evidence; real owned MySQL, memory-only provider, all production reads observed. */
class OpeningCoverageReaderTest {
    static final long M=998489500L,S=M+1,T=M+2,A=M+3,OTHER=M+4;
    static final long AT=1794283200000L;
    static final String ENV="00000000-0000-0000-0000-000000000001",LINE="00000000-0000-0000-0000-000000000002";
    static final String REG="a".repeat(64),PROTOCOL="b".repeat(64),PROOF="c".repeat(64),AUTH="d".repeat(64),PLAN="e".repeat(64),PACKAGE="f".repeat(64);
    final KeyJson key=new KeyJson(""+M,"SHOP",""+S,"MENU");
    JdbcTemplate admin,reader;DataSource readDataSource;DataSourceTransactionManager manager;
    OpeningCoverageDiagnosticOwner.Target target;List<Change> changes=new ArrayList<>();
    final List<String> sql=new ArrayList<>();final List<Connection> detached=new ArrayList<>();Consumer<String> hook;boolean inHook,owned;
    Registration registration;Proof proof;Authorization authorization;
    @BeforeEach void setup(){
        String url=System.getProperty("spring.datasource.url");assertNotNull(url);
        // owned-instance 守卫：本套件是 DEV-SAAS-20261108-01 周期的开业覆盖安全验证 harness
        // （真实自有 MySQL 上观测生产读集合），仅在其专用实例（3418/dining_saas_opening_cov02001，
        // datadir /tmp/y2-DEV-SAAS-20261108-01/mysql-data/）上全量执行。共享电池/其他实例上
        // skip 留痕，不再以 99 例守卫断言红污染基线（triage 证据链见
        // docs/development/fix-20261116-02/tasks/backend-triage-receipt.md 第 4 件）。
        if(!url.startsWith("jdbc:mysql://127.0.0.1:3418/dining_saas_opening_cov02001?"))
            Assumptions.abort("requires owned opening-coverage instance 3418/dining_saas_opening_cov02001; got "+url);
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:3418/dining_saas_opening_cov02001?"));
        admin=new JdbcTemplate(new DriverManagerDataSource(url,System.getProperty("spring.datasource.username"),System.getProperty("spring.datasource.password")));
        assertEquals("3418|/tmp/y2-DEV-SAAS-20261108-01/mysql-data/",admin.queryForObject("SELECT CONCAT(@@port,'|',@@datadir)",String.class));
        for(String table:List.of("opening_coverage_environment","opening_source_coverage","opening_coverage_change"))assertEquals(0,admin.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class));
        assertEquals(0,admin.queryForObject("SELECT COUNT(*) FROM merchant WHERE id IN (?,?)",Integer.class,M,OTHER));
        admin.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_COV02_READER','覆盖读取合成测试',1),(?,'TEST_COV02_OTHER','其他租户',1)",M,OTHER);owned=true;
        for(long shop:List.of(S,T))admin.update("INSERT INTO shop(id,merchant_id,name,status,business_status,created_at,updated_at) VALUES(?,?,?,1,0,?,?)",shop,M,"覆盖测试店"+shop,date(AT),date(AT));
        DataSource raw=new DriverManagerDataSource(url,"cov02_reader","cov02-local-read-only");
        readDataSource=new DelegatingDataSource(raw){@Override public Connection getConnection()throws SQLException{return observe(raw.getConnection());}};
        reader=new JdbcTemplate(readDataSource);manager=new DataSourceTransactionManager(readDataSource);manager.setEnforceReadOnly(true);
        target=reader.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
        CurrentUser user=new CurrentUser();user.setUserId(A);user.setMerchantId(M);user.setTokenType(TokenType.ADMIN);user.setTokenVersion(0);user.setShopScope(new ShopScope(ShopScope.Mode.SET,Set.of(S,T),1));UserContext.set(user);TenantContext.setTenantId(M);
        registration=new Registration(REG,ENV,LINE,"1",target.fingerprint(),PROTOCOL);sql.clear();
    }
    @AfterEach void cleanup(){
        hook=null;for(Connection c:detached)try{c.close();}catch(SQLException ignored){}UserContext.clear();TenantContext.clear();if(!owned)return;
        admin.execute("DROP TRIGGER IF EXISTS cov02_reader_test_trigger");
        for(String table:List.of("opening_coverage_change","opening_source_coverage","opening_source_revision","shop"))admin.update("DELETE FROM "+table+" WHERE merchant_id IN (?,?)",M,OTHER);
        admin.update("DELETE FROM opening_coverage_environment WHERE environment_id=?",ENV);
        admin.update("DELETE FROM merchant WHERE id IN (?,?)",M,OTHER);owned=false;
    }
    static java.time.LocalDateTime date(long at){return OpeningProfileStore.date(at);}
    Connection observe(Connection raw){return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class[]{Connection.class},(p,m,args)->{
        Object result=invoke(raw,m,args);if(!(result instanceof Statement stmt))return result;
        String prepared=args!=null&&args.length>0&&args[0] instanceof String?(String)args[0]:null;
        Class<?> api=stmt instanceof PreparedStatement?PreparedStatement.class:Statement.class;
        return Proxy.newProxyInstance(api.getClassLoader(),new Class[]{api},(a,method,values)->{
            String q=method.getName().startsWith("execute")?(prepared!=null?prepared:values!=null&&values.length>0&&values[0] instanceof String?(String)values[0]:null):null;
            if(q!=null)sql.add(q);Object out=invoke(stmt,method,values);
            if(q!=null&&hook!=null&&!inHook)try{inHook=true;hook.accept(q);}finally{inHook=false;}return out;
        });
    });}
    static Object invoke(Object o,Method m,Object[] args)throws Throwable{try{return m.invoke(o,args);}catch(InvocationTargetException e){throw e.getCause();}}
    void anchor(){admin.update("INSERT INTO opening_coverage_environment VALUES(1,?,?,?,?,?)",ENV,LINE,1,REG,date(AT));}
    SourceRow source(String revision,long at){var v=new SourceRow(revision,at);admin.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,'MENU',?,?) ON DUPLICATE KEY UPDATE revision=VALUES(revision),updated_at=VALUES(updated_at)",M,S,revision,date(at));return v;}
    Change append(String operation,SourceRow beforeSource){
        CoverageRow previous=changes.isEmpty()?null:changes.get(changes.size()-1).result().targets().get(0).afterCoverage();
        long seq=changes.size()+1,at=AT+seq;String id=String.format("00000000-0000-0000-0000-%012d",seq+10);
        SourceRow afterSource=operation.equals("INIT")?(beforeSource==null?new SourceRow("1",at):beforeSource):new SourceRow(""+(number(beforeSource.revision())+1),at);
        String state=switch(operation){case "INIT"->"INACTIVE";case "ACTIVATE"->"ACTIVE";default->"REVOKED";};
        CoverageRow next=new CoverageRow(""+M,"SHOP",""+S,"MENU",POLICY,state,""+seq,ENV,PROTOCOL,PROOF,operation.equals("INIT")?null:operation.equals("ACTIVATE")?afterSource.revision():previous.activationRevision(),afterSource.revision(),id,previous==null?at:previous.createdAt(),at);
        Input input=new Input(1,ENV,LINE,"1",id,id,0,""+M,operation,"NORMAL",POLICY,PROTOCOL,PROOF,PLAN,"SYNTHETIC_TEST_ONLY",AUTH,"本地合成控制历史",at,List.of(new Before(key,previous,beforeSource)),null);
        String raw=encode(input),ih=hash(raw);Result result=new Result(1,ENV,id,ih,operation,"NORMAL","SUCCEEDED",at,List.of(new After(key,next,afterSource)));
        Change change=new Change(input,result,ih,hash(encode(result)));insert(change);changes.add(change);
        admin.update("DELETE FROM opening_source_coverage WHERE merchant_id=?",M);
        admin.update("INSERT INTO opening_source_coverage VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",M,"SHOP",S,"MENU",POLICY,state,seq,ENV,PROTOCOL,PROOF,next.activationRevision(),next.sourceFloor(),id,date(next.createdAt()),date(at));source(afterSource.revision(),afterSource.updatedAt());return change;
    }
    void insert(Change c){Input i=c.input();admin.update("INSERT INTO opening_coverage_change VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",i.environmentId(),i.commandId(),i.batchId(),i.batchIndex(),i.merchantId(),i.operation(),i.mode(),i.policyVersion(),i.protocolFingerprint(),i.proofHash(),i.planHash(),c.inputHash(),encode(i),encode(c.result()),c.resultHash(),i.operatorId(),i.authorizationHash(),date(i.preparedAt()),date(c.result().completedAt()));}
    OpeningCoverageDiagnosticOwner owner(boolean enabled){
        Permit permit=enabled?new Permit("PREPARE_READONLY",changes.isEmpty()?null:REG,changes.isEmpty()?null:ENV,changes.isEmpty()?null:LINE,changes.isEmpty()?null:"1",target.fingerprint(),PROTOCOL,PACKAGE):new Permit("LEGACY_UNREGISTERED",null,null,null,null,target.fingerprint(),null,PACKAGE);
        Proof p=proof!=null?proof:new Proof(PROOF,REG,POLICY,PROTOCOL,List.of(key),List.of("ACTIVATE","INIT","REVOKE"));
        Authorization a=authorization!=null?authorization:new Authorization(AUTH,REG,"SYNTHETIC_TEST_ONLY",List.of("ACTIVATE","INIT","REVOKE"),List.of(key),PLAN,changes.stream().map(c->c.input().commandId()).sorted().toList());
        Frozen f=new Frozen(List.of(registration),List.of(p),List.of(a));
        return new OpeningCoverageDiagnosticOwner(reader,manager,enabled,()->new OpeningCoverageDiagnosticOwner.Grant(A,M,Set.of(S,T),target,permit,f));
    }
    Map<String,Object> state(){Map<String,Object> out=new TreeMap<>();for(String table:List.of("merchant","shop","opening_source_revision","opening_source_coverage","opening_coverage_change","opening_coverage_environment"))out.put(table,admin.queryForList("SELECT * FROM "+table).stream().map(row->{var values=new TreeMap<String,String>();row.forEach((k,v)->values.put(k,v instanceof byte[] bytes?HexFormat.of().formatHex(bytes):Objects.toString(v,null)));return values.toString();}).sorted().toList());return out;}
    OpeningCoverageReader.Snapshot read(){var before=state();sql.clear();var result=owner(true).read(List.of(key));assertEquals(before,state());assertSelects();return result;}
    void assertSelects(){assertTrue(sql.stream().allMatch(q->q.startsWith("SELECT ")||q.equals("SET TRANSACTION READ ONLY")),sql.toString());}
    void reject(int code,String reason,Runnable call){var before=state();sql.clear();var e=assertThrows(BizException.class,call::run);assertAll(()->assertEquals(code,e.getCode()),()->assertEquals(reason,e.getMessage()),()->assertEquals(before,state()));assertSelects();}
    void revoked(){anchor();var a=append("INIT",null);var b=append("ACTIVATE",a.result().targets().get(0).afterSource());append("REVOKE",b.result().targets().get(0).afterSource());}
    @Test void absentIsNotInactiveAndReadOnlyAccountCannotWrite(){var result=read();assertEquals("ABSENT",result.entries().get(0).state());assertNull(result.entries().get(0).source());assertEquals("INCOMPLETE",result.entries().get(0).trust());assertThrows(org.springframework.dao.DataAccessException.class,()->reader.update("UPDATE merchant SET name=name WHERE id=?",M));}
    @Test void disabledAvoidsAllNewTableAndMetadataQueries(){var before=state();sql.clear();assertEquals("DISABLED",owner(false).read(List.of(key)).entries().get(0).state());assertTrue(sql.stream().noneMatch(q->q.contains("coverage")||q.contains("information_schema")));assertEquals(before,state());assertTrue(owner(false).readDisabled().entries().isEmpty());}
    @Test void validInactivePreservesExistingMaximumSource(){anchor();SourceRow s=source(""+MAX,AT);append("INIT",s);assertEquals(""+MAX,read().entries().get(0).source().revision());}
    @Test void validRevokedFullChainRemainsIncomplete(){revoked();var e=read().entries().get(0);assertEquals("REVOKED",e.state());assertEquals("3",e.source().revision());assertEquals("3",e.control().generation());}
    @Test void ordinaryWriterMayAdvanceWithEarlierTimestampBetweenControlCommands(){anchor();var a=append("INIT",null);source("8",AT-1000);var b=append("ACTIVATE",new SourceRow("8",AT-1000));source("12",AT-2000);append("REVOKE",new SourceRow("12",AT-2000));assertEquals("13",read().entries().get(0).source().revision());}
    @ParameterizedTest @ValueSource(strings={"missing","zero","negative","overMax","belowFloor","sameRevisionTime"})
    void invalidCurrentSourceNeverBecomesIncomplete(String kind){revoked();switch(kind){case "missing"->admin.update("DELETE FROM opening_source_revision WHERE merchant_id=?",M);case "zero"->source("0",AT);case "negative"->source("-1",AT);case "overMax"->source(""+Long.MAX_VALUE,AT);case "belowFloor"->source("2",AT);default->source("3",AT);};reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
    @ParameterizedTest @ValueSource(strings={"orphan","missingPredecessor","wrongHash","oldLastCommand","wrongTenant","changedColumn","badAfterKey"})
    void malformedFullHistoryFails(String kind){revoked();switch(kind){
        case "orphan"->admin.update("DELETE FROM opening_source_coverage WHERE merchant_id=?",M);
        case "missingPredecessor"->admin.update("DELETE FROM opening_coverage_change WHERE command_id=?",changes.get(0).input().commandId());
        case "wrongHash"->admin.update("UPDATE opening_coverage_change SET input_hash=REPEAT('0',64) WHERE merchant_id=?",M);
        case "oldLastCommand"->admin.update("UPDATE opening_source_coverage SET last_command_id=? WHERE merchant_id=?",changes.get(0).input().commandId(),M);
        case "wrongTenant"->admin.update("UPDATE opening_coverage_change SET merchant_id=? WHERE command_id=?",OTHER,changes.get(0).input().commandId());
        case "changedColumn"->admin.update("UPDATE opening_coverage_change SET operator_id='changed' WHERE merchant_id=?",M);
        case "badAfterKey"->admin.update("UPDATE opening_source_coverage SET scope_id=? WHERE merchant_id=?",T,M);
    }reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
    @ParameterizedTest @ValueSource(strings={"duplicate","unknown","missing","whitespace","numberId","leadingZero","unknownVersion","unknownPolicy"})
    void canonicalInputCannotBeRepairedBeforeHashValidation(String kind)throws Exception {anchor();append("INIT",null);Change c=changes.get(0);String raw=encode(c.input());ObjectNode n=(ObjectNode)JSON.readTree(raw);
        switch(kind){case "duplicate"->raw=raw.replace("\"contractVersion\":1","\"contractVersion\":1,\"contractVersion\":1");case "unknown"->{n.put("extra",true);raw=n.toString();}case "missing"->{n.remove("reason");raw=n.toString();}case "whitespace"->raw=" "+raw;case "numberId"->{n.put("merchantId",M);raw=n.toString();}case "leadingZero"->{n.put("merchantId","0"+M);raw=n.toString();}case "unknownVersion"->{n.put("contractVersion",2);raw=n.toString();}case "unknownPolicy"->{n.put("policyVersion","unknown");raw=n.toString();}}
        String ih=hash(raw);ObjectNode r=(ObjectNode)JSON.readTree(encode(c.result()));r.put("inputHash",ih);String result=r.toString();admin.update("UPDATE opening_coverage_change SET input_json=?,input_hash=?,result_json=?,result_hash=? WHERE merchant_id=?",raw,ih,result,hash(result),M);reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
    @ParameterizedTest @ValueSource(strings={"operator","plan","command","operation","scope","environment","target"})
    void evidenceCannotAuthorizeDifferentCommandOrEnvironment(String kind){revoked();List<String> ops=List.of("ACTIVATE","INIT","REVOKE");List<String> ids=changes.stream().map(c->c.input().commandId()).sorted().toList();
        authorization=new Authorization(AUTH,REG,kind.equals("operator")?"wrong":"SYNTHETIC_TEST_ONLY",kind.equals("operation")?List.of("INIT"):ops,kind.equals("scope")?List.of(new KeyJson(""+M,"SHOP",""+T,"MENU")):List.of(key),kind.equals("plan")?"0".repeat(64):PLAN,kind.equals("command")?List.of(ENV):ids);
        if(kind.equals("environment"))registration=new Registration(REG,LINE,LINE,"1",target.fingerprint(),PROTOCOL);if(kind.equals("target"))registration=new Registration(REG,ENV,LINE,"1","0".repeat(64),PROTOCOL);
        reject(3013,"COV_ENVIRONMENT_UNTRUSTED",()->owner(true).read(List.of(key)));}
    @Test void activeInOtherTenantStillRejects(){anchor();var c=append("INIT",null);append("ACTIVATE",c.result().targets().get(0).afterSource());admin.update("UPDATE opening_source_coverage SET merchant_id=? WHERE merchant_id=?",OTHER,M);reject(3013,"COV_ACTIVATION_NOT_IMPLEMENTED",()->owner(true).read(List.of(key)));}
    @Test void nonemptyOtherTenantWithNoAnchorIsCorrupt(){append("INIT",null);admin.update("UPDATE opening_source_coverage SET merchant_id=? WHERE merchant_id=?",OTHER,M);admin.update("UPDATE opening_coverage_change SET merchant_id=? WHERE merchant_id=?",OTHER,M);changes.clear();reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
    @ParameterizedTest @ValueSource(strings={"empty","duplicate","unsorted","crossTenant","excludedDomain","tenantScope"})
    void malformedQueriesFailBeforeSql(String kind){List<KeyJson> keys=switch(kind){case "empty"->List.of();case "duplicate"->List.of(key,key);case "unsorted"->List.of(new KeyJson(""+M,"SHOP",""+T,"MENU"),key);case "crossTenant"->List.of(key,new KeyJson(""+OTHER,"SHOP",""+T,"MENU"));case "excludedDomain"->List.of(new KeyJson(""+M,"SHOP",""+S,"MATERIAL"));default->List.of(new KeyJson(""+M,"TENANT",""+S,"STAFF"));};var owner=owner(true);reject(1000,"COV_INVALID_QUERY",()->owner.read(keys));assertTrue(sql.isEmpty());}
    @Test void unauthorizedShopFailsBeforeSql(){var owner=owner(true);reject(2003,"COV_SCOPE_DENIED",()->owner.read(List.of(new KeyJson(""+M,"SHOP",""+(S+30),"MENU"))));assertTrue(sql.isEmpty());}
    @ParameterizedTest @ValueSource(strings={"principal","tenant","permissions","scope","connection","nested"})
    void identityFailureIsStickyEvenIfNestedFailureCaught(String kind){var owner=owner(true);var hit=new AtomicBoolean();hook=q->{if(q.contains("information_schema.tables")&&hit.compareAndSet(false,true))switch(kind){
        case "principal"->UserContext.clear();case "tenant"->TenantContext.setTenantId(OTHER);case "permissions"->UserContext.get().setPermissions(Set.of("changed"));case "scope"->UserContext.get().setShopScope(new ShopScope(ShopScope.Mode.NONE,Set.of(),2));
        case "connection"->{var h=(ConnectionHolder)TransactionSynchronizationManager.getResource(readDataSource);try{detached.add(h.getConnection());var setter=ConnectionHolder.class.getDeclaredMethod("setConnection",Connection.class);setter.setAccessible(true);setter.invoke(h,readDataSource.getConnection());}catch(ReflectiveOperationException|SQLException e){throw new RuntimeException(e);}}
        case "nested"->{assertThrows(BizException.class,()->owner.read(List.of(key)));}
    }};reject(2001,"COV_IDENTITY_CHANGED",()->owner.read(List.of(key)));assertTrue(hit.get());}
    @Test void sqlFailureDoesNotReturnPartialSnapshot(){var hit=new AtomicBoolean();hook=q->{if(q.contains("opening_source_revision WHERE")&&hit.compareAndSet(false,true))throw new org.springframework.dao.QueryTimeoutException("injected storage fault");};reject(5000,"COV_STORAGE_UNAVAILABLE",()->owner(true).read(List.of(key)));assertTrue(hit.get());}
    @Test void activationIsHardClosed(){assertFalse(OpeningCoveragePolicy.ACTIVATION_SUPPORTED);reject(3013,"COV_ACTIVATION_NOT_IMPLEMENTED",OpeningCoveragePolicy::activate);assertTrue(sql.isEmpty());}
    @Test void preflightNeverAcceptsNonemptyWithoutProvider(){new OpeningCoveragePreflight(reader,manager,true);anchor();reject(3013,"COV_EVIDENCE_VERIFIER_UNAVAILABLE",()->new OpeningCoveragePreflight(reader,manager,true));}
    @Test void duplicateEvidenceHashIsNotSilentlyOverwritten(){assertThrows(BizException.class,()->new Frozen(List.of(registration,registration),List.of(),List.of()));}
    void rootSql(String query){
        try{Process p=new ProcessBuilder("/opt/homebrew/bin/mysql","--no-defaults","--socket=/tmp/y2-DEV-SAAS-20261108-01/mysql.sock","-uroot","dining_saas_opening_cov02001").redirectErrorStream(true).start();p.getOutputStream().write(query.getBytes(java.nio.charset.StandardCharsets.UTF_8));p.getOutputStream().close();String result=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,p.waitFor(),result);}
        catch(Exception e){throw new RuntimeException(e);}
    }
    @ParameterizedTest @ValueSource(strings={"opening_coverage_environment","opening_source_coverage","opening_coverage_change","opening_source_revision"})
    void missingMetadataPrivilegeIsNeverInterpretedAsNoTriggers(String table){
        rootSql("REVOKE TRIGGER ON dining_saas_opening_cov02001."+table+" FROM 'cov02_reader'@'127.0.0.1'");
        try{reject(3013,"COV_METADATA_NOT_OBSERVABLE",()->owner(true).read(List.of(key)));}
        finally{rootSql("GRANT TRIGGER ON dining_saas_opening_cov02001."+table+" TO 'cov02_reader'@'127.0.0.1'");}
        assertEquals("ABSENT",read().entries().get(0).state());
    }
    @ParameterizedTest @CsvSource({"opening_coverage_environment,environment_epoch","opening_source_coverage,generation","opening_coverage_change,batch_index","opening_source_revision,revision"})
    void visibleTriggerIsRejectedThenCleanSchemaPasses(String table,String column){
        rootSql("CREATE TRIGGER cov02_reader_test_trigger BEFORE UPDATE ON "+table+" FOR EACH ROW SET NEW."+column+"=NEW."+column);
        try{reject(3013,"COV_SCHEMA_INCOMPATIBLE",()->owner(true).read(List.of(key)));}
        finally{rootSql("DROP TRIGGER cov02_reader_test_trigger");}
        assertEquals("ABSENT",read().entries().get(0).state());
    }
    @ParameterizedTest @CsvSource({"default,ALTER TABLE opening_coverage_environment ALTER environment_epoch SET DEFAULT 1,ALTER TABLE opening_coverage_environment ALTER environment_epoch DROP DEFAULT","index,ALTER TABLE opening_source_coverage ADD INDEX cov02_extra(generation),ALTER TABLE opening_source_coverage DROP INDEX cov02_extra","collation,ALTER TABLE opening_coverage_environment MODIFY environment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,ALTER TABLE opening_coverage_environment MODIFY environment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL"})
    void javaValidatorRejectsPhysicalDrift(String kind,String changeSql,String restoreSql){admin.execute(changeSql);try{reject(3013,"COV_SCHEMA_INCOMPATIBLE",()->owner(true).read(List.of(key)));}finally{admin.execute(restoreSql);}read();}
    @Test void excessPrivilegeIsNotAcceptedAsDiagnosticIdentity(){rootSql("GRANT UPDATE ON dining_saas_opening_cov02001.merchant TO 'cov02_reader'@'127.0.0.1'");try{reject(3013,"COV_ENVIRONMENT_UNTRUSTED",()->owner(true).read(List.of(key)));}finally{rootSql("REVOKE UPDATE ON dining_saas_opening_cov02001.merchant FROM 'cov02_reader'@'127.0.0.1'");}read();}
    @ParameterizedTest @ValueSource(booleans={false,true})
    void fullChainPaginationIncludesBadLastPage(boolean corrupt){
        anchor();Change last=append("INIT",null);for(int n=0;n<50;n++){last=append("ACTIVATE",last.result().targets().get(0).afterSource());last=append("REVOKE",last.result().targets().get(0).afterSource());}
        if(corrupt){admin.update("UPDATE opening_coverage_change SET result_hash=REPEAT('0',64) WHERE command_id=?",last.input().commandId());reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
        else {assertEquals("101",read().entries().get(0).control().generation());assertEquals(2,sql.stream().filter(q->q.contains("FROM opening_coverage_change WHERE")).count());}
    }
    @Test void changedTimestampAtSamePriorRevisionBreaksTheChain(){anchor();append("INIT",null);Change c=append("ACTIVATE",new SourceRow("1",AT));append("REVOKE",c.result().targets().get(0).afterSource());reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
    @Test void completeRestoreReceiptIsExplicitlyUnsupported(){revoked();Change c=changes.get(2);Input i=c.input();var input=new Input(i.contractVersion(),i.environmentId(),i.lineageId(),i.environmentEpoch(),i.commandId(),i.batchId(),i.batchIndex(),i.merchantId(),i.operation(),"RESTORE_REVOKE",i.policyVersion(),i.protocolFingerprint(),i.proofHash(),i.planHash(),i.operatorId(),i.authorizationHash(),i.reason(),i.preparedAt(),i.targets(),new Recovery(PLAN,ENV,"1",PROOF));String raw=encode(input),ih=hash(raw);Result r=c.result();var result=new Result(1,ENV,i.commandId(),ih,"REVOKE","RESTORE_REVOKE","SUCCEEDED",r.completedAt(),r.targets());String rr=encode(result);
        admin.update("UPDATE opening_coverage_change SET mode='RESTORE_REVOKE',input_json=?,input_hash=?,result_json=?,result_hash=? WHERE command_id=?",raw,ih,rr,hash(rr),i.commandId());reject(3013,"COV_RESTORE_PROTOCOL_UNSUPPORTED",()->owner(true).read(List.of(key)));}
    OpeningCoverageDiagnosticOwner.Context context(){try{var field=OpeningCoverageDiagnosticOwner.class.getDeclaredField("ACTIVE");field.setAccessible(true);return (OpeningCoverageDiagnosticOwner.Context)((ThreadLocal<?>)field.get(null)).get();}catch(ReflectiveOperationException e){throw new RuntimeException(e);}}
    @Test void completedSnapshotContextCannotBeReused(){var capture=new AtomicReference<OpeningCoverageDiagnosticOwner.Context>();hook=q->{if(context()!=null)capture.compareAndSet(null,context());};read();hook=null;assertNotNull(capture.get());reject(2001,"COV_IDENTITY_CHANGED",()->new OpeningCoverageReader(reader).read(capture.get(),List.of(key)));assertTrue(sql.isEmpty());}
    @Test void expiredValidationBudgetCannotReturnPartialSuccess(){var hit=new AtomicBoolean();hook=q->{if(q.contains("information_schema.tables")&&hit.compareAndSet(false,true))try{var c=context();var f=c.getClass().getDeclaredField("started");f.setAccessible(true);f.setLong(c,System.nanoTime()-11_000_000_000L);}catch(ReflectiveOperationException e){throw new RuntimeException(e);}};reject(3013,"COV_VALIDATION_LIMIT",()->owner(true).read(List.of(key)));assertTrue(hit.get());}
    @Test void tooManyShopsAndKeysFailBeforeSql(){var keys=new ArrayList<KeyJson>();for(int n=0;n<26;n++)keys.add(new KeyJson(""+M,"SHOP",""+(S+n),"MENU"));reject(1000,"COV_INVALID_QUERY",()->owner(true).read(keys));assertTrue(sql.isEmpty());keys.clear();for(int n=0;n<153;n++)keys.add(key);reject(1000,"COV_INVALID_QUERY",()->owner(true).read(keys));assertTrue(sql.isEmpty());}

    @ParameterizedTest @ValueSource(strings={"duplicate","unknown","missing","whitespace","numberRevision","wrongCommand","badFloor","badGeneration","oversize"})
    void canonicalResultAndFullAfterImageAreRequired(String kind)throws Exception {anchor();append("INIT",null);Change c=changes.get(0);String raw=encode(c.result());ObjectNode n=(ObjectNode)JSON.readTree(raw);ObjectNode control=(ObjectNode)n.path("targets").get(0).path("afterCoverage");
        switch(kind){case "duplicate"->raw=raw.replace("\"status\":\"SUCCEEDED\"","\"status\":\"SUCCEEDED\",\"status\":\"SUCCEEDED\"");case "unknown"->{n.put("extra",true);raw=n.toString();}case "missing"->{n.remove("status");raw=n.toString();}case "whitespace"->raw=" "+raw;case "numberRevision"->{((ObjectNode)n.path("targets").get(0).path("afterSource")).put("revision",1);raw=n.toString();}case "wrongCommand"->{n.put("commandId",ENV);raw=n.toString();}case "badFloor"->{control.put("sourceFloor","2");raw=n.toString();}case "badGeneration"->{control.put("generation","2");raw=n.toString();}case "oversize"->{n.put("extra","x".repeat(524288));raw=n.toString();}}
        admin.update("UPDATE opening_coverage_change SET result_json=?,result_hash=? WHERE merchant_id=?",raw,hash(raw),M);reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
    @Test void realForeignParentIsDeniedBeforeHistoryScan(){admin.update("UPDATE shop SET merchant_id=? WHERE id=?",OTHER,S);reject(2003,"COV_SCOPE_DENIED",()->owner(true).read(List.of(key)));assertTrue(sql.stream().noneMatch(q->q.contains("FROM opening_coverage_change")));}
    @Test void ownedHistoryOutsideRequestedShopStillGetsChecked(){revoked();admin.update("UPDATE shop SET merchant_id=? WHERE id=?",OTHER,S);reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(new KeyJson(""+M,"SHOP",""+T,"MENU"))));}
    @ParameterizedTest @ValueSource(strings={"valid","empty","nul","tooLong","surrogate"})
    void unicodeReasonBoundaryIsExplicit(String kind)throws Exception {anchor();append("INIT",null);Change c=changes.get(0);ObjectNode i=(ObjectNode)JSON.readTree(encode(c.input()));String reason=switch(kind){case "valid"->" "+"😀".repeat(254)+" ";case "empty"->"   ";case "nul"->"a\u0000";case "tooLong"->"😀".repeat(257);default->"\ud800";};
        if(kind.equals("surrogate")){assertThrows(BizException.class,()->OpeningCoverageCodec.text(reason));return;}
        i.put("reason",reason);String raw=i.toString(),ih=hash(raw);ObjectNode r=(ObjectNode)JSON.readTree(encode(c.result()));r.put("inputHash",ih);String rr=r.toString();admin.update("UPDATE opening_coverage_change SET input_json=?,input_hash=?,result_json=?,result_hash=? WHERE merchant_id=?",raw,ih,rr,hash(rr),M);
        if(kind.equals("valid"))assertEquals("INACTIVE",read().entries().get(0).state());else reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));}
    @ParameterizedTest @ValueSource(strings={"activate","SQL","evidence","unknownDb","extra"})
    void cliCannotAcceptWriteOrArbitraryTarget(String kind){String[] args=switch(kind){case "activate"->new String[]{"activate","dining_saas_opening_cov02001"};case "SQL"->new String[]{"preflight","SELECT 1"};case "evidence"->new String[]{"preflight","--verified-evidence-json={}"};case "unknownDb"->new String[]{"preflight","mysql"};default->new String[]{"preflight","dining_saas_opening_cov02001","extra"};};reject(1000,"COV_INVALID_QUERY",()->OpeningCoveragePreflightCli.target(args));assertTrue(sql.isEmpty());}

    @ParameterizedTest @ValueSource(strings={"empty","spaces"})
    void orphanBeforeFirstCanonicalCursorCannotBeSkipped(String kind){anchor();append("INIT",null);String bad=kind.equals("empty")?"":" ".repeat(36);
        admin.update("INSERT INTO opening_coverage_change SELECT ?,?,'00000000-0000-0000-0000-000000009999',batch_index,merchant_id,operation,mode,policy_version,protocol_fingerprint,proof_hash,plan_hash,input_hash,input_json,result_json,result_hash,operator_id,authorization_hash,prepared_at,completed_at FROM opening_coverage_change WHERE environment_id=? AND command_id=?",bad,bad,ENV,changes.get(0).input().commandId());
        reject(3013,"COV_CONTROL_CORRUPT",()->owner(true).read(List.of(key)));
    }

    @Test void columnWriteGrantAlsoDisqualifiesDiagnosticIdentity(){rootSql("GRANT UPDATE(name) ON dining_saas_opening_cov02001.merchant TO 'cov02_reader'@'127.0.0.1'");try{reject(3013,"COV_ENVIRONMENT_UNTRUSTED",()->owner(true).read(List.of(key)));}finally{rootSql("REVOKE UPDATE(name) ON dining_saas_opening_cov02001.merchant FROM 'cov02_reader'@'127.0.0.1'");}}
    @Test void transactionCompletionCannotBypassValidationBudget(){var hit=new AtomicBoolean();hook=q->{if(q.contains("information_schema.tables")&&hit.compareAndSet(false,true)){var captured=context();TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
        @Override public void afterCompletion(int status){try{var field=captured.getClass().getDeclaredField("started");field.setAccessible(true);field.setLong(captured,System.nanoTime()-11_000_000_000L);}catch(ReflectiveOperationException e){throw new RuntimeException(e);}}
    });}};reject(3013,"COV_VALIDATION_LIMIT",()->owner(true).read(List.of(key)));assertTrue(hit.get());}
    @ParameterizedTest @ValueSource(strings={"beforeIdentity","afterIdentity","beforeNested"})
    void transactionCompletionCannotBypassIdentityOrStickyFailure(String phase){var o=owner(true);var hit=new AtomicBoolean();hook=q->{if(q.contains("information_schema.tables")&&hit.compareAndSet(false,true))TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
        @Override public void beforeCompletion(){if(phase.equals("beforeIdentity"))UserContext.get().setPermissions(Set.of("changed"));if(phase.equals("beforeNested"))assertThrows(BizException.class,()->o.read(List.of(key)));}
        @Override public void afterCompletion(int status){if(phase.equals("afterIdentity"))TenantContext.setTenantId(OTHER);}
    });};reject(2001,"COV_IDENTITY_CHANGED",()->o.read(List.of(key)));assertTrue(hit.get());}

}
