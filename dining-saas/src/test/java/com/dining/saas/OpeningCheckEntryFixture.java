package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningCheckInput;
import com.dining.saas.module.merchant.dto.OpeningRehearsalInput;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

/**
 * T-RESUME-CHECK-20261111 shared fixture (no tests of its own). One self-created tenant, real HTTP and direct
 * service commands for the eight protocol-named CHECK/MATERIAL/Rehearsal entries. Cleanup deletes only rows of
 * the tenant this fixture inserted itself, and only after its own insert succeeded.
 */
abstract class OpeningCheckEntryFixture {
    static final long M=998486100L,A=M+1,S=M+2,T=M+3;
    static final String CHECK_SAVE="OpeningCheckService.save#CHECK_RUN",MATERIAL_SAVE="OpeningCheckService.save#MATERIAL_ADD";
    static final String CHECK_REQUEST="OpeningCheckService.request#CHECK_RUN",MATERIAL_REQUEST="OpeningCheckService.request#MATERIAL_ADD";
    static final String TRIAL_CREATE_SAVE="OpeningRehearsalService.save#TRIAL_CREATE",TRIAL_STEP_SAVE="OpeningRehearsalService.save#TRIAL_STEP";
    static final String TRIAL_CREATE_REQUEST="OpeningRehearsalService.request#TRIAL_CREATE",TRIAL_STEP_REQUEST="OpeningRehearsalService.request#TRIAL_STEP";
    static final List<String> ENTRIES=List.of(CHECK_SAVE,MATERIAL_SAVE,CHECK_REQUEST,MATERIAL_REQUEST,TRIAL_CREATE_SAVE,TRIAL_STEP_SAVE,TRIAL_CREATE_REQUEST,TRIAL_STEP_REQUEST);
    static final String UNTRUSTED="COV_ENVIRONMENT_UNTRUSTED";
    static final String CHECK_CLOSED="检查保存和材料记录暂未开放，请保留原申请",TRIAL_CLOSED="隔离演练新建与推进尚未开放，已保存记录可继续核对";
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate rest;
    @Autowired OpeningCheckService checks;@Autowired OpeningRehearsalService rehearsals;@Autowired OpeningSourceTx sources;
    @Autowired OpeningCoverageEntryGate gate;
    AutoCloseable launch;boolean owned;

    static Stream<String> entries(){return ENTRIES.stream();}
    static Stream<Arguments> wrongScopes(){return Stream.of("PROFILE","MENU").flatMap(scope->ENTRIES.stream().map(entry->Arguments.of(scope,entry)));}
    static boolean rehearsal(String entry){return entry.startsWith("OpeningRehearsalService.");}

    @BeforeEach void seed(){
        resetHooks();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_CHECK_ENTRY','CHECK entry gate',1)",M);owned=true;
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'CHECK entry A',1,0),(?,?,'CHECK entry B',1,0)",S,M,T,M);
        FixtureActors.admin(jdbc,M,A);
    }
    @AfterEach void clear(){
        resetHooks();closeLaunch();UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
            jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",M);
        jdbc.update("DELETE FROM merchant WHERE id=?",M);owned=false;
    }
    void resetHooks(){OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.CLOCK_SEQUENCE=null;OpeningWriterW1aTest.tracing=false;}
    void closeLaunch(){if(launch!=null){try{launch.close();}catch(Exception e){throw new AssertionError(e);}launch=null;}}
    /** All eight entries of this batch: four save entries as write+history, four request entries as history. */
    OpeningCheckSyntheticLaunch valid(){closeLaunch();var attached=OpeningCheckSyntheticLaunch.attach(gate,jdbc);launch=attached;return attached;}
    /** A live deployment of another writer family that does not carry any entry of this batch. */
    void attach(String scope){closeLaunch();launch=scope.equals("PROFILE")?OpeningProfileSyntheticLaunch.attach(gate,jdbc):OpeningMenuSyntheticLaunch.attach(gate,jdbc);}

    Map<String,String> snapshot(){
        var out=new TreeMap<String,String>();
        for(String table:jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id' ORDER BY table_name",String.class))
            out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());
        out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id=?",M).toString());return out;
    }
    static Set<String> changed(Map<String,String> before,Map<String,String> after){var names=new TreeSet<String>();before.forEach((k,v)->{if(!v.equals(after.get(k)))names.add(k);});return names;}
    int rows(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE merchant_id=?",Integer.class,M);}
    /** Any statement naming a receipt, check/material, source, rehearsal, coverage or audit table. */
    static boolean opening(String sql){
        String q=sql.toLowerCase(Locale.ROOT);
        return q.contains("opening_request")||q.contains("shop_opening_")||q.contains("opening_source_revision")||q.contains("shop_rehearsal")||q.contains("opening_coverage")||q.contains("admin_operation_log");
    }

    JsonNode vector(List<String> domains){return json.valueToTree(sources.read(M,S,domains,true));}
    ObjectNode checkBody(String key){
        var n=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","入口门验证").put("expectedProfileVersion","0");
        n.set("expectedSourceVersions",vector(OpeningCheckInput.ALL));return n;
    }
    ObjectNode materialBody(String key){
        var n=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","入口门验证").put("checkCode","APP_SUBJECT").put("reference","LOCAL-CHECK-ENTRY").putNull("note");
        n.set("expectedSourceVersions",vector(OpeningCheckInput.domains("APP_SUBJECT")));return n;
    }
    ObjectNode trialCreateBody(String key){
        var n=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","入口门验证").put("checkRunId","1").put("expectedProfileVersion","0").put("skuId","1").put("tableId","1").put("scenario","HAPPY_PATH");
        n.set("expectedSourceVersions",vector(OpeningRehearsalInput.DOMAINS));return n;
    }
    ObjectNode trialStepBody(String key){return json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","入口门验证").put("expectedVersion","1").put("action","SIMULATE_PAYMENT");}
    OpeningCheckInput input(String operation,String key){
        boolean check=operation.equals("CHECK_RUN");
        return new OpeningCheckInput(operation,key,"入口门验证",check?0L:null,check?null:"APP_SUBJECT",check?null:"LOCAL-CHECK-ENTRY",null,
                sources.read(M,S,check?OpeningCheckInput.ALL:OpeningCheckInput.domains("APP_SUBJECT"),true));
    }
    OpeningRehearsalInput trial(boolean create,String key){
        return OpeningRehearsalInput.parse((create?trialCreateBody(key):trialStepBody(key)).toString(),create?"TRIAL_CREATE":"TRIAL_STEP",create?null:"TRIAL-1",null);
    }
    JsonNode call(HttpMethod method,String suffix,Object body){
        var headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);headers.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0));
        return rest.exchange(java.net.URI.create(rest.getRootUri()+"/admin/shop/"+S+"/opening"+suffix),method,new HttpEntity<>(body,headers),JsonNode.class).getBody();
    }
    JsonNode ok(JsonNode response){assertNotNull(response);assertEquals(0,response.path("code").asInt(-1),response.toString());return response.path("data");}
    /** Inputs are built before the returned command runs, so observed SQL belongs to the entry alone. */
    Supplier<JsonNode> request(String entry,String key){
        return switch(entry){
            case CHECK_SAVE->{var body=checkBody(key);yield ()->call(HttpMethod.POST,"/checks",body);}
            case MATERIAL_SAVE->{var body=materialBody(key);yield ()->call(HttpMethod.POST,"/materials",body);}
            case CHECK_REQUEST->()->call(HttpMethod.GET,"/requests/CHECK_RUN/"+key,null);
            case MATERIAL_REQUEST->()->call(HttpMethod.GET,"/requests/MATERIAL_ADD/"+key,null);
            case TRIAL_CREATE_SAVE->{var body=trialCreateBody(key);yield ()->call(HttpMethod.POST,"/rehearsals",body);}
            case TRIAL_STEP_SAVE->{var body=trialStepBody(key);yield ()->call(HttpMethod.POST,"/rehearsals/TRIAL-1/steps",body);}
            case TRIAL_CREATE_REQUEST->()->call(HttpMethod.GET,"/requests/TRIAL_CREATE/"+key,null);
            case TRIAL_STEP_REQUEST->()->call(HttpMethod.GET,"/requests/TRIAL_STEP/"+key,null);
            default->throw new AssertionError(entry);
        };
    }
    Runnable direct(String entry,String key){
        return switch(entry){
            case CHECK_SAVE->{var in=input("CHECK_RUN",key);yield ()->checks.save(S,in);}
            case MATERIAL_SAVE->{var in=input("MATERIAL_ADD",key);yield ()->checks.save(S,in);}
            case CHECK_REQUEST->()->checks.request(S,"CHECK_RUN",key);
            case MATERIAL_REQUEST->()->checks.request(S,"MATERIAL_ADD",key);
            case TRIAL_CREATE_SAVE->{var in=trial(true,key);yield ()->rehearsals.save(S,in);}
            case TRIAL_STEP_SAVE->{var in=trial(false,key);yield ()->rehearsals.save(S,in);}
            case TRIAL_CREATE_REQUEST->()->rehearsals.request(S,"TRIAL_CREATE",key);
            case TRIAL_STEP_REQUEST->()->rehearsals.request(S,"TRIAL_STEP",key);
            default->throw new AssertionError(entry);
        };
    }
    void untrusted(JsonNode response){assertNotNull(response);assertEquals(3013,response.path("code").asInt(-1),response.toString());assertEquals(UNTRUSTED,response.path("msg").asText(),response.toString());}
    void untrusted(Runnable work){var error=assertThrows(BizException.class,work::run);assertEquals(3013,error.getCode(),error.getMessage());assertEquals(UNTRUSTED,error.getMessage());}
    void code(int expected,Runnable work){var error=assertThrows(BizException.class,work::run);assertEquals(expected,error.getCode(),error.getMessage());}
    void refused(int expected,String message,Runnable work){var error=assertThrows(BizException.class,work::run);assertEquals(expected,error.getCode(),error.getMessage());assertEquals(message,error.getMessage());}
    void refused(int expected,String message,JsonNode response){assertNotNull(response);assertEquals(expected,response.path("code").asInt(-1),response.toString());assertEquals(message,response.path("msg").asText(),response.toString());}
    CurrentUser copy(CurrentUser original){
        var replacement=new CurrentUser();replacement.setUserId(original.getUserId());replacement.setMerchantId(original.getMerchantId());
        replacement.setTokenType(original.getTokenType());replacement.setTokenVersion(original.getTokenVersion());replacement.setSuperAdmin(original.isSuperAdmin());
        replacement.setPermissions(original.getPermissions());replacement.setShopScope(original.getShopScope());replacement.setAppid(original.getAppid());replacement.setMemberId(original.getMemberId());
        return replacement;
    }
}
