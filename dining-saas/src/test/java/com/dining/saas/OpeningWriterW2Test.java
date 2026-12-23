package com.dining.saas;

import com.dining.saas.module.platform.service.*;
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
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** SERVICE: platform HTTP writes, source tail, whole-tenant rollback, unchanged historical domains. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
abstract class OpeningWriterW2Fixture {
    static final long M=998484100,N=M+100,P=M+10,R=M+20;
    static final String NAME="LOCAL_OPENING_W2_NEW";
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate creationGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch creationLaunch;
    boolean useSyntheticCreationLaunch(){return true;}
    @org.springframework.beans.factory.annotation.Value("${dining.opening.writer-w1b-enabled:false}") boolean b;
    @org.springframework.beans.factory.annotation.Value("${dining.opening.writer-w1c-enabled:false}") boolean c;
    final Set<Long> attemptedTenants=java.util.concurrent.ConcurrentHashMap.newKeySet();
    void captureNewTenant(){Long id=TenantContext.peekTenantId();if(id!=null&&id!=M&&id!=N)attemptedTenants.add(id);}
    void assertTenantAbsent(long id){assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Long.class,id));for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE merchant_id=?",Long.class,id),table);}
    @BeforeEach void setup(){
        attemptedTenants.clear();
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.CLOCK_SEQUENCE=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id IN (?,?) OR name=?",Integer.class,M,N,NAME));
        for(long id:List.of(M,N)){
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,2)",id,"W2_"+id,"W2本地商户"+id);FixtureActors.admin(jdbc,id,id+1);
            jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id) VALUES(?,0,NULL)",id);
            jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat',?,'LOCAL',X'01',X'01','LOCAL',?,1)",id+2,id,"wxw2pay"+id,"W2-NOTIFY-"+id);
            jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,X'01',1)",id+3,id,"wxw2mini"+id);
            jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'SERVICE',7,NOW(3)),(?,'TENANT',?,'STAFF',9,NOW(3))",id,id,id,id);
        }
        jdbc.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,'w2-platform','not-used',1)",P);
        jdbc.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,'TEST_W2_PLATFORM','本地平台角色',1)",R);
        jdbc.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",R+1,P,R);UserContext.clear();TenantContext.clear();
        if(useSyntheticCreationLaunch())creationLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(creationGate,jdbc);
    }
    List<Long> tenants(){var ids=new ArrayList<>(jdbc.queryForList("SELECT id FROM merchant WHERE name=?",Long.class,NAME));ids.addAll(List.of(M,N));ids.addAll(attemptedTenants);return ids.stream().distinct().toList();}
    @AfterEach void cleanup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.CLOCK_SEQUENCE=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();
        if(creationLaunch!=null){creationLaunch.close();creationLaunch=null;}
        for(long id:tenants()){for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",id);jdbc.update("DELETE FROM merchant WHERE id=?",id);FixtureEntitlements.cleanup(jdbc,id);}
        jdbc.update("DELETE FROM platform_operation_log WHERE user_id=?",P);jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",P);jdbc.update("DELETE FROM platform_role_permission WHERE role_id=?",R);jdbc.update("DELETE FROM platform_role WHERE id=?",R);jdbc.update("DELETE FROM platform_user WHERE id=?",P);
    }
    JsonNode call(HttpMethod method,String path,Object body){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(P,TokenType.PLATFORM,null,true,Set.of(),false,0,0));return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    void prepare(String op){
        if(op.equals("OPEN")){jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,1,'普通会员',0,100,100,1)",M+40,M);jdbc.update("UPDATE merchant_miniapp SET deployed_version='local-w2' WHERE merchant_id=?",M);}
        if(op.equals("DISABLE"))jdbc.update("UPDATE merchant SET status=1 WHERE id=?",M);
        if(op.equals("ENABLE"))jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
    }
    JsonNode send(String op){return switch(op){
        case "ONBOARD"->call(HttpMethod.POST,"/platform/merchant/onboard",Map.of("name",NAME,"contractMode","DRAFT_ONLY","adminUsername","owner","adminPassword","Local-W2-test-password"));
        case "INIT","OPEN"->call(HttpMethod.POST,"/platform/onboarding/"+M+"/advance",null);
        case "REJECT"->call(HttpMethod.POST,"/platform/onboarding/"+M+"/reject",Map.of("reason","本地拒绝验证"));
        case "DISABLE"->call(HttpMethod.POST,"/platform/merchant/"+M+"/disable",Map.of("reason","本地停用验证"));
        default->call(HttpMethod.POST,"/platform/merchant/"+M+"/enable",null);
    };}
    JsonNode ok(JsonNode r){assertNotNull(r);assertEquals(0,r.path("code").asInt(-1),r.toString());return r.path("data");}
    List<Map<String,Object>> sources(long tenant){return jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=? ORDER BY scope_type,scope_id,domain",tenant);}
    Map<String,String> snapshot(){var ids=tenants();String params=String.join(",",Collections.nCopies(ids.size(),"?"));var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id IN ("+params+")",ids.toArray()).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id IN ("+params+") ORDER BY id",ids.toArray()).toString());out.put("platform_log",jdbc.queryForList("SELECT * FROM platform_operation_log WHERE user_id=? ORDER BY id",P).toString());return out;}
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
abstract class OpeningWriterW2Cases extends OpeningWriterW2Fixture {
    @ParameterizedTest @ValueSource(strings={"ONBOARD","INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void successfulPlatformWriteAdvancesOnlyServiceAndEndsSqlWithSource(String op){
        prepare(op);var other=sources(N);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;var result=ok(send(op));OpeningWriterW1aTest.tracing=false;
        long tenant=op.equals("ONBOARD")?result.path("id").asLong():M;assertTrue(tenant>0);
        var expected=new ArrayList<Map<String,Object>>();expected.add(Map.of("scope_type","TENANT","scope_id",tenant,"domain","SERVICE","revision",op.equals("ONBOARD")?1L:8L));if(tenant==M)expected.add(Map.of("scope_type","TENANT","scope_id",M,"domain","STAFF","revision",b&&op.equals("INIT")?10L:9L));else if(b)expected.add(Map.of("scope_type","TENANT","scope_id",tenant,"domain","STAFF","revision",1L));
        assertEquals(expected,sources(tenant));assertEquals(other,sources(N));
        int first=-1;for(int i=0;i<OpeningWriterW1aTest.SQL.size();i++)if(OpeningWriterW1aTest.SQL.get(i).contains("opening_source_revision")&&OpeningWriterW1aTest.SQL.get(i).contains(" FOR ")){first=i;break;}assertTrue(first>=0);for(String q:OpeningWriterW1aTest.SQL.subList(first,OpeningWriterW1aTest.SQL.size()))assertTrue(q.contains("opening_source_revision"),q);
    }
    @ParameterizedTest @ValueSource(strings={"ONBOARD","INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void actualServiceSourceFailureRollsBackAllRowsAndNewAttemptSucceeds(String op){
        prepare(op);var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith((op.equals("ONBOARD")?"INSERT INTO":"UPDATE")+" opening_source_revision")&&hit.compareAndSet(false,true)){if(op.equals("ONBOARD"))captureNewTenant();throw new IllegalStateException("W2_ACTUAL_SOURCE_FAILURE");}};
        assertNotEquals(0,send(op).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());if(op.equals("ONBOARD")){assertEquals(1,attemptedTenants.size());attemptedTenants.forEach(this::assertTenantAbsent);}ok(send(op));
    }
    @ParameterizedTest @ValueSource(strings={"INIT","OPEN","DISABLE","ENABLE","REJECT"})
    void missingServiceInsertFailureRollsBackBeforeFirstRevision(String op){
        prepare(op);jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",M);
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("W2_MISSING_SOURCE_FAILURE");};
        assertNotEquals(0,send(op).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(send(op));
        assertEquals(1L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,M));
    }
    @Test void basicEditIsNotAServiceWrite(){var before=sources(M);ok(call(HttpMethod.PUT,"/platform/merchant/"+M,Map.of("name","仅改资料")));assertEquals(before,sources(M));}
}

class OpeningWriterW2Test extends OpeningWriterW2Cases {}
