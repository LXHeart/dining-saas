package com.dining.saas;

import com.dining.saas.module.account.service.AdminAccountService;
import com.dining.saas.module.account.service.AdminRoleService;
import com.dining.saas.module.account.service.AdminShopScopeService;
import com.dining.saas.module.merchant.service.OpeningStaffWriterTx;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** Actual HTTP and JDBC; actor/target fixtures belong exclusively to this synthetic tenant. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1b-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
abstract class OpeningWriterW1bFixture {
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch syntheticLaunch;
    @org.junit.jupiter.api.BeforeEach void attachSyntheticDeployment(){syntheticLaunch=com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch.attach(deploymentGate,jdbc);}
    @org.junit.jupiter.api.AfterEach void detachSyntheticDeployment(){if(syntheticLaunch!=null)syntheticLaunch.close();}

    static final long M=998484100,A=M+1,S=M+2,T=M+3,B=M+10,R=M+20,U=M+21;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired AdminAccountService accounts;
    @Autowired AdminRoleService roles;@Autowired AdminShopScopeService scopes;
    @Autowired OpeningStaffWriterTx writer;@Autowired AuthorizationMutationGuard guard;
    boolean owned;
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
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
    void staff(long expected){assertEquals(List.of(Map.of("scope_type","TENANT","scope_id",M,"domain","STAFF","revision",expected)),jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=?",M));}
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
    com.fasterxml.jackson.databind.node.ObjectNode checkBody(long shop,String key){
        var view=ok(call(A,HttpMethod.GET,"/admin/shop/"+shop+"/opening",null));
        return json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","员工来源检查")
                .put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());
    }
    JsonNode tenantCall(long tenant,long shop,HttpMethod method,String suffix,Object body){
        var headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);headers.setBearerAuth(jwt.generate(tenant==M?A:tenant+1,TokenType.ADMIN,tenant,true,Set.of(),false,0,0));
        return http.exchange("/admin/shop/"+shop+"/opening"+suffix,method,new HttpEntity<>(body,headers),JsonNode.class).getBody();
    }
    JsonNode item(JsonNode view,String code){for(var entry:view.path("items"))if(code.equals(entry.path("code").asText()))return entry;throw new AssertionError(code);}
}

/** Shared tracked contract; concrete suites opt into these cases explicitly. */
abstract class OpeningWriterW1bCases extends OpeningWriterW1bFixture {
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void authorizedWritesAdvanceOnlyTenantStaffAndSourceIsSqlTail(String op){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send(op,A));OpeningWriterW1aTest.tracing=false;staff(1);
        var sql=OpeningWriterW1aTest.SQL;int first=-1;for(int i=0;i<sql.size();i++)if(sql.get(i).contains("opening_source_revision")&&sql.get(i).contains(" FOR ")){first=i;break;}assertTrue(first>=0);
        for(String query:sql.subList(first,sql.size()))assertTrue(query.contains("opening_source_revision"),"Business SQL after source: "+query);
    }
    @Test void unconfiguredStaffQuotaStillRejectsCreationWithoutAnySourceOrAccount(){
        var before=snapshot();var r=call(A,HttpMethod.POST,"/admin/account",Map.of("username","newstaff","password","Local-w1b-password","realName","不应创建"));assertEquals(3013,r.path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void passwordResetChangesCredentialsWithoutStaffSource(){
        ok(send("PASSWORD",A));assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"DISABLE","DELETE","ROLES","SCOPE","ROLE_PERMISSIONS"})
    void legitimateSelfRevocationCommitsAndOnlyNextRequestRejectsOldToken(String op){
        ok(send(op,B));staff(1);var before=snapshot();
        assertEquals(2001,call(B,HttpMethod.GET,"/admin/account/list",null).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void actualSourceInsertFailureRollsBackAllTenantDataAndAllowsFreshRetry(String op){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("W1B_AFTER_ACTUAL_SOURCE_INSERT");};
        assertNotEquals(0,send(op,A).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(send(op,A));staff(1);
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","ROLES","ROLE_UPDATE","ROLE_PERMISSIONS"})
    void successfulSameValueOperationAdvancesOnceMore(String op){ok(send(op,A));staff(1);ok(send(op,A));staff(2);}
    @ParameterizedTest @ValueSource(longs={0,-1,Long.MAX_VALUE,Long.MAX_VALUE-1})
    void corruptAndExhaustedSourcesRollbackTheActualBusinessWrite(long value){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',?,NOW(3))",M,M,value);var before=snapshot();
        assertEquals(value==Long.MAX_VALUE-1?3014:3013,send("UPDATE",A).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"tenant","identity"})
    void contextRemovedAfterSourceInsertRollsBackWithAuthenticationError(String field){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){if(field.equals("tenant"))TenantContext.clear();else UserContext.clear();}};
        assertEquals(2001,send("UPDATE",A).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(send("UPDATE",A));staff(1);
    }
    @ParameterizedTest @ValueSource(strings={"status","token","scope","role","grant","merchant"})
    void unplannedAuthorizationDriftAfterActualAuditIsRejectedBeforeAnySource(String field){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))switch(field){
            case "status"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",B);
            case "token"->jdbc.update("UPDATE admin_user SET token_version=token_version+1 WHERE id=?",B);
            case "scope"->jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",B);
            case "role"->jdbc.update("DELETE FROM admin_user_role WHERE merchant_id=? AND user_id=?",M,B);
            case "grant"->jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND role_id=?",M,R);
            default->jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
        }};
        assertEquals(3013,send("UPDATE",A).path("code").asInt());OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")&&(q.contains(" FOR ")||!q.startsWith("SELECT "))));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DISABLE","DELETE","ROLES","SCOPE","ROLE_CREATE","ROLE_UPDATE","ROLE_DELETE","ROLE_PERMISSIONS"})
    void actualCallerTransactionIsRejectedBeforeBusinessSql(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertThrows(IllegalStateException.class,()->new TransactionTemplate(manager).execute(status->{direct(op);return null;}));
        OpeningWriterW1aTest.tracing=false;assertTrue(OpeningWriterW1aTest.SQL.isEmpty());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"mark","authorize","participant","scope","nested-write"})
    void swallowedCallsAfterActualSourceWriteAreSticky(String action){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            try{switch(action){case "mark"->writer.accountUpdate(B,"原姓名");case "authorize"->writer.authorize();case "participant"->writer.requireParticipant();case "scope"->scopes.insert(B,S);default->writer.write(()->null);}}catch(RuntimeException expected){}
        }};
        assertNotEquals(0,send("UPDATE",A).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"tenant-mark","tenant-helper","tenant-authorize","identity-mark","identity-helper","identity-authorize"})
    void temporaryParticipantContextMisuseCannotBeSwallowedAndRestored(String action){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var original=UserContext.get();
        assertThrows(RuntimeException.class,()->fixed("UPDATE",B,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of(B)));writer.authorize();writer.accountUpdate(B,"原姓名");
            if(action.startsWith("tenant"))TenantContext.setTenantId(M+900);else UserContext.clear();
            try{if(action.endsWith("mark"))writer.accountUpdate(B,"原姓名");else if(action.endsWith("helper"))writer.requireParticipant();else writer.authorize();}catch(RuntimeException expected){}
            finally{TenantContext.setTenantId(M);UserContext.set(original);}
            jdbc.update("UPDATE admin_user SET real_name='原姓名' WHERE id=?",B);return null;
        }));assertEquals(before,snapshot());
    }
    @Test void missingOriginalGuardCannotCreateAnAuthorizedParticipant(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        assertThrows(RuntimeException.class,()->fixed("UPDATE",B,()->{writer.authorize();writer.accountUpdate(B,"原姓名");jdbc.update("UPDATE admin_user SET real_name='原姓名' WHERE id=?",B);return null;}));assertEquals(before,snapshot());
    }
    @Test void failedFirstAuthorizationCannotBeSwallowedAndReissued(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var original=UserContext.get();
        assertThrows(RuntimeException.class,()->fixed("UPDATE",B,()->{
            UserContext.clear();try{writer.authorize();}catch(RuntimeException expected){}finally{UserContext.set(original);}
            writer.withAccountLocks(()->guard.lockAccounts(List.of(B)));writer.authorize();writer.accountUpdate(B,"原姓名");jdbc.update("UPDATE admin_user SET real_name='原姓名' WHERE id=?",B);return null;
        }));assertEquals(before,snapshot());
    }
    @Test void rolePermissionsRevokesAllHoldersButAdvancesStaffOnlyOnce(){
        long other=M+11;FixtureActors.admin(jdbc,M,other);jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='ALL' WHERE id=?",other);jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+201,M,other,R);UserContext.clear();TenantContext.clear();
        ok(send("ROLE_PERMISSIONS",A));staff(1);assertEquals(List.of(1,1),jdbc.queryForList("SELECT token_version FROM admin_user WHERE id IN(?,?) ORDER BY id",Integer.class,B,other));
    }
    @Test void roleHoldersOutsideActorScopeRejectBeforeChangingAnyPermissions(){
        long holder=M+11;FixtureActors.admin(jdbc,M,holder);
        jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='SET' WHERE id IN(?,?)",B,holder);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?),(?,?,?,?)",M+301,M,B,S,M+302,M,holder,T);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+201,M,holder,R);
        UserContext.clear();TenantContext.clear();var before=snapshot();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertEquals(2003,send("ROLE_PERMISSIONS",B).path("code").asInt());
        OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("UPDATE ")||q.startsWith("INSERT ")||q.startsWith("DELETE ")));
        assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void foreignRoleBindingsCannotRevokeAccountsOfAnotherTenant(boolean malformedLocalBinding){
        long foreign=M+900,foreignActor=foreign+1;
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,foreign));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'W1B_FOREIGN_REVOKE','异租户撤权验证',1)",foreign);
        try{
            FixtureActors.admin(jdbc,foreign,foreignActor);
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+401,malformedLocalBinding?M:foreign,foreignActor,R);
            UserContext.clear();TenantContext.clear();var before=snapshot();
            var foreignBefore=jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",foreign);
            var result=send("ROLE_PERMISSIONS",A);
            if(malformedLocalBinding){assertEquals(2003,result.path("code").asInt());assertEquals(before,snapshot());}
            else{ok(result);staff(1);assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));}
            assertEquals(foreignBefore,jdbc.queryForList("SELECT * FROM admin_user WHERE merchant_id=?",foreign));
        }finally{
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",foreign);
            jdbc.update("DELETE FROM merchant WHERE id=?",foreign);
        }
    }
    @Test void secondRevocationBatchFailureRollsBackEveryHolderPermissionsAuditAndSource(){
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
        ok(send("ROLE_PERMISSIONS",A));staff(1);
        assertEquals(252,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND token_version=1 AND authorization_version=1",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,A));
    }
    @Test void independentScopeHelpersCannotWriteWithoutAuthorizedOuterTransaction(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();assertThrows(IllegalStateException.class,()->scopes.insert(B,S));assertThrows(IllegalStateException.class,()->scopes.initialize(new com.dining.saas.module.account.entity.AdminUser(),S));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"super-disable","super-delete","super-roles","super-scope","unlocked-target","unlocked-holders","scope-expansion","role-perm-escalation","account-role-escalation","role-delete-builtin","role-create-builtin"})
    void internalHelperCannotBypassOriginalMutationPolicy(String scenario){
        boolean limited=Set.of("scope-expansion","role-perm-escalation","account-role-escalation").contains(scenario);long actor=limited?B:A;
        if(scenario.equals("scope-expansion")){jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",B);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+300,M,B,S);}
        if(scenario.equals("role-delete-builtin"))jdbc.update("UPDATE admin_role SET role_code='manager' WHERE id=?",U);
        if(scenario.equals("account-role-escalation"))jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,6)",M+301,M,U);
        FixtureActors.admin(jdbc,M,actor);if(limited){UserContext.get().setSuperAdmin(false);UserContext.get().setPermissions(Set.of("account:manage","overview:view"));}
        var before=snapshot();long target=scenario.startsWith("super")?A:B;
        String command=switch(scenario){case "super-disable"->"DISABLE";case "super-delete"->"DELETE";case "super-roles","account-role-escalation"->"ROLES";case "super-scope","scope-expansion"->"SCOPE";case "unlocked-holders","role-perm-escalation"->"ROLE_PERMISSIONS";case "role-delete-builtin"->"ROLE_DELETE";case "role-create-builtin"->"ROLE_CREATE";default->"UPDATE";};
        long commandTarget=command.equals("ROLE_DELETE")?U:command.equals("ROLE_PERMISSIONS")?R:target;
        assertThrows(RuntimeException.class,()->fixed(command,commandTarget,()->{
            writer.withAccountLocks(()->guard.lockAccounts(scenario.startsWith("unlocked")||scenario.startsWith("role-")&& !limited?List.of():List.of(target)));writer.authorize();
            switch(scenario){
                case "super-disable"->{writer.accountDisable(A);jdbc.update("UPDATE admin_user SET status=0,token_version=token_version+1,authorization_version=authorization_version+1 WHERE id=?",A);}
                case "super-delete"->{writer.accountDelete(A);jdbc.update("DELETE FROM admin_user WHERE id=?",A);}
                case "super-roles","account-role-escalation"->{var next=scenario.startsWith("super")?List.<Long>of():List.of(U);writer.accountRoles(target,next);jdbc.update("DELETE FROM admin_user_role WHERE user_id=?",target);for(long role:next)jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+302,M,target,role);jdbc.update("UPDATE admin_user SET token_version=token_version+1,authorization_version=authorization_version+1 WHERE id=?",target);}
                case "super-scope","scope-expansion"->{var mode=scenario.startsWith("super")?ShopScope.Mode.NONE:ShopScope.Mode.ALL;writer.accountScope(target,new ShopScope(mode,Set.of(),0),0L,"helper test");jdbc.update("DELETE FROM admin_user_shop WHERE user_id=?",target);jdbc.update("UPDATE admin_user SET scope_mode=?,token_version=token_version+1,authorization_version=authorization_version+1 WHERE id=?",mode.name(),target);}
                case "unlocked-target"->{writer.accountUpdate(B,"原姓名");jdbc.update("UPDATE admin_user SET real_name='原姓名' WHERE id=?",B);}
                case "unlocked-holders","role-perm-escalation"->{writer.rolePermissions(R,Set.of(6L));jdbc.update("DELETE FROM admin_role_permission WHERE role_id=?",R);jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,6)",M+303,M,R);jdbc.update("UPDATE admin_user SET token_version=token_version+1,authorization_version=authorization_version+1 WHERE id=?",B);}
                case "role-delete-builtin"->{writer.roleDelete(U);jdbc.update("DELETE FROM admin_role WHERE id=?",U);}
                default->{var role=new com.dining.saas.module.account.entity.AdminRole();role.setRoleCode("manager");role.setName("非法内置角色");role.setIsSuper(0);writer.roleCreate(role);jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'manager','非法内置角色',0)",role.getId(),M);}
            }return null;
        }));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"stale","null-version","negative-version","null-reason","blank-reason","long-reason"})
    void scopeHelperBindsOriginalCasAndReasonAndKeepsFailureSticky(String scenario){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        Long version=switch(scenario){case "stale"->1L;case "null-version"->null;case "negative-version"->-1L;default->0L;};
        String reason=switch(scenario){case "null-reason"->null;case "blank-reason"->" ";case "long-reason"->"x".repeat(257);default->"test";};
        assertThrows(RuntimeException.class,()->fixed("SCOPE",B,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of(B)));writer.authorize();
            var failure=assertThrows(com.dining.saas.common.BizException.class,()->writer.accountScope(B,new ShopScope(ShopScope.Mode.NONE,Set.of(),0),version,reason));
            assertEquals(scenario.equals("stale")?3014:1000,failure.getCode());
            // An otherwise harmless write after swallowing the rejected command must also roll back.
            jdbc.update("UPDATE admin_user SET real_name='should-rollback' WHERE id=?",B);return null;
        }));assertEquals(before,snapshot());
    }
    @Test void originalAuthorityCannotBeReplacedWithLargerLockSetAfterAuthorization(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        assertThrows(RuntimeException.class,()->fixed("UPDATE",B,()->{
            writer.withAccountLocks(()->guard.lockAccounts(List.of()));writer.authorize();guard.lockAccounts(List.of(B));
            try{writer.accountUpdate(B,"should-rollback");}catch(RuntimeException expected){}
            jdbc.update("UPDATE admin_user SET real_name='should-rollback' WHERE id=?",B);return null;
        }));assertEquals(before,snapshot());
    }
    @Test void originalAuthorityCannotBeReusedAfterActualTransactionCompletes(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var old=tx.execute(status->{guard.lockAccounts(List.of(B));return guard.authority();});assertNotNull(old);
        assertThrows(IllegalStateException.class,old::verify);
        tx.execute(status->{guard.lockAccounts(List.of(B));assertThrows(IllegalStateException.class,old::verify);guard.authority().requireAccounts(List.of(B));return null;});
        assertEquals(before,snapshot());
    }
    @Test void scopeAuxiliaryCannotInsertActualForeignShopAndBothTenantsStayUnchanged(){
        long other=M+900,foreignShop=other+1;
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,other));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'W1B_FOREIGN_SCOPE','其他测试商户',1)",other);
        try{
            jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'其他商户门店',1,0)",foreignShop,other);
            FixtureActors.admin(jdbc,other,other+2);FixtureActors.admin(jdbc,M,A);
            var before=snapshot();var foreign=new TreeMap<String,String>();
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))foreign.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",other).toString());
            assertThrows(RuntimeException.class,()->fixed("SCOPE",B,()->{
                writer.withAccountLocks(()->guard.lockAccounts(List.of(B)));writer.authorize();writer.accountScope(B,new ShopScope(ShopScope.Mode.SET,Set.of(S),0),0L,"合法本店计划");
                try{scopes.insert(B,foreignShop);}catch(RuntimeException expected){}
                jdbc.update("UPDATE admin_user SET scope_mode='SET',authorization_version=1,token_version=1 WHERE id=?",B);scopes.insert(B,S);return null;
            }));assertEquals(before,snapshot());
            for(var entry:foreign.entrySet())assertEquals(entry.getValue(),jdbc.queryForList("SELECT * FROM `"+entry.getKey()+"` WHERE merchant_id=?",other).toString(),entry.getKey());
        }finally{
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",other);
            jdbc.update("DELETE FROM merchant WHERE id=?",other);
        }
    }
    @ParameterizedTest @ValueSource(strings={"writer-first-target","password-first-target","writer-first-actor","password-first-actor"})
    void passwordAndStaffWriterActuallyWaitOnMerchantInBothDirections(String scenario)throws Exception{
        boolean writerFirst=scenario.startsWith("writer"),actorChanged=scenario.endsWith("actor");
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&gate.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<JsonNode> write,password;
            if(writerFirst){write=pool.submit(()->send("UPDATE",actorChanged?B:A));assertTrue(held.await(5,TimeUnit.SECONDS));password=pool.submit(()->send("PASSWORD",A));}
            else{password=pool.submit(()->send("PASSWORD",A));assertTrue(held.await(5,TimeUnit.SECONDS));write=pool.submit(()->send("UPDATE",actorChanged?B:A));}
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(write.isDone());assertFalse(password.isDone());release.countDown();
            var result=write.get(10,TimeUnit.SECONDS);ok(password.get(10,TimeUnit.SECONDS));OpeningWriterW1aTest.afterSql=null;
            boolean rejected=!writerFirst&&actorChanged;assertEquals(rejected?2001:0,result.path("code").asInt());
            if(rejected)assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));else staff(1);
            assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,B));
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void staffWriterAndOpeningCheckSerializeInBothDirections(boolean writerFirst)throws Exception{
        var body=checkBody(S,"w1b-race");var held=new CountDownLatch(1);var release=new CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith(writerFirst?"INSERT INTO admin_operation_log":"INSERT INTO shop_opening_check_run")&&gate.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<JsonNode> write,check;
            if(writerFirst){write=pool.submit(()->send("UPDATE",A));assertTrue(held.await(5,TimeUnit.SECONDS));check=pool.submit(()->call(A,HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body));}
            else{check=pool.submit(()->call(A,HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body));assertTrue(held.await(5,TimeUnit.SECONDS));write=pool.submit(()->send("UPDATE",A));}
            FixtureLockWait.await(jdbc,"merchant",blocker.get());release.countDown();ok(write.get(10,TimeUnit.SECONDS));var checked=check.get(10,TimeUnit.SECONDS);OpeningWriterW1aTest.afterSql=null;staff(1);
            if(writerFirst){assertEquals(3014,checked.path("code").asInt());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=?",Integer.class,M));}
            else{var receipt=ok(checked);var before=snapshot();assertEquals(receipt.path("result"),ok(call(A,HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body)).path("result"));assertEquals(before,snapshot());}
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DELETE"})
    void tenantStaffInvalidatesBothShopsWithoutChangingHistoricalRowsOrOtherTenant(String operation){
        long foreign=M+800;assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,foreign));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'W1B_HISTORY_FOREIGN','历史异商户对照',1)",foreign);
        try{
            FixtureEntitlements.active(jdbc,foreign);FixtureActors.admin(jdbc,foreign,foreign+1);jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'历史对照店',1,0)",foreign+2,foreign);FixtureShopOpening.opened(jdbc,manager,foreign,foreign+2,foreign+52);UserContext.clear();TenantContext.clear();
            var receipts=new HashMap<Long,JsonNode>();var oldViews=new HashMap<Long,JsonNode>();
            for(long shop:List.of(S,T,foreign+2)){
                long tenant=shop==foreign+2?foreign:M,owner=tenant==M?B:foreign+1;
                var profile=json.createObjectNode().put("contractVersion",1).put("requestId","profile-"+shop).put("reason","负责人来源历史").put("expectedProfileVersion","0").put("openingOwnerId",Long.toString(owner)).put("fulfillmentMode","KDS");
                ok(tenantCall(tenant,shop,HttpMethod.PUT,"/profile",profile));var view=ok(tenantCall(tenant,shop,HttpMethod.GET,"",null));
                var material=json.createObjectNode().put("contractVersion",1).put("requestId","material-"+shop).put("reason","合成历史").put("checkCode","APP_SUBJECT").put("reference","LOCAL-W1B").putNull("note");
                var vector=json.createArrayNode();for(var source:view.path("sourceVersions"))if(Set.of("APP","MATERIAL").contains(source.path("domain").asText()))vector.add(source.deepCopy());material.set("expectedSourceVersions",vector);ok(tenantCall(tenant,shop,HttpMethod.POST,"/materials",material));
                view=ok(tenantCall(tenant,shop,HttpMethod.GET,"",null));var check=json.createObjectNode().put("contractVersion",1).put("requestId","check-"+shop).put("reason","合成历史").put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());
                receipts.put(shop,ok(tenantCall(tenant,shop,HttpMethod.POST,"/checks",check)));oldViews.put(shop,ok(tenantCall(tenant,shop,HttpMethod.GET,"",null)));
            }
            var historic=new TreeMap<String,String>();for(String table:List.of("shop_opening_profile","shop_opening_check_run","shop_opening_material","opening_request"))historic.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id IN (?,?) ORDER BY merchant_id,id",M,foreign).toString());
            var ownerSources=jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? AND domain='OWNER' ORDER BY scope_id",M);
            var foreignBefore=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))foreignBefore.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",foreign).toString());
            ok(send(operation,A));
            for(long shop:List.of(S,T,foreign+2)){
                long tenant=shop==foreign+2?foreign:M;var view=ok(tenantCall(tenant,shop,HttpMethod.GET,"",null));
                for(String code:List.of("STAFF","OWNER")){var current=item(view,code);assertEquals(tenant==M,current.path("invalidationReasons").toString().contains("SOURCE_CHANGED"));assertEquals(item(oldViews.get(shop),code).path("last"),current.path("last"));}
                if(tenant==M){assertEquals(Long.toString(B),view.path("profile").path("openingOwnerId").asText());assertEquals(operation.equals("DELETE")?"INVALID":"ACTIVE",view.path("profile").path("ownerState").asText());}
                var original=ok(tenantCall(tenant,shop,HttpMethod.GET,"/requests/CHECK_RUN/check-"+shop,null)).path("receipt");assertEquals(receipts.get(shop).path("result"),original.path("result"));
            }
            assertEquals(ownerSources,jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? AND domain='OWNER' ORDER BY scope_id",M));
            for(var entry:historic.entrySet())assertEquals(entry.getValue(),jdbc.queryForList("SELECT * FROM "+entry.getKey()+" WHERE merchant_id IN (?,?) ORDER BY merchant_id,id",M,foreign).toString(),entry.getKey());
            for(var entry:foreignBefore.entrySet())assertEquals(entry.getValue(),jdbc.queryForList("SELECT * FROM `"+entry.getKey()+"` WHERE merchant_id=?",foreign).toString(),entry.getKey());
            assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='STAFF'",Long.class,M));
        }finally{UserContext.clear();TenantContext.clear();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",foreign);FixtureEntitlements.cleanup(jdbc,foreign);jdbc.update("DELETE FROM merchant WHERE id=?",foreign);}
    }
    @ParameterizedTest @ValueSource(strings={"name-1000","holders-100","holders-1000"})
    void measuredWholeTenantProjectionAndHolderMutation(String scenario)throws Exception{
        int count=Integer.parseInt(scenario.substring(scenario.indexOf('-')+1));var ids=new ArrayList<Long>();for(int i=0;i<count;i++)ids.add(M+10000+i);
        jdbc.batchUpdate("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode,real_name) VALUES(?,?,?,'capacity-local-not-login',0,1,'SET','规模账号')",ids,250,(ps,id)->{ps.setLong(1,id);ps.setLong(2,M);ps.setString(3,"w1b-capacity-"+id);});
        jdbc.batchUpdate("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",ids,250,(ps,id)->{ps.setLong(1,id+100000);ps.setLong(2,M);ps.setLong(3,id);ps.setLong(4,R);});
        jdbc.batchUpdate("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",ids,250,(ps,id)->{ps.setLong(1,id+200000);ps.setLong(2,M);ps.setLong(3,id);ps.setLong(4,S);});
        FixtureActors.admin(jdbc,M,A);
        var columns=Map.of("admin_user","id,merchant_id,shop_id,scope_mode,authorization_version,username,password_hash,real_name,is_super,status,token_version","admin_role","id,merchant_id,role_code,name,remark,is_super","admin_user_role","merchant_id,user_id,role_id","admin_user_shop","merchant_id,user_id,shop_id","admin_role_permission","merchant_id,role_id,perm_id");
        var counts=new TreeMap<String,Integer>();long projectionBytes=0;for(var entry:columns.entrySet()){var rows=jdbc.queryForList("SELECT "+entry.getValue()+" FROM "+entry.getKey()+" WHERE merchant_id=?",M);counts.put(entry.getKey(),rows.size());projectionBytes+=json.writeValueAsBytes(rows).length;}
        var statements=new AtomicLong();var projections=new AtomicLong();var firstMerchant=new AtomicLong();var end=new AtomicLong();
        var memory=java.lang.management.ManagementFactory.getMemoryMXBean();long initialHeap=memory.getHeapMemoryUsage().getUsed();var peak=new AtomicLong(initialHeap);
        var sampler=Executors.newSingleThreadScheduledExecutor();sampler.scheduleAtFixedRate(()->peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(),Math::max),0,5,TimeUnit.MILLISECONDS);
        OpeningWriterW1aTest.afterSql=sql->{statements.incrementAndGet();if(sql.startsWith("SELECT ")&&columns.keySet().stream().anyMatch(table->sql.contains(" FROM "+table+" WHERE merchant_id=?")))projections.incrementAndGet();if(sql.contains("FROM merchant")&&sql.contains("FOR UPDATE"))firstMerchant.compareAndSet(0,System.nanoTime());end.set(System.nanoTime());};
        long start=System.nanoTime();try{if(scenario.startsWith("name"))accounts.update(B,"规模验证",null,"local-capacity");else roles.bindPermissions(R,List.of(1L),"local-capacity");}finally{OpeningWriterW1aTest.afterSql=null;sampler.shutdown();assertTrue(sampler.awaitTermination(5,TimeUnit.SECONDS));}
        long elapsed=System.nanoTime()-start;staff(1);assertTrue(firstMerchant.get()>0);
        if(scenario.startsWith("holders"))assertEquals(count+1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND is_super=0 AND token_version=1 AND authorization_version=1",Integer.class,M));
        assertEquals(10,projections.get());
        System.out.println("W1B_CAPACITY "+json.writeValueAsString(Map.of("scenario",scenario,"rows",counts,"projectionUtf8Bytes",projectionBytes,"projectionQueries",projections.get(),"sqlStatements",statements.get(),"wallMs",elapsed/1_000_000.0,"merchantHeldUntilLastSqlMs",(end.get()-firstMerchant.get())/1_000_000.0,"sampledInitialHeap",initialHeap,"sampledPeakHeap",peak.get(),"boundary","local serial direct-service measurement; no competing writer; not a production SLA")));
    }
    @Test void actualSourceLockTimeoutRollsBackBusinessAndFreshAttemptCanSucceed()throws Exception{
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',1,NOW(3))",M,M);var before=snapshot();
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->new TransactionTemplate(manager).execute(status->{jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? FOR UPDATE",M);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();try{assertTrue(release.await(20,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));long start=System.nanoTime();var writing=pool.submit(()->send("UPDATE",A));FixtureLockWait.await(jdbc,"opening_source_revision",blocker.get());
            var result=writing.get(15,TimeUnit.SECONDS);long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);assertNotEquals(0,result.path("code").asInt());assertTrue(elapsed>=8000&&elapsed<15000,"actual bounded timeout "+elapsed);release.countDown();lock.get(5,TimeUnit.SECONDS);assertEquals(before,snapshot());
            System.out.println("W1B_TIMEOUT source-lock elapsedMs="+elapsed+", code="+result.path("code").asInt()+", fullTenantRollback=true");ok(send("UPDATE",A));staff(2);
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));}
    }
}

class OpeningWriterW1bTest extends OpeningWriterW1bCases {}
