package com.dining.saas;

import com.dining.saas.module.platform.service.*;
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
import org.springframework.transaction.support.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1b-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW1bPlatformTest {
    static final long M=998484500,N=M+100,P=M+10,R=M+20;
    static final String NAME="LOCAL_OPENING_W1B_PLATFORM_NEW";
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired PlatformMerchantService merchants;@Autowired PlatformOnboardingService onboarding;
    @Autowired OpeningStaffWriterTx writer;
    @Autowired TokenRevocationService tokens;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id IN (?,?) OR name=?",Integer.class,M,N,NAME));
        for(long id:List.of(M,N)){
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,2)",id,"W1B_PLATFORM_"+id,"平台W1b测试"+id);
            FixtureActors.admin(jdbc,id,id+1);
            jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat',?,'1900000109',X'01',X'01','LOCAL',?,1)",id+2,id,"wxw1bp"+id,"W1B-NOTIFY-"+id);
            jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,X'01',1)",id+3,id,"wxw1bm"+id);
        }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=?",Integer.class,P));
        jdbc.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,'w1b-platform','not-used',1)",P);
        jdbc.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,'TEST_W1B_PLATFORM','本地平台角色',1)",R);
        jdbc.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",R+1,P,R);UserContext.clear();TenantContext.clear();
        openingLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(openingGate,jdbc);
    }
    List<Long> tenants(){var ids=new ArrayList<>(jdbc.queryForList("SELECT id FROM merchant WHERE name=?",Long.class,NAME));ids.addAll(List.of(M,N));return ids.stream().distinct().toList();}
    @AfterEach void cleanup(){
        if(openingLaunch!=null){openingLaunch.close();openingLaunch=null;}
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();
        for(long id:tenants()){for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",id);jdbc.update("DELETE FROM merchant WHERE id=?",id);}
        jdbc.update("DELETE FROM platform_operation_log WHERE user_id=?",P);jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",P);jdbc.update("DELETE FROM platform_role_permission WHERE role_id=?",R);jdbc.update("DELETE FROM platform_role WHERE id=?",R);jdbc.update("DELETE FROM platform_user WHERE id=?",P);
    }
    JsonNode call(String path,Object body){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(P,TokenType.PLATFORM,null,true,Set.of(),false,0,0));return http.exchange(path,HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    JsonNode onboard(){return call("/platform/merchant/onboard",Map.of("name",NAME,"contractMode","DRAFT_ONLY","adminUsername","owner","adminPassword","Local-w1b-platform-password"));}
    JsonNode advance(long tenant){return call("/platform/onboarding/"+tenant+"/advance",null);}
    JsonNode ok(JsonNode r){assertNotNull(r);assertEquals(0,r.path("code").asInt(-1),r.toString());return r.path("data");}
    void staff(long tenant,Long value){var values=jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=?",tenant);assertEquals(value==null?List.of():List.of(Map.of("scope_type","TENANT","scope_id",tenant,"domain","STAFF","revision",value)),values);}
    Map<String,String> snapshot(){var ids=tenants();String params=String.join(",",Collections.nCopies(ids.size(),"?"));var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id IN ("+params+")",ids.toArray()).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id IN ("+params+") ORDER BY id",ids.toArray()).toString());for(var e:Map.of("platform_user","id","platform_user_role","user_id","platform_operation_log","user_id").entrySet())out.put(e.getKey(),jdbc.queryForList("SELECT * FROM "+e.getKey()+" WHERE "+e.getValue()+"=? ORDER BY id",P).toString());return out;}
    void tail(){int first=-1;for(int i=0;i<OpeningWriterW1aTest.SQL.size();i++)if(OpeningWriterW1aTest.SQL.get(i).contains("opening_source_revision")&&OpeningWriterW1aTest.SQL.get(i).contains(" FOR ")){first=i;break;}assertTrue(first>=0);for(String sql:OpeningWriterW1aTest.SQL.subList(first,OpeningWriterW1aTest.SQL.size()))assertTrue(sql.contains("opening_source_revision"),sql);}
    CurrentUser actor(){var u=new CurrentUser();u.setUserId(P);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);return u;}
    @Test void newDraftCreatesOnlyOneStaffSourceAndKeepsPlatformClaims(){
        var seen=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")){seen.set(true);assertEquals(TokenType.PLATFORM,UserContext.get().getTokenType());assertNull(UserContext.get().getMerchantId());assertNotNull(TenantContext.peekTenantId());long tenant=TenantContext.getTenantId();TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){assertEquals(tenant,TenantContext.getTenantId());}});}};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;long id=ok(onboard()).path("id").asLong();OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.afterSql=null;assertTrue(seen.get());tail();staff(id,1L);staff(M,null);staff(N,null);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND is_super=1 AND status=1 AND scope_mode='ALL' AND authorization_version=0 AND token_version=0",Integer.class,id));assertEquals(0L,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Long.class,id));assertNull(jdbc.queryForMap("SELECT current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",id).get("current_subscription_id"));
    }
    @ParameterizedTest @ValueSource(ints={0,1,2}) void initializationOnlyAdvancesWhenItActuallyInsertsRoles(int missing){
        for(int i=0;i<2-missing;i++)jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,?,0)",M+30+i,M,i==0?"manager":"cashier","预有角色");
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(advance(M));OpeningWriterW1aTest.tracing=false;staff(M,missing==0?null:1L);staff(N,null);assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Integer.class,M));if(missing>0)tail();else assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(sql->sql.contains("opening_source_revision")&&(sql.contains(" FOR UPDATE")||!sql.startsWith("SELECT "))));
    }
    @Test void openingStatusAndTokenChangeDoesNotCountAsStaffMutation(){
        jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,1,'普通会员',0,100,100,1)",M+40,M);jdbc.update("UPDATE merchant_miniapp SET deployed_version='local-v1' WHERE merchant_id=?",M);jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',8,NOW(3))",M,M);
        ok(advance(M));staff(M,8L);assertEquals(1,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"onboard","advance"}) void actualSourceFailureRollsBackTenantAccountsGuardRolesAndPlatformLog(String operation){
        var before=snapshot();var hit=new AtomicBoolean();var target=new AtomicLong();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){target.set(TenantContext.getTenantId());throw new IllegalStateException("PLATFORM_AFTER_REAL_STAFF_INSERT");}};assertNotEquals(0,(operation.equals("onboard")?onboard():advance(M)).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        if(operation.equals("onboard")){assertTrue(target.get()>0);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,target.get()));for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE merchant_id=?",Integer.class,target.get()),table);}
        ok(operation.equals("onboard")?onboard():advance(M));
    }
    @ParameterizedTest @ValueSource(longs={0,-1,Long.MAX_VALUE,Long.MAX_VALUE-1}) void invalidSourceRollsBackInitialization(long value){jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',?,NOW(3))",M,M,value);var before=snapshot();assertEquals(value==Long.MAX_VALUE-1?3014:3013,advance(M).path("code").asInt());assertEquals(before,snapshot());}
    @ParameterizedTest @ValueSource(strings={"onboard","advance"}) void truePlatformRejectsAnActualOuterTransaction(String op){actor();var before=snapshot();assertThrows(IllegalStateException.class,()->new TransactionTemplate(manager).execute(status->{if(op.equals("onboard"))return merchants.onboard(new PlatformMerchantService.OnboardRequest(NAME,null,null,"owner","Local-w1b-password",null,null,"DRAFT_ONLY"),"local");return onboarding.advance(M,"local");}));assertEquals(before,snapshot());}
    @Test void existingAndNewTenantFramesRestoreOnlyAfterActualCommit(){
        var principal=actor();TenantContext.setTenantId(N);var seen=new AtomicInteger();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")){long target=TenantContext.getTenantId();assertNotEquals(N,target);assertSame(principal,UserContext.get());assertNull(principal.getMerchantId());TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){assertEquals(target,TenantContext.getTenantId());seen.incrementAndGet();}});}};
        onboarding.advance(M,"local");assertEquals(N,TenantContext.getTenantId());TenantContext.clear();merchants.onboard(new PlatformMerchantService.OnboardRequest(NAME,null,null,"owner","Local-w1b-password",null,null,"DRAFT_ONLY"),"local");OpeningWriterW1aTest.afterSql=null;assertEquals(2,seen.get());assertNull(TenantContext.peekTenantId());assertSame(principal,UserContext.get());assertNull(principal.getMerchantId());
    }
    @ParameterizedTest @ValueSource(strings={"token","disabled","role","binding"})
    void livePlatformRevocationAtBusinessTailRollsBackEverything(String kind){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true))switch(kind){
            case "token"->jdbc.update("UPDATE platform_user SET token_version=token_version+1 WHERE id=?",P);
            case "disabled"->jdbc.update("UPDATE platform_user SET status=0 WHERE id=?",P);
            case "role"->jdbc.update("UPDATE platform_role SET is_super=0 WHERE id=?",R);
            default->jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",P);
        }};
        assertEquals(Set.of("token","disabled").contains(kind)?2001:2003,advance(M).path("code").asInt());
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());assertEquals(before,snapshot());
        assertEquals(1,jdbc.queryForObject("SELECT is_super FROM platform_role WHERE id=?",Integer.class,R));
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(sql->sql.contains("opening_source_revision")&&(sql.contains(" FOR UPDATE")||!sql.startsWith("SELECT "))));ok(advance(M));
    }
    @ParameterizedTest @ValueSource(strings={"parent","guard","admin-status","admin-password","admin-scope"})
    void bootstrapPlannedStateRejectsDriftAfterActualPlatformLog(String field){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true)){
            long target=TenantContext.getTenantId();switch(field){
                case "parent"->jdbc.update("UPDATE merchant SET status=1 WHERE id=?",target);
                case "guard"->jdbc.update("UPDATE merchant_entitlement_guard SET version=1 WHERE merchant_id=?",target);
                case "admin-status"->jdbc.update("UPDATE admin_user SET status=0 WHERE merchant_id=?",target);
                case "admin-password"->jdbc.update("UPDATE admin_user SET password_hash='unexpected' WHERE merchant_id=?",target);
                default->jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE merchant_id=?",target);
            }
        }};
        assertEquals(3013,onboard().path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(onboard());
    }
    @ParameterizedTest @ValueSource(strings={"tenant","identity","participant","advance","create","plan-open"})
    void sealedPlatformContextAndHelperMisuseCannotCommit(String action){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            try{switch(action){
                case "tenant"->TenantContext.clear();case "identity"->UserContext.clear();case "participant"->writer.requireParticipant();
                case "advance"->writer.platformAdvance(N,()->null);case "create"->writer.platformCreate(()->null);default->writer.planPlatformOpen();
            }}catch(RuntimeException expected){}
        }};
        int code=advance(M).path("code").asInt();assertNotEquals(0,code);if(Set.of("tenant","identity").contains(action))assertEquals(2001,code);
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(advance(M));
    }
    @ParameterizedTest @ValueSource(strings={"onboard","advance"})
    void sourceFailureRestoresExistingTenantFrameAfterActualRollback(String op){
        var principal=actor();TenantContext.setTenantId(N);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("PLATFORM_TENANT_RESTORE");};
        assertThrows(RuntimeException.class,()->{if(op.equals("onboard")){TenantContext.clear();merchants.onboard(new PlatformMerchantService.OnboardRequest(NAME,null,null,"owner","Local-w1b-password",null,null,"DRAFT_ONLY"),"local");}else onboarding.advance(M,"local");});
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(op.equals("onboard")?null:N,TenantContext.peekTenantId());assertSame(principal,UserContext.get());assertNull(principal.getMerchantId());assertEquals(before,snapshot());
    }
    @Test void nonSuperPlatformUsesActualPermissionAndRevocationCannotCommit(){
        jdbc.update("UPDATE platform_role SET is_super=0 WHERE id=?",R);
        long permission=jdbc.queryForObject("SELECT id FROM platform_permission WHERE perm_code='onboard:operate'",Long.class);
        jdbc.update("INSERT INTO platform_role_permission(id,role_id,perm_id) VALUES(?,?,?)",R+2,R,permission);
        var principal=actor();principal.setSuperAdmin(false);principal.setPermissions(Set.of("onboard:operate"));TenantContext.setTenantId(N);
        var before=snapshot();var grants=jdbc.queryForList("SELECT * FROM platform_role_permission WHERE role_id=?",R);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true))jdbc.update("DELETE FROM platform_role_permission WHERE role_id=?",R);};
        var failure=assertThrows(com.dining.saas.common.BizException.class,()->onboarding.advance(M,"local"));assertEquals(2003,failure.getCode());
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(N,TenantContext.getTenantId());assertEquals(before,snapshot());assertEquals(grants,jdbc.queryForList("SELECT * FROM platform_role_permission WHERE role_id=?",R));
        onboarding.advance(M,"local");staff(M,1L);staff(N,null);
    }

    @ParameterizedTest @ValueSource(strings={"default-pay","default-auth","default-initialized","default-status","open-pay","open-auth","open-init","open-deploy","open-status"})
    void internalPlatformPlansCannotBypassOriginalOnboardingStep(String scenario){
        boolean opening=scenario.startsWith("open");
        if(scenario.endsWith("pay"))jdbc.update("UPDATE merchant_pay_config SET status=0 WHERE merchant_id=?",M);
        if(scenario.endsWith("auth"))jdbc.update("UPDATE merchant_miniapp SET auth_status=0 WHERE merchant_id=?",M);
        if(scenario.endsWith("status"))jdbc.update("UPDATE merchant SET status=1 WHERE id=?",M);
        if(scenario.endsWith("initialized")||opening&&!scenario.endsWith("init"))jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,1,'普通会员',0,100,100,1)",M+40,M);
        if(opening&&!scenario.endsWith("deploy"))jdbc.update("UPDATE merchant_miniapp SET deployed_version='local-v1' WHERE merchant_id=?",M);
        var before=snapshot();actor();TenantContext.setTenantId(N);
        assertThrows(RuntimeException.class,()->writer.platformAdvance(M,()->{
            if(opening){writer.planPlatformOpen();jdbc.update("UPDATE merchant SET status=1 WHERE id=?",M);jdbc.update("UPDATE admin_user SET token_version=token_version+1,authorization_version=authorization_version+1 WHERE merchant_id=?",M);}
            else{var role=new com.dining.saas.module.account.entity.AdminRole();role.setMerchantId(M);role.setRoleCode("manager");role.setName("店长");role.setIsSuper(0);writer.planDefaultRole(role);jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,'manager','店长',0)",role.getId(),M);}
            return null;
        }));assertEquals(N,TenantContext.getTenantId());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void actualPlatformRevocationAndInitializationSerializeInBothDirections(boolean writerFirst)throws Exception{
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(writerFirst&&sql.startsWith("INSERT INTO platform_operation_log")&&gate.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=Executors.newFixedThreadPool(2);
        Callable<Void> revoke=()->{new TransactionTemplate(manager).execute(status->{tokens.revokePlatform(P);if(!writerFirst){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}return null;});return null;};
        try{
            Future<JsonNode> write;Future<Void> revoked;
            if(writerFirst){write=pool.submit(()->advance(M));assertTrue(held.await(5,TimeUnit.SECONDS));revoked=pool.submit(revoke);}
            else{revoked=pool.submit(revoke);assertTrue(held.await(5,TimeUnit.SECONDS));write=pool.submit(()->advance(M));}
            FixtureLockWait.await(jdbc,"platform_user",blocker.get());assertFalse(write.isDone());assertFalse(revoked.isDone());release.countDown();
            var result=write.get(10,TimeUnit.SECONDS);revoked.get(10,TimeUnit.SECONDS);OpeningWriterW1aTest.afterSql=null;
            assertEquals(writerFirst?0:2001,result.path("code").asInt());staff(M,writerFirst?1L:null);staff(N,null);
            assertEquals(writerFirst?2:0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));
            assertEquals(writerFirst?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE user_id=?",Integer.class,P));
            assertEquals(1,jdbc.queryForObject("SELECT token_version FROM platform_user WHERE id=?",Integer.class,P));
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
}
