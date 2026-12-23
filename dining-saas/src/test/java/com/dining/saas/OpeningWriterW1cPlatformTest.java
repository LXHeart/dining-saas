package com.dining.saas;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.module.merchant.service.OpeningStaffWriterTx;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@Import(OpeningWriterW1aTest.Observation.class)
abstract class OpeningWriterW1cPlatformCases {
    static final long M=998485500,N=M+100,P=M+10,R=M+20,S=M+50,T=M+51;
    static final String NAME="LOCAL_OPENING_W1C_PLATFORM_NEW";
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired PlatformMerchantService merchants;@Autowired PlatformOnboardingService onboarding;
    @Autowired OpeningStaffWriterTx writer;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @Value("${dining.opening.writer-w1b-enabled:false}") boolean b;
    @Value("${dining.opening.writer-w1c-enabled:false}") boolean c;
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id IN (?,?) OR name=?",Integer.class,M,N,NAME));
        for(long id:List.of(M,N)){
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,2)",id,"W1C_PLATFORM_"+id,"平台W1c测试"+id);
            FixtureActors.admin(jdbc,id,id+1);
            jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat',?,'1900000109',X'01',X'01','LOCAL',?,1)",id+2,id,"wxw1cp"+id,"W1C-NOTIFY-"+id);
            jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,X'01',1)",id+3,id,"wxw1cm"+id);
        }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=?",Integer.class,P));
        jdbc.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,'w1c-platform','not-used',1)",P);
        jdbc.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,'TEST_W1C_PLATFORM','本地平台角色',1)",R);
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
    JsonNode call(String path,Object body){return call(HttpMethod.POST,path,body);}
    JsonNode call(HttpMethod method,String path,Object body){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(P,TokenType.PLATFORM,null,true,Set.of(),false,0,0));return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    JsonNode onboard(){return call("/platform/merchant/onboard",Map.of("name",NAME,"contractMode","DRAFT_ONLY","adminUsername","owner","adminPassword","Local-w1c-platform-password"));}
    JsonNode advance(long tenant){return call("/platform/onboarding/"+tenant+"/advance",null);}
    JsonNode ok(JsonNode r){assertNotNull(r);assertEquals(0,r.path("code").asInt(-1),r.toString());return r.path("data");}
    void staff(long tenant,Long value){var values=jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=?",tenant);assertEquals(value==null?List.of():List.of(Map.of("scope_type","TENANT","scope_id",tenant,"domain","STAFF","revision",value)),values);}
    Map<String,String> snapshot(){var ids=tenants();String params=String.join(",",Collections.nCopies(ids.size(),"?"));var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id IN ("+params+")",ids.toArray()).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id IN ("+params+") ORDER BY id",ids.toArray()).toString());for(var e:Map.of("platform_user","id","platform_user_role","user_id","platform_operation_log","user_id").entrySet())out.put(e.getKey(),jdbc.queryForList("SELECT * FROM "+e.getKey()+" WHERE "+e.getValue()+"=? ORDER BY id",P).toString());return out;}
    CurrentUser actor(){var u=new CurrentUser();u.setUserId(P);u.setTokenType(TokenType.PLATFORM);u.setTokenVersion(0);u.setSuperAdmin(true);UserContext.set(u);return u;}

    void shops(boolean existing){
        for(long id:List.of(S,T))jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,0)",id,M,"W1c平台店"+id);
        if(existing)jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'其他店已存在区域',0,1)",M+60,M,T);
    }
    @ParameterizedTest @CsvSource({"0,NONE","1,NONE","2,NONE","0,EMPTY","1,EMPTY","2,EMPTY","0,OTHER","1,OTHER","2,OTHER"})
    void onlyActualDefaultWritesContributeAndBothSourcesFormTheSqlTail(int missing,String shopState){
        for(int i=0;i<2-missing;i++)jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,?,0)",M+30+i,M,i==0?"manager":"cashier","预有角色");
        if(!shopState.equals("NONE"))shops(shopState.equals("OTHER"));
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(advance(M));OpeningWriterW1aTest.tracing=false;
        var expected=new ArrayList<Map<String,Object>>();if(c&&shopState.equals("EMPTY"))expected.add(Map.of("scope_type","SHOP","scope_id",S,"domain","TABLE","revision",1L));if(b&&missing>0)expected.add(Map.of("scope_type","TENANT","scope_id",M,"domain","STAFF","revision",1L));
        assertEquals(expected,jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",M));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=?",Integer.class,M));
        assertEquals(shopState.equals("NONE")?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM table_area WHERE merchant_id=?",Integer.class,M));
        if(!shopState.equals("NONE"))assertEquals(shopState.equals("EMPTY")?S:T,jdbc.queryForObject("SELECT shop_id FROM table_area WHERE merchant_id=?",Long.class,M));
        int first=-1;for(int i=0;i<OpeningWriterW1aTest.SQL.size();i++)if(OpeningWriterW1aTest.SQL.get(i).contains("opening_source_revision")&&OpeningWriterW1aTest.SQL.get(i).contains(" FOR ")){first=i;break;}
        if(!b&&!(c&&!shopState.equals("NONE")))assertEquals(-1,first);else {assertTrue(first>=0);for(String q:OpeningWriterW1aTest.SQL.subList(first,OpeningWriterW1aTest.SQL.size()))assertTrue(q.contains("opening_source_revision"),q);}
    }
    @ParameterizedTest @ValueSource(ints={2,3,4,5,6}) void enabledOwnerCannotAcceptAnEmptyAdvanceAtAnyRealStep(int step){
        if(step==2)jdbc.update("UPDATE merchant_pay_config SET status=0 WHERE merchant_id=?",M);
        else if(step==3)jdbc.update("UPDATE merchant_miniapp SET auth_status=0 WHERE merchant_id=?",M);
        else if(step>=5){jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,1,'普通会员',0,100,100,1)",M+40,M);if(step==6)jdbc.update("UPDATE merchant_miniapp SET deployed_version='local-w1c' WHERE merchant_id=?",M);}
        actor();var before=snapshot();var called=new AtomicBoolean();
        if(b||c){assertThrows(RuntimeException.class,()->writer.platformAdvance(M,()->{called.set(true);return null;}));assertEquals(step==4||step==6,called.get());}
        else {assertNull(writer.platformAdvance(M,()->{called.set(true);return null;}));assertTrue(called.get());}
        assertEquals(before,snapshot());
    }
    @Test void outerTransactionEitherRejectsOrRetainsLegacyRollbackOwnership(){
        actor();shops(false);var before=snapshot();var outer=new TransactionTemplate(manager);
        if(b||c){assertThrows(IllegalStateException.class,()->outer.execute(tx->onboarding.advance(M,"local")));assertEquals(before,snapshot());ok(advance(M));return;}
        var rc=new TransactionTemplate(manager);rc.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var observed=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log"))observed.set(true);};
        rc.executeWithoutResult(tx->{var result=onboarding.advance(M,"local");assertEquals(5,result.currentStep());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM table_area WHERE merchant_id=?",Integer.class,M));tx.setRollbackOnly();});
        OpeningWriterW1aTest.afterSql=null;assertTrue(observed.get());assertEquals(before,snapshot());
        assertThrows(IllegalStateException.class,()->new TransactionTemplate(manager).execute(tx->onboarding.advance(M,"local")));
        assertEquals(before,snapshot());ok(advance(M));
    }
    @Test void openingOnlyChangesStatusAndTokensAndPreservesBothHistoricalSources(){
        shops(false);jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,1,'普通会员',0,100,100,1)",M+40,M);
        jdbc.update("UPDATE merchant_miniapp SET deployed_version='local-w1c' WHERE merchant_id=?",M);
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',8,NOW(3)),(?,'SHOP',?,'TABLE',9,NOW(3))",M,M,M,S);
        var original=jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type",M);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;var result=ok(advance(M));OpeningWriterW1aTest.tracing=false;
        assertTrue(result.path("completed").asBoolean());assertEquals(1,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE merchant_id=?",Integer.class,M));assertEquals(1,jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE merchant_id=?",Integer.class,M));
        assertEquals(original,jdbc.queryForList("SELECT * FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type",M));assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM table_area WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(ints={2,3,5}) void genuineBlockedStepsNeverInitializeOrAdvanceSources(int step){
        shops(false);if(step==2)jdbc.update("UPDATE merchant_pay_config SET status=0 WHERE merchant_id=?",M);
        else if(step==3)jdbc.update("UPDATE merchant_miniapp SET auth_status=0 WHERE merchant_id=?",M);
        else jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,1,'普通会员',0,100,100,1)",M+40,M);
        var before=snapshot();assertNotEquals(0,advance(M).path("code").asInt());assertEquals(before,snapshot());
    }
    JsonNode readOrReject(String route){return switch(route){
        case "list"->call(HttpMethod.GET,"/platform/onboarding/list",null);
        case "detail"->call(HttpMethod.GET,"/platform/onboarding/"+M,null);
        default->call("/platform/onboarding/"+M+"/reject",Map.of("reason","本地授权验证"));
    };}
    @ParameterizedTest @CsvSource({"list,token","list,disabled","list,permission","detail,token","detail,disabled","detail,permission","reject,token","reject,disabled","reject,permission"})
    void readAndRejectRequireCurrentAuthorization(String route,String kind){
        switch(kind){case "token"->jdbc.update("UPDATE platform_user SET token_version=1 WHERE id=?",P);case "disabled"->jdbc.update("UPDATE platform_user SET status=0 WHERE id=?",P);default->jdbc.update("UPDATE platform_role SET is_super=0 WHERE id=?",R);}
        var before=snapshot();var result=readOrReject(route);assertEquals(kind.equals("permission")?2003:2001,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"list","detail","reject"})
    void authorizedReadAndRejectReachTheirBusinessResult(String route){
        var before=snapshot();var value=ok(readOrReject(route));
        if(route.equals("reject")){assertEquals(0,jdbc.queryForObject("SELECT status FROM merchant WHERE id=?",Integer.class,M));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE user_id=? AND action='reject'",Integer.class,P));}
        else{assertEquals(before,snapshot());if(route.equals("detail"))assertEquals(M,value.path("merchantId").asLong());else assertTrue(value.isArray()&&java.util.stream.StreamSupport.stream(value.spliterator(),false).anyMatch(v->v.path("merchantId").asLong()==M));}
    }
    @ParameterizedTest @ValueSource(strings={"token","disabled","permission"}) void currentPlatformAuthorizationIsRequiredForEveryFlagCombination(String kind){
        shops(false);switch(kind){case "token"->jdbc.update("UPDATE platform_user SET token_version=1 WHERE id=?",P);case "disabled"->jdbc.update("UPDATE platform_user SET status=0 WHERE id=?",P);default->jdbc.update("UPDATE platform_role SET is_super=0 WHERE id=?",R);}
        var before=snapshot();assertNotEquals(0,advance(M).path("code").asInt());assertEquals(before,snapshot());
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1b-enabled=true","dining.opening.writer-w1c-enabled=true"})
class OpeningWriterW1cPlatformTest extends OpeningWriterW1cTablePlatformCases {
    @Test void secondSourceInsertFailureRollsBackBothDomainsAndAllDefaults(){
        shops(false);var before=snapshot();var hits=new AtomicInteger();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hits.incrementAndGet()==2)throw new IllegalStateException("W1C_SECOND_ACTUAL_SOURCE_INSERT");};
        assertNotEquals(0,advance(M).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertEquals(2,hits.get());assertEquals(before,snapshot());ok(advance(M));
    }
}

/** TABLE-enabled platform protocol; both participating source combinations execute these cases. */
abstract class OpeningWriterW1cTablePlatformCases extends OpeningWriterW1cPlatformCases {
    @Autowired com.dining.saas.module.merchant.service.OpeningTableWriterTx tableWriter;
    @Autowired com.dining.saas.module.merchant.service.OpeningOnboardingTx commonOwner;
    @Autowired com.dining.saas.module.merchant.service.OpeningSourceTx sources;
    @ParameterizedTest @CsvSource({"BUSINESS,reset","BUSINESS,null-area","SOURCE,reset","SOURCE,null-area","SOURCE,open","SOURCE,identity","SOURCE,tenant"})
    void swallowedNestedOrSealedMisuseStillRollsBackTheWholeTransaction(String phase,String action){
        shops(false);var before=snapshot();var hit=new AtomicBoolean();String marker=phase.equals("BUSINESS")?"INSERT INTO platform_operation_log":"INSERT INTO opening_source_revision";
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith(marker)&&hit.compareAndSet(false,true)){
            try{switch(action){case "reset"->tableWriter.reset(M+999,t->null);case "null-area"->tableWriter.createArea(null,a->null);case "open"->commonOwner.planOpen();case "identity"->UserContext.clear();default->TenantContext.setTenantId(N);}}catch(RuntimeException ignored){}
        }};
        assertNotEquals(0,advance(M).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(advance(M));
    }
    @ParameterizedTest @ValueSource(strings={"area-name","extra-area","first-shop","table-config","pay","mini","token"})
    void plannedDefaultsRejectUnapprovedChangesBeforeTheSourceTail(String kind){
        shops(false);jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'P01',4,'W1C-PLATFORM-TOKEN',0)",M+70,M,S);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true))switch(kind){
            case "area-name"->jdbc.update("UPDATE table_area SET name='unplanned' WHERE merchant_id=?",M);
            case "extra-area"->jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'extra',0,1)",M+71,M,T);
            case "first-shop"->jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",N,S);
            case "table-config"->jdbc.update("UPDATE dining_table SET seats=9 WHERE id=?",M+70);
            case "pay"->jdbc.update("UPDATE merchant_pay_config SET status=0 WHERE merchant_id=?",M);
            case "mini"->jdbc.update("UPDATE merchant_miniapp SET auth_status=0 WHERE merchant_id=?",M);
            default->jdbc.update("UPDATE admin_user SET token_version=1 WHERE merchant_id=?",M);
        }};
        assertNotEquals(0,advance(M).path("code").asInt());OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")&&(q.contains(" FOR ")||!q.startsWith("SELECT "))));assertEquals(before,snapshot());ok(advance(M));
    }
    @ParameterizedTest @ValueSource(longs={0,-1,Long.MAX_VALUE,Long.MAX_VALUE-1}) void badTableSourceRollsBackAllDefaultWrites(long value){
        shops(false);jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',?,NOW(3))",M,S,value);var before=snapshot();assertEquals(value==Long.MAX_VALUE-1?3014:3013,advance(M).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"advance","fence"}) void callbackCannotAppendAnotherShopsSource(String mode){
        shops(false);var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO platform_operation_log")&&hit.compareAndSet(false,true)){
            var plan=sources.plan(M);if(mode.equals("advance"))plan.advance(com.dining.saas.module.merchant.service.OpeningSourceTx.Key.shop(M,T,"TABLE"));
            else plan.fence(List.of(new com.dining.saas.module.merchant.service.ShopOpeningService.SourceVersion("SHOP",Long.toString(T),"TABLE",null,"INCOMPLETE")));
        }};
        assertNotEquals(0,advance(M).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
    }
    @Test void trustedTenantAndPlatformClaimsSurviveUntilCommitAndRestoreAfterward(){
        shops(false);var principal=actor();TenantContext.setTenantId(N);var commits=new AtomicInteger();var sourcesSeen=new AtomicInteger();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")){
            assertEquals(M,TenantContext.getTenantId());assertSame(principal,UserContext.get());assertNull(principal.getMerchantId());assertEquals(TokenType.PLATFORM,principal.getTokenType());
            assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
            if(sourcesSeen.incrementAndGet()==1)TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){assertEquals(M,TenantContext.getTenantId());assertSame(principal,UserContext.get());commits.incrementAndGet();}});
        }};
        onboarding.advance(M,"local");OpeningWriterW1aTest.afterSql=null;assertEquals(b?2:1,sourcesSeen.get());assertEquals(1,commits.get());assertEquals(N,TenantContext.getTenantId());assertSame(principal,UserContext.get());
    }
    @Test void actualTableSourceFailureRestoresCallerTenantAndAllDefaults(){
        shops(false);var principal=actor();TenantContext.setTenantId(N);var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("W1C_TABLE_ACTUAL_INSERT_ROLLBACK");};
        assertThrows(RuntimeException.class,()->onboarding.advance(M,"local"));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(N,TenantContext.getTenantId());assertSame(principal,UserContext.get());assertEquals(before,snapshot());onboarding.advance(M,"local");
    }
}
