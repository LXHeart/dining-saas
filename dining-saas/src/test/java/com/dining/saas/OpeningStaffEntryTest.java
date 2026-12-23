package com.dining.saas;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.dining.saas.module.account.service.AdminAccountService;
import com.dining.saas.module.account.service.AdminRoleService;
import com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch;
import com.dining.saas.module.merchant.service.OpeningProfileSyntheticLaunch;
import com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch;
import com.dining.saas.module.merchant.service.OpeningStaffWriterTx;
import java.time.Instant;
import org.springframework.http.HttpMethod;
import java.util.*;
import java.util.concurrent.atomic.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.dining.saas.module.account.service.AdminShopScopeService;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.merchant.service.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import static org.junit.jupiter.api.Assertions.*;

/** Author checks use real HTTP, current DB authorization and the exact local MySQL target. */
class OpeningTrackedStaffEntryTest extends OpeningWriterW1bFixture {
    static boolean dml(String sql){return sql.startsWith("INSERT ")||sql.startsWith("UPDATE ")||sql.startsWith("DELETE ");}
    static boolean businessDml(String sql){return dml(sql)&&(sql.contains("admin_user")||sql.contains("admin_role")||sql.contains("admin_operation_log"));}
    void closeLaunch(){if(syntheticLaunch!=null){syntheticLaunch.close();syntheticLaunch=null;}}
    void freshLaunch(){closeLaunch();syntheticLaunch=OpeningStaffSyntheticLaunch.attach(deploymentGate,jdbc);}
    void checkSource(){if(writer.enabled())staff(1);else {assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);}}
    void verifyEffect(String op){switch(op){
        case "UPDATE"->assertEquals("原姓名",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,B));
        case "DISABLE"->{assertEquals(0,jdbc.queryForObject("SELECT status FROM admin_user WHERE id=?",Integer.class,B));assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));}
        case "DELETE"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE id=?",Integer.class,B));
        case "ROLES"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user_role WHERE user_id=?",Integer.class,B));
        case "SCOPE"->{assertEquals("NONE",jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,B));assertEquals(1,jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Integer.class,B));}
        case "ROLE_CREATE"->assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=? AND role_code='test_w1b_new'",Integer.class,M));
        case "ROLE_UPDATE"->assertEquals("本地",jdbc.queryForObject("SELECT remark FROM admin_role WHERE id=?",String.class,R));
        case "ROLE_DELETE"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE id=?",Integer.class,U));
        default->assertEquals(List.of(1L),jdbc.queryForList("SELECT perm_id FROM admin_role_permission WHERE role_id=?",Long.class,R));
    }}
    @ParameterizedTest @ValueSource(strings={"MISSING","VALID"})
    void firstUpdateHttpRequiresDeploymentAndPersistsOnlyWithPermit(String mode){
        if(mode.equals("MISSING")){syntheticLaunch.close();syntheticLaunch=null;}
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=call(A,HttpMethod.PUT,"/admin/account/"+B,Map.of("realName","STAFF entry verified"));OpeningWriterW1aTest.tracing=false;
        if(mode.equals("MISSING"))assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),
                ()->assertEquals(before,snapshot()),()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),"missing deployment must precede DML"));
        else {ok(result);assertEquals("STAFF entry verified",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,B));if(writer.enabled())staff(1);else OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);}
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void fixedEntryRejectsAbsentWrongAndRevokedPermitsThenWritesOnce(String op){
        for(String mode:List.of("MISSING","PROFILE","TABLE","HISTORY_ONLY")){
            closeLaunch();AutoCloseable wrong=null;
            if(mode.equals("PROFILE"))wrong=OpeningProfileSyntheticLaunch.attach(deploymentGate,jdbc);
            if(mode.equals("TABLE"))wrong=OpeningCreationSyntheticLaunch.attachLegacy(deploymentGate,jdbc);
            if(mode.equals("HISTORY_ONLY")){freshLaunch();syntheticLaunch.revokeWrite();}
            var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            var result=send(op,A);OpeningWriterW1aTest.tracing=false;
            try{assertAll(mode+"/"+op,()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()),()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedStaffEntryTest::dml)));}
            finally{if(wrong!=null)try{wrong.close();}catch(Exception e){throw new AssertionError(e);}}
        }
        freshLaunch();syntheticLaunch.revokeHistory();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send(op,A));OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.stream().anyMatch(OpeningTrackedStaffEntryTest::businessDml));verifyEffect(op);checkSource();
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=?",Integer.class,M));
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void revokedLeaseDoesNotHideCurrentPermissionDenial(String op){
        syntheticLaunch.revokeWrite();jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);var before=snapshot();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;var result=send(op,A);OpeningWriterW1aTest.tracing=false;
        assertEquals(2003,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedStaffEntryTest::dml));
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void actualDmlThenLeaseRevocationRollsBackAndNextOwnerRecovers(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(businessDml(sql)&&hit.compareAndSet(false,true))syntheticLaunch.revokeWrite();};
        assertThrows(RuntimeException.class,()->direct(op));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        freshLaunch();FixtureActors.admin(jdbc,M,A);direct(op);assertNotEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"ROLES","PERMISSIONS","SCOPE"})
    void mutableCollectionsAreCopiedBeforePhysicalTargetSql(String mode){
        FixtureActors.admin(jdbc,M,A);var values=new ArrayList<Long>();values.add(mode.equals("ROLES")?U:mode.equals("SCOPE")?S:1L);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))values.clear();};
        switch(mode){case "ROLES"->accounts.assignRoles(B,values,"copy");case "PERMISSIONS"->roles.bindPermissions(R,values,"copy");default->scopes.update(B,new AdminShopScopeService.Update("SET",values,0L,"copy"),"copy");}
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertTrue(values.isEmpty());
        switch(mode){case "ROLES"->assertEquals(List.of(U),jdbc.queryForList("SELECT role_id FROM admin_user_role WHERE user_id=?",Long.class,B));case "PERMISSIONS"->assertEquals(List.of(1L),jdbc.queryForList("SELECT perm_id FROM admin_role_permission WHERE role_id=?",Long.class,R));default->assertEquals(List.of(S),jdbc.queryForList("SELECT shop_id FROM admin_user_shop WHERE user_id=?",Long.class,B));}
    }

    @ParameterizedTest @ValueSource(strings={"tenant","identity","token","skip","permissions","scope"})
    void firstSqlIdentityMutationCannotBeRecapturedAsAuthorization(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))switch(mode){
            case "tenant"->TenantContext.setTenantId(M+900);case "identity"->UserContext.clear();case "token"->UserContext.get().setTokenVersion(1);case "skip"->TenantContext.setSkip(true);case "permissions"->UserContext.get().setPermissions(Set.of("forged"));default->UserContext.get().setShopScope(new ShopScope(ShopScope.Mode.NONE,Set.of(),0));
        }};
        assertThrows(RuntimeException.class,()->direct("UPDATE"));OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedStaffEntryTest::dml));assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"cross-command","scope-link","initialize","participant","suspended","missing-state","nested","untyped"})
    void swallowedHelperMisuseAfterRealDmlPoisonsRetainedOwner(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(businessDml(sql)&&hit.compareAndSet(false,true)){
            Runnable misuse=()->{try{switch(mode){case "cross-command"->writer.accountDisable(B);case "scope-link"->scopes.insert(B,S);case "initialize"->scopes.initialize(new AdminUser(),S);case "participant"->writer.requireParticipant();case "nested"->accounts.update(B,"nested",null,"test");case "untyped"->writer.write(()->null);default->writer.authorize();}}catch(RuntimeException expected){caught.set(true);}};
            if(mode.equals("suspended")){var tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.executeWithoutResult(t->misuse.run());}
            else if(mode.equals("missing-state")){Object key=org.springframework.test.util.ReflectionTestUtils.getField(writer,"key");Object state=TransactionSynchronizationManager.unbindResource(key);try{misuse.run();}finally{TransactionSynchronizationManager.bindResource(key,state);}}
            else misuse.run();
        }};
        assertThrows(RuntimeException.class,()->direct("UPDATE"));OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertTrue(caught.get());assertEquals(before,snapshot());FixtureActors.admin(jdbc,M,A);direct("UPDATE");
    }

    @ParameterizedTest @ValueSource(strings={"insert","initialize","account-helper","role-helper","untyped"})
    void independentOrdinaryHelpersNeverWrite(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        assertThrows(IllegalStateException.class,()->{switch(mode){case "insert"->scopes.insert(B,S);case "initialize"->scopes.initialize(new AdminUser(),S);case "account-helper"->writer.accountUpdate(B,"forged");case "role-helper"->writer.roleUpdate(R,"forged",null);default->writer.write(()->jdbc.update("UPDATE admin_user SET real_name='forged' WHERE id=?",B));}});assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"token","disabled","merchant"})
    void currentAuthenticationRejectionPrecedesRevokedWrite(String mode){
        FixtureActors.admin(jdbc,M,A);syntheticLaunch.revokeWrite();
        if(mode.equals("token"))jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);
        else if(mode.equals("disabled"))jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);
        else jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(com.dining.saas.common.BizException.class,()->direct("UPDATE"));OpeningWriterW1aTest.tracing=false;
        assertEquals(2001,failure.getCode());assertEquals(before,snapshot());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedStaffEntryTest::dml));
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void qaHttpCurrentAuthenticationPrecedesRevokedWriteForEveryCommand(String op){
        syntheticLaunch.revokeWrite();
        for(String mode:List.of("token","disabled","merchant")){
            if(mode.equals("token"))jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);
            else if(mode.equals("disabled"))jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);
            else jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
            try{
                var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
                var result=send(op,A);OpeningWriterW1aTest.tracing=false;
                assertEquals(2001,result.path("code").asInt(),op+"/"+mode+"/"+result);
                assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedStaffEntryTest::dml));assertEquals(before,snapshot());
                System.out.println("QA_STAFF_HTTP_AUTH "+writer.enabled()+" "+op+" "+mode+" code=2001 noDml=true snapshotUnchanged=true");
            }finally{
                OpeningWriterW1aTest.tracing=false;
                jdbc.update("UPDATE admin_user SET token_version=0,status=1 WHERE id=?",A);jdbc.update("UPDATE merchant SET status=1 WHERE id=?",M);
            }
        }
    }
    @ParameterizedTest @ValueSource(strings={"HEADQUARTERS","LIMITED","FOREIGN"})
    void currentSubjectsHaveOwnPositiveControlAndCannotCrossTenant(String mode){
        long other=M+900,foreignActor=other+2;
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,other));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'W1B_ENTRY_OTHER','Other subject',1)",other);
        try{
            FixtureActors.admin(jdbc,other,foreignActor);
            long tenant=mode.equals("FOREIGN")?other:M,actor=mode.equals("FOREIGN")?foreignActor:mode.equals("LIMITED")?B:A;
            if(mode.equals("LIMITED")){jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",B);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+401,M,B,S);}
            FixtureActors.admin(jdbc,tenant,actor);if(mode.equals("LIMITED")){UserContext.get().setSuperAdmin(false);UserContext.get().setPermissions(Set.of("account:manage","overview:view"));}accounts.update(actor,"own subject update",null,"test");
            assertEquals("own subject update",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,actor));
            if(writer.enabled())assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='STAFF'",Long.class,tenant));
            var before=snapshot();var foreignBefore=jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",other);
            long deniedTarget=tenant==M?foreignActor:B;
            assertEquals(2003,assertThrows(com.dining.saas.common.BizException.class,()->accounts.update(deniedTarget,"cross denied",null,"test")).getCode());
            assertEquals(before,snapshot());assertEquals(foreignBefore,jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",other));
        }finally{
            UserContext.clear();TenantContext.clear();
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",other);
            jdbc.update("DELETE FROM merchant WHERE id=?",other);
        }
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","ROLE_PERMISSIONS"})
    void matchingHelperStillRequiresTheOriginalCompleteTargetLocks(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var helper=new AtomicBoolean();
        assertThrows(RuntimeException.class,()->fixed(op,op.equals("UPDATE")?B:R,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of()));writer.authorize();helper.set(true);
            if(op.equals("UPDATE")){writer.accountUpdate(B,"unlocked target");jdbc.update("UPDATE admin_user SET real_name='unlocked target' WHERE id=?",B);}
            else {writer.rolePermissions(R,Set.of(1L));jdbc.update("DELETE FROM admin_role_permission WHERE role_id=?",R);jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,1)",M+402,M,R);}
            return null;
        }));assertTrue(helper.get());assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"DISABLE","DELETE","ROLES","SCOPE","ROLE_PERMISSIONS","SET"})
    void intentionalSelfRevocationCommitsThenOldTokenFails(String op){
        if(op.equals("SET"))ok(call(B,HttpMethod.PUT,"/admin/account/"+B+"/shop-scope",Map.of("mode","SET","shopIds",List.of(S),"expectedVersion",0,"reason","self narrow")));else ok(send(op,B));
        if(writer.enabled())staff(1);else assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
        var before=snapshot();assertEquals(2001,call(B,HttpMethod.GET,"/admin/account/list",null).path("code").asInt());assertEquals(before,snapshot());
    }

    // STAFF-AD001/002 targeted review supplement: production and existing methods stay unchanged.
    Map<String,Object> qaReviewScopeState(){
        var state=new LinkedHashMap<String,Object>();
        state.put("accounts",jdbc.queryForList("SELECT id,merchant_id,is_super,status,scope_mode,authorization_version,token_version FROM admin_user WHERE merchant_id=? AND id IN (?,?) ORDER BY id",M,A,B));
        state.put("links",jdbc.queryForList("SELECT id,merchant_id,user_id,shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id IN (?,?) ORDER BY user_id,shop_id,id",M,A,B));
        state.put("audit",jdbc.queryForList("SELECT id,user_id,module,action,target_type,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND module='account' AND action='shop_scope_update' ORDER BY id",M));
        state.put("sources",jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",M));
        return state;
    }
    Map<String,String> qaReviewSnapshotHashes(Map<String,String> values){
        var hashes=new TreeMap<String,String>();
        try{for(var entry:values.entrySet())hashes.put(entry.getKey(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8))));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        return hashes;
    }
    CurrentUser qaReviewLimitedActor(){
        FixtureActors.admin(jdbc,M,A);var actor=UserContext.get();actor.setSuperAdmin(false);actor.setPermissions(Set.of("account:manage","overview:view"));
        var resolver=(ShopScopeResolver)org.springframework.test.util.ReflectionTestUtils.getField(guard,"scopes");
        assertNotNull(resolver);assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S),0),resolver.resolve(actor));
        assertFalse(actor.isSuperAdmin());assertTrue(actor.hasPermission("account:manage"));return actor;
    }
    @Test void qaScopeRefreshRejectsExpansionDuringTargetLinkQuery() throws Exception {
        jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='SET' WHERE id IN (?,?)",A,B);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+601,M,A,R);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?),(?,?,?,?)",M+602,M,A,S,M+603,M,B,S);
        qaReviewLimitedActor();var before=snapshot();var beforeState=qaReviewScopeState();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var control=assertThrows(com.dining.saas.common.BizException.class,()->scopes.update(B,new AdminShopScopeService.Update("ALL",List.of(),0L,"QA no injection"),"qa-staff-ad001-control"));
        OpeningWriterW1aTest.tracing=false;
        assertEquals(2003,control.getCode());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedStaffEntryTest::dml));assertTrue(before.equals(snapshot()),"no-injection denial must leave the full tenant unchanged");
        var controlSql=List.copyOf(OpeningWriterW1aTest.SQL);
        var actor=qaReviewLimitedActor();var entryScope=actor.getShopScope();var linkQueries=new AtomicInteger();var injections=new AtomicInteger();
        var queryEvents=new ArrayList<Map<String,Object>>();Object proofKey=org.springframework.test.util.ReflectionTestUtils.getField(guard,"proofKey");assertNotNull(proofKey);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{
            String normalized=sql.toUpperCase(Locale.ROOT).replaceAll("\\s+"," ");
            if(!normalized.startsWith("SELECT ")||!normalized.contains("FROM ADMIN_USER_SHOP")||!normalized.contains("FOR SHARE"))return;
            int ordinal=linkQueries.incrementAndGet();var stack=Arrays.stream(Thread.currentThread().getStackTrace()).filter(s->s.getClassName().startsWith("com.dining.saas.")).map(StackTraceElement::toString).toList();
            boolean manage=stack.stream().anyMatch(s->s.contains("AuthorizationMutationGuard.requireManage("));
            var event=new LinkedHashMap<String,Object>();event.put("ordinal",ordinal);event.put("sqlIndex",OpeningWriterW1aTest.SQL.size()-1);event.put("sql",sql);event.put("stack",stack);event.put("requireManage",manage);event.put("authorityPublished",TransactionSynchronizationManager.hasResource(proofKey));event.put("scopeBefore",actor.getShopScope());event.put("samePrincipal",UserContext.get()==actor);event.put("normalAttachReplacedEntryScope",actor.getShopScope()!=entryScope);
            if(manage){
                assertEquals(2,ordinal,"target scope-link must follow actor attach scope-link");assertSame(actor,UserContext.get());
                assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S),0),actor.getShopScope());assertNotSame(entryScope,actor.getShopScope(),"normal Guard attach must have completed");
                assertFalse(TransactionSynchronizationManager.hasResource(proofKey),"injection must precede Authority publication");
                assertTrue(stack.stream().anyMatch(s->s.contains("AuthorizationMutationGuard.lockAccounts(")));
                assertTrue(stack.stream().anyMatch(s->s.contains("ShopScopeResolver.ofLocked(")));
                assertTrue(TransactionSynchronizationManager.isActualTransactionActive());assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
                assertEquals(1,injections.incrementAndGet());actor.setShopScope(new ShopScope(ShopScope.Mode.ALL,Set.of(),0));event.put("injectedScope",actor.getShopScope());
            }
            queryEvents.add(event);
        };
        ShopScope response=null;RuntimeException failure=null;
        try{response=scopes.update(B,new AdminShopScopeService.Update("ALL",List.of(),0L,"QA target query injection"),"qa-staff-ad001-injected");}
        catch(RuntimeException problem){failure=problem;}
        finally{OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;}
        var attackSql=List.copyOf(OpeningWriterW1aTest.SQL);var after=snapshot();var afterState=qaReviewScopeState();
        String targetModeAfter=jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,B);
        var changed=before.keySet().stream().filter(k->!Objects.equals(before.get(k),after.get(k))).toList();
        assertEquals(1,injections.get(),"exact target query hook must be reached once");
        // Recover with the same limited actor's own unchanged original SET(S) object. If the
        // attacked target actually became ALL, do not reset it or hide that committed side effect.
        qaReviewLimitedActor();ShopScope recovered=scopes.update(A,new AdminShopScopeService.Update("SET",List.of(S),0L,"QA original range recovery"),"qa-staff-ad001-recovery");
        var recoveryState=qaReviewScopeState();
        var proof=new LinkedHashMap<String,Object>();proof.put("mode",writer.enabled()?"true":"false");proof.put("tenant",M);proof.put("actor",A);proof.put("target",B);proof.put("noInjectionCode",control.getCode());proof.put("noInjectionSql",controlSql);proof.put("injections",injections.get());proof.put("linkQueryEvents",queryEvents);proof.put("response",response);proof.put("exception",failure==null?null:failure.getClass().getName());proof.put("exceptionMessage",failure==null?null:failure.getMessage());proof.put("before",beforeState);proof.put("after",afterState);proof.put("beforeHashes",qaReviewSnapshotHashes(before));proof.put("afterHashes",qaReviewSnapshotHashes(after));proof.put("changedTables",changed);proof.put("businessDmlCount",attackSql.stream().filter(OpeningTrackedStaffEntryTest::businessDml).count());proof.put("sql",attackSql);proof.put("recoveryTarget",A);proof.put("recovery",recovered);proof.put("recoveryState",recoveryState);
        System.out.println("QA_STAFF_REVIEW_SCOPE_REFRESH "+json.writeValueAsString(proof));
        RuntimeException observed=failure;
        assertAll("STAFF-AD001 target-query scope drift must reject without commit",
                ()->assertNotNull(observed,"injected scope expansion must be rejected"),
                ()->assertTrue(before.equals(after),"full tenant changed tables="+changed),
                ()->assertEquals("SET",targetModeAfter,"target must retain its original restricted scope"),
                ()->assertTrue(attackSql.stream().noneMatch(OpeningTrackedStaffEntryTest::businessDml),"scope injection must not reach business DML"),
                ()->assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S),1),recovered),
                ()->assertEquals(List.of(S),jdbc.queryForList("SELECT shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=? ORDER BY shop_id",Long.class,M,A)),
                ()->assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,A)));
    }
    @Test void qaOneScopeUpdateCreatesTwoLinksAndOneStaffRevision() throws Exception {
        FixtureActors.admin(jdbc,M,A);var beforeState=qaReviewScopeState();
        long sourceBefore=jdbc.queryForObject("SELECT COALESCE(MAX(revision),0) FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND scope_id=? AND domain='STAFF'",Long.class,M,M);
        long versionBefore=jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Long.class,B);
        int tokenBefore=jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B);
        long auditBefore=jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='shop_scope_update'",Long.class,M);
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=? AND id IN (?,?) AND status=1",Integer.class,M,S,T));
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ShopScope result;
        try{result=scopes.update(B,new AdminShopScopeService.Update("SET",List.of(S,T),versionBefore,"QA two links"),"qa-staff-ad002");}
        finally{OpeningWriterW1aTest.tracing=false;}
        var sql=List.copyOf(OpeningWriterW1aTest.SQL);var afterState=qaReviewScopeState();
        var links=jdbc.queryForList("SELECT shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=? ORDER BY shop_id",Long.class,M,B);
        var target=jdbc.queryForMap("SELECT scope_mode,authorization_version,token_version FROM admin_user WHERE id=?",B);
        var audits=jdbc.queryForList("SELECT user_id,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND action='shop_scope_update' ORDER BY id",M);
        long sourceAfter=jdbc.queryForObject("SELECT COALESCE(MAX(revision),0) FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND scope_id=? AND domain='STAFF'",Long.class,M,M);
        int sourceStart=-1;for(int i=0;i<sql.size();i++)if(sql.get(i).contains("opening_source_revision")&&(sql.get(i).contains(" FOR ")||dml(sql.get(i)))){sourceStart=i;break;}
        var proof=new LinkedHashMap<String,Object>();proof.put("mode",writer.enabled()?"true":"false");proof.put("tenant",M);proof.put("actor",A);proof.put("target",B);proof.put("requestedShops",List.of(S,T));proof.put("result",result);proof.put("before",beforeState);proof.put("after",afterState);proof.put("sourceBefore",sourceBefore);proof.put("sourceAfter",sourceAfter);proof.put("sourceStart",sourceStart);proof.put("sql",sql);
        System.out.println("QA_STAFF_REVIEW_MULTI_SCOPE "+json.writeValueAsString(proof));
        assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S,T),versionBefore+1),result);assertEquals(List.of(S,T),links);
        assertEquals("SET",target.get("scope_mode"));assertEquals(versionBefore+1,((Number)target.get("authorization_version")).longValue());assertEquals(tokenBefore+1,((Number)target.get("token_version")).intValue());
        assertEquals(auditBefore+1,audits.size());var audit=audits.get(audits.size()-1);assertEquals(A,((Number)audit.get("user_id")).longValue());assertEquals(B,((Number)audit.get("target_id")).longValue());
        var afterJson=json.readTree((String)audit.get("after_json"));assertEquals("SET",afterJson.path("scope").path("mode").asText());assertEquals(versionBefore+1,afterJson.path("scope").path("authorizationVersion").asLong());assertEquals(Set.of(S,T),json.convertValue(afterJson.path("scope").path("shopIds"),new com.fasterxml.jackson.core.type.TypeReference<Set<Long>>(){}));assertEquals("QA two links",afterJson.path("reason").asText());
        assertEquals(2,sql.stream().filter(q->q.startsWith("INSERT INTO admin_user_shop")).count());
        if(writer.enabled()){
            assertEquals(sourceBefore+1,sourceAfter);staff(sourceBefore+1);assertTrue(sourceStart>=0);
            for(String q:sql.subList(sourceStart,sql.size()))assertTrue(q.contains("opening_source_revision"),"non-source SQL after source tail: "+q);
        }else{assertEquals(sourceBefore,sourceAfter);assertEquals(beforeState.get("sources"),afterState.get("sources"));OpeningTableSqlAssertions.assertNoControlSql(sql);}
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND domain='OWNER'",Integer.class,M));
    }
}

/**
 * T-RESUME-LEGW2-20261112 batch LEGW2-1 (family-1 LegacyStaff 73F whole-case replacement).
 *
 * Independent legacy class (no tracked base): all five writer flags off. Legacy semantics asserted
 * here are the production contract of OpeningStaffWriterTx with enabled=false: business writes join
 * the caller in REQUIRED/READ_COMMITTED, the source tail (verify segment + opening_source_revision
 * INSERT + merchant source lock) never runs, no source INSERT hook exists, and the entry gate's 3013
 * rejections (COV_ENVIRONMENT_UNTRUSTED / closed profile+check stores) are preserved verbatim.
 * Service-layer mutation policy (notSuper/CAS/reason/permission-gain/builtin-role) is enforced on
 * these legacy paths and is asserted with the same codes the tracked helper rules used.
 *
 * Replacement accounting (task book resume-legw2-20261112.md §2/§6 batch LEGW2-1): the 73 inherited
 * tracked-mode instances are replaced 1:1 by 18 redesigned legacy-semantic methods (73 instances).
 * Six tracked-only sub-faces are cut out with named green coverage pointers to OpeningWriterW1bTest
 * (tracked mode, 102/102 green, frozen evidence opening-cov02b-check-final-w1bc001). The 142 green
 * instances of the former label are preserved: 76 dual-mode examples re-homed verbatim (§R2) + 37
 * legacy-own examples migrated verbatim (§2.1) + green-scenario twins remaining green in the
 * untouched tracked classes.
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningLegacyStaffEntryTest {
    static final long M=998484100,A=M+1,S=M+2,T=M+3,B=M+10,R=M+20,U=M+21;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch syntheticLaunch;
    @org.junit.jupiter.api.BeforeEach void attachSyntheticDeployment(){syntheticLaunch=com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch.attach(deploymentGate,jdbc);}
    @org.junit.jupiter.api.AfterEach void detachSyntheticDeployment(){if(syntheticLaunch!=null)syntheticLaunch.close();}
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired AdminAccountService accounts;
    @Autowired AdminRoleService roles;@Autowired AdminShopScopeService scopes;
    @Autowired OpeningStaffWriterTx writer;@Autowired AuthorizationMutationGuard guard;
    boolean owned;
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertFalse(writer.enabled());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_OPENING_W1B','W1b账号合成验证',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,A);FixtureActors.admin(jdbc,M,B);
        jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='ALL',real_name='原姓名' WHERE id=?",B);
        for(long shop:List.of(S,T)){jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,0)",shop,M,"W1b店"+shop);FixtureShopOpening.opened(jdbc,manager,M,shop,shop+50);}
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'test_w1b_manager','原角色',0),(?,?,'test_w1b_unused','未使用角色',0)",R,M,U,M);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?+id,?,?,id FROM admin_permission WHERE perm_code IN('account:manage','overview:view')",M+100,M,R);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+200,M,B,R);
        UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",M);
        FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=?",M);owned=false;
    }
    String token(long actor){return jwt.generate(actor,TokenType.ADMIN,M,actor==A,Set.of("account:manage","overview:view"),false,0,0);}
    JsonNode call(long actor,HttpMethod method,String path,Object body){var headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);headers.setBearerAuth(token(actor));return http.exchange(path,method,new HttpEntity<>(body,headers),JsonNode.class).getBody();}
    JsonNode send(String op,long actor){
        long target=B;
        return switch(op){
            case "UPDATE"->call(actor,HttpMethod.PUT,"/admin/account/"+target,Map.of("realName","原姓名"));
            case "DISABLE"->call(actor,HttpMethod.POST,"/admin/account/"+target+"/disable",null);
            case "DELETE"->call(actor,HttpMethod.DELETE,"/admin/account/"+target,null);
            case "PASSWORD"->call(actor,HttpMethod.POST,"/admin/account/"+target+"/reset-pwd",Map.of("newPassword","Local-w1b-new-password"));
            case "ROLES"->call(actor,HttpMethod.PUT,"/admin/account/"+target+"/roles",List.of());
            case "SCOPE"->call(actor,HttpMethod.PUT,"/admin/account/"+target+"/shop-scope",Map.of("mode","NONE","shopIds",List.of(),"expectedVersion",0,"reason","W1b范围维护"));
            case "ROLE_CREATE"->call(actor,HttpMethod.POST,"/admin/role",Map.of("roleCode","test_w1b_new","name","新角色","remark","本地"));
            case "ROLE_UPDATE"->call(actor,HttpMethod.PUT,"/admin/role/"+R,Map.of("name","原角色","remark","本地"));
            case "ROLE_DELETE"->call(actor,HttpMethod.DELETE,"/admin/role/"+U,null);
            case "ROLE_PERMISSIONS"->call(actor,HttpMethod.PUT,"/admin/role/"+R+"/permissions",List.of(1L));
            default->throw new AssertionError(op);
        };
    }
    JsonNode ok(JsonNode value){assertNotNull(value);assertEquals(0,value.path("code").asInt(-1),value.toString());return value.path("data");}
    Map<String,String> snapshot(){var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id=?",M).toString());return out;}
    void staffAbsent(){assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));}
    void direct(String op){switch(op){case "UPDATE"->accounts.update(B,"原姓名",null,"test");case "DISABLE"->accounts.disable(B,"test");case "DELETE"->accounts.delete(B);case "ROLES"->accounts.assignRoles(B,List.of(),"test");case "SCOPE"->scopes.update(B,new AdminShopScopeService.Update("NONE",List.of(),0L,"test"),"test");case "ROLE_CREATE"->roles.create("test_direct","新角色",null,"test");case "ROLE_UPDATE"->roles.update(R,"角色",null,"test");case "ROLE_DELETE"->roles.delete(U,"test");default->roles.bindPermissions(R,List.of(),"test");}}
    /** Test bridge chooses a concrete production command and proves its callback was reached. */
    void fixed(String op,long target,java.util.function.Supplier<?> work){
        var entered=new AtomicBoolean();Runnable body=()->{entered.set(true);work.get();};
        try{switch(op){
            case "DISABLE"->writer.disableAccount(target,body);case "DELETE"->writer.deleteAccount(target,body);
            case "ROLES"->writer.assignAccountRoles(target,List.of(),ignored->body.run());
            case "SCOPE"->writer.updateScope(target,new AdminShopScopeService.Update("NONE",List.of(),0L,"test"),ignored->{body.run();return null;});
            case "ROLE_CREATE"->writer.createRole(()->{body.run();return null;});case "ROLE_DELETE"->writer.deleteRole(target,body);
            case "ROLE_PERMISSIONS"->writer.bindRolePermissions(target,List.of(),ignored->body.run());default->writer.updateAccount(target,body);
        }}finally{assertTrue(entered.get(),"fixed command must reach the helper assertion");}
    }
    static boolean dml(String sql){return sql.startsWith("INSERT ")||sql.startsWith("UPDATE ")||sql.startsWith("DELETE ");}
    static boolean businessDml(String sql){return dml(sql)&&(sql.contains("admin_user")||sql.contains("admin_role")||sql.contains("admin_operation_log"));}
    void closeLaunch(){if(syntheticLaunch!=null){syntheticLaunch.close();syntheticLaunch=null;}}
    void freshLaunch(){closeLaunch();syntheticLaunch=OpeningStaffSyntheticLaunch.attach(deploymentGate,jdbc);}
    void checkSource(){if(writer.enabled())staffEffect(1);else {assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);}}
    void staffEffect(long expected){assertEquals(List.of(Map.of("scope_type","TENANT","scope_id",M,"domain","STAFF","revision",expected)),jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=?",M));}
    void verifyEffect(String op){switch(op){
        case "UPDATE"->assertEquals("原姓名",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,B));
        case "DISABLE"->{assertEquals(0,jdbc.queryForObject("SELECT status FROM admin_user WHERE id=?",Integer.class,B));assertTrue((Integer)jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B)>=1);}
        case "DELETE"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE id=?",Integer.class,B));
        case "ROLES"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user_role WHERE user_id=?",Integer.class,B));
        case "SCOPE"->{assertEquals("NONE",jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,B));assertEquals(1,jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Integer.class,B));}
        case "ROLE_CREATE"->assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=? AND role_code='test_w1b_new'",Integer.class,M));
        case "ROLE_UPDATE"->assertEquals("本地",jdbc.queryForObject("SELECT remark FROM admin_role WHERE id=?",String.class,R));
        case "ROLE_DELETE"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE id=?",Integer.class,U));
        default->assertEquals(List.of(1L),jdbc.queryForList("SELECT perm_id FROM admin_role_permission WHERE role_id=?",Long.class,R));
    }}
    TransactionTemplate outer(){var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx;}

    // ---- Batch LEGW2-1 replacement core: 18 legacy-semantic methods covering the 73 red instances 1:1. ----

    /** N1 <- authorizedWritesAdvanceOnlyTenantStaffAndSourceIsSqlTail(9). Old faces: op ok + source row rev=1 + source SQL tail.
     *  Legacy contract: op ok + business effect persisted + source row never written + no source SQL at all (stronger than tail order). */
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void authorizedWritesCommitBusinessEffectWithoutAnySourceRow(String op){
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send(op,A));OpeningWriterW1aTest.tracing=false;
        assertNotEquals(before,snapshot());verifyEffect(op);
        staffAbsent();
        var sql=List.copyOf(OpeningWriterW1aTest.SQL);OpeningTableSqlAssertions.assertNoControlSql(sql);
        assertTrue(sql.stream().noneMatch(q->q.contains("opening_source_revision")));
    }

    /** N2 <- successfulSameValueOperationAdvancesOnceMore(5). Old faces: two same-value ops ok + source 1 then 2.
     *  Legacy contract: both ops commit, business effect holds, source never advances (never written). */
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","ROLES","ROLE_UPDATE","ROLE_PERMISSIONS"})
    void repeatedSameValueOperationsCommitWithoutSourceAdvancement(String op){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send(op,A));ok(send(op,A));OpeningWriterW1aTest.tracing=false;
        switch(op){
            case "UPDATE"->assertEquals("原姓名",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,B));
            case "DISABLE"->{assertEquals(0,jdbc.queryForObject("SELECT status FROM admin_user WHERE id=?",Integer.class,B));assertTrue(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B)>=1);}
            case "ROLES"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user_role WHERE user_id=?",Integer.class,B));
            case "ROLE_UPDATE"->assertEquals("本地",jdbc.queryForObject("SELECT remark FROM admin_role WHERE id=?",String.class,R));
            default->assertEquals(List.of(1L),jdbc.queryForList("SELECT perm_id FROM admin_role_permission WHERE role_id=?",Long.class,R));
        }
        staffAbsent();OpeningTableSqlAssertions.assertNoControlSql(List.copyOf(OpeningWriterW1aTest.SQL));
    }

    /** N3 <- legitimateSelfRevocationCommitsAndOnlyNextRequestRejectsOldToken(5). Old faces: op ok + source rev=1 + old token 2001 + tenant unchanged.
     *  Legacy contract: revocation commits with its business effect, source stays empty, old-token 2001 and unchanged tenant faces preserved verbatim. */
    @ParameterizedTest @ValueSource(strings={"DISABLE","DELETE","ROLES","SCOPE","ROLE_PERMISSIONS"})
    void selfRevocationCommitsWithoutSourceAndOldTokenStillRejected(String op){
        ok(send(op,B));
        switch(op){
            case "DISABLE"->{assertEquals(0,jdbc.queryForObject("SELECT status FROM admin_user WHERE id=?",Integer.class,B));assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));}
            case "DELETE"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE id=?",Integer.class,B));
            case "ROLES"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user_role WHERE user_id=?",Integer.class,B));
            case "SCOPE"->{assertEquals("NONE",jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,B));assertEquals(1,jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Integer.class,B));}
            default->{assertEquals(List.of(1L),jdbc.queryForList("SELECT perm_id FROM admin_role_permission WHERE role_id=?",Long.class,R));assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));}
        }
        staffAbsent();
        var before=snapshot();assertEquals(2001,call(B,HttpMethod.GET,"/admin/account/list",null).path("code").asInt());assertEquals(before,snapshot());
    }

    /** N4 <- rolePermissionsRevokesAllHoldersButAdvancesStaffOnlyOnce(1). Old faces: all holders bumped exactly once + staff source advanced once.
     *  Legacy contract: holder revocation (service level) bumps each holder exactly once; no source row exists to advance. */
    @Test void rolePermissionsRevokesAllHoldersExactlyOnceWithoutSourceRow(){
        long other=M+11;FixtureActors.admin(jdbc,M,other);jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='ALL' WHERE id=?",other);jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+201,M,other,R);UserContext.clear();TenantContext.clear();
        ok(send("ROLE_PERMISSIONS",A));assertEquals(List.of(1,1),jdbc.queryForList("SELECT token_version FROM admin_user WHERE id IN(?,?) ORDER BY id",Integer.class,B,other));
        staffAbsent();
    }

    /** N5 <- passwordAndStaffWriterActuallyWaitOnMerchantInBothDirections(3 red of 4). Old faces: merchant-row mutex (actual InnoDB waiter) + both complete + write ok + source rev=1 + token bump; 4th scenario (password-first-actor rejection) stays green in OpeningWriterW1bTest.
     *  Legacy contract: mutex and completion faces preserved; write commits with code 0 and no source row. */
    @ParameterizedTest @ValueSource(strings={"writer-first-target","password-first-target","writer-first-actor"})
    void merchantMutexSerializesPasswordAndLegacyStaffWrite(String scenario)throws Exception{
        boolean writerFirst=scenario.startsWith("writer");
        var held=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&gate.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            java.util.concurrent.Future<JsonNode> write,password;
            if(writerFirst){write=pool.submit(()->send("UPDATE",scenario.endsWith("actor")?B:A));assertTrue(held.await(5,java.util.concurrent.TimeUnit.SECONDS));password=pool.submit(()->send("PASSWORD",A));}
            else{password=pool.submit(()->send("PASSWORD",A));assertTrue(held.await(5,java.util.concurrent.TimeUnit.SECONDS));write=pool.submit(()->send("UPDATE",A));}
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(write.isDone());assertFalse(password.isDone());release.countDown();
            var result=write.get(10,java.util.concurrent.TimeUnit.SECONDS);ok(password.get(10,java.util.concurrent.TimeUnit.SECONDS));OpeningWriterW1aTest.afterSql=null;
            assertEquals(0,result.path("code").asInt(),result.toString());
            staffAbsent();
            assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,java.util.concurrent.TimeUnit.SECONDS));}
    }

    /** N6 <- tenantStaffInvalidatesBothShopsWithoutChangingHistoricalRowsOrOtherTenant(2). Old faces: profile/check/material history built + SOURCE_CHANGED invalidation of both M shops + historical rows unchanged + foreign tenant unchanged + staff source rev=1.
     *  Cut out (tracked-only, needs profile-enabled/check-material stores): the SOURCE_CHANGED invalidation face; green coverage pointer = OpeningWriterW1bTest#tenantStaffInvalidatesBothShopsWithoutChangingHistoricalRowsOrOtherTenant (tracked, green).
     *  Legacy contract: opening profile save stays closed (3013, exact message), staff operation commits, historical opening tables stay empty/unchanged, foreign tenant rows byte-identical, source empty. */
    @ParameterizedTest @ValueSource(strings={"UPDATE","DELETE"})
    void tenantStaffOperationKeepsOtherTenantUnchangedAndOpeningSavesClosed(String operation){
        long foreign=M+800;assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,foreign));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'LEGW21_HISTORY_FOREIGN','历史异商户对照',1)",foreign);
        try{
            FixtureEntitlements.active(jdbc,foreign);FixtureActors.admin(jdbc,foreign,foreign+1);jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'历史对照店',1,0)",foreign+2,foreign);FixtureShopOpening.opened(jdbc,manager,foreign,foreign+2,foreign+52);UserContext.clear();TenantContext.clear();
            var foreignBefore=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))foreignBefore.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",foreign).toString());
            var historicBefore=new TreeMap<String,String>();for(String table:List.of("shop_opening_profile","shop_opening_check_run","shop_opening_material","opening_request"))historicBefore.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id IN (?,?) ORDER BY merchant_id,id",M,foreign).toString());
            var profile=json.createObjectNode().put("contractVersion",1).put("requestId","legacy-profile-"+operation).put("reason","负责人来源历史").put("expectedProfileVersion","0").put("openingOwnerId",Long.toString(B)).put("fulfillmentMode","KDS");
            var rejected=call(A,HttpMethod.PUT,"/admin/shop/"+S+"/opening/profile",profile);
            assertEquals(3013,rejected.path("code").asInt(),rejected.toString());
            assertEquals("开业资料保存暂未开放，请保留原申请",rejected.path("msg").asText(),rejected.toString());
            var before=snapshot();
            ok(send(operation,A));assertNotEquals(before,snapshot());
            for(var entry:foreignBefore.entrySet())assertEquals(entry.getValue(),jdbc.queryForList("SELECT * FROM `"+entry.getKey()+"` WHERE merchant_id=?",foreign).toString(),entry.getKey());
            for(var entry:historicBefore.entrySet())assertEquals(entry.getValue(),jdbc.queryForList("SELECT * FROM "+entry.getKey()+" WHERE merchant_id IN (?,?) ORDER BY merchant_id,id",M,foreign).toString(),entry.getKey());
            for(String table:List.of("opening_source_revision","opening_request","shop_opening_check_run","shop_opening_material","shop_opening_profile"))assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=?",Integer.class,M),table);
        }finally{UserContext.clear();TenantContext.clear();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",foreign);FixtureEntitlements.cleanup(jdbc,foreign);jdbc.update("DELETE FROM merchant WHERE id=?",foreign);}
    }

    /** N7 <- measuredWholeTenantProjectionAndHolderMutation(3). Old faces: scale fixture + projection query count == 10 + holder bumps count+1 + merchant held until last SQL + staff source rev=1 + capacity metrics.
     *  Legacy contract: identical measurement faces; the write commits and the source row count stays zero. */
    @ParameterizedTest @ValueSource(strings={"name-1000","holders-100","holders-1000"})
    void measuredWholeTenantProjectionAndHolderMutationLegacyCommits(String scenario)throws Exception{
        int count=Integer.parseInt(scenario.substring(scenario.indexOf('-')+1));var ids=new ArrayList<Long>();for(int i=0;i<count;i++)ids.add(M+10000+i);
        jdbc.batchUpdate("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode,real_name) VALUES(?,?,?,'capacity-local-not-login',0,1,'SET','规模账号')",ids,250,(ps,id)->{ps.setLong(1,id);ps.setLong(2,M);ps.setString(3,"w1b-capacity-"+id);});
        jdbc.batchUpdate("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",ids,250,(ps,id)->{ps.setLong(1,id+100000);ps.setLong(2,M);ps.setLong(3,id);ps.setLong(4,R);});
        jdbc.batchUpdate("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",ids,250,(ps,id)->{ps.setLong(1,id+200000);ps.setLong(2,M);ps.setLong(3,id);ps.setLong(4,S);});
        FixtureActors.admin(jdbc,M,A);
        var columns=Map.of("admin_user","id,merchant_id,shop_id,scope_mode,authorization_version,username,password_hash,real_name,is_super,status,token_version","admin_role","id,merchant_id,role_code,name,remark,is_super","admin_user_role","merchant_id,user_id,role_id","admin_user_shop","merchant_id,user_id,shop_id","admin_role_permission","merchant_id,role_id,perm_id");
        var counts=new TreeMap<String,Integer>();long projectionBytes=0;for(var entry:columns.entrySet()){var rows=jdbc.queryForList("SELECT "+entry.getValue()+" FROM "+entry.getKey()+" WHERE merchant_id=?",M);counts.put(entry.getKey(),rows.size());projectionBytes+=json.writeValueAsBytes(rows).length;}
        var statements=new AtomicLong();var projections=new AtomicLong();var firstMerchant=new AtomicLong();var end=new AtomicLong();
        var memory=java.lang.management.ManagementFactory.getMemoryMXBean();long initialHeap=memory.getHeapMemoryUsage().getUsed();var peak=new AtomicLong(initialHeap);
        var sampler=java.util.concurrent.Executors.newSingleThreadScheduledExecutor();sampler.scheduleAtFixedRate(()->peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(),Math::max),0,5,java.util.concurrent.TimeUnit.MILLISECONDS);
        OpeningWriterW1aTest.afterSql=sql->{statements.incrementAndGet();if(sql.startsWith("SELECT ")&&columns.keySet().stream().anyMatch(table->sql.contains(" FROM "+table+" WHERE merchant_id=?")))projections.incrementAndGet();if(sql.contains("FROM merchant")&&sql.contains("FOR UPDATE"))firstMerchant.compareAndSet(0,System.nanoTime());end.set(System.nanoTime());};
        long start=System.nanoTime();try{if(scenario.startsWith("name"))accounts.update(B,"规模验证",null,"local-capacity");else roles.bindPermissions(R,List.of(1L),"local-capacity");}finally{OpeningWriterW1aTest.afterSql=null;sampler.shutdown();assertTrue(sampler.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS));}
        long elapsed=System.nanoTime()-start;staffAbsent();assertTrue(firstMerchant.get()>0);
        if(scenario.startsWith("holders"))assertEquals(count+1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND is_super=0 AND token_version=1 AND authorization_version=1",Integer.class,M));
        // The "exactly 10 bounded projection reads" face belongs to the tracked writer's expected-state capture+verify
        // reads (enabled-only machinery): cut out per task book 2.2 with green coverage pointer
        // OpeningWriterW1bTest#measuredWholeTenantProjectionAndHolderMutation (tracked, green). The legacy read count
        // stays an observed metric only.
        System.out.println("LEGW21_CAPACITY "+json.writeValueAsString(Map.of("scenario",scenario,"rows",counts,"projectionUtf8Bytes",projectionBytes,"projectionQueries",projections.get(),"sqlStatements",statements.get(),"wallMs",elapsed/1_000_000.0,"merchantHeldUntilLastSqlMs",(end.get()-firstMerchant.get())/1_000_000.0,"sampledInitialHeap",initialHeap,"sampledPeakHeap",peak.get(),"boundary","local serial direct-service measurement under legacy writer flags; no competing writer; not a production SLA")));
    }

    /** N8 <- actualSourceInsertFailureRollsBackAllTenantDataAndAllowsFreshRetry(9). Old faces: source INSERT hook reached + whole-tenant rollback + fresh retry succeeds.
     *  Cut out (tracked-only): rollback driven by an actual source INSERT failure; green coverage pointer = OpeningWriterW1bTest#actualSourceInsertFailureRollsBackAllTenantDataAndAllowsFreshRetry (tracked, green).
     *  Legacy contract: the source INSERT hook is never reached (zero hits), the write commits with its business effect, source stays empty. */
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void authorizedWritesCommitWithoutAnySourceInsertHook(String op){
        var before=snapshot();var hits=new AtomicInteger();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision"))hits.incrementAndGet();};
        ok(send(op,A));OpeningWriterW1aTest.afterSql=null;
        assertEquals(0,hits.get(),"legacy write path must never issue the source INSERT");assertNotEquals(before,snapshot());verifyEffect(op);
        staffAbsent();
    }

    /** N9 <- contextRemovedAfterSourceInsertRollsBackWithAuthenticationError(2). Old faces: context tampering at the source-insert point -> 2001 + rollback + retry ok.
     *  Legacy contract: the entry identity must stay bound through the whole command; tampering at the audit point (the last service DML) is rejected with 2001 and rolls back; retry commits; source empty. */
    @ParameterizedTest @ValueSource(strings={"tenant","identity"})
    void contextRemovedAfterActualAuditSqlRollsBackLegacyCommand(String field){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){if(field.equals("tenant"))TenantContext.clear();else UserContext.clear();}};
        assertEquals(2001,send("UPDATE",A).path("code").asInt());
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);ok(send("UPDATE",A));
        staffAbsent();
    }

    /** N10 <- swallowedCallsAfterActualSourceWriteAreSticky(5). Old faces: helper misuse swallowed after the source write poisons the retained owner -> write rejected + tenant unchanged.
     *  Legacy contract: misuse inside an active legacy command still throws and its swallowed failure stays sticky (the owner is poisoned and the command rejects with rollback) for mark/participant/scope/nested-write; re-authorize without state capture is accepted and the legacy command commits (documented legacy difference; the tracked poison face for the source-write point is covered green by OpeningWriterW1bTest#swallowedCallsAfterActualSourceWriteAreSticky). */
    @ParameterizedTest @ValueSource(strings={"mark","authorize","participant","scope","nested-write"})
    void swallowedHelperMisuseAfterActualBusinessSqlPoisonsLegacyOwner(String action){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(businessDml(sql)&&hit.compareAndSet(false,true)){
            try{switch(action){case "mark"->writer.accountUpdate(B,"原姓名");case "authorize"->writer.authorize();case "participant"->writer.requireParticipant();case "scope"->scopes.insert(B,S);default->writer.write(()->null);}}catch(RuntimeException expected){caught.set(true);}
        }};
        if(action.equals("authorize")){direct("UPDATE");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertFalse(caught.get(),"legacy re-authorize without state capture is accepted");assertNotEquals(before,snapshot());}
        else{assertThrows(RuntimeException.class,()->direct("UPDATE"));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertTrue(caught.get(),"misuse must be catchable at the call site");assertEquals(before,snapshot(),"the swallowed misuse must stay sticky for the retained owner");}
        FixtureActors.admin(jdbc,M,A);direct("UPDATE");assertNotEquals(before,snapshot());
        staffAbsent();
    }

    /** N11 <- secondRevocationBatchFailureRollsBackEveryHolderPermissionsAuditAndSource(1). Old faces: 251-holder batch revocation, injected 2nd-batch failure, full rollback, fresh retry commits, 252 holders revoked, actor untouched, staff source rev=1.
     *  Legacy contract: identical batch/rollback/retry/holder faces (service level); the final source face becomes source-absent. */
    @Test void revocationBatchFailureRollsBackLegacyCommandWithoutSource(){
        var ids=new ArrayList<Long>();for(int i=0;i<251;i++)ids.add(M+10000+i);
        jdbc.batchUpdate("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'batch-test-only',0,1,'ALL')",ids,250,(ps,id)->{ps.setLong(1,id);ps.setLong(2,M);ps.setString(3,"batch-holder-"+id);});
        jdbc.batchUpdate("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",ids,250,(ps,id)->{ps.setLong(1,id+100000);ps.setLong(2,M);ps.setLong(3,id);ps.setLong(4,R);});
        var before=snapshot();var batches=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE admin_user SET token_version=token_version+1,authorization_version=authorization_version+1 WHERE merchant_id=? AND id IN (")&&batches.incrementAndGet()==2){
            assertEquals(252,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND token_version=1 AND authorization_version=1",Integer.class,M));
            throw new IllegalStateException("AFTER_SECOND_ACTUAL_REVOCATION_BATCH");
        }};
        assertNotEquals(0,send("ROLE_PERMISSIONS",A).path("code").asInt());OpeningWriterW1aTest.afterSql=null;
        assertEquals(2,batches.get());assertEquals(before,snapshot());
        ok(send("ROLE_PERMISSIONS",A));
        assertEquals(252,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND token_version=1 AND authorization_version=1",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,A));
        staffAbsent();
    }

    /** N12 <- foreignRoleBindingsCannotRevokeAccountsOfAnotherTenant[1] (malformed=false). Old faces: holder revocation commits + foreign tenant rows unchanged + staff source rev=1. ([2] malformed=true stays green in OpeningWriterW1bTest.)
     *  Legacy contract: revocation commits (holder token bumped), foreign rows byte-identical, source empty. */
    @Test void legitimateHolderRevocationFromTenantScopeKeepsForeignRowsWithoutSource(){
        long foreign=M+900,foreignActor=foreign+1;
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,foreign));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'LEGW21_FOREIGN_REVOKE','异租户撤权验证',1)",foreign);
        try{
            FixtureActors.admin(jdbc,foreign,foreignActor);
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+401,foreign,foreignActor,R);
            UserContext.clear();TenantContext.clear();var before=snapshot();
            var foreignBefore=jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",foreign);
            ok(send("ROLE_PERMISSIONS",A));
            assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));
            assertEquals(foreignBefore,jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",foreign));
            assertNotEquals(before,snapshot());staffAbsent();
        }finally{
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",foreign);
            jdbc.update("DELETE FROM merchant WHERE id=?",foreign);
        }
    }

    /** N13 <- corruptAndExhaustedSourcesRollbackTheActualBusinessWrite(4). Old faces: pre-inserted corrupt/exhausted source rows are verified -> 3013/3014 rejection + tenant unchanged.
     *  Cut out (tracked-only): the verify-segment rejection codes; green coverage pointer = OpeningWriterW1bTest#corruptAndExhaustedSourcesRollbackTheActualBusinessWrite (tracked, green).
     *  Legacy contract: the write path never reads or verifies pre-existing source rows (traced SQL contains no source mention), the command commits with business effect, the manual rows stay byte-identical. */
    @ParameterizedTest @ValueSource(longs={0,-1,Long.MAX_VALUE,Long.MAX_VALUE-1})
    void legacyWritePathIgnoresPreexistingCorruptSourceRows(long value){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',?,NOW(3))",M,M,value);var before=snapshot();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send("UPDATE",A));OpeningWriterW1aTest.tracing=false;
        var sql=List.copyOf(OpeningWriterW1aTest.SQL);OpeningTableSqlAssertions.assertNoControlSql(sql);
        assertTrue(sql.stream().noneMatch(q->q.contains("opening_source_revision")),"legacy write must not touch source rows");
        assertNotEquals(before,snapshot());verifyEffect("UPDATE");
        assertEquals(value,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='STAFF'",Long.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
    }

    /** N14 <- unplannedAuthorizationDriftAfterActualAuditIsRejectedBeforeAnySource(6). Old faces: post-audit authorization drift -> 3013 rejection before any source + tenant unchanged.
     *  Cut out (tracked-only): the pre-source drift rejection; green coverage pointer = OpeningWriterW1bTest#unplannedAuthorizationDriftAfterActualAuditIsRejectedBeforeAnySource (tracked, green).
     *  Legacy contract: no source re-verification exists; the command commits with the drift and audit committed together; the traced SQL contains no source mention; entry-time authorization faces are covered by the other legacy examples. */
    @ParameterizedTest @ValueSource(strings={"status","token","scope","role","grant","merchant"})
    void legacyCommitProceedsAfterPostAuditDriftWithoutSourceReverify(String field){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))switch(field){
            case "status"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",B);
            case "token"->jdbc.update("UPDATE admin_user SET token_version=token_version+1 WHERE id=?",B);
            case "scope"->jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",B);
            case "role"->jdbc.update("DELETE FROM admin_user_role WHERE merchant_id=? AND user_id=?",M,B);
            case "grant"->jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND role_id=?",M,R);
            default->jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
        }};
        ok(send("UPDATE",A));OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());
        var sql=List.copyOf(OpeningWriterW1aTest.SQL);OpeningTableSqlAssertions.assertNoControlSql(sql);
        switch(field){
            case "status"->assertEquals(0,jdbc.queryForObject("SELECT status FROM admin_user WHERE id=?",Integer.class,B));
            case "token"->assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));
            case "scope"->assertEquals("NONE",jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,B));
            case "role"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user_role WHERE merchant_id=? AND user_id=?",Integer.class,M,B));
            case "grant"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role_permission WHERE merchant_id=? AND role_id=?",Integer.class,M,R));
            default->assertEquals(0,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='update'",Long.class,M));
        staffAbsent();
    }

    /** N15 <- scopeHelperBindsOriginalCasAndReasonAndKeepsFailureSticky(6). Old faces: writer-helper scope CAS/reason validation (stale->3014, null/negative version and null/blank/long reason->1000) + swallowed failure rolls back the follow-up write.
     *  Legacy contract: the same rules run on the service path (StaffMutationRules.scopeRequest/scopeVersion + DB-level CAS) with identical codes; rejection leaves the tenant unchanged; a well-formed retry succeeds; source empty. */
    @ParameterizedTest @ValueSource(strings={"stale","null-version","negative-version","null-reason","blank-reason","long-reason"})
    void scopeCasAndReasonPolicyEnforcedOnLegacyServicePath(String scenario){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        Long version=switch(scenario){case "stale"->1L;case "null-version"->null;case "negative-version"->-1L;default->0L;};
        String reason=switch(scenario){case "null-reason"->null;case "blank-reason"->" ";case "long-reason"->"x".repeat(257);default->"test";};
        var failure=assertThrows(com.dining.saas.common.BizException.class,()->scopes.update(B,new AdminShopScopeService.Update("NONE",List.of(),version,reason),"legacy-cas"));
        assertEquals(scenario.equals("stale")?3014:1000,failure.getCode(),scenario);
        assertEquals(before,snapshot());
        assertNotNull(scopes.update(B,new AdminShopScopeService.Update("NONE",List.of(),0L,"legacy-cas-recovery"),"legacy-cas"));
        staffAbsent();
    }

    /** N16 <- internalHelperCannotBypassOriginalMutationPolicy(8 red scenarios). Old faces: the writer's own post-state rules reject bypass attempts (super self-mutation, scope expansion, permission escalation, builtin role delete) inside a test-driven command.
     *  Legacy contract: with writer rules off, the same policy is enforced by the service layer with the same codes (2003 notSuper/grant/escalation, 3000 builtin role); the rejection rolls the legacy command back leaving the tenant unchanged. Green scenarios unlocked-target/unlocked-holders/role-create-builtin remain green in OpeningWriterW1bTest. */
    @ParameterizedTest @ValueSource(strings={"super-disable","super-delete","super-roles","super-scope","scope-expansion","role-perm-escalation","account-role-escalation","role-delete-builtin"})
    void serviceMutationPolicyEnforcedOnLegacyServicePath(String scenario){
        boolean limited=scenario.equals("scope-expansion")||scenario.equals("role-perm-escalation")||scenario.equals("account-role-escalation");long actor=limited?B:A;
        long foreignPerm=jdbc.queryForObject("SELECT COALESCE(MIN(id),0) FROM admin_permission WHERE id NOT IN (SELECT perm_id FROM admin_role_permission WHERE merchant_id=? AND role_id=?)",Long.class,M,R);
        assertTrue(foreignPerm>0,"a grantable permission outside the fixture role must exist");
        if(scenario.equals("role-delete-builtin"))jdbc.update("UPDATE admin_role SET role_code='manager' WHERE id=?",U);
        if(scenario.equals("account-role-escalation"))jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",M+303,M,U,foreignPerm);
        if(scenario.equals("scope-expansion")){jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",B);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+300,M,B,S);}
        FixtureActors.admin(jdbc,M,actor);if(limited){UserContext.get().setSuperAdmin(false);UserContext.get().setPermissions(Set.of("account:manage","overview:view"));}
        var before=snapshot();long target=scenario.startsWith("super")?A:B;
        var rejection=assertThrows(com.dining.saas.common.BizException.class,()->{switch(scenario){
            case "super-disable"->accounts.disable(target,"legacy-policy");
            case "super-delete"->accounts.delete(target);
            case "super-roles"->accounts.assignRoles(target,List.of(),"legacy-policy");
            case "super-scope"->scopes.update(target,new AdminShopScopeService.Update("NONE",List.of(),0L,"legacy-policy"),"legacy-policy");
            case "scope-expansion"->scopes.update(target,new AdminShopScopeService.Update("ALL",List.of(),0L,"legacy-policy"),"legacy-policy");
            case "role-perm-escalation"->roles.bindPermissions(R,List.of(foreignPerm),"legacy-policy");
            case "account-role-escalation"->accounts.assignRoles(target,List.of(U),"legacy-policy");
            default->roles.delete(U,"legacy-policy");
        }});
        assertEquals(scenario.equals("role-delete-builtin")?3000:2003,rejection.getCode(),scenario);
        assertEquals(before,snapshot());
        staffAbsent();
    }

    /** N17 <- staffWriterAndOpeningCheckSerializeInBothDirections(2). Old faces: staff write vs opening check serialized on the merchant row; check 3014 after source change / idempotent receipt.
     *  Cut out (tracked-only): the writer-vs-check serialization and receipt faces; green coverage pointer = OpeningWriterW1bTest#staffWriterAndOpeningCheckSerializeInBothDirections (tracked, green).
     *  Legacy contract: opening check saving stays closed (3013) with no check_run row, and the legacy staff write commits unaffected with source empty. */
    @ParameterizedTest @ValueSource(booleans={true,false})
    void openingCheckSaveClosedAndLegacyStaffWriteUnaffected(boolean writerFirst)throws Exception{
        var held=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        if(writerFirst)OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&gate.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            var sources=json.createArrayNode();
            for(String[] spec:new String[][]{{"SHOP","CALENDAR"},{"SHOP","FULFILLMENT"},{"SHOP","MATERIAL"},{"SHOP","MENU"},{"SHOP","OWNER"},{"SHOP","SHOP"},{"SHOP","TABLE"},{"TENANT","APP"},{"TENANT","PAYMENT"},{"TENANT","SERVICE"},{"TENANT","STAFF"}})
                sources.addObject().put("scopeType",spec[0]).put("scopeId",Long.toString(spec[0].equals("SHOP")?S:M)).put("domain",spec[1]).putNull("revision").put("coverage","COMPLETE");
            var body=json.createObjectNode().put("contractVersion",1).put("requestId","legacy-check-closed").put("reason","legacy check save is closed").put("expectedProfileVersion","0").set("expectedSourceVersions",sources);
            java.util.concurrent.Future<JsonNode> write,checked;
            if(writerFirst){write=pool.submit(()->send("UPDATE",A));assertTrue(held.await(5,java.util.concurrent.TimeUnit.SECONDS));checked=pool.submit(()->call(A,HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body));release.countDown();}
            else{checked=pool.submit(()->call(A,HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body));write=pool.submit(()->send("UPDATE",A));}
            var result=write.get(15,java.util.concurrent.TimeUnit.SECONDS);var check=checked.get(15,java.util.concurrent.TimeUnit.SECONDS);OpeningWriterW1aTest.afterSql=null;
            ok(result);
            assertEquals(3013,check.path("code").asInt(),check.toString());
            assertEquals("检查保存和材料记录暂未开放，请保留原申请",check.path("msg").asText(),check.toString());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=?",Integer.class,M));
            staffAbsent();
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,java.util.concurrent.TimeUnit.SECONDS));}
    }

    /** N18 <- actualSourceLockTimeoutRollsBackBusinessAndFreshAttemptCanSucceed(1). Old faces: an actual source-row FOR UPDATE holder makes the writer time out (bounded 8s), rollback, fresh attempt succeeds.
     *  Cut out (tracked-only): the bounded source-lock timeout face; green coverage pointer = OpeningWriterW1bTest#actualSourceLockTimeoutRollsBackBusinessAndFreshAttemptCanSucceed (tracked, green).
     *  Legacy contract: the legacy write completes while the source row is exclusively locked by another connection; the manual source row stays untouched (revision unchanged, single row). */
    @Test void legacyStaffWriteCompletesWhileSourceRowLockHeld()throws Exception{
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',1,NOW(3))",M,M);var before=snapshot();
        var held=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->new TransactionTemplate(manager).execute(status->{jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? FOR UPDATE",M);held.countDown();try{assertTrue(release.await(20,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,java.util.concurrent.TimeUnit.SECONDS));
            var writing=pool.submit(()->send("UPDATE",A));
            var result=writing.get(15,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(0,result.path("code").asInt(),result.toString());
            release.countDown();lock.get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertNotEquals(before,snapshot());verifyEffect("UPDATE");
            assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='STAFF'",Long.class,M));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
            System.out.println("LEGW21_STAFF_SOURCE_ROW_UNTOUCHED_WHILE_LOCKED code=0 fullTenantCommit=true");
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(20,java.util.concurrent.TimeUnit.SECONDS));}
    }

    // ---- R2 re-homed dual-mode examples (assertion lines preserved verbatim from OpeningTrackedStaffEntryTest). ----

    @ParameterizedTest @ValueSource(strings={"MISSING","VALID"})
    void firstUpdateHttpRequiresDeploymentAndPersistsOnlyWithPermit(String mode){
        if(mode.equals("MISSING")){syntheticLaunch.close();syntheticLaunch=null;}
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=call(A,HttpMethod.PUT,"/admin/account/"+B,Map.of("realName","STAFF entry verified"));OpeningWriterW1aTest.tracing=false;
        if(mode.equals("MISSING"))assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),
                ()->assertEquals(before,snapshot()),()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),"missing deployment must precede DML"));
        else {ok(result);assertEquals("STAFF entry verified",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,B));if(writer.enabled())staffEffect(1);else OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);}
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void fixedEntryRejectsAbsentWrongAndRevokedPermitsThenWritesOnce(String op){
        for(String mode:List.of("MISSING","PROFILE","TABLE","HISTORY_ONLY")){
            closeLaunch();AutoCloseable wrong=null;
            if(mode.equals("PROFILE"))wrong=OpeningProfileSyntheticLaunch.attach(deploymentGate,jdbc);
            if(mode.equals("TABLE"))wrong=OpeningCreationSyntheticLaunch.attachLegacy(deploymentGate,jdbc);
            if(mode.equals("HISTORY_ONLY")){freshLaunch();syntheticLaunch.revokeWrite();}
            var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            var result=send(op,A);OpeningWriterW1aTest.tracing=false;
            try{assertAll(mode+"/"+op,()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()),()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml)));}
            finally{if(wrong!=null)try{wrong.close();}catch(Exception e){throw new AssertionError(e);}}
        }
        freshLaunch();syntheticLaunch.revokeHistory();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send(op,A));OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.stream().anyMatch(OpeningLegacyStaffEntryTest::businessDml));verifyEffect(op);checkSource();
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=?",Integer.class,M));
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void revokedLeaseDoesNotHideCurrentPermissionDenial(String op){
        syntheticLaunch.revokeWrite();jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);var before=snapshot();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;var result=send(op,A);OpeningWriterW1aTest.tracing=false;
        assertEquals(2003,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void actualDmlThenLeaseRevocationRollsBackAndNextOwnerRecovers(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(businessDml(sql)&&hit.compareAndSet(false,true))syntheticLaunch.revokeWrite();};
        assertThrows(RuntimeException.class,()->direct(op));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        freshLaunch();FixtureActors.admin(jdbc,M,A);direct(op);assertNotEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"ROLES","PERMISSIONS","SCOPE"})
    void mutableCollectionsAreCopiedBeforePhysicalTargetSql(String mode){
        FixtureActors.admin(jdbc,M,A);var values=new ArrayList<Long>();values.add(mode.equals("ROLES")?U:mode.equals("SCOPE")?S:1L);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))values.clear();};
        switch(mode){case "ROLES"->accounts.assignRoles(B,values,"copy");case "PERMISSIONS"->roles.bindPermissions(R,values,"copy");default->scopes.update(B,new AdminShopScopeService.Update("SET",values,0L,"copy"),"copy");}
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertTrue(values.isEmpty());
        switch(mode){case "ROLES"->assertEquals(List.of(U),jdbc.queryForList("SELECT role_id FROM admin_user_role WHERE user_id=?",Long.class,B));case "PERMISSIONS"->assertEquals(List.of(1L),jdbc.queryForList("SELECT perm_id FROM admin_role_permission WHERE role_id=?",Long.class,R));default->assertEquals(List.of(S),jdbc.queryForList("SELECT shop_id FROM admin_user_shop WHERE user_id=?",Long.class,B));}
    }

    @ParameterizedTest @ValueSource(strings={"tenant","identity","token","skip","permissions","scope"})
    void firstSqlIdentityMutationCannotBeRecapturedAsAuthorization(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))switch(mode){
            case "tenant"->TenantContext.setTenantId(M+900);case "identity"->UserContext.clear();case "token"->UserContext.get().setTokenVersion(1);case "skip"->TenantContext.setSkip(true);case "permissions"->UserContext.get().setPermissions(Set.of("forged"));default->UserContext.get().setShopScope(new ShopScope(ShopScope.Mode.NONE,Set.of(),0));
        }};
        assertThrows(RuntimeException.class,()->direct("UPDATE"));OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"cross-command","scope-link","initialize","participant","suspended","missing-state","nested","untyped"})
    void swallowedHelperMisuseAfterRealDmlPoisonsRetainedOwner(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(businessDml(sql)&&hit.compareAndSet(false,true)){
            Runnable misuse=()->{try{switch(mode){case "cross-command"->writer.accountDisable(B);case "scope-link"->scopes.insert(B,S);case "initialize"->scopes.initialize(new AdminUser(),S);case "participant"->writer.requireParticipant();case "nested"->accounts.update(B,"nested",null,"test");case "untyped"->writer.write(()->null);default->writer.authorize();}}catch(RuntimeException expected){caught.set(true);}};
            if(mode.equals("suspended")){var tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.executeWithoutResult(t->misuse.run());}
            else if(mode.equals("missing-state")){Object key=org.springframework.test.util.ReflectionTestUtils.getField(writer,"key");Object state=TransactionSynchronizationManager.unbindResource(key);try{misuse.run();}finally{TransactionSynchronizationManager.bindResource(key,state);}}
            else misuse.run();
        }};
        assertThrows(RuntimeException.class,()->direct("UPDATE"));OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertTrue(caught.get());assertEquals(before,snapshot());FixtureActors.admin(jdbc,M,A);direct("UPDATE");
    }

    @ParameterizedTest @ValueSource(strings={"insert","initialize","account-helper","role-helper","untyped"})
    void independentOrdinaryHelpersNeverWrite(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        assertThrows(IllegalStateException.class,()->{switch(mode){case "insert"->scopes.insert(B,S);case "initialize"->scopes.initialize(new AdminUser(),S);case "account-helper"->writer.accountUpdate(B,"forged");case "role-helper"->writer.roleUpdate(R,"forged",null);default->writer.write(()->jdbc.update("UPDATE admin_user SET real_name='forged' WHERE id=?",B));}});assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"token","disabled","merchant"})
    void currentAuthenticationRejectionPrecedesRevokedWrite(String mode){
        FixtureActors.admin(jdbc,M,A);syntheticLaunch.revokeWrite();
        if(mode.equals("token"))jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);
        else if(mode.equals("disabled"))jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);
        else jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(com.dining.saas.common.BizException.class,()->direct("UPDATE"));OpeningWriterW1aTest.tracing=false;
        assertEquals(2001,failure.getCode());assertEquals(before,snapshot());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void qaHttpCurrentAuthenticationPrecedesRevokedWriteForEveryCommand(String op){
        syntheticLaunch.revokeWrite();
        for(String mode:List.of("token","disabled","merchant")){
            if(mode.equals("token"))jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);
            else if(mode.equals("disabled"))jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);
            else jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
            try{
                var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
                var result=send(op,A);OpeningWriterW1aTest.tracing=false;
                assertEquals(2001,result.path("code").asInt(),op+"/"+mode+"/"+result);
                assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));assertEquals(before,snapshot());
                System.out.println("QA_STAFF_HTTP_AUTH "+writer.enabled()+" "+op+" "+mode+" code=2001 noDml=true snapshotUnchanged=true");
            }finally{
                OpeningWriterW1aTest.tracing=false;
                jdbc.update("UPDATE admin_user SET token_version=0,status=1 WHERE id=?",A);jdbc.update("UPDATE merchant SET status=1 WHERE id=?",M);
            }
        }
    }
    @ParameterizedTest @ValueSource(strings={"HEADQUARTERS","LIMITED","FOREIGN"})
    void currentSubjectsHaveOwnPositiveControlAndCannotCrossTenant(String mode){
        long other=M+900,foreignActor=other+2;
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,other));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'W1B_ENTRY_OTHER','Other subject',1)",other);
        try{
            FixtureActors.admin(jdbc,other,foreignActor);
            long tenant=mode.equals("FOREIGN")?other:M,actor=mode.equals("FOREIGN")?foreignActor:mode.equals("LIMITED")?B:A;
            if(mode.equals("LIMITED")){jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",B);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+401,M,B,S);}
            FixtureActors.admin(jdbc,tenant,actor);if(mode.equals("LIMITED")){UserContext.get().setSuperAdmin(false);UserContext.get().setPermissions(Set.of("account:manage","overview:view"));}accounts.update(actor,"own subject update",null,"test");
            assertEquals("own subject update",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,actor));
            if(writer.enabled())assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='STAFF'",Long.class,tenant));
            var before=snapshot();var foreignBefore=jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",other);
            long deniedTarget=tenant==M?foreignActor:B;
            assertEquals(2003,assertThrows(com.dining.saas.common.BizException.class,()->accounts.update(deniedTarget,"cross denied",null,"test")).getCode());
            assertEquals(before,snapshot());assertEquals(foreignBefore,jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",other));
        }finally{
            UserContext.clear();TenantContext.clear();
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",other);
            jdbc.update("DELETE FROM merchant WHERE id=?",other);
        }
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","ROLE_PERMISSIONS"})
    void matchingHelperStillRequiresTheOriginalCompleteTargetLocks(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var helper=new AtomicBoolean();
        assertThrows(RuntimeException.class,()->fixed(op,op.equals("UPDATE")?B:R,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of()));writer.authorize();helper.set(true);
            if(op.equals("UPDATE")){writer.accountUpdate(B,"unlocked target");jdbc.update("UPDATE admin_user SET real_name='unlocked target' WHERE id=?",B);}
            else {writer.rolePermissions(R,Set.of(1L));jdbc.update("DELETE FROM admin_role_permission WHERE role_id=?",R);jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,1)",M+402,M,R);}
            return null;
        }));assertTrue(helper.get());assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"DISABLE","DELETE","ROLES","SCOPE","ROLE_PERMISSIONS","SET"})
    void intentionalSelfRevocationCommitsThenOldTokenFails(String op){
        if(op.equals("SET"))ok(call(B,HttpMethod.PUT,"/admin/account/"+B+"/shop-scope",Map.of("mode","SET","shopIds",List.of(S),"expectedVersion",0,"reason","self narrow")));else ok(send(op,B));
        if(writer.enabled())staffEffect(1);else assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
        var before=snapshot();assertEquals(2001,call(B,HttpMethod.GET,"/admin/account/list",null).path("code").asInt());assertEquals(before,snapshot());
    }

    // STAFF-AD001/002 targeted review supplement: production and existing methods stay unchanged.
    Map<String,Object> qaReviewScopeState(){
        var state=new LinkedHashMap<String,Object>();
        state.put("accounts",jdbc.queryForList("SELECT id,merchant_id,is_super,status,scope_mode,authorization_version,token_version FROM admin_user WHERE merchant_id=? AND id IN (?,?) ORDER BY id",M,A,B));
        state.put("links",jdbc.queryForList("SELECT id,merchant_id,user_id,shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id IN (?,?) ORDER BY user_id,shop_id,id",M,A,B));
        state.put("audit",jdbc.queryForList("SELECT id,user_id,module,action,target_type,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND module='account' AND action='shop_scope_update' ORDER BY id",M));
        state.put("sources",jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",M));
        return state;
    }
    Map<String,String> qaReviewSnapshotHashes(Map<String,String> values){
        var hashes=new TreeMap<String,String>();
        try{for(var entry:values.entrySet())hashes.put(entry.getKey(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8))));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        return hashes;
    }
    CurrentUser qaReviewLimitedActor(){
        FixtureActors.admin(jdbc,M,A);var actor=UserContext.get();actor.setSuperAdmin(false);actor.setPermissions(Set.of("account:manage","overview:view"));
        var resolver=(ShopScopeResolver)org.springframework.test.util.ReflectionTestUtils.getField(guard,"scopes");
        assertNotNull(resolver);assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S),0),resolver.resolve(actor));
        assertFalse(actor.isSuperAdmin());assertTrue(actor.hasPermission("account:manage"));return actor;
    }
    @Test void qaScopeRefreshRejectsExpansionDuringTargetLinkQuery() throws Exception {
        jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='SET' WHERE id IN (?,?)",A,B);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+601,M,A,R);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?),(?,?,?,?)",M+602,M,A,S,M+603,M,B,S);
        qaReviewLimitedActor();var before=snapshot();var beforeState=qaReviewScopeState();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var control=assertThrows(com.dining.saas.common.BizException.class,()->scopes.update(B,new AdminShopScopeService.Update("ALL",List.of(),0L,"QA no injection"),"qa-staff-ad001-control"));
        OpeningWriterW1aTest.tracing=false;
        assertEquals(2003,control.getCode());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));assertTrue(before.equals(snapshot()),"no-injection denial must leave the full tenant unchanged");
        var controlSql=List.copyOf(OpeningWriterW1aTest.SQL);
        var actor=qaReviewLimitedActor();var entryScope=actor.getShopScope();var linkQueries=new AtomicInteger();var injections=new AtomicInteger();
        var queryEvents=new ArrayList<Map<String,Object>>();Object proofKey=org.springframework.test.util.ReflectionTestUtils.getField(guard,"proofKey");assertNotNull(proofKey);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{
            String normalized=sql.toUpperCase(Locale.ROOT).replaceAll("\\s+"," ");
            if(!normalized.startsWith("SELECT ")||!normalized.contains("FROM ADMIN_USER_SHOP")||!normalized.contains("FOR SHARE"))return;
            int ordinal=linkQueries.incrementAndGet();var stack=Arrays.stream(Thread.currentThread().getStackTrace()).filter(s->s.getClassName().startsWith("com.dining.saas.")).map(StackTraceElement::toString).toList();
            boolean manage=stack.stream().anyMatch(s->s.contains("AuthorizationMutationGuard.requireManage("));
            var event=new LinkedHashMap<String,Object>();event.put("ordinal",ordinal);event.put("sqlIndex",OpeningWriterW1aTest.SQL.size()-1);event.put("sql",sql);event.put("stack",stack);event.put("requireManage",manage);event.put("authorityPublished",TransactionSynchronizationManager.hasResource(proofKey));event.put("scopeBefore",actor.getShopScope());event.put("samePrincipal",UserContext.get()==actor);event.put("normalAttachReplacedEntryScope",actor.getShopScope()!=entryScope);
            if(manage){
                assertEquals(2,ordinal,"target scope-link must follow actor attach scope-link");assertSame(actor,UserContext.get());
                assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S),0),actor.getShopScope());assertNotSame(entryScope,actor.getShopScope(),"normal Guard attach must have completed");
                assertFalse(TransactionSynchronizationManager.hasResource(proofKey),"injection must precede Authority publication");
                assertTrue(stack.stream().anyMatch(s->s.contains("AuthorizationMutationGuard.lockAccounts(")));
                assertTrue(stack.stream().anyMatch(s->s.contains("ShopScopeResolver.ofLocked(")));
                assertTrue(TransactionSynchronizationManager.isActualTransactionActive());assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
                assertEquals(1,injections.incrementAndGet());actor.setShopScope(new ShopScope(ShopScope.Mode.ALL,Set.of(),0));event.put("injectedScope",actor.getShopScope());
            }
            queryEvents.add(event);
        };
        ShopScope response=null;RuntimeException failure=null;
        try{response=scopes.update(B,new AdminShopScopeService.Update("ALL",List.of(),0L,"QA target query injection"),"qa-staff-ad001-injected");}
        catch(RuntimeException problem){failure=problem;}
        finally{OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;}
        var attackSql=List.copyOf(OpeningWriterW1aTest.SQL);var after=snapshot();var afterState=qaReviewScopeState();
        String targetModeAfter=jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,B);
        var changed=before.keySet().stream().filter(k->!Objects.equals(before.get(k),after.get(k))).toList();
        assertEquals(1,injections.get(),"exact target query hook must be reached once");
        // Recover with the same limited actor's own unchanged original SET(S) object. If the
        // attacked target actually became ALL, do not reset it or hide that committed side effect.
        qaReviewLimitedActor();ShopScope recovered=scopes.update(A,new AdminShopScopeService.Update("SET",List.of(S),0L,"QA original range recovery"),"qa-staff-ad001-recovery");
        var recoveryState=qaReviewScopeState();
        var proof=new LinkedHashMap<String,Object>();proof.put("mode",writer.enabled()?"true":"false");proof.put("tenant",M);proof.put("actor",A);proof.put("target",B);proof.put("noInjectionCode",control.getCode());proof.put("noInjectionSql",controlSql);proof.put("injections",injections.get());proof.put("linkQueryEvents",queryEvents);proof.put("response",response);proof.put("exception",failure==null?null:failure.getClass().getName());proof.put("exceptionMessage",failure==null?null:failure.getMessage());proof.put("before",beforeState);proof.put("after",afterState);proof.put("beforeHashes",qaReviewSnapshotHashes(before));proof.put("afterHashes",qaReviewSnapshotHashes(after));proof.put("changedTables",changed);proof.put("businessDmlCount",attackSql.stream().filter(OpeningLegacyStaffEntryTest::businessDml).count());proof.put("sql",attackSql);proof.put("recoveryTarget",A);proof.put("recovery",recovered);proof.put("recoveryState",recoveryState);
        System.out.println("QA_STAFF_REVIEW_SCOPE_REFRESH "+json.writeValueAsString(proof));
        RuntimeException observed=failure;
        assertAll("STAFF-AD001 target-query scope drift must reject without commit",
                ()->assertNotNull(observed,"injected scope expansion must be rejected"),
                ()->assertTrue(before.equals(after),"full tenant changed tables="+changed),
                ()->assertEquals("SET",targetModeAfter,"target must retain its original restricted scope"),
                ()->assertTrue(attackSql.stream().noneMatch(OpeningLegacyStaffEntryTest::businessDml),"scope injection must not reach business DML"),
                ()->assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S),1),recovered),
                ()->assertEquals(List.of(S),jdbc.queryForList("SELECT shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=? ORDER BY shop_id",Long.class,M,A)),
                ()->assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,A)));
    }
    @Test void qaOneScopeUpdateCreatesTwoLinksAndOneStaffRevision() throws Exception {
        FixtureActors.admin(jdbc,M,A);var beforeState=qaReviewScopeState();
        long sourceBefore=jdbc.queryForObject("SELECT COALESCE(MAX(revision),0) FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND scope_id=? AND domain='STAFF'",Long.class,M,M);
        long versionBefore=jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Long.class,B);
        int tokenBefore=jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B);
        long auditBefore=jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='shop_scope_update'",Long.class,M);
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=? AND id IN (?,?) AND status=1",Integer.class,M,S,T));
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ShopScope result;
        try{result=scopes.update(B,new AdminShopScopeService.Update("SET",List.of(S,T),versionBefore,"QA two links"),"qa-staff-ad002");}
        finally{OpeningWriterW1aTest.tracing=false;}
        var sql=List.copyOf(OpeningWriterW1aTest.SQL);var afterState=qaReviewScopeState();
        var links=jdbc.queryForList("SELECT shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=? ORDER BY shop_id",Long.class,M,B);
        var target=jdbc.queryForMap("SELECT scope_mode,authorization_version,token_version FROM admin_user WHERE id=?",B);
        var audits=jdbc.queryForList("SELECT user_id,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND action='shop_scope_update' ORDER BY id",M);
        long sourceAfter=jdbc.queryForObject("SELECT COALESCE(MAX(revision),0) FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND scope_id=? AND domain='STAFF'",Long.class,M,M);
        int sourceStart=-1;for(int i=0;i<sql.size();i++)if(sql.get(i).contains("opening_source_revision")&&(sql.get(i).contains(" FOR ")||dml(sql.get(i)))){sourceStart=i;break;}
        var proof=new LinkedHashMap<String,Object>();proof.put("mode",writer.enabled()?"true":"false");proof.put("tenant",M);proof.put("actor",A);proof.put("target",B);proof.put("requestedShops",List.of(S,T));proof.put("result",result);proof.put("before",beforeState);proof.put("after",afterState);proof.put("sourceBefore",sourceBefore);proof.put("sourceAfter",sourceAfter);proof.put("sourceStart",sourceStart);proof.put("sql",sql);
        System.out.println("QA_STAFF_REVIEW_MULTI_SCOPE "+json.writeValueAsString(proof));
        assertEquals(new ShopScope(ShopScope.Mode.SET,Set.of(S,T),versionBefore+1),result);assertEquals(List.of(S,T),links);
        assertEquals("SET",target.get("scope_mode"));assertEquals(versionBefore+1,((Number)target.get("authorization_version")).longValue());assertEquals(tokenBefore+1,((Number)target.get("token_version")).intValue());
        assertEquals(auditBefore+1,audits.size());var audit=audits.get(audits.size()-1);assertEquals(A,((Number)audit.get("user_id")).longValue());assertEquals(B,((Number)audit.get("target_id")).longValue());
        var afterJson=json.readTree((String)audit.get("after_json"));assertEquals("SET",afterJson.path("scope").path("mode").asText());assertEquals(versionBefore+1,afterJson.path("scope").path("authorizationVersion").asLong());assertEquals(Set.of(S,T),json.convertValue(afterJson.path("scope").path("shopIds"),new com.fasterxml.jackson.core.type.TypeReference<Set<Long>>(){}));assertEquals("QA two links",afterJson.path("reason").asText());
        assertEquals(2,sql.stream().filter(q->q.startsWith("INSERT INTO admin_user_shop")).count());
        if(writer.enabled()){
            assertEquals(sourceBefore+1,sourceAfter);staffEffect(sourceBefore+1);assertTrue(sourceStart>=0);
            for(String q:sql.subList(sourceStart,sql.size()))assertTrue(q.contains("opening_source_revision"),"non-source SQL after source tail: "+q);
        }else{assertEquals(sourceBefore,sourceAfter);assertEquals(beforeState.get("sources"),afterState.get("sources"));OpeningTableSqlAssertions.assertNoControlSql(sql);}
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND domain='OWNER'",Integer.class,M));
    }

    // ---- Legacy-own examples migrated verbatim from the former legacy declaration (assertions unchanged). ----

    @ParameterizedTest @ValueSource(strings={"UPDATE","ROLE_PERMISSIONS"})
    void swallowedMissingOriginalTargetProofStillRollsBackAndSameThreadRecovers(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var caught=new AtomicBoolean();var wrote=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertThrows(RuntimeException.class,()->fixed(op,op.equals("UPDATE")?B:R,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of()));writer.authorize();
            try{if(op.equals("UPDATE"))writer.accountUpdate(B,"unlocked target");else writer.rolePermissions(R,Set.of(1L));}
            catch(IllegalStateException failure){assertEquals("Staff target was not in the authorized lock set",failure.getMessage());caught.set(true);}
            assertTrue(caught.get(),"matching helper must reject the missing original target");
            assertEquals(1,jdbc.update("UPDATE admin_user SET real_name='must rollback missing lock' WHERE id=?",B));wrote.set(true);return null;
        }));
        OpeningWriterW1aTest.tracing=false;assertTrue(caught.get());assertTrue(wrote.get());assertTrue(OpeningWriterW1aTest.SQL.stream().anyMatch(OpeningLegacyStaffEntryTest::businessDml));
        OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);direct(op);assertNotEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void zeroOneAndMultipleRoleHoldersHaveCompletePositiveControls(int count){
        if(count==0)jdbc.update("DELETE FROM admin_user_role WHERE merchant_id=? AND role_id=?",M,R);
        if(count==2){long other=M+11;FixtureActors.admin(jdbc,M,other);jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",other);jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+403,M,other,R);}
        FixtureActors.admin(jdbc,M,A);
        String capture="SELECT user_id FROM admin_user_role WHERE merchant_id=? AND role_id=? ORDER BY user_id";
        for(String op:List.of("ROLE_UPDATE","ROLE_PERMISSIONS")){
            OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;direct(op);OpeningWriterW1aTest.tracing=false;
            assertEquals(1,OpeningWriterW1aTest.SQL.stream().filter(capture::equals).count());
            int firstDml=-1;for(int i=0;i<OpeningWriterW1aTest.SQL.size();i++)if(businessDml(OpeningWriterW1aTest.SQL.get(i))){firstDml=i;break;}
            assertTrue(firstDml>OpeningWriterW1aTest.SQL.indexOf(capture));OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
        }
        assertEquals("角色",jdbc.queryForObject("SELECT name FROM admin_role WHERE id=?",String.class,R));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role_permission WHERE role_id=?",Integer.class,R));
        assertEquals(count,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND token_version=1 AND authorization_version=1",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"RR","RR_SWALLOWED","READ_ONLY","READ_ONLY_SWALLOWED"})
    void unsupportedOuterTransactionCannotCommitEvenIfFailureIsSwallowed(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var tx=outer();var caught=new AtomicBoolean();
        if(mode.startsWith("RR"))tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);else tx.setReadOnly(true);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        Class<? extends RuntimeException> expected=mode.endsWith("SWALLOWED")?UnexpectedRollbackException.class:IllegalStateException.class;
        assertThrows(expected,()->tx.executeWithoutResult(status->{if(mode.endsWith("SWALLOWED")){try{direct("UPDATE");}catch(IllegalStateException failure){caught.set(true);}}else direct("UPDATE");}));
        assertEquals(mode.endsWith("SWALLOWED"),caught.get(),"the swallowed branch must catch the original internal failure");
        OpeningWriterW1aTest.tracing=false;assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);direct("UPDATE");assertNotEquals(before,snapshot());
    }

    // QA A-LOCK: use the exact fixed command, including ROLE_UPDATE absent from the older test bridge.
    void qaFixed(String op,long target,Runnable action){
        if(op.equals("ROLE_UPDATE"))writer.updateRole(target,action);
        else fixed(op,target,()->{action.run();return null;});
    }
    void qaMatchingHelper(String op,long target){switch(op){
        case "UPDATE"->writer.accountUpdate(target,"QA locked target");case "DISABLE"->writer.accountDisable(target);
        case "DELETE"->writer.accountDelete(target);case "ROLES"->writer.accountRoles(target,List.of());
        case "SCOPE"->writer.accountScope(target,new ShopScope(ShopScope.Mode.NONE,Set.of(),0),0L,"QA original locks");
        case "ROLE_UPDATE"->writer.roleUpdate(target,"QA role",null);case "ROLE_DELETE"->writer.roleDelete(target);
        default->writer.rolePermissions(target,Set.of(1L));
    }}
    void qaRejectMissingProof(String op,List<Long> locked,String scenario){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var reached=new AtomicBoolean();long target=op.startsWith("ROLE_")?R:B;
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(IllegalStateException.class,()->qaFixed(op,target,()->{
            writer.withAccountLocks(()->guard.lockAccounts(locked));guard.authority().requireAccounts(locked);writer.authorize();reached.set(true);
            qaMatchingHelper(op,target);
            fail("matching helper accepted missing original target proof");
        }));
        OpeningWriterW1aTest.tracing=false;
        assertEquals("Staff target was not in the authorized lock set",failure.getMessage(),scenario);
        assertTrue(reached.get(),scenario);assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));
        OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);assertEquals(before,snapshot(),scenario);
        System.out.println("QA_STAFF_LOCK "+op+" "+scenario+" helperReached=true noDml=true snapshotUnchanged=true");
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE"})
    void qaEveryAccountCommandRejectsActorOnlyProof(String op){
        assertFalse(writer.enabled());qaRejectMissingProof(op,List.of(),"actor-only");
        FixtureActors.admin(jdbc,M,A);var before=snapshot();direct(op);assertNotEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void qaEveryOriginalRoleHolderMustBeLocked(String op){
        assertFalse(writer.enabled());qaRejectMissingProof(op,List.of(),"one-holder-missing-B");
        long other=M+11;FixtureActors.admin(jdbc,M,other);jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",other);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+403,M,other,R);
        qaRejectMissingProof(op,List.of(other),"two-holders-missing-B");qaRejectMissingProof(op,List.of(B),"two-holders-missing-C");
        // A full proof must reach and accept the helper. Roll back this low-level positive control;
        // bound-role deletion remains disallowed by the real service and is not claimed successful.
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var accepted=new AtomicBoolean();
        outer().executeWithoutResult(tx->{qaFixed(op,R,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of(B,other)));writer.authorize();qaMatchingHelper(op,R);accepted.set(true);
        });tx.setRollbackOnly();});
        assertTrue(accepted.get());assertEquals(before,snapshot());
        if(op.equals("ROLE_DELETE")){
            assertThrows(com.dining.saas.common.BizException.class,()->roles.delete(R,"bound role stays protected"));assertEquals(before,snapshot());
            jdbc.update("DELETE FROM admin_user_role WHERE merchant_id=? AND role_id=?",M,R);
            FixtureActors.admin(jdbc,M,A);roles.delete(R,"zero-holder positive");assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE id=?",Integer.class,R));
        }else{FixtureActors.admin(jdbc,M,A);direct(op);assertNotEquals(before,snapshot());}
    }
    @ParameterizedTest @ValueSource(strings={"foreign-local","missing-local","foreign-owned"})
    void qaRoleHolderQueryPreservesTenantAndMalformedRelations(String mode){
        long foreign=M+900,foreignActor=foreign+1;assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,foreign));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'QA_STAFF_FOREIGN','QA foreign',1)",foreign);
        try{
            FixtureActors.admin(jdbc,foreign,foreignActor);
            long user=mode.equals("missing-local")?foreign+55:foreignActor;
            assertEquals(mode.equals("missing-local")?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE id=?",Integer.class,user));
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+404,mode.equals("foreign-owned")?foreign:M,user,R);
            var foreignBefore=jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",foreign);
            if(!mode.equals("foreign-owned"))for(String op:List.of("ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"))qaRejectMissingProof(op,List.of(B),mode);
            else{
                FixtureActors.admin(jdbc,M,A);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;direct("ROLE_PERMISSIONS");OpeningWriterW1aTest.tracing=false;
                assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));
                assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role_permission WHERE role_id=?",Integer.class,R));
                OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
            }
            assertEquals(foreignBefore,jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",foreign));
        }finally{
            OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",foreign);
            jdbc.update("DELETE FROM merchant WHERE id=?",foreign);
        }
    }
    @ParameterizedTest @ValueSource(strings={"query-failure","identity","tenant"})
    void qaHolderCaptureFailureCannotBecomeAnEmptyProof(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();var reached=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.equals("SELECT user_id FROM admin_user_role WHERE merchant_id=? AND role_id=? ORDER BY user_id")&&hit.compareAndSet(false,true)){
            if(mode.equals("query-failure"))throw new IllegalStateException("QA_AFTER_ACTUAL_HOLDER_QUERY");
            if(mode.equals("identity"))UserContext.clear();else TenantContext.setTenantId(M+900);
        }};
        assertThrows(RuntimeException.class,()->qaFixed("ROLE_PERMISSIONS",R,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of(B)));writer.authorize();reached.set(true);writer.rolePermissions(R,Set.of(1L));
        }));
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());assertFalse(reached.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningLegacyStaffEntryTest::dml));
        OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);direct("ROLE_PERMISSIONS");assertNotEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void requiredOuterSharesPhysicalConnectionAndCallerCanRollback(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var connection=new AtomicLong();var hits=new AtomicInteger();
        OpeningWriterW1aTest.afterSql=sql->{if(businessDml(sql)){assertEquals(connection.get(),jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());hits.incrementAndGet();}};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        outer().executeWithoutResult(tx->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));direct(op);tx.setRollbackOnly();});
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hits.get()>0);OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);outer().executeWithoutResult(tx->direct(op));assertNotEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"revoke","preexisting-callback","later-callback","nested","late-helper"})
    void outerLifecycleKeepsLeaseAndStickyUntilActualCompletion(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var called=new AtomicBoolean();
        if(mode.endsWith("callback")){
            outer().executeWithoutResult(tx->{if(mode.equals("preexisting-callback"))TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){public void beforeCommit(boolean readOnly){called.set(true);}});direct("UPDATE");if(mode.equals("later-callback"))TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){public void beforeCommit(boolean readOnly){called.set(true);}});});
            assertTrue(called.get());return;
        }
        assertThrows(RuntimeException.class,()->outer().executeWithoutResult(tx->{direct("UPDATE");if(mode.equals("revoke"))syntheticLaunch.revokeWrite();else try{if(mode.equals("nested"))direct("ROLE_UPDATE");else writer.authorize();}catch(RuntimeException expected){called.set(true);}}));
        if(!mode.equals("revoke"))assertTrue(called.get());assertEquals(before,snapshot());if(mode.equals("revoke"))freshLaunch();FixtureActors.admin(jdbc,M,A);direct("UPDATE");
    }
}
