package com.dining.saas;

import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** QA: actual servlet/JWT/AOP/owner/MySQL; only launch issuance is SYNTHETIC_TEST_ONLY.
 * Select named methods: the inherited tracked-only catalog is not applicable to the legacy subclass. */
abstract class OpeningTableQaHttpCases extends OpeningWriterW1cFixture {
    static final long B=M+5, SECOND_TABLE=D+1, SECOND_AREA=AREA+1, ROLE=M+500;
    static final long FOREIGN=M+900000, FOREIGN_ACTOR=FOREIGN+1, FOREIGN_SHOP=FOREIGN+2,
            FOREIGN_TABLE=FOREIGN+10, FOREIGN_AREA=FOREIGN+20;
    boolean foreignOwned;

    void restricted(long tenant,long actor,long shop,long role) {
        if(actor==A) jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='SET' WHERE id=?",actor);
        else jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'qa-not-a-login-password',0,1,'SET')",actor,tenant,"qa-http-"+actor);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",actor,tenant,actor,shop);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,?)",role,tenant,"QA_TABLE_"+role,"QA table manager");
        long permission=jdbc.queryForObject("SELECT id FROM admin_permission WHERE perm_code='account:manage'",Long.class);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",role,tenant,role,permission);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",actor,tenant,actor,role);
    }
    void actors() {
        restricted(M,A,S,ROLE); restricted(M,B,T,ROLE+1);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'second area',0,1)",SECOND_AREA,M,T);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,'SECOND-01',4,'QA-SECOND-OLD',0)",SECOND_TABLE,M,T,SECOND_AREA);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,FOREIGN));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'QA_TABLE_HTTP_FOREIGN','QA foreign tenant',1)",FOREIGN);foreignOwned=true;
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'foreign shop',1,0)",FOREIGN_SHOP,FOREIGN);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'foreign area',0,1)",FOREIGN_AREA,FOREIGN,FOREIGN_SHOP);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,'FOREIGN-01',4,'QA-FOREIGN-OLD',0)",FOREIGN_TABLE,FOREIGN,FOREIGN_SHOP,FOREIGN_AREA);
        restricted(FOREIGN,FOREIGN_ACTOR,FOREIGN_SHOP,FOREIGN+500);
        UserContext.clear();TenantContext.clear();
    }
    @AfterEach void cleanForeign() {
        OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.afterSql=null;
        UserContext.clear();TenantContext.clear();
        if(foreignOwned) {
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
                jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",FOREIGN);
            jdbc.update("DELETE FROM merchant WHERE id=?",FOREIGN);foreignOwned=false;
        }
    }
    String token(long actor,long tenant,boolean superClaim,Set<String> claims) {
        return jwt.generate(actor,TokenType.ADMIN,tenant,superClaim,claims,false,0,0);
    }
    String token(long actor,long tenant) {return token(actor,tenant,false,Set.of("account:manage"));}
    JsonNode request(String op,String token,long shop,long table,long area) {
        var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);
        HttpMethod method;String path;Object body;
        switch(op) {
            case "AREA" -> {method=HttpMethod.POST;path="/admin/table-area";body=Map.of("shopId",shop,"name","QA HTTP area");}
            case "CREATE" -> {method=HttpMethod.POST;path="/admin/table";body=Map.of("shopId",shop,"areaId",area,"tableNo","QA-NEW","seats",7);}
            case "UPDATE" -> {method=HttpMethod.PUT;path="/admin/table/"+table;body=Map.of("tableNo","QA-UPDATED","seats",7);}
            case "DELETE" -> {method=HttpMethod.DELETE;path="/admin/table/"+table;body=null;}
            default -> {method=HttpMethod.POST;path="/admin/table/"+table+"/qrcode";body=null;}
        }
        var response=http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class);
        assertEquals(HttpStatus.OK,response.getStatusCode());assertNotNull(response.getBody());return response.getBody();
    }
    Map<String,String> bothSnapshots() {
        var out=new TreeMap<>(snapshot());
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
            out.put("foreign:"+table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",FOREIGN).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());
        out.put("foreign:merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id=?",FOREIGN).toString());return out;
    }
    void denied(String op,String token,long shop,long table,long area,int code) {
        var before=bothSnapshots();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        JsonNode result;try {result=request(op,token,shop,table,area);}finally {OpeningWriterW1aTest.tracing=false;}
        assertEquals(code,result.path("code").asInt(-1),result.toString());
        assertTrue(result.path("data").isNull()||result.path("data").isMissingNode(),"denial must contain no target data");
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryTest::dml));
        assertEquals(before,bothSnapshots());
    }
    void succeeds(String op,String token,long tenant,long actor,long shop,long table,long area) throws Exception {
        String oldToken=jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,table);
        var history=jdbc.queryForList("SELECT * FROM opening_request WHERE merchant_id=?",tenant);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;JsonNode data;
        try {data=ok(request(op,token,shop,table,area));}finally {OpeningWriterW1aTest.tracing=false;}
        if(!writer.enabled())OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
        switch(op) {
            case "AREA" -> assertEquals(Map.of("merchant_id",tenant,"shop_id",shop,"name","QA HTTP area"),jdbc.queryForMap("SELECT merchant_id,shop_id,name FROM table_area WHERE id=?",data.asLong()));
            case "CREATE" -> {
                assertEquals("QA-NEW",data.path("tableNo").asText());assertFalse(data.path("qrToken").asText().isBlank());
                assertEquals(Map.of("merchant_id",tenant,"shop_id",shop,"area_id",area,"table_no","QA-NEW","seats",7,"qr_token",data.path("qrToken").asText()),jdbc.queryForMap("SELECT merchant_id,shop_id,area_id,table_no,seats,qr_token FROM dining_table WHERE id=?",data.path("tableId").asLong()));
            }
            case "UPDATE" -> assertEquals(Map.of("merchant_id",tenant,"shop_id",shop,"table_no","QA-UPDATED","seats",7,"qr_token",oldToken),jdbc.queryForMap("SELECT merchant_id,shop_id,table_no,seats,qr_token FROM dining_table WHERE id=?",table));
            case "DELETE" -> assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE id=?",Integer.class,table));
            default -> {
                assertEquals(table,data.path("tableId").asLong());assertNotEquals(oldToken,data.path("qrToken").asText());
                assertEquals(data.path("qrToken").asText(),jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,table));
                assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE qr_token=?",Integer.class,oldToken));
                var audit=jdbc.queryForMap("SELECT user_id,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND target_id=? AND action='qrcode_reset'",tenant,table);
                assertEquals(actor,audit.get("user_id"));assertEquals(table,audit.get("target_id"));
                assertFalse(json.readTree((String)audit.get("before_json")).has("qrToken"));
                assertEquals("***",json.readTree((String)audit.get("after_json")).path("qrToken").asText());
                for(String key:List.of("before_json","after_json")) {
                    String text=(String)audit.get(key);assertFalse(text.contains(oldToken));
                    assertFalse(text.contains(data.path("qrToken").asText()));
                }
            }
        }
        assertEquals(history,jdbc.queryForList("SELECT * FROM opening_request WHERE merchant_id=?",tenant));
        assertEquals(writer.enabled()?List.of(1L):List.of(),jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='TABLE'",Long.class,tenant,shop));
    }
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void authorizedHttpSubjectsCannotCrossShopOrTenant(String op) throws Exception {
        actors();tableLaunch.revokeHistory();String a=token(A,M),b=token(B,M),c=token(FOREIGN_ACTOR,FOREIGN);
        denied(op,a,T,SECOND_TABLE,SECOND_AREA,2003);denied(op,b,S,D,AREA,2003);
        int foreignCode=Set.of("AREA","CREATE").contains(op)?2003:3000;
        denied(op,a,FOREIGN_SHOP,FOREIGN_TABLE,FOREIGN_AREA,foreignCode);denied(op,c,S,D,AREA,foreignCode);
        succeeds(op,a,M,A,S,D,AREA);succeeds(op,b,M,B,T,SECOND_TABLE,SECOND_AREA);
        succeeds(op,c,FOREIGN,FOREIGN_ACTOR,FOREIGN_SHOP,FOREIGN_TABLE,FOREIGN_AREA);
    }
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void httpPermissionIntersectionUsesLiveRolesAndSignedClaims(String op) throws Exception {
        actors();denied(op,token(A,M,false,Set.of()),S,D,AREA,2003);
        String signedSuper=token(A,M,true,Set.of("account:manage"));
        long permission=jdbc.queryForObject("SELECT perm_id FROM admin_role_permission WHERE id=?",Long.class,ROLE);
        jdbc.update("DELETE FROM admin_role_permission WHERE id=?",ROLE);
        denied(op,signedSuper,S,D,AREA,2003);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",ROLE,M,ROLE,permission);
        succeeds(op,signedSuper,M,A,S,D,AREA);
    }
}

class OpeningTableQaHttpTest extends OpeningTableQaHttpCases {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningTableQaLegacyHttpTest extends OpeningTableQaHttpCases {
    @ParameterizedTest @ValueSource(strings={"read-only","repeatable-read"})
    void incompatibleOuterTransactionRejectsBeforeDmlAndReleasesOwner(String mode) {
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        var outer=new org.springframework.transaction.support.TransactionTemplate(manager);
        outer.setIsolationLevel(mode.equals("read-only")?org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED:
                org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        outer.setReadOnly(mode.equals("read-only"));
        var input=new com.dining.saas.module.table.entity.DiningTable();input.setSeats(7);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try {assertThrows(RuntimeException.class,()->outer.executeWithoutResult(tx->config.updateTable(D,input)));}
        finally {OpeningWriterW1aTest.tracing=false;}
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryTest::dml));
        assertEquals(before,snapshot());
        config.updateTable(D,input);assertEquals(7,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
    }
}
