package com.dining.saas;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import com.dining.saas.common.BizException;
import com.dining.saas.module.table.entity.*;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch;
import com.dining.saas.module.table.service.TableConfigService;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import java.time.Instant;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class OpeningTableEntryGateTest extends OpeningWriterW1cFixture {
    @Override boolean installTableLaunch(){return false;}
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void missingLaunchRejectsBeforeFirstTableMutation(String command){
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=send(command);OpeningWriterW1aTest.tracing=false;
        assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()),
                ()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),OpeningWriterW1aTest.SQL.toString()));
    }
}

/**
 * T-RESUME-LEGW2-20261112 batch LEGW2-2 (family-2 LegacyTableEntryGate 55F+1E whole-case replacement).
 *
 * Independent legacy class (no tracked base): all five writer flags off. The entry fixture keeps the
 * former installTableLaunch=false shape, i.e. no local launch session is installed at class level, so
 * every command without an explicit freshLaunch() meets the production contract of
 * OpeningCoverageEntryGate.requireDeployment: check(no session) -> BizException 3013
 * COV_ENVIRONMENT_UNTRUSTED. The 22 green instances of the former label are re-homed verbatim (R2
 * zero-change guard): they are exactly the "no launch / no session rejects" legacy-form validation.
 * Cases needing a committed business write call freshLaunch() (TrackedTableEntryBoundary dispatch
 * precedent: enabled ? attach : attachLegacy -> attachLegacy here), which installs the synthetic
 * session so the five table entries reach their legacy write path: OpeningTableWriterTx with
 * enabled=false runs PROPAGATION_REQUIRED/READ_COMMITTED joining the caller, skips the whole
 * expectation/verify/source tail (no 3013 verify segment, no opening_source_revision INSERT, no
 * audit re-verification, no merchant FOR UPDATE on parent/area/target), while entry gate checks,
 * invocation identity (2001), parent re-check (3013), cross-shop area policy (2003), the nested
 * owner poison (OpeningWriterOwners) and the final commit guard stay in force for both modes.
 *
 * Replacement accounting (task book resume-legw2-20261112.md §2/§6 batch LEGW2-2, bucket ruling
 * 30 gate + 5 check-gate + 20 hook/lock per legacy QA A-6): the 55 red instances are replaced 1:1
 * by 20 redesigned legacy-semantic methods (55 instances). Tracked-only sub-faces are cut out with
 * named green coverage pointers to OpeningWriterW1cTest (tracked, 72/72 green, frozen evidence
 * opening-cov02b-check-final-w1bc001). AD-LEGW22-001 (G8) is the one polarity-flip case, ruled by
 * stack reading (execute():104 caller-transaction check is enabled-only) with the twin-pointer
 * pair (tracked green twin + live rerun) per AD-LEGW21-002.
 */
/** Shared fixture only; mode-specific tests are declared by concrete suites below. */
abstract class OpeningTableEntryFixture {
    static final long M=998485100,A=M+1,S=M+2,T=M+3,D=M+10,AREA=M+20;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired TableConfigService config;@Autowired TableService tables;
    @Autowired com.dining.saas.module.merchant.service.OpeningTableWriterTx writer;
    @Autowired com.dining.saas.module.merchant.service.OpeningSourceTx sources;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate tableGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch tableLaunch;
    boolean owned;
    boolean expectedTracked(){return false;}
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(expectedTracked(),writer.enabled());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_OPENING_W1C','W1c合成商户',1)",M);owned=true;
        FixtureActors.admin(jdbc,M,A);
        for(long shop:List.of(S,T))jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,0)",shop,M,"W1c店"+shop);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'大厅',0,1)",AREA,M,S);
        // seats start at 6 so the UPDATE command (seats=4) has an observable committed effect on the legacy path
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,'A01',6,'W1C-LOCAL-TOKEN',0)",D,M,S,AREA);
        UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanup(){
        closeLaunch();
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",M);
        FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=?",M);owned=false;
    }
    JsonNode call(HttpMethod method,String path,Object body){var headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);headers.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0));return http.exchange(path,method,new HttpEntity<>(body,headers),JsonNode.class).getBody();}
    JsonNode send(String op){return switch(op){
        case "AREA"->call(HttpMethod.POST,"/admin/table-area",Map.of("shopId",S,"name","包间"));
        case "CREATE"->call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA,"tableNo","A02","seats",6));
        case "UPDATE"->call(HttpMethod.PUT,"/admin/table/"+D,Map.of("tableNo","A01","seats",4));
        case "DELETE"->call(HttpMethod.DELETE,"/admin/table/"+D,null);
        default->call(HttpMethod.POST,"/admin/table/"+D+"/qrcode",null);
    };}
    JsonNode ok(JsonNode value){assertNotNull(value);assertEquals(0,value.path("code").asInt(-1),value.toString());return value.path("data");}
    Map<String,String> snapshot(){var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id=?",M).toString());return out;}
    void sourceAbsent(){assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));}
    int audits(){return jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=?",Integer.class,M);}
    void closeLaunch(){if(tableLaunch!=null){tableLaunch.close();tableLaunch=null;}}
    void freshLaunch(){closeLaunch();tableLaunch=writer.enabled()?com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(tableGate,jdbc):com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableGate,jdbc);}
    void prepareOpening(){FixtureEntitlements.active(jdbc,M);for(long shop:List.of(S,T))FixtureShopOpening.opened(jdbc,manager,M,shop,shop+50);UserContext.clear();TenantContext.clear();}
    com.fasterxml.jackson.databind.node.ObjectNode checkBody(long shop,String key){var view=ok(call(HttpMethod.GET,"/admin/shop/"+shop+"/opening",null));return json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","桌台来源检查").put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());}
    /** Legacy committed-effect per command. UPDATE body seats=4 vs fixture seats=6 gives the observable row change. */
    void verifyEffect(String op){switch(op){
        case "AREA"->assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM table_area WHERE merchant_id=? AND shop_id=?",Integer.class,M,S));
        case "CREATE"->assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE merchant_id=? AND shop_id=?",Integer.class,M,S));
        case "UPDATE"->assertEquals(4,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
        case "DELETE"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE id=?",Integer.class,D));
        default->{assertNotEquals("W1C-LOCAL-TOKEN",jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='qrcode_reset'",Integer.class,M));}
    }}
    void assertNoSourceSql(){OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")),OpeningWriterW1aTest.SQL.toString());}

}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningLegacyTableEntryGateTest extends OpeningTableEntryFixture {
    // ---- R2 green face: 22 instances re-homed verbatim (zero-change guard). ----

    /** Former OpeningTableEntryGateTest own case: no launch -> 3013 before any DML (class-level fixture keeps this shape). */
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void missingLaunchRejectsBeforeFirstTableMutation(String command){
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=send(command);OpeningWriterW1aTest.tracing=false;
        assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),()->assertEquals(before,snapshot()),
                ()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),OpeningWriterW1aTest.SQL.toString()));
    }

    // ---- Batch LEGW2-2 replacement core: 20 legacy-semantic methods covering the 55 red instances 1:1. ----

    /** G1 <- eachRealWriterAdvancesOnlyItsShopAndHasNoBusinessSqlAfterSource(5) [COV gate bucket]. Old faces: op ok + source(1) + no business SQL after source tail.
     *  Legacy contract: op ok + committed business effect + source row never written + no source SQL at all (stronger than tail order). */
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void legacyWritersCommitBusinessEffectWithoutAnySourceRow(String op){
        var before=snapshot();freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ok(send(op));OpeningWriterW1aTest.tracing=false;
        verifyEffect(op);assertNotEquals(before,snapshot());sourceAbsent();assertNoSourceSql();
    }

    /** G2 <- sameValueAndFreshResetEachAdvance(2) [COV gate bucket]. Old: two oks + source 1->2. New: two oks + terminal effect + no source. */
    @ParameterizedTest @ValueSource(strings={"UPDATE","RESET"}) void repeatedSameValueCommandsCommitWithoutSourceAdvancement(String op){
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ok(send(op));ok(send(op));OpeningWriterW1aTest.tracing=false;
        if(op.equals("UPDATE"))verifyEffect("UPDATE");
        else{assertNotEquals("W1C-LOCAL-TOKEN",jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND action='qrcode_reset'",Integer.class,M));}
        sourceAbsent();assertNoSourceSql();
    }

    /** G3 <- oldAreaInAnotherShopCanBeRepairedRemovedOrReset(3) [COV gate bucket]. Old: repair/remove/reset ok + source(1).
     *  New: same fixture, same command chain, committed effect (UPDATE re-parented area verbatim), source never written. */
    @ParameterizedTest @ValueSource(strings={"UPDATE","DELETE","RESET"})
    void oldAreaInAnotherShopRepairRemoveOrResetCommitsLegacy(String op){
        jdbc.update("UPDATE table_area SET shop_id=? WHERE id=?",T,AREA);
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        if(op.equals("UPDATE")){
            jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'正确区域',0,1)",AREA+1,M,S);
            ok(call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA+1)));
            assertEquals(AREA+1,jdbc.queryForObject("SELECT area_id FROM dining_table WHERE id=?",Long.class,D));
        }else ok(send(op));
        OpeningWriterW1aTest.tracing=false;
        if(op.equals("DELETE"))verifyEffect("DELETE");
        if(op.equals("RESET"))verifyEffect("RESET");
        sourceAbsent();assertNoSourceSql();
    }

    /** G4 <- brokenOldAreaDoesNotBlockAnOtherwiseLegitimateRepairOrRemoval(3) [COV gate bucket]. Old: dangling area_id, repair/remove/reset ok + source(1).
     *  New: same dangling fixture, same chain, committed effect verbatim, source never written. */
    @ParameterizedTest @ValueSource(strings={"UPDATE","DELETE","RESET"})
    void brokenOldAreaDoesNotBlockLegacyRepairOrRemoval(String op){
        jdbc.update("UPDATE dining_table SET area_id=? WHERE id=?",M+999,D);
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        JsonNode response=op.equals("UPDATE")?call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA)):send(op);
        OpeningWriterW1aTest.tracing=false;
        ok(response);if(op.equals("UPDATE"))assertEquals(AREA,jdbc.queryForObject("SELECT area_id FROM dining_table WHERE id=?",Long.class,D));else verifyEffect(op);
        sourceAbsent();assertNoSourceSql();
    }

    /** G5 <- resetAuditEncodesAllowedTableNumbersWithoutChangingTheirMeaning(3) [COV gate bucket]. Old: PUT special tableNo + RESET ok + audit JSON verbatim + source(2).
     *  New: same chain on legacy commit; result.tableNo and audit before/after JSON assertions verbatim; two writes commit, source never written. */
    @ParameterizedTest @ValueSource(strings={"A\\n","A\"01","A\t01"}) void resetAuditEncodesAllowedTableNumbersOnLegacyCommit(String tableNo)throws Exception{
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ok(call(HttpMethod.PUT,"/admin/table/"+D,Map.of("tableNo",tableNo)));
        var result=ok(send("RESET"));OpeningWriterW1aTest.tracing=false;
        assertEquals(tableNo,result.path("tableNo").asText());
        var audit=jdbc.queryForMap("SELECT before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND action='qrcode_reset'",M);
        assertEquals(tableNo,json.readTree((String)audit.get("before_json")).path("tableNo").asText());assertEquals(tableNo,json.readTree((String)audit.get("after_json")).path("tableNo").asText());assertEquals("***",json.readTree((String)audit.get("after_json")).path("qrToken").asText());
        assertNotEquals("W1C-LOCAL-TOKEN",jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));
        sourceAbsent();assertNoSourceSql();
    }

    /** G6 <- unplannedConfigurationOrAuthorityDriftRollsBack(7) [COV gate bucket]. Old: writer callback drift -> tracked expectation reject + tail ok + source(1).
     *  CUT (tracked-only): the expectation/verify drift rejection itself -> green pointer OpeningWriterW1cTest#unplannedConfigurationOrAuthorityDriftRollsBack.
     *  Legacy contract per drift: parent re-check (3013) and authorization re-verify (2001) stay in force for both modes (rejected + rolled back, same codes);
     *  the other five drifts commit without any source re-verification, drift rows observable, input copy never mutated (request-copy face verbatim). */
    @ParameterizedTest @ValueSource(strings={"target-status","target-session","other-seats","area","parent","permission","request-copy"})
    void legacyCommitAfterUnplannedDriftWithoutSourceReverify(String mode){
        FixtureActors.admin(jdbc,M,A);jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'A02',4,'W1C-OTHER-TOKEN',0)",D+1,M,S);
        var before=snapshot();var input=new DiningTable();input.setSeats(5);freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        if(mode.equals("parent")||mode.equals("permission")){
            assertThrows(RuntimeException.class,()->writer.update(D,input,copy->{
                jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);
                switch(mode){case "parent"->jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M+999,S);default->jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);}
            }));
            OpeningWriterW1aTest.tracing=false;
            assertEquals(before,snapshot());
            ok(send("UPDATE"));verifyEffect("UPDATE");
        }else{
            writer.update(D,input,copy->{
                jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);
                switch(mode){
                    case "target-status"->jdbc.update("UPDATE dining_table SET status=1 WHERE id=?",D);
                    case "target-session"->jdbc.update("UPDATE dining_table SET session_id=? WHERE id=?",M+100,D);
                    case "other-seats"->jdbc.update("UPDATE dining_table SET seats=9 WHERE id=?",D+1);
                    case "area"->jdbc.update("UPDATE table_area SET name='unplanned' WHERE id=?",AREA);
                    default->{copy.setSeats(9);jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);}
                }
            });
            OpeningWriterW1aTest.tracing=false;
            switch(mode){
                case "target-status"->{assertEquals(5,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));assertEquals(1,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,D));}
                case "target-session"->assertEquals(M+100,((Number)jdbc.queryForObject("SELECT session_id FROM dining_table WHERE id=?",Long.class,D)).longValue());
                case "other-seats"->{assertEquals(9,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D+1));assertEquals(5,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));}
                case "area"->assertEquals("unplanned",jdbc.queryForObject("SELECT name FROM table_area WHERE id=?",String.class,AREA));
                default->{assertEquals(9,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));assertEquals(5,input.getSeats());}
            }
            assertNotEquals(before,snapshot());
        }
        sourceAbsent();assertNoSourceSql();
    }

    /** G7 <- measureFullShopProjectionWithoutTruncation(2) [COV gate bucket]. Old: 100/1000 tables, RESET ok, projection equality, capacity print, source(1).
     *  New: same scale fixture and projection equality verbatim on legacy commit; capacity print re-labelled for the legacy boundary; source never written. */
    @ParameterizedTest @ValueSource(ints={100,1000}) void measureFullShopProjectionWithoutTruncationOnLegacyCommit(int count)throws Exception{
        var ids=new ArrayList<Long>();for(int i=0;i<count;i++)ids.add(M+10000+i);jdbc.batchUpdate("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,?,4,?,0)",ids,250,(ps,id)->{ps.setLong(1,id);ps.setLong(2,M);ps.setLong(3,S);ps.setLong(4,AREA);ps.setString(5,"CAP-"+id);ps.setString(6,"W1CCAP-"+id);});
        var initial=jdbc.queryForList("SELECT id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status,session_id FROM dining_table WHERE merchant_id=? AND id<>? ORDER BY id",M,D);long bytes=json.writeValueAsBytes(initial).length;
        var statements=new AtomicLong();OpeningWriterW1aTest.afterSql=q->statements.incrementAndGet();
        freshLaunch();long start=System.nanoTime();ok(send("RESET"));long elapsed=System.nanoTime()-start;OpeningWriterW1aTest.afterSql=null;
        assertEquals(initial,jdbc.queryForList("SELECT id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status,session_id FROM dining_table WHERE merchant_id=? AND id<>? ORDER BY id",M,D));
        System.out.println("LEGW22_CAPACITY "+json.writeValueAsString(Map.of("tables",count+1,"projectionBytes",bytes,"sqlStatements",statements.get(),"wallMs",elapsed/1_000_000.0,"boundary","local serial HTTP measurement on the legacy commit path; not production SLA")));
        verifyEffect("RESET");sourceAbsent();
    }

    /** G8 <- actualCallerTransactionIsRejectedBeforeAnyTableMutation(1) [COV gate bucket]. AD-LEGW22-001 polarity flip, ruled by stack reading:
     *  execute():104 "Table writer must own its transaction" is enabled-only, and the legacy template is PROPAGATION_REQUIRED, so a caller
     *  RC transaction is JOINED and committed (W1cLegacyTest same-connection precedent). Twin-pointer pair: tracked green twin
     *  actualCallerTransactionIsRejectedBeforeAnyTableMutation@OpeningWriterW1cTest + live rerun of this batch. */
    @Test void callerTransactionJoinsLegacyTableCommandAndCommits(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var outer=new TransactionTemplate(manager);outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var hits=new AtomicInteger();var connection=new AtomicLong();
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE dining_table")||sql.startsWith("INSERT INTO admin_operation_log")){long c=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);if(connection.get()==0)connection.set(c);else assertEquals(connection.get(),c);hits.incrementAndGet();}};
        var result=outer.execute(t->tables.resetQrCode(D));
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertNotNull(result);assertNotEquals("W1C-LOCAL-TOKEN",result.qrToken());assertTrue(hits.get()>0);
        assertNotEquals(before,snapshot());verifyEffect("RESET");sourceAbsent();assertNoSourceSql();
    }

    /** G9 <- normalOccupancyOnAnotherTableDoesNotInvalidateAConfigurationWrite(1) [COV gate bucket, the 1E deployment-gate dead case:
     *  BizException COV_ENVIRONMENT_UNTRUSTED from OpeningCoverageEntryGate.requireDeployment bubbled out of the direct writer.update call].
     *  New: same direct writer.update with an installed launch commits; D seats=5 and D+1 occupancy=2 assertions verbatim; source never written. */
    @Test void occupancyChangeOnAnotherTableDoesNotBlockLegacyConfigurationWrite(){
        FixtureActors.admin(jdbc,M,A);jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'A02',4,'W1C-OTHER-TOKEN',0)",D+1,M,S);
        var before=snapshot();var input=new DiningTable();input.setSeats(5);freshLaunch();
        writer.update(D,input,copy->{jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);jdbc.update("UPDATE dining_table SET status=2,session_id=? WHERE id=?",M+100,D+1);});
        assertEquals(5,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));assertEquals(2,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,D+1));
        assertNotEquals(before,snapshot());sourceAbsent();
    }

    /** G10 <- nullNestedInputCannotBeSwallowedBeforeTheOwnerGuard(3) [COV gate bucket]. Old: swallowed null helper misuse poisons the retained owner.
     *  The nested-entry poison (OpeningWriterOwners.entry + OpeningTableWriterTx bind) is mode-independent, so the reject face is kept 1:1;
     *  the tail ok(send UPDATE) needs the launch to reach the legacy commit. */
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE"})
    void nullNestedInputCannotBeSwallowedBeforeTheLegacyOwnerGuard(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();freshLaunch();
        assertThrows(RuntimeException.class,()->writer.update(D,new DiningTable(),ignored->{
            try{switch(op){case "AREA"->writer.createArea(null,a->null);case "CREATE"->writer.createTable(null,t->null);default->writer.update(D,null,t->{});}}catch(RuntimeException expected){}
        }));
        assertEquals(before,snapshot());ok(send("UPDATE"));verifyEffect("UPDATE");sourceAbsent();
    }

    /** G11 <- onlyTargetTableHistoryInvalidatesAndOriginalReceiptsRemainUnchanged(5) [check-gate bucket]. Old: opened stores, receipt idempotency,
     *  SOURCE_CHANGED invalidation, stale 3014, historical rows byte-equal.
     *  CUT (tracked-only, needs the check store on): invalidation propagation / receipt idempotency / stale 3014 -> green pointer
     *  OpeningWriterW1cTest#onlyTargetTableHistoryInvalidatesAndOriginalReceiptsRemainUnchanged.
 *  New: with the launch installed (the current production check service runs its deployment gate
 *  before the enabled/closed branch, so the closed-store 3013 is only reachable behind a live
 *  session), opening views stay readable, check save is rejected with the verbatim closed-store
 *  3013 message, check_run stays empty, the legacy table write commits with its effect, and the
 *  four historical tables stay byte-equal. */
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"}) void openingCheckSaveClosedAndLegacyTableWriteUnaffected(String operation){
        prepareOpening();freshLaunch();
        var requests=new HashMap<Long,JsonNode>();
        for(long shop:List.of(S,T)){var body=checkBody(shop,"w1c-history-"+shop);requests.put(shop,body);ok(call(HttpMethod.GET,"/admin/shop/"+shop+"/opening",null));}
        var historical=new TreeMap<String,String>();for(String table:List.of("shop_opening_profile","shop_opening_check_run","shop_opening_material","opening_request"))historical.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id=? ORDER BY id",M).toString());
        for(long shop:List.of(S,T)){var denied=call(HttpMethod.POST,"/admin/shop/"+shop+"/opening/checks",requests.get(shop));
            assertEquals(3013,denied.path("code").asInt(),denied.toString());assertEquals("检查保存和材料记录暂未开放，请保留原申请",denied.path("msg").asText());}
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=?",Integer.class,M));
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ok(send(operation));OpeningWriterW1aTest.tracing=false;
        verifyEffect(operation);
        for(var e:historical.entrySet())assertEquals(e.getValue(),jdbc.queryForList("SELECT * FROM "+e.getKey()+" WHERE merchant_id=? ORDER BY id",M).toString(),e.getKey());
        sourceAbsent();assertNoSourceSql();
    }

    /** G12 <- actualSourceFailureRollsBackEveryBusinessRowAndNewAttemptWorks(5) [hook bucket]. CUT (tracked-only): source-INSERT failure rollback ->
     *  green pointer OpeningWriterW1cTest#actualSourceFailureRollsBackEveryBusinessRowAndNewAttemptWorks.
     *  Legacy contract (contract反面): the source INSERT hook never fires on any of the five commands; effect committed; no source SQL. */
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void legacyWritePathProducesNoSourceInsertHook(String op){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision"))hit.set(true);};
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ok(send(op));
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertFalse(hit.get(),"legacy write path must not produce any source INSERT");verifyEffect(op);assertNotEquals(before,snapshot());
        sourceAbsent();assertNoSourceSql();
    }

    /** G13 <- actualResetAuditMustSurviveWithItsAuthorizedTargetAndActor(3) [hook bucket]. Old: audit-row tamper -> tracked verifyResetAudit reject.
     *  CUT (tracked-only): the audit re-verification -> green pointer OpeningWriterW1cTest#actualResetAuditMustSurviveWithItsAuthorizedTargetAndActor.
     *  Legacy contract: same hook, same three tampers 1:1 commit unverified, tamper rows observable (documented difference); the command's own effect lands. */
    @ParameterizedTest @ValueSource(strings={"delete","target","actor"})
    void resetAuditIntegrityNotReverifiedOnLegacyCommit(String corruption){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            switch(corruption){case "delete"->jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id=?",M);case "target"->jdbc.update("UPDATE admin_operation_log SET target_id=? WHERE merchant_id=?",D+1,M);default->jdbc.update("UPDATE admin_operation_log SET user_id=? WHERE merchant_id=?",A+1,M);}
        }};
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=send("RESET");
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());ok(result);
        assertNotEquals("W1C-LOCAL-TOKEN",jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));
        switch(corruption){
            case "delete"->assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=?",Integer.class,M));
            case "target"->assertEquals(D+1,((Number)jdbc.queryForObject("SELECT target_id FROM admin_operation_log WHERE merchant_id=? AND action='qrcode_reset'",Long.class,M)).longValue());
            default->assertEquals(A+1,((Number)jdbc.queryForObject("SELECT user_id FROM admin_operation_log WHERE merchant_id=? AND action='qrcode_reset'",Long.class,M)).longValue());
        }
        assertNotEquals(before,snapshot());sourceAbsent();assertNoSourceSql();
    }

    /** G14 <- mutationAfterActualSourceWriteCannotCommit(3) [hook bucket]. Old: tenant/identity/nested pollution at the source INSERT point -> reject + rollback.
     *  CUT (tracked-only): the source-point reject window -> green pointer OpeningWriterW1cTest#mutationAfterActualSourceWriteCannotCommit.
     *  Same business face (identity must hold to the end): tamper point moved to the audit INSERT (the last business DML of the legacy reset path,
     *  TableService.resetQrCodeWork statement order). tenant/identity -> invocation 2001; swallowed nested reset -> owner poison reject; rollback + retry ok. */
    @ParameterizedTest @ValueSource(strings={"tenant","identity","nested"}) void mutationAfterActualAuditSqlCannotCommitLegacyCommand(String kind){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            try{switch(kind){case "tenant"->TenantContext.setTenantId(M+999);case "identity"->UserContext.clear();default->writer.reset(D,t->null);}}catch(RuntimeException ignored){}
        }};
        freshLaunch();
        var result=send("RESET");
        OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertNotEquals(0,result.path("code").asInt());assertEquals(before,snapshot());
        ok(send("RESET"));verifyEffect("RESET");sourceAbsent();
    }

    /** G15 <- actualRevocationAndTableWriteSerializeInBothDirections(2) [hook/lock bucket]. Old: merchant-row mutex both directions
     *  (writer-first ok + source/audit counts; revoke-first 2001; lock-waiter proof on the write side).
     *  CUT (tracked-only): the merchant-row mutex itself — the legacy table path takes no merchant FOR UPDATE (lock() is enabled-only,
     *  the service layer adds none), so the waiter face cannot exist -> green pointer OpeningWriterW1cTest#actualRevocationAndTableWriteSerializeInBothDirections.
     *  Kept 1:1: revoke-first -> HTTP 2001 with empty audit/source (token_version bump verbatim); writer-first -> command commits
     *  (effect + audit=1) and the revocation then commits on top (no mutex, documented legacy difference). */
    @ParameterizedTest @ValueSource(booleans={true,false}) void revocationAndLegacyTableWriteWithoutMerchantMutex(boolean writerFirst)throws Exception{
        Callable<Void> revoke=()->{new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",M);jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);return null;});return null;};
        if(writerFirst){
            freshLaunch();
            OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            var result=send("RESET");OpeningWriterW1aTest.tracing=false;
            ok(result);verifyEffect("RESET");assertEquals(1,audits());
            revoke.call();assertEquals(1,((Number)jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,A)).intValue());
            sourceAbsent();
        }else{
            revoke.call();assertEquals(1,((Number)jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,A)).intValue());
            var result=send("RESET");
            assertEquals(2001,result.path("code").asInt(),result.toString());assertEquals(0,audits());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
            assertEquals("W1C-LOCAL-TOKEN",jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));
        }
    }

    /** G16 <- tableWriterAndOpeningCheckActuallyWaitInBothDirections(2) [hook/lock bucket]. Old: check-store-on merchant mutex + 3014/return receipt faces.
     *  CUT (tracked-only, needs the check store on): the mutex and the 3014/receipt faces -> green pointer
     *  OpeningWriterW1cTest#tableWriterAndOpeningCheckActuallyWaitInBothDirections.
     *  New (both orders kept 1:1, launch installed up front for the same gate-before-enabled reason as G11):
     *  check save rejected with the verbatim closed-store 3013 message, check_run stays empty, and the legacy
     *  table write commits with its effect in both orders. */
    @ParameterizedTest @ValueSource(booleans={true,false}) void openingCheckClosedDoesNotBlockLegacyTableWriteInBothOrders(boolean writerFirst)throws Exception{
        prepareOpening();var body=checkBody(S,"w1c-race");freshLaunch();
        if(writerFirst){
            OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            ok(send("RESET"));OpeningWriterW1aTest.tracing=false;
            verifyEffect("RESET");assertEquals(1,audits());
        }
        var denied=call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body);
        assertEquals(3013,denied.path("code").asInt(),denied.toString());assertEquals("检查保存和材料记录暂未开放，请保留原申请",denied.path("msg").asText());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=?",Integer.class,M));
        if(!writerFirst){
            OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
            ok(send("RESET"));OpeningWriterW1aTest.tracing=false;
            verifyEffect("RESET");assertEquals(1,audits());
        }
        sourceAbsent();
    }

    /** G17 <- actualSourceLockTimeoutRollsBackResetAndFreshAttemptWorks(1) [hook/lock bucket]. CUT (tracked-only): the bounded 8s source-lock
     *  timeout rollback -> green pointer OpeningWriterW1cTest#actualSourceLockTimeoutRollsBackResetAndFreshAttemptWorks.
     *  Legacy contract: while the same source-row lock is held by another connection, the legacy write completes (no source interaction at all),
     *  the hand-inserted revision stays untouched. */
    @Test void legacyWriteCompletesWhileSourceRowLockHeld()throws Exception{
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',1,NOW(3))",M,S);
        var before=snapshot();var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{var lock=pool.submit(()->new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? FOR UPDATE",M);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();try{assertTrue(release.await(20,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));
            freshLaunch();ok(send("RESET"));verifyEffect("RESET");
            assertEquals(1,((Number)jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=?",Long.class,M)).longValue());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
            assertNotEquals(before,snapshot());
            release.countDown();lock.get(5,TimeUnit.SECONDS);}
        finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));}
    }

    /** G18 <- newAreaMustBelongToTheTargetShop(2) [hook/lock bucket]. Old faces: CREATE/UPDATE with a foreign-shop area -> 2003 + snapshot unchanged
     *  (the 2003 came from the entry gate in the old inheritance shape; the service-layer cross-shop area policy is mode-independent).
     *  New: with the launch installed the same policy rejects with the verbatim 2003 codes; snapshot unchanged; source never written. */
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE"}) void crossShopAreaPolicyEnforcedOnLegacyServicePath(String op){
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'其他店区域',0,1)",AREA+1,M,T);var before=snapshot();
        freshLaunch();
        var result=op.equals("CREATE")?call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA+1,"tableNo","A02")):call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA+1));
        assertEquals(2003,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());sourceAbsent();
    }

    /** G19 <- corruptOrExhaustedSourceRejectsWithOriginalTableTokenPreserved[4](1) [hook/lock bucket]. Old: hand-inserted exhausted token
     *  (MAX_VALUE-1) -> tracked 3014 verdict. CUT (tracked-only): the 3013/3014 verdict rejection -> green pointer
     *  OpeningWriterW1cTest#corruptOrExhaustedSourceRejectsWithOriginalTableTokenPreserved (tracked [1-4] all green).
     *  Legacy contract (same-material inverted semantics): the same hand-inserted row stays untouched, the reset commits, no source SQL. */
    @ParameterizedTest @ValueSource(longs={Long.MAX_VALUE-1}) void legacyWriteIgnoresExhaustedSourceTokenVariant(long version){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',?,NOW(3))",M,S,version);var before=snapshot();
        freshLaunch();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        ok(send("RESET"));
        OpeningWriterW1aTest.tracing=false;
        verifyEffect("RESET");
        assertEquals(version,((Number)jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=?",Long.class,M)).longValue());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
        assertNotEquals(before,snapshot());assertNoSourceSql();
    }

    /** G20 <- anotherConnectionCanChangeNormalOccupancyWhileConfigurationIsHeld(1) [hook/lock bucket]. Old: audit-point hold, another connection
     *  changes D+1 occupancy while the write is still in flight (source-tail pending window), then the write completes.
     *  CUT sub-face (tracked-only): the "write not done while held" window — the legacy path has no source tail after the audit INSERT, so no
     *  deterministic in-flight window exists -> green pointer OpeningWriterW1cTest#anotherConnectionCanChangeNormalOccupancyWhileConfigurationIsHeld.
     *  Kept 1:1: same hold/release structure, the other connection's occupancy lands, the write commits, D+1 status=2 verbatim. */
    @Test void anotherConnectionChangesOccupancyWhileLegacyConfigurationWriteRuns()throws Exception{
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'A02',4,'W1C-OTHER-TOKEN',0)",D+1,M,S);var held=new CountDownLatch(1);var release=new CountDownLatch(1);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){held.countDown();FixtureLockWait.release(release);}};
        freshLaunch();
        var pool=Executors.newFixedThreadPool(2);try{var write=pool.submit(()->send("RESET"));assertTrue(held.await(5,TimeUnit.SECONDS));
            var occupy=pool.submit(()->jdbc.update("UPDATE dining_table SET status=2,session_id=? WHERE id=?",M+100,D+1));
            assertEquals(1,occupy.get(3,TimeUnit.SECONDS));release.countDown();ok(write.get(10,TimeUnit.SECONDS));
            OpeningWriterW1aTest.afterSql=null;verifyEffect("RESET");assertEquals(2,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,D+1));sourceAbsent();}
        finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }

    // ---- R2 green face, continued: inherited green twins re-homed verbatim from OpeningWriterW1cTest (their green premise is exactly
    // ---- the class-level no-session shape: the gate rejects with 3013 before any business DML). ----

    @ParameterizedTest @ValueSource(longs={0,-1,Long.MAX_VALUE}) void missingLaunchPreservesEvenCorruptSourceTokens(long version){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',?,NOW(3))",M,S,version);var before=snapshot();assertEquals(version==Long.MAX_VALUE-1?3014:3013,send("RESET").path("code").asInt());assertEquals(before,snapshot());
    }




}

/**
 * AD015: actual production loader/guard + TLS connection; controlled service callbacks, not live external channels.
 * A fresh Boot context per case preserves the production gate's one-install lifecycle.
 */
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
abstract class OpeningProductionTableCallbackCases extends OpeningTableEntryFixture {
    private org.springframework.context.annotation.AnnotationConfigApplicationContext production;
    @org.springframework.test.context.DynamicPropertySource
    static void tls(org.springframework.test.context.DynamicPropertyRegistry properties){
        properties.add("spring.datasource.url",com.dining.saas.module.merchant.service.OpeningProductionTestSupport::jdbcUrl);
        com.dining.saas.module.merchant.service.OpeningProductionTestSupport.tlsProperties().forEach((key,value)->
                properties.add(com.dining.saas.config.ProductionDatabaseTls.PREFIX+key,()->value));
    }
    @BeforeEach void installRealProduction(){
        var environment=new org.springframework.mock.env.MockEnvironment();environment.setActiveProfiles("prod");
        com.dining.saas.module.merchant.service.OpeningProductionTestSupport.springProperties().forEach((key,value)->environment.setProperty(key,String.valueOf(value)));
        environment.setProperty("dining.mini.gateway","http");environment.setProperty("dining.pay.gateway","http");
        environment.setProperty("dining.qrcode.gateway","http");environment.setProperty("dining.qrcode.material-page","pages/table/index");
        environment.setProperty("dining.jwt.secret",java.util.UUID.randomUUID()+"test-only");
        environment.setProperty("dining.pay.master-key",Base64.getEncoder().encodeToString(new byte[32]));
        environment.setProperty("dining.pay.public-base-url","http://127.0.0.1:19667");
        production=new org.springframework.context.annotation.AnnotationConfigApplicationContext();production.setEnvironment(environment);
        production.registerBean(JdbcTemplate.class,()->jdbc);
        production.registerBean(com.dining.saas.module.merchant.service.OpeningCoverageEntryGate.class,()->tableGate);
        production.register(com.dining.saas.config.ProdConfigGuard.class);
        // Spring instantiates the actual package-private component; no synthetic VerifiedLaunch or permit.
        var definition=new org.springframework.beans.factory.support.RootBeanDefinition();
        definition.setBeanClassName("com.dining.saas.module.merchant.service.OpeningProductionLoader");
        definition.setAutowireMode(org.springframework.beans.factory.support.AbstractBeanDefinition.AUTOWIRE_CONSTRUCTOR);
        production.registerBeanDefinition("cp3RealProductionLoader",definition);
        production.refresh();
        FixtureActors.admin(jdbc,M,A);
    }
    @Override void closeLaunch(){if(production!=null){production.close();production=null;}super.closeLaunch();}
    @ParameterizedTest @ValueSource(strings={"advance","fence"})
    void callbackCannotAttachAnotherShopsUnapprovedSourcePlan(String mode){
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+70,M,A,S);
        var before=snapshot();var hit=new AtomicInteger();var input=new DiningTable();input.setSeats(4);
        var failure=assertThrows(IllegalStateException.class,()->writer.update(D,input,ignored->{
            hit.incrementAndGet();
            jdbc.update("UPDATE dining_table SET seats=4 WHERE id=?",D);
            var plan=sources.plan(M);
            if(mode.equals("advance"))plan.advance(com.dining.saas.module.merchant.service.OpeningSourceTx.Key.shop(M,T,"TABLE"));
            else plan.fence(List.of(new com.dining.saas.module.merchant.service.ShopOpeningService.SourceVersion("SHOP",Long.toString(T),"TABLE",null,"INCOMPLETE")));
        }));
        assertEquals(1,hit.get(),"Required callback must run after deployment and live scope checks");
        assertEquals(expectedTracked()?"A raw source plan cannot replace a capture":"Source plan was not finalized",failure.getMessage());
        assertEquals(before,snapshot(),"Callback DML and unapproved plan must both roll back");
    }
    @Test void legitimateCallbackCommitsInItsOwnMode(){
        var hit=new AtomicInteger();var input=new DiningTable();input.setSeats(4);
        writer.update(D,input,ignored->{hit.incrementAndGet();jdbc.update("UPDATE dining_table SET seats=4 WHERE id=?",D);});
        assertEquals(1,hit.get());assertEquals(4,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
        assertEquals(expectedTracked()?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"NONE","OTHER","token","permission","disabled","PLATFORM","MEMBER","CUSTOMER","ADMIN_IMPERSONATE","tenant"})
    void directServiceCannotBypassCurrentIdentityActionAndShopScope(String mode){
        // The positive control above proves the same production fixture can commit a legal callback.
        switch(mode){
            case "NONE"->jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
            case "OTHER"->{jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+70,M,A,T);}
            case "token"->jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);
            case "permission"->jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);
            case "disabled"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);
            case "tenant"->TenantContext.setTenantId(M+999);
            default->UserContext.get().setTokenType(TokenType.valueOf(mode));
        }
        var before=snapshot();var hit=new AtomicInteger();var input=new DiningTable();input.setSeats(4);
        BizException failure=assertThrows(BizException.class,()->writer.update(D,input,ignored->hit.incrementAndGet()));
        assertTrue(Set.of(2001,2003).contains(failure.getCode()),"A deployment 3013 rejection cannot pass a business-authorization case");
        assertEquals(0,hit.get());assertEquals(before,snapshot());
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false",
        "dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningProductionLegacyTableCallbackTest extends OpeningProductionTableCallbackCases {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=true",
        "dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningProductionTrackedTableCallbackTest extends OpeningProductionTableCallbackCases {
    @Override boolean expectedTracked(){return true;}
    @Test void createdAreaResponseCannotReferToAnotherObject(){
        var before=snapshot();var input=new TableArea();input.setShopId(S);input.setName("包间");var hit=new AtomicInteger();
        var failure=assertThrows(IllegalStateException.class,()->writer.createArea(input,a->{
            hit.incrementAndGet();jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,?,?,?)",a.getId(),M,a.getShopId(),a.getName(),a.getSort(),a.getStatus());return a.getId()+1;
        }));
        assertEquals(1,hit.get());assertEquals("Area result differs from its command",failure.getMessage());assertEquals(before,snapshot());
    }
    @Test void createdTableResponseCannotReturnAnUncommittedToken(){
        var before=snapshot();var input=new DiningTable();input.setShopId(S);input.setTableNo("A02");var hit=new AtomicInteger();
        var failure=assertThrows(IllegalStateException.class,()->writer.createTable(input,t->{
            hit.incrementAndGet();jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,?,?,?)",t.getId(),M,t.getShopId(),t.getTableNo(),t.getSeats(),t.getQrToken(),t.getStatus());
            return new TableConfigService.CreateTableResult(t.getId(),t.getTableNo(),"not-the-generated-token");
        }));
        assertEquals(1,hit.get());assertEquals("Table result differs from its command",failure.getMessage());assertEquals(before,snapshot());
    }
}

/** Author verification of the adopted 1.27.4 entry contract, using real services and MySQL. */
abstract class OpeningTrackedTableEntryBoundaryCases extends OpeningWriterW1cFixture {
    void direct(String command){switch(command){
        case "AREA"->{var area=new TableArea();area.setShopId(S);area.setName("entry-boundary");config.createArea(area);}
        case "CREATE"->{var table=new DiningTable();table.setShopId(S);table.setAreaId(AREA);table.setTableNo("ENTRY-02");table.setSeats(6);config.createTable(table);}
        case "UPDATE"->{var table=new DiningTable();table.setSeats(6);config.updateTable(D,table);}
        case "DELETE"->config.deleteTable(D);
        default->tables.resetQrCode(D);
    }}
    static boolean dml(String sql){return sql.startsWith("INSERT ")||sql.startsWith("UPDATE ")||sql.startsWith("DELETE ");}
    static boolean tableDml(String sql){return sql.startsWith("INSERT INTO table_area")||sql.startsWith("INSERT INTO dining_table")||sql.startsWith("UPDATE dining_table")||sql.startsWith("DELETE FROM dining_table");}
    void freshLaunch(){tableLaunch.close();tableLaunch=writer.enabled()?
            com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(tableGate,jdbc):
            com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableGate,jdbc);}
    void assertNoControlSql(){OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);}

    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void writeOnlyPermitNeedsNoHistoryAndCreatesNoReceipt(String command){
        tableLaunch.revokeHistory();FixtureActors.admin(jdbc,M,A);var before=snapshot();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;direct(command);OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.stream().anyMatch(OpeningTrackedTableEntryBoundaryTest::tableDml));
        assertEquals(before.get("opening_request"),snapshot().get("opening_request"));
        if(writer.enabled())source(1);else assertNoControlSql();
    }

    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void revokedWriteStillChecksCurrentScopeBeforeRefusingIntent(String command){
        tableLaunch.revokeWrite();jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var denied=send(command);OpeningWriterW1aTest.tracing=false;
        assertEquals(2003,denied.path("code").asInt(),denied.toString());assertEquals(before,snapshot());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryTest::dml));
        jdbc.update("UPDATE admin_user SET scope_mode='ALL' WHERE id=?",A);before=snapshot();
        var revoked=send(command);assertEquals(3013,revoked.path("code").asInt(),revoked.toString());assertEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET","AUDIT"})
    void revokeAfterActualBusinessDmlRollsBackAndReleasesOwner(String command){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if((command.equals("AUDIT")?sql.startsWith("INSERT INTO admin_operation_log"):tableDml(sql))&&hit.compareAndSet(false,true))tableLaunch.revokeWrite();};
        assertThrows(RuntimeException.class,()->direct(command));OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"must reach actual business DML");assertEquals(before,snapshot());
        freshLaunch();FixtureActors.admin(jdbc,M,A);direct(command);assertNotEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void missingActualParentRejectsBeforeAnyBusinessDml(String command){
        jdbc.update("DELETE FROM shop WHERE id=?",S);var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertNotEquals(0,send(command).path("code").asInt());OpeningWriterW1aTest.tracing=false;
        assertEquals(before,snapshot());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryTest::dml));
    }

    @ParameterizedTest @ValueSource(strings={"helper","suspended-helper","nested"})
    void swallowedInvalidEntryPoisonsOriginalOwner(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(tableDml(sql)&&hit.compareAndSet(false,true)){
            Runnable invalid=()->{try{if(mode.equals("nested"))writer.createArea(null,a->null);else writer.resetAuditId();}catch(RuntimeException expected){caught.set(true);}};
            if(mode.equals("suspended-helper")){var other=new TransactionTemplate(manager);other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);other.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);other.executeWithoutResult(tx->invalid.run());}else invalid.run();
        }};
        assertThrows(RuntimeException.class,()->direct("UPDATE"));OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertTrue(caught.get());assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);direct("UPDATE");assertEquals(6,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
    }

    @Test void mutableRequestIsCopiedBeforePhysicalTargetSql(){
        FixtureActors.admin(jdbc,M,A);var input=new DiningTable();input.setShopId(S);input.setAreaId(AREA);input.setTableNo("ENTRY-FROZEN");input.setSeats(6);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true)){input.setShopId(T);input.setTableNo("ENTRY-MUTATED");input.setSeats(99);}};
        var result=config.createTable(input);OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());
        assertEquals(Map.of("shop_id",S,"table_no","ENTRY-FROZEN","seats",6),jdbc.queryForMap("SELECT shop_id,table_no,seats FROM dining_table WHERE id=?",result.tableId()));
    }

    @Test void identityChangeAtFirstPhysicalSqlCannotReachBusiness(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))UserContext.clear();};
        assertThrows(RuntimeException.class,()->direct("UPDATE"));OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());assertEquals(before,snapshot());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryTest::dml));
    }
}

class OpeningTrackedTableEntryBoundaryTest extends OpeningTrackedTableEntryBoundaryCases {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningLegacyTableEntryBoundaryTest extends OpeningTrackedTableEntryBoundaryCases {
    TransactionTemplate outer(){var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx;}

    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void legalOuterCommitUsesSameConnectionAndNoSource(String command){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicInteger();var connection=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(tableDml(sql)){assertEquals(connection.get(),jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));hit.incrementAndGet();}};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        outer().executeWithoutResult(tx->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){});direct(command);});
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;assertTrue(hit.get()>0);assertNoControlSql();assertNotEquals(before,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"late","during-before-commit","remove","replace","reorder","second-writer","late-helper","revoke"})
    void outerCompletionRejectsLayoutOrOwnerChanges(String mode){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var changed=new AtomicBoolean();var caught=new AtomicBoolean();
        assertThrows(RuntimeException.class,()->outer().executeWithoutResult(tx->{
            var first=new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){if(mode.equals("during-before-commit")){TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){});changed.set(true);}}};
            var second=new TransactionSynchronization(){};TransactionSynchronizationManager.registerSynchronization(first);TransactionSynchronizationManager.registerSynchronization(second);
            direct("UPDATE");assertEquals(6,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
            switch(mode){
                case "late"->TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){});
                case "remove","replace","reorder"->{var list=new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());if(mode.equals("remove"))list.remove(first);else if(mode.equals("replace"))list.set(list.indexOf(first),new TransactionSynchronization(){});else Collections.swap(list,list.indexOf(first),list.indexOf(second));TransactionSynchronizationManager.clearSynchronization();TransactionSynchronizationManager.initSynchronization();list.forEach(TransactionSynchronizationManager::registerSynchronization);}
                case "second-writer","late-helper"->{try{if(mode.equals("second-writer"))direct("RESET");else writer.resetAuditId();}catch(RuntimeException expected){caught.set(true);}}
                case "revoke"->tableLaunch.revokeWrite();
            }
            if(!mode.equals("during-before-commit"))changed.set(true);
        }));
        assertTrue(changed.get());if(mode.equals("second-writer")||mode.equals("late-helper"))assertTrue(caught.get());assertEquals(before,snapshot());
        if(mode.equals("revoke"))freshLaunch();FixtureActors.admin(jdbc,M,A);direct("UPDATE");assertEquals(6,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
    }

    /** AD001: retain every earlier member and alter only the final guard after real service DML.
     * Gather commit/fresh-state/recovery evidence before assertAll so a missing exception cannot hide a commit. */
    @ParameterizedTest @ValueSource(strings={"remove-last","replace-last"})
    void finalGuardRemovalOrReplacementMustRollback(String mode) throws Exception {
        assertFalse(writer.enabled());FixtureActors.admin(jdbc,M,A);var before=snapshot();
        int beforeSeats=jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D);
        var hit=new AtomicInteger();var insideSeats=new AtomicInteger(-1);var completion=new AtomicInteger(-1);
        var connection=new AtomicLong();var original=new AtomicReference<List<TransactionSynchronization>>();
        var modified=new AtomicReference<List<TransactionSynchronization>>();var replacement=new TransactionSynchronization(){};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(tableDml(sql)){
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
            assertFalse(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            assertEquals(connection.get(),jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));hit.incrementAndGet();
        }};
        RuntimeException outerFailure=null;
        try {outer().executeWithoutResult(tx->{
            connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCompletion(int status){completion.set(status);}
            });
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){});
            direct("UPDATE");insideSeats.set(jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
            assertTrue(hit.get()>0,"must reach actual business DML before touching the guard");assertEquals(6,insideSeats.get());
            var frozen=List.copyOf(TransactionSynchronizationManager.getSynchronizations());original.set(frozen);
            assertTrue(frozen.size()>2,"owner/physical/guard must accompany existing outer members");
            var changed=new ArrayList<>(frozen);int last=changed.size()-1;
            if(mode.equals("remove-last"))changed.remove(last);else changed.set(last,replacement);
            for(int i=0;i<last;i++)assertSame(frozen.get(i),changed.get(i),"earlier member changed at "+i);
            assertFalse(changed.stream().anyMatch(member->member==frozen.get(last)),"original final guard must be absent");
            TransactionSynchronizationManager.clearSynchronization();TransactionSynchronizationManager.initSynchronization();
            changed.forEach(TransactionSynchronizationManager::registerSynchronization);
            var actual=List.copyOf(TransactionSynchronizationManager.getSynchronizations());
            assertEquals(changed.size(),actual.size());for(int i=0;i<actual.size();i++)assertSame(changed.get(i),actual.get(i));
            modified.set(actual);
        });} catch(RuntimeException failure){outerFailure=failure;}
        finally {OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;}

        int afterOuterSeats=jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D);
        var afterOuter=snapshot();boolean rolledBackRows=before.equals(afterOuter);
        RuntimeException recoveryFailure=null;
        try {var next=new DiningTable();next.setSeats(7);config.updateTable(D,next);}catch(RuntimeException failure){recoveryFailure=failure;}
        int afterRecoverySeats=jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D);
        var proof=new LinkedHashMap<String,Object>();proof.put("case",mode);proof.put("tenant",M);proof.put("tableId",D);
        proof.put("businessDmlHits",hit.get());proof.put("outerConnectionId",connection.get());proof.put("beforeSeats",beforeSeats);
        proof.put("insideSeats",insideSeats.get());proof.put("completionStatus",completion.get());proof.put("afterOuterSeats",afterOuterSeats);
        proof.put("wholeTenantRolledBack",rolledBackRows);proof.put("outerException",outerFailure==null?null:outerFailure.getClass().getName());
        proof.put("beforeMembers",original.get()==null?List.of():original.get().stream().map(s->s.getClass().getName()+"@"+Integer.toHexString(System.identityHashCode(s))).toList());
        proof.put("afterMembers",modified.get()==null?List.of():modified.get().stream().map(s->s.getClass().getName()+"@"+Integer.toHexString(System.identityHashCode(s))).toList());
        proof.put("recoveryException",recoveryFailure==null?null:recoveryFailure.getClass().getName());proof.put("afterRecoverySeats",afterRecoverySeats);
        System.out.println("QA_TABLE_GUARD_REPRO "+json.writeValueAsString(proof));
        final var observedOuterFailure=outerFailure;final var observedRecoveryFailure=recoveryFailure;
        assertAll("AD001 "+mode,
                ()->assertTrue(hit.get()>0),()->assertEquals(6,insideSeats.get()),()->assertNotNull(modified.get(),"must alter only final guard after service success"),
                ()->assertNotNull(observedOuterFailure,"altered final guard must reject outer commit"),
                ()->assertEquals(TransactionSynchronization.STATUS_ROLLED_BACK,completion.get(),"actual completion must be rollback"),
                ()->assertEquals(beforeSeats,afterOuterSeats,"fresh business state must be restored"),
                ()->assertTrue(rolledBackRows,"all tenant rows must roll back"),
                ()->assertNull(observedRecoveryFailure,"owner must release at actual completion"),
                ()->assertEquals(7,afterRecoverySeats),this::assertNoControlSql);
    }

    @ParameterizedTest @ValueSource(strings={"UPDATE","DELETE","RESET"})
    void changedActualParentAfterEntryLookupIsRejectedBeforeFirstDml(String command){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status,session_id FROM dining_table")&&hit.compareAndSet(false,true))jdbc.update("UPDATE dining_table SET shop_id=?,area_id=NULL WHERE id=?",T,D);};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertThrows(RuntimeException.class,()->direct(command));OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryTest::dml));assertEquals(before,snapshot());
    }
}

/** Shared test-only SQL exclusion; keep the original prohibited prefixes and the actual source coverage table. */
final class OpeningTableSqlAssertions {
    private OpeningTableSqlAssertions(){}
    static void assertNoControlSql(Collection<String> statements){
        assertTrue(statements.stream().noneMatch(q->{String sql=q.toLowerCase(Locale.ROOT);return
                sql.contains("opening_source_revision")||sql.contains("opening_source_coverage")||
                sql.contains("opening_coverage")||sql.contains("information_schema");}),statements.toString());
    }
}

class OpeningTableSqlExclusionTest {
    @Test void actualCoverageTableAndOriginalForbiddenIdentifiersAreRejected(){
        var prohibited=List.of("SELECT * FROM opening_source_coverage WHERE merchant_id=?",
                "select * from `OPENING_SOURCE_COVERAGE`", "SELECT * FROM opening_source_revision",
                "SELECT * FROM opening_coverage_environment", "SELECT * FROM opening_coverage_change",
                "SELECT * FROM information_schema.columns");
        assertAll(prohibited.stream().map(sql->(org.junit.jupiter.api.function.Executable)
                ()->assertThrows(AssertionError.class,()->OpeningTableSqlAssertions.assertNoControlSql(List.of(sql)),sql)));
        assertDoesNotThrow(()->OpeningTableSqlAssertions.assertNoControlSql(List.of("SELECT seats FROM dining_table WHERE id=?")));
    }
}
